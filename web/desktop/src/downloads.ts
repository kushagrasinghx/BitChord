import { shell } from 'electron';
import { existsSync } from 'node:fs';
import { unlink, writeFile } from 'node:fs/promises';
import { basename, extname, join, normalize, relative, sep } from 'node:path';
import { ensureAppFolders } from './appPaths';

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
  return Boolean(
    rel && !rel.startsWith('..') && !rel.includes(`..${sep}`) && allowed.has(extname(target).toLowerCase()) && existsSync(target),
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

/** Deletes [path] from `BitChord/songs` along with matching lyrics and animated art sidecars. */
export async function deleteDownload(path: unknown): Promise<boolean> {
  if (typeof path !== 'string') return false;
  const target = normalize(path);
  if (!isInside(songsDir(), target, AUDIO_EXTENSIONS)) return false;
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
  return true;
}
