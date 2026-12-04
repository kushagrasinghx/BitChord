import { describe, expect, it } from 'vitest';
import { isItemAllowed, isTrackAllowed, looksAiGenerated } from './contentFilter';

describe('contentFilter', () => {
  it('detects common AI-generated music markers', () => {
    expect(looksAiGenerated('Bohemian Rhapsody (AI Cover)')).toBe(true);
    expect(looksAiGenerated('Chill Beats [AI]')).toBe(true);
    expect(looksAiGenerated('Midnight Drive - Suno AI')).toBe(true);
    expect(looksAiGenerated('Artificial Intelligence')).toBe(false);
    expect(looksAiGenerated('Midnight City')).toBe(false);
  });

  it('filters explicit and AI tracks when toggles are enabled', () => {
    const explicitTrack = { title: 'Song', artists: [{ id: null, name: 'Artist' }], explicit: true };
    const aiTrack = { title: 'Song (AI Cover)', artists: [{ id: null, name: 'Artist' }], explicit: false };
    const cleanTrack = { title: 'Song', artists: [{ id: null, name: 'Artist' }], explicit: false };

    expect(isTrackAllowed(explicitTrack, { hideExplicit: false, hideAiGenerated: false })).toBe(true);
    expect(isTrackAllowed(explicitTrack, { hideExplicit: true, hideAiGenerated: false })).toBe(false);
    expect(isTrackAllowed(aiTrack, { hideExplicit: false, hideAiGenerated: true })).toBe(false);
    expect(isTrackAllowed(cleanTrack, { hideExplicit: true, hideAiGenerated: true })).toBe(true);
  });

  it('filters music items uniformly', () => {
    expect(isItemAllowed({ title: 'Track [AI]', subtitle: 'Bot', explicit: false }, { hideExplicit: false, hideAiGenerated: true })).toBe(false);
    expect(isItemAllowed({ title: 'Track', subtitle: 'Artist', explicit: true }, { hideExplicit: true, hideAiGenerated: false })).toBe(false);
  });
});
