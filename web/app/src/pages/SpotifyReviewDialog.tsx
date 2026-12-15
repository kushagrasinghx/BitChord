import { useQuery } from '@tanstack/react-query';
import type { SpotifyTrack } from '@bitchord/shared/bridge';
import { Check, ChevronDown } from 'lucide-react';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { Dialog, DialogButton, dialogField } from '@/components/Dialog';
import { Artwork } from '@/components/music/Artwork';
import { formatDuration } from '@/components/music/links';
import type { Track } from '@/data/music/types';
import { reviewCandidates, searchQuery } from '@/data/spotify/api';
import type { SpotifyRowsHandle } from '@/data/spotify/queries';
import { reviewRows, type UserPick } from '@/data/spotify/spotifyMatch';

/** Songs offered per track: enough to find the right one, few enough to read. */
const SHOWN = 6;

const artistsOf = (track: Pick<Track, 'artists'>) => track.artists.map((a) => a.name).join(', ');

/**
 * The tracks whose match is a guess or that found nothing (MatchReviewSheet on
 * the phone), one at a time: pick the right YouTube Music song from a search,
 * or leave the track out of the import. Choices apply on Done and are
 * remembered for the track; Cancel, Escape or the scrim drop them.
 */
export function SpotifyReviewDialog({
  rows,
  onClose,
  search = reviewCandidates,
}: {
  rows: SpotifyRowsHandle;
  onClose: () => void;
  /** Songs to offer for a track, best first (reviewCandidates). */
  search?: (query: string, track: SpotifyTrack) => Promise<Track[]>;
}) {
  // The order is fixed when the dialog opens, so rows don't move under the pointer as choices land.
  const [items] = useState(() => reviewRows(rows.rows));
  const [choices, setChoices] = useState<ReadonlyMap<number, UserPick>>(new Map());
  const [expanded, setExpanded] = useState<number | null>(items[0] ?? null);
  const guesses = items.filter((i) => rows.rows[i]?.guess).length;
  const missing = items.length - guesses;

  const choose = (index: number, pick: UserPick) => {
    setChoices((current) => new Map(current).set(index, pick));
    const next = items[items.indexOf(index) + 1];
    setExpanded(next ?? null);
  };

  const summary = [
    guesses > 0 ? `${guesses} ${guesses === 1 ? 'song is a best guess' : 'songs are best guesses'}` : null,
    missing > 0 ? `${missing} ${missing === 1 ? 'song was' : 'songs were'} not found` : null,
  ]
    .filter(Boolean)
    .join(' and ');

  return (
    <Dialog
      title="Review matches"
      description={`${summary}. Pick the right song for each, or leave it out of the import.`}
      onClose={onClose}
      actions={
        <>
          <DialogButton onClick={onClose}>Cancel</DialogButton>
          <DialogButton
            tone="primary"
            onClick={() => {
              rows.applyReview(choices);
              onClose();
            }}
          >
            {choices.size ? `Save ${choices.size} ${choices.size === 1 ? 'choice' : 'choices'}` : 'Done'}
          </DialogButton>
        </>
      }
    >
      <ul className="-mx-2 flex max-h-[min(56vh,520px)] flex-col overflow-y-auto overscroll-contain">
        {items.map((index) => (
          <ReviewItem
            key={index}
            index={index}
            row={rows.rows[index]!}
            rows={rows}
            search={search}
            choice={choices.get(index)}
            expanded={expanded === index}
            onToggle={() => setExpanded((open) => (open === index ? null : index))}
            onChoose={(pick) => choose(index, pick)}
          />
        ))}
      </ul>
    </Dialog>
  );
}

interface ReviewItemProps {
  index: number;
  row: Track;
  rows: SpotifyRowsHandle;
  search: (query: string, track: SpotifyTrack) => Promise<Track[]>;
  choice: UserPick | undefined;
  expanded: boolean;
  onToggle: () => void;
  onChoose: (pick: UserPick) => void;
}

function ReviewItem({ index, row, rows, search, choice, expanded, onToggle, onChoose }: ReviewItemProps) {
  const spotify = rows.spotifyTrack(index);
  const panelId = useId();
  const status = !choice
    ? row.guess
      ? `Best guess: ${row.title} by ${artistsOf(row)}`
      : 'Not found on YouTube Music'
    : choice.kind === 'left-out'
      ? 'Left out of the import'
      : `Your pick: ${choice.track.title} by ${artistsOf(choice.track)}`;
  if (!spotify) return null;

  return (
    <li className="flex flex-col">
      <button
        type="button"
        className="flex items-center gap-3 rounded-[10px] px-2 py-2 text-start hover:bg-quinary focus-visible:outline-2 focus-visible:outline-key"
        aria-expanded={expanded}
        aria-controls={panelId}
        onClick={onToggle}
      >
        <span className="w-10 shrink-0">
          <Artwork src={spotify.imageUrl} displayWidth={40} radius="var(--radius-artwork-small)" />
        </span>
        <span className="flex min-w-0 flex-1 flex-col">
          <span className="truncate type-body text-primary">{spotify.title}</span>
          <span className="truncate type-callout text-secondary">
            {spotify.artist}
            {spotify.durationMs > 0 ? ` • ${formatDuration(Math.round(spotify.durationMs / 1000))}` : ''}
          </span>
          <span className={`truncate type-callout ${choice ? 'text-primary' : 'text-secondary'}`}>{status}</span>
        </span>
        {choice && <Check size={16} strokeWidth={2.4} className="shrink-0 text-key" aria-label="Chosen" />}
        <ChevronDown
          size={16}
          strokeWidth={2.2}
          aria-hidden="true"
          className={`shrink-0 text-secondary transition-transform duration-200 ease-out motion-reduce:transition-none ${expanded ? 'rotate-180' : ''}`}
        />
      </button>
      {expanded && (
        <div id={panelId} className="flex flex-col gap-1 ps-[60px] pe-2 pb-3">
          <ReviewPanel
            spotifyTitle={spotify.title}
            initialQuery={searchQuery(spotify)}
            search={(query) => search(query, spotify)}
            spotifyId={spotify.id}
            current={choice?.kind === 'confident' ? choice.track.videoId : !choice && row.guess ? row.videoId : null}
            leftOut={choice?.kind === 'left-out'}
            onChoose={onChoose}
          />
        </div>
      )}
    </li>
  );
}

interface ReviewPanelProps {
  spotifyTitle: string;
  spotifyId: string;
  initialQuery: string;
  search: (query: string) => Promise<Track[]>;
  /** The song now standing for the track, if any. */
  current: string | null;
  leftOut: boolean;
  onChoose: (pick: UserPick) => void;
}

function ReviewPanel({ spotifyTitle, spotifyId, initialQuery, search, current, leftOut, onChoose }: ReviewPanelProps) {
  const [draft, setDraft] = useState(initialQuery);
  const [query, setQuery] = useState(initialQuery);
  const field = useRef<HTMLInputElement>(null);
  useEffect(() => field.current?.focus({ preventScroll: true }), []);
  const results = useQuery({
    queryKey: ['spotify', 'review', spotifyId, query],
    queryFn: () => search(query),
    enabled: query.trim().length > 0,
    staleTime: 5 * 60_000,
  });
  const shown = useMemo(() => results.data?.slice(0, SHOWN) ?? [], [results.data]);
  const option =
    'flex w-full items-center gap-3 rounded-[10px] px-2 py-1.5 text-start hover:bg-quinary focus-visible:outline-2 focus-visible:outline-key';

  return (
    <>
      <input
        ref={field}
        className={dialogField}
        type="search"
        aria-label={`Search YouTube Music for ${spotifyTitle}`}
        value={draft}
        onChange={(e) => setDraft(e.target.value)}
        onKeyDown={(e) => {
          if (e.key !== 'Enter') return;
          e.preventDefault();
          setQuery(draft);
        }}
      />
      <div role="status" className="type-callout text-secondary empty:hidden">
        {results.isFetching ? 'Searching…' : results.isError ? 'The search failed. Press Enter to try again.' : results.isSuccess && !shown.length ? 'No songs found. Try other words.' : ''}
      </div>
      <ul className="flex flex-col" aria-label="Songs to choose from">
        {shown.map((track) => {
          const selected = !leftOut && track.videoId === current;
          return (
            <li key={track.videoId}>
              <button type="button" className={option} aria-pressed={selected} onClick={() => onChoose({ kind: 'confident', track })}>
                <span className="w-8 shrink-0">
                  <Artwork src={track.thumbnail} displayWidth={32} radius="var(--radius-artwork-small)" />
                </span>
                <span className="flex min-w-0 flex-1 flex-col">
                  <span className="truncate type-body text-primary">{track.title}</span>
                  <span className="truncate type-callout text-secondary">
                    {artistsOf(track)}
                    {track.durationSec ? ` • ${formatDuration(track.durationSec)}` : ''}
                  </span>
                </span>
                {selected && <Check size={16} strokeWidth={2.4} className="shrink-0 text-key" aria-hidden="true" />}
              </button>
            </li>
          );
        })}
        <li>
          <button type="button" className={option} aria-pressed={leftOut} onClick={() => onChoose({ kind: 'left-out' })}>
            <span className="flex-1 type-body text-primary">Leave out of the import</span>
            {leftOut && <Check size={16} strokeWidth={2.4} className="shrink-0 text-key" aria-hidden="true" />}
          </button>
        </li>
      </ul>
    </>
  );
}
