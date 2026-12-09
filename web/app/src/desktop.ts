import { useEffect } from 'react';
import { useMutation, useQuery } from '@tanstack/react-query';
import type {
  ConnectActionResult,
  ConnectCommand,
  ConnectPlaybackReport,
  ConnectSnapshot,
  PublishedWindow,
} from '@bitchord/shared/connect';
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
  maximize(): void;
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

export interface DesktopConnectApi {
  snapshot(): Promise<ConnectSnapshot | null>;
  setEnabled(enabled: boolean): Promise<ConnectActionResult<ConnectSnapshot>>;
  setDeviceName(name: string): Promise<ConnectActionResult<ConnectSnapshot>>;
  setCustomPin(pin: string): Promise<ConnectActionResult<ConnectSnapshot>>;
  regeneratePin(): Promise<ConnectActionResult<ConnectSnapshot>>;
  revokeClient(clientId: string): Promise<ConnectActionResult<ConnectSnapshot>>;
  refreshAddresses(): Promise<ConnectSnapshot | null>;
  publish(report: ConnectPlaybackReport): void;
  forceResync(): void;
  invalidateWindow(): void;
  onSnapshot(callback: (snapshot: ConnectSnapshot) => void): () => void;
  onCommand(callback: (payload: { command: ConnectCommand; window: PublishedWindow | null }) => void): () => void;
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
  connect?: DesktopConnectApi;
}

export const desktop: DesktopApi | null =
  typeof window !== 'undefined' ? ((window as { bitchordDesktop?: DesktopApi }).bitchordDesktop ?? null) : null;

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

const connectKey = ['desktop', 'connect'] as const;

export function useDesktopConnect() {
  const api = desktop?.connect;
  useEffect(() => {
    if (!api) return;
    return api.onSnapshot((snapshot) => {
      queryClient.setQueryData(connectKey, snapshot);
    });
  }, [api]);
  return useQuery({
    queryKey: connectKey,
    queryFn: () => api!.snapshot(),
    enabled: !!api,
    staleTime: Infinity,
  });
}

export function useConnectActions() {
  const api = desktop?.connect;
  const apply = (res: ConnectActionResult<ConnectSnapshot>) => {
    if (res.ok && res.value) queryClient.setQueryData(connectKey, res.value);
    return res;
  };
  return {
    setEnabled: useMutation({
      mutationFn: (enabled: boolean) => api!.setEnabled(enabled),
      onSuccess: apply,
    }),
    setDeviceName: useMutation({
      mutationFn: (name: string) => api!.setDeviceName(name),
      onSuccess: apply,
    }),
    setCustomPin: useMutation({
      mutationFn: (pin: string) => api!.setCustomPin(pin),
      onSuccess: apply,
    }),
    regeneratePin: useMutation({
      mutationFn: () => api!.regeneratePin(),
      onSuccess: apply,
    }),
    revokeClient: useMutation({
      mutationFn: (clientId: string) => api!.revokeClient(clientId),
      onSuccess: apply,
    }),
    refreshAddresses: useMutation({
      mutationFn: () => api!.refreshAddresses(),
      onSuccess: (snap) => {
        if (snap) queryClient.setQueryData(connectKey, snap);
      },
    }),
  };
}
