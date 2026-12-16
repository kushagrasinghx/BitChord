import {
  CONNECT_PATH,
  CONNECT_VERSION,
  type ConnectError,
  type Hello,
  type PairOffer,
  type SessionMessage,
} from '@bitchord/shared/connect';
import { agree, Channel, generateKeyPair, nonce, pairingCode, pairingKey, sessionKeys, transcript } from './crypto';

/**
 * One connection to a phone, from this side: the desktop dials, the phone
 * listens (see ConnectProtocol.kt for why). The handshake is read as a
 * sequence of frames, so it is written as one: [next] waits for the next frame.
 */

export interface Own {
  id: string;
  name: string;
  platform: string;
  form: string;
  app: string;
}

/** A sealed frame as WebSocket.send takes it: its own ArrayBuffer, not a slice of Node's pool. */
const frame = (bytes: Buffer): Uint8Array<ArrayBuffer> => new Uint8Array(bytes);

type Incoming = { text: string } | { bytes: Buffer } | { closed: true; reason: string };

export class HandshakeError extends Error {
  constructor(
    readonly code: 'unreachable' | 'timeout' | 'protocol' | 'version' | 'unpaired' | 'declined' | 'busy' | 'closed',
    message?: string,
  ) {
    super(message ?? code);
  }
}

class Socket {
  private readonly queue: Incoming[] = [];
  private waiter: ((value: Incoming) => void) | null = null;
  closed = false;

  constructor(readonly ws: WebSocket) {
    ws.binaryType = 'arraybuffer';
    ws.addEventListener('message', (event) => {
      const data = event.data as unknown;
      this.push(typeof data === 'string' ? { text: data } : { bytes: Buffer.from(data as ArrayBuffer) });
    });
    ws.addEventListener('close', (event) => {
      this.closed = true;
      this.push({ closed: true, reason: event.reason || String(event.code) });
    });
    ws.addEventListener('error', () => {
      if (!this.closed) {
        this.closed = true;
        this.push({ closed: true, reason: 'error' });
      }
    });
  }

  private push(item: Incoming) {
    const waiter = this.waiter;
    if (waiter) {
      this.waiter = null;
      waiter(item);
    } else this.queue.push(item);
  }

  next(timeoutMs: number): Promise<Incoming> {
    const queued = this.queue.shift();
    if (queued) return Promise.resolve(queued);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.waiter = null;
        reject(new HandshakeError('timeout'));
      }, timeoutMs);
      this.waiter = (item) => {
        clearTimeout(timer);
        resolve(item);
      };
    });
  }

  /** After the handshake, everything else arrives through [onFrame]. */
  drain(onFrame: (item: Incoming) => void) {
    for (const item of this.queue.splice(0)) onFrame(item);
    this.waiter = (item) => {
      onFrame(item);
      if (!('closed' in item)) this.drain(onFrame);
    };
  }

  sendText(message: object) {
    this.ws.send(JSON.stringify(message));
  }

  close(reason = 'bye') {
    try {
      this.ws.close(1000, reason);
    } catch {
      /* closed already */
    }
  }
}

function open(host: string, port: number, timeoutMs: number): Promise<Socket> {
  return new Promise((resolve, reject) => {
    let ws: WebSocket;
    try {
      ws = new WebSocket(`ws://${host.includes(':') ? `[${host}]` : host}:${port}${CONNECT_PATH}`);
    } catch (error) {
      reject(new HandshakeError('unreachable', String(error)));
      return;
    }
    const socket = new Socket(ws);
    const timer = setTimeout(() => {
      socket.close('timeout');
      reject(new HandshakeError('unreachable', 'timed out'));
    }, timeoutMs);
    ws.addEventListener('open', () => {
      clearTimeout(timer);
      resolve(socket);
    });
    ws.addEventListener('error', () => {
      clearTimeout(timer);
      reject(new HandshakeError('unreachable'));
    });
  });
}

function parse(item: Incoming): Hello | PairOffer | ConnectError | null {
  if (!('text' in item)) return null;
  try {
    return JSON.parse(item.text) as Hello | PairOffer | ConnectError;
  } catch {
    return null;
  }
}

function failFrom(item: Incoming): never {
  if ('closed' in item) throw new HandshakeError('closed', item.reason);
  const message = parse(item);
  if (message?.t === 'error') {
    const code = (['version', 'unpaired', 'declined', 'busy'] as const).find((c) => c === message.code) ?? 'protocol';
    throw new HandshakeError(code, message.message);
  }
  throw new HandshakeError('protocol');
}

/** A phone's answer to hello: who it is, and whether it still holds a key for us. */
export interface Greeting {
  socket: Socket;
  hello: Hello;
  clientNonce: Buffer;
  serverNonce: Buffer;
}

/** Dials and says hello; the phone's hello back. */
export async function greet(host: string, port: number, own: Own, timeoutMs = 3000): Promise<Greeting> {
  const socket = await open(host, port, timeoutMs);
  const clientNonce = nonce();
  const hello: Hello = { t: 'hello', v: CONNECT_VERSION, ...own, nonce: clientNonce.toString('base64') };
  socket.sendText(hello);
  const answer = await socket.next(timeoutMs).catch((error: unknown) => {
    socket.close();
    throw error;
  });
  const back = parse(answer);
  if (back?.t !== 'hello') {
    socket.close();
    failFrom(answer);
  }
  if (back.v !== CONNECT_VERSION) {
    socket.close();
    throw new HandshakeError('version', `The phone speaks Connect v${back.v}`);
  }
  return { socket, hello: back, clientNonce, serverNonce: Buffer.from(back.nonce, 'base64') };
}

/** A live, sealed session with one phone. */
export class Link {
  private closedHandlers: ((reason: string) => void)[] = [];

  private constructor(
    private readonly socket: Socket,
    private readonly channel: Channel,
    readonly peer: Hello,
    onMessage: (message: SessionMessage) => void,
  ) {
    socket.drain((item) => {
      if ('closed' in item) {
        for (const handler of this.closedHandlers) handler(item.reason);
        return;
      }
      if (!('bytes' in item)) return;
      const plain = this.channel.open(item.bytes);
      if (!plain) return;
      try {
        onMessage(JSON.parse(plain.toString('utf8')) as SessionMessage);
      } catch {
        /* unreadable: skipped */
      }
    });
  }

  onClosed(handler: (reason: string) => void) {
    this.closedHandlers.push(handler);
    if (this.socket.closed) handler('closed');
  }

  send(message: SessionMessage): boolean {
    if (this.socket.closed) return false;
    try {
      this.socket.ws.send(frame(this.channel.seal(Buffer.from(JSON.stringify(message)))));
      return true;
    } catch {
      return false;
    }
  }

  close(reason = 'bye') {
    this.socket.close(reason);
  }

  /** A known phone: both sides prove the key with a sealed Ready. */
  static async resume(greeting: Greeting, key: Buffer, own: Own, onMessage: (m: SessionMessage) => void): Promise<Link> {
    const { socket, hello, clientNonce, serverNonce } = greeting;
    if (!hello.known) {
      socket.close();
      throw new HandshakeError('unpaired');
    }
    const [c2s, s2c] = sessionKeys(key, clientNonce, serverNonce);
    const channel = new Channel(c2s, s2c);
    socket.ws.send(frame(channel.seal(Buffer.from(JSON.stringify({ t: 'ready', name: own.name })))));
    const answer = await socket.next(5000).catch((error: unknown) => {
      socket.close();
      throw error;
    });
    if (!('bytes' in answer)) {
      socket.close();
      failFrom(answer);
    }
    const ready = channel.open(answer.bytes);
    if (!ready || (JSON.parse(ready.toString('utf8')) as { t?: string }).t !== 'ready') {
      socket.close();
      throw new HandshakeError('unpaired');
    }
    return new Link(socket, channel, hello, onMessage);
  }

  /**
   * A new phone: the code comparison. [onCode] is called once both sides can
   * show it; the phone's listener then has 90 seconds to accept. The pairing
   * key is handed to [onPaired] to keep before the session starts.
   */
  static async pair(
    greeting: Greeting,
    own: Own,
    onCode: (code: string) => void,
    onPaired: (key: Buffer) => void,
    onMessage: (m: SessionMessage) => void,
  ): Promise<Link> {
    const { socket, hello, clientNonce, serverNonce } = greeting;
    try {
      const mine = generateKeyPair();
      socket.sendText({ t: 'pair', pub: mine.pub.toString('base64') } satisfies PairOffer);
      const offered = await socket.next(5000);
      const theirs = parse(offered);
      if (theirs?.t !== 'pair') failFrom(offered);
      const serverPub = Buffer.from(theirs.pub, 'base64');
      const shared = agree(mine.ecdh, serverPub);
      const script = transcript(own.id, hello.id, clientNonce, serverNonce, mine.pub, serverPub);
      onCode(pairingCode(shared, script));

      const decided = await socket.next(95_000);
      if (!('bytes' in decided)) failFrom(decided);
      const key = pairingKey(shared, script);
      const [c2s, s2c] = sessionKeys(key, clientNonce, serverNonce);
      const channel = new Channel(c2s, s2c);
      const ready = channel.open(decided.bytes);
      if (!ready || (JSON.parse(ready.toString('utf8')) as { t?: string }).t !== 'ready') throw new HandshakeError('protocol');
      onPaired(key);
      socket.ws.send(frame(channel.seal(Buffer.from(JSON.stringify({ t: 'ready', name: own.name })))));
      return new Link(socket, channel, hello, onMessage);
    } catch (error) {
      socket.close();
      throw error;
    }
  }
}
