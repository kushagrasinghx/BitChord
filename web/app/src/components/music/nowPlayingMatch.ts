import type { ArtistRef, MusicItem, Track } from '@/data/music/types';
import type { QueueSource } from '@/playback/queue/timeline';
import type { NowPlaying } from '@/state/player';

function normalizeText(value: string | null | undefined): string {
  return (value ?? '')
    .normalize('NFKC')
    .trim()
    .toLowerCase()
    .replace(/\s+/g, ' ');
}

function artistsOverlap(nowPlayingArtist: string, rowArtists: readonly ArtistRef[] | undefined): boolean {
  const np = normalizeText(nowPlayingArtist);
  if (!np || !rowArtists?.length) return false;
  return rowArtists.some((a) => {
    const name = normalizeText(a.name);
    return name.length > 0 && (np.includes(name) || name.includes(np));
  });
}

/** Strips YouTube's optional `VL` browse prefix so `VLPL...` matches `PL...`. */
export function normalizeListId(id: string | null | undefined): string {
  if (!id) return '';
  return id.startsWith('VL') ? id.slice(2) : id;
}

/** Whether [activeSource] matches a playlist, Spotify playlist, album, or library collection. */
export function isQueueSourceCurrent(
  activeSource: QueueSource | null | undefined,
  kind: 'playlist' | 'spotify-playlist' | 'album' | 'library',
  id: string | null | undefined,
): boolean {
  if (!activeSource || !id) return false;
  if (kind === 'playlist') {
    return (
      activeSource.type === 'playlist' &&
      Boolean(activeSource.id) &&
      normalizeListId(activeSource.id) === normalizeListId(id)
    );
  }
  if (kind === 'spotify-playlist') {
    return activeSource.type === 'playlist' && activeSource.id === `spotify:${id}`;
  }
  if (kind === 'album') {
    return activeSource.type === 'album' && activeSource.id === id;
  }
  return activeSource.type === 'library' && activeSource.id === id;
}

/** Whether a catalogue item matches the active playing track or its parent playlist/album source. */
export function isMusicItemCurrent(
  nowPlayingVideoId: string | null | undefined,
  activeSource: QueueSource | null | undefined,
  item: Pick<MusicItem, 'kind' | 'id'>,
  aliasVideoIds?: readonly string[] | null,
): boolean {
  if (!nowPlayingVideoId) return false;
  if (item.kind === 'song' || item.kind === 'video') {
    return nowPlayingVideoId === item.id || Boolean(aliasVideoIds?.includes(item.id));
  }
  if (item.kind === 'playlist' || item.kind === 'spotify-playlist' || item.kind === 'album') {
    return isQueueSourceCurrent(activeSource, item.kind, item.id);
  }
  return false;
}

/**
 * Whether a song row in an album/playlist/shelf matches `nowPlaying`, including when
 * Prefer Music Only, Convert to Audio/Video, or YouTube Music duplicate IDs swap the videoId.
 */
export function isTrackRowCurrent(
  nowPlaying: Pick<NowPlaying, 'videoId' | 'aliasVideoIds' | 'title' | 'artist' | 'durationSec'> | null | undefined,
  activeSource: QueueSource | null | undefined,
  track: Pick<Track, 'videoId' | 'title' | 'artists' | 'durationSec'>,
  options?: {
    source?: QueueSource | null;
    fallbackArtists?: readonly ArtistRef[];
  },
): boolean {
  if (!nowPlaying) return false;
  if (nowPlaying.videoId === track.videoId || nowPlaying.aliasVideoIds?.includes(track.videoId)) {
    return true;
  }

  const npTitle = normalizeText(nowPlaying.title);
  const rowTitle = normalizeText(track.title);
  if (!npTitle || npTitle !== rowTitle) return false;

  if (
    nowPlaying.durationSec > 0 &&
    track.durationSec != null &&
    track.durationSec > 0 &&
    Math.abs(nowPlaying.durationSec - track.durationSec) > 6
  ) {
    return false;
  }

  const rowArtists = track.artists.length > 0 ? track.artists : options?.fallbackArtists;
  if (artistsOverlap(nowPlaying.artist, rowArtists)) return true;

  const listSource = options?.source;
  if (
    listSource &&
    listSource.id &&
    (listSource.type === 'album' || listSource.type === 'playlist') &&
    isQueueSourceCurrent(activeSource, listSource.type, listSource.id)
  ) {
    return true;
  }

  return false;
}
