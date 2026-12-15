// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SpotifyTrack } from '@bitchord/shared/bridge';
import type { Track } from '@/data/music/types';
import type { SpotifyRowsHandle } from '@/data/spotify/queries';

const song = (title: string, artist: string, videoId: string): Track => ({
  videoId,
  title,
  artists: [{ name: artist, id: null }],
  album: null,
  durationSec: 170,
  explicit: false,
  thumbnail: null,
  index: null,
  plays: null,
});

const right = song('Boston', 'Stella Lefty', 'yt-right');
const wrong = song('Rylee Is Calling', 'Someone', 'yt-wrong');

vi.mock('@/data/spotify/api', () => ({
  searchQuery: (t: { title: string; artist: string }) => `${t.title} ${t.artist}`,
  reviewCandidates: vi.fn(async () => [right, wrong]),
}));

const { SpotifyReviewDialog } = await import('./SpotifyReviewDialog');

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const spotify = (title: string, artist: string): SpotifyTrack =>
  ({ id: `sp-${title}`, title, artist, album: null, durationMs: 170_000, imageUrl: null }) as SpotifyTrack;

const sources = [spotify('Fine', 'A'), spotify('Boston', 'Stella Lefty'), spotify('Kangana Tera Ni', 'Abeer Arora')];

function handle(): SpotifyRowsHandle {
  return {
    status: 'ready',
    error: null,
    total: 3,
    matching: 0,
    rows: [song('Fine', 'A', 'yt-fine'), { ...wrong, guess: true }, { ...song('Kangana Tera Ni', 'Abeer Arora', 'spotify:x'), unavailable: 'missing' }],
    retry: vi.fn(),
    spotifyTrack: (i) => sources[i],
    applyReview: vi.fn(),
  };
}

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
});

async function open(rows: SpotifyRowsHandle, onClose = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await act(async () =>
    root.render(
      <QueryClientProvider client={client}>
        <SpotifyReviewDialog rows={rows} onClose={onClose} />
      </QueryClientProvider>,
    ),
  );
  await act(async () => new Promise((r) => setTimeout(r, 0)));
  return onClose;
}

const buttons = () => [...document.querySelectorAll<HTMLButtonElement>('[role=dialog] button')];
const button = (text: string) => buttons().find((b) => b.textContent?.includes(text))!;
const click = (el: HTMLElement) => act(async () => el.click());

describe('SpotifyReviewDialog', () => {
  it('lists only the guess and the song not found, and says how many of each', async () => {
    await open(handle());
    const dialog = document.querySelector('[role=dialog]')!;
    expect(dialog.textContent).toContain('1 song is a best guess and 1 song was not found');
    expect(button('Best guess: Rylee Is Calling by Someone')).toBeTruthy();
    expect(button('Not found on YouTube Music')).toBeTruthy();
    expect(dialog.textContent).not.toContain('Fine');
  });

  it('opens on the first track, marks its guess, and saves the song picked instead', async () => {
    const rows = handle();
    const onClose = await open(rows);
    const guess = buttons().find((b) => b.getAttribute('aria-pressed') === 'true')!;
    expect(guess.textContent).toContain('Rylee Is Calling');

    await click(buttons().find((b) => b.getAttribute('aria-pressed') === 'false' && b.textContent?.includes('Boston'))!);
    await click(button('Save 1 choice'));

    expect(rows.applyReview).toHaveBeenCalledWith(new Map([[1, { kind: 'confident', track: right }]]));
    expect(onClose).toHaveBeenCalled();
  });

  it('moves on to the next track after a choice, and can leave that one out', async () => {
    const rows = handle();
    await open(rows);
    await click(buttons().find((b) => b.getAttribute('aria-pressed') === 'false' && b.textContent?.includes('Boston'))!);
    const expanded = buttons().filter((b) => b.getAttribute('aria-expanded') === 'true');
    expect(expanded).toHaveLength(1);
    expect(expanded[0]!.textContent).toContain('Kangana Tera Ni');

    await click(button('Leave out of the import'));
    await click(button('Save 2 choices'));
    expect(rows.applyReview).toHaveBeenCalledWith(
      new Map<number, unknown>([
        [1, { kind: 'confident', track: right }],
        [2, { kind: 'left-out' }],
      ]),
    );
  });

  it('drops the choices on Cancel', async () => {
    const rows = handle();
    const onClose = await open(rows);
    await click(button('Leave out of the import'));
    await click(button('Cancel'));
    expect(rows.applyReview).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalled();
  });
});
