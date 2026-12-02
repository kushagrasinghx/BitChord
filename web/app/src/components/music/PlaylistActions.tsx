import { useQuery } from '@tanstack/react-query';
import { ArrowUpDown, GripVertical, MoreHorizontal, Pencil, Pin, PinOff, Trash2, X } from 'lucide-react';
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router';
import { Menu, MenuItem, MenuSeparator } from '@/components/Menu';
import { isPinned, MAX_PINNED_PLAYLISTS, usePinnedPlaylists } from '@/data/music/pinnedPlaylists';
import { fetchPlaylistEntries, useDeletePlaylist, useRenamePlaylist, useReorderPlaylist, type PlaylistEntry } from '@/data/music/playlistEdit';
import { Artwork } from './Artwork';
import { detailButton } from './DetailHeader';
import { LoadError } from './States';

/** A pinned playlist's icon in the sidebar, in place of the list icon. */
export const PinnedIcon = () => <Pin size={15} strokeWidth={1.8} aria-label="Pinned" />;

const errorText = (error: unknown) => (error instanceof Error ? error.message : String(error));

/** The app's modal (ConfirmDialog's scrim and card), for a dialog with its own buttons. */
function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const id = useId();
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      onClose();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [onClose]);
  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center bg-scrim" onPointerDown={(e) => e.target === e.currentTarget && onClose()}>
      <div
        className="flex w-[min(420px,calc(100vw-32px))] animate-zoom flex-col gap-3 rounded-[14px] bg-page p-5 shadow-glass"
        role="dialog"
        aria-modal="true"
        aria-labelledby={`${id}-title`}
      >
        <h2 id={`${id}-title`} className="type-title-2-emphasized">
          {title}
        </h2>
        {children}
      </div>
    </div>,
    document.body,
  );
}

const cancelButton = 'rounded-[14px] bg-quinary px-3.5 py-1.5 type-callout-emphasized text-primary hover:bg-quaternary disabled:opacity-40';
const confirmButton = 'rounded-[14px] px-3.5 py-1.5 type-callout-emphasized text-white enabled:hover:opacity-90 disabled:opacity-40';

/** Renaming: the name, and nothing sent until Save (MainViewModel.renamePlaylist). */
function RenameDialog({ id, title, onClose }: { id: string; title: string; onClose: () => void }) {
  const [name, setName] = useState(title);
  const rename = useRenamePlaylist(id);
  const trimmed = name.trim();
  return (
    <Modal title="Rename Playlist" onClose={onClose}>
      <form
        className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          if (trimmed && trimmed !== title) rename.mutate(trimmed, { onSuccess: onClose });
        }}
      >
        <input
          className="rounded-[8px] bg-quinary px-2.5 py-1.5 type-body text-primary outline-none focus-visible:ring-2 focus-visible:ring-key"
          aria-label="Playlist name"
          value={name}
          maxLength={150}
          autoFocus
          onFocus={(event) => event.currentTarget.select()}
          onChange={(event) => setName(event.target.value)}
        />
        {rename.isError && (
          <p className="type-callout text-red" role="alert">
            Couldn’t rename it: {errorText(rename.error)}
          </p>
        )}
        <div className="mt-1 flex justify-end gap-2">
          <button type="button" className={cancelButton} onClick={onClose}>
            Cancel
          </button>
          <button type="submit" className={`${confirmButton} bg-key`} disabled={!trimmed || trimmed === title || rename.isPending}>
            {rename.isPending ? 'Saving…' : 'Save'}
          </button>
        </div>
      </form>
    </Modal>
  );
}

/** The phone's alert before a playlist goes: what will go, Cancel, and a red Delete. */
function DeleteDialog({ id, title, onClose }: { id: string; title: string; onClose: () => void }) {
  const remove = useDeletePlaylist(id);
  const navigate = useNavigate();
  return (
    <Modal title="Delete Playlist?" onClose={() => !remove.isPending && onClose()}>
      <p className="type-body text-secondary">“{title}” will be deleted from your YouTube Music library. This can’t be undone.</p>
      {remove.isError && (
        <p className="type-callout text-red" role="alert">
          Couldn’t delete it: {errorText(remove.error)}
        </p>
      )}
      <div className="mt-1 flex justify-end gap-2">
        <button className={cancelButton} onClick={onClose} disabled={remove.isPending}>
          Cancel
        </button>
        <button
          className={`${confirmButton} bg-red`}
          disabled={remove.isPending}
          autoFocus
          onClick={() => remove.mutate(undefined, { onSuccess: () => navigate('/library/playlists', { replace: true }) })}
        >
          {remove.isPending ? 'Deleting…' : 'Delete'}
        </button>
      </div>
    </Modal>
  );
}

/**
 * The playlist header's ⋯ (BrowseActionsMenu.kt, DetailScreen.kt): Pin for
 * any playlist, signed in; then Reorder, Rename and Delete on the account's
 * own.
 */
export function PlaylistMenu({ id, title, owned, signedIn, onReorder }: { id: string; title: string; owned: boolean; signedIn: boolean; onReorder: () => void }) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [dialog, setDialog] = useState<'rename' | 'delete' | null>(null);
  const close = useCallback(() => setAnchor(null), []);
  const closeDialog = useCallback(() => setDialog(null), []);
  const pins = usePinnedPlaylists((s) => s.ids);
  if (!signedIn) return null;
  const pinned = isPinned(pins, id);
  const full = !pinned && pins.length >= MAX_PINNED_PLAYLISTS;
  return (
    <>
      <button
        className={detailButton.circle}
        aria-label={`More options for ${title}`}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        onClick={(e) => setAnchor(anchor ? null : e.currentTarget)}
      >
        <MoreHorizontal size={18} strokeWidth={2.2} />
      </button>
      {anchor && (
        <Menu anchor={anchor} onClose={close} label={title}>
          <MenuItem
            icon={pinned ? <PinOff size={15} /> : <Pin size={15} />}
            disabled={full}
            onSelect={() => (close(), usePinnedPlaylists.getState().toggle(id))}
          >
            {pinned ? 'Unpin from Sidebar' : full ? `Only ${MAX_PINNED_PLAYLISTS} Playlists Can Be Pinned` : 'Pin to Sidebar'}
          </MenuItem>
          {owned && (
            <>
              <MenuSeparator />
              <MenuItem icon={<ArrowUpDown size={15} />} onSelect={() => (close(), onReorder())}>
                Reorder Songs
              </MenuItem>
              <MenuItem icon={<Pencil size={15} />} onSelect={() => (close(), setDialog('rename'))}>
                Rename Playlist
              </MenuItem>
              <MenuItem icon={<Trash2 size={15} />} destructive onSelect={() => (close(), setDialog('delete'))}>
                Delete Playlist
              </MenuItem>
            </>
          )}
        </Menu>
      )}
      {dialog === 'rename' && <RenameDialog id={id} title={title} onClose={closeDialog} />}
      {dialog === 'delete' && <DeleteDialog id={id} title={title} onClose={closeDialog} />}
    </>
  );
}

const reorderRow =
  'group/entry grid h-[54px] cursor-grab grid-cols-[24px_40px_minmax(0,1fr)] items-center gap-3 rounded-row px-2 outline-none hover:bg-tracklist-hover focus-visible:bg-quinary active:cursor-grabbing data-dragging:bg-quinary data-dragging:opacity-60';

/**
 * Rearranging the account's playlist (ReorderPlaylistPage), drawn in place of
 * its track list: every entry as YouTube has it now, moved by dragging or by
 * Alt+Up and Alt+Down, and nothing sent until Save. Held here and saved as one
 * edit, because a drag passes through many positions on the way to the one
 * it was meant for, and each would otherwise be a request.
 */
export function ReorderSongs({ id, onClose }: { id: string; onClose: () => void }) {
  const entries = useQuery({
    queryKey: ['music', 'playlist-entries', id],
    queryFn: () => fetchPlaylistEntries(id),
    staleTime: 0,
    gcTime: 0,
    refetchOnWindowFocus: false,
  });
  const reorder = useReorderPlaylist(id);
  const [moved, setMoved] = useState<PlaylistEntry[] | null>(null);
  const [dragging, setDragging] = useState<string | null>(null);
  const keyboardMoved = useRef<string | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const list = useRef<HTMLOListElement>(null);
  const original = entries.data ?? [];
  const order = moved ?? original;
  const changed = moved !== null && moved.some((entry, i) => entry.setVideoId !== original[i]?.setVideoId);

  const move = (from: number, to: number) => {
    if (from === to || to < 0 || to >= order.length) return;
    const next = [...order];
    next.splice(to, 0, ...next.splice(from, 1));
    setMoved(next);
    setAnnouncement(`${next[to]!.title}, position ${to + 1} of ${next.length}`);
  };

  // A moved row is put back in the DOM, which can take the focus with it; the keyboard keeps its place.
  useEffect(() => {
    const id = keyboardMoved.current;
    keyboardMoved.current = null;
    if (id) list.current?.querySelector<HTMLElement>(`[data-entry="${CSS.escape(id)}"]`)?.focus();
  }, [order]);

  return (
    <section className="mx-(--body-gutter)" aria-label="Reorder songs" onKeyDown={(event) => event.key === 'Escape' && !reorder.isPending && onClose()}>
      <div className="flex flex-wrap items-center gap-3.5 border-b-[0.5px] border-b-divider pb-3">
        <button className={detailButton.circle} aria-label="Cancel" title="Cancel" onClick={onClose} disabled={reorder.isPending}>
          <X size={18} strokeWidth={2.2} />
        </button>
        <div className="flex min-w-0 flex-1 flex-col">
          <h2 className="type-title-2-emphasized">Reorder Songs</h2>
          <p className="type-callout text-secondary">Drag a song, or press Alt+Up or Alt+Down, to move it.</p>
        </div>
        {reorder.isError && (
          <p className="type-callout text-red" role="alert">
            Couldn’t save the new order: {errorText(reorder.error)}
          </p>
        )}
        <button
          className={detailButton.pill}
          disabled={!changed || reorder.isPending}
          onClick={() => reorder.mutate({ original, reordered: order }, { onSuccess: onClose })}
        >
          {reorder.isPending ? 'Saving…' : 'Save'}
        </button>
      </div>
      {entries.isPending && <div className="flex justify-center py-10 type-callout text-secondary">Loading songs…</div>}
      {entries.isError && <LoadError error={entries.error} onRetry={() => void entries.refetch()} />}
      <ol ref={list} className="mt-2 flex flex-col" aria-label="Songs">
        {order.map((entry, i) => (
          <li
            key={entry.setVideoId}
            className={reorderRow}
            data-entry={entry.setVideoId}
            data-dragging={dragging === entry.setVideoId || undefined}
            tabIndex={0}
            aria-label={`${entry.title}, ${entry.byline}, position ${i + 1} of ${order.length}`}
            draggable={!reorder.isPending}
            onKeyDown={(event) => {
              if (!event.altKey || (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') || reorder.isPending) return;
              event.preventDefault();
              const to = event.key === 'ArrowUp' ? i - 1 : i + 1;
              if (to < 0 || to >= order.length) return;
              keyboardMoved.current = entry.setVideoId;
              move(i, to);
            }}
            onDragStart={(event) => {
              event.dataTransfer.effectAllowed = 'move';
              event.dataTransfer.setData('text/plain', entry.title);
              setDragging(entry.setVideoId);
            }}
            // The held row trades places with each row it passes over, so the list shows where it will land.
            onDragOver={(event) => {
              if (!dragging) return;
              event.preventDefault();
              move(
                order.findIndex((e) => e.setVideoId === dragging),
                i,
              );
            }}
            onDrop={(event) => {
              event.preventDefault();
              setDragging(null);
            }}
            onDragEnd={() => setDragging(null)}
          >
            <GripVertical size={16} className="text-tertiary group-hover/entry:text-secondary" aria-hidden="true" />
            <Artwork src={entry.thumbnail} displayWidth={40} radius="var(--radius-artwork-small)" />
            <span className="flex min-w-0 flex-col">
              <span className="truncate type-body text-primary">{entry.title}</span>
              <span className="truncate type-callout text-secondary">{entry.byline}</span>
            </span>
          </li>
        ))}
      </ol>
      <p className="sr-only" aria-live="polite">
        {announcement}
      </p>
    </section>
  );
}
