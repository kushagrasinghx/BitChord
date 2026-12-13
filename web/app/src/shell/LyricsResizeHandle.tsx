import { LYRICS_WIDTH_MAX, LYRICS_WIDTH_MIN, useUi } from '@/state/ui';

const clamp = (w: number) => Math.max(LYRICS_WIDTH_MIN, Math.min(LYRICS_WIDTH_MAX, Math.round(w)));

/**
 * The drag handle on a lyrics panel's left edge: dragging (or arrow keys)
 * widens/narrows every lyrics surface at once via the persisted
 * `--side-panel-width`. Buttons and fields inside stay clickable because
 * the handle only claims presses on its own strip.
 */
export function LyricsResizeHandle({ className = '' }: { className?: string }) {
  const setLyricsWidth = useUi((s) => s.setLyricsWidth);

  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault();
    const startX = e.clientX;
    const startW = useUi.getState().lyricsWidth;
    let raf = 0;
    let last = startW;
    const move = (ev: PointerEvent) => {
      last = clamp(startW + (startX - ev.clientX));
      cancelAnimationFrame(raf);
      raf = requestAnimationFrame(() => setLyricsWidth(last));
    };
    const up = () => {
      cancelAnimationFrame(raf);
      setLyricsWidth(last);
      window.removeEventListener('pointermove', move);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up, { once: true });
    window.addEventListener('pointercancel', up, { once: true });
  };

  const onKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const step = e.shiftKey ? 64 : 16;
    const w = useUi.getState().lyricsWidth;
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      setLyricsWidth(clamp(w + step));
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      setLyricsWidth(clamp(w - step));
    }
  };

  return (
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label="Resize lyrics panel"
      title="Drag to resize"
      tabIndex={0}
      className={`group/resize absolute inset-y-0 -left-1.5 z-10 w-3 cursor-ew-resize touch-none select-none outline-none ${className}`}
      onPointerDown={onPointerDown}
      onKeyDown={onKeyDown}
    >
      <span className="absolute inset-y-0 left-1/2 w-px -translate-x-1/2 bg-divider opacity-0 transition-opacity duration-200 group-hover/resize:opacity-100 group-focus-visible/resize:opacity-100" />
    </div>
  );
}
