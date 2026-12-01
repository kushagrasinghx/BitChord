import { Globe } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { settingsUi } from './settingsStyles';

const LANGUAGES = [{ value: 'en', label: 'English' }];

/** App language. */
export default function LanguageSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Language" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Globe size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Language</span>
            <Select label="Language" value="en" options={LANGUAGES} onChange={() => {}} />
          </label>
        </section>
      </div>
    </div>
  );
}
