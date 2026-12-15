import { AudioLines, AudioWaveform, Cpu, Gauge, ListMusic, RefreshCw, Speaker, Usb } from 'lucide-react';
import { useEffect, useMemo } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { config } from '@/config';
import {
  useDesktopSettings,
  useExclusiveCapabilities,
  useExclusiveDevices,
  useExclusiveSupported,
  useSetDesktopSettings,
} from '@/desktop';
import { AUTOMIX_BARS } from '@/playback/automix/choices';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const AUTO_EXTERNAL_VALUE = '__auto__';

function formatRateKhz(hz: number): string {
  if (!hz) return '';
  const khz = hz / 1000;
  return Number.isInteger(khz) ? `${khz} kHz` : `${khz.toFixed(1)} kHz`;
}

/** Playback settings: autoplay, crossfade, automix, nerd stats, and experimental direct DAC output. */
export default function PlaybackSettingsPage() {
  const autoplay = usePlayer((s) => s.autoplay);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const showNerdStats = usePlayer((s) => s.showNerdStats);
  const { setAutoplay, setCrossfade, setAutomixBars, setShowNerdStats } = usePlayer.getState();
  const automixWarning = useTurnOnAutomix();

  const settings = useDesktopSettings();
  const set = useSetDesktopSettings();
  const capabilities = useExclusiveCapabilities();
  const caps = capabilities.data;
  const exclusiveSupported = useExclusiveSupported();
  const exclusiveOn = settings.data?.bitPerfectAudio ?? false;
  const autoExternalOnly = settings.data?.bitPerfectAutoExternalOnly ?? true;
  const deviceId = settings.data?.bitPerfectDeviceId ?? null;
  const exclusiveState = usePlayer((s) => s.exclusiveState);
  const supportsPlatformAudio = config.desktop && (caps?.backend ?? 'none') !== 'none';

  const devices = useExclusiveDevices(Boolean(supportsPlatformAudio && exclusiveSupported.data));

  useEffect(() => {
    if (!supportsPlatformAudio || !exclusiveSupported.data || typeof navigator === 'undefined' || !navigator.mediaDevices) return;
    const onChange = () => void devices.refetch();
    navigator.mediaDevices.addEventListener?.('devicechange', onChange);
    return () => navigator.mediaDevices.removeEventListener?.('devicechange', onChange);
  }, [devices, exclusiveSupported.data, supportsPlatformAudio]);

  const deviceOptions = useMemo(() => {
    const list = devices.data ?? [];
    const options: { value: string; label: string }[] = [
      { value: AUTO_EXTERNAL_VALUE, label: 'Auto (External DAC / Speaker)' },
    ];
    for (const d of list) {
      const tags: string[] = [];
      if (d.isExternal) tags.push(/usb/i.test(d.enumerator) ? 'USB' : 'External');
      if (d.isDefault) tags.push('Default');
      const suffix = tags.length ? ` · ${tags.join(', ')}` : '';
      options.push({ value: d.id, label: `${d.name}${suffix}` });
    }
    if (deviceId && !list.some((d) => d.id === deviceId)) {
      options.push({ value: deviceId, label: 'Disconnected device' });
    }
    return options;
  }, [deviceId, devices.data]);

  const activeSummary = useMemo(() => {
    if (caps && !caps.supported) {
      return caps.reason ?? `${caps.backendLabel} unavailable on ${caps.osName}`;
    }
    if (!exclusiveOn) return 'Off — standard system audio mixer';
    if (exclusiveState?.active) {
      return `Active (${caps?.backendLabel ?? 'Direct'}): ${exclusiveState.deviceName} · ${exclusiveState.outputBitDepth}-bit / ${formatRateKhz(exclusiveState.outputSampleRateHz)}`;
    }
    const list = devices.data ?? [];
    const extCount = list.filter((d) => d.isExternal).length;
    if (!deviceId && autoExternalOnly && extCount === 0) {
      return 'Waiting for an external speaker or USB DAC (built-in speakers stay on OS mixer)';
    }
    return 'Standby — engages automatically on Lossless, Addon, or local audio tracks';
  }, [autoExternalOnly, caps, deviceId, devices.data, exclusiveOn, exclusiveState]);

  const reloadForModeSwitch = () => {
    void import('@/state/player').then((m) => m.rebindAudioOutputMode());
  };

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
        </section>
        {automix && (
          <p className={settingsUi.footer}>
            Automix finds each song’s tempo, key and phrases, then blends on the beat: the next song is time-stretched to match, and
            the bass swaps over halfway. Where it can, it loops a few instrumental bars of each song and ramps the tempo between
            them. Songs it can’t read in time play to the end and crossfade. Based on AutoMix by David Finnegan (AGPL-3.0).
          </p>
        )}

        {supportsPlatformAudio && (
          <div className="mt-5">
            <h2 className={settingsUi.sectionHeader}>
              Experimental · Bit-Perfect Audio ({caps?.osName ?? 'Desktop'})
            </h2>
            <section className={settingsUi.group}>
              <Toggle
                label={`${caps?.backendLabel ?? 'Exclusive'} Pass-Through`}
                detail={
                  caps?.backend === 'coreaudio'
                    ? 'Engage macOS Core Audio Hog Mode, match DAC sample rate natively, and stream integer PCM without system mixer SRC.'
                    : caps?.backend === 'alsa'
                      ? 'Open ALSA direct hardware PCM (hw:) bypassing PulseAudio/PipeWire mixing and lock the DAC to the track’s native sample rate.'
                      : 'Bypass the Windows audio mixer and send native PCM directly to external speakers or USB DACs at the track’s original sample rate.'
                }
                icon={<Usb size={18} />}
                checked={exclusiveOn}
                disabled={!exclusiveSupported.data}
                onChange={(on) => {
                  set.mutate({ bitPerfectAudio: on }, { onSuccess: reloadForModeSwitch });
                }}
              />

              {(exclusiveSupported.data || !caps?.supported) && (
                <>
                  {exclusiveSupported.data && (
                    <>
                      <label className={settingsUi.controlRow}>
                        <span className={settingsUi.rowIcon} aria-hidden="true">
                          <Speaker size={18} />
                        </span>
                        <span className={settingsUi.rowLabel}>Output DAC / Speaker</span>
                        <Select<string>
                          label="Output DAC / Speaker"
                          value={deviceId ?? AUTO_EXTERNAL_VALUE}
                          options={deviceOptions}
                          onChange={(next) => {
                            const normalized = next === AUTO_EXTERNAL_VALUE ? null : next;
                            set.mutate({ bitPerfectDeviceId: normalized }, { onSuccess: reloadForModeSwitch });
                          }}
                        />
                      </label>

                      {!deviceId && (
                        <Toggle
                          label="External Outputs Only"
                          detail="Engage exclusive mode only when an external USB DAC, SPDIF, HDMI, or headphone output is connected."
                          icon={<Cpu size={18} />}
                          checked={autoExternalOnly}
                          onChange={(on) => {
                            set.mutate({ bitPerfectAutoExternalOnly: on }, { onSuccess: reloadForModeSwitch });
                          }}
                        />
                      )}
                    </>
                  )}

                  <div className={settingsUi.controlRow}>
                    <span className={settingsUi.rowIcon} aria-hidden="true">
                      <RefreshCw size={18} />
                    </span>
                    <span className={settingsUi.rowLabel}>
                      <span className="block">Status</span>
                      <span className="mt-0.5 block type-caption-1 font-normal text-secondary">{activeSummary}</span>
                    </span>
                    {exclusiveSupported.data && (
                      <button
                        type="button"
                        className="cursor-pointer rounded-[6px] bg-quaternary px-2.5 py-1 type-caption-1 text-primary hover:brightness-125"
                        onClick={() => void devices.refetch()}
                      >
                        Refresh
                      </button>
                    )}
                  </div>
                </>
              )}
            </section>
            <p className={settingsUi.footer}>
              {caps?.backend === 'coreaudio'
                ? 'Experimental macOS feature. While Core Audio Hog Mode is active, BitChord locks the chosen DAC at the track’s native sample rate and bypasses app digital volume, Crossfade, and Automix DSP. Other macOS apps cannot share the exclusive device until playback pauses or switches back.'
                : caps?.backend === 'alsa'
                  ? 'Experimental Linux feature. While ALSA Direct PCM is active, BitChord opens the raw hw: device directly at the track’s native sample rate, bypassing PipeWire/PulseAudio mixing, app volume, Crossfade, and Automix DSP. If another app holds the hardware device, playback falls back seamlessly to system audio.'
                  : 'Experimental Windows feature. While WASAPI Exclusive is active, BitChord locks the chosen DAC at the track’s sample rate and bypasses app digital volume, Crossfade, and Automix DSP. Other Windows apps cannot play to that exclusive endpoint until playback pauses or switches back.'}
            </p>
          </div>
        )}
      </div>
    </div>
  );
}
