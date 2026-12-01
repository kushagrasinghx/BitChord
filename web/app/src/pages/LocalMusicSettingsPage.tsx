import { Library } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { settingsUi } from './settingsStyles';

/** Local music: files stored on this device. */
export default function LocalMusicSettingsPage() {
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Local Music" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Local music playback isn’t available on the web yet.</span>
          </div>
        </section>
      </div>
    </div>
  );
}
