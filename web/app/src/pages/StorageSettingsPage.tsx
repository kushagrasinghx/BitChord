import { HardDrive } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { settingsUi } from './settingsStyles';

/** Storage: cache and downloaded data. */
export default function StorageSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Storage" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Cache management isn’t available on the web yet.</span>
          </div>
        </section>
      </div>
    </div>
  );
}
