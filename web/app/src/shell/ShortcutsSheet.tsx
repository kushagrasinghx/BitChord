import { Fragment, useEffect, useId } from 'react';
import { createPortal } from 'react-dom';
import { create } from 'zustand';

/** Whether the shortcuts sheet is up: opened by "?" (useKeyboardShortcuts) or the account menu. */
export const useShortcutsSheet = create<{ open: boolean; toggle: () => void; setOpen: (open: boolean) => void }>((set) => ({
  open: false,
  toggle: () => set((s) => ({ open: !s.open })),
  setOpen: (open) => set({ open }),
}));

// The command key as this computer names it.
const MOD = /Mac|iPhone|iPad/.test(navigator.userAgent) ? '⌘' : 'Ctrl';

/** Each shortcut as its keys (alternatives separated by "or") and what it does; kept in step with useKeyboardShortcuts. */
const GROUPS: { title: string; rows: [keys: string[][], label: string][] }[] = [
  {
    title: 'Playback',
    rows: [
      [[['Space']], 'Play or pause'],
      [[['←'], ['→']], 'Back or forward 10 seconds'],
      [[['Shift', '←'], ['Shift', '→']], 'Previous or next song'],
      [[[MOD, '←'], [MOD, '→']], 'Previous or next song'],
      [[[MOD, '↑'], [MOD, '↓']], 'Volume up or down'],
      [[['M']], 'Mute or unmute'],
    ],
  },
  {
    title: 'View',
    rows: [
      [[['L']], 'Show or hide lyrics'],
      [[['Q']], 'Show or hide Up Next'],
      [[['Esc']], 'Close the player or side panel'],
      [[['/'], [MOD, 'F']], 'Search'],
      [[['?']], 'Keyboard shortcuts'],
    ],
  },
];

const key = 'inline-grid h-6 min-w-6 place-items-center rounded-[6px] bg-quinary px-1.5 type-footnote text-primary';

function Keys({ keys }: { keys: string[][] }) {
  return (
    <span className="flex flex-none items-center gap-1.5 type-footnote text-secondary">
      {keys.map((combo, i) => (
        <Fragment key={i}>
          {i > 0 && <span>or</span>}
          <span className="flex items-center gap-1">
            {combo.map((k) => (
              <kbd key={k} className={key}>
                {k}
              </kbd>
            ))}
          </span>
        </Fragment>
      ))}
    </span>
  );
}

/** The keyboard shortcuts in the app's modal (ConfirmDialog's scrim and card): what each does, then its keys. */
function ShortcutsSheet({ onClose }: { onClose: () => void }) {
  const id = useId();
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      // Ahead of the app's own Esc, so it doesn't also close the player behind.
      e.stopPropagation();
      onClose();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [onClose]);

  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center bg-scrim" onPointerDown={(e) => e.target === e.currentTarget && onClose()}>
      <div
        className="flex max-h-[calc(100vh-32px)] w-[min(440px,calc(100vw-32px))] animate-zoom flex-col overflow-y-auto rounded-[14px] bg-page p-5 shadow-glass"
        role="dialog"
        aria-modal="true"
        aria-labelledby={`${id}-title`}
        tabIndex={-1}
        ref={(node) => node?.focus({ preventScroll: true })}
      >
        <h2 id={`${id}-title`} className="type-title-2-emphasized">
          Keyboard Shortcuts
        </h2>
        {GROUPS.map((group) => (
          <section key={group.title} className="pt-3">
            <h3 className="pb-1 type-callout-emphasized text-secondary">{group.title}</h3>
            <dl className="flex flex-col">
              {group.rows.map(([keys, label]) => (
                <div key={label + keys.flat().join()} className="flex min-h-9 items-center justify-between gap-4 border-b-[0.5px] border-b-divider last:border-b-0">
                  <dt className="type-body">{label}</dt>
                  <dd>
                    <Keys keys={keys} />
                  </dd>
                </div>
              ))}
            </dl>
          </section>
        ))}
      </div>
    </div>,
    document.body,
  );
}

/** Mounted once in the shell, so the sheet can open from any page. */
export function ShortcutsHost() {
  const open = useShortcutsSheet((s) => s.open);
  const setOpen = useShortcutsSheet((s) => s.setOpen);
  return open ? <ShortcutsSheet onClose={() => setOpen(false)} /> : null;
}
