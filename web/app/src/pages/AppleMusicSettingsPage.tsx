import { SiApplemusic } from 'react-icons/si';
import { PageHeader } from '@/components/PageHeader';
import { config } from '@/config';
import { useExtension } from '@/extension/useExtension';
import { AppleMusicIntegration, AppleMusicToggles } from './IntegrationSettings';
import { Glyph } from './SettingsPage';
import { settingsUi } from './settingsStyles';

/** Apple Music integration settings. */
export default function AppleMusicSettingsPage() {
  const extension = useExtension();
  const present = extension.state === 'present';

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Apple Music" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          {!config.desktop && (
            <div className={settingsUi.integration}>
              <Glyph Icon={SiApplemusic} color="#fa2d48" />
              <span className={settingsUi.integrationName}>Extension Access</span>
              {present ? <AppleMusicIntegration /> : <span className={settingsUi.value}>Needs the extension</span>}
            </div>
          )}
          <AppleMusicToggles />
        </section>
        <p className={settingsUi.footer}>From Apple Music’s public pages. No Apple Music account or sign-in needed.</p>
      </div>
    </div>
  );
}
