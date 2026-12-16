import { AudioLines, AudioWaveform, Gauge, ListMusic, MonitorSmartphone, RefreshCw, Speaker } from 'lucide-react';
import { useEffect, useMemo } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { config } from '@/config';
import {
  isBitPerfectBypassActive,
  isBitPerfectEligibleDevice,
  isBluetoothOutputDevice,
  useDesktopSettings,
  useExclusiveCapabilities,
  useExclusiveDevices,
  useExclusiveSupported,
  useSetDesktopSettings,
} from '@/desktop';
import { AUTOMIX_BARS } from '@/playback/automix/choices';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { BitPerfectMark } from '@/shell/QualityBadge';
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
  const syncSong = usePlayer((s) => s.syncSong);
  const { setAutoplay, setCrossfade, setAutomixBars, setShowNerdStats, setSyncSong } = usePlayer.getState();
  const automixWarning = useTurnOnAutomix();

  const settings = useDesktopSettings();
  const set = useSetDesktopSettings();
  const capabilities = useExclusiveCapabilities();
  const caps = capabilities.data;
  const exclusiveSupported = useExclusiveSupported();
  const exclusiveOn = settings.data?.bitPerfectAudio ?? false;
  const deviceId = settings.data?.bitPerfectDeviceId ?? null;
  const exclusiveState = usePlayer((s) => s.exclusiveState);
  // Windows-only (WASAPI Exclusive): macOS and Linux never see this section.
  const supportsPlatformAudio = config.desktop && caps?.backend === 'wasapi';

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
    const selectable = list.filter(isBitPerfectEligibleDevice);
    for (const d of selectable) {
      const tags: string[] = [];
      if (d.isExternal) tags.push(/usb/i.test(d.enumerator) ? 'USB' : 'External');
      if (d.isDefault) tags.push('Default');
      const suffix = tags.length ? ` · ${tags.join(', ')}` : '';
      options.push({ value: d.id, label: `${d.name}${suffix}` });
    }
    if (deviceId && !selectable.some((d) => d.id === deviceId)) {
      options.push({ value: deviceId, label: 'Disconnected / unsupported device' });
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
    const extCount = list.filter(isBitPerfectEligibleDevice).length;
    if (!deviceId && list.some((d) => d.isDefault && isBluetoothOutputDevice(d)) && extCount === 0) {
      return 'Paused on Bluetooth output — Bit-Perfect is disabled for Bluetooth';
    }
    if (!deviceId && extCount === 0) {
      return 'Waiting for an external speaker or USB DAC (built-in speakers & Bluetooth stay on OS mixer)';
    }
    return 'Standby — engages automatically on Lossless, Addon, or local audio tracks';
  }, [caps, deviceId, devices.data, exclusiveOn, exclusiveState]);

  const mixerBypassed = isBitPerfectBypassActive({
    bitPerfectAudio: exclusiveOn,
    supported: Boolean(supportsPlatformAudio && exclusiveSupported.data),
    exclusiveActive: Boolean(exclusiveState?.active),
    deviceId,
    devices: devices.data ?? [],
  });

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
          <label
            className={`${settingsUi.controlRow} ${mixerBypassed ? 'cursor-not-allowed opacity-50 hover:bg-transparent' : ''}`}
          >
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <AudioLines size={18} />
            </span>
            <span className={settingsUi.rowText}>
              <span>Crossfade</span>
              {mixerBypassed && (
                <span className={settingsUi.rowDetail}>Unavailable while Bit-Perfect DAC output is active</span>
              )}
            </span>
            <Select<number | 'automix'>
              label="Crossfade"
              value={automix ? 'automix' : crossfadeSec}
              disabled={mixerBypassed}
              options={[
                ...CROSSFADE_CHOICES.map((seconds) => ({ value: seconds, label: seconds === 0 ? 'Off' : `${seconds} seconds` })),
                { value: 'automix', label: 'Automix' },
              ]}
              onChange={(value) => (value === 'automix' ? automixWarning.turnOn() : setCrossfade(value))}
            />
          </label>
          {automixWarning.dialog}
          {automix && (
            <label
              className={`${settingsUi.controlRow} ${mixerBypassed ? 'cursor-not-allowed opacity-50 hover:bg-transparent' : ''}`}
            >
              <span className={settingsUi.rowIcon} aria-hidden="true">
                <AudioWaveform size={18} />
              </span>
              <span className={settingsUi.rowText}>
                <span>Blend Length</span>
                {mixerBypassed && (
                  <span className={settingsUi.rowDetail}>Resumes automatically when switching back to OS mixer</span>
                )}
              </span>
              <Select
                label="Blend Length"
                value={automixBars}
                disabled={mixerBypassed}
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
          <p className={`${settingsUi.footer} ${mixerBypassed ? 'opacity-50' : ''}`}>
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
                  'Bypass the Windows audio mixer and send native PCM directly to external speakers or USB DACs at the track’s original sample rate.'
                }
                icon={<BitPerfectMark className="h-3 w-[18px]" />}
                checked={exclusiveOn}
                disabled={!exclusiveSupported.data}
                onChange={(on) => {
                  set.mutate({ bitPerfectAudio: on }, { onSuccess: reloadForModeSwitch });
                }}
              />

              {(exclusiveSupported.data || !caps?.supported) && (
                <>
                  {exclusiveSupported.data && (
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
              Experimental Windows feature. While WASAPI Exclusive is active, BitChord locks the chosen DAC at the track’s sample rate and
              bypasses app digital volume, Crossfade, and Automix DSP. Other Windows apps cannot play to that exclusive endpoint until
              playback pauses or switches back.
            </p>
          </div>
        )}
      </div>
    </div>
  );
}
