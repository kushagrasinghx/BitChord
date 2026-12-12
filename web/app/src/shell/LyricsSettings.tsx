import { ArrowDown, ArrowUp, X } from 'lucide-react';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { config } from '@/config';
import { LiquidSwitch } from '@/components/LiquidSwitch';
import { getBridge } from '@/extension/bridge';
import { LYRIC_EXTENSION_ORIGINS as EXTENSION_ORIGINS } from '@/lyrics/http';
import { useLyricsSettings } from '@/lyrics/settings';
import { sourceById } from '@/lyrics/sources';
import { useUi } from '@/state/ui';

const section = 'mx-1 mt-5 mb-1.5 type-subhead-emphasized uppercase tracking-[0.06em] text-secondary';
const note = 'mx-1 mb-2.5 type-callout text-secondary';
const group = 'overflow-hidden rounded-[14px] bg-quinary ring-1 ring-white/10';
const row = 'flex items-center justify-between gap-4 px-4 py-3 transition-colors duration-150 hover:bg-white/[0.03]';
const moveButton =
  'grid size-7 flex-none place-items-center rounded-full text-secondary transition-colors duration-100 enabled:hover:bg-quaternary enabled:hover:text-primary disabled:opacity-30';

/**
 * Lyric providers, as the desktop's settings have them: toggle each on or off,
 * put them in order, and prefer syllable timing.
 */
export function LyricsSettings({ onClose }: { onClose: () => void }) {
  const { order, disabled, preferSyllables, autoSyncTiming, autoRerank, setEnabled, setPreferSyllables, setAutoSyncTiming, setAutoRerank, move, reset } = useLyricsSettings();
  const [granted, setGranted] = useState<string[] | null>(null);
  const [closing, setClosing] = useState(false);
  const closingRef = useRef(false);
  const backdropRef = useRef<HTMLDivElement>(null);
  const cardRef = useRef<HTMLDivElement>(null);
  const closeTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const requestClose = useCallback(() => {
    if (closingRef.current) return;
    closingRef.current = true;
    setClosing(true);
    // Start springing the background surface forward immediately as the modal dismisses.
    useUi.getState().popModalDepth();

    const backdrop = backdropRef.current;
    const card = cardRef.current;
    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (!backdrop || !card || reducedMotion) {
      onClose();
      return;
    }

    backdrop.style.transition = 'opacity 0.22s ease-in';
    backdrop.style.opacity = '0';
    card.style.transition = 'transform 0.24s var(--spring-close), opacity 0.2s ease-in';
    card.style.transform = 'translate3d(0, 14px, 0) scale(0.92)';
    card.style.opacity = '0';

    closeTimer.current = setTimeout(() => onClose(), 240);
  }, [onClose]);

  // Push background depth on mount; pop on unmount only if not already popped by requestClose.
  useEffect(() => {
    useUi.getState().pushModalDepth();
    return () => {
      if (closeTimer.current) clearTimeout(closeTimer.current);
      if (!closingRef.current) useUi.getState().popModalDepth();
    };
  }, []);

  useLayoutEffect(() => {
    const backdrop = backdropRef.current;
    const card = cardRef.current;
    if (!backdrop || !card) return;
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;

    backdrop.style.transition = 'none';
    backdrop.style.opacity = '0';
    card.style.transition = 'none';
    card.style.opacity = '0';
    card.style.transform = 'translate3d(0, 18px, 0) scale(0.92)';
    void card.offsetHeight;

    const raf = requestAnimationFrame(() => {
      backdrop.style.transition = 'opacity 0.28s ease-out';
      backdrop.style.opacity = '1';
      card.style.transition = 'transform 0.48s var(--spring-hero), opacity 0.22s ease-out';
      card.style.transform = 'translate3d(0, 0, 0) scale(1)';
      card.style.opacity = '1';
    });
    return () => cancelAnimationFrame(raf);
  }, []);

  useEffect(() => {
    const check = () =>
      void getBridge()
        ?.call('lyrics.permissions', { origins: EXTENSION_ORIGINS })
        .then((r) => setGranted(r.granted))
        .catch(() => setGranted(null));
    check();
    window.addEventListener('focus', check);
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.stopImmediatePropagation();
        requestClose();
      }
    };
    window.addEventListener('keydown', onKey, true);
    return () => {
      window.removeEventListener('focus', check);
      window.removeEventListener('keydown', onKey, true);
    };
  }, [requestClose]);

  const missing = granted ? EXTENSION_ORIGINS.filter((o) => !granted.includes(o)) : [];

  return createPortal(
    <div
      ref={backdropRef}
      className={`fixed inset-0 z-(--z-modal) grid place-items-center bg-scrim pt-12${closing ? ' pointer-events-none' : ''}`}
      onPointerDown={(e) => e.target === e.currentTarget && requestClose()}
    >
      <div
        ref={cardRef}
        className="flex max-h-[min(720px,calc(100vh-48px))] w-[min(540px,calc(100vw-32px))] flex-col rounded-[20px] border-[0.5px] border-vibrant-divider bg-page shadow-[0_24px_64px_var(--dialogShadowColor)]"
        role="dialog"
        aria-modal="true"
        aria-label="Lyric settings"
      >
        <header className="flex items-center justify-between border-b-[0.5px] border-divider px-5 py-4">
          <h2 className="type-title-2-emphasized">Lyric Sources</h2>
          <button
            className="grid size-[30px] place-items-center rounded-full bg-quaternary text-secondary transition-colors duration-100 hover:bg-tertiary/30 hover:text-primary"
            aria-label="Close"
            onClick={requestClose}
          >
            <X size={16} />
          </button>
        </header>

        <div className="overflow-y-auto px-5 pt-4 pb-5">
          <h3 className={`${section} mt-0`}>Providers</h3>
          <p className={note}>Asked all at once; the first in this order with word-timed lyrics wins.</p>
          <ol className={group}>
            {order.map((id, index) => {
              const source = sourceById(id);
              if (!source) return null;
              const on = !disabled.includes(id);
              return (
                <li key={id} className={`${row} [&+&]:border-t-[0.5px] [&+&]:border-t-divider`}>
                  <label className="flex min-w-0 flex-1 cursor-pointer items-center gap-3">
                    <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                      <span className="type-body-emphasized">{source.label}</span>
                      <span className="truncate type-callout text-secondary">{source.detail}</span>
                    </span>
                  </label>
                  <div className="flex flex-none items-center gap-3">
                    <span className="flex flex-none items-center gap-0.5">
                      <button
                        type="button"
                        className={moveButton}
                        aria-label={`Move ${source.label} up`}
                        disabled={index === 0}
                        onClick={() => move(id, -1)}
                      >
                        <ArrowUp size={14} />
                      </button>
                      <button
                        type="button"
                        className={moveButton}
                        aria-label={`Move ${source.label} down`}
                        disabled={index === order.length - 1}
                        onClick={() => move(id, 1)}
                      >
                        <ArrowDown size={14} />
                      </button>
                    </span>
                    <LiquidSwitch checked={on} onChange={(next) => setEnabled(id, next)} />
                  </div>
                </li>
              );
            })}
          </ol>

          <h3 className={section}>Timing</h3>
          <div className={group}>
            <div className={row}>
              <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="type-body-emphasized">Prefer syllable timing</span>
                <span className="type-callout text-secondary">
                  Keep searching for word-by-word lyrics even when a higher provider has line-synced lyrics.
                </span>
              </span>
              <LiquidSwitch checked={preferSyllables} onChange={setPreferSyllables} />
            </div>
            <div className={`${row} border-t-[0.5px] border-t-divider`}>
              <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="type-body-emphasized">Smart word &amp; vocal sync</span>
                <span className="type-callout text-secondary">
                  Synthesize word-by-word sweeps and vocal-aligned timing when a provider only has line-synced or plain lyrics.
                </span>
              </span>
              <LiquidSwitch checked={autoSyncTiming} onChange={setAutoSyncTiming} />
            </div>
            <div className={`${row} border-t-[0.5px] border-t-divider`}>
              <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="type-body-emphasized">Auto re-rank providers</span>
                <span className="type-callout text-secondary">
                  Automatically prioritize providers with the best hit rate, word-sync quality, and speed per region.
                </span>
              </span>
              <LiquidSwitch checked={autoRerank} onChange={setAutoRerank} />
            </div>
          </div>

          {/* The desktop app reaches every provider itself. */}
          {!config.desktop && (
            <>
              <h3 className={section}>Extension access</h3>
              {granted === null ? (
                <p className={note}>KuGou and Genius need the BitChord extension.</p>
              ) : missing.length ? (
                <div className={`${group} flex items-center justify-between gap-3 px-4 py-3`}>
                  <p className="min-w-0 type-callout text-secondary">
                    KuGou and Genius don’t let web pages ask them directly. Allow the extension to, once.
                  </p>
                  <button
                    className="flex-none rounded-pill bg-key px-3.5 py-1.5 type-callout-emphasized text-white"
                    onClick={() => void getBridge()?.call('lyrics.requestPermissions', { origins: missing })}
                  >
                    Allow
                  </button>
                </div>
              ) : (
                <p className={note}>All providers are reachable.</p>
              )}
            </>
          )}
          <div className="mt-4 flex justify-end">
            <button
              className="rounded-pill px-3 py-1.5 type-callout-emphasized text-key transition-colors hover:bg-quinary"
              onClick={reset}
            >
              Restore Defaults
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
