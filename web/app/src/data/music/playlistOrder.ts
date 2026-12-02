/**
 * One step of a playlist reorder (PlaylistOrder.kt PlaylistMove): put the
 * entry [setVideoId] directly before [before], or at the end when it's null.
 * In set-video-ids, the only shape YouTube's ACTION_MOVE_VIDEO_BEFORE takes.
 */
export interface PlaylistMove {
  setVideoId: string;
  before: string | null;
}

/**
 * The moves that turn [current] into [target], both set-video-ids, fewest
 * first (PlaylistOrder.kt playlistMoves). Only entries outside the longest run
 * already in order move, so one dragged song is one move however far it went;
 * the rest are placed walking [target] from its end, each before the entry
 * that follows it, which by then is where it belongs. Empty when nothing
 * changed, or when the lists aren't the same entries.
 */
export function playlistMoves(current: string[], target: string[]): PlaylistMove[] {
  const ids = new Set(current);
  if (current.length !== target.length || ids.size !== current.length || target.some((id) => !ids.has(id)) || new Set(target).size !== target.length) return [];
  if (current.every((id, i) => id === target[i])) return [];
  const position = new Map(current.map((id, i) => [id, i]));
  const stay = new Set(longestIncreasingRun(target.map((id) => position.get(id)!)).map((i) => target[i]));
  const moves: PlaylistMove[] = [];
  for (let i = target.length - 1; i >= 0; i--) {
    if (!stay.has(target[i]!)) moves.push({ setVideoId: target[i]!, before: target[i + 1] ?? null });
  }
  return moves;
}

/** Indices into [values] of one longest strictly increasing subsequence. */
function longestIncreasingRun(values: number[]): number[] {
  if (!values.length) return [];
  // tails[k]: index of the smallest tail of an increasing run of length k + 1.
  const tails: number[] = [];
  const previous = values.map(() => -1);
  for (let i = 0; i < values.length; i++) {
    let low = 0;
    let high = tails.length;
    while (low < high) {
      const mid = (low + high) >>> 1;
      if (values[tails[mid]!]! < values[i]!) low = mid + 1;
      else high = mid;
    }
    if (low > 0) previous[i] = tails[low - 1]!;
    tails[low] = i;
  }
  const run: number[] = [];
  for (let at = tails[tails.length - 1]!; at >= 0; at = previous[at]!) run.push(at);
  return run.reverse();
}
