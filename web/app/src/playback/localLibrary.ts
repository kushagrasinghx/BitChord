import type { Track } from '@/data/music/types';

export const LOCAL_DB_NAME = 'bitchord-local';
export const LOCAL_STORE_NAME = 'tracks';
export const LOCAL_PREFIX = 'local:';

const SUPPORTED_EXTENSIONS = new Set([
  '.mp3',
  '.flac',
  '.m4a',
  '.aac',
  '.wav',
  '.ogg',
  '.opus',
  '.webm',
  '.alac',
  '.aiff',
]);

export interface LocalTrackRecord {
  id: string;
  videoId: string;
  title: string;
  artist: string;
  album: string | null;
  durationSec: number | null;
  mime: string;
  sizeBytes: number;
  addedAt: number;
  fileName: string;
}

interface StoredLocalTrack extends LocalTrackRecord {
  blob: Blob;
}

export function isLocalVideoId(videoId: string | null | undefined): boolean {
  return typeof videoId === 'string' && videoId.startsWith(LOCAL_PREFIX);
}

export function isSupportedAudioFile(fileName: string, mimeType?: string): boolean {
  if (mimeType && mimeType.toLowerCase().startsWith('audio/')) return true;
  const dot = fileName.lastIndexOf('.');
  if (dot < 0) return false;
  return SUPPORTED_EXTENSIONS.has(fileName.slice(dot).toLowerCase());
}

export function parseAudioFilename(fileName: string): { title: string; artist: string } {
  const dot = fileName.lastIndexOf('.');
  const base = (dot > 0 ? fileName.slice(0, dot) : fileName).replace(/_/g, ' ').trim();
  const dashMatch = base.match(/^(.+?)\s+[-–—]\s+(.+)$/);
  if (dashMatch) {
    const artist = dashMatch[1]!.trim();
    const title = dashMatch[2]!.trim();
    if (artist && title) return { artist, title };
  }
  return { artist: 'Local File', title: base || 'Untitled Audio' };
}

export function localRecordToTrack(record: LocalTrackRecord): Track {
  return {
    videoId: record.videoId,
    title: record.title,
    artists: [{ name: record.artist, id: null }],
    album: record.album ? { name: record.album, id: null } : null,
    durationSec: record.durationSec,
    explicit: false,
    thumbnail: null,
    index: null,
    plays: null,
  };
}

function openLocalDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') return Promise.resolve(null);
  return new Promise((resolve) => {
    const req = indexedDB.open(LOCAL_DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(LOCAL_STORE_NAME)) {
        db.createObjectStore(LOCAL_STORE_NAME, { keyPath: 'videoId' });
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => resolve(null);
  });
}

function makeLocalId(file: File): string {
  const safe = file.name.replace(/[^a-zA-Z0-9._-]/g, '_').slice(0, 48);
  return `${LOCAL_PREFIX}${file.size}-${file.lastModified}-${safe}`;
}

async function probeDurationSec(file: File): Promise<number | null> {
  if (typeof Audio === 'undefined' || typeof URL === 'undefined' || typeof URL.createObjectURL !== 'function') {
    return null;
  }
  return new Promise((resolve) => {
    const url = URL.createObjectURL(file);
    const audio = new Audio();
    let done = false;
    const finish = (val: number | null) => {
      if (done) return;
      done = true;
      URL.revokeObjectURL(url);
      audio.src = '';
      resolve(val);
    };
    const timer = setTimeout(() => finish(null), 1500);
    audio.preload = 'metadata';
    audio.onloadedmetadata = () => {
      clearTimeout(timer);
      finish(Number.isFinite(audio.duration) && audio.duration > 0 ? Math.round(audio.duration) : null);
    };
    audio.onerror = () => {
      clearTimeout(timer);
      finish(null);
    };
    audio.src = url;
  });
}

export async function importLocalFiles(files: FileList | File[]): Promise<LocalTrackRecord[]> {
  const list = Array.from(files).filter((f) => isSupportedAudioFile(f.name, f.type));
  if (!list.length) return [];
  const db = await openLocalDb();
  if (!db) return [];

  const records: StoredLocalTrack[] = [];
  for (const file of list) {
    const { title, artist } = parseAudioFilename(file.name);
    const videoId = makeLocalId(file);
    const durationSec = await probeDurationSec(file);
    records.push({
      id: videoId.slice(LOCAL_PREFIX.length),
      videoId,
      title,
      artist,
      album: null,
      durationSec,
      mime: file.type || 'audio/mpeg',
      sizeBytes: file.size,
      addedAt: Date.now(),
      fileName: file.name,
      blob: file,
    });
  }

  await new Promise<void>((resolve) => {
    const tx = db.transaction(LOCAL_STORE_NAME, 'readwrite');
    const store = tx.objectStore(LOCAL_STORE_NAME);
    for (const rec of records) store.put(rec);
    tx.oncomplete = () => resolve();
    tx.onerror = () => resolve();
  });

  return records.map(({ blob: _blob, ...meta }) => meta);
}

export async function listLocalTracks(): Promise<LocalTrackRecord[]> {
  const db = await openLocalDb();
  if (!db) return [];
  return new Promise((resolve) => {
    const tx = db.transaction(LOCAL_STORE_NAME, 'readonly');
    const req = tx.objectStore(LOCAL_STORE_NAME).getAll();
    req.onsuccess = () => {
      const rows = (req.result as StoredLocalTrack[] | undefined) ?? [];
      resolve(
        rows
          .map(({ blob: _blob, ...meta }) => meta)
          .sort((a, b) => b.addedAt - a.addedAt),
      );
    };
    req.onerror = () => resolve([]);
  });
}

const activeLocalUrls = new Map<string, string>();

export async function getLocalTrackBlobUrl(videoId: string): Promise<{ url: string; meta: LocalTrackRecord } | null> {
  if (!isLocalVideoId(videoId)) return null;
  const db = await openLocalDb();
  if (!db) return null;
  const stored = await new Promise<StoredLocalTrack | null>((resolve) => {
    const tx = db.transaction(LOCAL_STORE_NAME, 'readonly');
    const req = tx.objectStore(LOCAL_STORE_NAME).get(videoId);
    req.onsuccess = () => resolve((req.result as StoredLocalTrack | undefined) ?? null);
    req.onerror = () => resolve(null);
  });
  if (!stored) return null;
  const prev = activeLocalUrls.get(videoId);
  if (prev) URL.revokeObjectURL(prev);
  const url = URL.createObjectURL(stored.blob);
  activeLocalUrls.set(videoId, url);
  const { blob: _blob, ...meta } = stored;
  return { url, meta };
}

export async function removeLocalTrack(videoId: string): Promise<void> {
  const prev = activeLocalUrls.get(videoId);
  if (prev) {
    URL.revokeObjectURL(prev);
    activeLocalUrls.delete(videoId);
  }
  const db = await openLocalDb();
  if (!db) return;
  await new Promise<void>((resolve) => {
    const tx = db.transaction(LOCAL_STORE_NAME, 'readwrite');
    tx.objectStore(LOCAL_STORE_NAME).delete(videoId);
    tx.oncomplete = () => resolve();
    tx.onerror = () => resolve();
  });
}

export async function clearLocalTracks(): Promise<void> {
  for (const url of activeLocalUrls.values()) URL.revokeObjectURL(url);
  activeLocalUrls.clear();
  const db = await openLocalDb();
  if (!db) return;
  await new Promise<void>((resolve) => {
    const tx = db.transaction(LOCAL_STORE_NAME, 'readwrite');
    tx.objectStore(LOCAL_STORE_NAME).clear();
    tx.oncomplete = () => resolve();
    tx.onerror = () => resolve();
  });
}

// ---- WebDAV / NAS Library Streaming --------------------------------------------------

export const WEBDAV_PREFIX = 'webdav:';
const WEBDAV_SERVERS_KEY = 'bitchord:webdav-servers';
const WEBDAV_TRACKS_KEY = 'bitchord:webdav-tracks';

export interface WebDavServerConfig {
  id: string;
  name: string;
  baseUrl: string;
  username: string;
  password: string;
  lastScannedAt: number | null;
}

export interface WebDavTrackRecord {
  videoId: string;
  serverId: string;
  serverName: string;
  url: string;
  title: string;
  artist: string;
  album: string | null;
  mime: string;
  sizeBytes: number;
  fileName: string;
}

export function isWebDavVideoId(videoId: string | null | undefined): boolean {
  return typeof videoId === 'string' && videoId.startsWith(WEBDAV_PREFIX);
}

export function listWebDavServers(): WebDavServerConfig[] {
  try {
    const raw = JSON.parse(localStorage.getItem(WEBDAV_SERVERS_KEY) ?? '[]');
    return Array.isArray(raw) ? raw : [];
  } catch {
    return [];
  }
}

export function saveWebDavServer(server: WebDavServerConfig): void {
  const list = listWebDavServers();
  const idx = list.findIndex((s) => s.id === server.id);
  const next = idx >= 0 ? list.map((s, i) => (i === idx ? server : s)) : [...list, server];
  localStorage.setItem(WEBDAV_SERVERS_KEY, JSON.stringify(next));
}

export function removeWebDavServer(serverId: string): void {
  localStorage.setItem(WEBDAV_SERVERS_KEY, JSON.stringify(listWebDavServers().filter((s) => s.id !== serverId)));
  localStorage.setItem(WEBDAV_TRACKS_KEY, JSON.stringify(listWebDavTracks().filter((t) => t.serverId !== serverId)));
}

export function listWebDavTracks(): WebDavTrackRecord[] {
  try {
    const raw = JSON.parse(localStorage.getItem(WEBDAV_TRACKS_KEY) ?? '[]');
    return Array.isArray(raw) ? raw : [];
  } catch {
    return [];
  }
}

export function webDavRecordToTrack(record: WebDavTrackRecord): Track {
  return {
    videoId: record.videoId,
    title: record.title,
    artists: [{ name: record.artist, id: null }],
    album: record.album ? { name: record.album, id: null } : null,
    durationSec: null,
    explicit: false,
    thumbnail: null,
    index: null,
    plays: null,
  };
}

function basicAuthToken(username: string, password: string): string | null {
  if (!username && !password) return null;
  try {
    return btoa(unescape(encodeURIComponent(`${username}:${password}`)));
  } catch {
    return btoa(`${username}:${password}`);
  }
}

async function webDavPropfind(url: string, authToken: string | null): Promise<string> {
  const headers: Record<string, string> = {
    Depth: '1',
    'Content-Type': 'application/xml; charset=utf-8',
  };
  if (authToken) headers.Authorization = `Basic ${authToken}`;
  const body = `<?xml version="1.0" encoding="utf-8" ?><D:propfind xmlns:D="DAV:"><D:prop><D:displayname/><D:getcontentlength/><D:getcontenttype/><D:resourcetype/></D:prop></D:propfind>`;
  const { getBridge } = await import('@/extension/bridge');
  const bridge = getBridge();
  if (bridge) {
    const res = await bridge.call('webdav.request', { url, method: 'PROPFIND', headers, body });
    if (res.status >= 400) throw new Error(`WebDAV HTTP ${res.status}`);
    return res.body;
  }
  const res = await fetch(url, { method: 'PROPFIND', headers, body });
  if (!res.ok) throw new Error(`WebDAV HTTP ${res.status}`);
  return res.text();
}

function parsePropfindXml(xmlText: string, parentUrl: string): { files: { url: string; fileName: string; mime: string; sizeBytes: number }[]; dirs: string[] } {
  const doc = new DOMParser().parseFromString(xmlText, 'application/xml');
  const responses = Array.from(doc.getElementsByTagNameNS('*', 'response'));
  const parentPath = new URL(parentUrl).pathname.replace(/\/+$/, '');
  const files: { url: string; fileName: string; mime: string; sizeBytes: number }[] = [];
  const dirs: string[] = [];

  for (const node of responses) {
    const hrefEl = node.getElementsByTagNameNS('*', 'href')[0];
    const href = hrefEl?.textContent?.trim();
    if (!href) continue;
    let resolvedUrl: URL;
    try {
      resolvedUrl = new URL(href, parentUrl);
    } catch {
      continue;
    }
    const normPath = resolvedUrl.pathname.replace(/\/+$/, '');
    if (normPath === parentPath) continue;

    const isCollection = node.getElementsByTagNameNS('*', 'collection').length > 0 || href.endsWith('/');
    if (isCollection) {
      dirs.push(resolvedUrl.toString().endsWith('/') ? resolvedUrl.toString() : `${resolvedUrl.toString()}/`);
      continue;
    }

    const fileName = decodeURIComponent(normPath.split('/').pop() ?? '');
    if (!fileName) continue;
    const mime = node.getElementsByTagNameNS('*', 'getcontenttype')[0]?.textContent?.trim() || '';
    if (!isSupportedAudioFile(fileName, mime)) continue;
    const sizeText = node.getElementsByTagNameNS('*', 'getcontentlength')[0]?.textContent?.trim() ?? '0';
    const sizeBytes = Number.parseInt(sizeText, 10) || 0;
    files.push({
      url: resolvedUrl.toString(),
      fileName,
      mime: mime || 'audio/flac',
      sizeBytes,
    });
  }
  return { files, dirs };
}

export async function scanWebDavServer(server: WebDavServerConfig): Promise<WebDavTrackRecord[]> {
  const rootUrl = server.baseUrl.trim().replace(/\/+$/, '') + '/';
  const token = basicAuthToken(server.username, server.password);
  const visited = new Set<string>();
  const queue: { url: string; depth: number }[] = [{ url: rootUrl, depth: 0 }];
  const found: WebDavTrackRecord[] = [];

  while (queue.length > 0 && visited.size < 40) {
    const current = queue.shift()!;
    if (visited.has(current.url)) continue;
    visited.add(current.url);
    const xml = await webDavPropfind(current.url, token);
    const { files, dirs } = parsePropfindXml(xml, current.url);
    for (const file of files) {
      const { title, artist } = parseAudioFilename(file.fileName);
      const pathParts = new URL(file.url).pathname.split('/').filter(Boolean);
      const album = pathParts.length >= 2 ? decodeURIComponent(pathParts[pathParts.length - 2]!) : null;
      found.push({
        videoId: `${WEBDAV_PREFIX}${server.id}:${encodeURIComponent(file.url)}`,
        serverId: server.id,
        serverName: server.name,
        url: file.url,
        title,
        artist,
        album,
        mime: file.mime,
        sizeBytes: file.sizeBytes,
        fileName: file.fileName,
      });
    }
    if (current.depth < 2) {
      for (const dir of dirs) {
        if (!visited.has(dir)) queue.push({ url: dir, depth: current.depth + 1 });
      }
    }
  }

  saveWebDavServer({ ...server, lastScannedAt: Date.now() });
  const existingOther = listWebDavTracks().filter((t) => t.serverId !== server.id);
  localStorage.setItem(WEBDAV_TRACKS_KEY, JSON.stringify([...existingOther, ...found]));
  return found;
}

export function getWebDavStreamUrl(videoId: string): { url: string; meta: WebDavTrackRecord } | null {
  if (!isWebDavVideoId(videoId)) return null;
  const meta = listWebDavTracks().find((t) => t.videoId === videoId);
  if (!meta) return null;
  const server = listWebDavServers().find((s) => s.id === meta.serverId);
  const token = server ? basicAuthToken(server.username, server.password) : null;
  const parsed = new URL(meta.url);
  if (typeof window !== 'undefined' && (window as unknown as { bitchordDesktop?: unknown }).bitchordDesktop) {
    const proxiedUrl = new URL(`bitchord-media://${parsed.host}${parsed.pathname}${parsed.search}`);
    if (parsed.protocol === 'http:') proxiedUrl.searchParams.set('_bc_scheme', 'http');
    if (token) proxiedUrl.searchParams.set('_bc_auth', token);
    return { url: proxiedUrl.toString(), meta };
  }
  return { url: meta.url, meta };
}
