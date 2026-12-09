import { randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto';
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import type { Socket } from 'node:net';
import { hostname, networkInterfaces } from 'node:os';
import { dirname, join } from 'node:path';
import {
  buildPairingLink,
  computeQueueWindow,
  CONNECT_DEFAULT_PORT,
  CONNECT_PROTOCOL_VERSION,
  FRAME_CONTROL,
  FRAME_PING,
  FRAME_PONG,
  FRAME_QUEUE,
  FRAME_STATE,
  FRAME_SYNC,
  FRAME_WELCOME,
  isValidPin,
  normalizeCustomPin,
  parseControlFrame,
  REPEAT_OFF,
  type ConnectActionResult,
  type ConnectApiError,
  type ConnectClientFrame,
  type ConnectCommand,
  type ConnectHostInfo,
  type ConnectedClient,
  type ConnectPairRequest,
  type ConnectPairResponse,
  type ConnectPlaybackReport,
  type ConnectPlaybackState,
  type ConnectQueueState,
  type ConnectServerFrame,
  type ConnectSnapshot,
  type PairedClient,
  type PublishedWindow,
} from '@bitchord/shared/connect';
import { MdnsAdvertiser } from './mdns';
import { ServerWebSocket, writeHttpRejection } from './websocket';

const CONFIG_FILE = 'connect.json';
const MAX_PAIR_FAILURES = 5;
const PAIR_WINDOW_MS = 60_000;
const MAX_HTTP_BODY_BYTES = 16 * 1024;
const WS_PING_INTERVAL_MS = 20_000;
const STATE_HEARTBEAT_MS = 10_000;

export interface ConnectConfig {
  enabled: boolean;
  deviceId: string;
  deviceName: string;
  pin: string;
  pairedClients: PairedClient[];
}

interface ActiveSession {
  sessionId: number;
  client: ConnectedClient;
  token: string;
  ws: ServerWebSocket;
  pingTimer: ReturnType<typeof setInterval>;
}

interface PublishedFingerprint {
  trackId: string | null;
  queueIndex: number;
  isPlaying: boolean;
  isLoading: boolean;
  buffering: boolean;
  durationMs: number;
  volumePct: number;
  repeatMode: string;
  shuffle: boolean;
  positionMs: number;
  sampledAtMs: number;
}

export interface ConnectHostOptions {
  configDir: string;
  appVersion: string;
  /** Preferred TCP port (defaults to 17420; pass 0 in tests to bind an ephemeral port). */
  preferredPort?: number;
  /** Disable mDNS UDP 5353 binding (useful in isolated unit tests). */
  enableMdns?: boolean;
  onSnapshot?: (snapshot: ConnectSnapshot) => void;
  onCommand?: (command: ConnectCommand, window: PublishedWindow | null) => void;
}

export function defaultDeviceName(): string {
  const raw = hostname().trim();
  return raw ? raw.slice(0, 64) : 'BitChord PC';
}

export function generatePin(): string {
  return String(randomInt(0, 1_000_000)).padStart(6, '0');
}

function generateToken(): string {
  return randomBytes(32).toString('hex');
}

function constantTimeEqual(a: string, b: string): boolean {
  const ab = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  if (ab.length !== bb.length) return false;
  return timingSafeEqual(ab, bb);
}

function normalizeRemoteIp(raw: string | undefined): string {
  if (!raw) return 'unknown';
  return raw.startsWith('::ffff:') ? raw.slice(7) : raw;
}

function isPrivateIpv4(ip: string): boolean {
  const parts = ip.split('.').map(Number);
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts as [number, number, number, number];
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

function isTailscaleIpv4(ip: string): boolean {
  const parts = ip.split('.').map(Number);
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts as [number, number, number, number];
  return a === 100 && b >= 64 && b <= 127;
}

function isLinkLocalIpv4(ip: string): boolean {
  return ip.startsWith('169.254.');
}

function isLikelyVirtualInterface(name: string): boolean {
  return /(vethernet|hyper-v|wsl|docker|virtualbox|vmware|vbox|loopback|teredo)/i.test(name);
}

/**
 * Discovers usable local IPv4 addresses without transmitting packets.
 * Prioritizes real LAN interfaces (RFC 1918) first, then Tailscale (100.64.0.0/10),
 * pushing virtual adapters (WSL/Hyper-V/Docker) behind physical NICs.
 */
export function discoverLocalIpv4s(): string[] {
  const ifaces = networkInterfaces();
  const candidates: { ip: string; score: number }[] = [];
  const seen = new Set<string>();

  for (const [name, entries] of Object.entries(ifaces)) {
    if (!entries) continue;
    for (const entry of entries) {
      if (entry.family !== 'IPv4' || entry.internal) continue;
      const ip = entry.address;
      if (!ip || ip === '0.0.0.0' || ip.startsWith('127.') || isLinkLocalIpv4(ip)) continue;
      if (seen.has(ip)) continue;
      seen.add(ip);

      let score = 20;
      if (isPrivateIpv4(ip)) score = 0;
      else if (isTailscaleIpv4(ip)) score = 10;
      if (isLikelyVirtualInterface(name)) score += 5;
      candidates.push({ ip, score });
    }
  }

  candidates.sort((a, b) => a.score - b.score || a.ip.localeCompare(b.ip));
  return candidates.map((c) => c.ip);
}

function configPath(configDir: string): string {
  return join(configDir, CONFIG_FILE);
}

function saveConfig(configDir: string, cfg: ConnectConfig): string | null {
  try {
    const file = configPath(configDir);
    mkdirSync(dirname(file), { recursive: true });
    const tmp = `${file}.tmp`;
    writeFileSync(tmp, JSON.stringify(cfg, null, 2), 'utf8');
    renameSync(tmp, file);
    return null;
  } catch (error: unknown) {
    return `Failed to save ${CONFIG_FILE}: ${error instanceof Error ? error.message : String(error)}`;
  }
}

function normalizePairedClient(raw: unknown): PairedClient | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const clientId = typeof obj.clientId === 'string' ? obj.clientId.trim() : '';
  const token = typeof obj.token === 'string' ? obj.token.trim() : '';
  if (!clientId || !token) return null;
  const clientName = typeof obj.clientName === 'string' && obj.clientName.trim() ? obj.clientName.trim().slice(0, 64) : 'Android Phone';
  const platform = typeof obj.platform === 'string' && obj.platform.trim() ? obj.platform.trim() : 'android';
  const pairedAtMs = typeof obj.pairedAtMs === 'number' && Number.isFinite(obj.pairedAtMs) ? obj.pairedAtMs : 0;
  return { clientId, clientName, platform, token, pairedAtMs };
}

function loadConfig(configDir: string): { config: ConnectConfig; error: string | null } {
  const file = configPath(configDir);
  let raw: string;
  try {
    raw = readFileSync(file, 'utf8');
  } catch (error: unknown) {
    const code = (error as NodeJS.ErrnoException | undefined)?.code;
    if (code === 'ENOENT') {
      const fresh: ConnectConfig = {
        enabled: true,
        deviceId: randomUUID(),
        deviceName: defaultDeviceName(),
        pin: generatePin(),
        pairedClients: [],
      };
      const saveErr = saveConfig(configDir, fresh);
      return { config: fresh, error: saveErr };
    }
    return {
      config: {
        enabled: false,
        deviceId: randomUUID(),
        deviceName: defaultDeviceName(),
        pin: '',
        pairedClients: [],
      },
      error: `Could not read ${CONFIG_FILE}: ${error instanceof Error ? error.message : String(error)}. Connect kept off; file preserved.`,
    };
  }

  try {
    const parsed = JSON.parse(raw) as Partial<ConnectConfig>;
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error('Expected a JSON object.');
    }
    let dirty = false;
    const enabled = typeof parsed.enabled === 'boolean' ? parsed.enabled : true;
    let deviceId = typeof parsed.deviceId === 'string' ? parsed.deviceId.trim() : '';
    if (!deviceId) {
      deviceId = randomUUID();
      dirty = true;
    }
    let deviceName = typeof parsed.deviceName === 'string' ? parsed.deviceName.trim().slice(0, 64) : '';
    if (!deviceName) {
      deviceName = defaultDeviceName();
      dirty = true;
    }
    let pin = typeof parsed.pin === 'string' ? parsed.pin.trim() : '';
    if (!isValidPin(pin)) {
      pin = generatePin();
      dirty = true;
    }
    const pairedClients = Array.isArray(parsed.pairedClients)
      ? parsed.pairedClients.map(normalizePairedClient).filter((c): c is PairedClient => c !== null)
      : [];

    const config: ConnectConfig = { enabled, deviceId, deviceName, pin, pairedClients };
    const saveErr = dirty ? saveConfig(configDir, config) : null;
    return { config, error: saveErr };
  } catch (error: unknown) {
    return {
      config: {
        enabled: false,
        deviceId: randomUUID(),
        deviceName: defaultDeviceName(),
        pin: '',
        pairedClients: [],
      },
      error: `Could not parse ${CONFIG_FILE}: ${error instanceof Error ? error.message : String(error)}. Connect kept off; file preserved.`,
    };
  }
}

function writeJson(res: ServerResponse, status: number, payload: unknown): void {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': String(body.length),
    Connection: 'close',
  });
  res.end(body);
}

function readLimitedBody(req: IncomingMessage, maxBytes: number): Promise<{ ok: true; body: string } | { ok: false; status: number; err: ConnectApiError }> {
  return new Promise((resolve) => {
    const contentLen = Number(req.headers['content-length']);
    if (Number.isFinite(contentLen) && contentLen > maxBytes) {
      req.resume();
      resolve({
        ok: false,
        status: 413,
        err: { error: 'payload_too_large', message: 'Pairing body too large.' },
      });
      return;
    }
    const chunks: Buffer[] = [];
    let total = 0;
    let done = false;
    const finish = (result: { ok: true; body: string } | { ok: false; status: number; err: ConnectApiError }) => {
      if (done) return;
      done = true;
      resolve(result);
    };
    req.on('data', (chunk: Buffer) => {
      if (done) return;
      total += chunk.length;
      if (total > maxBytes) {
        finish({
          ok: false,
          status: 413,
          err: { error: 'payload_too_large', message: 'Pairing body too large.' },
        });
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => finish({ ok: true, body: Buffer.concat(chunks).toString('utf8') }));
    req.on('error', () =>
      finish({ ok: false, status: 400, err: { error: 'invalid_request', message: 'Could not read request body.' } }),
    );
  });
}

/**
 * BitChord LAN Connect host running in Electron's main process.
 *
 * Exposes `GET /connect/info`, `POST /connect/pair`, and `GET /connect/ws` over HTTP/WebSocket,
 * advertises `_bitchord-connect._tcp.local.` over IPv4 mDNS, and bridges playback state and
 * control commands to the renderer window.
 */
export class ConnectHost {
  private readonly configDir: string;
  private readonly appVersion: string;
  private readonly preferredPort: number;
  private readonly enableMdns: boolean;
  private readonly onSnapshot?: (snapshot: ConnectSnapshot) => void;
  private readonly onCommand?: (command: ConnectCommand, window: PublishedWindow | null) => void;

  private config: ConnectConfig;
  private server: Server | null = null;
  private mdns: MdnsAdvertiser;
  private running = false;
  private runId = 0;
  private boundPort: number;
  private addresses: string[];
  private lastError: string | null;

  private readonly sessions = new Map<number, ActiveSession>();
  private readonly failures = new Map<string, number[]>();
  private nextSessionId = 1;

  private stateSeq = 0;
  private queueSeq = 0;
  private windowRev = 0;
  private publishedWindow: PublishedWindow | null = null;
  private lastPublishedState: PublishedFingerprint | null = null;
  private lastPublishedQueueIds: string[] | null = null;
  private lastPublishedQueueIndex = -1;
  private lastHeartbeatMs = 0;

  private latestState: ConnectPlaybackState = {
    seq: 0,
    queueSeq: 0,
    queueIndex: -1,
    track: null,
    isPlaying: false,
    isLoading: false,
    buffering: false,
    positionMs: 0,
    anchorMs: 0,
    durationMs: 0,
    volume: 1,
    repeatMode: REPEAT_OFF,
    shuffle: false,
  };

  private latestQueue: ConnectQueueState = {
    seq: 0,
    index: -1,
    items: [],
  };

  constructor(options: ConnectHostOptions) {
    this.configDir = options.configDir;
    this.appVersion = options.appVersion;
    this.preferredPort = options.preferredPort ?? CONNECT_DEFAULT_PORT;
    this.enableMdns = options.enableMdns ?? true;
    this.onSnapshot = options.onSnapshot;
    this.onCommand = options.onCommand;

    const loaded = loadConfig(this.configDir);
    this.config = loaded.config;
    this.lastError = loaded.error;
    this.boundPort = this.preferredPort;
    this.addresses = discoverLocalIpv4s();
    this.mdns = new MdnsAdvertiser(() => this.emitSnapshot());
  }

  get isRunning(): boolean {
    return this.running;
  }

  get isEnabled(): boolean {
    return this.config.enabled;
  }

  getPublishedWindow(): PublishedWindow | null {
    return this.publishedWindow ? structuredClone(this.publishedWindow) : null;
  }

  invalidatePublishedWindow(): void {
    this.publishedWindow = null;
  }

  forceResync(): void {
    this.lastPublishedQueueIds = null;
    this.lastPublishedState = null;
  }

  snapshot(): ConnectSnapshot {
    const primaryHost = this.addresses[0] ?? null;
    const pairingLink =
      primaryHost && isValidPin(this.config.pin)
        ? buildPairingLink(primaryHost, this.boundPort, this.config.pin, this.config.deviceId, this.config.deviceName)
        : null;
    return {
      enabled: this.config.enabled,
      running: this.running,
      mdnsActive: this.mdns.isActive,
      port: this.boundPort,
      deviceId: this.config.deviceId,
      deviceName: this.config.deviceName,
      pin: this.config.pin,
      addresses: [...this.addresses],
      pairingLink,
      pairedClients: this.config.pairedClients.map(({ clientId, clientName, platform, pairedAtMs }) => ({
        clientId,
        clientName,
        platform,
        pairedAtMs,
      })),
      connectedClients: [...this.sessions.values()].map((s) => ({ ...s.client })),
      lastError: this.lastError,
    };
  }

  async start(): Promise<void> {
    if (this.server) return;
    if (!isValidPin(this.config.pin)) {
      const pin = generatePin();
      const next = { ...this.config, pin };
      const err = saveConfig(this.configDir, next);
      if (err) {
        this.lastError = err;
        this.emitSnapshot();
        return;
      }
      this.config = next;
    }

    const myRunId = ++this.runId;
    this.lastError = null;
    this.addresses = discoverLocalIpv4s();

    const server = createServer((req, res) => {
      void this.handleHttp(req, res);
    });
    server.on('upgrade', (req, socket, head) => {
      this.handleUpgrade(req, socket as Socket, head, myRunId);
    });

    const bound = await this.listenWithFallback(server);
    if (!bound.ok) {
      this.lastError = bound.error;
      this.running = false;
      try {
        server.close();
      } catch {
        // Ignore close error on unbound server.
      }
      this.emitSnapshot();
      return;
    }

    // Abort if stop() was called while listen() was in flight.
    if (this.runId !== myRunId) {
      server.close();
      return;
    }

    this.server = server;
    this.boundPort = bound.port;
    this.running = true;
    this.startMdns();
    this.emitSnapshot();
  }

  stop(): void {
    this.runId += 1;
    this.running = false;
    this.mdns.stop();
    for (const session of [...this.sessions.values()]) {
      clearInterval(session.pingTimer);
      session.ws.close(1001, 'Host stopped');
    }
    this.sessions.clear();
    if (this.server) {
      const closing = this.server;
      this.server = null;
      try {
        closing.close();
        closing.closeAllConnections?.();
      } catch {
        // Ignore close errors.
      }
    }
    this.lastPublishedState = null;
    this.lastPublishedQueueIds = null;
    this.lastPublishedQueueIndex = -1;
    this.publishedWindow = null;
    this.emitSnapshot();
  }

  async setEnabled(enabled: boolean): Promise<ConnectActionResult<ConnectSnapshot>> {
    const next: ConnectConfig = {
      ...this.config,
      enabled,
      pin: enabled && !isValidPin(this.config.pin) ? generatePin() : this.config.pin,
    };
    const err = saveConfig(this.configDir, next);
    if (err) {
      this.lastError = err;
      this.emitSnapshot();
      return { ok: false, error: err };
    }
    this.config = next;
    if (enabled) await this.start();
    else this.stop();
    return { ok: true, value: this.snapshot() };
  }

  setDeviceName(raw: string): ConnectActionResult<ConnectSnapshot> {
    const trimmed = raw.trim();
    const nextName = trimmed ? trimmed.slice(0, 64) : defaultDeviceName();
    if (nextName === this.config.deviceName) {
      return { ok: true, value: this.snapshot() };
    }
    const next: ConnectConfig = { ...this.config, deviceName: nextName };
    const err = saveConfig(this.configDir, next);
    if (err) return { ok: false, error: err };
    this.config = next;
    if (this.running) this.startMdns();
    this.emitSnapshot();
    return { ok: true, value: this.snapshot() };
  }

  setCustomPin(raw: string): ConnectActionResult<ConnectSnapshot> {
    const pin = normalizeCustomPin(raw);
    if (!pin) return { ok: false, error: 'PIN must be 4 to 6 digits (0-9).' };
    const next: ConnectConfig = { ...this.config, pin };
    const err = saveConfig(this.configDir, next);
    if (err) return { ok: false, error: err };
    this.config = next;
    this.emitSnapshot();
    return { ok: true, value: this.snapshot() };
  }

  regeneratePin(): ConnectActionResult<ConnectSnapshot> {
    const next: ConnectConfig = { ...this.config, pin: generatePin() };
    const err = saveConfig(this.configDir, next);
    if (err) return { ok: false, error: err };
    this.config = next;
    this.emitSnapshot();
    return { ok: true, value: this.snapshot() };
  }

  refreshAddresses(): ConnectSnapshot {
    this.addresses = discoverLocalIpv4s();
    if (this.running) this.startMdns();
    this.emitSnapshot();
    return this.snapshot();
  }

  revokeClient(clientId: string): ConnectActionResult<ConnectSnapshot> {
    const revokedTokens = this.config.pairedClients.filter((c) => c.clientId === clientId).map((c) => c.token);
    const next: ConnectConfig = {
      ...this.config,
      pairedClients: this.config.pairedClients.filter((c) => c.clientId !== clientId),
    };
    this.config = next;
    this.disconnectTokens(revokedTokens);
    const err = saveConfig(this.configDir, next);
    this.emitSnapshot();
    if (err) return { ok: false, error: err };
    return { ok: true, value: this.snapshot() };
  }

  publishPlayback(report: ConnectPlaybackReport): void {
    const { start: windowStart, items: limitedTracks, adjustedIndex } = computeQueueWindow(
      report.tracks,
      report.queueIndex,
    );
    const windowIds = limitedTracks.map((t) => t.videoId);
    const currentId = report.queueIndex >= 0 ? (report.tracks[report.queueIndex]?.videoId ?? null) : null;

    let nextWindow: PublishedWindow | null = null;
    if (limitedTracks.length > 0) {
      const prev = this.publishedWindow;
      const unchanged =
        prev !== null &&
        prev.start === windowStart &&
        prev.len === limitedTracks.length &&
        prev.totalLen === report.tracks.length &&
        prev.currentIndex === report.queueIndex &&
        prev.currentId === currentId &&
        prev.windowIds.length === windowIds.length &&
        prev.windowIds.every((id, i) => id === windowIds[i]);
      if (unchanged) {
        nextWindow = prev;
      } else {
        this.windowRev += 1;
        nextWindow = {
          revision: this.windowRev,
          start: windowStart,
          len: limitedTracks.length,
          totalLen: report.tracks.length,
          currentIndex: report.queueIndex,
          currentId,
          windowIds,
        };
      }
    }

    const windowChanged = nextWindow !== this.publishedWindow;
    this.publishedWindow = nextWindow;

    const queueChanged =
      windowChanged ||
      !arraysEqual(this.lastPublishedQueueIds, windowIds) ||
      this.lastPublishedQueueIndex !== adjustedIndex;

    if (queueChanged) {
      this.queueSeq += 1;
      this.latestQueue = {
        seq: this.queueSeq,
        index: adjustedIndex,
        items: limitedTracks,
        ...(this.publishedWindow ? { windowRev: this.publishedWindow.revision } : {}),
      };
      this.lastPublishedQueueIds = windowIds;
      this.lastPublishedQueueIndex = adjustedIndex;
      if (this.sessions.size > 0) {
        this.broadcastFrame(this.queueFrame());
      }
    }

    const currentTrackId = report.currentTrack?.videoId ?? null;
    const vol = Math.min(1, Math.max(0, Number.isFinite(report.volume) ? report.volume : 1));
    const volPct = Math.round(vol * 100);
    const nowMs = Date.now();
    const posMs = Math.max(0, Math.round(Number.isFinite(report.positionMs) ? report.positionMs : 0));
    const durMs = Math.max(0, Math.round(Number.isFinite(report.durationMs) ? report.durationMs : 0));

    let stateChanged: boolean;
    const prev = this.lastPublishedState;
    if (!prev) {
      stateChanged = true;
    } else {
      const structural =
        prev.trackId !== currentTrackId ||
        prev.queueIndex !== adjustedIndex ||
        prev.isPlaying !== report.isPlaying ||
        prev.isLoading !== report.isLoading ||
        prev.buffering !== report.buffering ||
        Math.abs(prev.durationMs - durMs) > 1500 ||
        prev.volumePct !== volPct ||
        prev.repeatMode !== report.repeatMode ||
        prev.shuffle !== report.shuffle;
      if (structural) {
        stateChanged = true;
      } else if (report.isPlaying && !report.buffering && !report.isLoading) {
        const expected = prev.positionMs + Math.max(0, nowMs - prev.sampledAtMs);
        const drifted = Math.abs(posMs - expected) > 900;
        const heartbeat = nowMs - this.lastHeartbeatMs >= STATE_HEARTBEAT_MS;
        stateChanged = drifted || heartbeat;
      } else {
        stateChanged = Math.abs(posMs - prev.positionMs) > 400;
      }
    }

    if (stateChanged || queueChanged) {
      this.stateSeq += 1;
      this.latestState = {
        seq: this.stateSeq,
        queueSeq: this.queueSeq,
        queueIndex: adjustedIndex,
        track: report.currentTrack,
        isPlaying: report.isPlaying,
        isLoading: report.isLoading,
        buffering: report.buffering,
        positionMs: posMs,
        anchorMs: nowMs,
        durationMs: durMs,
        volume: vol,
        repeatMode: report.repeatMode,
        shuffle: report.shuffle,
      };
      this.lastPublishedState = {
        trackId: currentTrackId,
        queueIndex: adjustedIndex,
        isPlaying: report.isPlaying,
        isLoading: report.isLoading,
        buffering: report.buffering,
        durationMs: durMs,
        volumePct: volPct,
        repeatMode: report.repeatMode,
        shuffle: report.shuffle,
        positionMs: posMs,
        sampledAtMs: nowMs,
      };
      this.lastHeartbeatMs = nowMs;
      if (this.sessions.size > 0) {
        this.broadcastFrame(this.stateFrame());
      }
    }
  }

  private startMdns(): void {
    if (!this.enableMdns) return;
    this.mdns.start({
      deviceId: this.config.deviceId,
      deviceName: this.config.deviceName,
      port: this.boundPort,
      appVersion: this.appVersion,
      getAddresses: () => this.addresses,
    });
  }

  private listenWithFallback(server: Server): Promise<{ ok: true; port: number } | { ok: false; error: string }> {
    const tryBind = (port: number) =>
      new Promise<{ ok: true; port: number } | { ok: false; error: string }>((resolve) => {
        const onError = (err: Error) => {
          server.off('listening', onListening);
          resolve({ ok: false, error: err.message });
        };
        const onListening = () => {
          server.off('error', onError);
          const addr = server.address();
          const actualPort = addr && typeof addr === 'object' ? addr.port : port;
          resolve({ ok: true, port: actualPort });
        };
        server.once('error', onError);
        server.once('listening', onListening);
        server.listen(port, '0.0.0.0');
      });

    return tryBind(this.preferredPort).then((first) => {
      if (first.ok || this.preferredPort === 0) return first;
      return tryBind(0);
    });
  }

  private hostInfo(): ConnectHostInfo {
    return {
      protocolVersion: CONNECT_PROTOCOL_VERSION,
      deviceId: this.config.deviceId,
      deviceName: this.config.deviceName,
      platform: 'pc',
      appVersion: this.appVersion,
      port: this.boundPort,
      pairedClientsCount: this.config.pairedClients.length,
    };
  }

  private pairClient(
    remoteIp: string,
    req: Partial<ConnectPairRequest>,
  ): { ok: true; value: ConnectPairResponse } | { ok: false; status: number; err: ConnectApiError } {
    const clientId = typeof req.clientId === 'string' ? req.clientId.trim() : '';
    if (!clientId) {
      return { ok: false, status: 400, err: { error: 'invalid_request', message: 'Missing clientId.' } };
    }

    const now = Date.now();
    const attempts = (this.failures.get(remoteIp) ?? []).filter((t) => now - t < PAIR_WINDOW_MS);
    this.failures.set(remoteIp, attempts);
    if (attempts.length >= MAX_PAIR_FAILURES) {
      return {
        ok: false,
        status: 429,
        err: { error: 'rate_limited', message: 'Too many failed PIN attempts. Wait a minute and try again.' },
      };
    }

    if (!isValidPin(this.config.pin)) {
      return {
        ok: false,
        status: 503,
        err: { error: 'pairing_unavailable', message: 'Pairing PIN is not initialized.' },
      };
    }

    const submittedPin = typeof req.pin === 'string' ? req.pin.replace(/[^0-9]/g, '') : '';
    if (!constantTimeEqual(submittedPin, this.config.pin)) {
      attempts.push(now);
      return { ok: false, status: 401, err: { error: 'invalid_pin', message: 'Incorrect pairing PIN.' } };
    }

    const token = generateToken();
    const clientName =
      typeof req.clientName === 'string' && req.clientName.trim() ? req.clientName.trim().slice(0, 64) : 'Android Phone';
    const platform = typeof req.platform === 'string' && req.platform.trim() ? req.platform.trim() : 'android';
    const paired: PairedClient = {
      clientId,
      clientName,
      platform,
      token,
      pairedAtMs: now,
    };

    const revokedTokens = this.config.pairedClients.filter((c) => c.clientId === clientId).map((c) => c.token);
    const nextConfig: ConnectConfig = {
      ...this.config,
      pairedClients: [...this.config.pairedClients.filter((c) => c.clientId !== clientId), paired],
    };

    const saveErr = saveConfig(this.configDir, nextConfig);
    if (saveErr) {
      return { ok: false, status: 500, err: { error: 'storage_error', message: saveErr } };
    }

    this.config = nextConfig;
    this.failures.delete(remoteIp);
    this.disconnectTokens(revokedTokens);
    this.emitSnapshot();

    return {
      ok: true,
      value: {
        token,
        deviceId: this.config.deviceId,
        deviceName: this.config.deviceName,
        protocolVersion: CONNECT_PROTOCOL_VERSION,
      },
    };
  }

  private verifyToken(token: string | null): PairedClient | null {
    if (!token) return null;
    return this.config.pairedClients.find((c) => constantTimeEqual(c.token, token)) ?? null;
  }

  private isCredentialValid(clientId: string, token: string): boolean {
    if (!clientId || !token) return false;
    return this.config.pairedClients.some((c) => c.clientId === clientId && constantTimeEqual(c.token, token));
  }

  private disconnectTokens(tokens: readonly string[]): void {
    if (tokens.length === 0) return;
    for (const [id, session] of [...this.sessions.entries()]) {
      if (tokens.some((t) => constantTimeEqual(t, session.token))) {
        clearInterval(session.pingTimer);
        this.sessions.delete(id);
        session.ws.close(1008, 'Credential revoked');
      }
    }
  }

  private async handleHttp(req: IncomingMessage, res: ServerResponse): Promise<void> {
    const method = (req.method ?? 'GET').toUpperCase();
    let parsedUrl: URL;
    try {
      parsedUrl = new URL(req.url ?? '/', 'http://localhost');
    } catch {
      writeJson(res, 400, { error: 'invalid_request', message: 'Malformed request URL.' } satisfies ConnectApiError);
      return;
    }
    const path = parsedUrl.pathname;

    if (method === 'GET' && path === '/connect/info') {
      writeJson(res, 200, this.hostInfo());
      return;
    }

    if (method === 'POST' && path === '/connect/pair') {
      const read = await readLimitedBody(req, MAX_HTTP_BODY_BYTES);
      if (!read.ok) {
        writeJson(res, read.status, read.err);
        return;
      }
      let parsed: Partial<ConnectPairRequest>;
      try {
        parsed = JSON.parse(read.body) as Partial<ConnectPairRequest>;
      } catch {
        writeJson(res, 400, { error: 'invalid_json', message: 'Malformed pairing request.' } satisfies ConnectApiError);
        return;
      }
      const remoteIp = normalizeRemoteIp(req.socket.remoteAddress);
      const result = this.pairClient(remoteIp, parsed);
      if (result.ok) writeJson(res, 200, result.value);
      else writeJson(res, result.status, result.err);
      return;
    }

    writeJson(res, 404, { error: 'not_found', message: 'Unknown endpoint.' } satisfies ConnectApiError);
  }

  private handleUpgrade(req: IncomingMessage, socket: Socket, head: Buffer, expectedRunId: number): void {
    if (!this.running || this.runId !== expectedRunId) {
      writeHttpRejection(socket, 503, 'Service Unavailable', {
        error: 'not_running',
        message: 'Connect host is not running.',
      });
      return;
    }

    if ((req.method ?? '').toUpperCase() !== 'GET') {
      writeHttpRejection(socket, 405, 'Method Not Allowed', {
        error: 'method_not_allowed',
        message: 'Expected GET for WebSocket upgrade.',
      });
      return;
    }

    let parsedUrl: URL;
    try {
      parsedUrl = new URL(req.url ?? '/', 'http://localhost');
    } catch {
      writeHttpRejection(socket, 400, 'Bad Request', {
        error: 'invalid_request',
        message: 'Malformed request URL.',
      });
      return;
    }
    if (parsedUrl.pathname !== '/connect/ws') {
      writeHttpRejection(socket, 404, 'Not Found', {
        error: 'not_found',
        message: 'Unknown WebSocket endpoint.',
      });
      return;
    }

    const queryToken = parsedUrl.searchParams.get('token')?.trim() || null;
    const authHeader = typeof req.headers.authorization === 'string' ? req.headers.authorization.trim() : '';
    const bearerToken = /^bearer\s+(.+)$/i.exec(authHeader)?.[1]?.trim() || null;
    const paired = this.verifyToken(queryToken ?? bearerToken);

    if (!paired) {
      writeHttpRejection(socket, 401, 'Unauthorized', {
        error: 'unauthorized',
        message: 'Pairing token is invalid or revoked.',
      });
      return;
    }

    const sessionId = this.nextSessionId++;
    const remoteAddress = normalizeRemoteIp(socket.remoteAddress);
    const ws = ServerWebSocket.accept(req, socket, head, {
      onText: (text) => this.handleClientText(sessionId, expectedRunId, paired.clientId, paired.token, text),
      onClose: () => this.cleanupSession(sessionId),
    });
    if (!ws) return;

    const pingTimer = setInterval(() => {
      if (!this.running || this.runId !== expectedRunId || !this.isCredentialValid(paired.clientId, paired.token)) {
        ws.close(1008, 'Session expired');
        return;
      }
      if (!ws.ping()) ws.close(1006);
    }, WS_PING_INTERVAL_MS);

    const session: ActiveSession = {
      sessionId,
      client: {
        sessionId,
        clientId: paired.clientId,
        clientName: paired.clientName,
        platform: paired.platform,
        remoteAddress,
        connectedAtMs: Date.now(),
      },
      token: paired.token,
      ws,
      pingTimer,
    };

    this.sessions.set(sessionId, session);
    this.emitSnapshot();

    if (!ws.sendText(JSON.stringify(this.welcomeFrame()))) {
      this.cleanupSession(sessionId);
    }
  }

  private handleClientText(
    sessionId: number,
    expectedRunId: number,
    clientId: string,
    token: string,
    text: string,
  ): void {
    const session = this.sessions.get(sessionId);
    if (!session) return;
    if (!this.running || this.runId !== expectedRunId || !this.isCredentialValid(clientId, token)) {
      session.ws.close(1008, 'Credential revoked');
      return;
    }

    let frame: ConnectClientFrame;
    try {
      frame = JSON.parse(text) as ConnectClientFrame;
    } catch {
      return;
    }
    if (!frame || typeof frame.type !== 'string') return;

    if (frame.type === FRAME_PING) {
      const pong: ConnectServerFrame = {
        type: FRAME_PONG,
        serverMs: Date.now(),
        ...(typeof frame.clientMs === 'number' && Number.isFinite(frame.clientMs) ? { clientMs: frame.clientMs } : {}),
      };
      session.ws.sendText(JSON.stringify(pong));
      return;
    }

    if (frame.type === FRAME_SYNC) {
      session.ws.sendText(JSON.stringify(this.stateFrame()));
      session.ws.sendText(JSON.stringify(this.queueFrame()));
      return;
    }

    if (frame.type === FRAME_CONTROL) {
      const cmd = parseControlFrame(frame);
      if (cmd) this.onCommand?.(cmd, this.getPublishedWindow());
    }
  }

  private cleanupSession(sessionId: number): void {
    const session = this.sessions.get(sessionId);
    if (!session) return;
    clearInterval(session.pingTimer);
    this.sessions.delete(sessionId);
    this.emitSnapshot();
  }

  private broadcastFrame(frame: ConnectServerFrame): void {
    const encoded = JSON.stringify(frame);
    for (const [id, session] of [...this.sessions.entries()]) {
      if (!this.isCredentialValid(session.client.clientId, session.token)) {
        clearInterval(session.pingTimer);
        this.sessions.delete(id);
        session.ws.close(1008, 'Credential revoked');
        continue;
      }
      if (!session.ws.sendText(encoded)) {
        this.cleanupSession(id);
      }
    }
  }

  private welcomeFrame(): ConnectServerFrame {
    return {
      type: FRAME_WELCOME,
      deviceId: this.config.deviceId,
      deviceName: this.config.deviceName,
      serverMs: Date.now(),
      state: this.latestState,
      queue: this.latestQueue,
    };
  }

  private stateFrame(): ConnectServerFrame {
    return {
      type: FRAME_STATE,
      serverMs: Date.now(),
      state: this.latestState,
    };
  }

  private queueFrame(): ConnectServerFrame {
    return {
      type: FRAME_QUEUE,
      serverMs: Date.now(),
      queue: this.latestQueue,
    };
  }

  private emitSnapshot(): void {
    this.onSnapshot?.(this.snapshot());
  }
}

function arraysEqual(a: readonly string[] | null, b: readonly string[]): boolean {
  if (!a || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}
