import { Download, FileUp, HardDrive, Search, ShieldCheck, Trash2 } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { downloadBackupFile, importBackupJson } from '@/playback/backup';
import { setDownloadSettings, useDownloadSettings, type DownloadQuality } from '@/playback/download';
import {
  CACHE_LIMIT_CHOICES,
  clearOfflineCache,
  initOfflineCache,
  offlineStorageBytes,
  removeOfflineCollection,
  removeOfflineTrack,
  setCacheLimitMb,
  useOfflineCache,
} from '@/playback/offlineCache';
import { toast } from '@/state/toast';
import { settingsUi } from './settingsStyles';

const QUALITIES = [
  { value: 'auto', label: 'Auto' },
  { value: 'high', label: 'High (YouTube)' },
  { value: 'lossless', label: 'Lossless (addons)' },
];

function formatLimitLabel(mb: number): string {
  if (mb === 0) return 'Unlimited';
  if (mb >= 1024) return `${mb / 1024} GB`;
  return `${mb} MB`;
}

function formatMb(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/** Downloads: quality preference, cache limits, cached songs browser, and JSON backup/restore. */
export default function DownloadsSettingsPage() {
  const quality = useDownloadSettings((s) => s.quality);
  const initialized = useOfflineCache((s) => s.initialized);
  const tracks = useOfflineCache((s) => s.tracks);
  const collections = useOfflineCache((s) => s.collections);
  const cacheLimitMb = useOfflineCache((s) => s.cacheLimitMb);
  const [songQuery, setSongQuery] = useState('');
  const [busyBackup, setBusyBackup] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!initialized) void initOfflineCache();
  }, [initialized]);

  const trackList = useMemo(() => {
    const q = songQuery.trim().toLowerCase();
    return Object.values(tracks)
      .filter((t) => !q || t.title.toLowerCase().includes(q) || t.artist.toLowerCase().includes(q))
      .sort((a, b) => b.cachedAt - a.cachedAt);
  }, [tracks, songQuery]);

  const trackCount = Object.keys(tracks).length;
  const totalBytes = offlineStorageBytes();
  const collectionList = Object.values(collections).sort((a, b) => b.cachedAt - a.cachedAt);

  const handleExport = async () => {
    setBusyBackup(true);
    try {
      const res = await downloadBackupFile();
      toast(`Exported ${res.settingsCount} settings & ${res.eventsCount} play events`);
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Export failed');
    } finally {
      setBusyBackup(false);
    }
  };

  const handleImportFile = async (file: File | undefined) => {
    if (!file) return;
    setBusyBackup(true);
    try {
      const raw = await file.text();
      const res = await importBackupJson(raw, 'merge');
      toast(`Restored ${res.settingsCount} settings & ${res.eventsAdded} play events`);
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Restore failed');
    } finally {
      setBusyBackup(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
    }
  };

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Downloads & Data" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Download size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Download Quality</span>
            <Select
              label="Download Quality"
              value={quality}
              options={QUALITIES}
              onChange={(value) => setDownloadSettings({ quality: value as DownloadQuality })}
            />
          </label>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <HardDrive size={18} />
            </span>
            <span className={settingsUi.rowText}>
              <span>Audio Cache Limit</span>
              <span className={settingsUi.rowDetail}>Automatically evicts oldest cached songs when exceeded.</span>
            </span>
            <Select<number>
              label="Audio Cache Limit"
              value={cacheLimitMb}
              options={CACHE_LIMIT_CHOICES.map((mb) => ({ value: mb, label: formatLimitLabel(mb) }))}
              onChange={(mb) => void setCacheLimitMb(mb)}
            />
          </label>
        </section>

        <section className={settingsUi.group}>
          <div className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <HardDrive size={18} />
            </span>
            <div className="min-w-0 flex-1">
              <div className={settingsUi.rowLabel}>Offline Library</div>
              <div className="type-caption-1 text-secondary">
                {trackCount} {trackCount === 1 ? 'song' : 'songs'} cached ({formatMb(totalBytes)}
                {cacheLimitMb > 0 ? ` / ${formatLimitLabel(cacheLimitMb)}` : ''})
              </div>
            </div>
            {trackCount > 0 && (
              <button
                type="button"
                className="inline-flex items-center gap-1.5 rounded-pill border border-white/15 bg-white/[0.06] px-3 py-1.5 type-subhead-emphasized text-primary hover:bg-white/[0.12]"
                onClick={() => void clearOfflineCache()}
              >
                <Trash2 size={14} />
                <span>Clear All</span>
              </button>
            )}
          </div>
          {collectionList.map((col) => (
            <div key={col.id} className={settingsUi.controlRow}>
              <div className="min-w-0 flex-1">
                <div className="truncate type-body-reduced text-primary">{col.title}</div>
                <div className="type-caption-1 text-secondary capitalize">
                  {col.kind} · {col.trackIds.length} songs
                </div>
              </div>
              <button
                type="button"
                className="rounded-pill border border-white/12 px-2.5 py-1 type-caption-1 text-secondary hover:bg-white/[0.08] hover:text-primary"
                onClick={() => void removeOfflineCollection(col.id)}
              >
                Remove
              </button>
            </div>
          ))}
          {trackCount > 0 && (
            <>
              <div className="flex items-center gap-2 border-t border-divider/60 px-4 py-2.5">
                <Search size={15} className="flex-none text-tertiary" />
                <input
                  type="search"
                  value={songQuery}
                  onChange={(e) => setSongQuery(e.target.value)}
                  placeholder="Filter cached songs…"
                  aria-label="Filter cached songs"
                  className="min-w-0 flex-1 bg-transparent type-callout text-primary placeholder:text-tertiary focus:outline-none"
                />
              </div>
              <div className="max-h-64 overflow-y-auto divide-y divide-divider/40">
                {trackList.map((t) => (
                  <div key={t.videoId} className="flex items-center gap-3 px-4 py-2.5">
                    <div className="min-w-0 flex-1">
                      <div className="truncate type-body-reduced text-primary">{t.title}</div>
                      <div className="truncate type-caption-1 text-secondary">
                        {t.artist} · {formatMb(t.sizeBytes)}
                      </div>
                    </div>
                    <button
                      type="button"
                      aria-label={`Remove ${t.title} from cache`}
                      className="grid size-7 place-items-center rounded-pill text-secondary hover:bg-quinary hover:text-destructive"
                      onClick={() => void removeOfflineTrack(t.videoId)}
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                ))}
              </div>
            </>
          )}
        </section>

        <h2 className="mt-2 px-1 type-title-3 text-secondary">Backup & Restore</h2>
        <section className={settingsUi.group}>
          <div className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <ShieldCheck size={18} />
            </span>
            <div className="min-w-0 flex-1">
              <div className={settingsUi.rowLabel}>JSON Backup</div>
              <div className="type-caption-1 text-secondary">
                Export or restore all BitChord preferences, EQ curves, scrobbling config, and listening history.
              </div>
            </div>
            <div className="flex flex-none items-center gap-2">
              <button
                type="button"
                disabled={busyBackup}
                className={settingsUi.secondaryButton}
                onClick={() => void handleExport()}
              >
                Export
              </button>
              <button
                type="button"
                disabled={busyBackup}
                className={settingsUi.primaryButton}
                onClick={() => fileInputRef.current?.click()}
              >
                <span className="inline-flex items-center gap-1.5">
                  <FileUp size={14} />
                  <span>Restore</span>
                </span>
              </button>
              <input
                ref={fileInputRef}
                type="file"
                accept="application/json,.json"
                className="hidden"
                onChange={(e) => void handleImportFile(e.target.files?.[0])}
              />
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
