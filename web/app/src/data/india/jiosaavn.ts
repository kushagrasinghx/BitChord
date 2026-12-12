import { lyricsGet, urlWith } from '@/lyrics/http';
import { decodeEntities, plainLines, type Parsed } from '@/lyrics/parse';

const SAAVN_API = 'https://www.jiosaavn.com/api.php';

export interface JioSaavnSongHit {
  id: string;
  title: string;
  artist: string;
  album: string | null;
  year: string | null;
  language: string | null;
  durationSec: number;
  hasLyrics: boolean;
  artworkUrl: string | null;
}

interface RawSaavnSong {
  id?: string;
  title?: string;
  song?: string;
  album?: string;
  year?: string;
  language?: string;
  image?: string;
  more_info?: {
    duration?: string;
    has_lyrics?: string;
    album?: string;
    primary_artists?: string;
    singers?: string;
    music?: string;
    artistMap?: { primary_artists?: { name?: string }[] };
  };
  primary_artists?: string;
  singers?: string;
  has_lyrics?: string;
  duration?: string;
}

function norm(s: string): string {
  return decodeEntities(s)
    .toLowerCase()
    .replace(/\([^)]*\)|\[[^\]]*\]/g, ' ')
    .replace(/[^\p{L}\p{N}\s]/gu, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function upgradeArtwork(url: string | undefined): string | null {
  if (!url) return null;
  return url.replace(/-\d+x\d+\.(jpg|jpeg|png|webp)$/i, '-500x500.$1');
}

function parseJsonSafe(raw: string | null): Record<string, unknown> | null {
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as unknown;
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

export async function searchJioSaavnSongs(query: string, limit = 8): Promise<JioSaavnSongHit[]> {
  const clean = query.trim();
  if (!clean) return [];
  const url = urlWith(SAAVN_API, {
    __call: 'search.getResults',
    _format: 'json',
    _marker: '0',
    api_version: '4',
    ctx: 'web6dot0',
    n: String(limit),
    p: '1',
    q: clean,
  });
  const body = await lyricsGet(url, { route: 'extension' });
  const root = parseJsonSafe(body);
  const results = Array.isArray(root?.results) ? (root.results as RawSaavnSong[]) : [];

  return results
    .filter((r): r is RawSaavnSong & { id: string } => typeof r.id === 'string' && r.id.length > 0)
    .map((r) => {
      const info = r.more_info;
      const artistsFromMap = info?.artistMap?.primary_artists?.map((a) => a.name).filter(Boolean).join(', ');
      const artist = decodeEntities(
        artistsFromMap || info?.primary_artists || r.primary_artists || info?.singers || r.singers || info?.music || '',
      );
      const durationSec = Number(info?.duration ?? r.duration ?? 0) || 0;
      const hasLyrics = (info?.has_lyrics ?? r.has_lyrics) === 'true';
      return {
        id: r.id,
        title: decodeEntities(r.title || r.song || ''),
        artist,
        album: decodeEntities(info?.album || r.album || '') || null,
        year: r.year ?? null,
        language: r.language ?? null,
        durationSec,
        hasLyrics,
        artworkUrl: upgradeArtwork(r.image),
      };
    });
}

export async function fetchJioSaavnLyricsById(songId: string): Promise<Parsed | null> {
  if (!songId) return null;
  const url = urlWith(SAAVN_API, {
    __call: 'lyrics.getLyrics',
    _format: 'json',
    _marker: '0',
    api_version: '4',
    ctx: 'web6dot0',
    lyrics_id: songId,
  });
  const body = await lyricsGet(url, { route: 'extension' });
  const root = parseJsonSafe(body);
  const rawLyrics = typeof root?.lyrics === 'string' ? root.lyrics : null;
  if (!rawLyrics) return null;

  const text = decodeEntities(rawLyrics.replace(/<br\s*\/?>/gi, '\n').replace(/<[^>]+>/g, '')).trim();
  if (!text) return null;
  const lines = plainLines(text);
  return lines.length > 0 ? { lines, ttml: null } : null;
}

export async function findJioSaavnLyrics(title: string, artist: string, durationMs: number): Promise<Parsed | null> {
  const q = [title, artist].filter(Boolean).join(' ').trim();
  if (!q) return null;
  const hits = await searchJioSaavnSongs(q, 8);
  if (!hits.length) return null;

  const targetTitle = norm(title);
  const targetArtist = norm(artist);
  const durationSec = durationMs > 0 ? durationMs / 1000 : 0;

  let bestHit: JioSaavnSongHit | null = null;
  let bestScore = -1;

  for (const hit of hits) {
    if (!hit.hasLyrics) continue;
    const hTitle = norm(hit.title);
    const hArtist = norm(hit.artist);
    let score = 0;

    if (hTitle === targetTitle) score += 5;
    else if (hTitle.includes(targetTitle) || targetTitle.includes(hTitle)) score += 3;
    else continue;

    if (targetArtist && hArtist) {
      if (hArtist.includes(targetArtist) || targetArtist.includes(hArtist)) score += 3;
    }

    if (durationSec > 0 && hit.durationSec > 0) {
      const diff = Math.abs(durationSec - hit.durationSec);
      if (diff <= 4) score += 3;
      else if (diff <= 10) score += 1;
      else if (diff > 25) score -= 3;
    }

    if (score > bestScore) {
      bestScore = score;
      bestHit = hit;
    }
  }

  if (!bestHit || bestScore < 3) return null;
  return fetchJioSaavnLyricsById(bestHit.id);
}
