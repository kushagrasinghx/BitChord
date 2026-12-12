import { create } from 'zustand';

export type SidePanel = 'up-next' | 'lyrics' | 'friends' | null;
export type FullScreenPanel = 'lyrics' | 'queue' | 'friends' | null;
export type FullScreenTheme = 'simple' | 'glassy';
export type ThemePreference = 'system' | 'light' | 'dark';
export type FullScreenPhase = 'closed' | 'opening' | 'open' | 'closing';

interface UiState {
  /** The right-hand glass panel (report §7); one of Up Next or Lyrics at a time. */
  sidePanel: SidePanel;
  toggleSidePanel: (panel: Exclude<SidePanel, null>) => void;
  closeSidePanel: () => void;
  /** The full-screen player: artwork, controls and lyrics over the artwork's mesh (report §7). */
  fullScreen: boolean;
  fullScreenPhase: FullScreenPhase;
  /** Full-screen backdrop style: 'simple' (colored mesh) or 'glassy' (frosted refractive glass). */
  fullScreenTheme: FullScreenTheme;
  setFullScreenTheme: (theme: FullScreenTheme) => void;
  /** Clean fullscreen mode hides telemetry, dims idle chrome, and reveals action pills on hover. */
  cleanFullScreen: boolean;
  setCleanFullScreen: (clean: boolean) => void;
  toggleCleanFullScreen: () => void;
  /** Remembered right-hand column in the full-screen player; closed by default. */
  fullScreenPanel: FullScreenPanel;
  setFullScreenPanel: (panel: FullScreenPanel) => void;
  setFullScreen: (open: boolean) => void;
  setFullScreenPhase: (phase: FullScreenPhase) => void;
  finishCloseFullScreen: () => void;
  /** The sidebar as a drawer, below 484px where it's otherwise hidden. */
  drawerOpen: boolean;
  setDrawerOpen: (open: boolean) => void;
  /** The extension install banner, dismissed for this tab only. */
  installBannerDismissed: boolean;
  dismissInstallBanner: () => void;
  /** Appearance: follows the OS ('system'), or forced 'light' / 'dark'. */
  theme: ThemePreference;
  setTheme: (theme: ThemePreference) => void;
  /** Open modals that push the underlying surface back. */
  modalDepth: number;
  pushModalDepth: () => void;
  popModalDepth: () => void;
  /** Audio Pipeline telemetry sheet opened from QualityBadge (miniplayer or full-screen). */
  audioPipelineOpen: boolean;
  setAudioPipelineOpen: (open: boolean) => void;
  /** Global Cmd+K / Ctrl+K command palette. */
  commandPaletteOpen: boolean;
  setCommandPaletteOpen: (open: boolean) => void;
  /** Monotonic token bumped by keyboard volume/mute shortcuts to briefly slide out the VolumeControl. */
  volumeRevealToken: number;
  revealVolume: () => void;
}

const BANNER_KEY = 'bitchord:install-banner-dismissed';
const THEME_KEY = 'bitchord:theme';
const FS_PANEL_KEY = 'bitchord:fs-panel';
const FS_THEME_KEY = 'bitchord:fs-theme';
const FS_CLEAN_KEY = 'bitchord:fs-clean';

function readInitialFsPanel(): FullScreenPanel {
  const saved = localStorage.getItem(FS_PANEL_KEY);
  return saved === 'lyrics' || saved === 'queue' || saved === 'friends' ? saved : null;
}

function readInitialFsTheme(): FullScreenTheme {
  const saved = localStorage.getItem(FS_THEME_KEY);
  return saved === 'glassy' ? 'glassy' : 'simple';
}
const darkMedia = window.matchMedia('(prefers-color-scheme: dark)');

function resolveTheme(pref: ThemePreference): 'light' | 'dark' {
  return pref === 'system' ? (darkMedia.matches ? 'dark' : 'light') : pref;
}

function applyTheme(pref: ThemePreference, animate: boolean) {
  const resolved = resolveTheme(pref);
  const current = document.documentElement.dataset.theme;
  if (current === resolved) return;
  const commit = () => {
    document.documentElement.dataset.theme = resolved;
  };
  if (animate && typeof document.startViewTransition === 'function' && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    document.startViewTransition(commit);
  } else {
    commit();
  }
}

function readInitialTheme(): ThemePreference {
  const saved = localStorage.getItem(THEME_KEY);
  const pref: ThemePreference = saved === 'light' || saved === 'dark' || saved === 'system' ? saved : 'dark';
  document.documentElement.dataset.theme = resolveTheme(pref);
  return pref;
}

export const useUi = create<UiState>()((set) => ({
  sidePanel: null,
  toggleSidePanel: (panel) => set((s) => ({ sidePanel: s.sidePanel === panel ? null : panel })),
  closeSidePanel: () => set({ sidePanel: null }),
  fullScreen: false,
  fullScreenPhase: 'closed',
  fullScreenTheme: readInitialFsTheme(),
  setFullScreenTheme: (fullScreenTheme) => {
    localStorage.setItem(FS_THEME_KEY, fullScreenTheme);
    set({ fullScreenTheme });
  },
  cleanFullScreen: localStorage.getItem(FS_CLEAN_KEY) !== '0',
  setCleanFullScreen: (cleanFullScreen) => {
    localStorage.setItem(FS_CLEAN_KEY, cleanFullScreen ? '1' : '0');
    set({ cleanFullScreen });
  },
  toggleCleanFullScreen: () =>
    set((s) => {
      const next = !s.cleanFullScreen;
      localStorage.setItem(FS_CLEAN_KEY, next ? '1' : '0');
      return { cleanFullScreen: next };
    }),
  fullScreenPanel: readInitialFsPanel(),
  setFullScreenPanel: (fullScreenPanel) => {
    if (fullScreenPanel) localStorage.setItem(FS_PANEL_KEY, fullScreenPanel);
    else localStorage.removeItem(FS_PANEL_KEY);
    set({ fullScreenPanel });
  },
  setFullScreen: (open) =>
    set((s) => {
      if (open) {
        if (s.fullScreenPhase === 'open' || s.fullScreenPhase === 'opening') return s;
        return { fullScreen: true, fullScreenPhase: 'opening' };
      }
      if (s.fullScreenPhase === 'closed' || s.fullScreenPhase === 'closing') return s;
      return { fullScreen: true, fullScreenPhase: 'closing' };
    }),
  setFullScreenPhase: (phase) => set({ fullScreenPhase: phase, fullScreen: phase !== 'closed' }),
  finishCloseFullScreen: () =>
    set((s) => (s.fullScreenPhase === 'closing' ? { fullScreenPhase: 'closed', fullScreen: false } : s)),
  drawerOpen: false,
  setDrawerOpen: (drawerOpen) => set({ drawerOpen }),
  installBannerDismissed: sessionStorage.getItem(BANNER_KEY) === '1',
  dismissInstallBanner: () => {
    sessionStorage.setItem(BANNER_KEY, '1');
    set({ installBannerDismissed: true });
  },
  theme: readInitialTheme(),
  setTheme: (theme) => {
    localStorage.setItem(THEME_KEY, theme);
    applyTheme(theme, true);
    set({ theme });
  },
  modalDepth: 0,
  pushModalDepth: () => set((s) => ({ modalDepth: s.modalDepth + 1 })),
  popModalDepth: () => set((s) => ({ modalDepth: Math.max(0, s.modalDepth - 1) })),
  audioPipelineOpen: false,
  setAudioPipelineOpen: (audioPipelineOpen) => set({ audioPipelineOpen }),
  commandPaletteOpen: false,
  setCommandPaletteOpen: (commandPaletteOpen) => set({ commandPaletteOpen }),
  volumeRevealToken: 0,
  revealVolume: () => set((s) => ({ volumeRevealToken: s.volumeRevealToken + 1 })),
}));

darkMedia.addEventListener('change', () => {
  if (useUi.getState().theme === 'system') applyTheme('system', true);
});

// For browser-driven tests, next to __bcPlayer.
if (import.meta.env.DEV) Object.assign(window, { __bcUi: useUi });
