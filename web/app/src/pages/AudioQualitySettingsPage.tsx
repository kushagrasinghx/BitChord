import { Volume2 } from 'lucide-react';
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

/** Audio quality: streaming ceilings and Dolby Atmos. */
export default function AudioQualitySettingsPage() {
  const [quality, setQuality] = useState('auto');
  const [atmos, setAtmos] = useState(false);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Audio Quality" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Volume2 size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Audio Quality</span>
            <Select label="Audio Quality" value={quality} options={QUALITIES} onChange={setQuality} />
          </label>
          <Toggle
            label="Dolby Atmos"
            detail="Play Dolby Atmos mixes where available."
            checked={atmos}
            onChange={setAtmos}
          />
        </section>
        <p className={settingsUi.footer}>Streaming quality depends on the source and your connection.</p>
      </div>
    </div>
  );
}
