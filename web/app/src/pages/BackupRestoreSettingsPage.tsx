import { Archive } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { settingsUi } from './settingsStyles';

/** Backup and restore: export and import listening data. */
export default function BackupRestoreSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Backup and Restore" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Backup and restore isn’t available on the web yet.</span>
          </div>
        </section>
      </div>
    </div>
  );
}
