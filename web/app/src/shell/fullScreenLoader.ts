import { lazy } from 'react';

let cached: Promise<{ default: typeof import('./FullScreenPlayer').FullScreenPlayer }> | null = null;

/** Shared lazy loader so hovering/playing warms the chunk before the first tap. */
export function preloadFullScreenPlayer() {
  return (cached ??= import('./FullScreenPlayer').then((m) => {
    void import('./LyricsPanel').then((l) => l.preloadLyricFont());
    return { default: m.FullScreenPlayer };
  }));
}

export const FullScreenPlayer = lazy(preloadFullScreenPlayer);
