/**
 * Shared wire contract and pure helpers for BitChord LAN Connect (Protocol v1).
 *
 * Speaks the exact same HTTP/WebSocket/mDNS protocol as BitChord Android's
 * `ConnectProtocol` (v1) so the Electron desktop app can be controlled over
 * local Wi-Fi or Tailscale VPN with zero audio streaming from phone to PC.
 */

export const CONNECT_PROTOCOL_VERSION = 1;
export const CONNECT_DEFAULT_PORT = 17420;
export const CONNECT_MDNS_SERVICE_TYPE = '_bitchord-connect._tcp.local.';
export const CONNECT_LINK_SCHEME = 'bitchord-connect';
export const CONNECT_MAX_QUEUE_ITEMS = 100;

export const FRAME_WELCOME = 'welcome';
export const FRAME_STATE = 'state';
export const FRAME_QUEUE = 'queue';
export const FRAME_PONG = 'pong';
export const FRAME_ERROR = 'error';

export const FRAME_PING = 'ping';
export const FRAME_SYNC = 'sync';
export const FRAME_CONTROL = 'control';

export const ACTION_PLAY = 'play';
export const ACTION_PAUSE = 'pause';
export const ACTION_TOGGLE_PLAY_PAUSE = 'togglePlayPause';
export const ACTION_SEEK = 'seek';
export const ACTION_NEXT = 'next';
export const ACTION_PREVIOUS = 'previous';
export const ACTION_SET_VOLUME = 'setVolume';
export const ACTION_SET_REPEAT = 'setRepeat';
export const ACTION_SET_SHUFFLE = 'setShuffle';
export const ACTION_LOAD_QUEUE = 'loadQueue';
export const ACTION_UPDATE_UPCOMING = 'updateUpcoming';
export const ACTION_JUMP_TO = 'jumpTo';
export const ACTION_STOP = 'stop';

export const REPEAT_OFF = 'OFF';
export const REPEAT_ONE = 'ONE';
export const REPEAT_ALL = 'ALL';

export type ConnectRepeatMode = typeof REPEAT_OFF | typeof REPEAT_ONE | typeof REPEAT_ALL;

export interface ConnectTrack {
  videoId: string;
  title: string;
  artist: string;
  albumName?: string | null;
  thumbnailUrl?: string | null;
  durationMs?: number | null;
  isVideo?: boolean;
  fromAutoplay?: boolean;
}

export interface ConnectHostInfo {
  protocolVersion: number;
  deviceId: string;
  deviceName: string;
  platform: string;
  appVersion: string;
  port: number;
  pairedClientsCount: number;
}

export interface ConnectPairRequest {
  pin: string;
  clientId: string;
  clientName: string;
  platform?: string;
}

export interface ConnectPairResponse {
  token: string;
  deviceId: string;
  deviceName: string;
  protocolVersion: number;
}

export interface ConnectApiError {
  error: string;
  message: string;
}

export interface ConnectPlaybackState {
  seq: number;
  queueSeq: number;
  queueIndex: number;
  track: ConnectTrack | null;
  isPlaying: boolean;
  isLoading: boolean;
  buffering: boolean;
  positionMs: number;
  anchorMs: number;
  durationMs: number;
  volume: number;
  repeatMode: ConnectRepeatMode;
  shuffle: boolean;
}

export interface ConnectQueueState {
  seq: number;
  index: number;
  items: ConnectTrack[];
  windowRev?: number;
}

export interface ConnectServerFrame {
  type: string;
  deviceId?: string;
  deviceName?: string;
  serverMs: number;
  clientMs?: number;
  state?: ConnectPlaybackState;
  queue?: ConnectQueueState;
  error?: string;
  message?: string;
}

export interface ConnectClientFrame {
  type: string;
  clientMs?: number;
  action?: string;
  positionMs?: number;
  volume?: number;
  repeatMode?: string;
  shuffle?: boolean;
  tracks?: ConnectTrack[];
  index?: number;
  videoId?: string;
  play?: boolean;
  windowRev?: number;
}

export interface PairedClient {
  clientId: string;
  clientName: string;
  platform: string;
  token: string;
  pairedAtMs: number;
}

/** Public view of a paired client sent to the renderer (never exposes bearer tokens). */
export interface PairedClientSummary {
  clientId: string;
  clientName: string;
  platform: string;
  pairedAtMs: number;
}

export interface ConnectedClient {
  sessionId: number;
  clientId: string;
  clientName: string;
  platform: string;
  remoteAddress: string;
  connectedAtMs: number;
}

export interface ConnectSnapshot {
  enabled: boolean;
  running: boolean;
  mdnsActive: boolean;
  port: number;
  deviceId: string;
  deviceName: string;
  pin: string;
  addresses: string[];
  pairingLink: string | null;
  pairedClients: PairedClientSummary[];
  connectedClients: ConnectedClient[];
  lastError: string | null;
}

export type ConnectCommand =
  | { action: 'play' }
  | { action: 'pause' }
  | { action: 'togglePlayPause' }
  | { action: 'stop' }
  | { action: 'seek'; positionMs: number }
  | { action: 'next' }
  | { action: 'previous' }
  | { action: 'setVolume'; volume: number }
  | { action: 'setRepeat'; repeatMode: ConnectRepeatMode }
  | { action: 'setShuffle'; shuffle: boolean }
  | {
      action: 'loadQueue';
      tracks: ConnectTrack[];
      index: number;
      positionMs: number;
      play: boolean;
      repeatMode?: ConnectRepeatMode;
    }
  | {
      action: 'updateUpcoming';
      tracks: ConnectTrack[];
      windowRev?: number;
    }
  | {
      action: 'jumpTo';
      videoId: string;
      index?: number;
      positionMs: number;
      play: boolean;
    };

/** Playback & queue report sent from the Electron renderer to the main-process Connect host. */
export interface ConnectPlaybackReport {
  tracks: ConnectTrack[];
  queueIndex: number;
  currentTrack: ConnectTrack | null;
  isPlaying: boolean;
  isLoading: boolean;
  buffering: boolean;
  positionMs: number;
  durationMs: number;
  volume: number;
  repeatMode: ConnectRepeatMode;
  shuffle: boolean;
}

/** Span of the full desktop queue last advertised to connected phones in ConnectQueueState. */
export interface PublishedWindow {
  revision: number;
  start: number;
  len: number;
  totalLen: number;
  currentIndex: number;
  currentId: string | null;
  windowIds: string[];
}

export interface ConnectActionResult<T = void> {
  ok: boolean;
  value?: T;
  error?: string;
}

export function isValidPin(pin: string): boolean {
  return pin.length >= 4 && pin.length <= 6 && /^[0-9]+$/.test(pin);
}

export function normalizeCustomPin(raw: string): string | null {
  const digits = raw.replace(/[^0-9]/g, '');
  return isValidPin(digits) ? digits : null;
}

export function normalizeRepeatMode(raw: string | undefined | null): ConnectRepeatMode {
  switch ((raw ?? '').trim().toUpperCase()) {
    case REPEAT_ONE:
      return REPEAT_ONE;
    case REPEAT_ALL:
      return REPEAT_ALL;
    default:
      return REPEAT_OFF;
  }
}

export function buildPairingLink(
  host: string,
  port: number,
  pin: string,
  deviceId: string,
  deviceName: string,
): string {
  let out = `${CONNECT_LINK_SCHEME}://pair?host=${encodeURIComponent(host)}&port=${port}`;
  if (pin) out += `&pin=${encodeURIComponent(pin)}`;
  if (deviceId) out += `&id=${encodeURIComponent(deviceId)}`;
  if (deviceName) out += `&name=${encodeURIComponent(deviceName)}`;
  return out;
}

export function sanitizeConnectTrack(raw: unknown): ConnectTrack | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const videoId = typeof obj.videoId === 'string' ? obj.videoId.trim() : '';
  if (!videoId) return null;
  const title = typeof obj.title === 'string' ? obj.title : '';
  const artist = typeof obj.artist === 'string' ? obj.artist : '';
  const albumName = typeof obj.albumName === 'string' && obj.albumName.trim() ? obj.albumName : null;
  const thumbnailUrl = typeof obj.thumbnailUrl === 'string' && obj.thumbnailUrl.trim() ? obj.thumbnailUrl : null;
  const durationMs =
    typeof obj.durationMs === 'number' && Number.isFinite(obj.durationMs) && obj.durationMs > 0
      ? Math.round(obj.durationMs)
      : null;
  return {
    videoId,
    title,
    artist,
    albumName,
    thumbnailUrl,
    durationMs,
    isVideo: obj.isVideo === true,
    fromAutoplay: obj.fromAutoplay === true,
  };
}

export function parseControlFrame(frame: ConnectClientFrame): ConnectCommand | null {
  switch (frame.action) {
    case ACTION_PLAY:
      return { action: 'play' };
    case ACTION_PAUSE:
      return { action: 'pause' };
    case ACTION_TOGGLE_PLAY_PAUSE:
      return { action: 'togglePlayPause' };
    case ACTION_STOP:
      return { action: 'stop' };
    case ACTION_SEEK: {
      const pos = typeof frame.positionMs === 'number' && Number.isFinite(frame.positionMs) ? Math.max(0, Math.round(frame.positionMs)) : 0;
      return { action: 'seek', positionMs: pos };
    }
    case ACTION_NEXT:
      return { action: 'next' };
    case ACTION_PREVIOUS:
      return { action: 'previous' };
    case ACTION_SET_VOLUME: {
      if (typeof frame.volume !== 'number' || !Number.isFinite(frame.volume)) return null;
      return { action: 'setVolume', volume: Math.min(1, Math.max(0, frame.volume)) };
    }
    case ACTION_SET_REPEAT:
      if (typeof frame.repeatMode !== 'string') return null;
      return { action: 'setRepeat', repeatMode: normalizeRepeatMode(frame.repeatMode) };
    case ACTION_SET_SHUFFLE:
      if (typeof frame.shuffle !== 'boolean') return null;
      return { action: 'setShuffle', shuffle: frame.shuffle };
    case ACTION_LOAD_QUEUE: {
      const rawTracks = Array.isArray(frame.tracks) ? frame.tracks : [];
      const tracks = rawTracks.map(sanitizeConnectTrack).filter((t): t is ConnectTrack => t !== null);
      if (tracks.length === 0) return null;
      const index =
        typeof frame.index === 'number' && Number.isFinite(frame.index) ? Math.max(0, Math.floor(frame.index)) : 0;
      const positionMs =
        typeof frame.positionMs === 'number' && Number.isFinite(frame.positionMs) ? Math.max(0, Math.round(frame.positionMs)) : 0;
      return {
        action: 'loadQueue',
        tracks,
        index,
        positionMs,
        play: frame.play !== false,
        ...(typeof frame.repeatMode === 'string' && { repeatMode: normalizeRepeatMode(frame.repeatMode) }),
      };
    }
    case ACTION_UPDATE_UPCOMING: {
      const rawTracks = Array.isArray(frame.tracks) ? frame.tracks : [];
      const tracks = rawTracks.map(sanitizeConnectTrack).filter((t): t is ConnectTrack => t !== null);
      const windowRev =
        typeof frame.windowRev === 'number' && Number.isFinite(frame.windowRev) && frame.windowRev >= 0
          ? Math.floor(frame.windowRev)
          : undefined;
      return { action: 'updateUpcoming', tracks, windowRev };
    }
    case ACTION_JUMP_TO: {
      const videoId = typeof frame.videoId === 'string' ? frame.videoId.trim() : '';
      const index =
        typeof frame.index === 'number' && Number.isFinite(frame.index) && frame.index >= 0
          ? Math.floor(frame.index)
          : undefined;
      if (!videoId && index === undefined) return null;
      const positionMs =
        typeof frame.positionMs === 'number' && Number.isFinite(frame.positionMs) ? Math.max(0, Math.round(frame.positionMs)) : 0;
      return {
        action: 'jumpTo',
        videoId,
        index,
        positionMs,
        play: frame.play !== false,
      };
    }
    default:
      return null;
  }
}

/** Slices a large queue to at most `maxItems` centered around `queueIndex` (15 items of history). */
export function computeQueueWindow<T>(
  items: readonly T[],
  queueIndex: number,
  maxItems = CONNECT_MAX_QUEUE_ITEMS,
): { start: number; items: T[]; adjustedIndex: number } {
  if (items.length <= maxItems) {
    return {
      start: 0,
      items: items.slice(),
      adjustedIndex: queueIndex >= 0 && queueIndex < items.length ? queueIndex : -1,
    };
  }
  const cur = queueIndex >= 0 ? queueIndex : 0;
  const start = Math.max(0, cur - 15);
  const sliced = items.slice(start, start + maxItems);
  const adjustedIndex = queueIndex >= 0 && queueIndex < items.length ? queueIndex - start : -1;
  return { start, items: sliced, adjustedIndex };
}

export function windowMatchesLive(liveVideoIds: readonly string[], win: PublishedWindow): boolean {
  if (win.totalLen !== liveVideoIds.length) return false;
  const winEnd = win.start + win.len;
  if (win.start < 0 || win.len < 0 || winEnd > liveVideoIds.length || win.len !== win.windowIds.length) {
    return false;
  }
  for (let i = 0; i < win.len; i++) {
    if (liveVideoIds[win.start + i] !== win.windowIds[i]) return false;
  }
  return true;
}

/**
 * Validates an `updateUpcoming` edit against the last advertised window and returns
 * the splice bounds `[curIndex + 1, winEnd)` when safe, or `null` when stale.
 */
export function validateUpcomingWindowEdit(
  liveVideoIds: readonly string[],
  curIndex: number,
  win: PublishedWindow | null,
  expectedRev: number | undefined,
): { replaceStart: number; replaceEnd: number } | null {
  if (!win) return null;
  if (expectedRev !== win.revision) return null;
  if (win.currentIndex !== curIndex || !windowMatchesLive(liveVideoIds, win)) return null;
  const curId = liveVideoIds[curIndex] ?? null;
  if (curId !== win.currentId) return null;
  const winEnd = win.start + win.len;
  if (curIndex < win.start || curIndex >= winEnd) return null;
  return { replaceStart: curIndex + 1, replaceEnd: winEnd };
}

/**
 * Resolves a `jumpTo` command whose optional `wireIndex` is in the published window's
 * index space. Rejects index-only requests if the live queue has diverged.
 */
export function resolveJumpTarget(
  liveVideoIds: readonly string[],
  win: PublishedWindow | null,
  videoId: string,
  wireIndex: number | undefined,
): number | null {
  if (!win) {
    if (!videoId) return null;
    const found = liveVideoIds.indexOf(videoId);
    return found >= 0 ? found : null;
  }
  const winStart = Math.min(Math.max(0, win.start), liveVideoIds.length);
  const winEnd = Math.min(Math.max(winStart, win.start + win.len), liveVideoIds.length);
  const mapped =
    wireIndex !== undefined && wireIndex >= 0 && winStart + wireIndex < winEnd ? winStart + wireIndex : null;

  if (!videoId) {
    return windowMatchesLive(liveVideoIds, win) ? mapped : null;
  }
  if (mapped !== null && liveVideoIds[mapped] === videoId) {
    return mapped;
  }
  for (let i = winStart; i < winEnd; i++) {
    if (liveVideoIds[i] === videoId) return i;
  }
  const anywhere = liveVideoIds.indexOf(videoId);
  return anywhere >= 0 ? anywhere : null;
}
