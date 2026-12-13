import {
  AlertCircle,
  Check,
  CheckSquare,
  Download,
  FolderOpen,
  Headphones,
  LayoutGrid,
  List,
  MoreHorizontal,
  RefreshCw,
  Search,
  Settings,
  Shuffle,
  Trash2,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import { ConfirmDialog } from '@/components/ConfirmDialog';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { PrefetchLink } from '@/components/PrefetchLink';
import { DownloadProgressRing, SortIcon } from '@/components/icons/MenuIcons';
import { PauseIcon, PlayIcon } from '@/components/icons/Transport';
import { Artwork } from '@/components/music/Artwork';
import { detailButton } from '@/components/music/DetailHeader';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { PlayingIndicator } from '@/components/music/PlayingIndicator';
import { TrackMenu } from '@/components/music/TrackMenu';
import { albumHref, artistHref, formatDuration } from '@/components/music/links';
import { isTrackRowCurrent } from '@/components/music/nowPlayingMatch';
import { playList, shuffleList, type ListContext } from '@/components/music/play';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import {
  cancelAlbumDownload,
  cancelDownload,
  clearDownloadFailure,
  collectionDownloadProgress,
  downloadTrack,
  removeAlbumDownloads,
  removeDownloadsByIds,
  syncDownloadsWithDisk,
  useDownloads,
  type DownloadedTrackMeta,
} from '@/playback/download';
import { LosslessWave } from '@/shell/QualityBadge';
import { usePlayer } from '@/state/player';
import { toast } from '@/state/toast';
import { detailFooter, seeAllGrid } from './pageStyles';

export type DownloadsTab = 'songs' | 'artists' | 'albums';
export type DownloadsSort = 'recent' | 'title' | 'artist' | 'album' | 'largest';
export type DownloadsView = 'list' | 'grid';

export interface DownloadedEntry {
  videoId: string;
  path: string;
  track: Track;
  ext: string;
  sizeBytes: number;
  downloadedAt: number;
  lyricsExt: 'ttml' | 'lrc' | null;
  animatedArtExt: string | null;
}

export interface DownloadedAlbumGroup {
  key: string;
  albumId: string | null;
  title: string;
  artistLine: string;
  thumbnail: string | null;
  tracks: Track[];
  totalBytes: number;
}

export interface DownloadedArtistGroup {
  key: string;
  artistId: string | null;
  name: string;
  thumbnail: string | null;
  tracks: Track[];
  totalBytes: number;
}

const SORT_OPTIONS: { value: DownloadsSort; label: string }[] = [
  { value: 'recent', label: 'Recently downloaded' },
  { value: 'title', label: 'Title (A to Z)' },
  { value: 'artist', label: 'Artist' },
  { value: 'album', label: 'Album' },
  { value: 'largest', label: 'Largest size' },
];

const DOWNLOADS_SOURCE = { title: 'Downloads', type: 'other' as const };
const DOWNLOADS_CONTEXT: ListContext = { source: DOWNLOADS_SOURCE };
const DOWNLOADS_TABLE_COLS =
  'grid-cols-[minmax(0,1fr)_auto] md:grid-cols-[minmax(0,36fr)_minmax(0,22fr)_minmax(0,24fr)_minmax(0,18fr)]';
const DOWNLOADS_SONG_CELL = 'flex h-full min-w-0 items-center gap-3';
const DOWNLOADS_META_CELL = 'hidden h-full min-w-0 items-center pe-3 md:flex';
const DOWNLOADS_TIME_CELL = 'relative flex h-full min-w-0 items-center justify-end gap-2.5 pe-2 tabular-nums';

export function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 MB';
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function formatTotalDuration(totalSec: number): string {
  const sec = Math.max(0, Math.round(totalSec));
  if (sec <= 0) return '0 min';
  if (sec < 60) return `${sec} sec`;
  const totalMin = Math.round(sec / 60);
  const hours = Math.floor(totalMin / 60);
  const mins = totalMin % 60;
  if (!hours) return `${totalMin} min`;
  return mins > 0 ? `${hours} hr ${mins} min` : `${hours} hr`;
}

function fallbackTrackFromPath(videoId: string, path: string): DownloadedTrackMeta {
  const fileName = path.split(/[/\\]/).pop() ?? videoId;
  const dot = fileName.lastIndexOf('.');
  const stem = dot > 0 ? fileName.slice(0, dot) : fileName;
  const ext = dot > 0 ? fileName.slice(dot + 1).toLowerCase() : 'm4a';
  const splitAt = stem.indexOf(' - ');
  const artistName = splitAt > 0 ? stem.slice(0, splitAt).trim() : '';
  const title = splitAt > 0 ? stem.slice(splitAt + 3).trim() : stem;
  return {
    track: {
      videoId,
      title: title || stem,
      artists: artistName ? [{ id: null, name: artistName }] : [],
      album: null,
      durationSec: 0,
      explicit: false,
      thumbnail: null,
      index: null,
      plays: null,
    },
    ext,
    sizeBytes: 0,
    downloadedAt: 0,
    lyricsExt: null,
    animatedArtExt: null,
  };
}

export function buildDownloadedEntries(
  downloaded: Record<string, string>,
  meta: Record<string, DownloadedTrackMeta>,
): DownloadedEntry[] {
  return Object.entries(downloaded).map(([videoId, path]) => {
    const info = meta[videoId] ?? fallbackTrackFromPath(videoId, path);
    return {
      videoId,
      path,
      track: info.track,
      ext: info.ext,
      sizeBytes: info.sizeBytes,
      downloadedAt: info.downloadedAt,
      lyricsExt: info.lyricsExt ?? null,
      animatedArtExt: info.animatedArtExt ?? null,
    };
  });
}

export function sortDownloadedEntries(entries: DownloadedEntry[], sort: DownloadsSort): DownloadedEntry[] {
  const copy = [...entries];
  switch (sort) {
    case 'recent':
      return copy.sort((a, b) => b.downloadedAt - a.downloadedAt || a.track.title.localeCompare(b.track.title));
    case 'title':
      return copy.sort((a, b) => a.track.title.localeCompare(b.track.title, undefined, { sensitivity: 'base' }));
    case 'artist':
      return copy.sort((a, b) => {
        const artistA = a.track.artists.map((x) => x.name).join(', ');
        const artistB = b.track.artists.map((x) => x.name).join(', ');
        return (
          artistA.localeCompare(artistB, undefined, { sensitivity: 'base' }) ||
          a.track.title.localeCompare(b.track.title, undefined, { sensitivity: 'base' })
        );
      });
    case 'album':
      return copy.sort((a, b) => {
        const albA = a.track.album?.name ?? 'Single';
        const albB = b.track.album?.name ?? 'Single';
        return (
          albA.localeCompare(albB, undefined, { sensitivity: 'base' }) ||
          (a.track.index ?? 0) - (b.track.index ?? 0)
        );
      });
    case 'largest':
      return copy.sort((a, b) => b.sizeBytes - a.sizeBytes || a.track.title.localeCompare(b.track.title));
  }
}

export function groupDownloadedAlbums(entries: DownloadedEntry[]): DownloadedAlbumGroup[] {
  const map = new Map<string, DownloadedAlbumGroup>();
  for (const entry of entries) {
    const albumName = entry.track.album?.name?.trim() || 'Singles & Loose Tracks';
    const albumId = entry.track.album?.id ?? null;
    const key = albumId ? `id:${albumId}` : `name:${albumName.toLowerCase()}`;
    const artistLine = entry.track.artists.map((a) => a.name).join(', ') || 'Unknown Artist';
    const existing = map.get(key);
    if (existing) {
      existing.tracks.push(entry.track);
      existing.totalBytes += entry.sizeBytes;
      if (!existing.thumbnail && entry.track.thumbnail) existing.thumbnail = entry.track.thumbnail;
    } else {
      map.set(key, {
        key,
        albumId,
        title: albumName,
        artistLine,
        thumbnail: entry.track.thumbnail,
        tracks: [entry.track],
        totalBytes: entry.sizeBytes,
      });
    }
  }
  return Array.from(map.values()).sort((a, b) => b.tracks.length - a.tracks.length || a.title.localeCompare(b.title));
}

export function groupDownloadedArtists(entries: DownloadedEntry[]): DownloadedArtistGroup[] {
  const map = new Map<string, DownloadedArtistGroup>();
  for (const entry of entries) {
    const primary = entry.track.artists[0];
    const name = primary?.name?.trim() || 'Unknown Artist';
    const artistId = primary?.id ?? null;
    const key = artistId ? `id:${artistId}` : `name:${name.toLowerCase()}`;
    const existing = map.get(key);
    if (existing) {
      existing.tracks.push(entry.track);
      existing.totalBytes += entry.sizeBytes;
      if (!existing.thumbnail && entry.track.thumbnail) existing.thumbnail = entry.track.thumbnail;
    } else {
      map.set(key, {
        key,
        artistId,
        name,
        thumbnail: entry.track.thumbnail,
        tracks: [entry.track],
        totalBytes: entry.sizeBytes,
      });
    }
  }
  return Array.from(map.values()).sort((a, b) => b.tracks.length - a.tracks.length || a.name.localeCompare(b.name));
}

const LOSSLESS_EXTS = new Set(['flac', 'alac', 'wav']);

function DownloadQualitySymbol({ ext, className = 'text-secondary' }: { ext: string; className?: string }) {
  const upper = ext.toUpperCase();
  const lossless = LOSSLESS_EXTS.has(ext.toLowerCase());
  const label = lossless ? `Lossless (${upper})` : `High quality (${upper})`;
  return (
    <span
      title={label}
      aria-label={label}
      className={`inline-flex shrink-0 items-center ${className}`}
    >
      {lossless ? <LosslessWave /> : <Headphones size={12} strokeWidth={2.2} aria-hidden="true" />}
    </span>
  );
}

function ArtistLinks({ artists, className }: { artists: Track['artists']; className?: string }) {
  if (!artists.length) return <span className={className}>Unknown Artist</span>;
  return (
    <span className={className}>
      {artists.map((artist, i) => {
        const href = artistHref(artist.id);
        return (
          <span key={`${artist.name}-${i}`}>
            {i > 0 && ', '}
            {href ? (
              <PrefetchLink
                to={href}
                onClick={(e) => e.stopPropagation()}
                className="hover:underline"
              >
                {artist.name}
              </PrefetchLink>
            ) : (
              artist.name
            )}
          </span>
        );
      })}
    </span>
  );
}

/** 2×2 collage artwork hero built from downloaded album covers, or a frosted Downloads tile. */
function DownloadsHeroArt({
  artworks,
  sizeClass,
  isCurrent,
  isPlaying,
}: {
  artworks: string[];
  sizeClass: string;
  isCurrent: boolean;
  isPlaying: boolean;
}) {
  const primary = artworks[0] ?? null;
  const collage = artworks.slice(0, 4);

  return (
    <div className={`relative self-start rounded-artwork-lg shadow-[0_12px_28px_0_var(--radiosityShadowColor)] ${sizeClass}`}>
      {primary && (
        <div className="pointer-events-none absolute inset-0 -z-1 scale-88 opacity-35 blur-[22px] saturate-200" aria-hidden="true">
          <Artwork src={primary} displayWidth={80} radius="var(--radius-artwork-large)" />
        </div>
      )}
      {collage.length >= 4 ? (
        <div className="grid aspect-square w-full grid-cols-2 grid-rows-2 overflow-hidden rounded-artwork-lg bg-quinary artwork-stroke">
          {collage.map((src, i) => (
            <Artwork key={`${src}-${i}`} src={src} displayWidth={300} radius="0px" className="rounded-none!" eager />
          ))}
        </div>
      ) : primary ? (
        <div className="overflow-hidden rounded-artwork-lg artwork-stroke">
          <Artwork src={primary} displayWidth={600} radius="var(--radius-artwork-large)" eager />
        </div>
      ) : (
        <div
          className="grid aspect-square w-full place-items-center overflow-hidden rounded-artwork-lg bg-[linear-gradient(145deg,color-mix(in_srgb,var(--keyColor)_24%,var(--systemQuinary)),var(--systemQuinary))] artwork-stroke"
          aria-hidden="true"
        >
          <div className="grid size-22 place-items-center rounded-full border border-white/15 bg-white/10 text-primary shadow-lg backdrop-blur-md">
            <Download size={38} strokeWidth={1.75} />
          </div>
        </div>
      )}
      {isCurrent && (
        <PlayingIndicator playing={isPlaying} className="pointer-events-none absolute right-3 bottom-3 z-2" />
      )}
    </div>
  );
}

/** Live active & failed downloads queue banner inspired by Android's DownloadManagerSheet. */
function ActiveDownloadsStrip({ entriesById }: { entriesById: Map<string, DownloadedEntry> }) {
  const active = useDownloads((s) => s.active);
  const activeMeta = useDownloads((s) => s.activeMeta);
  const collections = useDownloads((s) => s.collections);
  const failed = useDownloads((s) => s.failed);

  const activeEntries = Object.entries(active);
  const collectionEntries = Object.values(collections);
  const failedEntries = Object.entries(failed);
  if (!activeEntries.length && !collectionEntries.length && !failedEntries.length) return null;

  return (
    <section
      aria-label="Active downloads"
      className="mx-(--body-gutter) mb-6 overflow-hidden rounded-[14px] bg-quinary shadow-[0_4px_20px_rgb(0_0_0/0.14)] ring-1 ring-white/10"
    >
      <div className="flex items-center justify-between border-b border-divider px-4 py-2.5 type-subhead-emphasized uppercase tracking-[0.08em] text-secondary">
        <span>Active Queue</span>
        <span className="tabular-nums">
          {collectionEntries.length + activeEntries.length} running
          {failedEntries.length > 0 ? ` · ${failedEntries.length} failed` : ''}
        </span>
      </div>
      <div className="divide-y divide-divider">
        {collectionEntries.map((batch) => {
          const fraction = collectionDownloadProgress(batch, active);
          const pct = Math.round(fraction * 100);
          return (
            <div key={batch.albumId} className="flex items-center gap-3 px-4 py-2.5">
              <span className="text-primary">
                <DownloadProgressRing fraction={fraction} size={20} stopSquare />
              </span>
              <div className="min-w-0 flex-1">
                <div className="truncate type-body-emphasized text-primary">{batch.title}</div>
                <div className="type-caption-1 text-secondary tabular-nums">
                  Album · {batch.completed} of {batch.total} songs
                </div>
              </div>
              {pct > 0 && <span className="type-caption-1 font-semibold text-primary tabular-nums">{pct}%</span>}
              <button
                type="button"
                onClick={() => cancelAlbumDownload(batch.albumId)}
                className="rounded-pill bg-quaternary px-3 py-1 type-caption-1 font-semibold text-primary hover:brightness-125"
              >
                Cancel
              </button>
            </div>
          );
        })}
        {activeEntries.map(([videoId, fraction]) => {
          const meta = activeMeta[videoId] ?? entriesById.get(videoId)?.track;
          const pct = fraction > 0 ? `${Math.round(fraction * 100)}%` : '…';
          return (
            <div key={videoId} className="flex items-center gap-3 px-4 py-2.5">
              <span className="text-primary">
                <DownloadProgressRing fraction={fraction} size={18} stopSquare />
              </span>
              <div className="min-w-0 flex-1">
                <div className="truncate type-body text-primary">{meta?.title ?? videoId}</div>
                {meta?.artists?.length ? (
                  <div className="truncate type-caption-1 text-secondary">
                    {meta.artists.map((a) => a.name).join(', ')}
                  </div>
                ) : null}
              </div>
              <span className="type-caption-1 font-semibold text-primary tabular-nums">{pct}</span>
              <button
                type="button"
                onClick={() => cancelDownload(videoId)}
                className="rounded-pill bg-quaternary px-2.5 py-1 type-caption-1 text-primary hover:brightness-125"
                aria-label={`Cancel ${meta?.title ?? videoId}`}
              >
                Cancel
              </button>
            </div>
          );
        })}
        {failedEntries.map(([videoId, reason]) => (
          <div key={videoId} className="flex items-center gap-3 px-4 py-2.5">
            <AlertCircle size={17} className="shrink-0 text-red" aria-hidden="true" />
            <div className="min-w-0 flex-1">
              <div className="truncate type-body text-primary">{activeMeta[videoId]?.title ?? videoId}</div>
              <div className="truncate type-caption-1 text-red">{reason}</div>
            </div>
            <button
              type="button"
              onClick={() => clearDownloadFailure(videoId)}
              className="rounded-pill bg-quaternary px-2.5 py-1 type-caption-1 text-secondary hover:text-primary"
            >
              Dismiss
            </button>
            {activeMeta[videoId] && (
              <button
                type="button"
                onClick={() => void downloadTrack(activeMeta[videoId]!)}
                className="rounded-pill bg-quaternary px-2.5 py-1 type-caption-1 font-semibold text-primary hover:brightness-125"
              >
                Retry
              </button>
            )}
          </div>
        ))}
      </div>
    </section>
  );
}

/**
 * Offline Downloads library page inspired by Android's LocalFolder & Apple Music:
 * Songs · Artists · Albums tabs, quality & sidecar toggles, search/sort, and multi-select delete.
 */
export default function DownloadsPage() {
  const navigate = useNavigate();
  const downloaded = useDownloads((s) => s.downloaded);
  const meta = useDownloads((s) => s.meta);

  const [tab, setTab] = useState<DownloadsTab>('songs');
  const [sort, setSort] = useState<DownloadsSort>('recent');
  const [view, setView] = useState<DownloadsView>('list');
  const [searchOpen, setSearchOpen] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [selecting, setSelecting] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(() => new Set());
  const [confirmClearAll, setConfirmClearAll] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [sortAnchor, setSortAnchor] = useState<HTMLElement | null>(null);
  const [moreAnchor, setMoreAnchor] = useState<HTMLElement | null>(null);

  const searchPillRef = useRef<HTMLDivElement>(null);
  const searchInputRef = useRef<HTMLInputElement>(null);

  const refreshDisk = useCallback(async () => {
    setSyncing(true);
    try {
      await syncDownloadsWithDisk();
    } finally {
      setSyncing(false);
    }
  }, []);

  useEffect(() => {
    void refreshDisk();
  }, [refreshDisk]);

  useEffect(() => {
    if (searchOpen) searchInputRef.current?.focus({ preventScroll: true });
  }, [searchOpen]);

  useEffect(() => {
    if (!searchOpen) return;
    const onPointerDown = (e: PointerEvent) => {
      if (searchPillRef.current?.contains(e.target as Node)) return;
      if (!searchQuery.trim()) setSearchOpen(false);
    };
    document.addEventListener('pointerdown', onPointerDown, true);
    return () => document.removeEventListener('pointerdown', onPointerDown, true);
  }, [searchOpen, searchQuery]);

  const allEntries = useMemo(() => buildDownloadedEntries(downloaded, meta), [downloaded, meta]);
  const entriesById = useMemo(() => new Map(allEntries.map((e) => [e.videoId, e])), [allEntries]);

  const normalizedQuery = searchOpen ? searchQuery.trim().toLowerCase() : '';
  const filteredEntries = useMemo(() => {
    const matching = !normalizedQuery
      ? allEntries
      : allEntries.filter((e) => {
          const artistText = e.track.artists.map((a) => a.name).join(', ').toLowerCase();
          const albumText = (e.track.album?.name ?? '').toLowerCase();
          return (
            e.track.title.toLowerCase().includes(normalizedQuery) ||
            artistText.includes(normalizedQuery) ||
            albumText.includes(normalizedQuery) ||
            e.ext.toLowerCase().includes(normalizedQuery)
          );
        });
    return sortDownloadedEntries(matching, sort);
  }, [allEntries, normalizedQuery, sort]);

  const filteredTracks = useMemo(() => filteredEntries.map((e) => e.track), [filteredEntries]);
  const albumGroups = useMemo(() => groupDownloadedAlbums(filteredEntries), [filteredEntries]);
  const artistGroups = useMemo(() => groupDownloadedArtists(filteredEntries), [filteredEntries]);

  const allAlbumGroups = useMemo(() => groupDownloadedAlbums(allEntries), [allEntries]);
  const collageArtworks = useMemo(() => {
    const unique: string[] = [];
    const seen = new Set<string>();
    for (const entry of allEntries) {
      if (entry.track.thumbnail && !seen.has(entry.track.thumbnail)) {
        seen.add(entry.track.thumbnail);
        unique.push(entry.track.thumbnail);
        if (unique.length >= 4) break;
      }
    }
    return unique;
  }, [allEntries]);

  const totalBytes = useMemo(() => allEntries.reduce((sum, e) => sum + e.sizeBytes, 0), [allEntries]);
  const totalDurationSec = useMemo(
    () => allEntries.reduce((sum, e) => sum + (e.track.durationSec ?? 0), 0),
    [allEntries],
  );
  const summaryParts = [
    `${allEntries.length} ${allEntries.length === 1 ? 'song' : 'songs'}`,
    allAlbumGroups.length > 0 ? `${allAlbumGroups.length} ${allAlbumGroups.length === 1 ? 'album' : 'albums'}` : null,
    totalBytes > 0 ? formatFileSize(totalBytes) : null,
    totalDurationSec > 0 ? formatTotalDuration(totalDurationSec) : null,
  ].filter(Boolean);

  const toggleSelectId = (videoId: string) => {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(videoId)) next.delete(videoId);
      else next.add(videoId);
      return next;
    });
  };

  const exitSelection = () => {
    setSelecting(false);
    setSelectedIds(new Set());
  };

  const deleteSelected = async () => {
    const ids = Array.from(selectedIds);
    if (!ids.length) return;
    exitSelection();
    await removeDownloadsByIds(ids, `Removed ${ids.length} downloaded song${ids.length === 1 ? '' : 's'}`);
  };

  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const activeSource = usePlayer((s) => (s.nowPlaying ? (s.queue[s.index]?.source ?? null) : null));
  const playerPlaying = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const togglePlay = usePlayer((s) => s.togglePlay);
  const { playNext } = usePlayer.getState();

  const heroCurrent = activeSource?.type === DOWNLOADS_SOURCE.type && activeSource?.title === DOWNLOADS_SOURCE.title && Boolean(nowPlaying);
  const heroPlaying = heroCurrent && playerPlaying;

  return (
    <div className="pb-24">
      {/* Apple Music × LocalFolder Hero Header */}
      <div className="mx-(--body-gutter) mb-9 grid grid-cols-[auto_minmax(0,1fr)] grid-rows-[1fr_auto] gap-x-[34px] pt-10 [grid-template-areas:'artwork_headings'_'artwork_actions'] max-md:grid-cols-[1fr] max-md:grid-rows-[auto] max-md:justify-items-center max-md:pt-6 max-md:text-center max-md:[grid-template-areas:'artwork'_'headings'_'actions']">
        <DownloadsHeroArt
          artworks={collageArtworks}
          sizeClass="w-[270px] [grid-area:artwork] max-lg:w-[220px] max-md:w-[min(270px,70vw)]"
          isCurrent={heroCurrent}
          isPlaying={heroPlaying}
        />

        <div className="flex flex-col pt-[37px] [grid-area:headings] max-md:items-center max-md:pt-5">
          <h1 className="type-large-title-emphasized leading-[30px]">Downloads</h1>
          <p className="mt-1 type-large-title leading-[30px] text-key">Offline Library</p>
          <p className="mt-1.5 type-callout-emphasized text-secondary">{summaryParts.join(' · ')}</p>
        </div>

        <div className="mt-5 flex flex-wrap items-center justify-between gap-3 self-end [grid-area:actions] max-md:w-full max-md:justify-center">
          <div className="flex items-center gap-3.5">
            <button
              type="button"
              className={detailButton.circle}
              disabled={filteredTracks.length === 0}
              aria-label="Shuffle downloads"
              title="Shuffle"
              onClick={() => shuffleList(filteredTracks, DOWNLOADS_CONTEXT)}
            >
              <Shuffle size={18} strokeWidth={2.2} />
            </button>
            <button
              type="button"
              className={detailButton.pill}
              disabled={filteredTracks.length === 0}
              onClick={() => playList(filteredTracks, 0, DOWNLOADS_CONTEXT)}
            >
              <PlayIcon size={18} />
              <span>Play</span>
            </button>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              type="button"
              className={detailButton.circle}
              onClick={() => setView((v) => (v === 'list' ? 'grid' : 'list'))}
              aria-label={view === 'list' ? 'Grid view' : 'List view'}
              title={view === 'list' ? 'Switch to grid' : 'Switch to list'}
            >
              {view === 'list' ? <LayoutGrid size={16} strokeWidth={2} /> : <List size={16} strokeWidth={2} />}
            </button>

            <div
              ref={searchPillRef}
              className={`relative flex h-9 items-center justify-end overflow-hidden rounded-pill [transition:width_280ms_cubic-bezier(0.22,1,0.36,1),background-color_200ms_ease] ${
                searchOpen
                  ? 'w-[min(220px,calc(100vw-110px))] bg-quinary shadow-[inset_0_0_0_0.75px_var(--systemQuaternary)] [backdrop-filter:blur(16px)] sm:w-[240px]'
                  : 'w-[82px] bg-transparent'
              }`}
            >
              <button
                type="button"
                tabIndex={searchOpen ? -1 : 0}
                aria-hidden={searchOpen}
                className={`${detailButton.circle} shrink-0 ${searchOpen ? 'pointer-events-none opacity-0' : 'opacity-100'}`}
                aria-label="Sort downloads"
                aria-haspopup="menu"
                aria-expanded={sortAnchor !== null}
                title="Sort"
                onClick={(e) => {
                  e.stopPropagation();
                  setMoreAnchor(null);
                  setSortAnchor(sortAnchor ? null : e.currentTarget);
                }}
              >
                <SortIcon size={17} />
              </button>
              <button
                type="button"
                tabIndex={searchOpen ? -1 : 0}
                aria-hidden={searchOpen}
                className={`${detailButton.circle} ml-2.5 shrink-0 ${searchOpen ? 'pointer-events-none opacity-0' : 'opacity-100'}`}
                aria-label="Search downloads"
                title="Search"
                onClick={() => setSearchOpen(true)}
              >
                <Search size={17} strokeWidth={2.1} />
              </button>
              {searchOpen && (
                <div className="animate-fade absolute inset-0 flex items-center gap-1.5 rounded-pill pr-1.5 pl-3">
                  <Search size={15} strokeWidth={2.2} className="shrink-0 text-secondary" aria-hidden="true" />
                  <input
                    ref={searchInputRef}
                    type="text"
                    value={searchQuery}
                    onChange={(e) => setSearchQuery(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === 'Escape') {
                        setSearchOpen(false);
                        setSearchQuery('');
                      }
                    }}
                    placeholder="Find in downloads"
                    aria-label="Filter downloaded songs"
                    className="m-0 min-w-0 flex-1 appearance-none border-0 bg-transparent p-0 type-body text-primary outline-none placeholder:text-tertiary"
                  />
                  <button
                    type="button"
                    onClick={() => {
                      setSearchOpen(false);
                      setSearchQuery('');
                    }}
                    aria-label="Close download search"
                    className="grid size-6 shrink-0 place-items-center rounded-full text-secondary hover:bg-quaternary hover:text-primary"
                  >
                    <X size={14} strokeWidth={2.2} />
                  </button>
                </div>
              )}
            </div>

            <button
              type="button"
              className={detailButton.circle}
              aria-label="More download actions"
              aria-haspopup="menu"
              aria-expanded={moreAnchor !== null}
              title="More"
              onClick={(e) => {
                e.stopPropagation();
                setSortAnchor(null);
                setMoreAnchor(moreAnchor ? null : e.currentTarget);
              }}
            >
              <MoreHorizontal size={18} strokeWidth={2} />
            </button>
          </div>
        </div>
      </div>

      {/* Live Queue / Active Downloads Strip */}
      <ActiveDownloadsStrip entriesById={entriesById} />

      {/* Android-style Segmented Control Tabs + Multi-Select Bar */}
      <div className="mx-(--body-gutter) mb-5 flex flex-wrap items-center justify-between gap-3">
        <div
          role="tablist"
          aria-label="Downloads views"
          className="inline-flex items-center gap-0.5 rounded-pill bg-quinary p-[3px] shadow-[inset_0_0_0_0.75px_var(--systemQuaternary)]"
        >
          {(
            [
              { id: 'songs', label: 'Songs', count: filteredEntries.length },
              { id: 'artists', label: 'Artists', count: artistGroups.length },
              { id: 'albums', label: 'Albums', count: albumGroups.length },
            ] as const
          ).map((item) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                role="tab"
                aria-selected={active}
                onClick={() => setTab(item.id)}
                className={`rounded-pill px-4 py-1.5 type-callout-emphasized transition-[background-color,color,box-shadow] duration-150 ${
                  active
                    ? 'bg-page text-primary shadow-[0_1px_4px_rgb(0_0_0/0.25)]'
                    : 'text-secondary hover:text-primary'
                }`}
              >
                {item.label}
                <span className="ml-1.5 type-caption-1 text-secondary tabular-nums">{item.count}</span>
              </button>
            );
          })}
        </div>

        {selecting && (
          <div className="flex flex-wrap items-center gap-2 rounded-pill bg-quinary px-3 py-1 ring-1 ring-white/10">
            <span className="type-callout-emphasized text-primary tabular-nums">{selectedIds.size} selected</span>
            <button
              type="button"
              onClick={() => setSelectedIds(new Set(filteredEntries.map((e) => e.videoId)))}
              className="rounded-pill px-2.5 py-0.5 type-caption-1 font-medium text-secondary hover:text-primary"
            >
              Select all
            </button>
            {selectedIds.size > 0 && (
              <>
                <button
                  type="button"
                  onClick={() => {
                    const chosen = filteredEntries.filter((e) => selectedIds.has(e.videoId)).map((e) => e.track);
                    playNext(chosen, DOWNLOADS_SOURCE);
                    toast(`Playing ${chosen.length} next`);
                    exitSelection();
                  }}
                  className="rounded-pill bg-quaternary px-2.5 py-0.5 type-caption-1 font-medium text-primary hover:brightness-125"
                >
                  Play next
                </button>
                <button
                  type="button"
                  onClick={() => void deleteSelected()}
                  className="inline-flex items-center gap-1 rounded-pill bg-red/20 px-2.5 py-0.5 type-caption-1 font-semibold text-red hover:bg-red/30"
                >
                  <Trash2 size={12} />
                  <span>Remove</span>
                </button>
              </>
            )}
            <button
              type="button"
              onClick={exitSelection}
              className="rounded-pill px-2 py-0.5 type-caption-1 font-semibold text-primary hover:bg-quaternary"
            >
              Done
            </button>
          </div>
        )}
      </div>

      {/* Main Content */}
      {allEntries.length === 0 ? (
        <div className="mx-(--body-gutter) flex flex-col items-center justify-center rounded-artwork-lg bg-[linear-gradient(180deg,color-mix(in_srgb,var(--keyColor)_7%,var(--systemQuinary)),var(--systemQuinary))] px-6 py-16 text-center artwork-stroke">
          <div className="mb-4 grid size-16 place-items-center rounded-full border border-white/15 bg-quaternary/80 text-primary shadow-md backdrop-blur-md">
            <Download size={28} strokeWidth={1.75} />
          </div>
          <h2 className="type-title-2 text-primary">No Downloaded Songs</h2>
          <p className="mt-1.5 max-w-[420px] type-body text-secondary">
            Download individual tracks from any ⋯ menu or save an entire album using Download all. Files land in Music/BitChord/songs.
          </p>
          <div className="mt-6 flex flex-wrap items-center justify-center gap-3">
            <button
              type="button"
              onClick={() => navigate('/settings/downloads')}
              className="rounded-pill bg-pill-bg px-5 py-1.5 type-callout-emphasized text-pill hover:opacity-90"
            >
              Downloads Settings
            </button>
            {desktop?.downloads?.list && (
              <button
                type="button"
                onClick={() => void refreshDisk()}
                disabled={syncing}
                className="inline-flex items-center gap-1.5 rounded-pill border-[0.75px] border-quaternary bg-quinary px-4 py-1.5 type-callout text-primary hover:bg-quaternary"
              >
                <RefreshCw size={14} className={syncing ? 'animate-spin' : undefined} />
                <span>Scan Folder</span>
              </button>
            )}
          </div>
        </div>
      ) : filteredEntries.length === 0 ? (
        <div className="mx-(--body-gutter) py-14 text-center type-body text-secondary">
          No downloaded music matching “{searchQuery.trim()}”
        </div>
      ) : tab === 'songs' ? (
        view === 'grid' ? (
          <ul className={`${seeAllGrid} mt-0!`} aria-label="Downloaded songs grid">
            {filteredEntries.map((entry, idx) => {
              const isCurrent = isTrackRowCurrent(nowPlaying, activeSource, entry.track, { source: DOWNLOADS_SOURCE });
              const isPlaying = isCurrent && playerPlaying;
              const checked = selectedIds.has(entry.videoId);
              const onTogglePlay = () => (isCurrent ? togglePlay() : playList(filteredTracks, idx, DOWNLOADS_CONTEXT));
              return (
                <li key={entry.videoId} data-current={isCurrent || undefined} className="group flex min-w-0 flex-col">
                  <div className="group/art relative mb-2 overflow-hidden rounded-artwork-md bg-quinary artwork-stroke">
                    <Artwork src={entry.track.thumbnail} displayWidth={280} radius="var(--radius-artwork-medium)" />
                    {isCurrent && (
                      <PlayingIndicator
                        playing={isPlaying}
                        className="pointer-events-none absolute bottom-2.5 left-2.5 z-1 group-hover/art:invisible"
                      />
                    )}
                    {selecting ? (
                      <button
                        type="button"
                        aria-label={`Select ${entry.track.title}`}
                        aria-pressed={checked}
                        onClick={() => toggleSelectId(entry.videoId)}
                        className="absolute inset-0 z-2"
                      >
                        <span
                          className={`absolute top-2 right-2 grid size-6 place-items-center rounded-full border ${
                            checked ? 'border-white bg-white text-black' : 'border-white/70 bg-black/45 text-transparent'
                          }`}
                        >
                          <Check size={13} strokeWidth={3} />
                        </span>
                      </button>
                    ) : (
                      <>
                        <button
                          type="button"
                          onClick={onTogglePlay}
                          aria-label={isPlaying ? `Pause ${entry.track.title}` : `Play ${entry.track.title}`}
                          className="absolute inset-0 z-1 rounded-[inherit]"
                        />
                        <div className="pointer-events-none absolute inset-0 z-2 rounded-[inherit] bg-lockup-hover opacity-0 transition-opacity duration-100 ease-in group-focus-visible/art:opacity-100 group-hover/art:opacity-100">
                          <button
                            type="button"
                            className="pointer-events-auto absolute bottom-2.5 left-2.5 grid size-[30px] place-items-center rounded-full bg-thin-material text-white group-hover/art:[backdrop-filter:saturate(180%)_blur(16px)] group-focus-visible/art:[backdrop-filter:saturate(180%)_blur(16px)] hover:bg-key-bg"
                            aria-label={isPlaying ? `Pause ${entry.track.title}` : `Play ${entry.track.title}`}
                            onClick={(e) => {
                              e.stopPropagation();
                              onTogglePlay();
                            }}
                          >
                            {isPlaying ? <PauseIcon size={16} /> : <PlayIcon size={16} />}
                          </button>
                        </div>
                        <TrackMenu
                          track={entry.track}
                          source={DOWNLOADS_SOURCE}
                          className="absolute top-2 right-2 z-3 grid size-7 place-items-center rounded-full bg-thin-material text-white opacity-0 transition-opacity duration-100 ease-in group-hover/art:opacity-100 group-hover/art:[backdrop-filter:saturate(180%)_blur(16px)] focus-visible:opacity-100 focus-visible:[backdrop-filter:saturate(180%)_blur(16px)] hover:bg-key-bg data-open:opacity-100 data-open:[backdrop-filter:saturate(180%)_blur(16px)]"
                        />
                      </>
                    )}
                  </div>
                  <div className="flex min-w-0 items-center">
                    <span className="truncate type-body-emphasized text-primary">
                      {entry.track.title}
                    </span>
                    {entry.track.explicit && <ExplicitBadge />}
                    <DownloadQualitySymbol ext={entry.ext} className="ms-1.5 text-primary/75" />
                  </div>
                  <div className="truncate type-caption-1 text-secondary">
                    <ArtistLinks artists={entry.track.artists} />
                    {entry.sizeBytes > 0 ? ` · ${formatFileSize(entry.sizeBytes)}` : ''}
                  </div>
                </li>
              );
            })}
          </ul>
        ) : (
          <div className="mx-(--body-gutter) type-callout text-secondary" role="table" aria-label="Downloaded songs">
            <div
              className={`hidden h-8 items-center px-2 type-callout-emphasized text-secondary md:grid ${DOWNLOADS_TABLE_COLS}`}
              aria-hidden="true"
            >
              <div className={DOWNLOADS_SONG_CELL}>
                {selecting && <span className="w-5 shrink-0" />}
                <span className="w-10 shrink-0" />
                <span>Song</span>
              </div>
              <div className={DOWNLOADS_META_CELL}>
                <span>Artist</span>
              </div>
              <div className={DOWNLOADS_META_CELL}>
                <span>Album</span>
              </div>
              <div className={DOWNLOADS_TIME_CELL}>
                <span className="w-10 text-right">Time</span>
              </div>
            </div>
            {filteredEntries.map((entry, idx) => {
              const isCurrent = isTrackRowCurrent(nowPlaying, activeSource, entry.track, { source: DOWNLOADS_SOURCE });
              const isPlaying = isCurrent && playerPlaying;
              const checked = selectedIds.has(entry.videoId);
              return (
                <div
                  key={entry.videoId}
                  role="row"
                  data-current={isCurrent || undefined}
                  onClick={() => {
                    if (selecting) toggleSelectId(entry.videoId);
                  }}
                  onDoubleClick={() => {
                    if (!selecting) (isCurrent ? togglePlay() : playList(filteredTracks, idx, DOWNLOADS_CONTEXT));
                  }}
                  className={`group/row relative grid h-[56px] items-center rounded-row px-2 transition-colors hover:bg-tracklist-hover data-current:bg-[color-mix(in_srgb,var(--systemPrimary)_12%,transparent)] ${DOWNLOADS_TABLE_COLS} before:pointer-events-none before:absolute before:inset-x-0 before:top-0 before:border-t-[0.5px] before:border-t-divider first:before:border-t-transparent`}
                >
                  <div className={`${DOWNLOADS_SONG_CELL} pe-3`}>
                    {selecting ? (
                      <button
                        type="button"
                        aria-label={`Select ${entry.track.title}`}
                        aria-pressed={checked}
                        onClick={(e) => {
                          e.stopPropagation();
                          toggleSelectId(entry.videoId);
                        }}
                        className={`grid size-5 shrink-0 place-items-center rounded-full border transition-colors ${
                          checked ? 'border-primary bg-primary text-page' : 'border-tertiary text-transparent'
                        }`}
                      >
                        <Check size={12} strokeWidth={3} />
                      </button>
                    ) : null}
                    <div className="relative grid size-10 shrink-0 place-items-center overflow-hidden rounded-artwork-sm artwork-stroke">
                      <Artwork src={entry.track.thumbnail} displayWidth={40} radius="var(--radius-artwork-small)" />
                      {isCurrent && (
                        <PlayingIndicator
                          playing={isPlaying}
                          className="pointer-events-none absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 group-hover/row:invisible"
                        />
                      )}
                      {!selecting && (
                        <button
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            if (isCurrent) togglePlay();
                            else playList(filteredTracks, idx, DOWNLOADS_CONTEXT);
                          }}
                          aria-label={isPlaying ? `Pause ${entry.track.title}` : `Play ${entry.track.title}`}
                          className="absolute inset-0 grid place-items-center rounded-artwork-sm bg-lockup-hover text-white opacity-0 transition-opacity duration-100 group-hover/row:opacity-100 focus-visible:opacity-100"
                        >
                          {isPlaying ? <PauseIcon size={16} /> : <PlayIcon size={16} />}
                        </button>
                      )}
                    </div>
                    <div className="min-w-0 flex-1">
                      <div className="flex min-w-0 items-center">
                        <span className="truncate type-body text-primary">{entry.track.title}</span>
                        {entry.track.explicit && <ExplicitBadge />}
                        <DownloadQualitySymbol ext={entry.ext} className="ms-1.5 text-primary/75" />
                      </div>
                      <div className="flex min-w-0 items-center gap-1.5 truncate type-callout text-secondary md:hidden">
                        <ArtistLinks artists={entry.track.artists} className="truncate" />
                        {entry.track.album?.name && (
                          <>
                            <span aria-hidden="true">·</span>
                            <span className="truncate">{entry.track.album.name}</span>
                          </>
                        )}
                      </div>
                    </div>
                  </div>

                  <div className={DOWNLOADS_META_CELL}>
                    <ArtistLinks artists={entry.track.artists} className="truncate type-body text-secondary" />
                  </div>

                  <div className={DOWNLOADS_META_CELL}>
                    {entry.track.album?.name ? (
                      albumHref(entry.track.album.id) ? (
                        <PrefetchLink
                          to={albumHref(entry.track.album.id)!}
                          onClick={(e) => e.stopPropagation()}
                          className="truncate type-body text-secondary hover:underline"
                        >
                          {entry.track.album.name}
                        </PrefetchLink>
                      ) : (
                        <span className="truncate type-body text-secondary">{entry.track.album.name}</span>
                      )
                    ) : (
                      <span className="type-body text-tertiary">—</span>
                    )}
                  </div>

                  <div className={DOWNLOADS_TIME_CELL}>
                    {entry.animatedArtExt && (
                      <span
                        title="Animated song art saved"
                        className="rounded-[5px] bg-quinary px-1.5 py-[1px] type-caption-2 text-secondary ring-1 ring-white/10 max-lg:hidden"
                      >
                        Motion
                      </span>
                    )}
                    {entry.sizeBytes > 0 && (
                      <span className="w-[58px] text-right type-caption-1 text-secondary max-sm:hidden">
                        {formatFileSize(entry.sizeBytes)}
                      </span>
                    )}
                    {(entry.track.durationSec ?? 0) > 0 && (
                      <span className="w-10 text-right type-body text-secondary group-hover/row:invisible group-has-[[data-open]]/row:invisible">
                        {formatDuration(entry.track.durationSec)}
                      </span>
                    )}
                    {!selecting && (
                      <TrackMenu
                        track={entry.track}
                        source={DOWNLOADS_SOURCE}
                        className={
                          (entry.track.durationSec ?? 0) > 0
                            ? 'absolute end-1 hidden size-7 place-items-center rounded-full text-primary group-focus-within/row:grid group-hover/row:grid hover:bg-quinary data-open:grid'
                            : 'grid size-7 place-items-center rounded-full text-primary hover:bg-quinary'
                        }
                      />
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )
      ) : tab === 'albums' ? (
        <ul
          className={
            view === 'list'
              ? 'mx-(--body-gutter) divide-y divide-divider'
              : `${seeAllGrid} mt-0!`
          }
        >
          {albumGroups.map((group) => {
            const isGroupCurrent = group.tracks.some((t) =>
              isTrackRowCurrent(nowPlaying, activeSource, t, { source: DOWNLOADS_SOURCE }),
            );
            const isGroupPlaying = isGroupCurrent && playerPlaying;
            return view === 'list' ? (
              <li
                key={group.key}
                className="group/row flex items-center gap-3.5 rounded-row px-2 py-2.5 transition-colors hover:bg-tracklist-hover"
              >
                <div className="relative size-13 shrink-0 overflow-hidden rounded-artwork-sm artwork-stroke">
                  <Artwork src={group.thumbnail} displayWidth={56} radius="var(--radius-artwork-small)" />
                  {isGroupCurrent && (
                    <PlayingIndicator
                      playing={isGroupPlaying}
                      className="pointer-events-none absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 group-hover/row:invisible"
                    />
                  )}
                </div>
                <div className="min-w-0 flex-1">
                  <div className="truncate type-body-emphasized text-primary">
                    {albumHref(group.albumId) ? (
                      <PrefetchLink to={albumHref(group.albumId)!} className="hover:underline">
                        {group.title}
                      </PrefetchLink>
                    ) : (
                      group.title
                    )}
                  </div>
                  <div className="truncate type-callout text-secondary">
                    {group.artistLine} · {group.tracks.length} {group.tracks.length === 1 ? 'song' : 'songs'}
                    {group.totalBytes > 0 ? ` · ${formatFileSize(group.totalBytes)}` : ''}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => (isGroupCurrent ? togglePlay() : playList(group.tracks, 0, DOWNLOADS_CONTEXT))}
                  className="grid size-8 place-items-center rounded-full bg-quaternary text-primary hover:brightness-125"
                  aria-label={isGroupPlaying ? `Pause ${group.title}` : `Play ${group.title}`}
                  title={isGroupPlaying ? 'Pause' : 'Play downloaded songs'}
                >
                  {isGroupPlaying ? <PauseIcon size={13} /> : <PlayIcon size={13} />}
                </button>
                <button
                  type="button"
                  onClick={() => void removeAlbumDownloads(group.title, group.tracks)}
                  className="grid size-8 place-items-center rounded-full bg-quinary text-secondary hover:bg-red/20 hover:text-red"
                  aria-label={`Remove ${group.title} downloads`}
                  title="Remove downloaded songs"
                >
                  <Trash2 size={14} />
                </button>
              </li>
            ) : (
              <li key={group.key} className="group flex flex-col">
                <div className="group/art relative mb-2 overflow-hidden rounded-artwork-md bg-quinary artwork-stroke">
                  <Artwork src={group.thumbnail} displayWidth={280} radius="var(--radius-artwork-medium)" />
                  {isGroupCurrent && (
                    <PlayingIndicator
                      playing={isGroupPlaying}
                      className="pointer-events-none absolute bottom-2.5 left-2.5 z-1 group-hover/art:invisible"
                    />
                  )}
                  <div className="pointer-events-none absolute inset-0 z-2 rounded-[inherit] bg-lockup-hover opacity-0 transition-opacity duration-100 ease-in group-focus-visible/art:opacity-100 group-hover/art:opacity-100">
                    <button
                      type="button"
                      onClick={() => (isGroupCurrent ? togglePlay() : playList(group.tracks, 0, DOWNLOADS_CONTEXT))}
                      aria-label={isGroupPlaying ? `Pause ${group.title}` : `Play ${group.title}`}
                      className="pointer-events-auto absolute bottom-2.5 left-2.5 grid size-[30px] place-items-center rounded-full bg-thin-material text-white group-hover/art:[backdrop-filter:saturate(180%)_blur(16px)] hover:bg-key-bg"
                    >
                      {isGroupPlaying ? <PauseIcon size={15} /> : <PlayIcon size={15} />}
                    </button>
                  </div>
                  <button
                    type="button"
                    onClick={() => void removeAlbumDownloads(group.title, group.tracks)}
                    aria-label={`Remove ${group.title} downloads`}
                    title="Remove downloaded songs"
                    className="absolute top-2 right-2 z-3 grid size-7 place-items-center rounded-full bg-thin-material text-white opacity-0 transition-opacity duration-100 ease-in group-hover/art:opacity-100 group-hover/art:[backdrop-filter:saturate(180%)_blur(16px)] hover:bg-red/85"
                  >
                    <Trash2 size={13} />
                  </button>
                </div>
                <div className="truncate type-callout-emphasized text-primary">
                  {albumHref(group.albumId) ? (
                    <PrefetchLink to={albumHref(group.albumId)!} className="hover:underline">
                      {group.title}
                    </PrefetchLink>
                  ) : (
                    group.title
                  )}
                </div>
                <div className="truncate type-caption-1 text-secondary">
                  {group.tracks.length} {group.tracks.length === 1 ? 'song' : 'songs'}
                  {group.totalBytes > 0 ? ` · ${formatFileSize(group.totalBytes)}` : ''}
                </div>
              </li>
            );
          })}
        </ul>
      ) : (
        <ul
          className={
            view === 'list'
              ? 'mx-(--body-gutter) divide-y divide-divider'
              : `${seeAllGrid} mt-0!`
          }
        >
          {artistGroups.map((group) => {
            const isArtistCurrent = group.tracks.some((t) =>
              isTrackRowCurrent(nowPlaying, activeSource, t, { source: DOWNLOADS_SOURCE }),
            );
            const isArtistPlaying = isArtistCurrent && playerPlaying;
            return view === 'list' ? (
              <li
                key={group.key}
                className="group/row flex items-center gap-3.5 rounded-row px-2 py-2.5 transition-colors hover:bg-tracklist-hover"
              >
                <div className="relative size-12 shrink-0 overflow-hidden rounded-full artwork-stroke">
                  <Artwork src={group.thumbnail} displayWidth={48} radius="9999px" />
                  {isArtistCurrent && (
                    <PlayingIndicator
                      playing={isArtistPlaying}
                      className="pointer-events-none absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 group-hover/row:invisible"
                    />
                  )}
                </div>
                <div className="min-w-0 flex-1">
                  <div className="truncate type-body-emphasized text-primary">
                    {artistHref(group.artistId) ? (
                      <PrefetchLink to={artistHref(group.artistId)!} className="hover:underline">
                        {group.name}
                      </PrefetchLink>
                    ) : (
                      group.name
                    )}
                  </div>
                  <div className="truncate type-callout text-secondary">
                    {group.tracks.length} {group.tracks.length === 1 ? 'song' : 'songs'}
                    {group.totalBytes > 0 ? ` · ${formatFileSize(group.totalBytes)}` : ''}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => (isArtistCurrent ? togglePlay() : playList(group.tracks, 0, DOWNLOADS_CONTEXT))}
                  className="grid size-8 place-items-center rounded-full bg-quaternary text-primary hover:brightness-125"
                  aria-label={isArtistPlaying ? `Pause songs by ${group.name}` : `Play songs by ${group.name}`}
                  title={isArtistPlaying ? 'Pause' : 'Play downloaded songs'}
                >
                  {isArtistPlaying ? <PauseIcon size={13} /> : <PlayIcon size={13} />}
                </button>
              </li>
            ) : (
              <li key={group.key} className="group flex flex-col items-center text-center">
                <div className="group/art relative mb-2 w-full overflow-hidden rounded-full bg-quinary artwork-stroke shadow-[0_6px_16px_rgb(0_0_0/0.16)]">
                  <Artwork src={group.thumbnail} displayWidth={260} radius="9999px" />
                  {isArtistCurrent && (
                    <PlayingIndicator
                      playing={isArtistPlaying}
                      className="pointer-events-none absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 z-1 group-hover/art:invisible"
                    />
                  )}
                  <div className="pointer-events-none absolute inset-0 z-2 grid place-items-center rounded-full bg-lockup-hover opacity-0 transition-opacity duration-100 ease-in group-focus-visible/art:opacity-100 group-hover/art:opacity-100">
                    <button
                      type="button"
                      onClick={() => (isArtistCurrent ? togglePlay() : playList(group.tracks, 0, DOWNLOADS_CONTEXT))}
                      aria-label={isArtistPlaying ? `Pause songs by ${group.name}` : `Play songs by ${group.name}`}
                      className="pointer-events-auto grid size-10 place-items-center rounded-full bg-thin-material text-white group-hover/art:[backdrop-filter:saturate(180%)_blur(16px)] hover:bg-key-bg"
                    >
                      {isArtistPlaying ? <PauseIcon size={16} /> : <PlayIcon size={16} />}
                    </button>
                  </div>
                </div>
                <div className="w-full truncate type-body text-primary">
                  {artistHref(group.artistId) ? (
                    <PrefetchLink to={artistHref(group.artistId)!} className="hover:underline">
                      {group.name}
                    </PrefetchLink>
                  ) : (
                    group.name
                  )}
                </div>
                <div className="type-caption-1 text-secondary">
                  {group.tracks.length} {group.tracks.length === 1 ? 'song' : 'songs'}
                </div>
              </li>
            );
          })}
        </ul>
      )}

      {allEntries.length > 0 && (
        <footer className={detailFooter}>
          <p>Stored locally in Music/BitChord</p>
        </footer>
      )}

      {/* Sort & Overflow Menus */}
      {sortAnchor && (
        <Menu anchor={sortAnchor} placement="below-end" onClose={() => setSortAnchor(null)} label="Sort downloads" panelClassName="w-[228px]">
          <MenuHeader>Sort</MenuHeader>
          {SORT_OPTIONS.map((opt) => (
            <MenuItem
              key={opt.value}
              checked={sort === opt.value}
              onSelect={() => {
                setSort(opt.value);
                setSortAnchor(null);
              }}
            >
              {opt.label}
            </MenuItem>
          ))}
        </Menu>
      )}

      {moreAnchor && (
        <Menu anchor={moreAnchor} placement="below-end" onClose={() => setMoreAnchor(null)} label="Download actions" panelClassName="w-[240px]">
          <MenuItem
            icon={<CheckSquare size={17} />}
            disabled={filteredEntries.length === 0}
            onSelect={() => {
              setMoreAnchor(null);
              if (selecting) exitSelection();
              else setSelecting(true);
            }}
          >
            {selecting ? 'Exit selection' : 'Select songs'}
          </MenuItem>
          {desktop?.downloads?.list && (
            <MenuItem
              icon={<RefreshCw size={17} />}
              onSelect={() => {
                setMoreAnchor(null);
                void refreshDisk();
              }}
            >
              Scan folder
            </MenuItem>
          )}
          {desktop?.downloads?.reveal && (
            <MenuItem
              icon={<FolderOpen size={17} />}
              onSelect={() => {
                setMoreAnchor(null);
                void desktop!.downloads!.reveal(null);
              }}
            >
              Open Songs Folder
            </MenuItem>
          )}
          <MenuItem
            icon={<Settings size={17} />}
            onSelect={() => {
              setMoreAnchor(null);
              navigate('/settings/downloads');
            }}
          >
            Download Settings
          </MenuItem>
          {allEntries.length > 0 && (
            <>
              <MenuSeparator />
              <MenuItem
                icon={<Trash2 size={17} className="text-red" />}
                onSelect={() => {
                  setMoreAnchor(null);
                  setConfirmClearAll(true);
                }}
              >
                <span className="text-red">Remove All Downloads</span>
              </MenuItem>
            </>
          )}
        </Menu>
      )}

      {confirmClearAll && (
        <ConfirmDialog
          title="Remove all downloaded songs?"
          confirmLabel="Remove All"
          onCancel={() => setConfirmClearAll(false)}
          onConfirm={() => {
            setConfirmClearAll(false);
            void removeDownloadsByIds(
              allEntries.map((e) => e.videoId),
              'Removed all downloads',
            );
          }}
        >
          This deletes {allEntries.length} saved audio file{allEntries.length === 1 ? '' : 's'} along with downloaded lyrics and animated art sidecars from Music/BitChord.
        </ConfirmDialog>
      )}
    </div>
  );
}
