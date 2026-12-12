import { useEffect, useState } from 'react';
import { AudioLines, AudioWaveform, CloudRain, Disc3, FastForward, Gauge, Globe, Headphones, ListMusic, Lock, Moon, Sliders, Speaker, Timer, Volume2, Zap } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { useExtension } from '@/extension/useExtension';
import { CROSSFADE_CHOICES, PLAYBACK_SPEED_CHOICES, pauseForSleep, usePlayer } from '@/state/player';
import { AUTOMIX_BLEND_OPTIONS } from '@/playback/automix/choices';
import type { AutomixOutroMode } from '@/playback/automix/analysis/outroClassifier';
import { AMBIENCE_SOUNDS, formatFocusCountdown, POMODORO_PRESETS, useFocusAmbience, type AmbienceSoundId } from '@/playback/ambience';
import { EQ_BAND_FREQUENCIES, EQ_PRESETS, type EqPresetId } from '@/playback/dsp/audioDsp';
import { isInvidiousFallbackEnabled, setInvidiousFallbackEnabled } from '@/playback/youtube/resolver';
import { toast } from '@/state/toast';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { Select } from '@/components/Select';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

function formatBandHz(hz: number): string {
  return hz >= 1000 ? `${hz / 1000}k` : `${hz}`;
}

/** Playback settings: autoplay, crossfade, automix, speed, skip silence, output device, DSP/EQ, nerd stats. */
export default function PlaybackSettingsPage() {
  const autoplay = usePlayer((s) => s.autoplay);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const automixOutroMode = usePlayer((s) => s.automixOutroMode);
  const loudnessNormalization = usePlayer((s) => s.loudnessNormalization);
  const replayGainMode = usePlayer((s) => s.replayGainMode);
  const showNerdStats = usePlayer((s) => s.showNerdStats);
  const eqEnabled = usePlayer((s) => s.eqEnabled);
  const eqPreset = usePlayer((s) => s.eqPreset);
  const eqBands = usePlayer((s) => s.eqBands);
  const crossfeed = usePlayer((s) => s.crossfeed);
  const spatialStage = usePlayer((s) => s.spatialStage);
  const nightMode = usePlayer((s) => s.nightMode);
  const playbackSpeed = usePlayer((s) => s.playbackSpeed);
  const skipSilence = usePlayer((s) => s.skipSilence);
  const outputDeviceId = usePlayer((s) => s.outputDeviceId);
  const bitPerfectMode = usePlayer((s) => s.bitPerfectMode);
  const autoSampleRateSwitch = usePlayer((s) => s.autoSampleRateSwitch);
  const exclusiveAudioMode = usePlayer((s) => s.exclusiveAudioMode);
  const {
    setAutoplay,
    setCrossfade,
    setAutomixBars,
    setAutomixOutroMode,
    setLoudnessNormalization,
    setReplayGainMode,
    setShowNerdStats,
    setEqEnabled,
    setEqPreset,
    setEqBand,
    setCrossfeed,
    setSpatialStage,
    setNightMode,
    setPlaybackSpeed,
    setSkipSilence,
    setOutputDeviceId,
    setBitPerfectMode,
    setAutoSampleRateSwitch,
    setExclusiveAudioMode,
  } = usePlayer.getState();
  const ext = useExtension();
  const hasAudioHardware = ext.state === 'present' && ext.extension.info.capabilities.includes('audio');
  const automixWarning = useTurnOnAutomix();
  const [invidiousFallback, setInvidiousFallback] = useState(() => isInvidiousFallbackEnabled());

  const ambienceSound = useFocusAmbience((s) => s.sound);
  const ambienceVolume = useFocusAmbience((s) => s.volume);
  const pomodoroMinutes = useFocusAmbience((s) => s.pomodoroMinutes);
  const pomodoroEndsAt = useFocusAmbience((s) => s.pomodoroEndsAt);
  const pauseMusicOnFinish = useFocusAmbience((s) => s.pauseMusicOnFinish);
  const { setSound: setAmbienceSound, setVolume: setAmbienceVolume, setPomodoroMinutes, setPauseMusicOnFinish, startPomodoro, stopPomodoro } = useFocusAmbience.getState();
  const [focusNow, setFocusNow] = useState(() => Date.now());
  useEffect(() => {
    if (pomodoroEndsAt === null) return;
    const id = setInterval(() => setFocusNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [pomodoroEndsAt]);

  const [outputDevices, setOutputDevices] = useState<Array<{ value: string; label: string }>>([
    { value: 'default', label: 'System Default' },
  ]);

  useEffect(() => {
    if (typeof navigator === 'undefined' || !navigator.mediaDevices?.enumerateDevices) return;
    let cancelled = false;
    const refreshDevices = async () => {
      try {
        const list = await navigator.mediaDevices.enumerateDevices();
        if (cancelled) return;
        const outputs = list.filter((d) => d.kind === 'audiooutput');
        const options: Array<{ value: string; label: string }> = [{ value: 'default', label: 'System Default' }];
        const seen = new Set<string>(['default']);
        outputs.forEach((d, idx) => {
          if (!d.deviceId || seen.has(d.deviceId)) return;
          seen.add(d.deviceId);
          const clean = d.label.replace(/^Default\s*-\s*/i, '').trim() || `Output Device ${idx + 1}`;
          options.push({ value: d.deviceId, label: clean });
        });
        setOutputDevices(options);
      } catch {
        // Permission or unsupported browser: keep System Default.
      }
    };
    void refreshDevices();
    navigator.mediaDevices.addEventListener?.('devicechange', refreshDevices);
    return () => {
      cancelled = true;
      navigator.mediaDevices.removeEventListener?.('devicechange', refreshDevices);
    };
  }, []);

  const presetOptions: Array<{ value: EqPresetId; label: string }> = [
    ...EQ_PRESETS.map((p) => ({ value: p.id, label: p.label })),
    ...(eqPreset === 'custom' ? [{ value: 'custom' as const, label: 'Custom' }] : []),
  ];
  const activePresetDesc = EQ_PRESETS.find((p) => p.id === eqPreset)?.description ?? 'Custom 10-band EQ curve';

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
          <Toggle
            label="Loudness Leveling"
            detail="Keeps volume steady across tracks while preserving album dynamics."
            icon={<Volume2 size={18} />}
            checked={loudnessNormalization}
            onChange={setLoudnessNormalization}
          />
          {loudnessNormalization && (
            <label className={settingsUi.controlRow}>
              <span className={settingsUi.rowIcon} aria-hidden="true">
                <Disc3 size={18} />
              </span>
              <span className="min-w-0 flex-1 flex flex-col">
                <span className="type-title-3 text-primary">ReplayGain Mode</span>
                <span className="type-footnote text-secondary">
                  Album preserves mastering dynamics within albums; Track levels every song equally.
                </span>
              </span>
              <Select<'track' | 'album'>
                label="ReplayGain Mode"
                value={replayGainMode}
                options={[
                  { value: 'album', label: 'Album' },
                  { value: 'track', label: 'Track' },
                ]}
                onChange={setReplayGainMode}
              />
            </label>
          )}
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
            <>
              <label className={settingsUi.controlRow}>
                <span className={settingsUi.rowIcon} aria-hidden="true">
                  <AudioWaveform size={18} />
                </span>
                <span className="min-w-0 flex-1 flex flex-col">
                  <span className="type-title-3 text-primary">Blend Length</span>
                  <span className="type-footnote text-secondary">
                    Shorter blends jump cleanly between songs; longer blends overlap like a continuous DJ set.
                  </span>
                </span>
                <Select
                  label="Blend Length"
                  value={automixBars}
                  options={AUTOMIX_BLEND_OPTIONS.map((opt) => ({ value: opt.value, label: opt.label }))}
                  onChange={setAutomixBars}
                />
              </label>
              <label className={settingsUi.controlRow}>
                <span className={settingsUi.rowIcon} aria-hidden="true">
                  <Disc3 size={18} />
                </span>
                <span className="min-w-0 flex-1 flex flex-col">
                  <span className="type-title-3 text-primary">Outro Handling</span>
                  <span className="type-footnote text-secondary">
                    Smart protects vocal codas and fade-outs while letting beat-driven endings mix early.
                  </span>
                </span>
                <Select<AutomixOutroMode>
                  label="Outro Handling"
                  value={automixOutroMode}
                  options={[
                    { value: 'smart', label: 'Smart' },
                    { value: 'full-outros', label: 'Full Outros' },
                    { value: 'club-mix', label: 'Club Mix' },
                  ]}
                  onChange={setAutomixOutroMode}
                />
              </label>
            </>
          )}
          <Toggle
            label="Show Stats for Nerds"
            detail="Codec, bitrate and sample rate under the artist in the full-screen player, and what Automix is doing."
            icon={<Gauge size={18} />}
            checked={showNerdStats}
            onChange={setShowNerdStats}
          />
          <Toggle
            label="Invidious Fallback Pool"
            detail="Automatically fall back to health-checked Invidious instances when YouTube clients are blocked or rate-limited."
            icon={<Globe size={18} />}
            checked={invidiousFallback}
            onChange={(enabled) => {
              setInvidiousFallback(enabled);
              setInvidiousFallbackEnabled(enabled);
            }}
          />
        </section>

        <h2 className="mt-2 px-1 type-title-3 text-secondary">Audio & DSP</h2>
        <section className={settingsUi.group}>
          <Toggle
            label="Bit-Perfect Direct Mode"
            detail="Bypasses EQ, crossfeed, spatial stage, night mode, loudness leveling, skip silence, and crossfade/AutoMix, locking speed at 1.0× and routing volume to hardware DAC when supported."
            icon={<Zap size={18} />}
            checked={bitPerfectMode}
            onChange={setBitPerfectMode}
          />
          {hasAudioHardware && (
            <>
              <Toggle
                label="Auto Sample-Rate Switching"
                detail="Automatically switches your macOS CoreAudio DAC sample rate (e.g., 44.1 / 96 / 192 kHz) to match lossless tracks."
                icon={<Disc3 size={18} />}
                checked={autoSampleRateSwitch}
                onChange={setAutoSampleRateSwitch}
              />
              <Toggle
                label="Exclusive DAC Mode (Hog Mode)"
                detail="Grants BitChord exclusive CoreAudio access to your output device, bypassing the macOS system mixer."
                icon={<Lock size={18} />}
                checked={exclusiveAudioMode}
                onChange={setExclusiveAudioMode}
              />
            </>
          )}
          <Toggle
            label="10-Band Equalizer & AutoEQ"
            detail="Real-time parametric EQ with Harman-target headphone correction profiles."
            icon={<Sliders size={18} />}
            checked={eqEnabled}
            onChange={setEqEnabled}
          />
          {eqEnabled && (
            <>
              <label className={settingsUi.controlRow}>
                <span className={settingsUi.rowIcon} aria-hidden="true">
                  <Disc3 size={18} />
                </span>
                <span className="min-w-0 flex-1 flex flex-col">
                  <span className="type-title-3 text-primary">EQ Profile</span>
                  <span className="type-footnote text-secondary">{activePresetDesc}</span>
                </span>
                <Select<EqPresetId>
                  label="EQ Profile"
                  value={eqPreset}
                  options={presetOptions}
                  onChange={setEqPreset}
                />
              </label>
              <div className="border-t border-divider/60 px-4 py-3.5">
                <div className="mb-2.5 flex items-center justify-between">
                  <span className="type-footnote text-secondary">Bands (-12 dB to +12 dB)</span>
                  <button
                    type="button"
                    className="type-footnote text-key hover:underline"
                    onClick={() => setEqPreset('flat')}
                  >
                    Reset Flat
                  </button>
                </div>
                <div className="grid grid-cols-5 gap-x-3 gap-y-3 sm:grid-cols-10">
                  {EQ_BAND_FREQUENCIES.map((freq, idx) => {
                    const val = eqBands[idx] ?? 0;
                    return (
                      <div key={freq} className="flex flex-col items-center gap-1.5">
                        <span className="type-[500_11px/14px] tabular-nums text-secondary">
                          {val > 0 ? `+${val}` : val}
                        </span>
                        <input
                          type="range"
                          min={-12}
                          max={12}
                          step={0.5}
                          value={val}
                          aria-label={`${formatBandHz(freq)} Hz gain`}
                          onChange={(e) => setEqBand(idx, Number(e.target.value))}
                          className="h-24 w-2 cursor-pointer accent-key [writing-mode:vertical-lr] [direction:rtl]"
                        />
                        <span className="type-[500_11px/14px] tabular-nums text-tertiary">{formatBandHz(freq)}</span>
                      </div>
                    );
                  })}
                </div>
              </div>
            </>
          )}
          <Toggle
            label="Headphone Crossfeed"
            detail="Blends a subtle 0.3 ms delayed low-pass signal across channels to reduce fatigue."
            icon={<Headphones size={18} />}
            checked={crossfeed}
            onChange={setCrossfeed}
          />
          <Toggle
            label="Spatial Stage"
            detail="Binaural room virtualizer that widens stereo imaging for speakers and headphones."
            icon={<Speaker size={18} />}
            checked={spatialStage}
            onChange={setSpatialStage}
          />
          <Toggle
            label="Night Mode"
            detail="Gentle dynamic compression that keeps quiet details audible and tames loud peaks."
            icon={<Moon size={18} />}
            checked={nightMode}
            onChange={setNightMode}
          />
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <FastForward size={18} />
            </span>
            <span className="min-w-0 flex-1 flex flex-col">
              <span className="type-title-3 text-primary">Playback Speed</span>
              <span className="type-footnote text-secondary">Adjust tempo from 0.5× to 2.0× without changing pitch.</span>
            </span>
            <Select<number>
              label="Playback Speed"
              value={playbackSpeed}
              options={PLAYBACK_SPEED_CHOICES.map((speed) => ({ value: speed, label: `${speed}×` }))}
              onChange={setPlaybackSpeed}
            />
          </label>
          <Toggle
            label="Skip Silence"
            detail="Fast-forwards through extended silent sections in spoken word, podcasts, or live intros."
            icon={<AudioWaveform size={18} />}
            checked={skipSilence}
            onChange={setSkipSilence}
          />
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Speaker size={18} />
            </span>
            <span className="min-w-0 flex-1 flex flex-col">
              <span className="type-title-3 text-primary">Audio Output Device</span>
              <span className="type-footnote text-secondary">Route playback directly to a DAC, headphones, or external speakers.</span>
            </span>
            <Select<string>
              label="Audio Output Device"
              value={outputDevices.some((d) => d.value === outputDeviceId) ? outputDeviceId : 'default'}
              options={outputDevices}
              onChange={(id) => void setOutputDeviceId(id)}
            />
          </label>
        </section>

        <h2 className="mt-2 px-1 type-title-3 text-secondary">Focus & Ambient Soundscape</h2>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <CloudRain size={18} />
            </span>
            <span className="min-w-0 flex-1 flex flex-col">
              <span className="type-title-3 text-primary">Ambient Layer</span>
              <span className="type-footnote text-secondary">Procedural rain, brown noise, or café murmur layered beneath your music.</span>
            </span>
            <Select<AmbienceSoundId>
              label="Ambient Layer"
              value={ambienceSound}
              options={AMBIENCE_SOUNDS.map((s) => ({ value: s.id, label: s.label }))}
              onChange={setAmbienceSound}
            />
          </label>
          {ambienceSound !== 'off' && (
            <div className={settingsUi.controlRow}>
              <span className={settingsUi.rowIcon} aria-hidden="true">
                <Volume2 size={18} />
              </span>
              <span className={settingsUi.rowLabel}>Ambient Volume</span>
              <div className="flex items-center gap-3">
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={ambienceVolume}
                  aria-label="Ambient Volume"
                  onChange={(e) => setAmbienceVolume(Number(e.target.value))}
                  className="w-28 cursor-pointer accent-key"
                />
                <span className="w-9 text-right type-footnote tabular-nums text-secondary">{Math.round(ambienceVolume * 100)}%</span>
              </div>
            </div>
          )}
          <div className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Timer size={18} />
            </span>
            <span className="min-w-0 flex-1 flex flex-col">
              <span className="type-title-3 text-primary">
                Focus Timer {pomodoroEndsAt !== null ? `· ${formatFocusCountdown(pomodoroEndsAt - focusNow)}` : ''}
              </span>
              <span className="type-footnote text-secondary">Pomodoro session countdown for deep study or work.</span>
            </span>
            <div className="flex items-center gap-2">
              <Select<number>
                label="Focus Duration"
                value={pomodoroMinutes}
                options={POMODORO_PRESETS.map((m) => ({ value: m, label: `${m} min` }))}
                onChange={setPomodoroMinutes}
              />
              <button
                type="button"
                className="cursor-pointer rounded-pill bg-pill-bg px-3.5 py-1.5 type-subhead-emphasized text-pill hover:opacity-90"
                onClick={() => {
                  if (pomodoroEndsAt !== null) {
                    stopPomodoro();
                    toast('Focus timer stopped');
                  } else {
                    startPomodoro(pomodoroMinutes, () => {
                      toast('Focus session complete!');
                      if (useFocusAmbience.getState().pauseMusicOnFinish) pauseForSleep();
                    });
                    toast(`Focus timer started (${pomodoroMinutes} min)`);
                  }
                }}
              >
                {pomodoroEndsAt !== null ? 'Stop' : 'Start'}
              </button>
            </div>
          </div>
          <Toggle
            label="Pause Music When Focus Ends"
            detail="Automatically pause playback when the Pomodoro timer reaches 00:00."
            icon={<Moon size={18} />}
            checked={pauseMusicOnFinish}
            onChange={setPauseMusicOnFinish}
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
