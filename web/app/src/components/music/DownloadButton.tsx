import { ArrowDownCircle, CheckCircle2, Loader2 } from 'lucide-react';
import { useState } from 'react';
import { detailButton } from '@/components/music/DetailHeader';
import type { Track } from '@/data/music/types';
import { downloadAll, useOffline } from '@/playback/offline';

/** The header's Download: every song on the page, kept for offline listening. */
export function DownloadAllButton({ tracks, fallbackArtwork }: { tracks: Track[]; fallbackArtwork?: string | null }) {
  const items = useOffline((s) => s.items);
  const active = useOffline((s) => s.active);
  const [busy, setBusy] = useState(false);
  const have = new Set(items.map((i) => i.videoId));
  const playable = tracks.filter((t) => !t.unavailable);
  const done = playable.filter((t) => have.has(t.videoId)).length;
  const all = playable.length > 0 && done === playable.length;
  const running = busy || playable.some((t) => t.videoId in active);
  return (
    <button
      className={detailButton.circle}
      disabled={!playable.length || running || all}
      aria-label={all ? 'Downloaded' : running ? `Downloading ${done} of ${playable.length}` : 'Download'}
      title={all ? 'Downloaded' : running ? `Downloading… ${done} of ${playable.length}` : 'Download for offline listening'}
      onClick={() => {
        setBusy(true);
        void downloadAll(playable.map((t) => (t.thumbnail || !fallbackArtwork ? t : { ...t, thumbnail: fallbackArtwork }))).finally(() => setBusy(false));
      }}
    >
      {all ? <CheckCircle2 size={17} className="text-key" /> : running ? <Loader2 size={17} className="animate-spin" /> : <ArrowDownCircle size={17} />}
    </button>
  );
}
