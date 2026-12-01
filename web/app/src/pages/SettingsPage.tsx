import { lazy, useState, type ComponentType, type ReactNode } from 'react';
import {
  Archive,
  ChevronRight,
  Download,
  Gauge,
  Globe,
  HardDrive,
  MoreHorizontal,
  Music,
  Palette,
  PlayCircle,
  User,
  Users,
  Video,
  Volume2,
} from 'lucide-react';
import { SiApplemusic, SiYoutubemusic } from 'react-icons/si';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { desktop } from '@/desktop';
import { useParty } from '@/party/useParty';
import { settingsUi } from './settingsStyles';

const LyricsSettings = lazy(() => import('@/shell/LyricsSettings').then((m) => ({ default: m.LyricsSettings })));

export function Glyph({ Icon, color, ink }: { Icon: ComponentType<{ size?: number }>; color: string; ink?: string }) {
  return (
    <span className={settingsUi.integrationIcon} style={{ backgroundColor: color, ...(ink && { color: ink }) }}>
      <Icon size={15} />
    </span>
  );
}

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

/** A grouped card of navigation rows. */
function Card({ children }: { children: ReactNode }) {
  return <section className={settingsUi.group}>{children}</section>;
}

/** Main settings page, mirroring the Android SettingsSheet layout. */
export default function SettingsPage() {
  const party = useParty();
  const [query, setQuery] = useState('');
  const q = query.trim().toLowerCase();
  const match = (title: string) => !q || title.toLowerCase().includes(q);

  const [directSource, setDirectSource] = useState(true);
  const [wifiQuality, setWifiQuality] = useState('Auto');
  const [cellularQuality, setCellularQuality] = useState('Auto');
  const [atmos, setAtmos] = useState(false);

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Settings" />
      <div className={settingsUi.body}>
        <input
          className={settingsUi.input}
          style={{ width: '100%', marginBottom: 12 }}
          placeholder="Search settings"
          value={query}
          onChange={(e) => setQuery(e.currentTarget.value)}
          aria-label="Search settings"
        />

        {/* Account & Integrations */}
        {(match('Account & Integrations') || match('Listen Together')) && (
          <Card>
            {match('Account & Integrations') && (
              <LinkRow to="/settings/account" icon={<User size={20} />} title="Account & Integrations" value="YouTube Music, Spotify, Discord and more" />
            )}
            {match('Listen Together') && (
              <LinkRow to="/settings/listen-together" icon={<Users size={20} />} title="Listen Together" value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'} />
            )}
          </Card>
        )}

        {/* Audio Quality section */}
        {(match('Audio Quality') || match('Sources') || match('Direct Source Stream') || match('On Wi-Fi') || match('On mobile data') || match('Dolby Atmos')) && (
          <>
            <h2 className={settingsUi.sectionHeader}>Audio Quality</h2>
            <Card>
              {match('Sources') && (
                <LinkRow to="/settings/audio-quality" icon={<Volume2 size={20} />} title="Sources" value="Addons and streams" />
              )}
              {match('Direct Source Stream') && (
                <label className={settingsUi.controlRow}>
                  <span className={settingsUi.rowLabel}>Direct Source Stream</span>
                  <input type="checkbox" className={settingsUi.switch} checked={directSource} onChange={(e) => setDirectSource(e.currentTarget.checked)} />
                </label>
              )}
              {match('On Wi-Fi') && (
                <label className={settingsUi.controlRow}>
                  <span className={settingsUi.rowIcon} aria-hidden="true"><Volume2 size={18} /></span>
                  <span className={settingsUi.rowLabel}>On Wi-Fi</span>
                  <select className={settingsUi.input} value={wifiQuality} onChange={(e) => setWifiQuality(e.currentTarget.value)}>
                    <option>Auto</option>
                    <option>High</option>
                    <option>Lossless</option>
                  </select>
                </label>
              )}
              {match('On mobile data') && (
                <label className={settingsUi.controlRow}>
                  <span className={settingsUi.rowIcon} aria-hidden="true"><Volume2 size={18} /></span>
                  <span className={settingsUi.rowLabel}>On mobile data</span>
                  <select className={settingsUi.input} value={cellularQuality} onChange={(e) => setCellularQuality(e.currentTarget.value)}>
                    <option>Auto</option>
                    <option>High</option>
                    <option>Lossless</option>
                  </select>
                </label>
              )}
              {match('Dolby Atmos') && (
                <label className={settingsUi.controlRow}>
                  <span className={settingsUi.rowLabel}>Dolby Atmos</span>
                  <input type="checkbox" className={settingsUi.switch} checked={atmos} onChange={(e) => setAtmos(e.currentTarget.checked)} />
                </label>
              )}
            </Card>
          </>
        )}

        {/* Downloads & Playback */}
        {(match('Downloads') || match('Playback')) && (
          <Card>
            {match('Downloads') && (
              <LinkRow to="/settings/downloads" icon={<Download size={20} />} title="Downloads" value="Offline playback" />
            )}
            {match('Playback') && (
              <LinkRow to="/settings/playback" icon={<PlayCircle size={20} />} title="Playback" value="Autoplay, crossfade, Automix" />
            )}
          </Card>
        )}

        {/* Preferences */}
        {(match('Content Preference') || match('Appearance') || match('Performance')) && (
          <Card>
            {match('Content Preference') && (
              <LinkRow to="/settings/content" icon={<Video size={20} />} title="Content Preference" value="Music-only playback" />
            )}
            {match('Appearance') && (
              <LinkRow to="/settings/appearance" icon={<Palette size={20} />} title="Appearance" value="Theme and artwork" />
            )}
            {match('Performance') && (
              <LinkRow to="/settings/performance" icon={<Gauge size={20} />} title="Performance" value="Frame rate and battery" />
            )}
          </Card>
        )}

        {/* Local & General */}
        {(match('Local Music') || match('Storage') || match('Backup and Restore') || match('Miscellaneous') || match('Language')) && (
          <Card>
            {match('Local Music') && (
              <LinkRow to="/settings/local-music" icon={<Music size={20} />} title="Local Music" value="Files on this device" />
            )}
            {match('Storage') && (
              <LinkRow to="/settings/storage" icon={<HardDrive size={20} />} title="Storage" value="Cache and data" />
            )}
            {match('Backup and Restore') && (
              <LinkRow to="/settings/backup-restore" icon={<Archive size={20} />} title="Backup and Restore" value="Export and import data" />
            )}
            {match('Miscellaneous') && (
              <LinkRow to="/settings/miscellaneous" icon={<MoreHorizontal size={20} />} title="Miscellaneous" value="Other options" />
            )}
            {match('Language') && (
              <LinkRow to="/settings/language" icon={<Globe size={20} />} title="Language" value="App language" />
            )}
          </Card>
        )}

        {/* Wear OS */}
        {match('BitChord for Wear OS') && (
          <Card>
            <div className={settingsUi.integration}>
              <span className={settingsUi.integrationName}>BitChord for Wear OS</span>
              <span className={settingsUi.value}>Not connected</span>
            </div>
          </Card>
        )}

        {/* Footer */}
        <p className={settingsUi.footer} style={{ marginTop: 16 }}>
          BitChord v1.10.0
        </p>
        <p className={settingsUi.footer}>
          <a className={settingsUi.inlineLink} href="https://bitchord.in" target="_blank" rel="noreferrer">Website</a>
          {' · '}
          <a className={settingsUi.inlineLink} href="https://github.com/kushagrasinghx/BitChord" target="_blank" rel="noreferrer">GitHub</a>
        </p>
      </div>
    </div>
  );
}
