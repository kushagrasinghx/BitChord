import { lazy, Suspense, useState } from 'react';
import { ChevronRight, Palette } from 'lucide-react';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { useExtension } from '@/extension/useExtension';
import { AppleMusicToggles } from './IntegrationSettings';
import { LyricSourcesAccess } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';
import { useUi, type ThemePreference } from '@/state/ui';

const LyricsSettings = lazy(() => import('@/shell/LyricsSettings').then((m) => ({ default: m.LyricsSettings })));

/** Appearance: theme, artwork and lyric sources. */
export default function AppearanceSettingsPage() {
  const extension = useExtension();
  const present = extension.state === 'present';
  const [lyrics, setLyrics] = useState(false);
  const theme = useUi((s) => s.theme);
  const setTheme = useUi((s) => s.setTheme);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Appearance" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true"><Palette size={18} /></span>
            <span className={settingsUi.rowLabel}>Theme</span>
            <Select<ThemePreference>
              label="Theme"
              value={theme}
              options={[
                { value: 'system', label: 'System' },
                { value: 'light', label: 'Light' },
                { value: 'dark', label: 'Dark' },
              ]}
              onChange={setTheme}
            />
          </label>
        </section>
        <section className={`${settingsUi.group} mt-3`}>
          <div className={settingsUi.integration}>
            <span className={settingsUi.integrationName}>Apple Music</span>
          </div>
          <AppleMusicToggles />
        </section>
        {!config.desktop && (
          <section className={`${settingsUi.group} mt-3`}>
            <div className={settingsUi.integration}>
              <span className={settingsUi.integrationName}>Lyric Sources Access</span>
              {present ? <LyricSourcesAccess /> : <span className={settingsUi.value}>Needs the extension</span>}
            </div>
          </section>
        )}
        <section className={`${settingsUi.group} mt-3`}>
          <button
            className={`${settingsUi.integration} ${settingsUi.linkRow}`}
            onClick={() => setLyrics(true)}
          >
            <span className={settingsUi.integrationName}>Lyric Sources</span>
            <span className={settingsUi.value}>
              Order, sources, syllable timing
              <ChevronRight size={16} />
            </span>
          </button>
        </section>
      </div>
      {lyrics && (
        <Suspense fallback={null}>
          <LyricsSettings onClose={() => setLyrics(false)} />
        </Suspense>
      )}
    </div>
  );
}
