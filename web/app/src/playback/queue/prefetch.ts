import type { QueueEntry } from './timeline';

/** Grace period after a track starts or the queue changes before pre-fetching the next track. */
export const PREFETCH_GRACE_MS = 1500;

export type NextPrefetchPlan = { kind: 'repeat-one' } | { kind: 'index'; queue: QueueEntry[]; index: number } | null;

export interface NextPrefetchTarget {
  queue: QueueEntry[];
  index: number;
  entry: QueueEntry;
}

/**
 * Returns the next upcoming queue entry to pre-buffer on the spare deck while
 * the current track plays, or `null` when pre-fetching should stay idle.
 */
export function pickNextPrefetchEntry({
  status,
  automix,
  inParty,
  stopAfterTrack,
  fadeActive,
  mixing,
  nextPlan,
}: {
  status: string;
  automix: boolean;
  inParty: boolean;
  stopAfterTrack: boolean;
  fadeActive: boolean;
  mixing: boolean;
  nextPlan: NextPrefetchPlan;
}): NextPrefetchTarget | null {
  if (status !== 'playing') return null;
  if (stopAfterTrack || fadeActive || mixing) return null;
  // AutoMix already preloads the next track on the back deck for its own blend.
  if (automix && !inParty) return null;
  if (!nextPlan || nextPlan.kind !== 'index') return null;
  const entry = nextPlan.queue[nextPlan.index];
  if (!entry) return null;
  return { queue: nextPlan.queue, index: nextPlan.index, entry };
}
