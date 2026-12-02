import { createContext, useContext } from 'react';
import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { MusicItem } from './types';

/** Deep enough to be useful, shallow enough that the list stays scannable (SearchHistory.kt MAX_ENTRIES). */
export const MAX_RECENT_SEARCHES = 20;

/**
 * What was found by searching lately, kept in this browser only, as the phone
 * keeps it on the device (app/.../data/settings/SearchHistory.kt): the song,
 * album, artist or playlist picked from the results, with its artwork, rather
 * than the words typed, so the list shows what was actually wanted. Newest
 * first; picking something already here moves it to the top.
 */
export const useSearchHistory = create<{
  items: MusicItem[];
  record: (item: MusicItem) => void;
  remove: (id: string) => void;
  clear: () => void;
}>()(
  persist(
    (set) => ({
      items: [],
      record: (item) => set((s) => ({ items: [item, ...s.items.filter((i) => i.id !== item.id)].slice(0, MAX_RECENT_SEARCHES) })),
      remove: (id) => set((s) => ({ items: s.items.filter((i) => i.id !== id) })),
      clear: () => set({ items: [] }),
    }),
    { name: 'bitchord:search-history', version: 1 },
  ),
);

/**
 * Set by the search page around its results, so the shared cards there record
 * what was picked; elsewhere it's null and the cards record nothing.
 */
export const SearchPick = createContext<((item: MusicItem) => void) | null>(null);

/**
 * A click inside [item]'s card that picks the item itself: its play button or
 * its own link, not its ⋯ menu or a link to someone else (a byline's artist).
 */
export function isPickOf(target: EventTarget, href: string | null): boolean {
  if (!(target instanceof Element) || target.closest('[aria-haspopup]')) return false;
  const link = target.closest('a');
  return !link || link.getAttribute('href') === href;
}

/** Records [item] as picked, inside the search page; a no-op anywhere else. */
export function usePick(item: MusicItem): () => void {
  const record = useContext(SearchPick);
  return () => record?.(item);
}

/** The click-capture handler for a card's root: records the item when the click picks it. */
export function usePickRecorder(item: MusicItem, href: string | null) {
  const record = useContext(SearchPick);
  return record ? (e: React.MouseEvent) => isPickOf(e.target, href) && record(item) : undefined;
}
