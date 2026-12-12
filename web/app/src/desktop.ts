import { useMutation, useQuery } from '@tanstack/react-query';
import {
  BRIDGE_CHANNEL,
  BRIDGE_PROTOCOL,
  errorResponse,
  isBridgeRequest,
  type BridgeError,
  type BridgeResponse,
} from '@bitchord/shared/bridge';
import type { Track } from '@/data/music/types';
import type { QueueSource } from '@/playback/queue/timeline';
import { queryClient } from '@/lib/queryClient';

/**
 * The desktop app's own API (web/desktop/src/preload.ts), present only when
 * the site runs there. The bridge itself goes through window messages, as
 * with the extension; this is just the app's window behaviour.
 */
export interface DesktopSettings {
  /** Closing the window keeps BitChord running in the system tray (the menu bar on macOS). */
  closeToTray: boolean;
}

export interface SavedPlayback {
  accountId: string | null;
  track: Track;
  positionSec: number;
  durationSec: number;
  source: QueueSource | null;
  savedAt: number;
}

interface WindowControls {
  minimize(): void;
  /** Absent where the shell has no maximize verb (Native SDK 0.11.1). */
  maximize?(): void;
  close(): void;
}

interface DesktopWindow {
  state(): Promise<{ maximized: boolean; fullscreen: boolean }>;
  setFullScreen(on: boolean): Promise<boolean>;
  onStateChange?(callback: (state: { maximized: boolean; fullscreen: boolean }) => void): () => void;
}

export type ThumbarAction = 'toggleShuffle' | 'previous' | 'togglePlay' | 'next' | 'cycleRepeat';

export interface ThumbarState {
  hasTrack: boolean;
  playing: boolean;
  hasNext: boolean;
  shuffle: boolean;
  repeat: 'off' | 'all' | 'one';
}

interface DesktopApi {
  platform: string;
  settings: {
    get(): Promise<DesktopSettings>;
    set(change: Partial<DesktopSettings>): Promise<DesktopSettings>;
  };
  paths?: {
    root(): Promise<string>;
  };
  downloads?: {
    /** Saves into Music/BitChord/downloads; the full path, or null when refused. */
    save(name: string, extension: string, bytes: Uint8Array): Promise<string | null>;
    /** Shows a saved file in the file manager (the folder, given null). */
    reveal(path: string | null): Promise<boolean>;
  };
  config?: {
    get(): Promise<Record<string, unknown>>;
    set(patch: Record<string, unknown>): Promise<Record<string, unknown>>;
  };
  playback?: {
    get(): Promise<SavedPlayback | null>;
    set(state: SavedPlayback): Promise<SavedPlayback | null>;
    saveNow(state: SavedPlayback): void;
    updateThumbar?(state: ThumbarState): void;
    onThumbarAction?(callback: (action: ThumbarAction) => void): () => void;
  };
  windowControls?: WindowControls;
  window?: DesktopWindow;
}

type NativeInvoke = (command: string, payload: unknown) => Promise<unknown>;

function zeroInvoke(): NativeInvoke | null {
  if (typeof window === 'undefined') return null;
  const zero = (window as { zero?: { invoke?: NativeInvoke } }).zero;
  if (!zero?.invoke) return null;
  const invoke = zero.invoke;
  return (command, payload) => invoke(command, payload);
}

/**
 * Calls a command on the Native SDK shell's JS bridge
 * (`window.zero.invoke`, web/desktop-native), resolving with the
 * unwrapped result. Null outside that shell (Electron, web, tests
 * without the bridge) so callers can fall back.
 */
export function nativeBridgeInvoke<T>(command: string, payload: unknown = null): Promise<T> | null {
  const invoke = zeroInvoke();
  return invoke ? (invoke(command, payload) as Promise<T>) : null;
}

export interface NativeAppInfo {
  name: string;
  version: string;
  id: string;
  webEngine: string;
  platform: string;
}

/** The Native shell's identity (`bitchord.appInfo`), or null outside it. */
export function nativeAppInfo(): Promise<NativeAppInfo> | null {
  return nativeBridgeInvoke<NativeAppInfo>('bitchord.appInfo');
}

interface BridgeCallResult {
  ok: boolean;
  result?: unknown;
  error?: BridgeError;
}

/**
 * The desktop app's half of the extension bridge relay (the role
 * web/desktop's preload plays for Electron): page window messages go
 * to the Native host over `bitchord.bridgeCall`, answers come back as
 * window messages. The host stub answers ping/loadSources and
 * errors everything else `unsupported` until the extension host lands.
 */
function installNativeBridgeRelay(invoke: NativeInvoke): void {
  window.addEventListener('message', (event: MessageEvent) => {
    // Opaque origins (zero://app) read "null" on location but "" on the event.
    if (event.source !== window || (event.origin !== location.origin && !(event.origin === '' && location.origin === 'null'))) return;
    if (!isBridgeRequest(event.data)) return;
    const request = event.data;
    // zero://app is an opaque origin ("null") in WebKitGTK: posts
    // addressed to it are never delivered, so replies go to "*"
    // (still confined to this window by the source check above).
    const replyOrigin = location.origin === 'null' ? '*' : location.origin;
    invoke('bitchord.bridgeCall', request)
      .then((raw) => {
        const inner = raw as BridgeCallResult | null;
        const response = (
          inner?.ok
            ? { channel: BRIDGE_CHANNEL, protocol: BRIDGE_PROTOCOL, direction: 'to-page', id: request.id, ok: true, result: inner.result }
            : {
                channel: BRIDGE_CHANNEL,
                protocol: BRIDGE_PROTOCOL,
                direction: 'to-page',
                id: request.id,
                ok: false,
                error: inner?.error ?? { code: 'internal', message: 'Native bridge unavailable' },
              }
        ) as BridgeResponse;
        window.postMessage(response, replyOrigin);
      })
      .catch((error: unknown) => window.postMessage(errorResponse(request.id, 'internal', String(error)), replyOrigin));
  });
}

/** Electron-style platform string, derived synchronously from the UA. */
function nativePlatform(): string {
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent : '';
  if (/Macintosh|Mac OS X/.test(ua)) return 'darwin';
  if (/Windows/.test(ua)) return 'win32';
  return 'linux';
}

const DOWNLOAD_CHUNK_BYTES = 256 * 1024;

/** Base64 of [bytes] in slices, so a whole download never hits the call stack. */
function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(binary);
}

/**
 * The DesktopApi over the Native shell's bridge (web/desktop-native).
 * Settings/config/playback/paths are served by the host's JSON file
 * stores; downloads stream over chunked bridge calls (begin/chunk/
 * commit, bridge messages are size-limited); windowControls drives the
 * frameless window's buttons (minimize/close everywhere, maximize on
 * Linux through the host's GTK toggle); the fullscreen `window` API
 * stays omitted, so the page falls back to DOM fullscreen.
 */
export function createNativeDesktopApi(invoke: NativeInvoke): DesktopApi {
  const call = <T>(command: string, payload: unknown = null): Promise<T> => invoke(command, payload) as Promise<T>;
  return {
    platform: nativePlatform(),
    settings: {
      get: () => call<DesktopSettings>('bitchord.settings.get'),
      set: (change) => call<DesktopSettings>('bitchord.settings.set', change),
    },
    paths: {
      root: () => call<string>('bitchord.paths.root'),
    },
    downloads: {
      save: async (name, extension, bytes) => {
        const begun = await call<{ id: string } | null>('bitchord.downloads.begin', { name, extension });
        if (!begun?.id) return null;
        try {
          for (let offset = 0; offset < bytes.byteLength; offset += DOWNLOAD_CHUNK_BYTES) {
            const chunk = bytes.subarray(offset, Math.min(offset + DOWNLOAD_CHUNK_BYTES, bytes.byteLength));
            const ack = await call<{ ok: boolean }>('bitchord.downloads.chunk', {
              id: begun.id,
              dataBase64: bytesToBase64(chunk),
            });
            if (!ack?.ok) throw new Error('download chunk refused');
          }
          return await call<string | null>('bitchord.downloads.commit', { id: begun.id });
        } catch {
          await call('bitchord.downloads.abort', { id: begun.id }).catch(() => undefined);
          return null;
        }
      },
      reveal: (path) => call<boolean>('bitchord.downloads.reveal', { path }),
    },
    config: {
      get: () => call<Record<string, unknown>>('bitchord.config.get'),
      set: (patch) => call<Record<string, unknown>>('bitchord.config.set', patch),
    },
    windowControls: {
      minimize: () => {
        void call('bitchord.window.minimize').catch(() => undefined);
      },
      // No SDK maximize verb; the host toggles it through GTK on Linux.
      ...(nativePlatform() === 'linux'
        ? {
            maximize: () => {
              void call('bitchord.window.maximize').catch(() => undefined);
            },
          }
        : {}),
      close: () => {
        void call('bitchord.window.close').catch(() => undefined);
      },
    },
    playback: {
      get: () => call<SavedPlayback | null>('bitchord.playback.get'),
      set: (state) => call<SavedPlayback | null>('bitchord.playback.set', state),
      saveNow: (state) => {
        void call('bitchord.playback.saveNow', state).catch(() => undefined);
      },
    },
  };
}

function nativeDesktopApi(): DesktopApi | null {
  const invoke = zeroInvoke();
  if (!invoke) return null;
  installNativeBridgeRelay(invoke);
  return createNativeDesktopApi(invoke);
}

export const desktop: DesktopApi | null =
  typeof window !== 'undefined' ? ((window as { bitchordDesktop?: DesktopApi }).bitchordDesktop ?? nativeDesktopApi()) : null;

const settingsKey = ['desktop', 'settings'] as const;

export function useDesktopSettings() {
  return useQuery({ queryKey: settingsKey, queryFn: () => desktop!.settings.get(), enabled: !!desktop, staleTime: Infinity });
}

export function useSetDesktopSettings() {
  return useMutation({
    mutationFn: (change: Partial<DesktopSettings>) => desktop!.settings.set(change),
    onMutate: (change) => {
      const before = queryClient.getQueryData<DesktopSettings>(settingsKey);
      if (before) queryClient.setQueryData(settingsKey, { ...before, ...change });
      return before;
    },
    onSuccess: (settings) => queryClient.setQueryData(settingsKey, settings),
    onError: (_error, _change, before) => before && queryClient.setQueryData(settingsKey, before),
  });
}
