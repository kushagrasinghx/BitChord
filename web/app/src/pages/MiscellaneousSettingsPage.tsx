import { MoreHorizontal } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { settingsUi } from './settingsStyles';

/** Miscellaneous settings. */
export default function MiscellaneousSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Miscellaneous" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>No additional options yet.</span>
          </div>
        </section>
      </div>
    </div>
  );
}
