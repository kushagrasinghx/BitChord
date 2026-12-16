import { Download, Quote, Sparkles } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { setDownloadSettings, useDownloadSettings, type DownloadQuality } from '@/playback/download';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const QUALITIES: { value: DownloadQuality; label: string }[] = [
  { value: 'auto', label: 'Auto' },
  { value: 'lossless', label: 'Lossless (addons)' },
  { value: 'high', label: 'High (YouTube)' },
  { value: 'standard', label: 'Standard (~128 kbps)' },
];

const QUALITY_DETAILS: Record<DownloadQuality, string> = {
  auto: 'Uses a download-capable addon when available, or falls back to YouTube M4A.',
  lossless: 'Requests lossless FLAC/ALAC from addons first, falling back to YouTube M4A.',
  high: 'Saves YouTube’s highest-bitrate M4A audio without asking addons.',
  standard: 'Saves smaller ~128 kbps YouTube M4A files without asking addons.',
};

/** Downloads: quality tier plus lyrics and animated artwork sidecar preferences. */
export default function DownloadsSettingsPage() {
  const quality = useDownloadSettings((s) => s.quality);
  const downloadLyrics = useDownloadSettings((s) => s.downloadLyrics);
  const downloadAnimatedArt = useDownloadSettings((s) => s.downloadAnimatedArt);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Downloads" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Download size={18} />
            </span>
            <span className={settingsUi.rowText}>
              <span>Download Quality</span>
              <span className={settingsUi.rowDetail}>{QUALITY_DETAILS[quality]}</span>
            </span>
            <Select
              label="Download Quality"
              value={quality}
              options={QUALITIES}
              onChange={(value) => setDownloadSettings({ quality: value as DownloadQuality })}
            />
          </label>
          <Toggle
            label="Download Lyrics with Songs"
            detail="Save synced lyrics alongside downloaded songs in BitChord/lyrics and embed lyrics tags."
            icon={<Quote size={18} />}
            checked={downloadLyrics}
            onChange={(on) => setDownloadSettings({ downloadLyrics: on })}
          />
          <Toggle
            label="Download animated song art"
            detail="Save Apple Music or Spotify motion artwork alongside downloaded songs in BitChord/thumbnails."
            icon={<Sparkles size={18} />}
            checked={downloadAnimatedArt}
            onChange={(on) => setDownloadSettings({ downloadAnimatedArt: on })}
          />
        </section>
      </div>
    </div>
  );
}
