import {
  Archive,
  ChevronRight,
  Download,
  Gauge,
  Globe,
  HardDrive,
  Library,
  ListMusic,
  Mic,
  Monitor,
  MoreHorizontal,
  Music,
  Palette,
  PlayCircle,
  ShieldCheck,
  User,
  Users,
  Video,
  Volume2,
} from 'lucide-react';
import { lazy, Suspense, useState, type ComponentType, type ReactNode } from 'react';
import { SiApplemusic, SiYoutubemusic } from 'react-icons/si';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { desktop } from '@/desktop';

import { useParty } from '@/party/useParty';


import { settingsUi } from './settingsStyles';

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
  const party = useParty();

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/account"
            icon={<User size={20} />}
            title="Account & Integrations"
            value="YouTube Music, Spotify, Discord and more"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/listen-together"
            icon={<Users size={20} />}
            title="Listen Together"
            value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'}
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/audio-quality"
            icon={<Volume2 size={20} />}
            title="Audio Quality"
            value="Streaming and Dolby Atmos"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/downloads"
            icon={<Download size={20} />}
            title="Downloads"
            value="Offline playback"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/playback"
            icon={<PlayCircle size={20} />}
            title="Playback"
            value="Autoplay, crossfade, Automix"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/content"
            icon={<Video size={20} />}
            title="Content Preference"
            value="Music-only playback"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/appearance"
            icon={<Palette size={20} />}
            title="Appearance"
            value="Theme and artwork"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/performance"
            icon={<Gauge size={20} />}
            title="Performance"
            value="Frame rate and battery"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/local-music"
            icon={<Music size={20} />}
            title="Local Music"
            value="Files on this device"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/storage"
            icon={<HardDrive size={20} />}
            title="Storage"
            value="Cache and data"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/backup-restore"
            icon={<Archive size={20} />}
            title="Backup and Restore"
            value="Export and import data"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/miscellaneous"
            icon={<MoreHorizontal size={20} />}
            title="Miscellaneous"
            value="Other options"
          />
        </section>

        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/language"
            icon={<Globe size={20} />}
            title="Language"
            value="App language"
          />
        </section>

        {config.desktop && desktop && (
          <>
            <section className={settingsUi.group}>
              <LinkRow
                to="/settings/desktop"
                icon={<Monitor size={20} />}
                title="Desktop"
                value="Window and tray behaviour"
              />
            </section>
          </>
        )}
      </div>
    </div>
  );
}
