import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, Clapperboard, ListEnd, ListPlus, ListStart, MoreHorizontal, Music2, Sparkles, Star, Undo2 } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator, type MenuPlacement } from '@/components/Menu';
import {
  useAddToPlaylist,
  useLikeStatus,
  usePlaylistOptions,
  useSetLiked,
  useSignedIn,
} from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { useAddons } from '@/addons/store';
import { isLocalId } from '@/data/local/ids';
import { useUpgrades } from '@/addons/upgrade';
import { config } from '@/config';
import { useParty } from '@/party/listenTogether';
import { useVersionSwitch, versionsOf } from '@/playback/versionSwitch';
import { convertVersion, revertToOriginal, upgradeQuality, usePlayer } from '@/state/player';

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

/** Favorite and Add to Playlist: the account's actions, signed in only. */
function AccountItems({ track, onClose, onPlaylists }: { track: Track; onClose: () => void; onPlaylists: () => void }) {
  const status = useLikeStatus(track.videoId);
  const setLiked = useSetLiked();
  const liked = status.data === 'LIKE';
  return (
    <>
      <MenuSeparator />
      <MenuItem
        icon={<Star size={15} fill={liked ? 'currentColor' : 'none'} />}
        disabled={status.isPending}
        onSelect={() => {
          setLiked.mutate({ videoId: track.videoId, liked: !liked });
          onClose();
        }}
      >
        {liked ? 'Unfavorite' : 'Favorite'}
      </MenuItem>
      <MenuItem icon={<ListPlus size={15} />} trailing={<ChevronRight size={14} />} onSelect={onPlaylists}>
        Add to Playlist
      </MenuItem>
    </>
  );
}

/**
 * The playing song's own rows, leading the menu as on the phone: which copy
 * ("Revert to Original" over an addon's, "Upgrade Quality" over YouTube's, on
 * the desktop app with an addon to ask) and which cut ("Convert to Audio" for
 * a music video, "Convert to Video" for a song). Only for the song in front.
 */
function NowPlayingItems({ track, onClose }: { track: Track; onClose: () => void }) {
  const stream = usePlayer((s) => (s.nowPlaying?.videoId === track.videoId ? s.nowPlaying.stream : null));
  const current = usePlayer((s) => s.nowPlaying?.videoId === track.videoId);
  const hasAddons = useAddons((s) => s.playFromAddons && s.sources.some((source) => source.enabled));
  const upgrading = useUpgrades((s) => s.upgrading.includes(track.videoId));
  const noBetter = useUpgrades((s) => s.noBetter?.videoId === track.videoId);
  const inParty = useParty((s) => !!s.code);
  // An addon's row, or a Local Music file: not YouTube Music's, so no copy or cut to switch to.
  const ownSong = !track.videoId.startsWith('src:') && !isLocalId(track.videoId);
  // Which cut this is, from YouTube Music's watch queue (asked once per song).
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
  // A music video is heard for its own audio: no addon copy to upgrade to (an addon-served one can still be reverted).
  const copyRow = config.desktop && stream && hasAddons && (stream.mode === 'addon' || !isVideo);
  const versionRow = !inParty;
  if (!copyRow && !versionRow) return null;
  return (
    <>
      {copyRow &&
        (stream.mode === 'addon' ? (
          <MenuItem icon={<Undo2 size={15} />} onSelect={() => (onClose(), revertToOriginal())}>
            Revert to Original
          </MenuItem>
        ) : (
          <MenuItem icon={<Sparkles size={15} />} disabled={upgrading || noBetter} onSelect={() => (onClose(), void upgradeQuality())}>
            {upgrading ? 'Upgrading Quality…' : noBetter ? 'No Better Copy Found' : 'Upgrade Quality'}
          </MenuItem>
        ))}
      {versionRow && (
        <MenuItem
          icon={isVideo ? <Music2 size={15} /> : <Clapperboard size={15} />}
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
      <MenuSeparator />
    </>
  );
}

function TrackMenuItems({ track, onClose }: { track: Track; onClose: () => void }) {
  const [view, setView] = useState<'main' | 'playlists'>('main');
  const signedIn = useSignedIn();
  if (view === 'playlists') {
    return <PlaylistChoices videoId={track.videoId} onDone={onClose} onBack={() => setView('main')} />;
  }
  const { playNext, addToQueue } = usePlayer.getState();
  return (
    <>
      <NowPlayingItems track={track} onClose={onClose} />
      <MenuItem icon={<ListStart size={15} />} onSelect={() => (onClose(), playNext([track]))}>
        Play Next
      </MenuItem>
      <MenuItem icon={<ListEnd size={15} />} onSelect={() => (onClose(), addToQueue([track]))}>
        Add to Queue
      </MenuItem>
      {/* An addon's row (src:…) or a Local Music file isn't a YouTube Music song: nothing to favourite or add to a playlist. */}
      {signedIn && !track.videoId.startsWith('src:') && !isLocalId(track.videoId) && (
        <AccountItems track={track} onClose={onClose} onPlaylists={() => setView('playlists')} />
      )}
    </>
  );
}

/**
 * The ⋯ button at the end of a track row (report §14): Play Next and Add to
 * Queue for everyone; Favorite and Add to Playlist signed in.
 */
export function TrackMenu({
  track,
  className,
  placement,
  onOpenChange,
}: {
  track: Track;
  className?: string;
  /** Where the menu opens from the button; the player's sit at the bottom of the window. */
  placement?: MenuPlacement;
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
        <Menu anchor={anchor} placement={placement} onClose={close} label={track.title}>
          <TrackMenuItems track={track} onClose={close} />
        </Menu>
      )}
    </>
  );
}
