import { create } from 'zustand';

export interface PlaylistFolder {
  id: string;
  section: string;
  name: string;
  keys: string[];
}

export type SidePanel = 'up-next' | 'lyrics' | null;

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
  /** The sidebar folded to a rail of icons (title bar button, Ctrl+\). */
  sidebarCollapsed: boolean;
  toggleSidebar: () => void;
  /** Sidebar sections folded shut with their disclosure chevron, by name. */
  foldedSections: Record<string, boolean>;
  toggleSection: (name: string) => void;
  /** Playlist folders in the sidebar, kept on this computer. Keys are 'yt:<id>' or 'sp:<id>'. */
  folders: PlaylistFolder[];
  addFolder: (section: string) => string;
  renameFolder: (id: string, name: string) => void;
  removeFolder: (id: string) => void;
  /** Moves a playlist into a folder, or out of every folder with null. */
  fileInFolder: (key: string, folderId: string | null) => void;
  /** The extension install banner, dismissed for this tab only. */
  installBannerDismissed: boolean;
  dismissInstallBanner: () => void;
}

const BANNER_KEY = 'bitchord:install-banner-dismissed';
const SIDEBAR_KEY = 'bitchord:sidebar';

function loadSidebar(): { collapsed: boolean; folded: Record<string, boolean> } {
  try {
    const saved = JSON.parse(localStorage.getItem(SIDEBAR_KEY) ?? '{}') as { collapsed?: boolean; folded?: Record<string, boolean> };
    return { collapsed: saved.collapsed === true, folded: saved.folded ?? {} };
  } catch {
    return { collapsed: false, folded: {} };
  }
}

function saveSidebar(collapsed: boolean, folded: Record<string, boolean>) {
  localStorage.setItem(SIDEBAR_KEY, JSON.stringify({ collapsed, folded }));
  document.documentElement.dataset.sidebar = collapsed ? 'collapsed' : 'expanded';
}

const FOLDERS_KEY = 'bitchord:folders';
function loadFolders(): PlaylistFolder[] {
  try {
    const saved = JSON.parse(localStorage.getItem(FOLDERS_KEY) ?? '[]');
    return Array.isArray(saved) ? saved : [];
  } catch {
    return [];
  }
}
const saveFolders = (folders: PlaylistFolder[]) => localStorage.setItem(FOLDERS_KEY, JSON.stringify(folders));

const sidebar = loadSidebar();
document.documentElement.dataset.sidebar = sidebar.collapsed ? 'collapsed' : 'expanded';

export const useUi = create<UiState>()((set) => ({
  sidePanel: null,
  toggleSidePanel: (panel) => set((s) => ({ sidePanel: s.sidePanel === panel ? null : panel })),
  closeSidePanel: () => set({ sidePanel: null }),
  fullScreen: false,
  setFullScreen: (fullScreen) => set({ fullScreen }),
  drawerOpen: false,
  setDrawerOpen: (drawerOpen) => set({ drawerOpen }),
  sidebarCollapsed: sidebar.collapsed,
  toggleSidebar: () =>
    set((s) => {
      saveSidebar(!s.sidebarCollapsed, s.foldedSections);
      return { sidebarCollapsed: !s.sidebarCollapsed };
    }),
  foldedSections: sidebar.folded,
  toggleSection: (name) =>
    set((s) => {
      const foldedSections = { ...s.foldedSections, [name]: !s.foldedSections[name] };
      saveSidebar(s.sidebarCollapsed, foldedSections);
      return { foldedSections };
    }),
  folders: loadFolders(),
  addFolder: (section) => {
    const id = `f${Date.now().toString(36)}`;
    set((s) => {
      const folders = [...s.folders, { id, section, name: 'New Folder', keys: [] }];
      saveFolders(folders);
      return { folders };
    });
    return id;
  },
  renameFolder: (id, name) =>
    set((s) => {
      const folders = s.folders.map((f) => (f.id === id ? { ...f, name: name.trim() || f.name } : f));
      saveFolders(folders);
      return { folders };
    }),
  removeFolder: (id) =>
    set((s) => {
      const folders = s.folders.filter((f) => f.id !== id);
      saveFolders(folders);
      return { folders };
    }),
  fileInFolder: (key, folderId) =>
    set((s) => {
      const folders = s.folders.map((f) => ({
        ...f,
        keys: f.id === folderId ? [...f.keys.filter((k) => k !== key), key] : f.keys.filter((k) => k !== key),
      }));
      saveFolders(folders);
      return { folders };
    }),
  installBannerDismissed: sessionStorage.getItem(BANNER_KEY) === '1',
  dismissInstallBanner: () => {
    sessionStorage.setItem(BANNER_KEY, '1');
    set({ installBannerDismissed: true });
  },
}));

// For browser-driven tests, next to __bcPlayer.
if (import.meta.env.DEV) Object.assign(window, { __bcUi: useUi });
