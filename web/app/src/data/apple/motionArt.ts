import { useQuery } from '@tanstack/react-query';
import { useSyncExternalStore } from 'react';
import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import { metered, useReducedMotion } from '@/data/spotify/canvas';
import { desktop } from '@/desktop';
import { lyricsGet, onGranted, urlWith } from '@/lyrics/http';
import { queryClient } from '@/lib/queryClient';
import { useDownloads } from '@/playback/downloadedStore';
import { obj, parse, str, type Json } from './artistPage';
import {
  albumIdOf,
  connectionSpeedTier,
  isCompilation,
  matches,
  motionUrls,
  ranked,
  songTerm,
  type AppleMotion,
  type ConnectionTier,
  type MotionQuality,
  type NetworkConnectionLike,
} from './motion';
import { appleWebToken } from './webToken';

export type { AppleMotion, ConnectionTier, MotionQuality };

export function isMotionQuality(value: unknown): value is MotionQuality {
  return value === 'auto' || value === 'high' || value === 'low';
}

interface NavigatorConnection extends NetworkConnectionLike {
  addEventListener?: (type: 'change', listener: () => void) => void;
  removeEventListener?: (type: 'change', listener: () => void) => void;
}

const navConnection = (): NavigatorConnection | undefined =>
  typeof navigator === 'undefined' ? undefined : (navigator as Navigator & { connection?: NavigatorConnection }).connection;

/** Live connection speed tier (`high` | `medium` | `low`) from the Network Information API. */
export function useConnectionTier(): ConnectionTier {
  return useSyncExternalStore(
    (onChange) => {
      const conn = navConnection();
      conn?.addEventListener?.('change', onChange);
      return () => conn?.removeEventListener?.('change', onChange);
    },
    () => connectionSpeedTier(navConnection()),
    () => 'high',
  );
}

/** What this page takes from Apple Music: the artist header, and the animated sleeves. */
export const useAppleSettings = create<{
  artistArt: boolean;
  motion: boolean;
  motionQuality: MotionQuality;
  setArtistArt: (on: boolean) => void;
  setMotion: (on: boolean) => void;
  setMotionQuality: (quality: MotionQuality) => void;
  hydrate: (patch: { artistArt?: boolean; motion?: boolean; motionQuality?: MotionQuality }) => void;
}>()(
  persist(
    (set) => ({
      artistArt: true,
      motion: true,
      motionQuality: 'auto',
      setArtistArt: (artistArt) => set({ artistArt }),
      setMotion: (motion) => set({ motion }),
      setMotionQuality: (motionQuality) => set({ motionQuality }),
      hydrate: (patch) => set((state) => ({ ...state, ...patch })),
    }),
    { name: 'bitchord:apple', version: 1 },
  ),
);

const AMP = 'https://amp-api.music.apple.com/v1/catalog';

/** Motion artwork is per storefront: the browser's region when it names one. */
const storefront = (() => {
  const region = typeof navigator === 'undefined' ? '' : (navigator.language.split('-')[1] ?? '');
  return /^[a-z]{2}$/i.test(region) ? region.toLowerCase() : 'us';
})();

/** An authenticated catalogue read, through the extension (Apple sends no CORS headers). */
async function catalog(path: string, params: Record<string, string | number>): Promise<Json | null> {
  const token = await appleWebToken();
  if (!token) throw new Error('Apple Music is out of reach');
  const body = await lyricsGet(urlWith(`${AMP}/${storefront}/${path}`, params), {
    route: 'extension',
    headers: { Authorization: `Bearer ${token}` },
  });
  if (body === null) throw new Error('Apple Music catalogue read failed');
  return obj(parse(body));
}

const hitsOf = (root: Json | null, type: string): Json[] =>
  ((obj(obj(root?.results)?.[type])?.data as Json[] | undefined) ?? []).filter((h): h is Json => !!obj(h));

/**
 * The motion artwork for a track (AppleMusicCanvas.search): a scored song
 * search, then the clip inline on the hit or on its album. Null when Apple has
 * none that clears the bar.
 */
export async function fetchTrackMotion(title: string, artist: string, album: string | null): Promise<AppleMotion | null> {
  const root = await catalog('search', {
    term: songTerm(title, artist, album),
    types: 'songs',
    limit: 10,
    extend: 'editorialVideo',
    include: 'albums',
  });
  for (const song of ranked(hitsOf(root, 'songs'), title, artist, album)) {
    const attributes = obj(song.attributes);
    const found = { title: str(attributes?.name) || null, artist: str(attributes?.artistName) || null, album: str(attributes?.albumName) || null };
    // Some searches carry the clip inline, which saves the album round trip.
    const inline = motionUrls(attributes?.editorialVideo);
    if (inline && matches(found, title, artist, album)) return inline;

    const albumId = albumIdOf(song);
    if (!albumId) continue;
    const record = obj(((await catalog(`albums/${albumId}`, { extend: 'editorialVideo' }))?.data as Json[] | undefined)?.[0]);
    const albumAttributes = obj(record?.attributes);
    const albumName = str(albumAttributes?.name);
    if (!albumAttributes || isCompilation(albumName)) continue;
    const motion = motionUrls(albumAttributes.editorialVideo);
    if (motion && matches({ ...found, album: albumName || found.album }, title, artist, album)) return motion;
  }
  return null;
}

/** The motion artwork for a release (AppleMusicCanvas.searchAlbum): albums carry it inline. */
export async function fetchAlbumMotion(album: string, artist: string): Promise<AppleMotion | null> {
  const term = album.toLowerCase().includes(artist.toLowerCase()) ? album : `${artist} ${album}`;
  const root = await catalog('search', { term, types: 'albums', limit: 10, extend: 'editorialVideo' });
  for (const record of ranked(hitsOf(root, 'albums'), album, artist, album, true)) {
    const attributes = obj(record.attributes);
    const name = str(attributes?.name);
    if (!attributes || isCompilation(name)) continue;
    const motion = motionUrls(attributes.editorialVideo);
    if (motion && matches({ title: name, artist: str(attributes.artistName) || null, album: name }, album, artist, album)) return motion;
  }
  return null;
}

// Apple's hosts are optional extension permissions: once allowed, the lookups they refused run again.
onGranted(() => void queryClient.invalidateQueries({ queryKey: ['apple', 'motion'] }));

/** Whether a clip may be looked up and shown at all: the setting on, motion allowed, not metered. */
function useMotionAllowed(): boolean {
  const enabled = useAppleSettings((s) => s.motion);
  const still = useReducedMotion();
  return enabled && !still && !metered();
}

const QUERY = { staleTime: Infinity, gcTime: 30 * 60_000, retry: false } as const;

/** Apple's animated sleeve for a track, preferring saved local animated art in BitChord/thumbnails. */
export function useTrackMotion(
  title: string | null | undefined,
  artist: string | null | undefined,
  album: string | null | undefined,
  videoId?: string | null,
) {
  const allowed = useMotionAllowed();
  const songPath = useDownloads((s) => (videoId ? (s.downloaded[videoId] ?? null) : null));
  const query = useQuery({
    queryKey: ['apple', 'motion', 'track', videoId ?? '', songPath ?? '', title ?? '', artist ?? '', album ?? ''],
    queryFn: async () => {
      const local = await desktop?.downloads
        ?.findAnimatedArt?.({
          songPath,
          title: title ?? null,
          artist: artist ?? null,
          album: album ?? null,
        })
        .catch(() => null);
      if (local?.url) return { url: local.url, fallbackUrl: null } satisfies AppleMotion;
      if (title?.trim() && artist?.trim()) return fetchTrackMotion(title, artist, album ?? null);
      return null;
    },
    enabled: allowed && (!!songPath || (!!title?.trim() && !!artist?.trim())),
    ...QUERY,
  });
  return allowed ? (query.data ?? null) : null;
}

/** Apple's animated cover for an album page, preferring saved local animated art in BitChord/thumbnails. */
export function useAlbumMotion(album: string | null | undefined, artist: string | null | undefined) {
  const allowed = useMotionAllowed();
  const query = useQuery({
    queryKey: ['apple', 'motion', 'album', album ?? '', artist ?? ''],
    queryFn: async () => {
      const local = await desktop?.downloads
        ?.findAnimatedArt?.({
          album: album ?? null,
          artist: artist ?? null,
        })
        .catch(() => null);
      if (local?.url) return { url: local.url, fallbackUrl: null } satisfies AppleMotion;
      return fetchAlbumMotion(album!, artist!);
    },
    enabled: allowed && !!album?.trim() && !!artist?.trim(),
    ...QUERY,
  });
  return allowed ? (query.data ?? null) : null;
}
