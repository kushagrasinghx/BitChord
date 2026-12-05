/**
 * Discord Rich Presence through the Discord desktop app's local socket
 * (\\.\pipe\discord-ipc-N), as BitChord's own Discord application
 * (shared/.../DiscordApplication.kt). No token and no sign-in: if the Discord
 * app is running, the presence shows on whoever is signed in there.
 *
 * Serves the page's `discord.*` bridge methods in place of the extension's
 * token-based gateway.
 */
import { connect, type Socket } from 'node:net';

const CLIENT_ID = '1543679166967193620';
const PROJECT_URL = 'https://github.com/kushagrasinghx/BitChord';
const DEFAULT_BUTTON_1 = 'Listen on YouTube Music';
const DEFAULT_BUTTON_2 = 'Visit BitChord';
const ACTIVITY_TYPES = { playing: 0, listening: 2, watching: 3, competing: 5 } as const;
const RETRY_MS = 15_000;

interface Track {
  videoId: string;
  title: string;
  artist: string;
  album: string | null;
  artworkUrl: string | null;
  positionMs: number;
  durationMs: number;
  playbackRate: number;
}
interface Options {
  activityType: keyof typeof ACTIVITY_TYPES;
  useDetails: boolean;
  activityName: string;
  button1Text: string;
  button1Visible: boolean;
  button2Text: string;
  button2Visible: boolean;
}
export interface DiscordState {
  available: boolean;
  connected: boolean;
  enabled: boolean;
  user: { name: string; username: string; avatarUrl: string | null } | null;
  gateway: 'off' | 'connecting' | 'ready' | 'error';
  problem: string | null;
}

const pipePath = (n: number) => (process.platform === 'win32' ? `\\\\?\\pipe\\discord-ipc-${n}` : `${process.env.XDG_RUNTIME_DIR ?? process.env.TMPDIR ?? '/tmp'}/discord-ipc-${n}`);

function frame(op: number, payload: unknown): Buffer {
  const json = Buffer.from(JSON.stringify(payload));
  const header = Buffer.alloc(8);
  header.writeInt32LE(op, 0);
  header.writeInt32LE(json.length, 4);
  return Buffer.concat([header, json]);
}

const resolve = (text: string, t: Track) =>
  text.replaceAll('{song_name}', t.title).replaceAll('{artist_name}', t.artist).replaceAll('{album_name}', t.album ?? '');

export class DiscordRpc {
  private socket: Socket | null = null;
  private status: DiscordState['gateway'] = 'off';
  private problem: string | null = null;
  private user: DiscordState['user'] = null;
  private retry: NodeJS.Timeout | undefined;
  private last: { track: Track | null; options: Options } | null = null;
  private nonce = 0;

  constructor(
    private enabled: boolean,
    private readonly onState: (state: DiscordState) => void,
    private readonly saveEnabled: (on: boolean) => void,
  ) {
    if (enabled) this.open();
  }

  state(): DiscordState {
    return {
      available: true,
      connected: this.status === 'ready',
      enabled: this.enabled,
      user: this.user,
      gateway: this.status,
      problem: this.problem,
    };
  }

  setEnabled(on: boolean): DiscordState {
    this.enabled = on;
    this.saveEnabled(on);
    if (on) this.open();
    else this.close();
    this.announce();
    return this.state();
  }

  /** "Connect": there's nothing to sign in to, so it just (re)tries the local Discord app. */
  connectNow(): void {
    this.enabled = true;
    this.saveEnabled(true);
    this.close();
    this.open();
  }

  setPresence(track: Track | null, options: Options): void {
    this.last = { track, options };
    this.send();
  }

  private announce(): void {
    this.onState(this.state());
  }

  private setStatus(status: DiscordState['gateway'], problem: string | null = null): void {
    this.status = status;
    this.problem = problem;
    this.announce();
  }

  private open(n = 0): void {
    if (!this.enabled || this.socket) return;
    clearTimeout(this.retry);
    if (n === 0) this.setStatus('connecting');
    const socket = connect(pipePath(n));
    let buffer = Buffer.alloc(0);
    socket.once('connect', () => {
      this.socket = socket;
      socket.write(frame(0, { v: 1, client_id: CLIENT_ID }));
    });
    socket.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      while (buffer.length >= 8) {
        const op = buffer.readInt32LE(0);
        const len = buffer.readInt32LE(4);
        if (buffer.length < 8 + len) break;
        const body = JSON.parse(buffer.subarray(8, 8 + len).toString('utf8'));
        buffer = buffer.subarray(8 + len);
        this.onFrame(op, body);
      }
    });
    socket.on('error', () => {
      if (this.socket !== socket) {
        // This pipe number isn't there; try the next one Discord may use.
        if (n < 9) return this.open(n + 1);
        this.setStatus('error', 'The Discord app isn’t running. Open Discord and BitChord will connect.');
        this.retry = setTimeout(() => this.open(), RETRY_MS);
      }
    });
    socket.on('close', () => {
      if (this.socket !== socket) return;
      this.socket = null;
      this.user = null;
      if (!this.enabled) return this.setStatus('off');
      this.setStatus('error', 'Lost the Discord app. Retrying…');
      this.retry = setTimeout(() => this.open(), RETRY_MS);
    });
  }

  private onFrame(op: number, body: any): void {
    if (op === 1 && body.evt === 'READY') {
      const u = body.data?.user;
      this.user = u
        ? {
            name: u.global_name || u.username,
            username: u.username,
            avatarUrl: u.avatar ? `https://cdn.discordapp.com/avatars/${u.id}/${u.avatar}.png?size=128` : null,
          }
        : null;
      this.setStatus('ready');
      this.send();
    } else if (op === 1 && body.evt === 'ERROR') {
      console.warn('BitChord: Discord RPC error', body.data);
    } else if (op === 2) {
      this.socket?.destroy();
    } else if (op === 3) {
      this.socket?.write(frame(4, body));
    }
  }

  private close(): void {
    clearTimeout(this.retry);
    const socket = this.socket;
    this.socket = null;
    this.user = null;
    socket?.destroy();
    this.status = 'off';
  }

  private send(): void {
    if (!this.socket || this.status !== 'ready' || !this.last) return;
    const { track, options } = this.last;
    let activity: object | null = null;
    if (track) {
      const now = Date.now();
      const rate = track.playbackRate > 0 ? track.playbackRate : 1;
      const watchUrl = `https://music.youtube.com/watch?v=${track.videoId}`;
      const buttons: { label: string; url: string }[] = [];
      if (options.button1Visible) buttons.push({ label: resolve(options.button1Text || DEFAULT_BUTTON_1, track).slice(0, 32), url: watchUrl });
      if (options.button2Visible) buttons.push({ label: resolve(options.button2Text || DEFAULT_BUTTON_2, track).slice(0, 32), url: PROJECT_URL });
      activity = {
        ...(options.activityName.trim() && { name: options.activityName.trim() }),
        type: ACTIVITY_TYPES[options.activityType] ?? 2,
        status_display_type: options.useDetails ? 2 : 1,
        details: (rate !== 1 ? `${track.title} [${rate.toFixed(2)}x]` : track.title).slice(0, 128).padEnd(2, ' '),
        details_url: watchUrl,
        state: track.artist.slice(0, 128).padEnd(2, ' '),
        timestamps: {
          start: Math.round(now - track.positionMs / rate),
          end: Math.round(now + Math.max(0, track.durationMs - track.positionMs) / rate),
        },
        assets: {
          ...(track.artworkUrl?.startsWith('http') && { large_image: track.artworkUrl }),
          ...(track.album && { large_text: track.album.slice(0, 128).padEnd(2, ' ') }),
        },
        ...(buttons.length && { buttons }),
        instance: false,
      };
    }
    this.socket.write(frame(1, { cmd: 'SET_ACTIVITY', args: { pid: process.pid, activity }, nonce: String(++this.nonce) }));
  }
}
