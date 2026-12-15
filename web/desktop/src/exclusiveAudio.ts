import { app, net } from 'electron';
import { existsSync } from 'node:fs';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { Readable } from 'node:stream';

/** Bit-Perfect is Windows-only (WASAPI Exclusive); macOS and Linux keep the shared Chromium output. */
export type ExclusiveBackend = 'wasapi' | 'none';

export interface ExclusiveCapabilities {
  platform: NodeJS.Platform;
  osName: string;
  backend: ExclusiveBackend;
  backendLabel: string;
  decoderLabel: string;
  supported: boolean;
  reason?: string;
}

export interface ExclusiveOutputDevice {
  id: string;
  name: string;
  kind: string;
  enumerator: string;
  isDefault: boolean;
  isExternal: boolean;
  isBluetooth?: boolean;
  defaultSampleRateHz: number;
  defaultChannels: number;
  defaultBitDepth: number;
}

export interface ExclusiveState {
  active: boolean;
  paused: boolean;
  ended: boolean;
  deviceLost: boolean;
  clockFlowing?: boolean;
  deviceId: string;
  deviceName: string;
  currentTimeSec: number;
  durationSec: number;
  sourceSampleRateHz: number;
  sourceBitDepth: number;
  sourceChannels: number;
  outputSampleRateHz: number;
  outputBitDepth: number;
  outputContainerBits: number;
  bufferFrames: number;
  latencyMs: number;
  error: string;
}

export interface ExclusiveStartOptions {
  url?: string;
  bytes?: Uint8Array;
  deviceId?: string | null;
  autoExternalOnly?: boolean;
  startSec?: number;
  paused?: boolean;
}

export interface ExclusiveStartResult {
  ok: boolean;
  error: string;
  fallbackReason?: string;
  state: ExclusiveState;
  /** Set when [ok]: hand it back to stopExclusivePlayback to stop this session and no later one. */
  session?: number;
}

export interface NativeWasapiModule {
  listDevices(): ExclusiveOutputDevice[];
  startAsync(options: {
    path?: string;
    bytes?: Uint8Array;
    deviceId?: string;
    startSec?: number;
    paused?: boolean;
  }): Promise<{ ok: boolean; error: string; state: ExclusiveState }>;
  pause(): void;
  resume(): void;
  seek(sec: number): void;
  stop(): void;
  stopAsync(): Promise<void>;
  getState(): ExclusiveState;
}

export const EMPTY_EXCLUSIVE_STATE: ExclusiveState = {
  active: false,
  paused: false,
  ended: false,
  deviceLost: false,
  clockFlowing: false,
  deviceId: '',
  deviceName: '',
  currentTimeSec: 0,
  durationSec: 0,
  sourceSampleRateHz: 0,
  sourceBitDepth: 0,
  sourceChannels: 0,
  outputSampleRateHz: 0,
  outputBitDepth: 0,
  outputContainerBits: 0,
  bufferFrames: 0,
  latencyMs: 0,
  error: '',
};

let nativeCache: NativeWasapiModule | null | undefined;
let capabilitiesCache: ExclusiveCapabilities | null = null;
let pollTimer: NodeJS.Timeout | null = null;
let stateListener: ((state: ExclusiveState) => void) | null = null;
let activeStreamProxy: Server | null = null;
let opSeq = 0;

function nativeFilenameForPlatform(platform: NodeJS.Platform): string | null {
  return platform === 'win32' ? 'wasapi_exclusive.node' : null;
}

function loadNativeAddon(): NativeWasapiModule | null {
  if (nativeCache !== undefined) return nativeCache;
  const addonFile = nativeFilenameForPlatform(process.platform);
  if (!addonFile) {
    nativeCache = null;
    return null;
  }

  const candidates = [join(__dirname, addonFile), join(__dirname, '..', 'out', addonFile)].map((p) =>
    p.includes('app.asar') ? p.replace('app.asar', 'app.asar.unpacked') : p,
  );

  const target = candidates.find((p) => existsSync(p));
  if (!target) {
    nativeCache = null;
    return null;
  }

  try {
    const req = createRequire(typeof __filename !== 'undefined' ? __filename : import.meta.url);
    nativeCache = req(target) as NativeWasapiModule;
    return nativeCache;
  } catch (error) {
    console.warn(`BitChord: failed to load native audio addon at ${target}:`, error);
    nativeCache = null;
    return null;
  }
}

export function detectExclusiveCapabilities(
  platform: NodeJS.Platform = process.platform,
  nativeAvailable = platform === process.platform ? loadNativeAddon() !== null : false,
): ExclusiveCapabilities {
  switch (platform) {
    case 'win32':
      return {
        platform,
        osName: 'Windows',
        backend: 'wasapi',
        backendLabel: 'WASAPI Exclusive',
        decoderLabel: 'Windows Media Foundation (Native)',
        supported: nativeAvailable,
        ...(nativeAvailable ? {} : { reason: 'Native WASAPI Exclusive module (wasapi_exclusive.node) is not built' }),
      };
    default:
      return {
        platform,
        osName: platform,
        backend: 'none',
        backendLabel: 'Unsupported OS',
        decoderLabel: 'Unavailable',
        supported: false,
        reason: 'Bit-Perfect output is only available on Windows (WASAPI Exclusive)',
      };
  }
}

/** Auto-detects the OS native bit-perfect backend once and caches it in main-process memory. */
export function getExclusiveCapabilities(): ExclusiveCapabilities {
  if (!capabilitiesCache) {
    capabilitiesCache = detectExclusiveCapabilities(process.platform, loadNativeAddon() !== null);
  }
  return capabilitiesCache;
}

export function isExclusiveSupported(): boolean {
  return getExclusiveCapabilities().supported;
}

export function listExclusiveDevices(): ExclusiveOutputDevice[] {
  const mod = loadNativeAddon();
  if (!mod) return [];
  try {
    return mod.listDevices();
  } catch (error) {
    console.warn('BitChord: listExclusiveDevices failed:', error);
    return [];
  }
}

export function isBluetoothAudioDevice(
  device: Pick<ExclusiveOutputDevice, 'name' | 'enumerator' | 'isBluetooth'>,
): boolean {
  if (device.isBluetooth) return true;
  const enumerator = device.enumerator ?? '';
  const name = device.name ?? '';
  return /^bth/i.test(enumerator) || /bluetooth/i.test(enumerator) || /\bbluetooth\b/i.test(name) || /hands-free ag/i.test(name);
}

export function isBitPerfectEligibleDevice(
  device: Pick<ExclusiveOutputDevice, 'name' | 'enumerator' | 'isExternal' | 'isBluetooth'>,
): boolean {
  return Boolean(device.isExternal) && !isBluetoothAudioDevice(device);
}

/**
 * Chooses the best active external audio output (USB DAC, SPDIF, line out, external headphones).
 * Excludes built-in/laptop speakers and Bluetooth endpoints.
 * Prefers the active default device if it is external, otherwise selects the first external DAC/USB device.
 */
export function pickAutoExternalDevice(devices: ExclusiveOutputDevice[]): ExclusiveOutputDevice | null {
  const eligible = devices.filter(isBitPerfectEligibleDevice);
  const defaultExt = eligible.find((d) => d.isDefault);
  if (defaultExt) return defaultExt;
  const usbExt = eligible.find((d) => /usb/i.test(d.enumerator));
  if (usbExt) return usbExt;
  return eligible[0] ?? null;
}

/** Resolves the WASAPI endpoint to open, honoring [requestedId], Auto-External gating, and built-in/Bluetooth exclusion. */
export function resolveExclusiveTargetDevice(
  devices: ExclusiveOutputDevice[],
  requestedId: string | null | undefined,
  autoExternalOnly: boolean,
): { device: ExclusiveOutputDevice | null; reason?: string } {
  if (devices.length === 0) return { device: null, reason: 'No active Windows audio output devices found' };
  const cleanId = typeof requestedId === 'string' && requestedId.trim() ? requestedId.trim() : null;
  if (cleanId) {
    const exact = devices.find((d) => d.id === cleanId);
    if (!exact) return { device: null, reason: 'Selected external DAC / audio device is disconnected' };
    if (isBluetoothAudioDevice(exact)) {
      return { device: null, reason: 'Bit-Perfect output is not available on Bluetooth devices' };
    }
    if (!exact.isExternal) {
      return { device: null, reason: 'Bit-Perfect output is not available on built-in speakers' };
    }
    return { device: exact };
  }
  const defaultDev = devices.find((d) => d.isDefault);
  if (autoExternalOnly) {
    const ext = pickAutoExternalDevice(devices);
    if (!ext) {
      return {
        device: null,
        reason: defaultDev && isBluetoothAudioDevice(defaultDev)
          ? 'Bit-Perfect output is not available on Bluetooth devices'
          : 'No external speaker or USB DAC connected',
      };
    }
    return { device: ext };
  }
  if (defaultDev) {
    if (isBluetoothAudioDevice(defaultDev)) {
      return { device: null, reason: 'Bit-Perfect output is not available on Bluetooth devices' };
    }
    if (!defaultDev.isExternal) {
      return { device: null, reason: 'Bit-Perfect output is not available on built-in speakers' };
    }
    return { device: defaultDev };
  }
  const candidate = pickAutoExternalDevice(devices);
  if (!candidate) {
    return { device: null, reason: 'Bit-Perfect output is not available on built-in speakers' };
  }
  return { device: candidate };
}

function stopPolling(): void {
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function closeStreamProxy(): void {
  if (!activeStreamProxy) return;
  const server = activeStreamProxy;
  activeStreamProxy = null;
  try {
    server.closeAllConnections?.();
    server.close();
  } catch {
    // Ignore close errors.
  }
}

async function openLoopbackHttpProxy(remoteUrl: string): Promise<string> {
  closeStreamProxy();
  const userAgent = `BitChord/v${app.getVersion()} (desktop; ${process.platform})`;
  const server = createServer(async (req: IncomingMessage, res: ServerResponse) => {
    const abort = new AbortController();
    res.on('close', () => abort.abort());
    try {
      const headers: Record<string, string> = { 'User-Agent': userAgent };
      if (typeof req.headers.range === 'string') headers.Range = req.headers.range;
      const method = req.method === 'HEAD' ? 'HEAD' : 'GET';
      const upstream = await net.fetch(remoteUrl, {
        method,
        headers,
        credentials: 'omit',
        signal: abort.signal,
        bypassCustomProtocolHandlers: true,
      });
      const outHeaders: Record<string, string> = {};
      for (const name of ['content-type', 'content-length', 'content-range', 'accept-ranges']) {
        const v = upstream.headers.get(name);
        if (v) outHeaders[name] = v;
      }
      res.writeHead(upstream.status, outHeaders);
      if (method === 'HEAD' || !upstream.body) {
        res.end();
        return;
      }
      Readable.fromWeb(upstream.body as Parameters<typeof Readable.fromWeb>[0]).pipe(res);
    } catch {
      if (!res.headersSent) res.writeHead(502);
      res.end();
    }
  });

  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      server.removeListener('error', reject);
      resolve();
    });
  });
  activeStreamProxy = server;
  const addr = server.address();
  if (!addr || typeof addr === 'string') {
    closeStreamProxy();
    throw new Error('Failed starting local exclusive media proxy');
  }
  return `http://127.0.0.1:${addr.port}/audio`;
}

function startPolling(mod: NativeWasapiModule): void {
  stopPolling();
  pollTimer = setInterval(() => {
    try {
      const state = mod.getState();
      stateListener?.(state);
      if (!state.active || state.ended || state.deviceLost) {
        if (state.ended || state.deviceLost) {
          mod.stop();
          closeStreamProxy();
        }
        stopPolling();
      }
    } catch {
      stopPolling();
    }
  }, 50);
}

export function onExclusiveState(listener: (state: ExclusiveState) => void): void {
  stateListener = listener;
}

/**
 * Native start and stop run one at a time, in the order they were asked
 * for: they work on one global session, and two at once on libuv's pool
 * raced (a stale stop could kill the newer start, or two joins of one
 * thread end the process). [opSeq] still lets a queued start that a newer
 * request has overtaken give up without touching the hardware.
 */
let lifecycle: Promise<unknown> = Promise.resolve();
function serial<T>(op: () => Promise<T>): Promise<T> {
  const run = lifecycle.then(op, op);
  lifecycle = run.catch(() => undefined);
  return run;
}

const cancelled = (): ExclusiveStartResult => ({ ok: false, error: 'Cancelled by newer playback request', state: { ...EMPTY_EXCLUSIVE_STATE } });

export function startExclusivePlayback(options: ExclusiveStartOptions): Promise<ExclusiveStartResult> {
  const mySeq = ++opSeq;
  stopPolling();
  return serial(() => (mySeq === opSeq ? startNow(options, mySeq) : Promise.resolve(cancelled())));
}

async function startNow(options: ExclusiveStartOptions, mySeq: number): Promise<ExclusiveStartResult> {
  const mod = loadNativeAddon();
  const caps = getExclusiveCapabilities();
  if (!mod || !caps.supported) {
    return {
      ok: false,
      error: caps.reason ?? `Bit-Perfect output is unavailable on ${caps.osName}`,
      state: { ...EMPTY_EXCLUSIVE_STATE },
    };
  }

  const devices = listExclusiveDevices();
  const target = resolveExclusiveTargetDevice(devices, options.deviceId, options.autoExternalOnly !== false);
  if (!target.device) {
    await mod.stopAsync().catch(() => mod.stop());
    closeStreamProxy();
    const empty = { ...EMPTY_EXCLUSIVE_STATE };
    stateListener?.(empty);
    return {
      ok: false,
      error: target.reason ?? 'Target audio output unavailable',
      fallbackReason: target.reason,
      state: empty,
    };
  }

  let bytes: Uint8Array | undefined;
  if (options.bytes instanceof Uint8Array) bytes = options.bytes;
  else if (ArrayBuffer.isView(options.bytes)) {
    const view = options.bytes as ArrayBufferView;
    bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
  }

  await mod.stopAsync().catch(() => mod.stop());
  closeStreamProxy();
  if (mySeq !== opSeq) return cancelled();

  let sourcePath: string | undefined;
  if (!bytes && typeof options.url === 'string' && /^https?:\/\//i.test(options.url)) {
    sourcePath = await openLoopbackHttpProxy(options.url);
    if (mySeq !== opSeq) {
      closeStreamProxy();
      return cancelled();
    }
  }

  const res = await mod.startAsync({
    path: sourcePath,
    bytes,
    deviceId: target.device.id,
    startSec: typeof options.startSec === 'number' && Number.isFinite(options.startSec) ? options.startSec : 0,
    paused: Boolean(options.paused),
  });

  if (mySeq !== opSeq) {
    await mod.stopAsync().catch(() => mod.stop());
    closeStreamProxy();
    return cancelled();
  }

  if (!res.ok) closeStreamProxy();
  stateListener?.(res.state);
  if (res.ok) startPolling(mod);
  return { ...res, session: mySeq };
}

export function pauseExclusivePlayback(): void {
  const mod = loadNativeAddon();
  if (!mod) return;
  mod.pause();
  stateListener?.(mod.getState());
}

export function resumeExclusivePlayback(): void {
  const mod = loadNativeAddon();
  if (!mod) return;
  mod.resume();
  stateListener?.(mod.getState());
}

export function seekExclusivePlayback(sec: number): void {
  const mod = loadNativeAddon();
  if (!mod) return;
  mod.seek(Number.isFinite(sec) ? Math.max(0, sec) : 0);
  stateListener?.(mod.getState());
}

/**
 * Stops Bit-Perfect output. With [session] (a start's result), only that
 * session: a page letting go of a track it has moved on from must not stop
 * the one it moved on to.
 */
export function stopExclusivePlayback(session?: number): Promise<void> {
  if (session !== undefined && session !== opSeq) return Promise.resolve();
  opSeq++;
  stopPolling();
  return serial(async () => {
    const mod = loadNativeAddon();
    if (mod) await mod.stopAsync().catch(() => mod.stop());
    closeStreamProxy();
    stateListener?.({ ...EMPTY_EXCLUSIVE_STATE });
  });
}

export function disposeExclusiveSync(): void {
  opSeq++;
  stopPolling();
  const mod = loadNativeAddon();
  if (mod) mod.stop();
  closeStreamProxy();
}

/** Tests only: a stand-in for the native module, on any platform. */
export function useNativeAddonForTests(mod: NativeWasapiModule): void {
  nativeCache = mod;
  capabilitiesCache = { ...detectExclusiveCapabilities('win32', true), supported: true };
}

export function getExclusivePlaybackState(): ExclusiveState {
  const mod = loadNativeAddon();
  if (!mod) return { ...EMPTY_EXCLUSIVE_STATE };
  return mod.getState();
}
