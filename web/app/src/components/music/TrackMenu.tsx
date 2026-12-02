import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, Clapperboard, ListEnd, ListPlus, ListStart, MoreHorizontal, Music2, Sparkles, Star, Undo2 } from 'lucide-react';
import { useCallback, useEffect, useState, type MouseEvent } from 'react';
import { create } from 'zustand';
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
import { useUpgrades } from '@/addons/upgrade';
import { config } from '@/config';
import { useParty } from '@/party/listenTogether';
import { useVersionSwitch, versionsOf } from '@/playback/versionSwitch';
import { convertVersion, revertToOriginal, upgradeQuality, usePlayer } from '@/state/player';

/** The account's playlists, to add [videoIds] to; [onBack] adds a Back row (the song menu's submenu). */
export function PlaylistChoices({ videoIds, onDone, onBack }: { videoIds: string[]; onDone: () => void; onBack?: () => void }) {
  // The playlists on offer are the account's, whichever song is asked about.
  const options = usePlaylistOptions(videoIds[0]!, true);
  const add = useAddToPlaylist();
  return (
    <>
      {onBack && (
        <>
          <MenuItem icon={<ChevronLeft size={14} />} onSelect={onBack}>
            Back
          </MenuItem>
          <MenuSeparator />
        </>
      )}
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
            add.mutate({ playlistId: option.playlistId, videoIds });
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
  const ownSong = !track.videoId.startsWith('src:');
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
    return <PlaylistChoices videoIds={[track.videoId]} onDone={onClose} onBack={() => setView('main')} />;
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
      {/* An addon's row (src:…) isn't a YouTube Music song: nothing to favourite or add to a playlist. */}
      {signedIn && !track.videoId.startsWith('src:') && (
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

interface ContextMenu {
  track: Track;
  anchor: HTMLElement;
  point: { x: number; y: number };
  /** Tells each opening apart: a right-click on another row opens a fresh menu. */
  key: number;
}

let opened = 0;

/** The song menu a right-click opened: one at a time, drawn by TrackContextMenuHost. */
const useContextMenu = create<{ menu: ContextMenu | null }>(() => ({ menu: null }));
const closeContextMenu = () => useContextMenu.setState({ menu: null });

/**
 * A right-click handler that opens [track]'s menu (the ⋯ button's) at the
 * pointer. Shift keeps the browser's own menu; null leaves the click alone.
 *
 *   <div onContextMenu={trackContextMenu(track)}>
 */
export function trackContextMenu(track: Track | null) {
  return (event: MouseEvent<HTMLElement>) => {
    if (!track || event.shiftKey) return;
    event.preventDefault();
    event.stopPropagation();
    useContextMenu.setState({
      menu: { track, anchor: event.currentTarget, point: { x: event.clientX, y: event.clientY }, key: ++opened },
    });
  };
}

/** Mounted once in the shell: draws the song menu a right-click asked for. */
export function TrackContextMenuHost() {
  const menu = useContextMenu((s) => s.menu);
  if (!menu) return null;
  return (
    <Menu key={menu.key} anchor={menu.anchor} point={menu.point} onClose={closeContextMenu} label={menu.track.title}>
      <TrackMenuItems track={menu.track} onClose={closeContextMenu} />
    </Menu>
  );
}
