import { ListEnd, ListPlus, ListStart, X } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Menu } from '@/components/Menu';
import { PlayIcon } from '@/components/icons/Transport';
import { useSignedIn } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import type { QueueSource } from '@/playback/queue/timeline';
import { usePlayer } from '@/state/player';
import { PlaylistChoices } from './TrackMenu';

/** A YouTube video id: what a YouTube playlist can hold (an addon's src: row or a local file isn't one). */
const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;

function typing(element: EventTarget | null): boolean {
  return element instanceof HTMLElement && (element.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(element.tagName));
}

/** Esc leaves selection; an open menu or dialog, or a text field, keeps its own Esc. */
export function useEscapeClears(active: boolean, clear: () => void) {
  useEffect(() => {
    if (!active) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented || typing(event.target)) return;
      // Asked of the page, not the focus: a menu still loading its rows leaves focus on its button.
      if (document.querySelector('[role="menu"], [role="dialog"], [role="alertdialog"]')) return;
      event.preventDefault();
      clear();
    };
    // Captured ahead of the app's own Esc (closing a panel), so one press does one thing.
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [active, clear]);
}

const action =
  'flex items-center gap-1.5 rounded-[8px] px-2 py-1.5 type-callout-emphasized text-primary hover:bg-quinary focus-visible:bg-quinary disabled:text-tertiary';

/**
 * What a selection of songs can do: Play, Play Next, Add to Queue and Add to
 * Playlist, floating over the list above the player pill for as long as
 * anything is selected.
 */
export function SelectionBar({ tracks, source, onClear }: { tracks: Track[]; source: QueueSource | null; onClear: () => void }) {
  const signedIn = useSignedIn();
  const [picker, setPicker] = useState<HTMLElement | null>(null);
  const closePicker = useCallback(() => setPicker(null), []);
  const done = (run: () => void) => () => {
    run();
    onClear();
  };
  return (
    // Sticks to the window's foot, over the rows, while the list is on screen; at the list's end it takes its own
    // place under the last row rather than covering it.
    <div className="pointer-events-none sticky bottom-[calc(var(--player-bottom-offset)+var(--player-pill-height)+12px)] z-10 pt-3">
      <div className="flex justify-center px-4">
        <div
          className="glass-pill pointer-events-auto relative flex min-h-11 max-w-full items-center gap-1 overflow-x-auto rounded-[12px] px-2 [scrollbar-width:none]"
          role="toolbar"
          aria-label="Selected songs"
        >
          <span className="flex-none px-2 type-body-emphasized text-primary tabular-nums" aria-live="polite">
            {tracks.length} selected
          </span>
          <button className={action} onClick={done(() => usePlayer.getState().playTracks(tracks, 0, source ?? { title: 'Selection', type: 'other' }))}>
            <PlayIcon size={14} /> Play
          </button>
          <button className={action} onClick={done(() => usePlayer.getState().playNext(tracks, source))}>
            <ListStart size={16} /> Play Next
          </button>
          <button className={action} onClick={done(() => usePlayer.getState().addToQueue(tracks, source))}>
            <ListEnd size={16} /> Add to Queue
          </button>
          {signedIn && tracks.every((t) => YOUTUBE_ID.test(t.videoId)) && (
            <button
              className={action}
              aria-haspopup="menu"
              aria-expanded={picker !== null}
              onClick={(e) => setPicker(picker ? null : e.currentTarget)}
            >
              <ListPlus size={16} /> Add to Playlist
            </button>
          )}
          <button className={`${action} px-1.5`} aria-label="Clear selection" title="Clear selection (Esc)" onClick={onClear}>
            <X size={16} />
          </button>
        </div>
      </div>
      {picker && (
        <Menu anchor={picker} placement="above-end" onClose={closePicker} label="Add to Playlist">
          <PlaylistChoices
            videoIds={tracks.map((t) => t.videoId)}
            onDone={() => {
              closePicker();
              onClear();
            }}
          />
        </Menu>
      )}
    </div>
  );
}
