import { Palette } from 'lucide-react';
import { useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { settingsUi } from './settingsStyles';

const THEMES = [
  { value: 'system', label: 'System' },
  { value: 'light', label: 'Light' },
  { value: 'dark', label: 'Dark' },
];

/** Appearance: theme and artwork. */
export default function AppearanceSettingsPage() {
  const [theme, setTheme] = useState('system');

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Appearance" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Palette size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Theme</span>
            <Select label="Theme" value={theme} options={THEMES} onChange={setTheme} />
          </label>
        </section>
        <p className={settingsUi.footer}>Follows your system appearance by default.</p>
      </div>
    </div>
  );
}
