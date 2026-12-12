import { useLayoutEffect, useRef } from 'react';
import { claimVideoSurface, type VideoFit, type VideoSurfaceMode } from '@/state/video';

/**
 * Where the playing music video shows (state/video.ts). While mounted it
 * holds the one <video> element, unless a surface mounted after it took it;
 * it also tells the player the picture is wanted: with no surface mounted, a
 * music video's picture isn't streamed at all.
 */
export function VideoSurface({
  fit = 'cover',
  mode = 'full',
  className,
}: {
  fit?: VideoFit;
  mode?: VideoSurfaceMode;
  className?: string;
}) {
  const host = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => claimVideoSurface(host.current!, fit, mode), [fit, mode]);
  return <div ref={host} className={className} aria-hidden="true" />;
}
