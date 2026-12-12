import { create } from 'zustand';
import { getBridge } from '@/extension/bridge';
import { toast } from '@/state/toast';
import { addonName, addonsEditor, duplicateOf, identifyAddon, type AddonConfig } from './store';

export type AddonCapability = 'stream' | 'search' | 'metadata' | 'lyrics' | 'server';

export interface RegistryExtension {
  id: string;
  name: string;
  version: string;
  description: string;
  author: string;
  baseUrl: string | null;
  downloadUrl: string | null;
  iconUrl: string | null;
  sha256: string | null;
  runtime: 'http' | 'js' | 'python';
  packageType: 'http' | 'archive';
  capabilities: AddonCapability[];
  qualityTag: string | null;
  verified: boolean;
  homepage: string | null;
}

export interface AddonRepository {
  id: string;
  name: string;
  url: string;
  addedAt: number;
  lastFetchedAt: number;
  extensions: RegistryExtension[];
  error: string | null;
}

const REPOS_KEY = 'bitchord:addon-repos';

const VALID_CAPABILITIES = new Set<AddonCapability>(['stream', 'search', 'metadata', 'lyrics', 'server']);

function normalizeCapabilities(
  raw: unknown,
  context?: { name?: string; description?: string; packageType?: RegistryExtension['packageType'] },
): AddonCapability[] {
  const list = Array.isArray(raw) ? raw : typeof raw === 'string' ? raw.split(/[,\s]+/) : [];
  const out: AddonCapability[] = [];
  const push = (cap: AddonCapability) => {
    if (!out.includes(cap)) out.push(cap);
  };
  for (const item of list) {
    if (typeof item !== 'string') continue;
    const lower = item.trim().toLowerCase();
    if (lower === 'dl' || lower === 'download' || lower === 'downloader' || lower === 'download_provider' || lower === 'lossless' || lower === 'flac') {
      push('stream');
    } else if (lower === 'sp' || lower === 'search_provider') {
      push('search');
    } else if (lower === 'md' || lower === 'tags' || lower === 'metadata_provider') {
      push('metadata');
    } else if (lower === 'lrc' || lower === 'lyric' || lower === 'lyrics_provider') {
      push('lyrics');
    } else if (lower === 'api' || lower === 'proxy' || lower === 'http') {
      push('server');
    } else if (VALID_CAPABILITIES.has(lower as AddonCapability)) {
      push(lower as AddonCapability);
    }
  }
  if (!out.length) {
    push('stream');
    push('search');
  }
  const text = `${context?.name ?? ''} ${context?.description ?? ''}`;
  if (context?.packageType === 'http') push('server');
  if (/\b(metadata|catalog|tags?|id3|isrc|musicbrainz|discogs|artwork)\b/i.test(text)) push('metadata');
  if (/\b(lyrics?|lrc|synced|karaoke|genius|musixmatch)\b/i.test(text)) push('lyrics');
  return out;
}

function asStr(v: unknown, fallback = ''): string {
  return typeof v === 'string' ? v.trim() : typeof v === 'number' ? String(v) : fallback;
}

function isHttpUrl(url: string): boolean {
  if (!url) return false;
  try {
    const parsed = new URL(url);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:';
  } catch {
    return false;
  }
}

function parseExtensionEntry(raw: unknown): RegistryExtension | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const o = raw as Record<string, unknown>;
  const rawBaseUrl = asStr(o.baseUrl) || asStr(o.url) || asStr(o.endpoint);
  const rawDownloadUrl = asStr(o.download_url) || asStr(o.downloadUrl) || asStr(o.package_url) || asStr(o.packageUrl);
  const baseUrl = isHttpUrl(rawBaseUrl) ? rawBaseUrl : null;
  const downloadUrl = isHttpUrl(rawDownloadUrl) ? rawDownloadUrl : null;
  const name = asStr(o.displayName) || asStr(o.display_name) || asStr(o.name) || asStr(o.title);
  const id = asStr(o.id) || asStr(o.slug) || baseUrl || downloadUrl || asStr(o.name).toLowerCase().replace(/[^a-z0-9]+/g, '-') || name.toLowerCase().replace(/[^a-z0-9]+/g, '-');
  if (!id || !name || (!baseUrl && !downloadUrl)) return null;

  const rawRuntime = asStr(o.runtime).toLowerCase();
  const runtime: RegistryExtension['runtime'] =
    rawRuntime === 'python' ? 'python' : downloadUrl && !baseUrl ? 'js' : 'http';
  const packageType: RegistryExtension['packageType'] = downloadUrl && !baseUrl ? 'archive' : 'http';
  const rawIcon = asStr(o.icon_url) || asStr(o.iconUrl) || asStr(o.icon);
  const rawHome = asStr(o.homepage) || asStr(o.repo) || asStr(o.repository) || asStr(o.source_url);
  const description = asStr(o.description, 'Community lossless & metadata provider');

  return {
    id,
    name,
    version: asStr(o.version, '1.0.0'),
    description,
    author: asStr(o.author, 'Community'),
    baseUrl,
    downloadUrl,
    iconUrl: isHttpUrl(rawIcon) ? rawIcon : null,
    sha256: asStr(o.sha256) || null,
    runtime,
    packageType,
    capabilities: normalizeCapabilities(o.capabilities ?? o.resources ?? o.type ?? o.types ?? o.category, {
      name,
      description,
      packageType,
    }),
    qualityTag: asStr(o.qualityTag) || asStr(o.quality) || null,
    verified: o.verified === true,
    homepage: isHttpUrl(rawHome) ? rawHome : null,
  };
}

export function parseRegistryJson(raw: unknown, repoUrl: string): { name: string; extensions: RegistryExtension[] } {
  const rawList = Array.isArray(raw)
    ? raw
    : raw && typeof raw === 'object'
      ? ((raw as Record<string, unknown>).extensions ??
          (raw as Record<string, unknown>).addons ??
          (raw as Record<string, unknown>).plugins ??
          (raw as Record<string, unknown>).packages)
      : null;
  if (!Array.isArray(rawList)) throw new Error('Registry JSON must contain an "extensions" array');
  const extensions = rawList.map(parseExtensionEntry).filter((x): x is RegistryExtension => x !== null);
  let fallbackName = 'Community Repository';
  try {
    fallbackName = new URL(repoUrl).hostname;
  } catch {
    // Keep default.
  }
  const objName = raw && typeof raw === 'object' && !Array.isArray(raw) ? asStr((raw as Record<string, unknown>).name) : '';
  return {
    name: objName || fallbackName,
    extensions,
  };
}

export function parseExtensionPackage(rawText: string): RegistryExtension {
  let parsed: unknown;
  try {
    parsed = JSON.parse(rawText);
  } catch {
    throw new Error('Extension file is not valid JSON');
  }
  const entry = parseExtensionEntry(parsed);
  if (!entry) {
    throw new Error('Extension package must include "name", "baseUrl" (http/https), and "id"');
  }
  return entry;
}

export function compareVersions(a: string, b: string): number {
  const pa = a.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const pb = b.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const da = pa[i] ?? 0;
    const db = pb[i] ?? 0;
    if (da > db) return 1;
    if (da < db) return -1;
  }
  return 0;
}

function loadRepos(): AddonRepository[] {
  if (typeof localStorage === 'undefined') return [];
  try {
    const raw = JSON.parse(localStorage.getItem(REPOS_KEY) ?? '[]');
    return Array.isArray(raw) ? (raw as AddonRepository[]) : [];
  } catch {
    return [];
  }
}

function saveRepos(repos: AddonRepository[]): void {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(REPOS_KEY, JSON.stringify(repos));
  } catch {
    // Ignore storage quota errors.
  }
}

interface AddonRegistryState {
  repos: AddonRepository[];
  busy: boolean;
  addRepository: (url: string) => Promise<AddonRepository>;
  refreshRepository: (id: string) => Promise<void>;
  refreshAllRepositories: () => Promise<void>;
  removeRepository: (id: string) => void;
  installExtension: (ext: RegistryExtension) => Promise<AddonConfig>;
  installArchiveFile: (file: File) => Promise<AddonConfig>;
}

function arrayBufferToBase64(buffer: ArrayBuffer): string {
  const bytes = new Uint8Array(buffer);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  }
  return btoa(binary);
}

export const useAddonRegistry = create<AddonRegistryState>()((set, get) => ({
  repos: loadRepos(),
  busy: false,

  async addRepository(rawUrl) {
    const url = rawUrl.trim();
    let parsedUrl: URL;
    try {
      parsedUrl = new URL(url);
    } catch {
      throw new Error('Enter a valid registry.json URL');
    }
    if (parsedUrl.protocol !== 'http:' && parsedUrl.protocol !== 'https:') {
      throw new Error('Repository URL must use http:// or https://');
    }
    if (get().repos.some((r) => r.url === url)) {
      throw new Error('This repository is already connected');
    }
    set({ busy: true });
    try {
      const res = await fetch(url, { headers: { Accept: 'application/json' } });
      if (!res.ok) throw new Error(`HTTP ${res.status} fetching registry`);
      const json: unknown = await res.json();
      const { name, extensions } = parseRegistryJson(json, url);
      const repo: AddonRepository = {
        id: crypto.randomUUID(),
        name,
        url,
        addedAt: Date.now(),
        lastFetchedAt: Date.now(),
        extensions,
        error: null,
      };
      const next = [...get().repos, repo];
      saveRepos(next);
      set({ repos: next });
      return repo;
    } finally {
      set({ busy: false });
    }
  },

  async refreshRepository(id) {
    const repo = get().repos.find((r) => r.id === id);
    if (!repo) return;
    set({ busy: true });
    try {
      const res = await fetch(repo.url, { headers: { Accept: 'application/json' } });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const json: unknown = await res.json();
      const { name, extensions } = parseRegistryJson(json, repo.url);
      const next = get().repos.map((r) =>
        r.id === id ? { ...r, name, extensions, lastFetchedAt: Date.now(), error: null } : r,
      );
      saveRepos(next);
      set({ repos: next });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      const next = get().repos.map((r) => (r.id === id ? { ...r, error: message } : r));
      saveRepos(next);
      set({ repos: next });
    } finally {
      set({ busy: false });
    }
  },

  async refreshAllRepositories() {
    for (const repo of get().repos) {
      await get().refreshRepository(repo.id);
    }
  },

  removeRepository(id) {
    const next = get().repos.filter((r) => r.id !== id);
    saveRepos(next);
    set({ repos: next });
  },

  async installExtension(ext) {
    let targetBaseUrl = ext.baseUrl;
    let fallbackName = ext.name;
    let fallbackQualityOptions: AddonConfig['qualityOptions'] = [];

    if (!targetBaseUrl) {
      if (ext.runtime === 'python') {
        throw new Error(`${ext.name} requires the Python runtime and cannot run in the JS extension host.`);
      }
      if (!ext.downloadUrl) {
        throw new Error(`${ext.name} does not provide a downloadable package or HTTP addon URL.`);
      }
      const bridge = getBridge();
      if (!bridge) {
        throw new Error('In-app .sflx installation requires the BitChord desktop app.');
      }
      const pkg = await bridge.call(
        'addon.installPackage',
        {
          id: ext.id,
          name: ext.name,
          version: ext.version,
          downloadUrl: ext.downloadUrl,
          sha256: ext.sha256,
          runtime: ext.runtime,
        },
        { timeoutMs: 45_000 },
      );
      targetBaseUrl = pkg.baseUrl;
      fallbackName = pkg.name || ext.name;
      fallbackQualityOptions = pkg.qualityOptions;
    }

    const existing = duplicateOf(targetBaseUrl) ?? undefined;
    let config: AddonConfig;
    try {
      config = await identifyAddon(targetBaseUrl, existing);
    } catch {
      config = {
        id: existing?.id ?? crypto.randomUUID(),
        label: fallbackName,
        baseUrl: targetBaseUrl.replace(/\/+$/, ''),
        enabled: true,
        qualityOptions: existing?.qualityOptions.length ? existing.qualityOptions : fallbackQualityOptions,
        pickedQuality: existing?.pickedQuality ?? null,
        bitchordAuth: existing?.bitchordAuth ?? false,
      };
    }
    if (existing) {
      addonsEditor.update(config);
      toast(`Updated ${addonName(config)}`);
    } else {
      addonsEditor.add(config);
      toast(`Installed ${addonName(config)}`);
    }
    return config;
  },

  async installArchiveFile(file) {
    const bridge = getBridge();
    if (!bridge) {
      throw new Error('In-app .sflx installation requires the BitChord desktop app.');
    }
    const baseName = file.name.replace(/\.(sflx|spotiflac-ext|zip)$/i, '') || 'extension';
    const archiveBase64 = arrayBufferToBase64(await file.arrayBuffer());
    const pkg = await bridge.call(
      'addon.installPackage',
      {
        id: baseName,
        name: baseName,
        archiveBase64,
        runtime: 'js',
      },
      { timeoutMs: 45_000 },
    );
    const existing = duplicateOf(pkg.baseUrl) ?? undefined;
    const config = await identifyAddon(pkg.baseUrl, existing).catch(
      (): AddonConfig => ({
        id: existing?.id ?? crypto.randomUUID(),
        label: pkg.name || baseName,
        baseUrl: pkg.baseUrl,
        enabled: true,
        qualityOptions: pkg.qualityOptions,
        pickedQuality: existing?.pickedQuality ?? null,
        bitchordAuth: false,
      }),
    );
    if (existing) {
      addonsEditor.update(config);
      toast(`Updated ${addonName(config)}`);
    } else {
      addonsEditor.add(config);
      toast(`Installed ${addonName(config)}`);
    }
    return config;
  },
}));
