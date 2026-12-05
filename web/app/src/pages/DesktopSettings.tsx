import { MicVocal, PictureInPicture2 } from 'lucide-react';
import { alarmMusic, setAlarmMusic, type AlarmMusic } from '@/shell/alarm';
import { SMART_PLAYLISTS } from '@/state/history';
import { useEffect, useState } from 'react';
import { Select } from '@/components/Select';
import { desktop, type FeatureSettings, type FeatureState, type UpdateState } from '@/lib/desktop';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

type SleepChoice = 'off' | 'active' | '15' | '30' | '45' | '60' | '90' | 'track';

/** Settings › Desktop: what BitChord does as a Windows app (web/desktop/src/features.ts). */
export function DesktopSettings() {
  const [state, setState] = useState<FeatureState | null>(null);
  const [, tick] = useState(0);
  const [music, setMusic] = useState(alarmMusic);

  useEffect(() => {
    void desktop?.features().then(setState);
    const timer = setInterval(() => tick((n) => n + 1), 30_000);
    return () => clearInterval(timer);
  }, []);

  if (!desktop || !state) return null;
  const set = (change: Partial<FeatureSettings>) => void desktop!.setFeatures(change).then(setState);
  const sleep = state.sleep;
  const left = sleep.mode === 'minutes' ? Math.max(1, Math.round((sleep.until - Date.now()) / 60_000)) : 0;
  const alarm = state.settings.alarm ?? { enabled: false, time: '07:30', days: [] };
  const value: SleepChoice = sleep.mode === 'track' ? 'track' : sleep.mode === 'minutes' ? 'active' : 'off';

  return (
    <>
      <h2 className={settingsUi.sectionHeader}>Desktop</h2>
      <section className={settingsUi.group}>
        <button className={`${settingsUi.row} w-full text-left`} onClick={() => desktop?.miniPlayer()}>
          <span className="flex items-center gap-2.5">
            <PictureInPicture2 size={17} className="text-key" />
            Open Mini Player
          </span>
          <span className={settingsUi.value}>Ctrl Alt M</span>
        </button>
        <button className={`${settingsUi.row} w-full text-left`} onClick={() => desktop?.lyricsOverlay?.()}>
          <span className="flex items-center gap-2.5">
            <MicVocal size={17} className="text-key" />
            Show Desktop Lyrics
          </span>
          <span className={settingsUi.value}>Ctrl Alt L</span>
        </button>
        <div className={settingsUi.row}>
          <span>Sleep Timer</span>
          <span className={settingsUi.value}>
            <Select<SleepChoice>
              label="Sleep Timer"
              value={value}
              options={[
                ...(sleep.mode === 'minutes' ? [{ value: 'active' as const, label: `${left} min left` }] : []),
                { value: 'off', label: 'Off' },
                { value: '15', label: '15 Minutes' },
                { value: '30', label: '30 Minutes' },
                { value: '45', label: '45 Minutes' },
                { value: '60', label: '1 Hour' },
                { value: '90', label: '1½ Hours' },
                { value: 'track', label: 'End of This Song' },
              ]}
              onChange={(v) => v !== 'active' && void desktop!.setSleep(v === 'off' ? 0 : v === 'track' ? 'track' : Number(v)).then(setState)}
            />
          </span>
        </div>
        <Toggle
          label="Keep Playing When Closed"
          detail="Closing the window leaves BitChord in the tray by the clock, still playing."
          checked={state.settings.closeToTray}
          onChange={(closeToTray) => set({ closeToTray })}
        />
        <Toggle
          label="Now Playing Notifications"
          detail="A banner with the cover when the song changes while BitChord is in the background."
          checked={state.settings.notifications}
          onChange={(notifications) => set({ notifications })}
        />
        <Toggle
          label="Global Shortcuts"
          detail="From any app: Ctrl Alt Space plays or pauses, Ctrl Alt → and ← skip, Ctrl Alt M opens the Mini Player."
          checked={state.settings.globalShortcuts}
          onChange={(globalShortcuts) => set({ globalShortcuts })}
        />
        <Toggle
          label="Open at Sign-In"
          detail="Start BitChord when you sign in to Windows."
          checked={state.settings.openAtLogin}
          onChange={(openAtLogin) => set({ openAtLogin })}
        />
      </section>

      <SoftwareUpdate />

      <h2 className={settingsUi.sectionHeader}>Alarm</h2>
      <section className={settingsUi.group}>
        <Toggle
          label="Wake Up to Music"
          detail="Plays at this time and fades in over a minute. BitChord must be running, even in the tray."
          checked={alarm.enabled}
          onChange={(enabled) => set({ alarm: { ...alarm, enabled } })}
        />
        <label className={settingsUi.controlRow}>
          <span>Time</span>
          <input
            type="time"
            value={alarm.time}
            onChange={(e) => e.currentTarget.value && set({ alarm: { ...alarm, time: e.currentTarget.value, enabled: true } })}
            className="rounded-[8px] bg-quaternary px-2.5 py-[3px] type-body text-primary [color-scheme:dark]"
          />
        </label>
        <div className={settingsUi.row}>
          <span>Repeat</span>
          <span className="flex gap-1">
            {['S', 'M', 'T', 'W', 'T', 'F', 'S'].map((d, i) => {
              const on = alarm.days.includes(i);
              return (
                <button
                  key={i}
                  aria-pressed={on}
                  aria-label={['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'][i]}
                  className="grid size-7 place-items-center rounded-full bg-quaternary type-callout-emphasized text-secondary aria-pressed:bg-key aria-pressed:text-white"
                  onClick={() => set({ alarm: { ...alarm, days: on ? alarm.days.filter((x) => x !== i) : [...alarm.days, i].sort() } })}
                >
                  {d}
                </button>
              );
            })}
          </span>
        </div>
        <label className={settingsUi.controlRow}>
          <span>Music</span>
          <Select<AlarmMusic>
            label="Alarm Music"
            value={music}
            options={[
              { value: 'resume', label: 'What Was Playing' },
              { value: 'history', label: 'Recently Played' },
              ...SMART_PLAYLISTS.map((p) => ({ value: p.id as AlarmMusic, label: p.title })),
            ]}
            onChange={(m) => {
              setAlarmMusic(m);
              setMusic(m);
            }}
          />
        </label>
      </section>
      <p className={settingsUi.footer}>
        {alarm.days.length === 0 ? 'Rings every day.' : 'Rings on the highlighted days.'} Your PC has to be awake: an alarm can’t wake it
        from sleep.
      </p>
    </>
  );
}

/** Software Update: checks GitHub Releases, downloads in the background, restarts to install. */
function SoftwareUpdate() {
  const [u, setU] = useState<UpdateState | null>(null);
  const [version, setVersion] = useState('');
  useEffect(() => {
    void desktop?.info().then((i) => setVersion(i.version));
    void desktop?.updateState?.().then(setU);
    return desktop?.onUpdate?.(setU);
  }, []);
  if (!desktop?.checkUpdates || !u) return null;
  const text =
    u.state === 'unconfigured'
      ? 'Updates aren’t set up for this build'
      : u.state === 'checking'
        ? 'Checking…'
        : u.state === 'current'
          ? 'BitChord is up to date'
          : u.state === 'downloading'
            ? `Downloading ${u.version}… ${Math.round(u.progress * 100)}%`
            : u.state === 'ready'
              ? `Version ${u.version} is ready`
              : u.state === 'available'
                ? `Version ${u.version} is available`
                : u.state === 'failed'
                  ? `Couldn’t check: ${u.message}`
                  : 'Checks automatically every six hours';
  return (
    <>
      <h2 className={settingsUi.sectionHeader}>Software Update</h2>
      <section className={settingsUi.group}>
        <div className={settingsUi.row}>
          <span className={settingsUi.rowText}>
            <span>BitChord {version}</span>
            <span className={settingsUi.rowDetail}>{text}</span>
          </span>
          {u.state === 'ready' ? (
            <button className={`${settingsUi.inlineButton} bg-key text-white`} onClick={() => desktop?.installUpdate?.()}>
              Restart to Update
            </button>
          ) : (
            <button
              className={settingsUi.inlineButton}
              disabled={u.state === 'checking' || u.state === 'downloading' || u.state === 'unconfigured'}
              onClick={() => void desktop?.checkUpdates?.().then(setU)}
            >
              Check Now
            </button>
          )}
        </div>
      </section>
    </>
  );
}
