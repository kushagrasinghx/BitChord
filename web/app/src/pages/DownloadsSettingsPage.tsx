import { Download } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { setDownloadSettings, useDownloadSettings, type DownloadQuality } from '@/playback/download';
import { Select } from '@/components/Select';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const QUALITIES = [
  { value: 'auto', label: 'Auto' },
  { value: 'high', label: 'High (YouTube)' },
  { value: 'lossless', label: 'Lossless (addons)' },
];

/** Downloads: offline quality and network. */
export default function DownloadsSettingsPage() {
  const quality = useDownloadSettings((s) => s.quality);
  const wifiOnly = useDownloadSettings((s) => s.wifiOnly);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Downloads" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Download size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Download Quality</span>
            <Select label="Download Quality" value={quality} options={QUALITIES} onChange={(value) => setDownloadSettings({ quality: value as DownloadQuality })} />
          </label>
          <Toggle
            label="Download over Wi-Fi only"
            detail="Avoid using mobile data for downloads."
            checked={wifiOnly}
            onChange={(on) => setDownloadSettings({ wifiOnly: on })}
          />
        </section>
      </div>
    </div>
  );
}
