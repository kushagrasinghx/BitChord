// The player bar's icons, taken from Apple Music's web player (music.apple.com),
// as the sidebar's are (NavIcons.tsx): its MusicKit player icons
// (player-shuffle, player-next, player-repeat, player-repeat-1), the chrome's
// play/pause, Up Next and volume glyphs, and the lyrics and favorite icons.
// All fill with currentColor.

import { useState, type SVGProps } from 'react';

type IconProps = Omit<SVGProps<SVGSVGElement>, 'children'> & { size?: number };
export type AnimatedIconProps = IconProps & { pulse?: number };

function icon(viewBox: string, d: string[]) {
  return function PlayerIcon({ size = 24, ...props }: IconProps) {
    return (
      <svg width={size} height={size} viewBox={viewBox} fill="currentColor" aria-hidden="true" {...props}>
        {d.map((path) => (
          <path key={path.slice(0, 24)} d={path} />
        ))}
      </svg>
    );
  };
}

// MusicKit's transport glyphs are drawn in a 32×28 box; the square crop keeps them centred.
const TRANSPORT = '2 0 28 28';

const FORWARD_FULL =
  'M18.14 20.68c.365 0 .672-.107 1.038-.323l8.508-4.997c.623-.365.938-.814.938-1.37 0-.564-.307-.988-.938-1.361l-8.508-4.997c-.366-.216-.68-.324-1.046-.324-.73 0-1.337.556-1.337 1.569v4.773c-.108-.399-.406-.73-.904-1.021L7.382 7.632c-.357-.216-.672-.324-1.037-.324-.73 0-1.345.556-1.345 1.569v10.235c0 1.013.614 1.569 1.345 1.569.365 0 .68-.108 1.037-.324l8.509-4.997c.49-.29.796-.631.904-1.038v4.79c0 1.013.615 1.569 1.345 1.569z';
const FORWARD_TRIANGLE =
  'M6.345 20.68c.365 0 .68-.107 1.037-.323l8.509-4.997c.59-.35.904-.79.904-1.37 0-.57-.314-1.01-.904-1.361L7.382 7.632c-.357-.216-.672-.324-1.037-.324-.73 0-1.345.556-1.345 1.569v10.235c0 1.013.614 1.569 1.345 1.569z';

const SHUFFLE_FULL =
  'M20.767 20.44a.81.81 0 00.49-.183l2.58-2.174c.316-.266.316-.681 0-.955l-2.58-2.183a.81.81 0 00-.49-.183c-.415 0-.673.258-.673.673v1.245h-1.162c-.739 0-1.195-.233-1.718-.847l-1.527-1.801 1.527-1.81c.54-.63.946-.847 1.677-.847h1.203v1.279c0 .407.258.664.673.664a.801.801 0 00.49-.174l2.58-2.175c.316-.266.316-.69 0-.955l-2.58-2.183a.761.761 0 00-.49-.183c-.415 0-.673.258-.673.665v1.386h-1.212c-1.228 0-1.992.34-2.863 1.386l-1.412 1.668-1.469-1.751c-.805-.946-1.569-1.303-2.747-1.303H8.896c-.53 0-.896.348-.896.838s.365.838.896.838h1.437c.697 0 1.162.225 1.685.847l1.519 1.801-1.52 1.81c-.53.623-.954.847-1.643.847H8.896c-.53 0-.896.348-.896.838s.365.838.896.838h1.536c1.179 0 1.901-.356 2.706-1.303l1.478-1.751 1.444 1.718c.822.98 1.627 1.336 2.822 1.336h1.212v1.412c0 .415.258.672.673.672z';
const SHUFFLE_STRAND_TOP =
  'M8.85 10.375H10.42C11.55 10.375 12.1 10.95 12.77 11.81L16.47 16.19C17.14 17.05 17.7 17.625 18.95 17.625H20.8';
const SHUFFLE_STRAND_BOTTOM =
  'M8.85 17.625H10.42C11.55 17.625 12.1 17.05 12.77 16.19L16.47 11.81C17.14 10.95 17.7 10.375 18.95 10.375H20.8';
const SHUFFLE_HEAD_TOP =
  'M20.767 13.462a.801.801 0 00.49-.174l2.58-2.175c.316-.266.316-.69 0-.955l-2.58-2.183a.761.761 0 00-.49-.183c-.415 0-.673.258-.673.665v4.34c0 .407.258.665.673.665z';
const SHUFFLE_HEAD_BOTTOM =
  'M20.767 20.44a.81.81 0 00.49-.183l2.58-2.174c.316-.266.316-.681 0-.955l-2.58-2.183a.81.81 0 00-.49-.183c-.415 0-.673.258-.673.673v4.34c0 .415.258.672.673.672z';

const REPEAT_ARROWS =
  'M9.545 14.272a.856.856 0 00.863-.855v-.448c0-1.004.706-1.677 1.785-1.677h5.005v1.362c0 .407.258.664.673.664a.745.745 0 00.49-.183l2.581-2.166c.316-.266.316-.69 0-.955l-2.581-2.183a.745.745 0 00-.49-.183c-.415 0-.672.258-.672.665v1.294h-4.881c-2.217 0-3.628 1.254-3.628 3.213v.597c0 .474.382.855.855.855zm4.864 5.952c.407 0 .664-.257.664-.664v-1.303h4.881c2.225 0 3.628-1.254 3.628-3.213v-.597a.854.854 0 10-1.71 0v.448c0 1.004-.714 1.677-1.793 1.677h-5.006v-1.353c0-.407-.257-.664-.664-.664a.767.767 0 00-.498.182l-2.573 2.175c-.324.257-.315.68 0 .946l2.573 2.192a.807.807 0 00.498.174z';
const REPEAT_ONE_ARROWS =
  'M9.545 14.273a.84.84 0 00.863-.856v-.448c0-1.004.706-1.677 1.785-1.677h3.403v1.362c0 .407.258.664.673.664a.745.745 0 00.49-.183l2.581-2.166c.316-.266.316-.69 0-.955L16.76 7.831a.745.745 0 00-.49-.183c-.415 0-.673.258-.673.665v1.294h-3.278c-2.217 0-3.628 1.254-3.628 3.213v.597c0 .49.374.855.855.855zm4.864 5.951c.407 0 .664-.257.664-.664v-1.303h4.881c2.225 0 3.628-1.254 3.628-3.213v-.597a.838.838 0 00-.855-.855.833.833 0 00-.855.855v.448c0 1.004-.714 1.677-1.793 1.677h-5.006v-1.353c0-.407-.257-.664-.664-.664a.767.767 0 00-.498.182l-2.573 2.175c-.324.257-.315.68 0 .946l2.573 2.192a.807.807 0 00.498.174z';
const REPEAT_ONE_BADGE =
  'M22.752 12.313c.473 0 .747-.257.747-.771V8.503c0-.54-.357-.904-.888-.904-.44 0-.698.14-1.038.398l-.838.656c-.2.15-.266.299-.266.473 0 .257.19.465.498.465.133 0 .24-.042.349-.125l.614-.514h.058v2.59c0 .514.274.771.764.771z';

export const PlayIcon = icon(TRANSPORT, [
  'M10.345 23.287c.415 0 .763-.15 1.22-.407l12.742-7.404c.838-.481 1.178-.855 1.178-1.46 0-.599-.34-.972-1.178-1.462L11.565 5.158c-.457-.265-.805-.407-1.22-.407-.789 0-1.345.606-1.345 1.57V21.71c0 .971.556 1.577 1.345 1.577z',
]);
export const PauseIcon = icon(TRANSPORT, [
  'M13.293 22.772c.955 0 1.436-.481 1.436-1.436V6.677c0-.98-.481-1.427-1.436-1.427h-2.457c-.954 0-1.436.473-1.436 1.427v14.66c-.008.954.473 1.435 1.436 1.435h2.457zm7.87 0c.954 0 1.427-.481 1.427-1.436V6.677c0-.98-.473-1.427-1.428-1.427h-2.465c-.955 0-1.428.473-1.428 1.427v14.66c0 .954.473 1.435 1.428 1.435h2.465z',
]);

/** Play <-> Pause cross-blur morph inside the same grid cell. */
export function PlayPauseIcon({
  playing,
  size = 28,
  className = '',
}: {
  playing: boolean;
  size?: number;
  className?: string;
}) {
  const layer =
    '[grid-area:1/1] transition-[opacity,transform,filter] duration-340 ease-(--spring-soft) motion-reduce:transition-none';
  return (
    <span className={`inline-grid place-items-center ${className}`} aria-hidden="true">
      <PlayIcon
        size={size}
        className={`${layer} ${playing ? 'pointer-events-none scale-50 opacity-0 blur-[4px]' : 'scale-100 opacity-100 blur-none'}`}
      />
      <PauseIcon
        size={size}
        className={`${layer} ${playing ? 'scale-100 opacity-100 blur-none' : 'pointer-events-none scale-50 opacity-0 blur-[4px]'}`}
      />
    </span>
  );
}

const reducedMotion = () =>
  typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
 * Skip Next: conveyor belt of 3 triangles when `pulse` changes. Once the belt
 * has run, the plain glyph comes back: left parked on their animated
 * transforms, the triangles stay on compositor layers that Chromium may keep
 * rasterised from a scaled-down frame, which reads as a blurred icon.
 */
export function ForwardIcon({ size = 24, pulse = 0, ...props }: AnimatedIconProps) {
  // The pulse whose belt has finished (or that was already counted when this mounted).
  const [settled, setSettled] = useState(pulse);
  const animating = pulse !== settled && !reducedMotion();
  return (
    <svg width={size} height={size} viewBox={TRANSPORT} fill="currentColor" aria-hidden="true" {...props}>
      {!animating ? (
        <path d={FORWARD_FULL} />
      ) : (
        <g
          key={pulse}
          // skip-mid is the longest of the three (with skip-in); its end is the belt's.
          onAnimationEnd={(e) => e.animationName === 'skip-mid' && setSettled(pulse)}
        >
          <g className="animate-skip-in" style={{ transformBox: 'fill-box', transformOrigin: 'center' }}>
            <path d={FORWARD_TRIANGLE} />
          </g>
          <g className="animate-skip-mid">
            <path d={FORWARD_TRIANGLE} />
          </g>
          <g className="animate-skip-out" style={{ transformBox: 'fill-box', transformOrigin: 'center' }}>
            <path d={FORWARD_TRIANGLE} />
          </g>
        </g>
      )}
    </svg>
  );
}

/** Apple draws Previous as Next, mirrored horizontally. */
export function BackwardIcon({ pulse = 0, ...props }: AnimatedIconProps) {
  return <ForwardIcon pulse={pulse} {...props} style={{ transform: 'scaleX(-1)', ...props.style }} />;
}

/** Shuffle DNA flow: two crossing stroked strands draw along pathLength={1}, staggered 70ms. */
export function ShuffleIcon({ size = 24, pulse = 0, ...props }: AnimatedIconProps) {
  return (
    <svg width={size} height={size} viewBox={TRANSPORT} fill="currentColor" aria-hidden="true" {...props}>
      {pulse === 0 ? (
        <path d={SHUFFLE_FULL} />
      ) : (
        <g key={pulse}>
          <path
            d={SHUFFLE_STRAND_TOP}
            fill="none"
            stroke="currentColor"
            strokeWidth={1.68}
            strokeLinecap="round"
            strokeLinejoin="round"
            pathLength={1}
            strokeDasharray={1}
            className="animate-shuffle-draw motion-reduce:animate-none"
          />
          <path
            d={SHUFFLE_STRAND_BOTTOM}
            fill="none"
            stroke="currentColor"
            strokeWidth={1.68}
            strokeLinecap="round"
            strokeLinejoin="round"
            pathLength={1}
            strokeDasharray={1}
            className="animate-shuffle-draw motion-reduce:animate-none"
            style={{ animationDelay: '90ms' }}
          />
          <g
            className="animate-shuffle-head motion-reduce:animate-none"
            style={{ transformBox: 'fill-box', transformOrigin: 'left center', animationDelay: '200ms' }}
          >
            <path d={SHUFFLE_HEAD_BOTTOM} />
          </g>
          <g
            className="animate-shuffle-head motion-reduce:animate-none"
            style={{ transformBox: 'fill-box', transformOrigin: 'left center', animationDelay: '290ms' }}
          >
            <path d={SHUFFLE_HEAD_TOP} />
          </g>
        </g>
      )}
    </svg>
  );
}

/** Repeat arrows pivot around (16.14, 13.94) rotating -180deg -> 0deg. */
export function RepeatIcon({ size = 24, pulse = 0, ...props }: AnimatedIconProps) {
  return (
    <svg width={size} height={size} viewBox={TRANSPORT} fill="currentColor" aria-hidden="true" {...props}>
      {pulse === 0 ? (
        <path d={REPEAT_ARROWS} />
      ) : (
        <g key={pulse} transform="translate(16.14 13.94)">
          <g className="animate-repeat-spin motion-reduce:animate-none">
            <g transform="translate(-16.14 -13.94)">
              <path d={REPEAT_ARROWS} />
            </g>
          </g>
        </g>
      )}
    </svg>
  );
}

/** Repeat One: arrows spin around (16.14, 13.94) while the "1" badge pops in with a delayed spring. */
export function RepeatOneIcon({ size = 24, pulse = 0, ...props }: AnimatedIconProps) {
  return (
    <svg width={size} height={size} viewBox={TRANSPORT} fill="currentColor" aria-hidden="true" {...props}>
      {pulse === 0 ? (
        <>
          <path d={REPEAT_ONE_ARROWS} />
          <path d={REPEAT_ONE_BADGE} />
        </>
      ) : (
        <g key={pulse}>
          <g transform="translate(16.14 13.94)">
            <g className="animate-repeat-spin motion-reduce:animate-none">
              <g transform="translate(-16.14 -13.94)">
                <path d={REPEAT_ONE_ARROWS} />
              </g>
            </g>
          </g>
          <g
            className="animate-repeat-badge motion-reduce:animate-none"
            style={{ transformBox: 'fill-box', transformOrigin: 'center' }}
          >
            <path d={REPEAT_ONE_BADGE} />
          </g>
        </g>
      )}
    </svg>
  );
}

export const UpNextIcon = icon('0 0 18 18', [
  'M2.634 5.537a.906.906 0 1 0 0-1.813.906.906 0 1 0 0 1.813m3.192-.325h9.865a.576.576 0 0 0 .585-.578.58.58 0 0 0-.585-.585H5.826a.574.574 0 0 0-.585.585c0 .325.253.578.585.578M2.634 9.906c.506 0 .91-.404.91-.91a.906.906 0 0 0-.91-.91.906.906 0 0 0-.91.91c0 .506.405.91.91.91m3.192-.325h9.865a.582.582 0 1 0 0-1.162H5.826a.57.57 0 0 0-.585.577c0 .325.253.585.585.585m-3.192 4.694a.91.91 0 1 0-.001-1.82.91.91 0 0 0 0 1.82zm3.192-.332h9.865a.576.576 0 0 0 .585-.577.58.58 0 0 0-.585-.585H5.826a.574.574 0 0 0-.585.585c0 .324.253.577.585.577',
]);
export const LyricsIcon = icon('0 0 64 64', [
  'M18.53 62.724c1.764 0 3.115-.81 5.257-2.707l9.816-8.638h16.62c8.72 0 13.777-5.152 13.777-13.777V15.053c0-8.625-5.056-13.777-13.777-13.777H13.777C5.057 1.276 0 6.42 0 15.053v22.549c0 8.633 5.27 13.777 13.456 13.777h1.016v6.793c0 2.812 1.511 4.552 4.057 4.552zm1.57-7.16v-8.11c0-1.81-.805-2.485-2.486-2.485h-3.55c-5.165 0-7.654-2.603-7.654-7.654V15.34c0-5.033 2.489-7.632 7.654-7.632h35.872c5.149 0 7.654 2.599 7.654 7.632v21.975c0 5.051-2.505 7.654-7.654 7.654H33.188c-1.835 0-2.702.33-4.012 1.65zm-2.212-32.177c0 3.398 2.156 5.936 5.388 5.936 1.361 0 2.592-.302 3.372-1.263h.385c-.868 2.231-3 3.845-5.303 4.4-.95.243-1.327.737-1.327 1.425 0 .8.658 1.36 1.51 1.36 3.174 0 8.8-3.775 8.8-10.6 0-4.138-2.602-7.336-6.588-7.336-3.576 0-6.237 2.518-6.237 6.078m15.663 0c0 3.398 2.134 5.936 5.387 5.936 1.34 0 2.593-.302 3.373-1.263h.39c-.865 2.231-3.023 3.845-5.308 4.4-.947.243-1.327.737-1.327 1.425 0 .8.636 1.36 1.51 1.36 3.178 0 8.779-3.775 8.779-10.6 0-4.138-2.577-7.336-6.567-7.336-3.577 0-6.237 2.518-6.237 6.078',
]);
export const LyricsActiveIcon = icon('0 0 64 64', [
  'M17.347 62.821c1.254 0 2.21-.572 3.705-1.933L31.78 51.26h18.443C58.943 51.26 64 46.13 64 37.504V14.956C64 6.33 58.944 1.179 50.223 1.179H13.777C5.057 1.179 0 6.322 0 14.956v22.548C0 46.137 5.27 51.26 13.456 51.26h.994v8.327c0 1.97 1.095 3.235 2.897 3.235zm-.108-39.64c0-3.71 2.79-6.37 6.53-6.37 4.18 0 6.89 3.383 6.89 7.694 0 7.102-5.871 11.086-9.19 11.086-.917 0-1.596-.593-1.596-1.43 0-.742.387-1.242 1.403-1.474 2.4-.587 4.629-2.31 5.53-4.606h-.407c-.823.983-2.108 1.318-3.512 1.318-3.417 0-5.648-2.669-5.648-6.217zm16.387 0c0-3.71 2.77-6.37 6.508-6.37 4.18 0 6.912 3.383 6.912 7.694 0 7.102-5.871 11.086-9.179 11.086-.928 0-1.617-.593-1.617-1.43 0-.742.39-1.242 1.392-1.474 2.436-.587 4.654-2.31 5.551-4.606h-.407c-.823.983-2.108 1.318-3.523 1.318-3.405 0-5.637-2.669-5.637-6.217z',
]);
export const StarIcon = icon('0 0 64 64', [
  'M13.559 60.051c1.102.86 2.5.565 4.166-.645l14.218-10.455L46.19 59.406c1.666 1.21 3.037 1.505 4.166.645 1.102-.833 1.344-2.204.672-4.166l-5.618-16.718 14.353-10.32c1.666-1.183 2.338-2.42 1.908-3.764-.43-1.29-1.693-1.935-3.763-1.908l-17.605.108-5.348-16.8C34.308 4.496 33.34 3.5 31.944 3.5c-1.372 0-2.34.995-2.984 2.984L23.61 23.283l-17.605-.108c-2.07-.027-3.333.618-3.763 1.908-.457 1.344.242 2.58 1.909 3.763l14.352 10.321-5.617 16.718c-.672 1.962-.43 3.333.672 4.166Zm3.87-5.321c-.054-.054-.027-.081 0-.242l5.349-15.374c.376-1.049.161-1.882-.78-2.527L8.613 27.341c-.134-.08-.161-.134-.134-.215.027-.08.08-.08.242-.08l16.26.295c1.103.027 1.802-.43 2.151-1.532l4.677-15.562c.027-.162.08-.215.134-.215.08 0 .135.053.162.215l4.676 15.562c.35 1.102 1.048 1.559 2.15 1.532l16.261-.296c.162 0 .216 0 .243.081.027.08-.027.134-.135.215l-13.385 9.246c-.94.645-1.156 1.478-.78 2.527l5.35 15.374c.026.161.053.188 0 .242-.055.08-.135.026-.243-.054l-12.928-9.864c-.86-.672-1.855-.672-2.715 0l-12.928 9.864c-.107.08-.188.134-.242.054Z',
]);
export const StarFilledIcon = icon('0 0 64 64', [
  'M13.559 60.051c1.102.86 2.5.565 4.166-.645l14.218-10.455L46.19 59.406c1.666 1.21 3.037 1.505 4.166.645 1.102-.833 1.344-2.204.672-4.166l-5.618-16.718 14.353-10.32c1.666-1.183 2.338-2.42 1.908-3.764-.43-1.29-1.693-1.935-3.763-1.908l-17.605.108-5.348-16.8C34.308 4.496 33.34 3.5 31.944 3.5c-1.372 0-2.34.995-2.984 2.984L23.61 23.283l-17.605-.108c-2.07-.027-3.333.618-3.763 1.908-.457 1.344.242 2.58 1.909 3.763l14.352 10.321-5.617 16.718c-.672 1.962-.43 3.333.672 4.166Z',
]);

/**
 * Minimal concentric speaker icon: softly tinted cone with two true-radial arcs
 * (dimming the outer arc below half volume, and swapping to a crisp × when muted).
 */
export function VolumeIcon({ level, size = 24, ...props }: IconProps & { level: number }) {
  const muted = level <= 0;
  const high = level >= 0.5;
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={1.75}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      {...props}
    >
      <path
        d="M11.15 6.45 7.25 9.5H5.1A1.35 1.35 0 0 0 3.75 10.85v2.3A1.35 1.35 0 0 0 5.1 14.5h2.15l3.9 3.05a.55.55 0 0 0 .9-.43V6.88a.55.55 0 0 0-.9-.43Z"
        fill="currentColor"
        fillOpacity={0.14}
      />
      {muted ? (
        <path d="m15.75 10.25 3.5 3.5m0-3.5-3.5 3.5" />
      ) : (
        <>
          <path d="M15.15 9.15a4.25 4.25 0 0 1 0 5.7" />
          <path d="M17.5 6.5a7.75 7.75 0 0 1 0 11" opacity={high ? 1 : 0.25} />
        </>
      )}
    </svg>
  );
}
