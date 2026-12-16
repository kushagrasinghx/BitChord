import { shell } from 'electron';
import { createReadStream, existsSync } from 'node:fs';
import { readdir, readFile, stat, unlink, writeFile } from 'node:fs/promises';
import { basename, extname, isAbsolute, join, normalize, relative, sep } from 'node:path';
import { Readable } from 'node:stream';
import { ensureAppFolders } from './appPaths';
import { readEmbeddedCover, readMediaTags, type EmbeddedCover, type MediaFileTags } from './mediaTags';

/**
 * Saved songs land in `Music/BitChord/songs` and matching lyrics land in
 * `Music/BitChord/lyrics`. The page sends a name and bytes/text; filenames are
 * sanitised here and only files inside those folders can be revealed.
 */
const MAX_BYTES = 1024 * 1024 * 1024;
const MAX_LYRICS_BYTES = 8 * 1024 * 1024;
const MAX_ANIMATED_ART_BYTES = 128 * 1024 * 1024;
const AUDIO_EXTENSIONS = new Set(['.flac', '.m4a', '.mp3', '.opus', '.ogg', '.webm', '.wav', '.aac', '.alac', '.mp4']);
const LYRICS_EXTENSIONS = new Set(['.ttml', '.lrc']);
const ANIMATED_ART_EXTENSIONS = new Set(['.mp4', '.m4v', '.mov', '.webm', '.ts']);

function songsDir(): string {
  return join(ensureAppFolders(), 'songs');
}

function lyricsDir(): string {
  return join(ensureAppFolders(), 'lyrics');
}

function thumbnailsDir(): string {
  return join(ensureAppFolders(), 'thumbnails');
}

/** "AC/DC: Back in Black?" → "AC-DC- Back in Black", trimmed of what Windows refuses. */
export function cleanFileName(name: string): string {
  const cleaned = name
    .replace(/[\u0000-\u001f<>:"/\\|?*]+/g, '-')
    .replace(/[. ]+$/g, '')
    .trim()
    .slice(0, 150);
  return /^(con|prn|aux|nul|com\d|lpt\d)$/i.test(cleaned) || !cleaned ? 'Track' : cleaned;
}

/** Writes [bytes] as [name].[extension] into `BitChord/songs` and returns its full path, or null if refused. */
export async function saveDownload(name: unknown, extension: unknown, bytes: unknown): Promise<string | null> {
  if (typeof name !== 'string' || typeof extension !== 'string' || !(bytes instanceof Uint8Array)) return null;
  const ext = `.${extension.toLowerCase().replace(/[^a-z0-9]/g, '')}`;
  if (!AUDIO_EXTENSIONS.has(ext) || bytes.byteLength === 0 || bytes.byteLength > MAX_BYTES) return null;
  const dir = songsDir();
  const base = cleanFileName(name);
  let path = join(dir, base + ext);
  for (let n = 2; existsSync(path); n++) path = join(dir, `${base} (${n})${ext}`);
  await writeFile(path, bytes);
  return path;
}

/** Writes [content] as [name].[extension] (`.ttml` or `.lrc`) into `BitChord/lyrics`. */
export async function saveLyrics(name: unknown, extension: unknown, content: unknown): Promise<string | null> {
  if (typeof name !== 'string' || typeof extension !== 'string' || typeof content !== 'string') return null;
  const ext = `.${extension.toLowerCase().replace(/[^a-z0-9]/g, '')}`;
  if (!LYRICS_EXTENSIONS.has(ext) || !content.trim()) return null;
  const encoded = Buffer.from(content, 'utf8');
  if (encoded.byteLength > MAX_LYRICS_BYTES) return null;
  const dir = lyricsDir();
  const base = cleanFileName(name);
  const path = join(dir, base + ext);
  await writeFile(path, encoded);
  return path;
}

/** Writes [bytes] as [name].[extension] animated cover video into `BitChord/thumbnails`. */
export async function saveAnimatedArt(name: unknown, extension: unknown, bytes: unknown): Promise<string | null> {
  if (typeof name !== 'string' || typeof extension !== 'string' || !(bytes instanceof Uint8Array)) return null;
  const ext = `.${extension.toLowerCase().replace(/[^a-z0-9]/g, '')}`;
  if (!ANIMATED_ART_EXTENSIONS.has(ext) || bytes.byteLength === 0 || bytes.byteLength > MAX_ANIMATED_ART_BYTES) {
    return null;
  }
  const path = join(thumbnailsDir(), cleanFileName(name) + ext);
  await writeFile(path, bytes);
  return path;
}

function isInside(parent: string, target: string, allowed: Set<string>): boolean {
  const rel = relative(parent, target);
  // On Windows a path on another drive comes back from relative() absolute ("D:\\x.flac"), with no "..": refuse it.
  return Boolean(
    rel &&
      !isAbsolute(rel) &&
      !rel.startsWith('..') &&
      !rel.includes(`..${sep}`) &&
      allowed.has(extname(target).toLowerCase()) &&
      existsSync(target),
  );
}

/** Shows [path] in the file manager, if it's a saved song, lyrics, or animated art file; otherwise opens `BitChord/songs`. */
export function revealDownload(path: unknown): boolean {
  const songs = songsDir();
  const lyrics = lyricsDir();
  const thumbnails = thumbnailsDir();
  if (typeof path === 'string') {
    const target = normalize(path);
    if (
      isInside(songs, target, AUDIO_EXTENSIONS) ||
      isInside(lyrics, target, LYRICS_EXTENSIONS) ||
      isInside(thumbnails, target, ANIMATED_ART_EXTENSIONS)
    ) {
      shell.showItemInFolder(target);
      return true;
    }
  }
  void shell.openPath(songs);
  return false;
}

/** Whether [path] still points to an existing downloaded song inside `BitChord/songs`. */
export function downloadExists(path: unknown): boolean {
  if (typeof path !== 'string') return false;
  return isInside(songsDir(), normalize(path), AUDIO_EXTENSIONS);
}

export interface ListedDownloadFile {
  path: string;
  fileName: string;
  stem: string;
  ext: string;
  sizeBytes: number;
  mtimeMs: number;
  lyricsExt: 'ttml' | 'lrc' | null;
  animatedArtExt: string | null;
  title: string | null;
  artist: string | null;
  album: string | null;
  durationSec: number;
  hasCover: boolean;
  coverUrl: string | null;
}

export interface ResolvedLocalAudio {
  path: string;
  mime: string;
  sizeBytes: number;
}

const AUDIO_MIME_BY_EXT: Record<string, string> = {
  '.flac': 'audio/flac',
  '.m4a': 'audio/mp4',
  '.mp4': 'audio/mp4',
  '.aac': 'audio/aac',
  '.alac': 'audio/mp4',
  '.mp3': 'audio/mpeg',
  '.opus': 'audio/ogg',
  '.ogg': 'audio/ogg',
  '.webm': 'audio/webm',
  '.wav': 'audio/wav',
};

const THUMB_MIME_BY_EXT: Record<string, string> = {
  '.mp4': 'video/mp4',
  '.m4v': 'video/mp4',
  '.mov': 'video/quicktime',
  '.webm': 'video/webm',
  '.ts': 'video/mp2t',
};

function normMeta(value: string | null | undefined): string {
  return (value ?? '').trim().toLowerCase().replace(/\s+/g, ' ');
}

/** Validates and resolves a file inside a managed media directory for HTTP Range streaming. */
async function resolveLocalDirFile(
  dir: string,
  allowedExtensions: Set<string>,
  mimeByExt: Record<string, string>,
  fileName: unknown,
): Promise<ResolvedLocalAudio | null> {
  if (typeof fileName !== 'string' || !fileName || basename(fileName) !== fileName) return null;
  const target = normalize(join(dir, fileName));
  if (!isInside(dir, target, allowedExtensions)) return null;
  const info = await stat(target).catch(() => null);
  if (!info?.isFile()) return null;
  const ext = extname(fileName).toLowerCase();
  return {
    path: target,
    mime: mimeByExt[ext] ?? 'application/octet-stream',
    sizeBytes: info.size,
  };
}

/** Validates and resolves a downloaded audio file inside `BitChord/songs` for streaming playback. */
export function resolveLocalAudioFile(fileName: unknown): Promise<ResolvedLocalAudio | null> {
  return resolveLocalDirFile(songsDir(), AUDIO_EXTENSIONS, AUDIO_MIME_BY_EXT, fileName);
}

function parseByteRange(header: string, sizeBytes: number): { start: number; end: number } | 'unsatisfiable' | null {
  const match = /^bytes=(\d*)-(\d*)$/i.exec(header.trim());
  if (!match) return null;
  const [, rawStart, rawEnd] = match;
  if (!rawStart && !rawEnd) return null;

  let start: number;
  let end: number;
  if (!rawStart) {
    const suffix = Number(rawEnd);
    if (!Number.isFinite(suffix) || suffix <= 0) return 'unsatisfiable';
    start = Math.max(0, sizeBytes - suffix);
    end = sizeBytes - 1;
  } else {
    start = Number(rawStart);
    end = rawEnd ? Math.min(sizeBytes - 1, Number(rawEnd)) : sizeBytes - 1;
  }
  if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start >= sizeBytes || end < start) {
    return 'unsatisfiable';
  }
  return { start, end };
}

/** Serves a validated local file with HTTP 200/206 byte ranges and CORS headers. */
async function serveRangeRequest(
  request: Request,
  resolve: (fileName: string) => Promise<ResolvedLocalAudio | null>,
): Promise<Response> {
  const cors = {
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Expose-Headers': 'Content-Length, Content-Range, Content-Type, Accept-Ranges',
    'Accept-Ranges': 'bytes',
  };
  if (request.method === 'OPTIONS') {
    return new Response(null, {
      status: 204,
      headers: { ...cors, 'Access-Control-Allow-Methods': 'GET, HEAD', 'Access-Control-Allow-Headers': 'Range' },
    });
  }
  if (request.method !== 'GET' && request.method !== 'HEAD') {
    return new Response(null, { status: 405, headers: cors });
  }

  let fileName = '';
  try {
    fileName = decodeURIComponent(new URL(request.url).pathname.replace(/^\/+/, ''));
  } catch {
    return new Response(null, { status: 400, headers: cors });
  }
  const file = await resolve(fileName);
  if (!file) return new Response(null, { status: 404, headers: cors });

  const rangeHeader = request.headers.get('range');
  if (rangeHeader) {
    const parsed = parseByteRange(rangeHeader, file.sizeBytes);
    if (parsed === 'unsatisfiable') {
      return new Response(null, {
        status: 416,
        headers: { ...cors, 'Content-Range': `bytes */${file.sizeBytes}` },
      });
    }
    if (parsed) {
      const length = parsed.end - parsed.start + 1;
      const headers = {
        ...cors,
        'Content-Type': file.mime,
        'Content-Length': String(length),
        'Content-Range': `bytes ${parsed.start}-${parsed.end}/${file.sizeBytes}`,
      };
      if (request.method === 'HEAD') return new Response(null, { status: 206, headers });
      const body = Readable.toWeb(createReadStream(file.path, { start: parsed.start, end: parsed.end })) as ReadableStream;
      return new Response(body, { status: 206, headers });
    }
  }

  const headers = {
    ...cors,
    'Content-Type': file.mime,
    'Content-Length': String(file.sizeBytes),
  };
  if (request.method === 'HEAD') return new Response(null, { status: 200, headers });
  const body = Readable.toWeb(createReadStream(file.path)) as ReadableStream;
  return new Response(body, { status: 200, headers });
}

/** Handles `bitchord-local://track/<fileName>` with HTTP Range support and CORS headers. */
export function handleLocalAudioRequest(request: Request): Promise<Response> {
  return serveRangeRequest(request, resolveLocalAudioFile);
}

/** Handles `bitchord-thumb://track/<fileName>` for saved animated cover art videos. */
export function handleLocalThumbRequest(request: Request): Promise<Response> {
  return serveRangeRequest(request, (name) =>
    resolveLocalDirFile(thumbnailsDir(), ANIMATED_ART_EXTENSIONS, THUMB_MIME_BY_EXT, name),
  );
}

export interface AnimatedArtLookupQuery {
  songPath?: string | null;
  title?: string | null;
  artist?: string | null;
  album?: string | null;
}

export interface FoundAnimatedArt {
  fileName: string;
  ext: string;
  url: string;
}

interface IndexedThumb {
  fileName: string;
  fullPath: string;
  stem: string;
  ext: string;
  tags: MediaFileTags;
}

async function indexThumbnails(): Promise<IndexedThumb[]> {
  const dir = thumbnailsDir();
  const entries = await readdir(dir, { withFileTypes: true }).catch(() => []);
  const items = await Promise.all(
    entries.map(async (entry): Promise<IndexedThumb | null> => {
      if (!entry.isFile()) return null;
      const extDot = extname(entry.name).toLowerCase();
      if (!ANIMATED_ART_EXTENSIONS.has(extDot)) return null;
      const fullPath = join(dir, entry.name);
      const tags = await readMediaTags(fullPath);
      return {
        fileName: entry.name,
        fullPath,
        stem: basename(entry.name, extDot),
        ext: extDot.slice(1),
        tags,
      };
    }),
  );
  return items.filter((item): item is IndexedThumb => item !== null);
}

function matchAlbumThumb(thumbs: IndexedThumb[], album: string, artist: string): IndexedThumb | null {
  const wantAlbum = normMeta(album);
  if (!wantAlbum) return null;
  const wantArtist = normMeta(artist);
  const albumStem = normMeta(cleanFileName(album));
  const fullStem = artist ? normMeta(cleanFileName(`${artist} - ${album}`)) : '';

  let fallback: IndexedThumb | null = null;
  for (const item of thumbs) {
    const tagAlbum = normMeta(item.tags.album);
    const tagArtist = normMeta(item.tags.artist);
    const stemNorm = normMeta(item.stem);
    const albumMatches =
      tagAlbum === wantAlbum ||
      stemNorm === albumStem ||
      (fullStem !== '' && stemNorm === fullStem) ||
      stemNorm.endsWith(` - ${albumStem}`);
    if (!albumMatches) continue;
    if (wantArtist && (tagArtist === wantArtist || (fullStem !== '' && stemNorm === fullStem))) {
      return item;
    }
    fallback ??= item;
  }
  return fallback;
}

/** Looks up saved animated cover art by track stem or embedded/named album metadata in `BitChord/thumbnails`. */
export async function findAnimatedArt(query: unknown): Promise<FoundAnimatedArt | null> {
  if (!query || typeof query !== 'object') return null;
  const q = query as AnimatedArtLookupQuery;
  const thumbs = await indexThumbnails();
  if (!thumbs.length) return null;

  let songStem = '';
  let album = typeof q.album === 'string' ? q.album.trim() : '';
  let artist = typeof q.artist === 'string' ? q.artist.trim() : '';
  let title = typeof q.title === 'string' ? q.title.trim() : '';

  if (typeof q.songPath === 'string' && q.songPath) {
    const target = normalize(q.songPath);
    if (isInside(songsDir(), target, AUDIO_EXTENSIONS)) {
      songStem = normMeta(basename(target, extname(target)));
      const direct = thumbs.find((t) => normMeta(t.stem) === songStem);
      if (direct) {
        return {
          fileName: direct.fileName,
          ext: direct.ext,
          url: `bitchord-thumb://track/${encodeURIComponent(direct.fileName)}`,
        };
      }
      if (!album || !artist || !title) {
        const songTags = await readMediaTags(target);
        if (!album && songTags.album) album = songTags.album;
        if (!artist && songTags.artist) artist = songTags.artist;
        if (!title && songTags.title) title = songTags.title;
      }
    }
  }

  if (album) {
    const albumHit = matchAlbumThumb(thumbs, album, artist);
    if (albumHit) {
      return {
        fileName: albumHit.fileName,
        ext: albumHit.ext,
        url: `bitchord-thumb://track/${encodeURIComponent(albumHit.fileName)}`,
      };
    }
  }

  if (title) {
    const wantTitle = normMeta(title);
    const titleStem = normMeta(cleanFileName(title));
    const fullTitleStem = artist ? normMeta(cleanFileName(`${artist} - ${title}`)) : '';
    const titleHit = thumbs.find(
      (item) =>
        normMeta(item.tags.title) === wantTitle ||
        normMeta(item.stem) === titleStem ||
        (fullTitleStem !== '' && normMeta(item.stem) === fullTitleStem),
    );
    if (titleHit) {
      return {
        fileName: titleHit.fileName,
        ext: titleHit.ext,
        url: `bitchord-thumb://track/${encodeURIComponent(titleHit.fileName)}`,
      };
    }
  }

  return null;
}

/** Reads embedded cover art for a file inside `BitChord/songs`, guarding against path traversal. */
export async function readDownloadCover(fileName: unknown): Promise<EmbeddedCover | null> {
  if (typeof fileName !== 'string' || !fileName || basename(fileName) !== fileName) return null;
  const songs = songsDir();
  const target = normalize(join(songs, fileName));
  if (!isInside(songs, target, AUDIO_EXTENSIONS)) return null;
  return readEmbeddedCover(target);
}

/** Lists every audio file stored in `BitChord/songs` with embedded tags, duration, cover, and sidecar flags. */
export async function listDownloads(): Promise<ListedDownloadFile[]> {
  const songs = songsDir();
  const lyrics = lyricsDir();
  const [entries, thumbs] = await Promise.all([readdir(songs, { withFileTypes: true }).catch(() => []), indexThumbnails()]);
  const thumbByStem = new Map(thumbs.map((t) => [normMeta(t.stem), t]));
  const results = await Promise.all(
    entries.map(async (entry): Promise<ListedDownloadFile | null> => {
      if (!entry.isFile()) return null;
      const extDot = extname(entry.name).toLowerCase();
      if (!AUDIO_EXTENSIONS.has(extDot)) return null;
      const fullPath = join(songs, entry.name);
      const [info, tags] = await Promise.all([stat(fullPath).catch(() => null), readMediaTags(fullPath)]);
      if (!info) return null;
      const stem = basename(entry.name, extDot);
      const lyricsExt = existsSync(join(lyrics, `${stem}.ttml`))
        ? 'ttml'
        : existsSync(join(lyrics, `${stem}.lrc`))
          ? 'lrc'
          : null;
      const thumbMatch =
        thumbByStem.get(normMeta(stem)) ?? (tags.album ? matchAlbumThumb(thumbs, tags.album, tags.artist ?? '') : null);
      const animatedArtExt = thumbMatch?.ext ?? null;
      return {
        path: fullPath,
        fileName: entry.name,
        stem,
        ext: extDot.slice(1),
        sizeBytes: info.size,
        mtimeMs: info.mtimeMs,
        lyricsExt,
        animatedArtExt,
        title: tags.title,
        artist: tags.artist,
        album: tags.album,
        durationSec: tags.durationSec,
        hasCover: tags.hasCover,
        coverUrl: tags.hasCover ? `bitchord-cover://track/${encodeURIComponent(entry.name)}` : null,
      };
    }),
  );
  return results.filter((item): item is ListedDownloadFile => item !== null).sort((a, b) => b.mtimeMs - a.mtimeMs);
}

/** Reads sidecar lyrics (`.ttml` or `.lrc`) saved alongside a downloaded song in `BitChord/lyrics`. */
export async function readLyrics(songPath: unknown): Promise<{ ext: 'ttml' | 'lrc'; content: string } | null> {
  if (typeof songPath !== 'string' || !songPath) return null;
  const target = normalize(songPath);
  if (!isInside(songsDir(), target, AUDIO_EXTENSIONS)) return null;
  const stem = basename(target, extname(target));
  const lyrics = lyricsDir();
  for (const ext of ['ttml', 'lrc'] as const) {
    const sidecar = join(lyrics, `${stem}.${ext}`);
    if (!existsSync(sidecar)) continue;
    const content = await readFile(sidecar, 'utf8').catch(() => '');
    if (content.trim()) return { ext, content };
  }
  return null;
}

/** Deletes [path] from `BitChord/songs` along with unshared lyrics and animated art sidecars. */
export async function deleteDownload(path: unknown): Promise<boolean> {
  if (typeof path !== 'string') return false;
  const target = normalize(path);
  if (!isInside(songsDir(), target, AUDIO_EXTENSIONS)) return false;
  const deletedTags = await readMediaTags(target).catch(() => null);
  await unlink(target);
  const stem = basename(target, extname(target));
  const removeSidecars = async (dir: string, extensions: Set<string>) => {
    for (const ext of extensions) {
      const sidecar = join(dir, stem + ext);
      if (existsSync(sidecar)) {
        await unlink(sidecar).catch(() => {});
      }
    }
  };
  await removeSidecars(lyricsDir(), LYRICS_EXTENSIONS);
  await removeSidecars(thumbnailsDir(), ANIMATED_ART_EXTENSIONS);

  // Clean up an album-shared animated cover only once no remaining song shares that album.
  const deletedAlbum = deletedTags?.album?.trim();
  if (deletedAlbum) {
    const songs = await readdir(songsDir(), { withFileTypes: true }).catch(() => []);
    let albumStillUsed = false;
    for (const entry of songs) {
      if (!entry.isFile() || !AUDIO_EXTENSIONS.has(extname(entry.name).toLowerCase())) continue;
      const tags = await readMediaTags(join(songsDir(), entry.name)).catch(() => null);
      if (tags?.album && normMeta(tags.album) === normMeta(deletedAlbum)) {
        albumStillUsed = true;
        break;
      }
    }
    if (!albumStillUsed) {
      const thumbs = await indexThumbnails();
      const shared = matchAlbumThumb(thumbs, deletedAlbum, deletedTags?.artist ?? '');
      if (shared) await unlink(shared.fullPath).catch(() => {});
    }
  }
  return true;
}
