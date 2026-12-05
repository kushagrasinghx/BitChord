import { playList } from '@/components/music/play';
import { recentlyPlayed, SMART_PLAYLISTS, useHistory } from '@/state/history';
import { usePlayer } from '@/state/player';

/** What the alarm plays: carry on, or one of the Smart Playlists. */
export type AlarmMusic = 'resume' | 'history' | (typeof SMART_PLAYLISTS)[number]['id'];
const KEY = 'bitchord:alarm-music';

export const alarmMusic = (): AlarmMusic => (localStorage.getItem(KEY) as AlarmMusic | null) ?? 'on-repeat';
export const setAlarmMusic = (music: AlarmMusic) => localStorage.setItem(KEY, music);

/** Rings the alarm: starts the chosen music quietly and fades up to the set volume over a minute. */
export function ringAlarm(): void {
  const player = usePlayer.getState();
  const target = player.volume > 0.05 ? player.volume : 0.6;
  const { plays, tracks } = useHistory.getState();
  const music = alarmMusic();
  const list =
    music === 'resume' ? [] : music === 'history' ? recentlyPlayed(plays, tracks, 100) : (SMART_PLAYLISTS.find((p) => p.id === music)?.build(plays, tracks) ?? []);
  player.setVolume(0.04);
  if (list.length) {
    const start = Math.floor(Math.random() * Math.min(list.length, 10));
    playList(list, start, { source: { title: 'Alarm', type: 'playlist', id: 'alarm' } });
  } else if (player.nowPlaying && player.status !== 'playing') player.togglePlay();
  const started = Date.now();
  const timer = setInterval(() => {
    const t = Math.min(1, (Date.now() - started) / 60_000);
    // Ease in: quiet for the first seconds, then rising.
    usePlayer.getState().setVolume(0.04 + (target - 0.04) * t * t);
    if (t >= 1) clearInterval(timer);
  }, 500);
}
