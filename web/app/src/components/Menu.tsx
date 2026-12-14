import { Check } from 'lucide-react';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';

export type MenuPlacement = 'above-start' | 'above-end' | 'below-start' | 'below-end';

/** Where the menu opens from: an element, or the point a right-click landed
 * on — the cursor menus open at the pointer, like a native context menu. */
export type MenuAnchor = HTMLElement | { x: number; y: number };

interface MenuProps {
  /** The element the menu opens from, or the point it opens at. */
  anchor: MenuAnchor;
  placement?: MenuPlacement;
  onClose: () => void;
  label: string;
  /** At least as wide as the anchor (a pop-up button's menu). */
  matchWidth?: boolean;
  /** Width constraints for the popover panel. */
  panelClassName?: string;
  children: ReactNode;
}

const MENU_RADIUS = 16;

/** A cursor menu keeps the panel inside the window even when the pointer sits
 * at the right edge: the panel's own minimum width plus the window pad. */
const POINT_PANEL_WIDTH = 193;

function originFor(placement: MenuPlacement): string {
  if (placement === 'above-start') return 'bottom left';
  if (placement === 'above-end') return 'bottom right';
  if (placement === 'below-start') return 'top left';
  return 'top right';
}

function anchorRadiusPx(anchor: HTMLElement, rect: { width: number; height: number }): number {
  const raw = parseFloat(getComputedStyle(anchor).borderRadius) || 0;
  const maxR = Math.min(rect.width, rect.height) / 2;
  return Math.min(maxR, raw > 0 ? raw : 10);
}

/** Contextual glass menu that morphs from its trigger button's bounds. */
export function Menu({
  anchor,
  placement = 'below-end',
  onClose,
  label,
  matchWidth,
  panelClassName = 'max-w-[300px] min-w-[185px]',
  children,
}: MenuProps) {
  const panel = useRef<HTMLDivElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const closingRef = useRef(false);
  const closeTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const revealAnchorTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [closing, setClosing] = useState(false);

  // Anchor the menu's corner directly onto the trigger button so the circle expands out of its exact spot.
  // A cursor menu lands provisionally at the pointer (hidden — it may still
  // flip above it); the layout effect places it with the panel's real height
  // before anything paints.
  const [position, setPosition] = useState<React.CSSProperties>(() => {
    const pad = 8;
    if (!(anchor instanceof HTMLElement)) {
      return {
        left: Math.min(Math.max(pad, anchor.x), Math.max(pad, window.innerWidth - POINT_PANEL_WIDTH)),
        top: anchor.y,
        visibility: 'hidden',
      };
    }
    const rect = anchor.getBoundingClientRect();
    const width = matchWidth ? { minWidth: rect.width } : {};
    if (placement === 'above-start') {
      const bottom = Math.max(pad, window.innerHeight - rect.bottom);
      return { left: Math.max(pad, rect.left), bottom, maxHeight: window.innerHeight - bottom - pad, ...width };
    }
    if (placement === 'above-end') {
      const bottom = Math.max(pad, window.innerHeight - rect.bottom);
      return { right: Math.max(pad, window.innerWidth - rect.right), bottom, maxHeight: window.innerHeight - bottom - pad, ...width };
    }
    const top = Math.max(pad, rect.top);
    if (placement === 'below-start') {
      return { left: Math.max(pad, rect.left), top, maxHeight: window.innerHeight - top - pad, ...width };
    }
    return { right: Math.max(pad, window.innerWidth - rect.right), top, maxHeight: window.innerHeight - top - pad, ...width };
  });

  const requestClose = useCallback(
    (refocus = false) => {
      if (closingRef.current) return;
      closingRef.current = true;
      setClosing(true);

      const el = panel.current;
      const inner = content.current;
      const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      if (!el || reducedMotion) {
        if (anchor instanceof HTMLElement) anchor.style.opacity = '';
        onClose();
        if (refocus && anchor instanceof HTMLElement) anchor.focus();
        return;
      }

      const menuRect = el.getBoundingClientRect();
      const elementAnchor = anchor instanceof HTMLElement ? anchor : null;
      const anchorRect = elementAnchor?.getBoundingClientRect() ?? null;
      const targetR = elementAnchor && anchorRect ? anchorRadiusPx(elementAnchor, anchorRect) : 0;
      // A point anchor closes back into the click itself: a zero-size target.
      const anchorSize = anchorRect ?? { width: 0, height: 0 };

      // Lock inner width so items don't wrap while collapsing.
      if (inner) {
        inner.style.width = `${inner.offsetWidth}px`;
      }
      el.style.transition = 'none';
      el.style.minWidth = '0px';
      el.style.width = `${menuRect.width}px`;
      el.style.height = `${menuRect.height}px`;
      el.style.borderRadius = `${MENU_RADIUS}px`;
      el.style.overflow = 'hidden';
      void el.offsetHeight;

      el.style.willChange = 'width, height, border-radius, opacity';
      el.style.transition =
        'width 0.3s var(--spring-close), height 0.3s var(--spring-close), border-radius 0.26s ease-out, opacity 0.1s ease-out 0.2s';
      el.style.width = `${anchorSize.width}px`;
      el.style.height = `${anchorSize.height}px`;
      el.style.borderRadius = `${targetR}px`;
      el.style.opacity = '0';

      if (inner) {
        inner.style.transition = 'opacity 0.1s ease-in, transform 0.22s ease-in';
        inner.style.opacity = '0';
        inner.style.transform = 'scale(0.86)';
      }

      revealAnchorTimer.current = setTimeout(() => {
        if (anchor instanceof HTMLElement) anchor.style.opacity = '';
      }, 190);

      closeTimer.current = setTimeout(() => {
        onClose();
        if (refocus && anchor instanceof HTMLElement) anchor.focus();
      }, 310);
    },
    [anchor, onClose],
  );

  useLayoutEffect(() => {
    const el = panel.current;
    const inner = content.current;
    if (!el) return;

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const isPoint = !(anchor instanceof HTMLElement);
    let prevAnchorTransition = '';

    if (isPoint) {
      // A cursor menu is placed before paint with the panel's measured
      // height: it opens at the pointer, clamped inside the window, and
      // flips above the pointer when it doesn't fit below — the left edge
      // stays at the pointer either way (a native context menu's manners).
      const pad = 8;
      const gap = 6;
      const height = el.offsetHeight;
      const left = Math.min(Math.max(pad, anchor.x), Math.max(pad, window.innerWidth - POINT_PANEL_WIDTH));
      if (height <= window.innerHeight - anchor.y - 2 * gap) {
        setPosition({ left, top: anchor.y + gap, maxHeight: window.innerHeight - anchor.y - gap - pad, visibility: 'visible' });
      } else {
        setPosition({ left, bottom: window.innerHeight - anchor.y + gap, maxHeight: anchor.y - gap - pad, visibility: 'visible' });
      }
    } else {
      prevAnchorTransition = anchor.style.transition;
      anchor.style.transition = 'none';
      anchor.style.opacity = '0';
    }

    if (reducedMotion) {
      return () => {
        if (anchor instanceof HTMLElement) {
          anchor.style.opacity = '';
          anchor.style.transition = prevAnchorTransition;
        }
      };
    }

    // Clear prior inline dimensions before measuring (React StrictMode mounts twice).
    el.style.transition = 'none';
    el.style.width = '';
    el.style.height = '';
    el.style.minWidth = '';
    el.style.overflow = '';
    if (inner) inner.style.width = '';

    const fullW = el.offsetWidth;
    const fullH = el.offsetHeight;
    // A point anchor has no element to read a rect from: the panel morphs
    // out of the click itself — a zero-size start at the cursor, radius 0.
    const anchorRect = anchor instanceof HTMLElement ? anchor.getBoundingClientRect() : { width: 0, height: 0 };
    const startR = anchor instanceof HTMLElement ? anchorRadiusPx(anchor, anchorRect) : 0;

    if (inner) {
      inner.style.width = `${inner.offsetWidth}px`;
      inner.style.transition = 'none';
      inner.style.opacity = '0';
      inner.style.transform = 'scale(0.86)';
    }

    el.style.willChange = 'width, height, border-radius';
    el.style.transition = 'none';
    el.style.minWidth = '0px';
    el.style.overflow = 'hidden';
    el.style.width = `${anchorRect.width}px`;
    el.style.height = `${anchorRect.height}px`;
    el.style.borderRadius = `${startR}px`;

    void el.offsetHeight;

    let settleTimer: ReturnType<typeof setTimeout> | null = null;
    const raf = requestAnimationFrame(() => {
      el.style.transition =
        'width 0.5s var(--spring-hero), height 0.5s var(--spring-hero), border-radius 0.34s ease-out';
      el.style.width = `${fullW}px`;
      el.style.height = `${fullH}px`;
      el.style.borderRadius = `${MENU_RADIUS}px`;

      if (inner) {
        inner.style.transition = 'opacity 0.22s ease-out 0.06s, transform 0.46s var(--spring-soft) 0.03s';
        inner.style.opacity = '1';
        inner.style.transform = 'scale(1)';
      }

      // Release fixed dimensions after settling so submenus can resize.
      settleTimer = setTimeout(() => {
        if (!closingRef.current) {
          el.style.width = '';
          el.style.height = '';
          el.style.minWidth = '';
          el.style.overflow = '';
          el.style.willChange = 'auto';
          if (inner) inner.style.width = '';
        }
      }, 520);
    });

    return () => {
      cancelAnimationFrame(raf);
      if (settleTimer) clearTimeout(settleTimer);
      if (closeTimer.current) clearTimeout(closeTimer.current);
      if (revealAnchorTimer.current) clearTimeout(revealAnchorTimer.current);
      el.style.width = '';
      el.style.height = '';
      el.style.minWidth = '';
      el.style.overflow = '';
      el.style.borderRadius = '';
      el.style.willChange = '';
      if (inner) {
        inner.style.width = '';
        inner.style.opacity = '';
        inner.style.transform = '';
      }
      if (anchor instanceof HTMLElement) {
        anchor.style.opacity = '';
        anchor.style.transition = prevAnchorTransition;
      }
    };
  }, [anchor]);

  useEffect(() => {
    panel.current?.querySelector<HTMLElement>('[role^="menuitem"]')?.focus({ preventScroll: true });
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.stopPropagation();
        requestClose(true);
      } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault();
        const items = [...(panel.current?.querySelectorAll<HTMLElement>('[role^="menuitem"]:not(:disabled)') ?? [])];
        const index = items.indexOf(document.activeElement as HTMLElement);
        const next = event.key === 'ArrowDown' ? index + 1 : index - 1;
        items[(next + items.length) % items.length]?.focus();
      }
    };
    const onPointerDown = (event: PointerEvent) => {
      if (!panel.current?.contains(event.target as Node)) requestClose();
    };
    const onScroll = (event: Event) => {
      if (!panel.current?.contains(event.target as Node)) requestClose();
    };
    const onResize = () => requestClose();
    document.addEventListener('keydown', onKey, true);
    document.addEventListener('pointerdown', onPointerDown, true);
    document.addEventListener('scroll', onScroll, true);
    window.addEventListener('resize', onResize);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      document.removeEventListener('pointerdown', onPointerDown, true);
      document.removeEventListener('scroll', onScroll, true);
      window.removeEventListener('resize', onResize);
    };
  }, [requestClose]);

  return createPortal(
    <>
      <div
        className={`fixed inset-0 z-[calc(var(--z-contextual-menus)-1)] ${closing ? 'pointer-events-none' : ''}`}
        onPointerDown={() => requestClose()}
        aria-hidden="true"
      />
      <div
        ref={panel}
        className={`fixed z-(--z-contextual-menus) overflow-y-auto rounded-[16px] border-[0.5px] border-vibrant-divider bg-(--menuMaterialBackground) p-[6px] shadow-[inset_0_0.5px_0_rgba(255,255,255,0.28),0_12px_40px_var(--glassMaterialShadowColor)] [backdrop-filter:saturate(2.2)_blur(32px)] [contain:layout_style] ${panelClassName} ${closing ? 'pointer-events-none' : ''}`}
        style={position}
        role="menu"
        aria-label={label}
      >
        <div ref={content} style={{ transformOrigin: originFor(placement) }}>
          {children}
        </div>
      </div>
    </>,
    document.body,
  );
}

interface MenuItemProps {
  onSelect: () => void;
  icon?: ReactNode;
  /** Optional subtitle below the label (Android's IosMenuRow description). */
  description?: string | null;
  /** Shows a checkmark (a radio-style choice); null leaves the space empty. */
  checked?: boolean | null;
  destructive?: boolean;
  disabled?: boolean;
  /** Extra text at the trailing edge. */
  trailing?: ReactNode;
  children: ReactNode;
}

export function MenuItem({
  onSelect,
  icon,
  description,
  checked,
  destructive,
  disabled,
  trailing,
  children,
}: MenuItemProps) {
  return (
    <button
      className="flex min-h-7 w-full items-center gap-2 rounded-[9px] px-2 py-1 text-start type-body text-primary transition-colors duration-100 enabled:hover:bg-quinary focus-visible:bg-quinary disabled:text-tertiary data-destructive:text-destructive"
      role={checked === undefined ? 'menuitem' : 'menuitemradio'}
      aria-checked={checked === undefined ? undefined : !!checked}
      data-destructive={destructive || undefined}
      disabled={disabled}
      onClick={onSelect}
    >
      {checked !== undefined && <span className="inline-grid w-3.5 flex-none place-items-center text-key">{checked && <Check size={14} strokeWidth={2.6} />}</span>}
      {icon && <span className="inline-grid w-5 flex-none place-items-center text-secondary">{icon}</span>}
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="truncate">{children}</span>
        {description && <span className="truncate text-[11px] leading-[14px] text-secondary">{description}</span>}
      </span>
      {trailing && <span className="flex-none text-secondary">{trailing}</span>}
    </button>
  );
}

/** Side-by-side quick action tiles across the top of a track menu (Android's IosMenuQuickActions). */
export function MenuQuickActions({ children }: { children: ReactNode }) {
  return <div className="grid auto-cols-fr grid-flow-col gap-1 px-0.5 py-0.5">{children}</div>;
}

/** One tile of MenuQuickActions: icon stacked over a short centered label. */
export function MenuQuickAction({
  icon,
  label,
  active = false,
  disabled = false,
  onSelect,
}: {
  icon: ReactNode;
  label: string;
  active?: boolean;
  disabled?: boolean;
  onSelect: () => void;
}) {
  return (
    <button
      type="button"
      role="menuitem"
      disabled={disabled}
      onClick={onSelect}
      className="flex flex-col items-center justify-center gap-1 rounded-[10px] px-1.5 py-2 text-center transition-colors duration-100 enabled:hover:bg-quinary focus-visible:bg-quinary disabled:opacity-45"
    >
      <span className={active ? 'text-key' : 'text-primary'}>{icon}</span>
      <span className="max-w-full truncate text-[11px] leading-[14px] font-medium text-primary">{label}</span>
    </button>
  );
}

export function MenuSeparator() {
  return <div className="mx-2 my-[5px] border-t-[0.5px] border-t-vibrant-divider" role="separator" />;
}

/** A non-interactive heading inside a menu. */
export function MenuHeader({ children }: { children: ReactNode }) {
  return <div className="px-2 pt-1.5 pb-1 type-subhead-emphasized text-secondary">{children}</div>;
}
