import { Check } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { placeMenu, type MenuPlacement } from './menuPlacement';

export type { MenuPlacement };

/** How long typed letters keep adding to one type-ahead search, as a native menu's do. */
const TYPE_AHEAD_MS = 600;

/** A row's label for type-ahead. */
const menuLabel = (item: HTMLElement) => (item.textContent || '').trim().toLowerCase();

interface MenuProps {
  /** The element the menu opens from. */
  anchor: HTMLElement;
  placement?: MenuPlacement;
  /** Opens at this point instead (a right-click), beside the row rather than over it. */
  point?: { x: number; y: number };
  onClose: () => void;
  label: string;
  /** At least as wide as the anchor (a pop-up button's menu). */
  matchWidth?: boolean;
  children: ReactNode;
}

/**
 * Apple's contextual menu (report §8): a glass panel, 185px minimum, 13px
 * items, hairline separators, red for destructive items. Hung off a button, or
 * at the pointer for a right-click, flipped to whichever side has room and
 * never over the row it's for. Closes on Escape, a click outside, or a scroll
 * of the page under it.
 */
export function Menu({ anchor, placement = 'below-end', point, onClose, label, matchWidth, children }: MenuProps) {
  const panel = useRef<HTMLDivElement>(null);

  useLayoutEffect(() => {
    const node = panel.current!;
    const rect = anchor.getBoundingClientRect();
    if (matchWidth) node.style.minWidth = `${rect.width}px`;
    const viewport = { width: window.innerWidth, height: window.innerHeight };
    const place = placeMenu(rect, { width: node.offsetWidth, height: node.scrollHeight }, viewport, placement, point);
    // Pinned by the edge it grows from, so rows that arrive later (a playlist list) don't push it over the anchor.
    const fromBottom = place.origin.endsWith('bottom');
    const height = Math.min(node.scrollHeight, place.maxHeight);
    Object.assign(node.style, {
      left: `${place.left}px`,
      top: fromBottom ? '' : `${place.top}px`,
      bottom: fromBottom ? `${viewport.height - place.top - height}px` : '',
      maxHeight: `${place.maxHeight}px`,
      transformOrigin: place.origin,
      visibility: 'visible',
    });
    // Measured once, as it opens: a menu doesn't follow its anchor.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    panel.current?.querySelector<HTMLElement>('[role^="menuitem"]')?.focus({ preventScroll: true });
    let typed = '';
    let typedAt = 0;
    const onKey = (event: KeyboardEvent) => {
      const items = () => [...(panel.current?.querySelectorAll<HTMLElement>('[role^="menuitem"]:not(:disabled)') ?? [])];
      if (event.key === 'Escape') {
        event.stopPropagation();
        onClose();
        anchor.focus();
      } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault();
        const all = items();
        const index = all.indexOf(document.activeElement as HTMLElement);
        const next = event.key === 'ArrowDown' ? index + 1 : index - 1;
        all[(next + all.length) % all.length]?.focus();
      } else if (event.key === 'Home' || event.key === 'End') {
        event.preventDefault();
        const all = items();
        all[event.key === 'Home' ? 0 : all.length - 1]?.focus();
      } else if (
        event.key.length === 1 &&
        !event.ctrlKey &&
        !event.metaKey &&
        !event.altKey &&
        !(event.target instanceof HTMLInputElement) &&
        panel.current?.contains(event.target as Node)
      ) {
        // Type-ahead: letters typed in quick succession go to the first row whose label starts with them.
        typed = event.timeStamp - typedAt < TYPE_AHEAD_MS ? typed + event.key.toLowerCase() : event.key.toLowerCase();
        typedAt = event.timeStamp;
        if (typed.trim() === '') return;
        event.preventDefault();
        const all = items();
        const from = all.indexOf(document.activeElement as HTMLElement);
        // One letter again and again steps through the rows starting with it, as a native menu does.
        const step = [...typed].every((c) => c === typed[0]) ? 1 : 0;
        const search = step ? typed.charAt(0) : typed;
        const start = Math.max(0, from + step);
        const order = [...all.slice(start), ...all.slice(0, start)];
        order.find((item) => menuLabel(item).startsWith(search))?.focus();
      }
    };
    const onScroll = (event: Event) => {
      if (!panel.current?.contains(event.target as Node)) onClose();
    };
    document.addEventListener('keydown', onKey, true);
    document.addEventListener('scroll', onScroll, true);
    window.addEventListener('resize', onClose);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      document.removeEventListener('scroll', onScroll, true);
      window.removeEventListener('resize', onClose);
    };
  }, [anchor, onClose]);

  return createPortal(
    <>
      <div
        className="fixed inset-0 z-[calc(var(--z-contextual-menus)-1)]"
        onPointerDown={onClose}
        onContextMenu={(event) => (event.preventDefault(), onClose())}
        aria-hidden="true"
      />
      <div
        ref={panel}
        // Apple's amp-contextual-menu (report §8).
        className="invisible fixed z-(--z-contextual-menus) max-w-[300px] min-w-[185px] animate-menu-in overflow-y-auto rounded-[10px] bg-thick-material p-[5px] shadow-[0_0_0_0.5px_var(--vibrantDivider),0_10px_40px_var(--glassMaterialShadowColor)] [backdrop-filter:saturate(2.2)_blur(32px)]"
        role="menu"
        aria-label={label}
        onContextMenu={(event) => event.preventDefault()}
      >
        {children}
      </div>
    </>,
    document.body,
  );
}

interface MenuItemProps {
  onSelect: () => void;
  icon?: ReactNode;
  /** Shows a checkmark (a radio-style choice); null leaves the space empty. */
  checked?: boolean | null;
  destructive?: boolean;
  disabled?: boolean;
  /** Extra text at the trailing edge. */
  trailing?: ReactNode;
  children: ReactNode;
}

export function MenuItem({ onSelect, icon, checked, destructive, disabled, trailing, children }: MenuItemProps) {
  return (
    <button
      className="flex min-h-7 w-full items-center gap-2 rounded-[5px] px-2 py-1 text-start type-body text-primary enabled:hover:bg-quinary focus-visible:bg-quinary disabled:text-tertiary data-destructive:text-destructive"
      role={checked === undefined ? 'menuitem' : 'menuitemradio'}
      aria-checked={checked === undefined ? undefined : !!checked}
      data-destructive={destructive || undefined}
      disabled={disabled}
      onClick={onSelect}
    >
      {checked !== undefined && <span className="inline-grid w-3.5 flex-none place-items-center text-key">{checked && <Check size={14} strokeWidth={2.6} />}</span>}
      {icon && <span className="inline-grid w-5 flex-none place-items-center text-secondary">{icon}</span>}
      <span className="min-w-0 flex-1 truncate">{children}</span>
      {trailing && <span className="flex-none text-secondary">{trailing}</span>}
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
