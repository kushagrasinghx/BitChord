// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest';
import { isPickOf, MAX_RECENT_SEARCHES, useSearchHistory } from './searchHistory';
import type { MusicItem } from './types';

const item = (id: string): MusicItem => ({
  kind: 'song',
  id,
  title: id,
  subtitle: '',
  artists: [],
  album: null,
  thumbnail: null,
  wide: false,
  durationSec: null,
  explicit: false,
});

describe('recent searches (SearchHistory.kt)', () => {
  it('keeps the newest first, moves a repeat to the top, and stops at the cap', () => {
    const { record } = useSearchHistory.getState();
    for (let i = 0; i < MAX_RECENT_SEARCHES + 5; i++) record(item(`s${i}`));
    record(item('s10'));
    const ids = useSearchHistory.getState().items.map((i) => i.id);
    expect(ids).toHaveLength(MAX_RECENT_SEARCHES);
    expect(ids[0]).toBe('s10');
    expect(ids.filter((id) => id === 's10')).toHaveLength(1);
    expect(ids).not.toContain('s0');
  });

  it('counts a click on the card or its own link as a pick, not its menu or a byline link', () => {
    document.body.innerHTML = `
      <div><button id="play">Play</button><a id="own" href="/album/A">A</a><a id="artist" href="/artist/B">B</a>
      <button id="menu" aria-haspopup="menu"><svg id="dots"></svg></button></div>`;
    const el = (id: string) => document.getElementById(id)!;
    expect(isPickOf(el('play'), null)).toBe(true);
    expect(isPickOf(el('own'), '/album/A')).toBe(true);
    expect(isPickOf(el('artist'), '/album/A')).toBe(false);
    expect(isPickOf(el('dots'), null)).toBe(false);
  });
});
