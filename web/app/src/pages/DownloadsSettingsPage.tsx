import { Download } from 'lucide-react';
import { useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const QUALITIES = [
  { value: 'auto', label: 'Auto' },
  { value: 'high', label: 'High' },
  { value: 'lossless', label: 'Lossless' },
];

/** Downloads: offline quality and network. */
export default function DownloadsSettingsPage() {
  const [quality, setQuality] = useState('auto');
  const [wifiOnly, setWifiOnly] = useState(true);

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
            <Select label="Download Quality" value={quality} options={QUALITIES} onChange={setQuality} />
          </label>
          <Toggle
            label="Download over Wi-Fi only"
            detail="Avoid using mobile data for downloads."
            checked={wifiOnly}
            onChange={setWifiOnly}
          />
        </section>
      </div>
    </div>
  );
}
