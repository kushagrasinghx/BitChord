import { create } from 'zustand';
import {
  isPortable,
  QUEUE_AHEAD,
  QUEUE_BEHIND,
  type ConnectAddon,
  type ConnectDevice,
  type ConnectEvent,
  type ConnectSnapshot,
  type ConnectTrack,
  type Control,
  type Load,
  type LyricsAnswer,
  type WireLyricLine,
  type Repeat,
  type SessionMessage,
  type State,
} from '@bitchord/shared/connect';
import { addonName, addonsEditor, duplicateOf, ensureAddonsLoaded, identifyAddon, useAddons } from '@/addons/store';
import { applyRemoteLike, onLocalLike } from '@/data/music/queries';
import type { LyricLine } from '@/lyrics/model';
import { setPeerLyrics, sharedResult, type LyricsResult, type LyricsTrack } from '@/lyrics/repository';
import type { LyricsSourceId } from '@/lyrics/sources';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import type { QueueSource } from '@/playback/queue/timeline';
import { trackLog } from '@/playback/trackLog';
import { connectPlayer, getAudio, getPlayhead, setRemoteHooks, usePlayer } from '@/state/player';
import { toast } from '@/state/toast';

/**
 * BitChord Connect in the page: phones running BitChord on this network
 * (found and kept connected by the desktop's main process, connect/manager.ts),
 * and what this computer does with them.
 *
 * Two directions, as Spotify does it:
 *
 * - **A phone sends its music here.** It arrives as a Load: this computer plays
 *   the queue from the phone's place and publishes its State and Queue, which
 *   the phone shows as its own (the phone is then this computer's remote).
 * - **This computer sends its music to a phone** ([transferTo]). This computer
 *   goes quiet and becomes the remote: [useConnect]'s `remote` is that phone,
 *   the player pill shows the phone's track, and its buttons are Controls.
 *   [takeBack] brings the music home at the phone's place.
 *
 * Only YouTube tracks travel to here: a phone's local file is not something
 * this computer can open, so those are left out of the queue it plays.
 */

interface ConnectState {
  snapshot: ConnectSnapshot | null;
  /** The phone this computer is the remote of; null while it plays here. */
  remote: string | null;
}

export const useConnect = create<ConnectState>()(() => ({ snapshot: null, remote: null }));

export const connectAvailable = () => !!desktop?.connect;

const PHONE_SOURCE = (name: string): QueueSource => ({ title: `From ${name}`, type: 'other' });

/** The phone this computer plays for, when one sent its music here. */
let servingFor: string | null = null;
/** Where the last Queue published starts in the local queue. */
let windowStart = 0;

// ---- Conversions -------------------------------------------------------------------------

export function toTrack(t: ConnectTrack): Track {
  return {
    videoId: t.id,
    title: t.title,
    artists: t.artist ? [{ name: t.artist, id: t.artistId ?? null }] : [],
    album: t.album ? { name: t.album, id: t.albumId ?? null } : null,
    durationSec: t.durationMs ? Math.round(t.durationMs / 1000) : null,
    explicit: !!t.explicit,
    thumbnail: t.thumbnail ?? null,
    index: null,
    plays: null,
  };
}

export function fromTrack(t: Track): ConnectTrack {
  return {
    id: t.videoId,
    title: t.title,
    artist: t.artists.map((a) => a.name).join(', '),
    artistId: t.artists[0]?.id ?? undefined,
    album: t.album?.name,
    albumId: t.album?.id ?? undefined,
    durationMs: t.durationSec ? t.durationSec * 1000 : undefined,
    thumbnail: t.thumbnail ?? undefined,
    explicit: t.explicit,
  };
}

/** A queue's portable tracks and where [index] lands among them; -1 when it is itself left out. */
function portable(tracks: ConnectTrack[], index: number): { tracks: ConnectTrack[]; index: number } {
  const out: ConnectTrack[] = [];
  let at = -1;
  tracks.forEach((t, i) => {
    if (!isPortable(t.id)) return;
    if (i === index) at = out.length;
    out.push(t);
  });
  return { tracks: out, index: at };
}

// ---- Devices --------------------------------------------------------------------------

export function deviceOf(id: string | null): ConnectDevice | null {
  if (!id) return null;
  return useConnect.getState().snapshot?.devices.find((d) => d.id === id) ?? null;
}

/** A phone's playhead now, run on from its last report. */
export function positionMsOf(device: ConnectDevice | null): number {
  const s = device?.state;
  if (!s) return 0;
  if (!s.playing || s.buffering) return s.positionMs;
  const ran = (Date.now() - device.stateAt) * (s.rate ?? 1);
  return s.durationMs > 0 ? Math.min(s.positionMs + ran, s.durationMs) : s.positionMs + ran;
}

function send(id: string, message: SessionMessage) {
  return desktop?.connect?.send(id, message) ?? Promise.resolve(false);
}

const connected = () => useConnect.getState().snapshot?.devices.filter((d) => d.connected) ?? [];

// ---- This computer sending its music to a phone --------------------------------------------

/** Hands what plays here to [id] and becomes its remote. */
export async function transferTo(id: string) {
  const { queue, index, status, repeat } = usePlayer.getState();
  const device = deviceOf(id);
  if (!device?.connected) return;
  if (index < 0 || !queue[index]) {
    // Nothing here to send: just become its remote.
    enterRemote(id);
    return;
  }
  const { tracks, index: at } = windowOf(queue.map((e) => e.track), index);
  const load: Load = {
    t: 'load',
    tracks,
    index: at,
    positionMs: Math.round((getPlayhead()?.sec ?? 0) * 1000),
    playing: status === 'playing' || status === 'loading' || status === 'buffering',
    repeat,
  };
  if (!(await send(id, load))) return toast(`Couldn’t reach ${device.name}`);
  connectPlayer.pause();
  servingFor = null;
  enterRemote(id);
}

/** This computer's own settings while it mirrors a phone, to put back after. */
let localSettings: { volume: number; muted: boolean; repeat: Repeat; shuffle: boolean } | null = null;

function enterRemote(id: string) {
  if (!useConnect.getState().remote) {
    const { volume, muted, repeat, shuffle } = usePlayer.getState();
    localSettings = { volume, muted, repeat, shuffle };
  }
  useConnect.setState({ remote: id });
  mirror(id);
}

/**
 * Stops being a phone's remote. The phone's queue is put on this computer at
 * the phone's place either way, so the player is never left showing a track
 * its audio isn't holding; [play] starts it (the listener chose this computer).
 */
function leaveRemote(play: boolean) {
  const id = useConnect.getState().remote;
  if (!id) return;
  const device = deviceOf(id);
  useConnect.setState({ remote: null });
  if (localSettings) connectPlayer.restoreSettings(localSettings);
  localSettings = null;
  const queue = device?.queue;
  if (!device || !queue || !queue.tracks[queue.index]) return;
  const { tracks, index } = portable(queue.tracks, queue.index);
  if (index < 0) {
    if (play) toast('That track can’t play on this computer');
    return;
  }
  void connectPlayer.load(tracks.map(toTrack), index, positionMsOf(device) / 1000, play, PHONE_SOURCE(device.name));
}

/** Shows the phone's playback on this computer's player. */
function mirror(id: string) {
  const device = deviceOf(id);
  if (!device || useConnect.getState().remote !== id) return;
  const state = device.state;
  const queue = device.queue;
  const tracks = queue?.tracks.map(toTrack) ?? (state?.track ? [toTrack(state.track)] : []);
  const index = queue ? queue.index : tracks.length ? 0 : -1;
  const track = state?.track;
  connectPlayer.mirror({
    queue: tracks,
    index,
    nowPlaying: track
      ? {
          videoId: track.id,
          title: track.title,
          artist: track.artist ?? '',
          artworkUrl: track.thumbnail ?? null,
          durationSec: Math.round((state?.durationMs || track.durationMs || 0) / 1000),
          streamInfo: null,
          stream: null,
        }
      : null,
    status: !state ? 'paused' : state.buffering ? 'buffering' : state.playing ? 'playing' : 'paused',
    volume: state?.volume ?? 1,
    repeat: state?.repeat ?? 'off',
    shuffle: !!state?.shuffle,
    source: PHONE_SOURCE(device.name),
  });
}

/** The music back on this computer, at the phone's place. */
export function takeBack() {
  const id = useConnect.getState().remote;
  if (!id) return;
  void send(id, { t: 'release', stop: true });
  leaveRemote(deviceOf(id)?.state?.playing ?? true);
}

/** A Control to the phone this computer is the remote of. */
export function control(action: Control['action'], extra: Omit<Control, 't' | 'action'> = {}) {
  const id = useConnect.getState().remote;
  if (id) void send(id, { t: 'control', action, ...extra });
}

function windowOf(tracks: Track[], index: number): { tracks: ConnectTrack[]; index: number } {
  const start = Math.max(0, index - QUEUE_BEHIND);
  const end = Math.min(tracks.length, index + QUEUE_AHEAD + 1);
  return { tracks: tracks.slice(start, end).map(fromTrack), index: index - start };
}

// ---- A phone sending its music here ------------------------------------------------------------

function onLoad(from: string, load: Load) {
  const device = deviceOf(from);
  const { tracks, index } = portable(load.tracks, load.index);
  if (index < 0) {
    void send(from, { t: 'error', code: 'unplayable' });
    return;
  }
  if (useConnect.getState().remote) {
    useConnect.setState({ remote: null });
    if (localSettings) connectPlayer.restoreSettings(localSettings);
    localSettings = null;
  }
  servingFor = from;
  if (load.repeat) usePlayer.setState({ repeat: load.repeat });
  void connectPlayer
    .load(tracks.map(toTrack), index, load.positionMs / 1000, load.playing, PHONE_SOURCE(device?.name ?? 'your phone'))
    .then(() => publish(true));
  if (device) toast(`Playing here, from ${device.name}`);
}

function onControl(message: Control) {
  const player = usePlayer.getState();
  switch (message.action) {
    case 'play':
      if (player.status !== 'playing') player.togglePlay();
      break;
    case 'pause':
    case 'stop':
      connectPlayer.pause();
      break;
    case 'seek':
      if (message.positionMs !== undefined) connectPlayer.seekTo(message.positionMs / 1000);
      break;
    case 'next':
      player.next();
      break;
    case 'previous':
      player.previous();
      break;
    case 'jump': {
      const wanted = message.index !== undefined ? windowStart + message.index : -1;
      const at =
        player.queue[wanted]?.track.videoId === message.id ? wanted : player.queue.findIndex((e) => e.track.videoId === message.id);
      if (at >= 0) void connectPlayer.startAt(at);
      break;
    }
    case 'volume':
      if (message.volume !== undefined) player.setVolume(message.volume);
      break;
    case 'repeat':
      if (message.repeat) usePlayer.setState({ repeat: message.repeat });
      break;
    case 'autoplay':
      if (message.autoplay !== undefined && message.autoplay !== player.autoplay) player.setAutoplay(message.autoplay);
      break;
    case 'shuffle':
      // The flag alone: the phone's new order arrives as its Queue.
      if (message.shuffle !== undefined) usePlayer.setState({ shuffle: message.shuffle });
      break;
  }
  // Soon after, so a seek lands on the other bar at once; the 250 ms check catches a slow one.
  setTimeout(() => publish(true), 80);
}

/** The phone's queue changed while this computer plays it: what comes next follows. */
function onQueue(from: string, tracks: ConnectTrack[], index: number) {
  if (servingFor !== from || useConnect.getState().remote) return;
  const { queue, index: here } = usePlayer.getState();
  const playing = queue[here]?.track.videoId;
  if (!playing || tracks[index]?.id !== playing) return;
  const upcoming = tracks.slice(index + 1).filter((t) => isPortable(t.id));
  const device = deviceOf(from);
  connectPlayer.setUpcoming(upcoming.map(toTrack), PHONE_SOURCE(device?.name ?? 'your phone'));
}

// ---- Publishing this computer's playback ---------------------------------------------------

let lastSent: State | null = null;
let lastSentAt = 0;
let lastQueueKey = '';
let lastQueueRef: unknown = null;
let lastQueueIndex = -1;

function snapshotState(): State {
  const { nowPlaying, status, volume, muted, repeat, shuffle } = usePlayer.getState();
  const remote = useConnect.getState().remote;
  const head = getPlayhead();
  return {
    t: 'state',
    active: !remote && !!nowPlaying,
    playing: !remote && (status === 'playing' || status === 'loading' || status === 'buffering'),
    buffering: status === 'loading' || status === 'buffering',
    ended: false,
    track: nowPlaying
      ? {
          id: nowPlaying.videoId,
          title: nowPlaying.title,
          artist: nowPlaying.artist,
          thumbnail: nowPlaying.artworkUrl ?? undefined,
          durationMs: nowPlaying.durationSec > 0 ? nowPlaying.durationSec * 1000 : undefined,
        }
      : undefined,
    positionMs: Math.round((head?.sec ?? 0) * 1000),
    durationMs: nowPlaying?.durationSec ? nowPlaying.durationSec * 1000 : 0,
    volume: muted ? 0 : volume,
    repeat: repeat as Repeat,
    shuffle,
    rate: remote ? 1 : (getAudio()?.playbackRate ?? 1),
  };
}

/** How often the playhead is compared with what the phone was last told, and how far it may stray. */
const PUBLISH_TICK_MS = 250;
const DRIFT_MS = 250;

function publish(force = false) {
  const peers = connected();
  if (!peers.length) return;
  const now = Date.now();
  const state = snapshotState();
  const prev = lastSent;
  const expected = prev ? (prev.playing && !prev.buffering ? prev.positionMs + (now - lastSentAt) * (prev.rate ?? 1) : prev.positionMs) : 0;
  const same =
    prev &&
    JSON.stringify({ ...prev, positionMs: 0 }) === JSON.stringify({ ...state, positionMs: 0 }) &&
    Math.abs(expected - state.positionMs) <= DRIFT_MS &&
    now - lastSentAt < 15_000;
  if (force || !same) {
    lastSent = state;
    lastSentAt = now;
    for (const peer of peers) void send(peer.id, state);
  }
  if (useConnect.getState().remote) return;
  const { queue, index } = usePlayer.getState();
  if (index < 0) return;
  // Checked four times a second for the playhead; the queue only needs work when it moved.
  if (!force && queue === lastQueueRef && index === lastQueueIndex) return;
  lastQueueRef = queue;
  lastQueueIndex = index;
  const window = windowOf(
    queue.map((e) => e.track),
    index,
  );
  const key = window.tracks.map((t) => t.id).join(',') + `@${window.index}`;
  if (key !== lastQueueKey || force) {
    lastQueueKey = key;
    windowStart = Math.max(0, index - QUEUE_BEHIND);
    for (const peer of peers) void send(peer.id, { t: 'queue', tracks: window.tracks, index: window.index });
  }
}

// ---- Addons across devices ------------------------------------------------------------------

/** What this computer offers a phone that asks: its addons, by URL. */
function localAddons(): ConnectAddon[] {
  return useAddons.getState().sources.map((s) => ({ url: s.baseUrl, name: addonName(s), kind: 'addon' }));
}

/** Installs a phone's addon here; the auth service gives this computer a token of its own. */
export async function installAddon(addon: ConnectAddon) {
  if (addon.kind === 'module') return toast(`${addon.name} only runs on the phone`);
  await ensureAddonsLoaded();
  const duplicate = duplicateOf(addon.url);
  if (duplicate) return toast(`${addonName(duplicate)} is already here`);
  try {
    const source = await identifyAddon(addon.url);
    addonsEditor.add(source);
    toast(`Added ${addonName(source)}`);
  } catch (error) {
    toast(`Couldn’t add ${addon.name}: ${error instanceof Error ? error.message : String(error)}`);
  }
}

export const hasAddon = (url: string) => !!duplicateOf(url);

// ---- Start --------------------------------------------------------------------------------------

function onEvent(event: ConnectEvent) {
  if (event.kind === 'snapshot') {
    const remote = useConnect.getState().remote;
    // The phone this computer was the remote of left the network: the music
    // stays where it was, and this computer stops pretending to drive it.
    const stillThere = !remote || event.snapshot.devices.some((d) => d.id === remote && d.connected);
    if (!stillThere) leaveRemote(false);
    useConnect.setState({ snapshot: event.snapshot });
    if (servingFor && !event.snapshot.devices.some((d) => d.id === servingFor && d.connected)) servingFor = null;
    return;
  }
  const { from, message } = event;
  // State and queue frames update the device in place, so the pill moves without waiting for a snapshot.
  if (message.t === 'state' || message.t === 'queue') {
    useConnect.setState((s) => ({
      snapshot: s.snapshot && {
        ...s.snapshot,
        devices: s.snapshot.devices.map((d) =>
          d.id !== from ? d : message.t === 'state' ? { ...d, state: message, stateAt: Date.now() } : { ...d, queue: message },
        ),
      },
    }));
    if (useConnect.getState().remote === from) mirror(from);
  }
  switch (message.t) {
    case 'load':
      return onLoad(from, message);
    case 'control':
      return onControl(message);
    case 'queue':
      return onQueue(from, message.tracks, message.index);
    case 'release':
      if (servingFor === from) {
        servingFor = null;
        connectPlayer.pause();
      }
      return;
    case 'lyrics':
      lyricsWaiting.get(message.id)?.(message);
      return;
    case 'favorite':
      if (isPortable(message.id)) applyRemoteLike(message.id, message.liked);
      return;
    case 'addonsRequest':
      void ensureAddonsLoaded().then(() => send(from, { t: 'addons', addons: localAddons() }));
      return;
    case 'error':
      if (message.code === 'unplayable' && useConnect.getState().remote === from) {
        useConnect.setState({ remote: null });
        if (localSettings) connectPlayer.restoreSettings(localSettings);
        localSettings = null;
        toast(`That track can’t play on ${deviceOf(from)?.name ?? 'the phone'}`);
      }
      return;
    default:
      return;
  }
}

/** Mounted once, in the desktop app only. */
// ---- Lyrics: the phone looks them up, this computer asks it ----------------------------

/** How long a lookup waits on the phone before asking the lyrics servers itself. */
const LYRICS_WAIT_MS = 12_000;
const lyricsWaiting = new Map<string, (answer: LyricsAnswer) => void>();

function fromWire(l: WireLyricLine): LyricLine {
  return {
    timeMs: l.timeMs,
    text: l.text,
    words: (l.words ?? []).map((w) => ({ startMs: w.startMs, endMs: w.endMs, text: w.text, syllables: w.syllables ?? [] })),
    // The phone leaves nulls out of what it sends.
    sungUntilMs: l.sungUntilMs ?? null,
    background: l.background ? fromWire(l.background) : null,
    alignment: l.alignment === 'end' ? 'end' : 'start',
  };
}

/** The phone to ask: the one being driven, else any connected one. */
function lyricsPeer(): string | null {
  const devices = connected();
  const remote = useConnect.getState().remote;
  return devices.find((d) => d.id === remote)?.id ?? devices[0]?.id ?? null;
}

function askPhoneForLyrics(track: LyricsTrack): Promise<LyricsResult | null | undefined> {
  const peer = lyricsPeer();
  if (!peer || !isPortable(track.videoId)) return Promise.resolve(undefined);
  return new Promise((resolve) => {
    const done = (value: LyricsResult | null | undefined) => {
      clearTimeout(timer);
      if (lyricsWaiting.get(track.videoId) === listener) lyricsWaiting.delete(track.videoId);
      resolve(value);
    };
    const listener = (answer: LyricsAnswer) => {
      // Not found on the phone (its sources, or a miss it remembers from offline) is no answer: this computer looks itself.
      if (!answer.found || !answer.lines?.length) return done(undefined);
      const source = (answer.source ?? 'phone') as LyricsSourceId;
      done(sharedResult(source, answer.label ?? 'Phone', answer.lines.map(fromWire)));
    };
    const timer = setTimeout(() => done(undefined), LYRICS_WAIT_MS);
    lyricsWaiting.set(track.videoId, listener);
    void send(peer, {
      t: 'lyricsRequest',
      id: track.videoId,
      title: track.title,
      artist: track.artist,
      durationMs: track.durationMs,
      album: track.album,
    }).then((sent) => {
      if (!sent) done(undefined);
    });
  });
}

export function startConnect(): () => void {
  const api = desktop?.connect;
  if (!api) return () => {};
  void api.snapshot().then((snapshot) => snapshot && useConnect.setState({ snapshot }));
  const off = api.onEvent(onEvent);
  // A star tapped here repaints the phone's at once.
  const offLike = onLocalLike((id, liked) => {
    if (!isPortable(id)) return;
    for (const peer of connected()) void send(peer.id, { t: 'favorite', id, liked });
  });
  setPeerLyrics(askPhoneForLyrics);
  const timer = setInterval(() => publish(false), PUBLISH_TICK_MS);
  const unsubscribe = usePlayer.subscribe((s, before) => {
    // A track change (an automix or crossfade handing over included) goes out at once, playhead and all.
    if (s.nowPlaying?.videoId !== before.nowPlaying?.videoId || s.status !== before.status || s.queue !== before.queue) publish(false);
    // AutoPlay is one setting across both devices; the phone ignores an echo of its own value.
    if (s.autoplay !== before.autoplay) {
      for (const peer of connected()) void send(peer.id, { t: 'control', action: 'autoplay', autoplay: s.autoplay });
    }
  });
  const phone = () => deviceOf(useConnect.getState().remote);
  setRemoteHooks({
    active: () => useConnect.getState().remote !== null,
    playTracks(tracks, startIndex) {
      const remote = useConnect.getState().remote;
      if (!remote) return false;
      const { tracks: sent, index } = windowOf(tracks, startIndex);
      void send(remote, { t: 'load', tracks: sent, index, positionMs: 0, playing: true, repeat: usePlayer.getState().repeat });
      return true;
    },
    togglePlay() {
      const playing = !!phone()?.state?.playing;
      control(playing ? 'pause' : 'play');
      // Shown at once; the phone's next report confirms it.
      usePlayer.setState({ status: playing ? 'paused' : 'playing' });
    },
    next: () => control('next'),
    previous: () => control('previous'),
    seek: (seconds) => control('seek', { positionMs: Math.round(seconds * 1000) }),
    jumpTo(index) {
      const track = usePlayer.getState().queue[index]?.track;
      if (track) control('jump', { id: track.videoId, index });
    },
    setVolume(volume) {
      usePlayer.setState({ volume, muted: false });
      control('volume', { volume });
    },
    cycleRepeat() {
      const repeat = ({ off: 'all', all: 'one', one: 'off' } as const)[usePlayer.getState().repeat];
      usePlayer.setState({ repeat });
      control('repeat', { repeat });
    },
    shuffleForPhone(on) {
      if (!servingFor || !deviceOf(servingFor)?.connected) return false;
      void send(servingFor, { t: 'control', action: 'shuffle', shuffle: on });
      return true;
    },
    toggleShuffle() {
      const shuffle = !usePlayer.getState().shuffle;
      usePlayer.setState({ shuffle });
      control('shuffle', { shuffle });
    },
    playhead() {
      const device = phone();
      if (!device?.state) return null;
      return { sec: positionMsOf(device) / 1000, paused: !device.state.playing || !!device.state.buffering };
    },
  });
  trackLog.d('connect: started');
  return () => {
    off();
    offLike();
    setPeerLyrics(null);
    clearInterval(timer);
    unsubscribe();
    setRemoteHooks(null);
  };
}

export const setConnect = (change: { enabled?: boolean; name?: string | null; form?: 'laptop' | 'desktop' }) =>
  desktop?.connect?.set(change).then((snapshot) => snapshot && useConnect.setState({ snapshot }));
export const pairWith = (id: string) => desktop?.connect?.pair(id);
export const cancelPairing = () => desktop?.connect?.cancelPairing();
export const forgetDevice = (id: string) => desktop?.connect?.forget(id);
export const rescan = () => desktop?.connect?.rescan();
