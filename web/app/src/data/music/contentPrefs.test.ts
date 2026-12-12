import { describe, expect, it } from 'vitest';
import { shouldShowHomeShelf, type ContentPrefs } from './contentPrefs';

const BASE: ContentPrefs = {
  showDailyMixes: true,
  showRecentlyPlayed: true,
  hideQuickPicks: false,
  hideCharts: false,
  hidePodcasts: false,
  hiddenShelfKeywords: [],
};

describe('shouldShowHomeShelf', () => {
  it('shows all shelves by default', () => {
    expect(shouldShowHomeShelf('Quick picks', BASE)).toBe(true);
    expect(shouldShowHomeShelf('Top Charts', BASE)).toBe(true);
    expect(shouldShowHomeShelf('Podcasts for you', BASE)).toBe(true);
  });

  it('filters built-in shelf categories when enabled', () => {
    expect(shouldShowHomeShelf('Quick picks', { ...BASE, hideQuickPicks: true })).toBe(false);
    expect(shouldShowHomeShelf('India Charts', { ...BASE, hideCharts: true })).toBe(false);
    expect(shouldShowHomeShelf('Popular Episodes', { ...BASE, hidePodcasts: true })).toBe(false);
  });

  it('filters custom shelf keywords case-insensitively', () => {
    const prefs = { ...BASE, hiddenShelfKeywords: ['workout', 'sleep'] };
    expect(shouldShowHomeShelf('Workout Mixes', prefs)).toBe(false);
    expect(shouldShowHomeShelf('Deep Sleep Sounds', prefs)).toBe(false);
    expect(shouldShowHomeShelf('New Releases', prefs)).toBe(true);
  });
});
