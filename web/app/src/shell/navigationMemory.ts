import { useEffect, useLayoutEffect, useRef, type RefObject } from 'react';
import { NavigationType, useLocation, useNavigationType } from 'react-router';

export interface RouteLocationLike {
  pathname: string;
  search?: string;
  hash?: string;
}

const MAX_SCROLL_ENTRIES = 100;
const RESTORE_TIMEOUT_MS = 600;
const SCROLL_EPSILON_PX = 2;

let lastNonSettingsHref = '/home';
let lastSearchHref = '/search';
const savedScrollByKey = new Map<string, number>();

export function isSettingsPath(pathname: string): boolean {
  return pathname === '/settings' || pathname.startsWith('/settings/');
}

export function toHref(location: RouteLocationLike): string {
  return `${location.pathname}${location.search ?? ''}${location.hash ?? ''}`;
}

export function scrollKey(location: Pick<RouteLocationLike, 'pathname' | 'search'>): string {
  return `${location.pathname}${location.search ?? ''}`;
}

/** Remembers the latest non-settings route and Search URL+query across tab/settings switches. */
export function recordLocation(location: RouteLocationLike): void {
  const href = toHref(location);
  if (!isSettingsPath(location.pathname)) {
    lastNonSettingsHref = href;
  }
  if (location.pathname === '/search') {
    lastSearchHref = href;
  }
}

export function getLastNonSettingsHref(): string {
  return lastNonSettingsHref;
}

export function getLastSearchHref(): string {
  return lastSearchHref;
}

export function saveRouteScroll(key: string, top: number): void {
  const clamped = Math.max(0, Math.round(top));
  if (savedScrollByKey.has(key)) savedScrollByKey.delete(key);
  savedScrollByKey.set(key, clamped);
  if (savedScrollByKey.size > MAX_SCROLL_ENTRIES) {
    const firstKey = savedScrollByKey.keys().next();
    if (!firstKey.done) savedScrollByKey.delete(firstKey.value);
  }
}

export function getSavedRouteScroll(key: string): number | undefined {
  return savedScrollByKey.get(key);
}

/** Restores scroll on browser history pops or explicit section/settings returns; starts fresh otherwise. */
export function resolveScrollTopForNavigation({
  key,
  navigationType,
  restoreState,
}: {
  key: string;
  navigationType: NavigationType;
  restoreState: unknown;
}): number {
  const wantsRestore =
    navigationType === NavigationType.Pop ||
    Boolean((restoreState as { restoreScroll?: boolean } | null)?.restoreScroll);
  if (!wantsRestore) return 0;
  return savedScrollByKey.get(key) ?? 0;
}

export function scrollPageToTop(): void {
  document.getElementById('scrollable-page')?.scrollTo({ top: 0, behavior: 'smooth' });
}

/** Reset helper for unit tests. */
export function resetNavigationMemory(): void {
  lastNonSettingsHref = '/home';
  lastSearchHref = '/search';
  savedScrollByKey.clear();
}

/**
 * Syncs route memory (`lastNonSettingsHref`, `lastSearchHref`) and preserves/restores
 * scroll position for `#scrollable-page` across route switches without letting short pages
 * like Settings clamp another page's saved offset.
 */
export function useRouteMemoryAndScroll(
  scrollRef: RefObject<HTMLElement | null>,
  contentRef: RefObject<HTMLElement | null>,
): void {
  const location = useLocation();
  const navigationType = useNavigationType();
  const key = scrollKey(location);

  recordLocation(location);

  // Track the rendered key vs committed key so DOM height clamping during route unmount
  // never overwrites the outgoing route's saved scroll offset.
  const latestKeyRef = useRef(key);
  latestKeyRef.current = key;
  const committedKeyRef = useRef(key);
  const restoringRef = useRef(false);

  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const onScroll = () => {
      if (restoringRef.current) return;
      if (committedKeyRef.current !== latestKeyRef.current) return;
      saveRouteScroll(committedKeyRef.current, el.scrollTop);
    };
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => el.removeEventListener('scroll', onScroll);
  }, [scrollRef]);

  useLayoutEffect(() => {
    const el = scrollRef.current;
    committedKeyRef.current = key;
    if (!el) return;

    const target = resolveScrollTopForNavigation({
      key,
      navigationType,
      restoreState: location.state,
    });

    if (target <= 0) {
      restoringRef.current = false;
      el.scrollTop = 0;
      return;
    }

    restoringRef.current = true;
    el.scrollTop = target;

    let cancelled = false;
    let rafId = 0;
    let observer: ResizeObserver | null = null;
    let timeoutId = 0;

    const finish = () => {
      if (cancelled) return;
      cancelled = true;
      cancelAnimationFrame(rafId);
      observer?.disconnect();
      clearTimeout(timeoutId);
      el.removeEventListener('wheel', finish);
      el.removeEventListener('touchstart', finish);
      el.removeEventListener('pointerdown', finish);
      // Wait a frame before re-enabling scroll saving so the programmatic scrollTop
      // write itself doesn't trigger a premature save before content finishes settling.
      requestAnimationFrame(() => {
        if (committedKeyRef.current === key) {
          restoringRef.current = false;
        }
      });
    };

    if (Math.abs(el.scrollTop - target) <= SCROLL_EPSILON_PX) {
      finish();
      return () => {
        cancelled = true;
      };
    }

    const tryApply = () => {
      if (cancelled) return;
      el.scrollTop = target;
      if (Math.abs(el.scrollTop - target) <= SCROLL_EPSILON_PX) finish();
    };

    el.addEventListener('wheel', finish, { passive: true, once: true });
    el.addEventListener('touchstart', finish, { passive: true, once: true });
    el.addEventListener('pointerdown', finish, { passive: true, once: true });

    rafId = requestAnimationFrame(tryApply);
    if (contentRef.current && typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(tryApply);
      observer.observe(contentRef.current);
    }
    timeoutId = window.setTimeout(finish, RESTORE_TIMEOUT_MS);

    return () => {
      cancelled = true;
      cancelAnimationFrame(rafId);
      observer?.disconnect();
      clearTimeout(timeoutId);
      el.removeEventListener('wheel', finish);
      el.removeEventListener('touchstart', finish);
      el.removeEventListener('pointerdown', finish);
    };
  }, [location.key, key, navigationType, location.state, scrollRef, contentRef]);
}
