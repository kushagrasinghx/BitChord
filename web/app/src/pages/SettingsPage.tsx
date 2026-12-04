import { ChevronRight, Users } from 'lucide-react';
import { lazy, Suspense, useState, type ComponentType, type ReactNode } from 'react';
import { MdOutlineExtension } from 'react-icons/md';
import { SiApplemusic, SiDiscord, SiSpotify, SiYoutubemusic } from 'react-icons/si';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { useDiscord } from '@/extension/useDiscord';
import { useExtension } from '@/extension/useExtension';
import { useYtAuth } from '@/extension/useYtAuth';
import { useParty } from '@/party/useParty';
import { useHistorySettings } from '@/playback/historyReporting';
import { Select } from '@/components/Select';
import { AUTOMIX_BARS } from '@/playback/automix/choices';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';
import { useContentFilter } from '@/state/contentFilter';
import { useUi, type ThemePreset } from '@/state/ui';
import { AppleMusicIntegration, AppleMusicToggles, CanvasToggle, DiscordIntegration, LyricSourcesAccess, SpotifyIntegration, Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const THEMES: { id: ThemePreset; name: string; swatch: string }[] = [
  { id: 'frosted', name: 'Frosted Glass', swatch: 'linear-gradient(135deg, #48484a, #1c1c1e)' },
  { id: 'oled', name: 'Midnight OLED', swatch: 'linear-gradient(135deg, #27272a, #000000)' },
  { id: 'indigo', name: 'Deep Indigo', swatch: 'linear-gradient(135deg, #4338ca, #080c18)' },
  { id: 'emerald', name: 'Emerald Glow', swatch: 'linear-gradient(135deg, #059669, #040e0a)' },
  { id: 'amber', name: 'Sunset Amber', swatch: 'linear-gradient(135deg, #d97706, #0f0803)' },
];

const LyricsSettings = lazy(() => import('@/shell/LyricsSettings').then((m) => ({ default: m.LyricsSettings })));
const AudioDspPanel = lazy(() => import('@/shell/AudioDspPanel').then((m) => ({ default: m.AudioDspPanel })));

/** An integration's coloured glyph, as on the Extension page. */
function Glyph({ Icon, color, ink }: { Icon: ComponentType<{ size?: number }>; color: string; ink?: string }) {
  return (
    <span className={settingsUi.integrationIcon} style={{ backgroundColor: color, ...(ink && { color: ink }) }}>
      <Icon size={15} />
    </span>
  );
}

/** A row that opens a page of its own. */
function LinkRow({ to, icon, title, value }: { to: string; icon?: ReactNode; title: string; value?: string | null }) {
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
  const yt = useYtAuth();
  const discord = useDiscord();
  const party = useParty();
  const autoplay = usePlayer((s) => s.autoplay);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const showNerdStats = usePlayer((s) => s.showNerdStats);
  const waveformScrubber = usePlayer((s) => s.waveformScrubber);
  const playbackRate = usePlayer((s) => s.playbackRate);
  const autoUnpause = usePlayer((s) => s.autoUnpause);
  const dsp = usePlayer((s) => s.dsp);
  const shareHistory = useHistorySettings((s) => s.share);
  const setShareHistory = useHistorySettings((s) => s.setShare);
  const { setAutoplay, setCrossfade, setAutomix, setAutomixBars, setShowNerdStats, setWaveformScrubber, setPlaybackRate, setAutoUnpause, setDsp } = usePlayer.getState();
  const theme = useUi((s) => s.theme);
  const setTheme = useUi((s) => s.setTheme);
  const glassMorphism = useUi((s) => s.glassMorphism);
  const setGlassMorphism = useUi((s) => s.setGlassMorphism);
  const hideExplicit = useContentFilter((s) => s.hideExplicit);
  const hideAiGenerated = useContentFilter((s) => s.hideAiGenerated);
  const { setHideExplicit, setHideAiGenerated } = useContentFilter.getState();
  const [lyrics, setLyrics] = useState(false);
  const present = extension.state === 'present';
  const discordText =
    discord.state === 'ready' && discord.discord.connected
      ? discord.discord.enabled
        ? 'On'
        : 'Off'
      : discord.state === 'ready' && discord.discord.available
        ? 'Not connected'
        : null;

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Settings" />
      <div className={settingsUi.body}>
        <h2 className={settingsUi.sectionHeader}>Account & Integrations</h2>
        <section className={settingsUi.group}>
          <div className={settingsUi.integration}>
            <Glyph Icon={SiYoutubemusic} color="#ffffff" ink="#ff0033" />
            <span className={settingsUi.integrationName}>YouTube Music</span>
            <span className={settingsUi.value}>{youtubeText(yt)}</span>
          </div>
          <div className={settingsUi.integration}>
            <Glyph Icon={SiSpotify} color="#1ed760" />
            <span className={settingsUi.integrationName}>Spotify</span>
            {present ? <SpotifyIntegration /> : <span className={settingsUi.value}>Needs the extension</span>}
          </div>
          {present && discord.state === 'ready' && discord.discord.available && (
            <LinkRow to="/settings/discord" icon={<Glyph Icon={SiDiscord} color="#5865f2" />} title="Discord" value={discordText} />
          )}
          <LinkRow
            to="/extension"
            icon={<Glyph Icon={MdOutlineExtension} color="#636366" />}
            title="TuneIN Extension"
            value={present ? `v${extension.extension.info.version}` : 'Not installed'}
          />
        </section>
        <section className={`${settingsUi.group} mt-3 empty:hidden`}>
          <Toggle
            label="Share Listening Activity to YouTube"
            detail={
              present && !extension.extension.info.capabilities.includes('yt.stats')
                ? 'Update the TuneIN extension to share: this version can’t send plays to YouTube.'
                : 'Songs you play here go to your YouTube Music history and shape its recommendations.'
            }
            checked={shareHistory}
            onChange={setShareHistory}
          />
          <CanvasToggle />
        </section>

        <h2 className={settingsUi.sectionHeader}>Apple Music</h2>
        <section className={settingsUi.group}>
          <div className={settingsUi.integration}>
            <Glyph Icon={SiApplemusic} color="#fa2d48" />
            <span className={settingsUi.integrationName}>Extension Access</span>
            {present ? <AppleMusicIntegration /> : <span className={settingsUi.value}>Needs the extension</span>}
          </div>
          <AppleMusicToggles />
        </section>
        <p className={settingsUi.footer}>From Apple Music’s public pages. No Apple Music account or sign-in needed.</p>

        <h2 className={settingsUi.sectionHeader}>Listen Together</h2>
        <section className={settingsUi.group}>
          <LinkRow
            to="/settings/listen-together"
            icon={<Glyph Icon={Users} color="#fa2d48" />}
            title="Listen Together"
            value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'}
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Appearance & Themes</h2>
        <section className={settingsUi.group}>
          <div className="flex flex-col gap-3 p-4">
            <span className="type-body-emphasized text-primary">Theme Preset</span>
            <div className="grid grid-cols-5 gap-2.5 max-sm:grid-cols-2">
              {THEMES.map((t) => (
                <button
                  key={t.id}
                  onClick={() => setTheme(t.id)}
                  className={`group relative flex flex-col items-center gap-2 rounded-xl p-3 border transition-all ${
                    theme === t.id
                      ? 'border-key bg-white/10 ring-2 ring-key/40 shadow-md'
                      : 'border-white/10 bg-white/5 hover:bg-white/10'
                  }`}
                >
                  <span
                    className="size-7 rounded-full shadow-inner border border-white/20 transition-transform group-hover:scale-110"
                    style={{ background: t.swatch }}
                  />
                  <span className="type-caption-1 font-semibold text-primary truncate">{t.name}</span>
                </button>
              ))}
            </div>
          </div>
          <Toggle
            label="Glassmorphism Reflections"
            detail="Enhanced specular edge highlights, depth blur, and glass reflection gradients on navigation and player dock."
            checked={glassMorphism}
            onChange={setGlassMorphism}
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Playback</h2>
        <section className={settingsUi.group}>
          <Toggle
            label="AutoPlay"
            detail="When the queue ends, keep playing similar music."
            checked={autoplay}
            onChange={setAutoplay}
          />
          <label className={settingsUi.controlRow}>
            <span>Crossfade</span>
            <Select<number | 'automix'>
              label="Crossfade"
              value={automix ? 'automix' : crossfadeSec}
              options={[
                ...CROSSFADE_CHOICES.map((seconds) => ({ value: seconds, label: seconds === 0 ? 'Off' : `${seconds} seconds` })),
                { value: 'automix', label: 'Automix' },
              ]}
              onChange={(value) => (value === 'automix' ? setAutomix(true) : setCrossfade(value))}
            />
          </label>
          {automix && (
            <label className={settingsUi.controlRow}>
              <span>Blend Length</span>
              <Select
                label="Blend Length"
                value={automixBars}
                options={AUTOMIX_BARS.map((bars) => ({ value: bars, label: `Up to ${bars} bars` }))}
                onChange={setAutomixBars}
              />
            </label>
          )}
          <Toggle
            label="Waveform Progress Bar"
            detail="Discrete vertical audio waveform spectrum bars (mobile app style) instead of a plain line."
            checked={waveformScrubber}
            onChange={setWaveformScrubber}
          />
          <label className={settingsUi.controlRow}>
            <span>Playback Speed</span>
            <Select<number>
              label="Playback Speed"
              value={playbackRate}
              options={[
                { value: 0.25, label: '0.25x' },
                { value: 0.5, label: '0.5x' },
                { value: 0.75, label: '0.75x' },
                { value: 0.85, label: '0.85x' },
                { value: 1.0, label: '1.0x (Normal)' },
                { value: 1.15, label: '1.15x' },
                { value: 1.25, label: '1.25x' },
                { value: 1.5, label: '1.5x' },
                { value: 1.75, label: '1.75x' },
                { value: 2.0, label: '2.0x' },
                { value: 2.5, label: '2.5x' },
                { value: 3.0, label: '3.0x' },
              ]}
              onChange={setPlaybackRate}
            />
          </label>
          <Toggle
            label="Show Stats for Nerds"
            detail="Codec, bitrate and sample rate under the artist in the full-screen player, and what Automix is doing."
            checked={showNerdStats}
            onChange={setShowNerdStats}
          />
          <Toggle
            label="Auto-Unpause"
            detail="Automatically resume playback if the browser or OS pauses unexpectedly without your input."
            checked={autoUnpause}
            onChange={setAutoUnpause}
          />
          <Toggle
            label="Dynamic Range Compressor"
            detail="Levels out loud peaks and quiet passages for consistent listening volume."
            checked={dsp.compressorEnabled}
            onChange={(on) => setDsp({ compressorEnabled: on })}
          />
          <Toggle
            label="Parametric Equalizer & AutoEQ"
            detail="10-band graphic EQ with AutoEQ headphone profile (.txt) import."
            checked={dsp.eqEnabled}
            onChange={(on) => setDsp({ eqEnabled: on })}
          />
          {dsp.eqEnabled && (
            <Suspense fallback={null}>
              <AudioDspPanel />
            </Suspense>
          )}
        </section>
        {automix && (
          <p className={settingsUi.footer}>
            Automix finds each song’s tempo, key and phrases, then blends on the beat: the next song is time-stretched to match, and
            the bass swaps over halfway. Where it can, it loops a few instrumental bars of each song and ramps the tempo between
            them. Songs it can’t read in time play to the end and crossfade. Based on AutoMix by David Finnegan (AGPL-3.0).
          </p>
        )}

        <h2 className={settingsUi.sectionHeader}>Content &amp; Discovery</h2>
        <section className={settingsUi.group}>
          <Toggle
            label="Hide Explicit Tracks"
            detail="Filter out tracks marked explicit from AutoPlay and Smart Playlists."
            checked={hideExplicit}
            onChange={setHideExplicit}
          />
          <Toggle
            label="Hide AI-Generated Music"
            detail="Skip tracks tagged as AI covers or generated by AI music tools in AutoPlay."
            checked={hideAiGenerated}
            onChange={setHideAiGenerated}
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Lyrics</h2>
        <section className={settingsUi.group}>
          <button className={`${settingsUi.integrationPlain} ${settingsUi.linkRow}`} onClick={() => setLyrics(true)}>
            <span className={settingsUi.integrationName}>Lyric Sources</span>
            <span className={settingsUi.value}>
              Order, sources, syllable timing
              <ChevronRight size={16} />
            </span>
          </button>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>Lyric Sources Access</span>
            {present ? <LyricSourcesAccess /> : <span className={settingsUi.value}>Needs the extension</span>}
          </div>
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
