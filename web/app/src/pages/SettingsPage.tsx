import {
  AudioLines,
  AudioWaveform,
  ChevronRight,
  Gauge,
  ListMusic,
  Mic,
  Monitor,
  Music,
  ShieldCheck,
  Users,
} from 'lucide-react';
import { lazy, Suspense, useState, type ComponentType, type ReactNode } from 'react';
import { SiApplemusic, SiYoutubemusic } from 'react-icons/si';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { desktop, useDesktopSettings, useSetDesktopSettings } from '@/desktop';
import { useDiscord } from '@/extension/useDiscord';
import { useExtension } from '@/extension/useExtension';
import { useYtAuth } from '@/extension/useYtAuth';
import { useParty } from '@/party/useParty';
import { Select } from '@/components/Select';
import { AUTOMIX_BARS } from '@/playback/automix/choices';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';
import { AppleMusicIntegration, AppleMusicToggles, CanvasToggle, DiscordIntegration, LyricSourcesAccess, SpotifyIntegration, Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** The desktop app's window behaviour (web/desktop). */
function DesktopSection() {
  const settings = useDesktopSettings();
  const set = useSetDesktopSettings();
  const mac = desktop?.platform === 'darwin';
  return (
    <>
      <h2 className={settingsUi.sectionHeader}>Desktop</h2>
      <section className={settingsUi.group}>
        <Toggle
          label={mac ? 'Keep in Menu Bar When Closed' : 'Keep in System Tray When Closed'}
          detail={
            mac
              ? 'Closing the window keeps the music playing. Quit from the menu bar icon or with ⌘Q.'
              : 'Closing the window keeps the music playing. Quit from the tray icon.'
          }
          icon={<Monitor size={18} />}
          checked={settings.data?.closeToTray ?? true}
          onChange={(on) => set.mutate({ closeToTray: on })}
        />
      </section>
    </>
  );
}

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

function youtubeText(auth: ReturnType<typeof useYtAuth>): string {
  if (auth.state === 'checking') return 'Checking…';
  if (auth.state === 'unavailable') return 'Needs the extension';
  const { browserSignedIn, connected, active } = auth.auth;
  if (!browserSignedIn) return 'Not signed in';
  if (!connected) return 'Disconnected';
  return active ? active.name : 'Signed in';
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
        <h2 className={settingsUi.sectionHeader}>Account Management</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/account"
            icon={<Glyph Icon={SiYoutubemusic} color="#ffffff" ink="#ff0033" />}
            title="Account Management"
            value="YouTube Music, Spotify, Discord and more"
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Listen Together</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/listen-together"
            icon={<Glyph Icon={Users} color="#fa2d48" />}
            title="Listen Together"
            value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'}
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Playback</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/playback"
            icon={<Glyph Icon={ListMusic} color="#636366" />}
            title="Playback"
            value="Autoplay, crossfade, Automix"
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Content Preference</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/content"
            icon={<Glyph Icon={Music} color="#636366" />}
            title="Content Preference"
            value="Music-only playback"
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Apple Music</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/apple-music"
            icon={<Glyph Icon={SiApplemusic} color="#fa2d48" />}
            title="Apple Music"
            value="Artwork and animated covers"
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Lyrics</h2>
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
            <h2 className={settingsUi.sectionHeader}>Desktop</h2>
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
