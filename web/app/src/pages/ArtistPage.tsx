import { Copy, ExternalLink, Heart, Upload } from 'lucide-react';
import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { useParams } from 'react-router';
import { Dialog, DialogButton, dialogField } from '@/components/Dialog';
import { toast } from '@/state/toast';
import { PrefetchLink } from '@/components/PrefetchLink';
import { BackButton } from '@/components/BackButton';
import { PlayIcon } from '@/components/icons/Transport';
import { Artwork } from '@/components/music/Artwork';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { TrackLockup } from '@/components/music/Lockups';
import { MotionArtwork } from '@/components/music/MotionArtwork';
import { browseHref, hrefFor } from '@/components/music/links';
import { playList, playTrack } from '@/components/music/play';
import {
  ShelfArrows,
  Shelves,
  ShelfTitle,
  TrackShelf,
  trackItem,
  useShelfScroll,
} from '@/components/music/ShelfView';
import { LoadError, NeedsExtension } from '@/components/music/States';
import { requestAppleAccess, useAppleArtistArt, useUngrantedAppleOrigins, type AppleArtistArt } from '@/data/apple/artistArt';
import { resolveMotionPlacement } from '@/data/apple/motion';
import { useAppleSettings } from '@/data/apple/motionArt';
import { useArtistSignature, usePreparedSignatureSrc, type ArtistSignature } from '@/data/artistSignature';
import { metered, useReducedMotion } from '@/data/spotify/canvas';
import { albumQuery, playlistQuery, useArtist, useYouTubeReady } from '@/data/music/queries';
import type { BrowseLink, MusicItem, Shelf, Track } from '@/data/music/types';
import type { QueueSource } from '@/playback/queue/timeline';
import { useArtworkColor, type ArtworkColor } from '@/lib/artworkColor';
import { useArtistIconColor, useIsDarkTheme, usePageTint } from '@/lib/usePageTint';
import { queryClient } from '@/lib/queryClient';
import { ArtistSkeleton } from '@/skeletons/PageSkeletons';
import { useUi } from '@/state/ui';

function luminance(color: string): number {
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(color.slice(i, i + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
}

function pickArtistIconColor(apple: AppleArtistArt | null, isDarkTheme: boolean): string | null {
  if (!apple) return null;
  const usable = (hex: string | null | undefined) => {
    if (!hex || hex === apple.background) return false;
    const lum = luminance(hex);
    return isDarkTheme ? lum >= 0.08 : lum <= 0.65;
  };
  if (usable(apple.keyColor)) return apple.keyColor;
  if (usable(apple.accent)) return apple.accent;
  return null;
}

function parseReleaseYear(subtitle: string): number {
  const match = subtitle.match(/\b(19|20)\d{2}\b/);
  return match ? Number(match[0]) : -1;
}

/** Picks the newest album/single/EP from the artist's shelves, falling back to playlists. */
function pickLatestRelease(shelves: Shelf[]): MusicItem | null {
  const albums = shelves.flatMap((shelf) => shelf.items.filter((item) => item.kind === 'album'));
  const candidates =
    albums.length > 0 ? albums : shelves.flatMap((shelf) => shelf.items.filter((item) => item.kind === 'playlist'));
  if (!candidates.length) return null;

  let best = candidates[0]!;
  let bestYear = parseReleaseYear(best.subtitle);
  for (let i = 1; i < candidates.length; i++) {
    const item = candidates[i]!;
    const year = parseReleaseYear(item.subtitle);
    if (year > bestYear) {
      best = item;
      bestYear = year;
    }
  }
  return best;
}

function extractSongCount(meta: string | undefined, trackCount: number | undefined): string | null {
  const match = meta?.match(/\b(\d+)\s+songs?\b/i);
  if (match) {
    const count = Number(match[1]);
    return `${count} ${count === 1 ? 'song' : 'songs'}`;
  }
  if (trackCount && trackCount > 0) {
    return `${trackCount} ${trackCount === 1 ? 'song' : 'songs'}`;
  }
  return null;
}

function useLatestRelease(item: MusicItem): {
  songCount: string | null;
  playing: boolean;
  onPlay: () => Promise<void>;
} {
  const { ready } = useYouTubeReady();
  const [playing, setPlaying] = useState(false);
  const album = useQuery({
    ...albumQuery(item.id),
    enabled: ready && item.kind === 'album' && item.id.length > 0,
  });
  const playlist = useInfiniteQuery({
    ...playlistQuery(item.id),
    enabled: ready && item.kind === 'playlist' && item.id.length > 0,
  });

  let songCount: string | null = null;
  if (item.kind === 'album' && album.data) {
    songCount = extractSongCount(album.data.meta, album.data.tracks.length);
  } else if (item.kind === 'playlist' && playlist.data) {
    const firstPage = playlist.data.pages[0];
    songCount = extractSongCount(firstPage?.header?.meta, firstPage?.tracks.length);
  }

  const onPlay = async () => {
    if (playing) return;
    setPlaying(true);
    try {
      if (item.kind === 'album') {
        const data = album.data ?? (ready && item.id ? await queryClient.ensureQueryData(albumQuery(item.id)) : null);
        if (data?.tracks.length) {
          playList(data.tracks, 0, {
            source: { title: data.title, type: 'album', id: data.id },
            fallbackArtwork: data.thumbnail,
            fallbackArtists: data.artists,
          });
          return;
        }
      } else if (item.kind === 'playlist') {
        const data =
          playlist.data ??
          (ready && item.id ? await queryClient.ensureInfiniteQueryData(playlistQuery(item.id)) : null);
        const firstPage = data?.pages[0];
        if (firstPage?.tracks.length) {
          playList(firstPage.tracks, 0, {
            source: { title: item.title, type: 'playlist', id: item.id },
            fallbackArtwork: firstPage.header?.thumbnail ?? item.thumbnail,
            fallbackArtists: firstPage.header?.artists?.length ? firstPage.header.artists : item.artists,
          });
          return;
        }
      }
      playTrack(item);
    } finally {
      setPlaying(false);
    }
  };

  return { songCount, playing, onPlay };
}

function LatestReleaseCard({ item }: { item: MusicItem }) {
  const href = hrefFor(item);
  const { songCount, playing, onPlay } = useLatestRelease(item);
  const meta = (
    <>
      {item.subtitle && <span className="truncate type-callout text-secondary">{item.subtitle}</span>}
      <span className="flex min-w-0 items-baseline type-body-emphasized text-primary group-hover/title:underline">
        <span className="min-w-0 line-clamp-2 break-words">{item.title}</span>
        {item.explicit && <ExplicitBadge />}
      </span>
      {songCount && <span className="truncate type-callout text-secondary">{songCount}</span>}
    </>
  );

  return (
    <section className="min-w-0 w-fit max-w-full" aria-label="Latest Release">
      <div className="mb-3.5 flex min-h-[22px] items-center">
        <h2 className="type-title-2-emphasized">Latest Release</h2>
      </div>
      <div className="inline-flex max-w-full items-center gap-4">
        <div className="group/art relative aspect-square size-[180px] sm:size-[196px] shrink-0 overflow-hidden rounded-artwork-lg shadow-[0_8px_24px_-6px_#00000066]">
          <Artwork src={item.thumbnail} displayWidth={400} aspect={1} radius="var(--radius-artwork-large)" />
          {href ? (
            <PrefetchLink to={href} className="absolute inset-0 z-1 rounded-[inherit]" aria-label={item.title} />
          ) : (
            <button
              type="button"
              className="absolute inset-0 z-1 rounded-[inherit]"
              aria-label={`Play ${item.title}`}
              onClick={() => void onPlay()}
            />
          )}
          <div className="pointer-events-none absolute inset-0 z-2 rounded-[inherit] bg-lockup-hover opacity-0 transition-opacity duration-100 ease-in group-hover/art:opacity-100" />
          <button
            type="button"
            className="pointer-events-auto absolute bottom-2.5 left-2.5 z-3 grid size-8 place-items-center rounded-full bg-[#00000066] text-white opacity-0 shadow-[0_2px_8px_#0000004d] ring-1 ring-white/15 [backdrop-filter:saturate(180%)_blur(16px)] transition-[opacity,transform,background-color] duration-150 group-hover/art:opacity-100 focus-visible:opacity-100 hover:scale-105 hover:bg-(--artist-icon,var(--keyColorBG)) active:scale-95 disabled:opacity-45"
            aria-label={`Play ${item.title}`}
            disabled={playing}
            onClick={(e) => {
              e.preventDefault();
              e.stopPropagation();
              void onPlay();
            }}
          >
            <PlayIcon size={15} />
          </button>
        </div>
        {href ? (
          <PrefetchLink to={href} className="group/title flex min-w-0 max-w-[168px] flex-col gap-0.5">
            {meta}
          </PrefetchLink>
        ) : (
          <button
            type="button"
            className="group/title flex min-w-0 max-w-[168px] flex-col gap-0.5 text-left"
            onClick={() => void onPlay()}
          >
            {meta}
          </button>
        )}
      </div>
    </section>
  );
}

/**
 * Shared horizontal scroller pairing Latest Release with Top Songs on desktop
 * so scrolling right glides Latest Release out alongside the track columns.
 */
function LatestAndTopSongs({
  latestRelease,
  tracks,
  topSongsSeeAll,
  source,
}: {
  latestRelease: MusicItem;
  tracks: Track[];
  topSongsSeeAll: BrowseLink | null;
  source: QueueSource;
}) {
  const { ref, edges, onScroll, page } = useShelfScroll<HTMLDivElement>();
  return (
    <div className="group/shelf relative pt-9">
      <div
        ref={ref}
        onScroll={onScroll}
        className="flex flex-col gap-y-8 md:flex-row md:items-start md:gap-x-7 md:-my-[15px] md:px-(--body-gutter) md:py-[15px] md:scroll-px-(--body-gutter) md:overflow-x-auto md:overflow-y-hidden md:overscroll-x-none md:snap-x md:snap-mandatory md:scroll-smooth md:motion-reduce:scroll-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
      >
        <div className="shrink-0 max-md:px-(--body-gutter) md:snap-start">
          <LatestReleaseCard item={latestRelease} />
        </div>
        <section className="min-w-0 md:flex-none" aria-label="Top Songs">
          <ShelfTitle
            title="Top Songs"
            to={topSongsSeeAll ? browseHref(topSongsSeeAll) : null}
            className="mb-3.5 flex min-h-[22px] items-center type-title-2-emphasized max-md:mx-(--body-gutter)"
          />
          <ul className="grid grid-flow-col grid-rows-[repeat(4,max-content)] auto-cols-[270px] gap-x-2.5 gap-y-0 *:min-w-0 *:snap-start max-md:-my-[15px] max-md:px-(--body-gutter) max-md:py-[15px] max-md:scroll-px-(--body-gutter) max-md:overflow-x-auto max-md:overflow-y-hidden max-md:overscroll-x-none max-md:snap-x max-md:snap-mandatory max-md:scroll-smooth max-md:[scrollbar-width:none] max-md:[&::-webkit-scrollbar]:hidden md:auto-cols-[295px] lg:auto-cols-[310px] lg:gap-x-5 xl:auto-cols-[330px]">
            {tracks.map((track, i) => (
              <li key={track.videoId}>
                <TrackLockup item={trackItem(track)} onPlay={() => playList(tracks, i, { source })} />
              </li>
            ))}
          </ul>
        </section>
      </div>
      <ShelfArrows edges={edges} page={page} />
    </div>
  );
}

function SignedByCaption({ name, className = '' }: { name: string; className?: string }) {
  return (
    <p className={`type-callout text-secondary ${className}`.trim()}>
      Signed by <span className="font-semibold text-primary">{name}</span>
    </p>
  );
}

/**
 * The name, Apple's title logo, or (when configured and no Apple logo exists)
 * the artist's handwritten signature with a "Signed by" caption underneath.
 * Until the image draws, the name stands in so the header is never empty.
 */
function ArtistName({
  name,
  apple,
  signature,
  darkSurface,
}: {
  name: string;
  apple: AppleArtistArt | null;
  signature: ArtistSignature | null;
  darkSurface: boolean;
}) {
  const logo = apple?.logoUrl ?? null;
  const activeSignature = logo === null ? signature : null;
  const prepared = usePreparedSignatureSrc(activeSignature, darkSurface);
  const imageSrc = logo ?? (activeSignature ? prepared.src : null);
  const isSignature = logo === null && activeSignature !== null;
  const aspect = isSignature
    ? Math.min(Math.max(activeSignature.aspect, 0.4), 6)
    : (apple?.logoAspect ?? 1);
  const [shown, setShown] = useState<string | null>(null);
  const imageShown = Boolean(imageSrc && shown === imageSrc);
  const svgFilter =
    isSignature && prepared.isSvg ? (darkSurface ? 'brightness(0) invert(1)' : 'brightness(0)') : undefined;

  return (
    <div className="flex w-full flex-col items-center">
      <h1
        className="type-header-emphasized text-[clamp(34px,5vw,64px)] leading-[1.05] text-primary [[data-tint=dark]_&]:[text-shadow:0_2px_20px_#00000059] [[data-theme=dark]_&]:[text-shadow:0_2px_20px_#00000059] [[data-tint=light]_&]:[text-shadow:none] data-logo:w-full data-logo:[text-shadow:none]"
        data-logo={imageShown || undefined}
      >
        {!imageShown && name}
        {imageSrc && (
          <img
            key={imageSrc}
            className={
              isSignature
                ? prepared.isSvg
                  ? 'mx-auto mt-0 mb-1 block h-[clamp(56px,11vh,112px)] w-auto max-w-[min(57%,448px)] object-contain'
                  : 'mx-auto mt-0 mb-1 block h-auto max-h-[min(calc((100vw-var(--web-navigation-width))/1.93*0.21),14.7vh)] w-auto max-w-[min(57%,448px)] object-contain [filter:drop-shadow(0_2px_12px_#00000033)]'
                : 'mx-auto mt-0 mb-1.5 block h-auto max-h-[min(calc((100vw-var(--web-navigation-width))/1.93*0.3),21vh)] w-auto max-w-[min(82%,640px)] [filter:drop-shadow(0_2px_16px_#00000040)]'
            }
            src={imageSrc}
            alt={imageShown ? name : ''}
            hidden={!imageShown}
            referrerPolicy="no-referrer"
            style={{
              aspectRatio: String(aspect),
              ...(svgFilter ? { filter: svgFilter } : {}),
            }}
            decoding="async"
            onLoad={() => setShown(imageSrc)}
          />
        )}
      </h1>
      {isSignature && imageShown && <SignedByCaption name={name} className="mt-0.5 text-center" />}
    </div>
  );
}

/** Handwritten signature shown at the end of the About section when Apple's logo owns the hero. */
function AboutSignature({
  signature,
  name,
  darkSurface,
}: {
  signature: ArtistSignature;
  name: string;
  darkSurface: boolean;
}) {
  const prepared = usePreparedSignatureSrc(signature, darkSurface);
  const [loaded, setLoaded] = useState<string | null>(null);
  const isLoaded = Boolean(prepared.src && loaded === prepared.src);
  const aspect = Math.min(Math.max(signature.aspect, 0.4), 6);
  const svgFilter = prepared.isSvg ? (darkSurface ? 'brightness(0) invert(1)' : 'brightness(0)') : undefined;

  if (!prepared.src) return null;
  return (
    <div className="flex flex-col items-start gap-2 md:flex-1 md:items-center md:justify-center md:pl-6">
      <img
        key={prepared.src}
        src={prepared.src}
        alt={isLoaded ? name : ''}
        hidden={!isLoaded}
        decoding="async"
        className="h-24 w-auto max-w-[min(280px,100%)] object-contain md:h-auto md:max-h-[185px] md:w-full"
        style={{
          aspectRatio: String(aspect),
          maxWidth: prepared.isSvg ? 'min(100%, 420px)' : 'min(100%, 340px)',
          ...(svgFilter ? { filter: svgFilter } : {}),
        }}
        onLoad={() => setLoaded(prepared.src)}
      />
      {isLoaded && <SignedByCaption name={name} className="md:text-center" />}
    </div>
  );
}

/**
 * An artist (report §4): full-bleed hero with the name and Play, Top Songs,
 * then shelves. Where Apple Music has the artist, the page takes Apple's
 * header as the phone does: its photograph, its title logo over it, its
 * colour behind the whole page, and its colour on the Play button.
 */
export default function ArtistPage() {
  const id = decodeURIComponent(useParams().id ?? '');
  const { missing } = useYouTubeReady();
  const artist = useArtist(id);
  const apple = useAppleArtistArt(artist.data?.name);
  const signature = useArtistSignature(artist.data?.name);
  const heroColor = useArtworkColor(apple ? null : artist.data?.heroImage);
  const appleUngranted = useUngrantedAppleOrigins();
  const motionEnabled = useAppleSettings((s) => s.motion);
  const reducedMotion = useReducedMotion();
  const covered = useUi((s) => s.fullScreen);
  const isDarkTheme = useIsDarkTheme();
  const [motionAspect, setMotionAspect] = useState<number | null>(null);
  const [heroEl, setHeroEl] = useState<HTMLDivElement | null>(null);
  const [heroContainerSize, setHeroContainerSize] = useState<{ width: number; height: number }>({ width: 0, height: 0 });
  const [ytHeroSize, setYtHeroSize] = useState<{ url: string; width: number; height: number } | null>(null);
  const [appleHeroSize, setAppleHeroSize] = useState<{ url: string; width: number; height: number } | null>(null);
  const [supportOpen, setSupportOpen] = useState(false);
  const allowMotion = motionEnabled && !reducedMotion && !metered();

  useEffect(() => {
    if (!heroEl) return;
    const sync = () => {
      const rect = heroEl.getBoundingClientRect();
      setHeroContainerSize((prev) =>
        prev.width === rect.width && prev.height === rect.height ? prev : { width: rect.width, height: rect.height },
      );
    };
    sync();
    const ro = new ResizeObserver(sync);
    ro.observe(heroEl);
    return () => ro.disconnect();
  }, [heroEl]);

  const tint = useMemo<ArtworkColor | null>(
    () => (apple ? { background: apple.background, dark: luminance(apple.background) < 0.34 } : heroColor),
    [apple, heroColor],
  );
  const darkSurface = tint ? tint.dark : isDarkTheme;
  usePageTint(tint);
  useArtistIconColor(pickArtistIconColor(apple, isDarkTheme));

  if (missing) return <NeedsExtension />;
  if (artist.isError) return <LoadError error={artist.error} onRetry={() => void artist.refetch()} />;
  if (!artist.data) return <ArtistSkeleton />;

  const data = artist.data;
  const aboutSignature = apple?.logoUrl ? signature : null;
  const topSongs = { title: `${data.name}: Top Songs`, type: 'artist' as const, id: data.id };
  const latestRelease = pickLatestRelease(data.shelves);
  const ytMatch = data.heroImage && ytHeroSize?.url === data.heroImage ? ytHeroSize : null;
  const appleMatch = apple && appleHeroSize?.url === apple.heroUrl ? appleHeroSize : null;
  const activeMotion = Boolean(apple?.motion && allowMotion);
  const staticAspect = appleMatch
    ? appleMatch.width / appleMatch.height
    : apple
      ? apple.heroAspect
      : ytMatch
        ? ytMatch.width / ytMatch.height
        : null;
  const heroAspect =
    activeMotion && motionAspect && motionAspect >= 1.35
      ? motionAspect
      : !activeMotion && staticAspect && staticAspect >= 1.35
        ? staticAspect
        : 1165 / 604;

  const staticHeroStyle = (natural: { width: number; height: number } | null): CSSProperties => {
    const placement = natural
      ? resolveMotionPlacement({
          videoWidth: natural.width,
          videoHeight: natural.height,
          containerWidth: heroContainerSize.width,
          containerHeight: heroContainerSize.height,
          layout: 'apple-hero',
        })
      : null;
    if (placement?.preserveCenteredBox) {
      return {
        width: 'auto',
        height: '100%',
        maxWidth: 'none',
        aspectRatio: String(placement.naturalAspect),
        left: '50%',
        right: 'auto',
        transform: 'translateX(-50%)',
        objectFit: placement.objectFit,
        objectPosition: placement.objectPosition,
        maskImage: 'linear-gradient(90deg, transparent 0%, #000 18%, #000 82%, transparent 100%)',
        WebkitMaskImage: 'linear-gradient(90deg, transparent 0%, #000 18%, #000 82%, transparent 100%)',
      };
    }
    return {
      objectFit: placement?.objectFit ?? 'cover',
      objectPosition: placement?.objectPosition ?? '50% 22%',
    };
  };

  const ytHeroStyle = staticHeroStyle(ytMatch);
  const appleHeroStyle = staticHeroStyle(
    appleMatch ?? (apple ? { width: apple.heroAspect, height: 1 } : null),
  );

  return (
    <>
      {/* The hero (report §4): full-bleed, tracks wide animation aspect when playing so it isn't stretched or clipped. */}
      <header
        className="relative w-full min-h-[340px] max-h-[min(704px,82vh)] overflow-hidden"
        style={{ aspectRatio: String(heroAspect) }}
      >
        <BackButton variant="overlay" className="absolute top-4 left-(--body-gutter) z-2" />
        <div ref={setHeroEl} className="relative size-full">
          {data.heroImage && (
            <img
              key={data.heroImage}
              ref={(img) => {
                if (img && img.complete && img.naturalWidth > 0) {
                  img.setAttribute('data-loaded', '');
                }
              }}
              className={`absolute inset-0 size-full opacity-0 transition-opacity duration-250 ease-in ${
                appleMatch ? 'opacity-0' : 'data-loaded:opacity-100'
              }`}
              style={ytHeroStyle}
              src={data.heroImage}
              alt=""
              referrerPolicy="no-referrer"
              loading="eager"
              decoding="async"
              draggable={false}
              onLoad={(e) => {
                const img = e.currentTarget;
                img.setAttribute('data-loaded', '');
                if (img.naturalWidth > 0 && img.naturalHeight > 0) {
                  setYtHeroSize({ url: data.heroImage!, width: img.naturalWidth, height: img.naturalHeight });
                }
              }}
            />
          )}
          {/* Apple's Mac/TV-quality photograph (and motion loop when available) fades in over YouTube's once it arrives. */}
          {apple && (
            <img
              key={apple.heroUrl}
              ref={(img) => {
                if (img && img.complete && img.naturalWidth > 0) {
                  img.setAttribute('data-loaded', '');
                }
              }}
              className="absolute inset-0 size-full opacity-0 transition-opacity duration-400 ease-in data-loaded:opacity-100"
              style={appleHeroStyle}
              src={apple.heroUrl}
              alt=""
              referrerPolicy="no-referrer"
              decoding="async"
              draggable={false}
              onLoad={(e) => {
                const img = e.currentTarget;
                img.setAttribute('data-loaded', '');
                if (img.naturalWidth > 0 && img.naturalHeight > 0) {
                  setAppleHeroSize({ url: apple.heroUrl, width: img.naturalWidth, height: img.naturalHeight });
                }
              }}
            />
          )}
          {apple?.motion && allowMotion && (
            <MotionArtwork
              key={apple.motion.url}
              motion={apple.motion}
              layout="apple-hero"
              onNaturalAspect={setMotionAspect}
              className="absolute inset-0 size-full opacity-0 transition-opacity duration-600 ease-in data-ready:opacity-100"
              playing={!covered}
            />
          )}
        </div>
        {/* Melt the left edge of the hero/animation cleanly into the page tint so no hard vertical seam shows beside the sidebar. */}
        <div
          className="pointer-events-none absolute inset-0 z-1 [backdrop-filter:blur(24px)] [mask-image:linear-gradient(90deg,#000_0%,#000_4%,transparent_16%)] max-sm:hidden"
          aria-hidden="true"
        />
        <div
          className="pointer-events-none absolute inset-0 z-1 bg-[linear-gradient(90deg,var(--page-tint,var(--pageBG))_0%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_86%,transparent)_3%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_48%,transparent)_8%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_14%,transparent)_13%,transparent_18%)] max-sm:hidden"
          aria-hidden="true"
        />
        {/* The image melts into the page at the bottom (Apple's masked blur frame), into Apple's colour when the page is tinted with it. */}
        <div
          className="pointer-events-none absolute inset-0 z-1 bg-[linear-gradient(180deg,transparent_45%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_70%,transparent)_80%,var(--page-tint,var(--pageBG))_100%)]"
          aria-hidden="true"
        />
        <div className="absolute inset-x-0 bottom-6 z-2 flex flex-col items-center gap-1.5 px-(--body-gutter) text-center">
          <ArtistName name={data.name} apple={apple} signature={signature} darkSurface={darkSurface} />
          {data.audience && <p className="type-callout-emphasized text-secondary">{data.audience}</p>}
          <div className="mt-2.5 flex items-center gap-3">
            <button
              // The 56px key-colour play button.
              className="grid size-14 place-items-center rounded-full bg-(--play-fill,var(--keyColorBG)) text-(--play-glyph,#fff) shadow-[0_2px_6px_-4px_#0006,inset_0_0_2px_#ffffff1a] disabled:opacity-40 enabled:hover:scale-[1.04]"
              // Apple's fill for the Play circle, with the triangle in the page's colour,
              // as the phone cuts it out of the circle; white without a key colour.
              style={
                apple
                  ? ({
                      '--play-fill': apple.keyColor ?? (tint?.dark ? '#ffffff' : '#111111'),
                      '--play-glyph': apple.background,
                    } as CSSProperties)
                  : undefined
              }
              aria-label={`Play ${data.name}`}
              disabled={!data.topSongs.length}
              onClick={() => playList(data.topSongs, 0, { source: topSongs })}
            >
              <PlayIcon size={26} />
            </button>
            <button
              type="button"
              onClick={() => setSupportOpen(true)}
              className="inline-flex h-10 items-center gap-1.5 rounded-pill border border-white/16 bg-black/35 px-4 type-subhead-emphasized text-white [backdrop-filter:blur(16px)] transition-colors hover:bg-black/50"
              title={`Support ${data.name} directly`}
            >
              <Heart size={15} className="text-key" />
              <span>Support</span>
            </button>
          </div>
          {supportOpen && <SupportSingerDialog artistId={data.id} artistName={data.name} onClose={() => setSupportOpen(false)} />}
          {!apple && appleUngranted.length > 0 && (
            // The lyrics panel's permission notice, as a pill over the photograph.
            <div className="mt-3 flex items-center gap-2.5 rounded-pill bg-[#0000004d] py-1.5 pr-2 pl-3.5 type-callout text-[#ffffffcc] [backdrop-filter:blur(20px)_saturate(1.6)]">
              <span>Apple Music artist art needs the extension’s permission.</span>
              <button
                className="flex-none rounded-pill bg-[#ffffff26] px-2.5 py-1 type-callout-emphasized text-white hover:bg-[#ffffff40]"
                // Stays until the extension confirms the grant (checked when this tab comes back).
                onClick={requestAppleAccess}
              >
                Allow
              </button>
            </div>
          )}
        </div>
      </header>

      {latestRelease && data.topSongs.length > 0 ? (
        <LatestAndTopSongs
          key={`${data.id}:${latestRelease.id}:${data.topSongs.length}`}
          latestRelease={latestRelease}
          tracks={data.topSongs}
          topSongsSeeAll={data.topSongsSeeAll}
          source={topSongs}
        />
      ) : (
        <>
          {latestRelease && (
            <div className="mx-(--body-gutter) pt-9">
              <LatestReleaseCard item={latestRelease} />
            </div>
          )}
          {data.topSongs.length > 0 && (
            <TrackShelf
              title="Top Songs"
              to={data.topSongsSeeAll ? browseHref(data.topSongsSeeAll) : null}
              tracks={data.topSongs}
              source={topSongs}
            />
          )}
        </>
      )}

      <Shelves shelves={data.shelves} />

      <ConcertsSection artistName={data.name} onOpenSupport={() => setSupportOpen(true)} />

      {(data.description || aboutSignature) && (
        <section
          className="mx-(--body-gutter) mt-3 mb-10 flex flex-col gap-6 md:flex-row md:items-center md:gap-10"
          aria-label={`About ${data.name}`}
        >
          <div className="min-w-0 md:max-w-[720px] md:flex-1">
            <h2 className="type-title-2-emphasized">About {data.name}</h2>
            {data.description && (
              <p className="mt-2 max-w-[720px] type-body-tall whitespace-pre-line text-secondary">{data.description}</p>
            )}
          </div>
          {aboutSignature && <AboutSignature signature={aboutSignature} name={data.name} darkSurface={darkSurface} />}
        </section>
      )}
    </>
  );
}

interface DirectArtistConfig {
  upiId?: string;
  tipUrl?: string;
  bandcampUrl?: string;
}

function SupportSingerDialog({ artistId, artistName, onClose }: { artistId: string; artistName: string; onClose: () => void }) {
  const storageKey = `bitchord:artist-support:${artistId}`;
  const fileRef = useRef<HTMLInputElement>(null);
  const [config, setConfig] = useState<DirectArtistConfig>(() => {
    try {
      return JSON.parse(localStorage.getItem(storageKey) ?? '{}') as DirectArtistConfig;
    } catch {
      return {};
    }
  });
  const [upiInput, setUpiInput] = useState(config.upiId ?? '');
  const [tipInput, setTipInput] = useState(config.tipUrl ?? '');

  const saveDirect = (next: DirectArtistConfig) => {
    setConfig(next);
    localStorage.setItem(storageKey, JSON.stringify(next));
    toast(`Saved direct support details for ${artistName}`);
  };

  const onImportJson = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.currentTarget.files?.[0];
    e.currentTarget.value = '';
    if (!file) return;
    try {
      const json = JSON.parse(await file.text()) as DirectArtistConfig;
      setUpiInput(json.upiId ?? '');
      setTipInput(json.tipUrl ?? '');
      saveDirect(json);
    } catch {
      toast('Invalid artist.json file');
    }
  };

  const bandcampSearch = config.bandcampUrl || `https://bandcamp.com/search?q=${encodeURIComponent(artistName)}`;

  return (
    <Dialog
      title={`Support ${artistName}`}
      description="Pay the singer directly with 0% platform cut. Import an artist.json file or save their direct UPI / tip page."
      onClose={onClose}
      actions={<DialogButton onClick={onClose}>Done</DialogButton>}
    >
      <div className="flex flex-col gap-3">
        <div className="flex flex-wrap gap-2">
          <a href={bandcampSearch} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1.5 rounded-pill bg-quaternary px-3 py-1.5 type-callout-emphasized text-primary hover:bg-quinary">
            Bandcamp <ExternalLink size={12} />
          </a>
          {config.tipUrl && (
            <a href={config.tipUrl} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1.5 rounded-pill bg-key-bg px-3 py-1.5 type-callout-emphasized text-white">
              Direct Tip Link <ExternalLink size={12} />
            </a>
          )}
          <input ref={fileRef} type="file" accept=".json,application/json" className="hidden" onChange={(e) => void onImportJson(e)} />
          <button type="button" onClick={() => fileRef.current?.click()} className="inline-flex items-center gap-1.5 rounded-pill bg-quaternary px-3 py-1.5 type-callout-emphasized text-primary hover:bg-quinary">
            <Upload size={12} /> Import artist.json
          </button>
        </div>
        {config.upiId && (
          <div className="flex items-center justify-between gap-2 rounded-[10px] bg-quinary px-3 py-2">
            <span className="truncate type-callout text-primary">UPI: {config.upiId}</span>
            <button
              type="button"
              onClick={() => {
                void navigator.clipboard?.writeText(config.upiId!);
                toast('Copied UPI ID');
              }}
              className="inline-flex items-center gap-1 rounded-pill bg-quaternary px-2.5 py-1 type-caption-1 text-primary hover:bg-white/15"
            >
              <Copy size={12} /> Copy
            </button>
          </div>
        )}
        <div className="grid gap-2 sm:grid-cols-2">
          <input className={dialogField} placeholder="Direct UPI ID (e.g. singer@upi)" value={upiInput} onChange={(e) => setUpiInput(e.target.value)} />
          <input className={dialogField} placeholder="Direct Tip / Merch URL" value={tipInput} onChange={(e) => setTipInput(e.target.value)} />
        </div>
        <DialogButton tone="primary" onClick={() => saveDirect({ ...config, upiId: upiInput.trim() || undefined, tipUrl: tipInput.trim() || undefined })}>
          Save Direct Support Info
        </DialogButton>
      </div>
    </Dialog>
  );
}

const CONCERT_CITY_KEY = 'bitchord:concert-city';
const CONCERT_CITIES = ['Kolkata', 'Mumbai', 'Delhi NCR', 'Bengaluru', 'Hyderabad', 'Pune', 'Chennai', 'Goa', 'India'];
const CONCERT_SOURCES: { label: string; host: string; path: string; primary?: boolean }[] = [
  { label: 'District', host: 'www.district.in', path: '/search?q=', primary: true },
  { label: 'BookMyShow', host: 'in.bookmyshow.com', path: '/search?q=' },
  { label: 'Bandsintown', host: 'www.bandsintown.com', path: '/search?q=' },
  { label: 'Songkick', host: 'www.songkick.com', path: '/search?query=' },
  { label: 'Setlist.fm', host: 'www.setlist.fm', path: '/search?query=' },
];

function ConcertsSection({ artistName, onOpenSupport }: { artistName: string; onOpenSupport: () => void }) {
  const [city, setCity] = useState<string>(() => {
    try {
      return localStorage.getItem(CONCERT_CITY_KEY) || 'Kolkata';
    } catch {
      return 'Kolkata';
    }
  });

  const onCityChange = (next: string) => {
    setCity(next);
    try {
      localStorage.setItem(CONCERT_CITY_KEY, next);
    } catch {
      // ignore storage errors
    }
  };

  const queryWithCity = encodeURIComponent(`${artistName} ${city}`);
  const artistQuery = encodeURIComponent(artistName);

  return (
    <section
      className="mx-(--body-gutter) mt-3 mb-6 rounded-[14px] border border-white/10 bg-white/[0.04] p-4"
      aria-label={`Concerts for ${artistName}`}
    >
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="type-title-3-emphasized text-primary">Concerts & Live Shows Near You</h2>
          <p className="mt-0.5 type-footnote text-secondary">
            Check upcoming {artistName} tour dates, tickets, and live sets in {city}.
          </p>
        </div>
        <label className="flex items-center gap-2 type-footnote text-secondary">
          <span>City</span>
          <select
            value={city}
            onChange={(e) => onCityChange(e.target.value)}
            className="rounded-pill border border-white/15 bg-quaternary px-3 py-1 type-callout text-primary outline-none focus:border-key"
          >
            {CONCERT_CITIES.map((c) => (
              <option key={c} value={c}>
                {c}
              </option>
            ))}
          </select>
        </label>
      </div>
      <div className="mt-3 flex flex-wrap gap-2">
        {CONCERT_SOURCES.map((src) => {
          const q = src.host === 'www.district.in' || src.host === 'in.bookmyshow.com' ? queryWithCity : artistQuery;
          const url = `https://${src.host}${src.path}${q}`;
          return (
            <a
              key={src.label}
              href={url}
              target="_blank"
              rel="noreferrer"
              className={`inline-flex items-center gap-1.5 rounded-pill px-3 py-1.5 type-callout-emphasized ${
                src.primary
                  ? 'bg-key-bg text-white hover:opacity-90'
                  : 'bg-quaternary text-primary hover:bg-quinary'
              }`}
            >
              {src.label} <ExternalLink size={12} />
            </a>
          );
        })}
        <PrefetchLink
          to={`/search?q=${encodeURIComponent(`${artistName} live concert`)}`}
          className="inline-flex items-center gap-1.5 rounded-pill bg-quaternary px-3 py-1.5 type-callout-emphasized text-primary hover:bg-quinary"
        >
          Find Live Sets
        </PrefetchLink>
        <button
          type="button"
          onClick={onOpenSupport}
          className="inline-flex items-center gap-1.5 rounded-pill bg-quaternary px-3 py-1.5 type-callout-emphasized text-primary hover:bg-quinary"
        >
          Tour & Merch Links
        </button>
      </div>
    </section>
  );
}
