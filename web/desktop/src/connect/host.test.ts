import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  CONNECT_MDNS_SERVICE_TYPE,
  CONNECT_PROTOCOL_VERSION,
  FRAME_CONTROL,
  FRAME_PING,
  FRAME_PONG,
  FRAME_QUEUE,
  FRAME_STATE,
  FRAME_SYNC,
  FRAME_WELCOME,
  REPEAT_OFF,
  type ConnectCommand,
  type ConnectServerFrame,
  type PublishedWindow,
} from '@bitchord/shared/connect';
import { ConnectHost } from './host';
import { buildMdnsResponsePacket, decodeDnsName, encodeDnsName, parseMdnsQuestions } from './mdns';

let configDir = '';
const hosts: ConnectHost[] = [];

beforeEach(() => {
  configDir = mkdtempSync(join(tmpdir(), 'bitchord-connect-'));
});

afterEach(() => {
  while (hosts.length > 0) {
    hosts.pop()!.stop();
  }
  rmSync(configDir, { recursive: true, force: true });
});

function createHost(overrides: Partial<ConstructorParameters<typeof ConnectHost>[0]> = {}): ConnectHost {
  const host = new ConnectHost({
    configDir,
    appVersion: '1.10.0-test',
    preferredPort: 0,
    enableMdns: false,
    ...overrides,
  });
  hosts.push(host);
  return host;
}

class WsInbox {
  private readonly queue: ConnectServerFrame[] = [];
  private readonly waiters: Array<(frame: ConnectServerFrame) => void> = [];
  private closedResolve!: (ev: { code: number; reason: string }) => void;
  readonly closed: Promise<{ code: number; reason: string }>;
  readonly ws: WebSocket;

  constructor(url: string) {
    this.closed = new Promise((resolve) => {
      this.closedResolve = resolve;
    });
    this.ws = new WebSocket(url);
    this.ws.addEventListener('message', (ev) => {
      const parsed = JSON.parse(String(ev.data)) as ConnectServerFrame;
      const waiter = this.waiters.shift();
      if (waiter) waiter(parsed);
      else this.queue.push(parsed);
    });
    this.ws.addEventListener('close', (ev) => {
      this.closedResolve({ code: ev.code, reason: ev.reason });
    });
  }

  next(timeoutMs = 3000): Promise<ConnectServerFrame> {
    if (this.queue.length > 0) return Promise.resolve(this.queue.shift()!);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const idx = this.waiters.indexOf(onFrame);
        if (idx >= 0) this.waiters.splice(idx, 1);
        reject(new Error(`Timed out waiting for WebSocket frame after ${timeoutMs}ms`));
      }, timeoutMs);
      const onFrame = (frame: ConnectServerFrame) => {
        clearTimeout(timer);
        resolve(frame);
      };
      this.waiters.push(onFrame);
    });
  }

  send(payload: unknown): void {
    this.ws.send(JSON.stringify(payload));
  }

  close(): void {
    if (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING) {
      this.ws.close();
    }
  }
}

describe('ConnectHost HTTP + WebSocket protocol', () => {
  it('serves /connect/info, pairs with PIN, rate-limits brute force, and persists connect.json', async () => {
    const host = createHost();
    await host.start();
    const snap = host.snapshot();
    expect(snap.running).toBe(true);
    expect(snap.port).toBeGreaterThan(0);

    const base = `http://127.0.0.1:${snap.port}`;
    const infoRes = await fetch(`${base}/connect/info`);
    expect(infoRes.status).toBe(200);
    const info = await infoRes.json();
    expect(info).toMatchObject({
      protocolVersion: CONNECT_PROTOCOL_VERSION,
      deviceId: snap.deviceId,
      deviceName: snap.deviceName,
      platform: 'pc',
      appVersion: '1.10.0-test',
      port: snap.port,
      pairedClientsCount: 0,
    });

    // Missing clientId -> 400
    const badReq = await fetch(`${base}/connect/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: snap.pin }),
    });
    expect(badReq.status).toBe(400);

    // 5 wrong PINs -> 401, 6th -> 429 rate-limited
    const wrongPin = snap.pin === '000000' ? '999999' : '000000';
    for (let i = 0; i < 5; i++) {
      const res = await fetch(`${base}/connect/pair`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: wrongPin, clientId: 'phone-1', clientName: 'Pixel' }),
      });
      expect(res.status).toBe(401);
    }
    const limited = await fetch(`${base}/connect/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: snap.pin, clientId: 'phone-1', clientName: 'Pixel' }),
    });
    expect(limited.status).toBe(429);

    // Fresh host with custom PIN pairs cleanly and persists to connect.json
    const host2 = createHost();
    host2.setCustomPin('2468');
    await host2.start();
    const base2 = `http://127.0.0.1:${host2.snapshot().port}`;
    const okRes = await fetch(`${base2}/connect/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: '2468', clientId: 'phone-2', clientName: 'Galaxy S24', platform: 'android' }),
    });
    expect(okRes.status).toBe(200);
    const pairBody = await okRes.json();
    expect(pairBody.token).toMatch(/^[0-9a-f]{64}$/);
    expect(pairBody.protocolVersion).toBe(CONNECT_PROTOCOL_VERSION);

    const disk = JSON.parse(readFileSync(join(configDir, 'connect.json'), 'utf8'));
    expect(disk.pairedClients).toHaveLength(1);
    expect(disk.pairedClients[0].clientId).toBe('phone-2');
    expect(disk.pairedClients[0].token).toBe(pairBody.token);
  });

  it('authenticates WebSocket sessions, exchanges welcome/ping/sync/control/broadcast frames, and disconnects on revoke or re-pair', async () => {
    const received: Array<{ command: ConnectCommand; window: PublishedWindow | null }> = [];
    const host = createHost({
      onCommand: (command, window) => received.push({ command, window }),
    });
    host.setCustomPin('135790');
    await host.start();
    const port = host.snapshot().port;

    // Publish initial queue + track before client connects
    host.publishPlayback({
      tracks: [
        { videoId: 'vidA', title: 'Track A', artist: 'Artist A', durationMs: 180_000 },
        { videoId: 'vidB', title: 'Track B', artist: 'Artist B', durationMs: 210_000 },
      ],
      queueIndex: 0,
      currentTrack: { videoId: 'vidA', title: 'Track A', artist: 'Artist A', durationMs: 180_000 },
      isPlaying: true,
      isLoading: false,
      buffering: false,
      positionMs: 12_000,
      durationMs: 180_000,
      volume: 0.75,
      repeatMode: REPEAT_OFF,
      shuffle: false,
    });

    // Reject unauthorized WebSocket
    const badWs = new WebSocket(`ws://127.0.0.1:${port}/connect/ws?token=badtoken`);
    await new Promise<void>((resolve) => {
      badWs.addEventListener('error', () => resolve(), { once: true });
      badWs.addEventListener('close', () => resolve(), { once: true });
    });
    expect(badWs.readyState).not.toBe(WebSocket.OPEN);

    // Pair and connect
    const pairRes = await fetch(`http://127.0.0.1:${port}/connect/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: '135790', clientId: 'phone-ws', clientName: 'OnePlus' }),
    });
    const { token } = (await pairRes.json()) as { token: string };

    const client = new WsInbox(`ws://127.0.0.1:${port}/connect/ws?token=${encodeURIComponent(token)}`);
    const welcome = await client.next();
    expect(welcome.type).toBe(FRAME_WELCOME);
    expect(welcome.state?.track?.videoId).toBe('vidA');
    expect(welcome.queue?.items.map((t) => t.videoId)).toEqual(['vidA', 'vidB']);
    expect(welcome.queue?.windowRev).toBe(1);
    expect(host.snapshot().connectedClients).toHaveLength(1);

    // Ping -> Pong
    client.send({ type: FRAME_PING, clientMs: 123456 });
    const pong = await client.next();
    expect(pong.type).toBe(FRAME_PONG);
    expect(pong.clientMs).toBe(123456);

    // Sync -> State + Queue
    client.send({ type: FRAME_SYNC });
    const syncState = await client.next();
    const syncQueue = await client.next();
    expect(syncState.type).toBe(FRAME_STATE);
    expect(syncQueue.type).toBe(FRAME_QUEUE);

    // Control command forwarded with PublishedWindow
    client.send({
      type: FRAME_CONTROL,
      action: 'updateUpcoming',
      windowRev: 1,
      tracks: [{ videoId: 'vidC', title: 'Track C', artist: 'Artist C' }],
    });
    await new Promise((r) => setTimeout(r, 30));
    expect(received).toHaveLength(1);
    expect(received[0]!.command).toMatchObject({ action: 'updateUpcoming', windowRev: 1 });
    expect(received[0]!.window?.revision).toBe(1);

    // Live playback broadcast triggers queue + state frames
    host.publishPlayback({
      tracks: [
        { videoId: 'vidA', title: 'Track A', artist: 'Artist A', durationMs: 180_000 },
        { videoId: 'vidC', title: 'Track C', artist: 'Artist C', durationMs: 200_000 },
      ],
      queueIndex: 1,
      currentTrack: { videoId: 'vidC', title: 'Track C', artist: 'Artist C', durationMs: 200_000 },
      isPlaying: false,
      isLoading: false,
      buffering: false,
      positionMs: 0,
      durationMs: 200_000,
      volume: 0.5,
      repeatMode: REPEAT_OFF,
      shuffle: true,
    });
    const pushedQueue = await client.next();
    const pushedState = await client.next();
    expect(pushedQueue.type).toBe(FRAME_QUEUE);
    expect(pushedQueue.queue?.items.map((t) => t.videoId)).toEqual(['vidA', 'vidC']);
    expect(pushedState.type).toBe(FRAME_STATE);
    expect(pushedState.state?.track?.videoId).toBe('vidC');
    expect(pushedState.state?.shuffle).toBe(true);

    // Revoking client closes live WebSocket immediately
    const revokeRes = host.revokeClient('phone-ws');
    expect(revokeRes.ok).toBe(true);
    const closed = await client.closed;
    expect(closed.code).toBe(1008);
    expect(host.snapshot().connectedClients).toHaveLength(0);
    expect(host.snapshot().pairedClients).toHaveLength(0);
  });

  it('handles large (>8 KiB) loadQueue frames and revokes prior session when the same clientId re-pairs', async () => {
    const received: ConnectCommand[] = [];
    const host = createHost({
      onCommand: (command) => received.push(command),
    });
    host.setCustomPin('555111');
    await host.start();
    const port = host.snapshot().port;

    const pair1 = (await (
      await fetch(`http://127.0.0.1:${port}/connect/pair`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: '555111', clientId: 'phone-re', clientName: 'Pixel 9' }),
      })
    ).json()) as { token: string };

    const ws1 = new WsInbox(`ws://127.0.0.1:${port}/connect/ws?token=${encodeURIComponent(pair1.token)}`);
    expect((await ws1.next()).type).toBe(FRAME_WELCOME);

    // Send a >8 KiB loadQueue control frame to exercise RFC 6455 16-bit payload length decoding
    const tracks = Array.from({ length: 60 }, (_, i) => ({
      videoId: `vid_${String(i).padStart(3, '0')}`,
      title: `Long Track Title Number ${i} — Remastered Stereo Mix`,
      artist: `Artist ${i}`,
      albumName: `Album ${i}`,
      thumbnailUrl: `https://lh3.googleusercontent.com/thumb_${i}=w400-h400`,
      durationMs: 180_000 + i * 1000,
    }));
    ws1.send({
      type: FRAME_CONTROL,
      action: 'loadQueue',
      tracks,
      index: 5,
      positionMs: 1500,
      play: true,
    });
    await new Promise((r) => setTimeout(r, 40));
    expect(received).toHaveLength(1);
    expect(received[0]).toMatchObject({ action: 'loadQueue', index: 5, positionMs: 1500, play: true });
    if (received[0]?.action === 'loadQueue') {
      expect(received[0].tracks).toHaveLength(60);
    }

    // Re-pairing the same clientId issues a fresh token and disconnects the superseded session
    const pair2 = (await (
      await fetch(`http://127.0.0.1:${port}/connect/pair`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: '555111', clientId: 'phone-re', clientName: 'Pixel 9 Pro' }),
      })
    ).json()) as { token: string };
    expect(pair2.token).not.toBe(pair1.token);

    const closed = await ws1.closed;
    expect(closed.code).toBe(1008);

    const ws2 = new WsInbox(`ws://127.0.0.1:${port}/connect/ws?token=${encodeURIComponent(pair2.token)}`);
    expect((await ws2.next()).type).toBe(FRAME_WELCOME);
    expect(host.snapshot().pairedClients).toHaveLength(1);
    expect(host.snapshot().pairedClients[0]!.clientName).toBe('Pixel 9 Pro');
    ws2.close();
  });

  it('preserves a malformed connect.json file and stays disabled instead of overwriting it', () => {
    const rawCorrupt = '{ broken json !!!';
    writeFileSync(join(configDir, 'connect.json'), rawCorrupt, 'utf8');

    const host = createHost();
    const snap = host.snapshot();
    expect(snap.enabled).toBe(false);
    expect(snap.lastError).toContain('Could not parse connect.json');
    expect(readFileSync(join(configDir, 'connect.json'), 'utf8')).toBe(rawCorrupt);
  });
});

describe('mDNS DNS-SD packet encoding', () => {
  it('encodes and decodes DNS names including RFC 1035 compression pointers', () => {
    const encoded = encodeDnsName(CONNECT_MDNS_SERVICE_TYPE);
    const decoded = decodeDnsName(encoded, 0);
    expect(decoded).toEqual({ name: CONNECT_MDNS_SERVICE_TYPE, nextOffset: encoded.length });

    // Packet with a compression pointer back to offset 0
    const withPtr = Buffer.concat([encoded, Buffer.from([3, 0x66, 0x6f, 0x6f, 0xc0, 0x00])]);
    const ptrDecoded = decodeDnsName(withPtr, encoded.length);
    expect(ptrDecoded).toEqual({
      name: `foo.${CONNECT_MDNS_SERVICE_TYPE}`,
      nextOffset: withPtr.length,
    });
  });

  it('builds a valid mDNS response with PTR/SRV/TXT and IPv4 A records only (zero AAAA)', () => {
    const packet = buildMdnsResponsePacket({
      deviceId: 'dev-123456',
      deviceName: 'Studio Desktop',
      port: 17420,
      appVersion: '1.10.0',
      getAddresses: () => ['192.168.1.50', '100.64.0.9', 'fe80::1'],
    });

    expect(packet.readUInt16BE(0)).toBe(0); // mDNS txn ID
    expect(packet.readUInt16BE(2)).toBe(0x8400); // QR=1, AA=1
    const anCount = packet.readUInt16BE(6);
    // 2 PTR + 1 SRV + 1 TXT + 2 IPv4 A (IPv6 fe80::1 filtered out)
    expect(anCount).toBe(6);

    const types: number[] = [];
    let offset = 12;
    for (let i = 0; i < anCount; i++) {
      const name = decodeDnsName(packet, offset);
      expect(name).not.toBeNull();
      offset = name!.nextOffset;
      const type = packet.readUInt16BE(offset);
      const rdlen = packet.readUInt16BE(offset + 8);
      types.push(type);
      offset += 10 + rdlen;
    }
    expect(offset).toBe(packet.length);
    expect(types).toEqual([12, 12, 33, 16, 1, 1]);
    expect(types).not.toContain(28); // Never AAAA
  });

  it('parses incoming mDNS queries and detects the unicast-response (QU) bit', () => {
    const header = Buffer.alloc(12);
    header.writeUInt16BE(0, 2); // QR=0 query
    header.writeUInt16BE(1, 4); // QDCOUNT=1
    const qname = encodeDnsName(CONNECT_MDNS_SERVICE_TYPE);
    const tail = Buffer.alloc(4);
    tail.writeUInt16BE(12, 0); // TYPE_PTR
    tail.writeUInt16BE(0x8001, 2); // CLASS_IN | QU
    const query = Buffer.concat([header, qname, tail]);

    const parsed = parseMdnsQuestions(query);
    expect(parsed).toEqual([
      {
        name: CONNECT_MDNS_SERVICE_TYPE,
        type: 12,
        unicast: true,
      },
    ]);
  });
});
