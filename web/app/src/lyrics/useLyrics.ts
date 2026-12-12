import { useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { create } from 'zustand';
import { usePlayer } from '@/state/player';
import { queryClient } from '@/lib/queryClient';
import { onGranted } from './http';
import { useLyricsOverrides } from './localOverrides';
import { line } from './model';
import { forgetLyrics, lookupLyrics, type LyricsResult, type SourceState } from './repository';
import { useLyricsSettings } from './settings';
import type { LyricsSourceId } from './sources';
import { applyOffsetToLines, synthesizeWordsForLines } from './syncSynthesis';
import { writeTtml } from './ttml';

/** Per track: the provider the user picked in the panel, and how each provider's search went. */
interface LyricsUi {
  picked: Record<string, LyricsSourceId>;
  states: Record<string, Partial<Record<LyricsSourceId, SourceState>>>;
  queryOverrides: Record<string, { title: string; artist: string }>;
  pick: (videoId: string, source: LyricsSourceId | null) => void;
  setCustomQuery: (videoId: string, title: string, artist: string) => void;
  clearCustomQuery: (videoId: string) => void;
}

export const useLyricsUi = create<LyricsUi>()((set) => ({
  picked: {},
  states: {},
  queryOverrides: {},
  pick: (videoId, source) =>
    set((s) => {
      const picked = { ...s.picked };
      if (source) picked[videoId] = source;
      else delete picked[videoId];
      return { picked };
    }),
  setCustomQuery: (videoId, title, artist) =>
    set((s) => ({
      queryOverrides: { ...s.queryOverrides, [videoId]: { title: title.trim(), artist: artist.trim() } },
    })),
  clearCustomQuery: (videoId) =>
    set((s) => {
      const next = { ...s.queryOverrides };
      delete next[videoId];
      return { queryOverrides: next };
    }),
}));

// A host the extension was refused for has been allowed: ask again.
onGranted(() => {
  forgetLyrics();
  void queryClient.invalidateQueries({ queryKey: ['lyrics'] });
});

function reportState(videoId: string, source: LyricsSourceId, state: SourceState) {
  useLyricsUi.setState((s) => ({ states: { ...s.states, [videoId]: { ...s.states[videoId], [source]: state } } }));
}

/** The playing track's lyrics, from the provider chain or the provider picked for it. */
export function useLyrics() {
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);
  const title = usePlayer((s) => s.nowPlaying?.title ?? '');
  const artist = usePlayer((s) => s.nowPlaying?.artist ?? '');
  const durationSec = usePlayer((s) => s.nowPlaying?.durationSec ?? 0);
  const only = useLyricsUi((s) => (videoId ? s.picked[videoId] : undefined));
  const queryOverride = useLyricsUi((s) => (videoId ? s.queryOverrides[videoId] : undefined));
  const effectiveTitle = queryOverride?.title || title;
  const effectiveArtist = queryOverride?.artist ?? artist;
  const order = useLyricsSettings((s) => s.order.filter((id) => !s.disabled.includes(id)).join(','));
  const preferSyllables = useLyricsSettings((s) => s.preferSyllables);
  const autoSyncTiming = useLyricsSettings((s) => s.autoSyncTiming);
  const offsetMs = useLyricsOverrides((s) => (videoId ? (s.offsets[videoId] ?? 0) : 0));
  const tapped = useLyricsOverrides((s) => (videoId ? (s.tapped[videoId] ?? null) : null));
  const custom = useLyricsOverrides((s) => (videoId ? (s.custom[videoId] ?? null) : null));

  const query = useQuery<LyricsResult | null>({
    queryKey: ['lyrics', videoId, effectiveTitle, effectiveArtist, only ?? null, order, preferSyllables, autoSyncTiming],
    enabled: !!videoId && !!effectiveTitle,
    staleTime: Infinity,
    gcTime: 30 * 60_000,
    retry: false,
    queryFn: () => {
      const player = usePlayer.getState();
      const entry = player.queue[player.index];
      const dur = entry?.track.durationSec || player.nowPlaying?.durationSec || 0;
      return lookupLyrics(
        {
          videoId: videoId!,
          title: effectiveTitle,
          artist: effectiveArtist,
          durationMs: Math.round(dur * 1000),
          album: entry?.track.album?.name ?? null,
        },
        { ...(only && { only }), onSource: (source, state) => reportState(videoId!, source, state) },
      );
    },
  });

  const data = useMemo(() => {
    const base = query.data;
    if (!base && !custom && !tapped) return base;

    let lines = custom ? custom.lines : base ? base.lines : [];
    let syncMode = custom ? (custom.wordSynced ? 'synthesized-word' : custom.synced ? 'aligned-plain' : 'plain') : base?.syncMode;
    let synced = custom ? custom.synced : (base?.synced ?? false);
    let wordSynced = custom ? custom.wordSynced : (base?.wordSynced ?? false);
    let changed = Boolean(custom);

    if (tapped && tapped.lines.length > 0) {
      const baseTapped = tapped.lines.map((t) => line(t.timeMs, t.text));
      lines = synthesizeWordsForLines(baseTapped, Math.round(durationSec * 1000));
      synced = true;
      wordSynced = lines.some((l) => l.words.length > 0);
      syncMode = 'user-tapped';
      changed = true;
    }

    if (offsetMs !== 0 && synced) {
      lines = applyOffsetToLines(lines, offsetMs);
      changed = true;
    }

    if (!changed) return base;
    return {
      source: base?.source ?? 'lrclib',
      label: custom || tapped ? 'Custom Lyrics' : (base?.label ?? 'Custom Lyrics'),
      lines,
      ttml: writeTtml(lines),
      synced,
      wordSynced,
      syncMode,
    } satisfies LyricsResult;
  }, [query.data, custom, tapped, offsetMs, durationSec]);

  return { ...query, data };
}
