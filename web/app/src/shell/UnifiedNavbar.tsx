import { useEffect, useState } from 'react';
import { ChevronLeft, ChevronRight, CircleUserRound, Menu, Settings } from 'lucide-react';
import { useLocation, useNavigate } from 'react-router';
import { MdOutlineExtension } from 'react-icons/md';
import { PrefetchLink, PrefetchNavLink } from '@/components/PrefetchLink';
import { LogoMark } from '@/components/icons/LogoMark';
import { HomeIcon, SearchIcon } from '@/components/icons/NavIcons';
import { SearchField } from '@/components/music/SearchField';
import { config } from '@/config';
import { desktop, nativeBridgeInvoke } from '@/desktop';
import { useExtensionUpdate } from '@/extension/useExtensionUpdate';
import { useYtAuth } from '@/extension/useYtAuth';
import { useUi } from '@/state/ui';
import { AccountButton } from './AccountButton';
import { getLastNonSettingsHref, isSettingsPath, scrollPageToTop } from './navigationMemory';

// Wesper's unified navbar buttons: quiet bordered circles, no fill change on
// hover beyond a step up in tone; the active quick-nav button takes the accent.
// Bare icons only: the navbar carries no blocks, borders or backgrounds;
// state shows through colour alone (active quick-nav takes the accent).
const navBtn =
  'grid size-11 flex-none place-items-center rounded-full text-primary transition-[color,scale] duration-100 ease-in active:scale-95 disabled:opacity-40';
const quickBtn =
  'grid size-10 flex-none place-items-center rounded-full text-secondary transition-[color] duration-100 ease-in hover:text-primary aria-[current=page]:text-key';

/**
 * Wesper's unified navbar (its `.main-header` + `.search-nav-controls`): one
 * sticky glass pill across the top of the content — a bordered control group
 * (menu, back/forward, quick-nav icons) beside the search field, with the
 * compact account button at the right. There is no sidebar any more; the
 * menu button opens the library drawer (Sidebar.tsx).
 */
export function UnifiedNavbar() {
  const location = useLocation();
  const navigate = useNavigate();
  const setDrawerOpen = useUi((s) => s.setDrawerOpen);
  const update = useExtensionUpdate();
  const accountReady = useYtAuth().state === 'ready';
  const query = new URLSearchParams(location.search).get('q') ?? '';
  // Over an artist hero the bar floats transparent with white icons (the
  // hero's top scrim keeps them legible); once the page scrolls, it takes
  // the page tint's own colours on a subtle glass pill.
  const overHero = location.pathname.startsWith('/artist/');
  const [scrolled, setScrolled] = useState(false);
  useEffect(() => {
    const el = document.getElementById('scrollable-page');
    if (!el) return;
    const onScroll = () => setScrolled(el.scrollTop > 8);
    onScroll();
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => el.removeEventListener('scroll', onScroll);
  }, []);
  const heroTokens =
    overHero && !scrolled
      ? '[--systemPrimary:#ffffffeb] [--systemSecondary:#ffffffa8] [--systemTertiary:#ffffff8c] [--labelDivider:#ffffff33] [--keyColor:#ffffff] [--keyColor-rgb:245,245,245] [--onKeyColor:#0a0a0a]'
      : '';
  const scrolledGlass = scrolled
    ? 'rounded-[17px] bg-[color-mix(in_srgb,var(--pageBG)_55%,transparent)] shadow-[0_10px_28px_rgba(0,0,0,0.18)] backdrop-blur-[14px] backdrop-saturate-[1.5]'
    : '';
  const inSettings = isSettingsPath(location.pathname);
  // Keep the floating bar clear of the frameless window's own controls
  // (minimize/close here; a third button where the shell can maximize).
  const hasWindowControls = Boolean(desktop?.windowControls && desktop.platform !== 'darwin');
  const controlsPad = hasWindowControls ? (desktop!.windowControls!.maximize ? 'pe-[136px]' : 'pe-[92px]') : '';

  const search = (q: string) => navigate(q ? `/search?q=${encodeURIComponent(q)}` : '/search');
  const back = () => {
    const index = (window.history.state as { idx?: number } | null)?.idx ?? 0;
    if (index > 0) navigate(-1);
    else navigate('/home');
  };
  const settings = () => {
    if (inSettings) navigate(getLastNonSettingsHref(), { state: { restoreScroll: true } });
    else navigate('/settings');
  };

  return (
    <header
      className={`sticky top-2 z-(--z-web-chrome) mx-(--body-gutter) mt-2 mb-1 max-sm:mx-3 ${controlsPad} ${heroTokens} ${scrolledGlass}`}
      onPointerDown={(e) => {
        // Frameless move: pressing the bar's own background hands the
        // gesture to the OS window move; buttons/fields stay clickable.
        if (!config.nativeShell || e.button !== 0) return;
        if ((e.target as HTMLElement).closest('button, a, input, [role="slider"]')) return;
        void nativeBridgeInvoke('bitchord.window.startDrag')?.catch(() => undefined);
      }}
    >
      <div className="flex items-center gap-2 px-2 py-3">
        <PrefetchLink
          to="/home"
          state={{ restoreScroll: true }}
          className="hidden flex-none items-center gap-2 px-1.5 md:inline-flex"
          aria-label="BitChord, Home"
          onClick={(e) => {
            if (location.pathname === '/home') {
              e.preventDefault();
              scrollPageToTop();
            }
          }}
        >
          <LogoMark size={26} className="transition-colors duration-200 [color:var(--artist-icon,var(--systemPrimary))]" />
          <span className="font-display text-[21px] leading-[26px] font-bold tracking-[-0.01em]">BitChord</span>
        </PrefetchLink>

        <div
          className="flex flex-none items-center gap-1"
          aria-label="Navigation"
        >
          <button type="button" className={navBtn} aria-label="Open menu" title="Library" onClick={() => setDrawerOpen(true)}>
            <Menu size={23} strokeWidth={2.6} />
          </button>
          <button type="button" className={navBtn} aria-label="Back" title="Go Back" onClick={back}>
            <ChevronLeft size={24} strokeWidth={2.8} />
          </button>
          <button type="button" className={navBtn} aria-label="Forward" title="Go Forward" onClick={() => navigate(1)}>
            <ChevronRight size={24} strokeWidth={2.8} />
          </button>
          <span className="mx-1 h-7 w-px flex-none bg-divider" aria-hidden="true" />
          <div className="flex items-center gap-1 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
            <PrefetchNavLink to="/home" className={quickBtn} aria-label="Home" title="Home">
              <HomeIcon size={22} />
            </PrefetchNavLink>
            <PrefetchNavLink to="/search" className={quickBtn} aria-label="Search" title="Search">
              <SearchIcon size={22} />
            </PrefetchNavLink>
            <button
              type="button"
              className={quickBtn}
              aria-label={inSettings ? 'Close Settings' : 'Settings'}
              title={inSettings ? 'Back to previous page' : 'Settings'}
              aria-current={inSettings || undefined}
              onClick={settings}
            >
              <Settings size={20} strokeWidth={2.4} />
            </button>
          </div>
        </div>

        <div className="hidden min-w-0 flex-1 px-1 min-[820px]:block">
          <div className="mx-auto w-full max-w-[492px]">
            <SearchField initial={query} onSearch={search} bare />
          </div>
        </div>

        <div className="ml-auto flex flex-none items-center gap-2 min-[820px]:ml-0">
          {!config.desktop && (
            <PrefetchNavLink to="/extension" className={`${quickBtn} relative`} aria-label="BitChord Extension" title="BitChord Extension">
              <MdOutlineExtension size={21} />
              {update.state === 'available' && (
                <span className="absolute top-0.5 right-0.5 size-2 rounded-full bg-key" title={`Version ${update.latest.version} is available`} />
              )}
            </PrefetchNavLink>
          )}
          {accountReady ? (
            <AccountButton compact />
          ) : (
            <PrefetchNavLink
              to="/settings"
              className="grid size-10 flex-none place-items-center rounded-full text-secondary transition-[color] duration-150 hover:text-primary"
              aria-label="Account"
              title="Account"
            >
              <CircleUserRound size={24} strokeWidth={2.2} />
            </PrefetchNavLink>
          )}
        </div>
      </div>
      <div className="px-2 pb-2 min-[820px]:hidden">
        <SearchField initial={query} onSearch={search} bare />
      </div>
    </header>
  );
}
