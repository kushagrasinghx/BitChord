/**
 * The BitChord desktop app (web/desktop), when the page runs inside it: its
 * preload exposes `window.bitchordDesktop`. Null in an ordinary browser.
 */
export type WindowMaterial = 'none' | 'mica' | 'acrylic' | 'tabbed';

export interface DesktopPrefs {
  material: WindowMaterial;
  zoom: number;
  theme: 'system' | 'light' | 'dark';
}

export interface DesktopInfo {
  version: string;
  platform: string;
  /** The browser sign-in opens in (Brave, Chrome, Edge, Firefox…), or null when it falls back to a window here. */
  signInBrowser: string | null;
  /** Mica / Acrylic window backgrounds (Windows 11). */
  materials: boolean;
  prefs: DesktopPrefs;
  titleBar?: { height: number; controlsOnRight: boolean };
}

export interface BrowserChoice {
  /** Pass to signIn(); 'in-app' signs in inside a BitChord window instead. */
  id: string;
  name: string;
  isDefault: boolean;
}

export interface SignInStatus {
  service: 'google' | 'spotify';
  state: 'working' | 'done' | 'failed';
  message: string;
  browser?: string;
}

export type UpdateState =
  | { state: 'unconfigured' }
  | { state: 'idle' | 'checking' | 'current'; checkedAt?: number }
  | { state: 'downloading'; version: string; progress: number }
  | { state: 'ready'; version: string; notes: string }
  | { state: 'available'; version: string; notes: string; url: string }
  | { state: 'failed'; message: string };

export type MediaAction = 'previous' | 'toggle' | 'next' | 'pause' | 'alarm' | 'open-alarm';

export interface FeatureSettings {
  closeToTray: boolean;
  notifications: boolean;
  globalShortcuts: boolean;
  openAtLogin: boolean;
  alarm: Alarm;
  lyricsSize: number;
}

export interface Alarm {
  enabled: boolean;
  /** "HH:MM", 24-hour. */
  time: string;
  /** 0 = Sunday; empty is every day. */
  days: number[];
}

export type SleepTimer = { mode: 'off' } | { mode: 'minutes'; until: number } | { mode: 'track' };
export interface FeatureState {
  settings: FeatureSettings;
  sleep: SleepTimer;
}

interface DesktopApi {
  info(): Promise<DesktopInfo>;
  setPrefs(change: Partial<DesktopPrefs>): Promise<DesktopPrefs>;
  signIn(service: 'google' | 'spotify', browser?: string): Promise<void>;
  cancelSignIn(): Promise<void>;
  signOut(service: 'google' | 'spotify'): Promise<void>;
  browsers(): Promise<BrowserChoice[]>;
  lastSignIn(): Promise<SignInStatus | null>;
  onSignIn(listener: (status: SignInStatus) => void): () => void;
  reportPlayback(state: { playing: boolean; hasTrack: boolean; title: string; artist: string; artworkUrl: string }): void;
  features(): Promise<FeatureState>;
  setFeatures(change: Partial<FeatureSettings>): Promise<FeatureState>;
  setSleep(value: number | 'track' | 0): Promise<FeatureState>;
  miniPlayer(): void;
  lyricsOverlay?(): void;
  updateState?(): Promise<UpdateState>;
  checkUpdates?(): Promise<UpdateState>;
  installUpdate?(): void;
  onUpdate?(listener: (state: UpdateState) => void): () => void;
  reportLyric?(state: { line: string; next: string; progress: number; message?: string }): void;
  onLyricsActive?(listener: (active: boolean) => void): () => void;
  windowAction(action: 'minimize' | 'maximize' | 'close' | 'fullscreen'): void;
  onMedia(listener: (action: MediaAction) => void): () => void;
}

export const desktop: DesktopApi | null = (globalThis as { bitchordDesktop?: DesktopApi }).bitchordDesktop ?? null;
