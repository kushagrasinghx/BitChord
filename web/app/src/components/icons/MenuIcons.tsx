// SF Symbol-styled icons matching the Android app's SongActionsMenu (SfIcons.kt
// and BrokenHeart.kt), using currentColor so they adapt to glass menu themes.

import type { SVGProps } from 'react';

export { StarFilledIcon as LikeFilledIcon, StarIcon as LikeIcon } from './Transport';

type IconProps = Omit<SVGProps<SVGSVGElement>, 'children'> & { size?: number };

function strokeIcon(viewBox: string, render: () => React.ReactNode) {
  return function MenuSvgIcon({ size = 18, ...props }: IconProps) {
    return (
      <svg
        width={size}
        height={size}
        viewBox={viewBox}
        fill="none"
        stroke="currentColor"
        strokeWidth={1.85}
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
        {...props}
      >
        {render()}
      </svg>
    );
  };
}

/** BrokenHeart.Outline — split heart with zigzag crack. */
export const DislikeIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M10.8 19.6 4.4 13.5a4.6 4.6 0 0 1 6.4-6.6l.9.9-1.1 3.2 2.1 2.2-1.4 3.5z" />
    <path d="m13.2 19.6 6.4-6.1a4.6 4.6 0 0 0-6.4-6.6l-.3.3 1.2 3.3-2.1 2.2 1.5 3.6z" />
  </>
));

/** BrokenHeart.Fill — filled split heart with zigzag crack. */
export function DislikeFilledIcon({ size = 18, ...props }: IconProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" {...props}>
      <path d="M11.15 20.55 3.7 13.43a5.25 5.25 0 0 1 7.34-7.5l.65.65-1.12 3.27 2.08 2.21-1.5 3.75v4.74z" />
      <path d="m12.85 20.55 7.45-7.12a5.25 5.25 0 0 0-7.34-7.5l-.17.17 1.19 3.31-2.08 2.21 1.48 3.66-.53 5.27z" />
    </svg>
  );
}

/** SF square.and.arrow.up */
export const ShareIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M12 3.5v11" />
    <path d="m8.25 7.25 3.75-3.75 3.75 3.75" />
    <path d="M8.5 10.5H6.8A2.3 2.3 0 0 0 4.5 12.8v5.4a2.3 2.3 0 0 0 2.3 2.3h10.4a2.3 2.3 0 0 0 2.3-2.3v-5.4a2.3 2.3 0 0 0-2.3-2.3h-1.7" />
  </>
));

/** SF arrow.uturn.backward */
export const RevertIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="m8.5 5-4 4 4 4" />
    <path d="M4.5 9h10a4.75 4.75 0 0 1 0 9.5H10" />
  </>
));

/** SF sparkles */
export const UpgradeIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M10.5 3.75 12 8.25 16.5 9.75 12 11.25 10.5 15.75 9 11.25 4.5 9.75 9 8.25z" />
    <path d="M17.5 14.25 18.35 16.65 20.75 17.5 18.35 18.35 17.5 20.75 16.65 18.35 14.25 17.5 16.65 16.65z" />
    <path d="M17.5 3.75v3m-1.5-1.5h3" />
  </>
));

/** SF music.note */
export const MusicNoteIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M9.75 17.25V5.75l8.5-1.75v11.5" />
    <circle cx="7.25" cy="17.5" r="2.5" />
    <circle cx="15.75" cy="15.75" r="2.5" />
  </>
));

/** SF video */
export const VideoIcon = strokeIcon('0 0 24 24', () => (
  <>
    <rect x="3.25" y="6.25" width="12.25" height="11.5" rx="2.2" />
    <path d="m15.5 10.2 4.35-2.6a.9.9 0 0 1 1.4.76v7.28a.9.9 0 0 1-1.4.76l-4.35-2.6z" />
  </>
));

/** SF text.badge.plus */
export const AddToPlaylistIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.25 6.5h12.5" />
    <path d="M4.25 11.5h12.5" />
    <path d="M4.25 16.5h7.25" />
    <path d="M17 14v5.5" />
    <path d="M14.25 16.75h5.5" />
  </>
));

/** SF text.badge.minus */
export const RemoveFromPlaylistIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.25 6.5h12.5" />
    <path d="M4.25 11.5h12.5" />
    <path d="M4.25 16.5h7.25" />
    <path d="M14.25 16.75h5.5" />
  </>
));

/** SF dot.radiowaves.left.and.right */
export const RadioIcon = strokeIcon('0 0 24 24', () => (
  <>
    <circle cx="12" cy="12" r="1.4" fill="currentColor" stroke="none" />
    <path d="M8.75 8.75a4.6 4.6 0 0 0 0 6.5" />
    <path d="M15.25 8.75a4.6 4.6 0 0 1 0 6.5" />
    <path d="M6.1 6.1a8.35 8.35 0 0 0 0 11.8" />
    <path d="M17.9 6.1a8.35 8.35 0 0 1 0 11.8" />
  </>
));

/** SF text.line.first.and.arrowtriangle.forward */
export const PlayNextIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M10.5 6.75h9" />
    <path d="M4.5 11.75h15" />
    <path d="M4.5 16.75h15" />
    <path d="M4.5 4.5v4.5l3.5-2.25z" fill="currentColor" stroke="none" />
  </>
));

/** SF text.line.last.and.arrowtriangle.forward */
export const PlayLastIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.5 6.75h15" />
    <path d="M4.5 11.75h15" />
    <path d="M10.5 16.75h9" />
    <path d="M4.5 14.5V19l3.5-2.25z" fill="currentColor" stroke="none" />
  </>
));

/** SF arrow.down.circle */
export const DownloadIcon = strokeIcon('0 0 24 24', () => (
  <>
    <circle cx="12" cy="12" r="8.75" />
    <path d="M12 8v7.5" />
    <path d="m8.75 12.5 3.25 3.25 3.25-3.25" />
  </>
));

/** SF clock.arrow.trianglehead.counterclockwise.rotate.90 */
export const HistoryIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.3 9.25a8.5 8.5 0 1 1-.3 4.8" />
    <path d="M3.75 5.25v4h4" />
    <path d="M12 8v4.25l2.75 1.75" />
  </>
));

/** SF square.stack */
export const AlbumIcon = strokeIcon('0 0 24 24', () => (
  <>
    <rect x="6.75" y="7.75" width="12.5" height="12.5" rx="2.4" />
    <path d="M4.5 15.75V6.6A2.6 2.6 0 0 1 7.1 4h9.15" />
  </>
));

/** SF music.microphone */
export const ArtistIcon = strokeIcon('0 0 24 24', () => (
  <>
    <circle cx="15.25" cy="7.75" r="3.25" />
    <path d="m12.8 10.2-7.5 6.3a1.4 1.4 0 0 0 1.85 2.08l6.75-6.98" />
    <path d="m12.9 5.45 4.65 4.65" />
  </>
));

/** SF info.circle */
export const InfoIcon = strokeIcon('0 0 24 24', () => (
  <>
    <circle cx="12" cy="12" r="8.75" />
    <path d="M12 11.25v4.75" />
    <circle cx="12" cy="8.25" r="1" fill="currentColor" stroke="none" />
  </>
));

/** SF moon.zzz */
export const SleepTimerIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M17.25 14.5A6.75 6.75 0 0 1 9.5 6.75a6.75 6.75 0 1 0 7.75 7.75z" />
    <path d="M14.25 4.75h3.5l-3.5 3.75h3.5" />
    <path d="M18.25 9.25h2.25l-2.25 2.5h2.25" />
  </>
));

/** SF slider.horizontal.3 */
export const SlidersIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.5 7h4.5M13 7h6.5" />
    <circle cx="11" cy="7" r="2" />
    <path d="M4.5 12h9.5M18 12h1.5" />
    <circle cx="16" cy="12" r="2" />
    <path d="M4.5 17h3M11.5 17h8" />
    <circle cx="9.5" cy="17" r="2" />
  </>
));

/** SF waveform */
export const AutomixIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.5 10.5v3" />
    <path d="M8.25 7v10" />
    <path d="M12 4.5v15" />
    <path d="M15.75 7.75v8.5" />
    <path d="M19.5 10v4" />
  </>
));

/** SF ladybug */
export const CopyLogIcon = strokeIcon('0 0 24 24', () => (
  <>
    <ellipse cx="12" cy="13.25" rx="5" ry="5.75" />
    <path d="M9.5 8.2a2.5 2.5 0 0 1 5 0" />
    <path d="M12 9.5v9.5" />
    <path d="M7 11.5H4.5M7 14.5H4.25M7.8 17.2 5.5 19" />
    <path d="M17 11.5h2.5M17 14.5h2.75M16.2 17.2 18.5 19" />
    <path d="M10.2 5.8 8.75 4.25M13.8 5.8 15.25 4.25" />
  </>
));

/** SF line.3.horizontal.decrease — descending bars matching Android's Sort button. */
export const SortIcon = strokeIcon('0 0 24 24', () => (
  <>
    <path d="M4.5 7h15" />
    <path d="M7.5 12h9" />
    <path d="M10.5 17h3" />
  </>
));

/** SF arrow.down.circle.fill / check — downloaded indicator matching Android's Downloaded state. */
export function DownloadedIcon({ size = 18, ...props }: IconProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.9} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" {...props}>
      <circle cx="12" cy="12" r="8.5" />
      <path d="m8.75 12.25 2.25 2.25 4.5-4.75" />
    </svg>
  );
}

/** Circular download progress ring with an optional Apple-style stop square inside. */
export function DownloadProgressRing({
  fraction,
  size = 17,
  stopSquare = false,
}: {
  fraction: number;
  size?: number;
  stopSquare?: boolean;
}) {
  const r = 7;
  const c = 2 * Math.PI * r;
  const indeterminate = fraction <= 0;
  const dashOffset = indeterminate ? c * 0.72 : c * (1 - Math.max(0.04, Math.min(1, fraction)));
  return (
    <svg width={size} height={size} viewBox="0 0 20 20" fill="none" aria-hidden="true">
      <g className={indeterminate ? 'origin-center animate-spin' : undefined}>
        <circle cx="10" cy="10" r={r} stroke="currentColor" strokeOpacity={0.22} strokeWidth={2} />
        <circle
          cx="10"
          cy="10"
          r={r}
          stroke="currentColor"
          strokeWidth={2}
          strokeLinecap="round"
          strokeDasharray={c}
          strokeDashoffset={dashOffset}
          transform="rotate(-90 10 10)"
        />
      </g>
      {stopSquare && <rect x="7.25" y="7.25" width="5.5" height="5.5" rx="1.1" fill="currentColor" />}
    </svg>
  );
}
