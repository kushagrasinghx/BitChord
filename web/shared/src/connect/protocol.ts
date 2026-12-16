/**
 * BitChord Connect: the phone and the desktop app on the same network, one
 * playing and the other its remote. The Kotlin half is
 * app/src/main/java/com/music/bitchord/connect/ConnectProtocol.kt; the two are
 * kept field for field, and the crypto (web/desktop/src/connect/crypto.ts,
 * ConnectCrypto.kt) byte for byte.
 *
 * The phone listens, the desktop dials: see the Kotlin file for the handshake.
 */

export const CONNECT_VERSION = 1;
export const CONNECT_SERVICE = '_bitchord._tcp';
export const CONNECT_DEFAULT_PORT = 47231;
export const CONNECT_PATH = '/connect';
export const QUEUE_AHEAD = 150;
export const QUEUE_BEHIND = 20;

export type Repeat = 'off' | 'all' | 'one';
export type DeviceForm = 'phone' | 'tablet' | 'laptop' | 'desktop';

export interface Hello {
  t: 'hello';
  v: number;
  id: string;
  name: string;
  platform: string;
  form: DeviceForm | string;
  app: string;
  /** Base64, 16 bytes. */
  nonce: string;
  /** Listener only: it holds a pairing key for the dialler. */
  known?: boolean;
}

export interface PairOffer {
  t: 'pair';
  /** Base64 X9.62 uncompressed P-256 point. */
  pub: string;
}

export interface Ready {
  t: 'ready';
  name?: string;
}

export interface ConnectError {
  t: 'error';
  code: 'declined' | 'busy' | 'version' | 'unplayable' | 'unpaired' | string;
  message?: string;
}

export interface Ping {
  t: 'ping';
  at: number;
}

export interface Pong {
  t: 'pong';
  at: number;
}

/** A track either side can play; `id` is a YouTube video id when the desktop is to play it. */
export interface ConnectTrack {
  id: string;
  title: string;
  artist?: string;
  artistId?: string;
  album?: string;
  albumId?: string;
  durationMs?: number;
  thumbnail?: string;
  explicit?: boolean;
  video?: boolean;
}

export interface State {
  t: 'state';
  /** Something is loaded and this device is the one playing it. */
  active: boolean;
  playing: boolean;
  buffering?: boolean;
  ended?: boolean;
  track?: ConnectTrack;
  /** As of the moment the frame was sent. */
  positionMs: number;
  durationMs: number;
  /** 0..1. */
  volume: number;
  repeat: Repeat;
  shuffle: boolean;
  /** How fast the track's own clock runs: 1, except while automix tempo-matches. Older phones leave it out. */
  rate?: number;
}

export interface Queue {
  t: 'queue';
  /** A window of the queue; `index` is the playing track's place in it. */
  tracks: ConnectTrack[];
  index: number;
}

/** "Play this here": the sender stops being the speaker and becomes the remote. */
export interface Load {
  t: 'load';
  tracks: ConnectTrack[];
  index: number;
  positionMs: number;
  playing: boolean;
  repeat?: Repeat;
  shuffle?: boolean;
}

export type ControlAction = 'play' | 'pause' | 'seek' | 'next' | 'previous' | 'jump' | 'volume' | 'repeat' | 'shuffle' | 'autoplay' | 'stop';

export interface Control {
  t: 'control';
  action: ControlAction;
  positionMs?: number;
  /** jump: the track's id, as the last Queue listed it. */
  id?: string;
  /** jump: its place in that Queue. */
  index?: number;
  /** volume: 0..1. */
  volume?: number;
  repeat?: Repeat;
  /** shuffle: on or off. */
  shuffle?: boolean;
  /** autoplay: AutoPlay on or off; a setting both devices share, sent whenever either changes it. */
  autoplay?: boolean;
}

/** The sender has taken the music back; the receiver stops being the speaker. */
export interface Release {
  t: 'release';
  stop?: boolean;
}

export interface DeviceInfo {
  t: 'device';
  name: string;
}

export interface AddonsRequest {
  t: 'addonsRequest';
}

export interface ConnectAddon {
  /** Can carry its user's token: only ever sent sealed. */
  url: string;
  name: string;
  /** addon, or module (a source only the phone can run). */
  kind?: 'addon' | 'module' | string;
}

export interface Addons {
  t: 'addons';
  addons: ConnectAddon[];
}

/** A song liked or unliked on one device, so the other's star follows at once. */
export interface Favorite {
  t: 'favorite';
  id: string;
  liked: boolean;
}

/** The computer asking the phone for a track's lyrics, so only one device looks them up. */
export interface LyricsRequest {
  t: 'lyricsRequest';
  id: string;
  title: string;
  artist: string;
  durationMs: number;
  album?: string | null;
}

export interface WireLyricLine {
  timeMs: number;
  text: string;
  words: { startMs: number; endMs: number; text: string; syllables: { startMs: number; endMs: number; startChar: number; endChar: number }[] }[];
  sungUntilMs: number | null;
  background: WireLyricLine | null;
  alignment: 'start' | 'end';
}

/** The phone's answer: found false is "none anywhere". */
export interface LyricsAnswer {
  t: 'lyrics';
  id: string;
  found: boolean;
  source?: string | null;
  label?: string | null;
  lines?: WireLyricLine[];
}

export type HandshakeMessage = Hello | PairOffer | ConnectError;
export type SessionMessage =
  | Ready
  | ConnectError
  | Ping
  | Pong
  | State
  | Queue
  | Load
  | Control
  | Release
  | DeviceInfo
  | AddonsRequest
  | Addons
  | Favorite
  | LyricsRequest
  | LyricsAnswer;

/** A YouTube video id: the only kind of track the desktop app can play. */
export const isPortable = (id: string) => /^[A-Za-z0-9_-]{11}$/.test(id);

// ---- What the desktop's main process tells its page ------------------------------------

/** A phone the desktop knows of: paired, found on the network, or both. */
export interface ConnectDevice {
  id: string;
  name: string;
  platform: string;
  form: string;
  paired: boolean;
  /** A session is up right now. */
  connected: boolean;
  /** What it last said it is playing; null until it says. */
  state: State | null;
  /** Date.now() when `state` arrived, to run its playhead on from. */
  stateAt: number;
  queue: Queue | null;
  addons: ConnectAddon[] | null;
}

/** A pairing in progress, started from this desktop. */
export interface ConnectPairing {
  deviceId: string;
  name: string;
  /** Six digits once both sides have their keys; null while connecting. */
  code: string | null;
  status: 'connecting' | 'waiting' | 'paired' | 'declined' | 'failed';
  message?: string;
}

export interface ConnectSnapshot {
  enabled: boolean;
  /** This desktop's own name, as phones list it. */
  name: string;
  form: DeviceForm;
  devices: ConnectDevice[];
  pairing: ConnectPairing | null;
}

/** What the page receives as it happens, beyond a fresh snapshot. */
export type ConnectEvent =
  | { kind: 'snapshot'; snapshot: ConnectSnapshot }
  | { kind: 'message'; from: string; message: SessionMessage };
