import { create } from 'zustand';

export type SidePanel = 'up-next' | 'lyrics' | null;
export type ThemePreset = 'frosted' | 'oled' | 'indigo' | 'emerald' | 'amber';

interface UiState {
  /** The right-hand glass panel (report §7); one of Up Next or Lyrics at a time. */
  sidePanel: SidePanel;
  toggleSidePanel: (panel: Exclude<SidePanel, null>) => void;
  closeSidePanel: () => void;
  /** The full-screen player: artwork, controls and lyrics over the artwork's mesh (report §7). */
  fullScreen: boolean;
  setFullScreen: (open: boolean) => void;
  /** The sidebar as a drawer, below 484px where it's otherwise hidden. */
  drawerOpen: boolean;
  setDrawerOpen: (open: boolean) => void;
  /** The extension install banner, dismissed for this tab only. */
  installBannerDismissed: boolean;
  dismissInstallBanner: () => void;
  /** Collapsed sidebar (compact icon rail on desktop). */
  sidebarCollapsed: boolean;
  toggleSidebar: () => void;
  setSidebarCollapsed: (collapsed: boolean) => void;
  /** Visual theme preset. */
  theme: ThemePreset;
  setTheme: (theme: ThemePreset) => void;
  /** Glassmorphism specular highlights and depth blur. */
  glassMorphism: boolean;
  setGlassMorphism: (enabled: boolean) => void;
}

const BANNER_KEY = 'bitchord:install-banner-dismissed';
const SIDEBAR_COLLAPSED_KEY = 'hemu:sidebar-collapsed';
const THEME_KEY = 'hemu:theme-preset';
const GLASS_KEY = 'hemu:glassmorphism';

const initialTheme: ThemePreset = (typeof localStorage !== 'undefined' && (localStorage.getItem(THEME_KEY) as ThemePreset)) || 'frosted';
const initialGlass: boolean = typeof localStorage === 'undefined' || localStorage.getItem(GLASS_KEY) !== 'false';

if (typeof document !== 'undefined') {
  document.documentElement.setAttribute('data-theme', initialTheme);
  document.documentElement.setAttribute('data-glassmorphism', String(initialGlass));
}

export const useUi = create<UiState>()((set) => ({
  sidePanel: null,
  toggleSidePanel: (panel) => set((s) => ({ sidePanel: s.sidePanel === panel ? null : panel })),
  closeSidePanel: () => set({ sidePanel: null }),
  fullScreen: false,
  setFullScreen: (fullScreen) => set({ fullScreen }),
  drawerOpen: false,
  setDrawerOpen: (drawerOpen) => set({ drawerOpen }),
  installBannerDismissed: sessionStorage.getItem(BANNER_KEY) === '1',
  dismissInstallBanner: () => {
    sessionStorage.setItem(BANNER_KEY, '1');
    set({ installBannerDismissed: true });
  },
  sidebarCollapsed: localStorage.getItem(SIDEBAR_COLLAPSED_KEY) === '1',
  toggleSidebar: () =>
    set((s) => {
      const next = !s.sidebarCollapsed;
      try {
        localStorage.setItem(SIDEBAR_COLLAPSED_KEY, next ? '1' : '0');
      } catch {}
      return { sidebarCollapsed: next };
    }),
  setSidebarCollapsed: (sidebarCollapsed) => {
    try {
      localStorage.setItem(SIDEBAR_COLLAPSED_KEY, sidebarCollapsed ? '1' : '0');
    } catch {}
    set({ sidebarCollapsed });
  },
  theme: initialTheme,
  setTheme: (theme) => {
    try {
      localStorage.setItem(THEME_KEY, theme);
      document.documentElement.setAttribute('data-theme', theme);
    } catch {}
    set({ theme });
  },
  glassMorphism: initialGlass,
  setGlassMorphism: (glassMorphism) => {
    try {
      localStorage.setItem(GLASS_KEY, String(glassMorphism));
      document.documentElement.setAttribute('data-glassmorphism', String(glassMorphism));
    } catch {}
    set({ glassMorphism });
  },
}));

// For browser-driven tests, next to __bcPlayer.
if (import.meta.env.DEV) Object.assign(window, { __bcUi: useUi });
