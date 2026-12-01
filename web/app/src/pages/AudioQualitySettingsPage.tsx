import { Smartphone, Wifi } from 'lucide-react';
import { useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const QUALITIES = [
  { value: 'low', label: 'Low' },
  { value: 'medium', label: 'Medium' },
  { value: 'high', label: 'High' },
  { value: 'lossless', label: 'Lossless' },
];

/** Audio quality: sources, streaming ceilings and Dolby Atmos. */
export default function AudioQualitySettingsPage() {
  const [wifiQuality, setWifiQuality] = useState('auto');
  const [cellularQuality, setCellularQuality] = useState('auto');
  const [directSource, setDirectSource] = useState(true);
  const [atmos, setAtmos] = useState(false);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Audio Quality" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Sources</span>
            <span className={settingsUi.value}>Addons and streams</span>
          </div>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowLabel}>Direct source stream</span>
            <input type="checkbox" className={settingsUi.switch} checked={directSource} onChange={(e) => setDirectSource(e.currentTarget.checked)} />
          </label>
        </section>
        <section className={`${settingsUi.group} mt-3`}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Wifi size={18} />
            </span>
            <span className={settingsUi.rowLabel}>On Wi-Fi</span>
            <Select label="On Wi-Fi" value={wifiQuality} options={QUALITIES} onChange={setWifiQuality} />
          </label>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Smartphone size={18} />
            </span>
            <span className={settingsUi.rowLabel}>On mobile data</span>
            <Select label="On mobile data" value={cellularQuality} options={QUALITIES} onChange={setCellularQuality} />
          </label>
          <Toggle
            label="Dolby Atmos"
            detail="Play Dolby Atmos mixes where available."
            checked={atmos}
            onChange={setAtmos}
          />
        </section>
      </div>
    </div>
  );
}
