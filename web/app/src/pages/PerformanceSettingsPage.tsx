import { Gauge } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { settingsUi } from './settingsStyles';

/** Performance: frame rate and battery. */
export default function PerformanceSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Performance" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Performance options aren’t available on the web yet.</span>
          </div>
        </section>
      </div>
    </div>
  );
}
