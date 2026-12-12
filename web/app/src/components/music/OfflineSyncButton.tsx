import { Check, Download, X } from 'lucide-react';
import { useEffect } from 'react';
import { detailButton } from '@/components/music/DetailHeader';
import type { Track } from '@/data/music/types';
import { cancelCollectionSync, downloadCollectionOffline } from '@/playback/download';
import { initOfflineCache, removeOfflineCollection, useOfflineCache } from '@/playback/offlineCache';

interface OfflineSyncButtonProps {
  collectionId: string;
  kind: 'playlist' | 'album';
  title: string;
  artworkUrl: string | null;
  tracks: Track[];
}

export function OfflineSyncButton({ collectionId, kind, title, artworkUrl, tracks }: OfflineSyncButtonProps) {
  const initialized = useOfflineCache((s) => s.initialized);
  const collection = useOfflineCache((s) => s.collections[collectionId]);
  const cachedTracks = useOfflineCache((s) => s.tracks);
  const syncProgress = useOfflineCache((s) => s.syncing[collectionId]);

  useEffect(() => {
    if (!initialized) void initOfflineCache();
  }, [initialized]);

  const synced =
    !!collection &&
    collection.trackIds.length > 0 &&
    collection.trackIds.every((id) => id in cachedTracks);

  if (syncProgress) {
    return (
      <button
        className={detailButton.pill}
        aria-label={`Cancel offline sync (${syncProgress.done}/${syncProgress.total})`}
        title={`Syncing ${syncProgress.currentTitle ?? ''} — click to cancel`}
        onClick={() => cancelCollectionSync(collectionId)}
      >
        <X size={16} strokeWidth={2.2} />
        <span>
          Syncing {syncProgress.done}/{syncProgress.total}
        </span>
      </button>
    );
  }

  if (synced) {
    return (
      <button
        className={detailButton.circle}
        aria-label="Remove offline copy"
        aria-pressed="true"
        title="Saved offline — click to remove"
        onClick={() => void removeOfflineCollection(collectionId)}
      >
        <Check size={18} strokeWidth={2.4} className="text-emerald-400" />
      </button>
    );
  }

  return (
    <button
      className={detailButton.circle}
      aria-label="Download for offline playback"
      title="Download for offline playback"
      disabled={tracks.length === 0}
      onClick={() => void downloadCollectionOffline(collectionId, kind, title, artworkUrl, tracks)}
    >
      <Download size={18} strokeWidth={2.1} />
    </button>
  );
}
