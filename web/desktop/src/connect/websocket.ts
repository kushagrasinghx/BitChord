import { createHash } from 'node:crypto';
import type { IncomingMessage } from 'node:http';
import type { Socket } from 'node:net';

const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const MAX_FRAME_BYTES = 512 * 1024;
const MAX_MESSAGE_BYTES = 1024 * 1024;

const OP_CONT = 0x0;
const OP_TEXT = 0x1;
const OP_BINARY = 0x2;
const OP_CLOSE = 0x8;
const OP_PING = 0x9;
const OP_PONG = 0xa;

export interface WebSocketHandlers {
  onText: (text: string) => void;
  onClose: () => void;
}

/**
 * Minimal, zero-dependency RFC 6455 server-side WebSocket connection over a Node.js
 * `net.Socket` upgraded from `http.Server`. Handles client masking, 7/16/64-bit
 * lengths, fragmented text frames, ping/pong keepalive, and clean close handshakes.
 */
export class ServerWebSocket {
  private readonly socket: Socket;
  private readonly handlers: WebSocketHandlers;
  private buffer: Buffer = Buffer.alloc(0);
  private fragmentedOpcode: number | null = null;
  private fragments: Buffer[] = [];
  private fragmentedBytes = 0;
  private closed = false;

  private constructor(socket: Socket, head: Buffer, handlers: WebSocketHandlers) {
    this.socket = socket;
    this.handlers = handlers;
    this.socket.setNoDelay(true);

    this.socket.on('data', (chunk: Buffer) => this.onData(chunk));
    this.socket.on('error', () => this.finishClose());
    this.socket.on('end', () => this.finishClose());
    this.socket.on('close', () => this.finishClose());

    if (head.length > 0) {
      queueMicrotask(() => {
        if (!this.closed) this.onData(head);
      });
    }
  }

  /**
   * Validates the HTTP upgrade request, writes `101 Switching Protocols`, and returns
   * a live `ServerWebSocket`. Returns `null` (and writes a 400 response) if invalid.
   */
  static accept(
    req: IncomingMessage,
    socket: Socket,
    head: Buffer,
    handlers: WebSocketHandlers,
  ): ServerWebSocket | null {
    const upgrade = String(req.headers.upgrade ?? '').toLowerCase();
    const key = typeof req.headers['sec-websocket-key'] === 'string' ? req.headers['sec-websocket-key'].trim() : '';
    const version = String(req.headers['sec-websocket-version'] ?? '').trim();
    if (upgrade !== 'websocket' || !key || (version && version !== '13')) {
      writeHttpRejection(socket, 400, 'Bad Request', {
        error: 'invalid_upgrade',
        message: 'Expected a valid WebSocket upgrade request.',
      });
      return null;
    }

    const accept = createHash('sha1').update(`${key}${WS_GUID}`).digest('base64');
    const headers = [
      'HTTP/1.1 101 Switching Protocols',
      'Upgrade: websocket',
      'Connection: Upgrade',
      `Sec-WebSocket-Accept: ${accept}`,
      '',
      '',
    ].join('\r\n');
    try {
      socket.write(headers);
    } catch {
      socket.destroy();
      return null;
    }
    return new ServerWebSocket(socket, head, handlers);
  }

  get isOpen(): boolean {
    return !this.closed && !this.socket.destroyed && this.socket.writable;
  }

  sendText(text: string): boolean {
    return this.writeFrame(OP_TEXT, Buffer.from(text, 'utf8'));
  }

  ping(payload: Buffer = Buffer.alloc(0)): boolean {
    return this.writeFrame(OP_PING, payload.subarray(0, 125));
  }

  close(code = 1000, reason = ''): void {
    if (this.closed) return;
    const reasonBuf = Buffer.from(reason, 'utf8').subarray(0, 123);
    const payload = Buffer.alloc(2 + reasonBuf.length);
    payload.writeUInt16BE(code, 0);
    reasonBuf.copy(payload, 2);
    this.writeFrame(OP_CLOSE, payload);
    this.finishClose();
    try {
      this.socket.end();
    } catch {
      this.socket.destroy();
    }
  }

  private writeFrame(opcode: number, payload: Buffer): boolean {
    if (!this.isOpen) return false;
    const len = payload.length;
    let header: Buffer;
    if (len < 126) {
      header = Buffer.alloc(2);
      header[0] = 0x80 | (opcode & 0x0f);
      header[1] = len;
    } else if (len <= 0xffff) {
      header = Buffer.alloc(4);
      header[0] = 0x80 | (opcode & 0x0f);
      header[1] = 126;
      header.writeUInt16BE(len, 2);
    } else {
      header = Buffer.alloc(10);
      header[0] = 0x80 | (opcode & 0x0f);
      header[1] = 127;
      header.writeBigUInt64BE(BigInt(len), 2);
    }
    try {
      this.socket.write(Buffer.concat([header, payload]));
      return true;
    } catch {
      this.finishClose();
      return false;
    }
  }

  private onData(chunk: Buffer): void {
    if (this.closed || chunk.length === 0) return;
    this.buffer = this.buffer.length === 0 ? chunk : Buffer.concat([this.buffer, chunk]);

    while (!this.closed && this.buffer.length >= 2) {
      const b0 = this.buffer[0]!;
      const b1 = this.buffer[1]!;
      const fin = (b0 & 0x80) !== 0;
      const rsv = b0 & 0x70;
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let payloadLen = b1 & 0x7f;
      let offset = 2;

      if (rsv !== 0 || !masked) {
        this.close(1002, 'Protocol error');
        return;
      }

      if (payloadLen === 126) {
        if (this.buffer.length < offset + 2) return;
        payloadLen = this.buffer.readUInt16BE(offset);
        offset += 2;
      } else if (payloadLen === 127) {
        if (this.buffer.length < offset + 8) return;
        const bigLen = this.buffer.readBigUInt64BE(offset);
        if (bigLen > BigInt(MAX_FRAME_BYTES)) {
          this.close(1009, 'Frame too large');
          return;
        }
        payloadLen = Number(bigLen);
        offset += 8;
      }

      if (payloadLen > MAX_FRAME_BYTES) {
        this.close(1009, 'Frame too large');
        return;
      }

      const isControl = (opcode & 0x08) !== 0;
      if (isControl && (!fin || payloadLen > 125)) {
        this.close(1002, 'Invalid control frame');
        return;
      }

      const totalLen = offset + 4 + payloadLen;
      if (this.buffer.length < totalLen) return;

      const mask = this.buffer.subarray(offset, offset + 4);
      const raw = this.buffer.subarray(offset + 4, totalLen);
      const payload = Buffer.allocUnsafe(payloadLen);
      for (let i = 0; i < payloadLen; i++) {
        payload[i] = raw[i]! ^ mask[i & 3]!;
      }
      this.buffer = this.buffer.subarray(totalLen);

      this.handleFrame(fin, opcode, payload);
    }
  }

  private handleFrame(fin: boolean, opcode: number, payload: Buffer): void {
    if (opcode === OP_PING) {
      this.writeFrame(OP_PONG, payload);
      return;
    }
    if (opcode === OP_PONG) {
      return;
    }
    if (opcode === OP_CLOSE) {
      this.close(1000);
      return;
    }

    if (opcode === OP_TEXT || opcode === OP_BINARY) {
      if (this.fragmentedOpcode !== null) {
        this.close(1002, 'Unexpected data frame');
        return;
      }
      if (fin) {
        if (opcode === OP_TEXT) this.handlers.onText(payload.toString('utf8'));
      } else {
        this.fragmentedOpcode = opcode;
        this.fragments = [payload];
        this.fragmentedBytes = payload.length;
      }
      return;
    }

    if (opcode === OP_CONT) {
      if (this.fragmentedOpcode === null) {
        this.close(1002, 'Unexpected continuation frame');
        return;
      }
      this.fragmentedBytes += payload.length;
      if (this.fragmentedBytes > MAX_MESSAGE_BYTES) {
        this.close(1009, 'Message too large');
        return;
      }
      this.fragments.push(payload);
      if (fin) {
        const merged = Buffer.concat(this.fragments);
        const origOpcode = this.fragmentedOpcode;
        this.fragmentedOpcode = null;
        this.fragments = [];
        this.fragmentedBytes = 0;
        if (origOpcode === OP_TEXT) this.handlers.onText(merged.toString('utf8'));
      }
      return;
    }

    this.close(1002, 'Unsupported opcode');
  }

  private finishClose(): void {
    if (this.closed) return;
    this.closed = true;
    this.buffer = Buffer.alloc(0);
    this.fragments = [];
    this.fragmentedOpcode = null;
    this.fragmentedBytes = 0;
    this.handlers.onClose();
  }
}

export function writeHttpRejection(
  socket: Socket,
  status: number,
  reason: string,
  payload: { error: string; message: string },
): void {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  const head = [
    `HTTP/1.1 ${status} ${reason}`,
    'Content-Type: application/json; charset=utf-8',
    `Content-Length: ${body.length}`,
    'Connection: close',
    '',
    '',
  ].join('\r\n');
  try {
    socket.write(Buffer.concat([Buffer.from(head, 'utf8'), body]));
  } catch {
    // Ignore write failures on closed sockets.
  } finally {
    try {
      socket.end();
    } catch {
      socket.destroy();
    }
  }
}
