import { useEffect, useState } from 'react';
import { desktop } from '@/lib/desktop';
import { getPlayhead, usePlayer } from '@/state/player';

/**
 * Feeds the desktop lyrics window (web/desktop/lyrics) while it's open: the
 * playing song's synced lyrics, the line being sung, the next one, and how
 * far into the line it is.
 */
export function DesktopLyricsFeed() {
  const [active, setActive] = useState(false);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);

  useEffect(() => desktop?.onLyricsActive?.(setActive), []);

  useEffect(() => {
    if (!active || !desktop?.reportLyric) return;
    const report = desktop.reportLyric;
    const { queue, index, nowPlaying } = usePlayer.getState();
    const track = queue[index]?.track;
    if (!videoId || !nowPlaying) {
      report({ line: '', next: '', progress: 0, message: 'Nothing playing' });
      return;
    }
    let cancelled = false;
    let timer: ReturnType<typeof setInterval> | undefined;
    report({ line: '', next: '', progress: 0, message: nowPlaying.title });
    void (async () => {
      const [{ lookupLyrics }, { endMs }] = await Promise.all([import('@/lyrics/repository'), import('@/lyrics/model')]);
      const found = await lookupLyrics({
        videoId,
        title: track?.title ?? nowPlaying.title,
        artist: track ? track.artists.map((a) => a.name).join(', ') : nowPlaying.artist,
        durationMs: Math.round(nowPlaying.durationSec * 1000),
        album: track?.album?.name ?? null,
      }).catch(() => null);
      if (cancelled) return;
      const lines = (found?.lines ?? []).filter((l) => l.text.trim());
      if (!found?.synced || !lines.length) {
        report({ line: '', next: '', progress: 0, message: lines.length ? `${nowPlaying.title} · lyrics aren’t synced` : `${nowPlaying.title} · no lyrics` });
        return;
      }
      let last = '';
      timer = setInterval(() => {
        const ms = (getPlayhead()?.sec ?? 0) * 1000;
        let i = -1;
        for (let k = 0; k < lines.length; k++) if (lines[k]!.timeMs <= ms + 150) i = k;
        const cur = lines[i];
        const nxt = lines[i + 1];
        if (!cur) {
          const key = `-${nxt?.text}`;
          if (key !== last) report({ line: '', next: '', progress: 0, message: '♪' });
          last = key;
          return;
        }
        const end = Math.max(cur.timeMs + 300, Math.min(endMs(cur), nxt?.timeMs ?? Infinity));
        const progress = Math.max(0, Math.min(1, (ms - cur.timeMs) / (end - cur.timeMs)));
        report({ line: cur.text, next: nxt?.text ?? '', progress });
        last = cur.text;
      }, 90);
    })();
    return () => {
      cancelled = true;
      clearInterval(timer);
    };
  }, [active, videoId]);

  return null;
}
