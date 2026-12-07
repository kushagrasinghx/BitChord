import { AudioLines, AudioWaveform, Gauge, ListMusic, MonitorSmartphone } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';
import { AUTOMIX_BARS } from '@/playback/automix/choices';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { Select } from '@/components/Select';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** Playback settings: autoplay, crossfade, automix, nerd stats. */
export default function PlaybackSettingsPage() {
  const autoplay = usePlayer((s) => s.autoplay);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const showNerdStats = usePlayer((s) => s.showNerdStats);
  const syncSong = usePlayer((s) => s.syncSong);
  const { setAutoplay, setCrossfade, setAutomixBars, setShowNerdStats, setSyncSong } = usePlayer.getState();
  const automixWarning = useTurnOnAutomix();

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Playback" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label="AutoPlay"
            detail="When the queue ends, keep playing similar music."
            icon={<ListMusic size={18} />}
            checked={autoplay}
            onChange={setAutoplay}
          />
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <AudioLines size={18} />
            </span>
            <span className={settingsUi.rowLabel}>Crossfade</span>
            <Select<number | 'automix'>
              label="Crossfade"
              value={automix ? 'automix' : crossfadeSec}
              options={[
                ...CROSSFADE_CHOICES.map((seconds) => ({ value: seconds, label: seconds === 0 ? 'Off' : `${seconds} seconds` })),
                { value: 'automix', label: 'Automix' },
              ]}
              onChange={(value) => (value === 'automix' ? automixWarning.turnOn() : setCrossfade(value))}
            />
          </label>
          {automixWarning.dialog}
          {automix && (
            <label className={settingsUi.controlRow}>
              <span className={settingsUi.rowIcon} aria-hidden="true">
                <AudioWaveform size={18} />
              </span>
              <span className={settingsUi.rowLabel}>Blend Length</span>
              <Select
                label="Blend Length"
                value={automixBars}
                options={AUTOMIX_BARS.map((bars) => ({ value: bars, label: `Up to ${bars} bars` }))}
                onChange={setAutomixBars}
              />
            </label>
          )}
          <Toggle
            label="Show Stats for Nerds"
            detail="Codec, bitrate and sample rate under the artist in the full-screen player, and what Automix is doing."
            icon={<Gauge size={18} />}
            checked={showNerdStats}
            onChange={setShowNerdStats}
          />
          <Toggle
            label="Sync Song"
            detail="Sync your song across Desktop and Mobile Application logged in with same Account"
            icon={<MonitorSmartphone size={18} />}
            checked={syncSong}
            onChange={setSyncSong}
          />
        </section>
        {automix && (
          <p className={settingsUi.footer}>
            Automix finds each song’s tempo, key and phrases, then blends on the beat: the next song is time-stretched to match, and
            the bass swaps over halfway. Where it can, it loops a few instrumental bars of each song and ramps the tempo between
            them. Songs it can’t read in time play to the end and crossfade. Based on AutoMix by David Finnegan (AGPL-3.0).
          </p>
        )}
      </div>
    </div>
  );
}
