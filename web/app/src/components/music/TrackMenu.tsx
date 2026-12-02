import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, MoreHorizontal } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import {
  AddToPlaylistIcon,
  AlbumIcon,
  ArtistIcon,
  AutomixIcon,
  CopyLogIcon,
  DislikeFilledIcon,
  DislikeIcon,
  DownloadIcon,
  HistoryIcon,
  InfoIcon,
  LikeFilledIcon,
  LikeIcon,
  MusicNoteIcon,
  PlayLastIcon,
  PlayNextIcon,
  RadioIcon,
  RemoveFromPlaylistIcon,
  ShareIcon,
  SleepTimerIcon,
  UpgradeIcon,
  VideoIcon,
} from '@/components/icons/MenuIcons';
import {
  Menu,
  MenuHeader,
  MenuItem,
  MenuQuickAction,
  MenuQuickActions,
  MenuSeparator,
  type MenuPlacement,
} from '@/components/Menu';
import {
  useAddToPlaylist,
  useLikeStatus,
  usePlaylistOptions,
  useSetLiked,
  useSignedIn,
} from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { useAddons } from '@/addons/store';
import { useUpgrades } from '@/addons/upgrade';
import { config } from '@/config';
import { useParty } from '@/party/listenTogether';
import type { QueueSource } from '@/playback/queue/timeline';
import { useVersionSwitch, versionsOf } from '@/playback/versionSwitch';
import { convertVersion, revertToOriginal, upgradeQuality, usePlayer } from '@/state/player';

export type TrackMenuVariant = 'outside' | 'now-playing';

const SLEEP_PRESETS = [5, 15, 30, 45, 60] as const;

function PlaylistChoices({ videoId, onDone, onBack }: { videoId: string; onDone: () => void; onBack: () => void }) {
  const options = usePlaylistOptions(videoId, true);
  const add = useAddToPlaylist();
  return (
    <>
      <MenuItem icon={<ChevronLeft size={14} />} onSelect={onBack}>
        Back
      </MenuItem>
      <MenuSeparator />
      <MenuHeader>Add to Playlist</MenuHeader>
      {options.isPending && (
        <MenuItem disabled onSelect={() => {}}>
          Loading…
        </MenuItem>
      )}
      {options.isError && (
        <MenuItem disabled onSelect={() => {}}>
          Couldn’t load your playlists
        </MenuItem>
      )}
      {options.data?.length === 0 && (
        <MenuItem disabled onSelect={() => {}}>
          No playlists yet
        </MenuItem>
      )}
      {options.data?.map((option) => (
        <MenuItem
          key={option.playlistId}
          onSelect={() => {
            add.mutate({ playlistId: option.playlistId, videoId });
            onDone();
          }}
        >
          {option.title}
        </MenuItem>
      ))}
    </>
  );
}

/** UI layout matching Android's SleepTimerPicker submenu (actions wired in Phase 4). */
function SleepTimerChoices({ onBack }: { onBack: () => void }) {
  return (
    <>
      <MenuItem icon={<ChevronLeft size={14} />} onSelect={onBack}>
        Back
      </MenuItem>
      <MenuSeparator />
      <MenuHeader>Sleep timer</MenuHeader>
      <MenuItem checked={null} onSelect={onBack}>
        After this song
      </MenuItem>
      {SLEEP_PRESETS.map((minutes) => (
        <MenuItem key={minutes} checked={null} onSelect={onBack}>
          {minutes === 60 ? '1 hour' : `${minutes} min`}
        </MenuItem>
      ))}
      <MenuItem checked={null} onSelect={onBack}>
        Custom
      </MenuItem>
      <MenuSeparator />
      <MenuItem checked={false} onSelect={onBack}>
        Fade out
      </MenuItem>
    </>
  );
}

function QuickActionsGroup({
  track,
  signedIn,
  onClose,
}: {
  track: Track;
  signedIn: boolean;
  onClose: () => void;
}) {
  const status = useLikeStatus(signedIn && !track.videoId.startsWith('src:') ? track.videoId : null);
  const setLiked = useSetLiked();
  const liked = status.data === 'LIKE';
  const disliked = status.data === 'DISLIKE';
  const noopClose = onClose;

  return (
    <MenuQuickActions>
      {signedIn && !track.videoId.startsWith('src:') && (
        <MenuQuickAction
          icon={liked ? <LikeFilledIcon size={20} /> : <LikeIcon size={20} />}
          label="Like"
          active={liked}
          disabled={status.isPending}
          onSelect={() => {
            setLiked.mutate({ videoId: track.videoId, liked: !liked });
            onClose();
          }}
        />
      )}
      {signedIn && !track.videoId.startsWith('src:') && (
        <MenuQuickAction
          icon={disliked ? <DislikeFilledIcon size={20} /> : <DislikeIcon size={20} />}
          label="Dislike"
          active={disliked}
          disabled={status.isPending}
          onSelect={noopClose}
        />
      )}
      <MenuQuickAction icon={<ShareIcon size={20} />} label="Share" onSelect={noopClose} />
    </MenuQuickActions>
  );
}

/**
 * The playing song's own rows: which copy ("Revert to Original" over an
 * addon's, "Upgrade Quality" over YouTube's) and which cut ("Convert to Audio"
 * / "Convert to Video").
 */
function NowPlayingItems({ track, onClose }: { track: Track; onClose: () => void }) {
  const stream = usePlayer((s) => (s.nowPlaying?.videoId === track.videoId ? s.nowPlaying.stream : null));
  const current = usePlayer((s) => s.nowPlaying?.videoId === track.videoId);
  const hasAddons = useAddons((s) => s.playFromAddons && s.sources.some((source) => source.enabled));
  const upgrading = useUpgrades((s) => s.upgrading.includes(track.videoId));
  const noBetter = useUpgrades((s) => s.noBetter?.videoId === track.videoId);
  const inParty = useParty((s) => !!s.code);
  const ownSong = !track.videoId.startsWith('src:');
  const versions = useQuery({
    queryKey: ['versions', track.videoId],
    queryFn: () => versionsOf(track),
    enabled: current && ownSong && !inParty,
    staleTime: Infinity,
    retry: false,
  });
  const switching = useVersionSwitch((s) => s.switching === track.videoId);
  const missing = useVersionSwitch((s) => s.missing.includes(track.videoId));
  if (!current || !ownSong) return null;

  const isVideo = versions.data?.isVideo ?? !track.album;
  const copyRow = config.desktop && stream && hasAddons && (stream.mode === 'addon' || !isVideo);
  const versionRow = !inParty;
  if (!copyRow && !versionRow) return null;
  return (
    <>
      <MenuSeparator />
      {copyRow &&
        (stream.mode === 'addon' ? (
          <MenuItem icon={<UpgradeIcon size={17} />} onSelect={() => (onClose(), revertToOriginal())}>
            Revert to Original
          </MenuItem>
        ) : (
          <MenuItem icon={<UpgradeIcon size={17} />} disabled={upgrading || noBetter} onSelect={() => (onClose(), void upgradeQuality())}>
            {upgrading ? 'Upgrading Quality…' : noBetter ? 'No Better Copy Found' : 'Upgrade Quality'}
          </MenuItem>
        ))}
      {versionRow && (
        <MenuItem
          icon={isVideo ? <MusicNoteIcon size={17} /> : <VideoIcon size={17} />}
          disabled={versions.isPending || switching || missing}
          onSelect={() => (onClose(), void convertVersion())}
        >
          {switching
            ? 'Converting…'
            : missing
              ? isVideo
                ? 'No Audio Version'
                : 'No Video Version'
              : isVideo
                ? 'Convert to Audio'
                : 'Convert to Video'}
        </MenuItem>
      )}
    </>
  );
}

function TrackMenuItems({
  track,
  variant,
  source,
  onClose,
}: {
  track: Track;
  variant: TrackMenuVariant;
  source?: QueueSource | null;
  onClose: () => void;
}) {
  const [view, setView] = useState<'main' | 'playlists' | 'sleep-timer'>('main');
  const signedIn = useSignedIn();
  const automix = usePlayer((s) => s.automix);

  if (view === 'playlists') {
    return <PlaylistChoices videoId={track.videoId} onDone={onClose} onBack={() => setView('main')} />;
  }
  if (view === 'sleep-timer') {
    return <SleepTimerChoices onBack={() => setView('main')} />;
  }

  const { playNext, addToQueue } = usePlayer.getState();
  const nowPlaying = variant === 'now-playing';
  const isAddonTrack = track.videoId.startsWith('src:');
  const canRemoveFromPlaylist = !nowPlaying && signedIn && !isAddonTrack && source?.type === 'playlist';
  const canRemoveFromHistory = !nowPlaying && signedIn && !isAddonTrack && source?.type === 'library' && source.id === 'recent';
  const showPlaylistGroup = (signedIn && !isAddonTrack) || canRemoveFromPlaylist;
  const artistNames = track.artists.map((a) => a.name).filter(Boolean).join(', ');
  const showAlbum = Boolean(track.album?.id || track.album?.name || nowPlaying);
  const showArtist = track.artists.length > 0 || nowPlaying;
  const noopClose = onClose;

  return (
    <>
      <QuickActionsGroup track={track} signedIn={signedIn} onClose={onClose} />

      {nowPlaying && <NowPlayingItems track={track} onClose={onClose} />}

      {showPlaylistGroup && (
        <>
          <MenuSeparator />
          {signedIn && !isAddonTrack && (
            <MenuItem
              icon={<AddToPlaylistIcon size={17} />}
              trailing={<ChevronRight size={14} />}
              onSelect={() => setView('playlists')}
            >
              Add to playlist
            </MenuItem>
          )}
          {canRemoveFromPlaylist && (
            <MenuItem icon={<RemoveFromPlaylistIcon size={17} />} onSelect={noopClose}>
              Remove from this playlist
            </MenuItem>
          )}
        </>
      )}

      <MenuSeparator />
      <MenuItem icon={<RadioIcon size={17} />} onSelect={noopClose}>
        Start radio
      </MenuItem>
      <MenuItem icon={<PlayNextIcon size={17} />} onSelect={() => (onClose(), playNext([track]))}>
        Play next
      </MenuItem>
      <MenuItem icon={<PlayLastIcon size={17} />} onSelect={() => (onClose(), addToQueue([track]))}>
        Add to queue
      </MenuItem>
      <MenuItem icon={<DownloadIcon size={17} />} onSelect={noopClose}>
        Download
      </MenuItem>
      {canRemoveFromHistory && (
        <MenuItem icon={<HistoryIcon size={17} />} onSelect={noopClose}>
          Remove from history
        </MenuItem>
      )}

      <MenuSeparator />
      {showAlbum && (
        <MenuItem icon={<AlbumIcon size={17} />} description={track.album?.name ?? null} onSelect={noopClose}>
          Open album
        </MenuItem>
      )}
      {showArtist && (
        <MenuItem icon={<ArtistIcon size={17} />} description={artistNames || null} onSelect={noopClose}>
          Open artist
        </MenuItem>
      )}
      <MenuItem icon={<InfoIcon size={17} />} onSelect={noopClose}>
        Song Info
      </MenuItem>

      {nowPlaying && (
        <>
          <MenuSeparator />
          <MenuItem
            icon={<SleepTimerIcon size={17} />}
            trailing={<ChevronRight size={14} />}
            onSelect={() => setView('sleep-timer')}
          >
            Sleep timer
          </MenuItem>
          {automix && (
            <MenuItem icon={<AutomixIcon size={17} />} onSelect={noopClose}>
              Automix overview
            </MenuItem>
          )}
          <MenuItem icon={<CopyLogIcon size={17} />} onSelect={noopClose}>
            Copy log
          </MenuItem>
        </>
      )}
    </>
  );
}

/**
 * The ⋯ button for a track: `'now-playing'` (miniplayer & full-screen player)
 * or `'outside'` (track rows, cards, and search results), matching Android's
 * SongActionsMenu without "Remove from cache" or "Lyrics offset".
 */
export function TrackMenu({
  track,
  className,
  placement,
  variant = 'outside',
  source,
  onOpenChange,
}: {
  track: Track;
  className?: string;
  /** Where the menu opens from the button; the player's sit at the bottom of the window. */
  placement?: MenuPlacement;
  /** Now Playing (PlayerBar + FullScreenPlayer) vs Outside Playing Now (rows/cards/search). */
  variant?: TrackMenuVariant;
  /** Optional container context for playlist/history-specific actions. */
  source?: QueueSource | null;
  /** Told when the menu opens and closes; most mounts don't need to know. */
  onOpenChange?: (open: boolean) => void;
}) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);
  useEffect(() => {
    onOpenChange?.(anchor !== null);
  }, [anchor, onOpenChange]);

  return (
    <>
      <button
        className={className}
        aria-label={`More options for ${track.title}`}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        data-open={anchor !== null || undefined}
        onClick={(event) => {
          event.stopPropagation();
          setAnchor(anchor ? null : event.currentTarget);
        }}
        onDoubleClick={(event) => event.stopPropagation()}
      >
        <MoreHorizontal size={18} strokeWidth={2} />
      </button>
      {anchor && (
        <Menu
          anchor={anchor}
          placement={placement}
          onClose={close}
          label={track.title}
          panelClassName="w-[252px]"
        >
          <TrackMenuItems track={track} variant={variant} source={source} onClose={close} />
        </Menu>
      )}
    </>
  );
}
