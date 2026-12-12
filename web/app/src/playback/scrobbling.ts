import { create } from 'zustand';

const STORAGE_KEY = 'bitchord:scrobbling';

export interface ScrobbleTrackInfo {
  videoId: string;
  title: string;
  artist: string;
  album?: string | null;
  durationSec?: number | null;
}

export interface ScrobblingSettings {
  lastfmEnabled: boolean;
  lastfmApiKey: string;
  lastfmApiSecret: string;
  lastfmSessionKey: string;
  lastfmUsername: string;
  listenbrainzEnabled: boolean;
  listenbrainzToken: string;
  scrobbleCount: number;
}

interface ScrobblingState extends ScrobblingSettings {
  setLastfmEnabled: (enabled: boolean) => void;
  setLastfmCredentials: (patch: Partial<Pick<ScrobblingSettings, 'lastfmApiKey' | 'lastfmApiSecret' | 'lastfmSessionKey' | 'lastfmUsername'>>) => void;
  disconnectLastfm: () => void;
  setListenbrainzEnabled: (enabled: boolean) => void;
  setListenbrainzToken: (token: string) => void;
  bumpScrobbleCount: () => void;
}

const DEFAULTS: ScrobblingSettings = {
  lastfmEnabled: false,
  lastfmApiKey: '',
  lastfmApiSecret: '',
  lastfmSessionKey: '',
  lastfmUsername: '',
  listenbrainzEnabled: false,
  listenbrainzToken: '',
  scrobbleCount: 0,
};

function load(): ScrobblingSettings {
  try {
    if (typeof localStorage === 'undefined') return DEFAULTS;
    return { ...DEFAULTS, ...(JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<ScrobblingSettings>) };
  } catch {
    return DEFAULTS;
  }
}

function save(state: ScrobblingSettings): void {
  if (typeof localStorage === 'undefined') return;
  const {
    lastfmEnabled,
    lastfmApiKey,
    lastfmApiSecret,
    lastfmSessionKey,
    lastfmUsername,
    listenbrainzEnabled,
    listenbrainzToken,
    scrobbleCount,
  } = state;
  localStorage.setItem(
    STORAGE_KEY,
    JSON.stringify({
      lastfmEnabled,
      lastfmApiKey,
      lastfmApiSecret,
      lastfmSessionKey,
      lastfmUsername,
      listenbrainzEnabled,
      listenbrainzToken,
      scrobbleCount,
    }),
  );
}

export const useScrobbling = create<ScrobblingState>()((set, get) => ({
  ...load(),

  setLastfmEnabled(lastfmEnabled) {
    set({ lastfmEnabled });
    save(get());
  },

  setLastfmCredentials(patch) {
    set(patch);
    save(get());
  },

  disconnectLastfm() {
    set({ lastfmEnabled: false, lastfmSessionKey: '', lastfmUsername: '' });
    save(get());
  },

  setListenbrainzEnabled(listenbrainzEnabled) {
    set({ listenbrainzEnabled });
    save(get());
  },

  setListenbrainzToken(listenbrainzToken) {
    set({ listenbrainzToken: listenbrainzToken.trim() });
    save(get());
  },

  bumpScrobbleCount() {
    set((s) => ({ scrobbleCount: s.scrobbleCount + 1 }));
    save(get());
  },
}));

// ---- Pure TypeScript MD5 (RFC 1321) for Last.fm api_sig --------------------------------

const MD5_S = [
  7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
  5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
  4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
  6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
];

const MD5_K = Array.from({ length: 64 }, (_, i) => Math.floor(Math.abs(Math.sin(i + 1)) * 0x100000000) >>> 0);

export function md5(input: string): string {
  const bytes = new TextEncoder().encode(input);
  const bitLen = bytes.length * 8;
  const paddedLen = (((bytes.length + 8) >> 6) + 1) * 64;
  const buf = new Uint8Array(paddedLen);
  buf.set(bytes);
  buf[bytes.length] = 0x80;
  const view = new DataView(buf.buffer);
  view.setUint32(paddedLen - 8, bitLen >>> 0, true);
  view.setUint32(paddedLen - 4, Math.floor(bitLen / 0x100000000) >>> 0, true);

  let a0 = 0x67452301;
  let b0 = 0xefcdab89;
  let c0 = 0x98badcfe;
  let d0 = 0x10325476;

  for (let offset = 0; offset < paddedLen; offset += 64) {
    let A = a0;
    let B = b0;
    let C = c0;
    let D = d0;
    for (let i = 0; i < 64; i++) {
      let f = 0;
      let g = 0;
      if (i < 16) {
        f = (B & C) | (~B & D);
        g = i;
      } else if (i < 32) {
        f = (D & B) | (~D & C);
        g = (5 * i + 1) % 16;
      } else if (i < 48) {
        f = B ^ C ^ D;
        g = (3 * i + 5) % 16;
      } else {
        f = C ^ (B | ~D);
        g = (7 * i) % 16;
      }
      const word = view.getUint32(offset + g * 4, true);
      const sum = (A + f + MD5_K[i]! + word) >>> 0;
      const shift = MD5_S[i]!;
      const rotated = ((sum << shift) | (sum >>> (32 - shift))) >>> 0;
      A = D;
      D = C;
      C = B;
      B = (B + rotated) >>> 0;
    }
    a0 = (a0 + A) >>> 0;
    b0 = (b0 + B) >>> 0;
    c0 = (c0 + C) >>> 0;
    d0 = (d0 + D) >>> 0;
  }

  return [a0, b0, c0, d0]
    .map((n) => {
      let hex = '';
      for (let i = 0; i < 4; i++) hex += ((n >>> (i * 8)) & 0xff).toString(16).padStart(2, '0');
      return hex;
    })
    .join('');
}

export function signLastfmParams(params: Record<string, string>, secret: string): string {
  const keys = Object.keys(params)
    .filter((k) => k !== 'format' && k !== 'callback')
    .sort();
  const base = keys.map((k) => `${k}${params[k]}`).join('') + secret;
  return md5(base);
}

/** Last.fm / ListenBrainz threshold: scrobble after 50% of duration or 240s, minimum 30s. */
export function shouldScrobbleAt(listenedSec: number, durationSec?: number | null): boolean {
  if (listenedSec < 30) return false;
  if (!durationSec || !Number.isFinite(durationSec) || durationSec <= 0) return listenedSec >= 30;
  const threshold = Math.min(240, Math.max(30, durationSec * 0.5));
  return listenedSec >= threshold;
}

const LASTFM_ENDPOINT = 'https://ws.audioscrobbler.com/2.0/';
const LISTENBRAINZ_ENDPOINT = 'https://api.listenbrainz.org/1/submit-listens';

export async function lastfmGetMobileSession(
  apiKey: string,
  apiSecret: string,
  username: string,
  password: string,
): Promise<{ key: string; name: string }> {
  const params: Record<string, string> = {
    method: 'auth.getMobileSession',
    api_key: apiKey.trim(),
    username: username.trim(),
    password,
  };
  const api_sig = signLastfmParams(params, apiSecret.trim());
  const body = new URLSearchParams({ ...params, api_sig, format: 'json' });
  const res = await fetch(LASTFM_ENDPOINT, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body,
  });
  const json = (await res.json()) as { session?: { key: string; name: string }; message?: string };
  if (!res.ok || !json.session?.key) {
    throw new Error(json.message || `Last.fm auth failed (${res.status})`);
  }
  return json.session;
}

async function postLastfm(params: Record<string, string>, secret: string): Promise<void> {
  const api_sig = signLastfmParams(params, secret);
  const body = new URLSearchParams({ ...params, api_sig, format: 'json' });
  const res = await fetch(LASTFM_ENDPOINT, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body,
  });
  if (!res.ok) throw new Error(`Last.fm HTTP ${res.status}`);
}

export async function updateNowPlaying(track: ScrobbleTrackInfo): Promise<void> {
  if (!track.title || !track.artist) return;
  const state = useScrobbling.getState();

  const tasks: Promise<unknown>[] = [];
  if (state.lastfmEnabled && state.lastfmApiKey && state.lastfmApiSecret && state.lastfmSessionKey) {
    const params: Record<string, string> = {
      method: 'track.updateNowPlaying',
      api_key: state.lastfmApiKey,
      sk: state.lastfmSessionKey,
      artist: track.artist,
      track: track.title,
    };
    if (track.album) params.album = track.album;
    if (track.durationSec && track.durationSec > 0) params.duration = String(Math.round(track.durationSec));
    tasks.push(postLastfm(params, state.lastfmApiSecret));
  }

  if (state.listenbrainzEnabled && state.listenbrainzToken) {
    const metadata: Record<string, unknown> = {
      artist_name: track.artist,
      track_name: track.title,
    };
    if (track.album) metadata.release_name = track.album;
    if (track.durationSec && track.durationSec > 0) {
      metadata.additional_info = { duration_ms: Math.round(track.durationSec * 1000), media_player: 'BitChord' };
    }
    tasks.push(
      fetch(LISTENBRAINZ_ENDPOINT, {
        method: 'POST',
        headers: {
          Authorization: `Token ${state.listenbrainzToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          listen_type: 'playing_now',
          payload: [{ track_metadata: metadata }],
        }),
      }),
    );
  }

  await Promise.allSettled(tasks);
}

export async function submitScrobble(track: ScrobbleTrackInfo, timestampSec: number): Promise<boolean> {
  if (!track.title || !track.artist) return false;
  const state = useScrobbling.getState();
  let sent = false;

  const tasks: Promise<void>[] = [];
  if (state.lastfmEnabled && state.lastfmApiKey && state.lastfmApiSecret && state.lastfmSessionKey) {
    const params: Record<string, string> = {
      method: 'track.scrobble',
      api_key: state.lastfmApiKey,
      sk: state.lastfmSessionKey,
      artist: track.artist,
      track: track.title,
      timestamp: String(Math.floor(timestampSec)),
    };
    if (track.album) params.album = track.album;
    if (track.durationSec && track.durationSec > 0) params.duration = String(Math.round(track.durationSec));
    tasks.push(
      postLastfm(params, state.lastfmApiSecret).then(() => {
        sent = true;
      }),
    );
  }

  if (state.listenbrainzEnabled && state.listenbrainzToken) {
    const metadata: Record<string, unknown> = {
      artist_name: track.artist,
      track_name: track.title,
    };
    if (track.album) metadata.release_name = track.album;
    if (track.durationSec && track.durationSec > 0) {
      metadata.additional_info = { duration_ms: Math.round(track.durationSec * 1000), media_player: 'BitChord' };
    }
    tasks.push(
      fetch(LISTENBRAINZ_ENDPOINT, {
        method: 'POST',
        headers: {
          Authorization: `Token ${state.listenbrainzToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          listen_type: 'single',
          payload: [{ listened_at: Math.floor(timestampSec), track_metadata: metadata }],
        }),
      }).then((res) => {
        if (res.ok) sent = true;
      }),
    );
  }

  await Promise.allSettled(tasks);
  if (sent) useScrobbling.getState().bumpScrobbleCount();
  return sent;
}

/** Subscribes to playback and sends Now Playing + Scrobble events to Last.fm & ListenBrainz. */
/** Subscribes to playback and sends Now Playing + Scrobble events to Last.fm & ListenBrainz. */
export function startScrobbling(): () => void {
  if (typeof window === 'undefined') return () => {};
  let disposed = false;
  let unsub: (() => void) | null = null;
  let timer: number | null = null;
  let activeKey: string | null = null;
  let startedAtSec = 0;
  let maxPlayheadSec = 0;
  let scrobbled = false;

  void import('@/state/player').then(({ getPlayhead, usePlayer }) => {
    if (disposed) return;

    const syncTrack = () => {
      const { nowPlaying, status, queue, index } = usePlayer.getState();
      const scrobbleState = useScrobbling.getState();
      if (!scrobbleState.lastfmEnabled && !scrobbleState.listenbrainzEnabled) return;
      if (!nowPlaying) {
        activeKey = null;
        return;
      }
      const key = `${nowPlaying.videoId}:${index}`;
      if (key !== activeKey) {
        activeKey = key;
        startedAtSec = Math.floor(Date.now() / 1000);
        maxPlayheadSec = 0;
        scrobbled = false;
        const entry = queue[index];
        const info: ScrobbleTrackInfo = {
          videoId: nowPlaying.videoId,
          title: nowPlaying.title,
          artist: nowPlaying.artist,
          album: entry?.track.album?.name ?? null,
          durationSec: nowPlaying.durationSec,
        };
        if (status === 'playing') void updateNowPlaying(info);
      }
    };

    unsub = usePlayer.subscribe((s, prev) => {
      if (s.nowPlaying?.videoId !== prev.nowPlaying?.videoId || s.index !== prev.index || s.status !== prev.status) {
        syncTrack();
      }
    });

    timer = window.setInterval(() => {
      const { nowPlaying, status, queue, index } = usePlayer.getState();
      const scrobbleState = useScrobbling.getState();
      if ((!scrobbleState.lastfmEnabled && !scrobbleState.listenbrainzEnabled) || !nowPlaying || status !== 'playing' || scrobbled) {
        return;
      }
      const playhead = getPlayhead();
      if (playhead && Number.isFinite(playhead.sec)) {
        maxPlayheadSec = Math.max(maxPlayheadSec, playhead.sec);
      }
      if (shouldScrobbleAt(maxPlayheadSec, nowPlaying.durationSec)) {
        scrobbled = true;
        const entry = queue[index];
        void submitScrobble(
          {
            videoId: nowPlaying.videoId,
            title: nowPlaying.title,
            artist: nowPlaying.artist,
            album: entry?.track.album?.name ?? null,
            durationSec: nowPlaying.durationSec,
          },
          startedAtSec || Math.floor(Date.now() / 1000),
        );
      }
    }, 2000);
  });

  return () => {
    disposed = true;
    unsub?.();
    if (timer !== null) window.clearInterval(timer);
  };
}
