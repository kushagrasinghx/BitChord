import { describe, expect, it } from 'vitest';
import { playlistMoves, type PlaylistMove } from './playlistOrder';

// PlaylistOrderTest.kt's cases. A move replayed as YouTube applies it.
function apply(current: string[], moves: PlaylistMove[]): string[] {
  const list = [...current];
  for (const move of moves) {
    list.splice(list.indexOf(move.setVideoId), 1);
    list.splice(move.before === null ? list.length : list.indexOf(move.before), 0, move.setVideoId);
  }
  return list;
}

describe('playlistMoves (PlaylistOrder.kt)', () => {
  it('sends nothing for an unchanged order', () => {
    expect(playlistMoves(['a', 'b', 'c'], ['a', 'b', 'c'])).toEqual([]);
  });

  it('moves one song dragged up in one step', () => {
    const current = ['a', 'b', 'c', 'd'];
    const target = ['d', 'a', 'b', 'c'];
    expect(playlistMoves(current, target)).toEqual([{ setVideoId: 'd', before: 'a' }]);
    expect(apply(current, playlistMoves(current, target))).toEqual(target);
  });

  it('moves one song dragged to the end to the end', () => {
    const current = ['a', 'b', 'c', 'd'];
    const target = ['b', 'c', 'd', 'a'];
    expect(playlistMoves(current, target)).toEqual([{ setVideoId: 'a', before: null }]);
    expect(apply(current, playlistMoves(current, target))).toEqual(target);
  });

  it('replays any rearrangement to the target', () => {
    const current = Array.from({ length: 30 }, (_, i) => `e${i + 1}`);
    let seed = 7;
    const random = () => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31);
    for (let n = 0; n < 50; n++) {
      const target = [...current].sort(() => random() - 0.5);
      expect(apply(current, playlistMoves(current, target))).toEqual(target);
    }
  });

  it('moves all but one to reverse', () => {
    const current = ['a', 'b', 'c', 'd', 'e'];
    const target = [...current].reverse();
    expect(playlistMoves(current, target)).toHaveLength(current.length - 1);
    expect(apply(current, playlistMoves(current, target))).toEqual(target);
  });

  it('leaves lists that no longer match alone', () => {
    expect(playlistMoves(['a', 'b'], ['b', 'a', 'c'])).toEqual([]);
    expect(playlistMoves(['a', 'b'], ['b', 'c'])).toEqual([]);
  });
});
