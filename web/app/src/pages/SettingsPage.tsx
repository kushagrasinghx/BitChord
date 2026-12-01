import {
  Archive,
  ChevronRight,
  Download,
  Globe,
  HardDrive,
  Library,
  ListMusic,
  Mic,
  Monitor,
  MoreHorizontal,
  Music,
  Palette,
  ShieldCheck,
  Users,
  Volume2,
} from 'lucide-react';
import { lazy, Suspense, useState, type ComponentType, type ReactNode } from 'react';
import { SiApplemusic, SiYoutubemusic } from 'react-icons/si';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { desktop } from '@/desktop';
import { useExtension } from '@/extension/useExtension';
import { useParty } from '@/party/useParty';

import { LyricSourcesAccess } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const LyricsSettings = lazy(() => import('@/shell/LyricsSettings').then((m) => ({ default: m.LyricsSettings })));

/** An integration's coloured glyph, as on the Extension page. */
export function Glyph({ Icon, color, ink }: { Icon: ComponentType<{ size?: number }>; color: string; ink?: string }) {
  return (
    <span className={settingsUi.integrationIcon} style={{ backgroundColor: color, ...(ink && { color: ink }) }}>
      <Icon size={15} />
    </span>
  );
}

/** A row that opens a page of its own. */
export function LinkRow({ to, icon, title, value }: { to: string; icon?: ReactNode; title: string; value?: string | null }) {
  return (
    <PrefetchLink to={to} className={`${icon ? settingsUi.integration : settingsUi.integrationPlain} ${settingsUi.linkRow}`}>
      {icon}
      <span className={settingsUi.integrationName}>{title}</span>
      <span className={settingsUi.value}>
        {value}
        <ChevronRight size={16} />
      </span>
    </PrefetchLink>
  );
}

/** A select row's leading glyph. */
function RowIcon({ children }: { children: ReactNode }) {
  return (
    <span className={settingsUi.rowIcon} aria-hidden="true">
      {children}
    </span>
  );
}

/**
 * Settings (SettingsSheet on the phone): the account and its integrations,
 * Listen Together, playback and lyrics, in the same grouped rows.
 */
export default function SettingsPage() {
  const extension = useExtension();
  const party = useParty();
  const [lyrics, setLyrics] = useState(false);
  const present = extension.state === 'present';

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/account"
            icon={<Glyph Icon={SiYoutubemusic} color="#ffffff" ink="#ff0033" />}
            title="Account & Integrations"
            value="YouTube Music, Spotify, Discord and more"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/listen-together"
            icon={<Glyph Icon={Users} color="#fa2d48" />}
            title="Listen Together"
            value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'}
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/audio-quality"
            icon={<Glyph Icon={Volume2} color="#34c759" />}
            title="Audio Quality"
            value="Streaming and Dolby Atmos"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/downloads"
            icon={<Glyph Icon={Download} color="#007aff" />}
            title="Downloads"
            value="Offline playback"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/playback"
            icon={<Glyph Icon={ListMusic} color="#ff9500" />}
            title="Playback"
            value="Autoplay, crossfade, Automix"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/content"
            icon={<Glyph Icon={Music} color="#af52de" />}
            title="Content Preference"
            value="Music-only playback"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/appearance"
            icon={<Glyph Icon={Palette} color="#ff2d55" />}
            title="Appearance"
            value="Theme and artwork"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/apple-music"
            icon={<Glyph Icon={SiApplemusic} color="#fa2d48" />}
            title="Apple Music"
            value="Artwork and animated covers"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/local-music"
            icon={<Glyph Icon={Library} color="#ff3b30" />}
            title="Local Music"
            value="Files on this device"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/storage"
            icon={<Glyph Icon={HardDrive} color="#8e8e93" />}
            title="Storage"
            value="Cache and data"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/backup-restore"
            icon={<Glyph Icon={Archive} color="#007aff" />}
            title="Backup and Restore"
            value="Export and import data"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/miscellaneous"
            icon={<Glyph Icon={MoreHorizontal} color="#8e8e93" />}
            title="Miscellaneous"
            value="Other options"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/language"
            icon={<Glyph Icon={Globe} color="#007aff" />}
            title="Language"
            value="App language"
          />
        </section>

        <section className={settingsUi.group}>
          <button
            className={`${settingsUi.integration} ${settingsUi.linkRow}`}
            onClick={() => setLyrics(true)}
          >
            <Glyph Icon={Mic} color="#636366" />
            <span className={settingsUi.integrationName}>Lyric Sources</span>
            <span className={settingsUi.value}>
              Order, sources, syllable timing
              <ChevronRight size={16} />
            </span>
          </button>
          {!config.desktop && (
            <div className={settingsUi.integration}>
              <Glyph Icon={ShieldCheck} color="#636366" />
              <span className={settingsUi.integrationName}>Lyric Sources Access</span>
              {present ? <LyricSourcesAccess /> : <span className={settingsUi.value}>Needs the extension</span>}
            </div>
          )}
        </section>

        {config.desktop && desktop && (
          <>
            <section className={settingsUi.group}>
              <LinkRow
                to="/settings/desktop"
                icon={<Glyph Icon={Monitor} color="#636366" />}
                title="Desktop"
                value="Window and tray behaviour"
              />
            </section>
          </>
        )}
      </div>
      {lyrics && (
        <Suspense fallback={null}>
          <LyricsSettings onClose={() => setLyrics(false)} />
        </Suspense>
      )}
    </div>
  );
}
