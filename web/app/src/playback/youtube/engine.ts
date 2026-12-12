import { collectGarbage } from '@/lib/gc';
import { SabrStreamingAdapter } from 'googlevideo/sabr-streaming-adapter';
import { buildSabrFormat } from 'googlevideo/utils';
import shaka from 'shaka-player/dist/shaka-player.compiled';
import { Constants, Utils, YT, type Innertube } from 'youtubei.js/web';
import { getOfflineTrackBlobUrl, type OfflineTrackMeta } from '../offlineCache';
import {
  getLocalTrackBlobUrl,
  getWebDavStreamUrl,
  isLocalVideoId,
  isWebDavVideoId,
  type LocalTrackRecord,
  type WebDavTrackRecord,
} from '../localLibrary';
import { timed, trackLog } from '../trackLog';
import { botguard } from './botguard';
import { config } from '@/config';
import { getBridge } from '@/extension/bridge';
import { ytAuthSnapshot } from '@/extension/useYtAuth';
import { isLossless, summary } from '@/addons/format';
import { mimeTypeFor, MEDIA_SCHEME, proxied } from '@/addons/media';
import { addonStreamFor, clearAddonLookups, isAddonKey, streamForKey, type ResolvedAddonStream } from '@/addons/resolve';
import { activeAddons, ensureAddonsLoaded, lengthSlackSec, useAddons } from '@/addons/store';
import {
  allowUpgrades,
  beginUpgrade,
  endUpgrade,
  isPinned,
  noteNothingBetter,
  pin,
  refuseUpgrades,
  sameRecording,
  targetDuration,
  unpin,
  upgradesRefused,
  useUpgrades,
  worthSwapping,
} from '@/addons/upgrade';
import { getInnertube, getSignedInnertube } from './innertube';
import { premiumRouteActive } from './premium';
import {
  CLIENT_ATTEMPTS,
  usesWebPo,
  excludeClient,
  playerRequest,
  resolveInvidiousAudio,
  resolvePlayer,
  UnplayableError,
  type InvidiousAudioResult,
  type PlayerClientName,
  type ResolvedPlayer,
} from './resolver';
import { ShakaPlayerAdapter } from './ShakaPlayerAdapter';

/** What the engine knows about the track it loaded. */
export interface LoadedTrack {
  videoId: string;
  title: string;
  author: string;
  durationSec: number;
  /** Largest first. */
  thumbnails: { url: string; width: number; height: number }[];
  /** The YouTube client it streams through, or the addon's name. */
  client: PlayerClientName | string;
  /** Set when an addon serves the audio rather than YouTube. */
  addon: { configId: string; name: string } | null;
  /** The audio format actually selected, e.g. "251 opus 140kbps". */
  format: string;
  /** The same, field by field, for stats for nerds. */
  stream: StreamStats;
  loudnessDb: number | null;
}

/** What stats for nerds shows about the audio stream (the phone's NerdStats.Snapshot). */
export interface StreamStats {
  /** "Opus", "AAC". */
  codec: string | null;
  itag: string | null;
  bitrateKbps: number | null;
  sampleRateHz: number | null;
  channels: number | null;
  /** Lossless addon streams say it; YouTube's never do. */
  bitDepth?: number | null;
  /** "direct" (googlevideo URLs, by range), "SABR", or an addon's own stream. */
  mode: 'direct' | 'SABR' | 'addon';
}

/** What the queue knows about a track: enough to find it on an addon. */
export interface TrackMeta {
  title: string;
  artist: string;
  album: string | null;
  durationSec: number | null;
  artworkUrl: string | null;
}

/**
 * With Direct Source Stream on, how long a track waits for the addons before
 * it starts on YouTube (DirectSourceGate.LOOKUP_TIMEOUT_MS). A limit on the
 * wait, not the lookup: it runs on, and swaps in if it lands later.
 */
const LOOKUP_TIMEOUT_MS = 15_000;

export interface LoadOptions {
  startSec?: number;
  autoplay?: boolean;
  /** The queue's metadata for a YouTube Music track: what its addon copy is looked for with. */
  meta?: TrackMeta | null;
  /** In a Listen Together party: Direct Source Stream stays off, as on the phone, so a sync never waits on an addon. */
  inParty?: boolean;
  /** YouTube's own copy only: a revert, or a substitute that broke. */
  youtubeOnly?: boolean;
  /** A music video, heard for its own audio: no addon stands in for it, then or later. */
  isVideo?: boolean;
  /** Start YouTube immediately (used for AutoMix/Crossfade back-deck preloads so slow addons never stall transitions). */
  youtubeFirst?: boolean;
}

/** One track's addon lookup, shared between the start of playback and its second look. */
interface Lookup {
  promise: Promise<ResolvedAddonStream | null>;
  settled: boolean;
  value: ResolvedAddonStream | null;
}

const targetOf = (meta: TrackMeta) => ({ title: meta.title, artist: meta.artist, album: meta.album, durationSec: meta.durationSec });

/** A music video's picture: a video-only DASH manifest over the same response's direct URLs. */
export interface VideoStream {
  videoId: string;
  manifest: string;
  /** Width over height of the largest rendition, e.g. 16/9. */
  aspect: number;
  /** Every height the response offers, largest first: what the quality switcher lists. */
  heights: number[];
}

/**
 * A square picture is YouTube's art track (a song): the album artwork as a
 * still video. Only a wider picture is a music video worth playing.
 */
const MIN_VIDEO_ASPECT = 1.2;

export type SourceMergeResult = 'merged' | 'cancelled' | 'unavailable' | 'failed';

export class SupersededError extends Error {
  override readonly name = 'SupersededError';
}

/** How long to wait before re-asking after the server sent no media (its backoffs measured 0-2s). */
const RETRY_STREAMING_SECONDS = 2;

/** Waiting longer than this for the first audio means the client's stream isn't going to start. */
const FIRST_AUDIO_TIMEOUT_MS = 15_000;

/**
 * YouTube playback in the browser (prompt §5.2): a player request through
 * YouTube.js, then audio only through Shaka, from the response's direct URLs
 * when it has them (VISIONOS does, and that's what plays; see
 * web/docs/youtube-playback.md) and over SABR through googlevideo otherwise.
 *
 * One engine, one `<audio>` element. Loading a new track supersedes whatever
 * was loading before. A client that fails to stream is excluded for the track
 * and the next one in the walk is tried, at the same position.
 */
export class YouTubeEngine {
  readonly audio: HTMLAudioElement;
  private player: shaka.Player | null = null;
  private adapter: SabrStreamingAdapter | null = null;
  private yt: Innertube | null = null;
  private generation = 0;
  private loading = false;
  private current: { videoId: string; client: PlayerClientName; signed: boolean } | null = null;
  /** The response the playing track streams from, when it has direct URLs; the video picture comes from it too. */
  private direct: ResolvedPlayer | null = null;
  /** An addon stream is loaded: Shaka's requests go through bitchord-media:// (addons/media.ts). */
  private proxyMedia = false;
  /** The addon stream playing, for recovering from its failure. */
  private addonPlaying: { key: string; meta: TrackMeta | null; retried: boolean } | null = null;
  /** Live radio or WebDAV stream playing directly on <audio>, for bounded mid-playback recovery. */
  private directStream: { videoId: string; meta: TrackMeta | null; retried: boolean } | null = null;
  /** A YouTube Music track playing YouTube's own copy: what a second look searches with, and the bitrate it has to beat. */
  private onYouTube: { videoId: string; meta: TrackMeta; kbps: number | null } | null = null;
  /** Stops the loaded track's addon lookup and second look; a new load, a stop, or a revert ends them. */
  private trackAbort: AbortController | null = null;
  private preferredCodecs: string[];
  private stallTimer: number | null = null;
  private stallEscalationTimer: number | null = null;
  private lastPausedAt: number | null = null;

  /** Raised when a track can't be played at all, after every fallback. */
  onFatal: (videoId: string, message: string, permanent: boolean) => void = () => {};
  /** Raised when the engine moved a track to another client mid-playback. */
  onRecovered: (track: LoadedTrack) => void = () => {};
  /** Optional dual-deck equal-power crossfade hook for upgrading seamlessly from normal to lossless. */
  onMergeSource: ((videoId: string, meta: TrackMeta, stream: ResolvedAddonStream) => Promise<SourceMergeResult>) | null = null;

  constructor(audio: HTMLAudioElement) {
    this.audio = audio;
    // Opus (itag 251) when the browser can decode it in MSE, AAC (140)
    // otherwise, which is Safari: unsupported, but it must not crash.
    const opus = typeof MediaSource !== 'undefined' && MediaSource.isTypeSupported('audio/webm; codecs="opus"');
    this.preferredCodecs = opus ? ['opus', 'mp4a'] : ['mp4a'];
    audio.addEventListener('waiting', () => this.armStallWatchdog());
    audio.addEventListener('playing', () => {
      this.clearStallWatchdog();
      this.lastPausedAt = null;
    });
    audio.addEventListener('canplay', () => this.clearStallWatchdog());
    audio.addEventListener('pause', () => {
      this.clearStallWatchdog();
      this.lastPausedAt = Date.now();
    });
    audio.addEventListener('error', () => {
      if (this.loading) return;
      const msg = audio.error?.message || `MediaError ${audio.error?.code ?? 'unknown'}`;
      if (this.addonPlaying) {
        this.recoverAddon(
          new shaka.util.Error(shaka.util.Error.Severity.CRITICAL, shaka.util.Error.Category.MEDIA, shaka.util.Error.Code.MEDIA_SOURCE_OPERATION_FAILED, msg),
        );
      } else if (this.directStream) {
        this.recoverDirectStream(msg);
      }
    });
  }

  private async ensurePlayer(): Promise<shaka.Player> {
    if (this.player) return this.player;
    shaka.polyfill.installAll();
    if (!shaka.Player.isBrowserSupported()) throw new Error('This browser can’t play YouTube streams (no Media Source Extensions)');
    const player = new shaka.Player();
    player.configure({
      manifest: { disableVideo: true, disableText: true, disableThumbnails: true },
      abr: { enabled: false },
      preferredAudioCodecs: this.preferredCodecs,
      // Based on Kira's streaming settings, with one measured change.
      //
      // The SABR server paces delivery and answers requests past what it's
      // willing to send with no media; Shaka treats those as failures. Kira
      // lets Shaka retry them (8 attempts, exponential backoff), but a Shaka
      // retry re-sends the same request object, and googlevideo builds the
      // SABR body once, in a request filter. So every retry replays a stale
      // body: the old player time and the cold-start PO token minted before
      // the real one was ready (measured: retries a minute later still carried
      // the body built at 0.4s). With no Shaka-level retries, the failure
      // callback restarts streaming instead, which builds a fresh request.
      streaming: {
        bufferingGoal: 45,
        rebufferingGoal: 0.01,
        bufferBehind: 30,
        retryParameters: { maxAttempts: 1, baseDelay: 1000, backoffFactor: 1, fuzzFactor: 0.5, timeout: 30_000 },
        // A refusal is handled by moving to the next client (onShakaError);
        // retrying it would only collect more 403s.
        failureCallback: (error: shaka.util.Error) => {
          if (!isRefusal(error)) player.retryStreaming(RETRY_STREAMING_SECONDS);
        },
      },
    });
    await player.attach(this.audio);
    // Addon media goes through the desktop app (addons/media.ts); YouTube's never does.
    player.getNetworkingEngine()?.registerRequestFilter((_type, request) => {
      if (this.proxyMedia) request.uris = request.uris.map((u) => proxied(u));
    });
    player.addEventListener('error', (event) => this.onShakaError((event as unknown as { detail: shaka.util.Error }).detail));
    this.player = player;
    return player;
  }

  /** Pays the cold costs before the first tap (InnerTubeXResolver.warm): the session, the player script, BotGuard. */
  async warm(): Promise<void> {
    this.yt ??= await getInnertube();
    await botguard.init().catch((error: unknown) => trackLog.w(`BotGuard warm-up failed: ${String(error)}`));
  }

  /**
   * Loads [videoId] and starts it at [startSec]. Resolves once audio is
   * actually flowing; rejects with [UnplayableError] for a settled "no",
   * [SupersededError] if another load replaced this one.
   */
  async load(
    videoId: string,
    { startSec = 0, autoplay = true, meta = null, inParty = false, youtubeOnly = false, isVideo = false, youtubeFirst = false }: LoadOptions = {},
  ): Promise<LoadedTrack> {
    const generation = ++this.generation;
    this.loading = true;
    this.abandonTrack();
    const started = performance.now();
    trackLog.i(`loading at ${startSec.toFixed(1)}s`, videoId);
    try {
      if (isLocalVideoId(videoId)) {
        const local = await getLocalTrackBlobUrl(videoId);
        this.checkCurrent(generation);
        if (!local) throw new UnplayableError('Local audio file not found');
        return await this.startLocalStream(local.url, local.meta, startSec, autoplay, generation);
      }
      if (isWebDavVideoId(videoId)) {
        const dav = getWebDavStreamUrl(videoId);
        this.checkCurrent(generation);
        if (!dav) throw new UnplayableError('WebDAV track not found');
        return await this.startWebDavStream(dav.url, dav.meta, startSec, autoplay, generation);
      }
      if (videoId.startsWith('radio:')) {
        const rawRadio = decodeURIComponent(videoId.slice('radio:'.length));
        const urlMatch = /(https?:\/\/.+)$/i.exec(rawRadio);
        const streamUrl = urlMatch ? urlMatch[1]! : rawRadio;
        return await this.startRadioStream(videoId, streamUrl, meta, startSec, autoplay, generation);
      }
      const offline = await getOfflineTrackBlobUrl(videoId);
      this.checkCurrent(generation);
      if (offline && typeof navigator !== 'undefined' && !navigator.onLine) {
        return await this.startOfflineStream(offline.url, offline.meta, startSec, autoplay, generation);
      }
      const player = await this.ensurePlayer();
      // An addon row the listener picked: its own stream, nothing else to fall back to.
      if (isAddonKey(videoId)) {
        const resolved = await timed('addon stream', videoId, () => streamForKey(videoId));
        this.checkCurrent(generation);
        if (!resolved) throw new UnplayableError('The addon has no stream for this track');
        return await this.startAddonStream(player, videoId, resolved, meta, startSec, autoplay, generation);
      }
      // A YouTube Music track: its addon copy is looked for from the start
      // (SourceResolver). A track put back on YouTube's own copy isn't.
      const lookup = meta && config.desktop && !youtubeOnly && !isVideo && !isPinned(videoId) ? this.lookUp(meta, youtubeFirst ? 4_000 : undefined) : null;
      const direct = !youtubeFirst && useAddons.getState().directSourceStream && !inParty;
      let addonFailed = false;
      if (lookup && meta && direct) {
        // Direct Source Stream: the addons are waited for, and YouTube is the fallback.
        const resolved = await Promise.race([lookup.promise, sleep(LOOKUP_TIMEOUT_MS).then(() => null)]);
        this.checkCurrent(generation);
        if (resolved) {
          const fromAddon = await this.playAddon(player, videoId, resolved, meta, startSec, autoplay, generation, started);
          if (fromAddon) return fromAddon;
          addonFailed = true;
        } else if (!lookup.settled) {
          trackLog.w(`no addon answered within ${LOOKUP_TIMEOUT_MS / 1000}s; starting on YouTube, still looking`, videoId);
        }
      }
      this.proxyMedia = false;
      this.addonPlaying = null;
      this.yt ??= await timed('InnerTube session', videoId, getInnertube);
      void botguard.init().catch((error: unknown) => trackLog.w(`BotGuard init failed: ${String(error)}`, videoId));

      const skip = new Set<PlayerClientName>();
      let lastError: unknown = null;
      let yt = this.yt;
      let signed = false;
      // YouTube Premium audio: only a signed-in session is offered itag 774
      // (~256 kbps Opus), so ask as the signed-in user first. If that route
      // can't play the track, the anonymous one still can.
      let premiumRoute = premiumRouteActive();
      if (premiumRoute) {
        trackLog.i('YouTube Premium audio: asking signed in', videoId);
        yt = await timed('signed-in InnerTube session', videoId, getSignedInnertube);
        signed = true;
      }
      const leavePremiumRoute = (why: string) => {
        trackLog.w(`YouTube Premium route failed (${why}); asking anonymously`, videoId);
        premiumRoute = false;
        yt = this.yt!;
        signed = false;
        skip.clear();
      };
      for (let attempt = 0; attempt < CLIENT_ATTEMPTS; attempt++) {
        let resolved: ResolvedPlayer;
        try {
          resolved = await timed('player request', videoId, () => resolvePlayer(yt, videoId, skip, signed));
        } catch (error) {
          if (premiumRoute) {
            leavePremiumRoute(describe(error));
            attempt = -1;
            continue;
          }
          // An age gate is a verdict on the visitor, not the track: ask again
          // as the signed-in user, through the extension (prompt §5.3).
          if (!(error instanceof UnplayableError && error.ageGated) || signed || !ytAuthSnapshot().signedIn) throw error;
          trackLog.i('age-restricted; asking again signed in', videoId);
          yt = await timed('signed-in InnerTube session', videoId, getSignedInnertube);
          signed = true;
          skip.clear();
          attempt = -1;
          continue;
        }
        this.checkCurrent(generation);
        // Direct Source Stream off: whichever answered first plays. An addon
        // that already has the track beats YouTube to the first note.
        if (lookup && meta && !direct && !addonFailed && lookup.value) {
          const fromAddon = await this.playAddon(player, videoId, lookup.value, meta, startSec, autoplay, generation, started);
          if (fromAddon) return fromAddon;
          addonFailed = true;
        }
        try {
          const track = await this.startStream(player, resolved, startSec, autoplay, generation);
          trackLog.i(
            `playing via ${track.client}, ${track.format}, first audio after ${Math.round(performance.now() - started)}ms`,
            videoId,
          );
          if (meta && config.desktop && !isVideo) {
            this.onYouTube = { videoId, meta, kbps: track.stream.bitrateKbps };
            // Started on less than an addon may have: the second look, with the lookup still running handed over.
            if (lookup && !addonFailed && !youtubeFirst) void this.secondLook(videoId, meta, track.stream.bitrateKbps, lookup.promise, false);
          }
          return track;
        } catch (error) {
          if (error instanceof SupersededError) throw error;
          lastError = error;
          skip.add(resolved.client);
          excludeClient(videoId, resolved.client, `streaming failed: ${describe(error)}`, resolved.signed);
          if (premiumRoute && attempt === CLIENT_ATTEMPTS - 1) {
            leavePremiumRoute(describe(error));
            attempt = -1;
          }
        }
      }
      const invidious = await resolveInvidiousAudio(videoId).catch(() => null);
      this.checkCurrent(generation);
      if (invidious) {
        return await this.startInvidiousStream(videoId, invidious, startSec, autoplay, generation);
      }
      if (config.desktop) {
        const ytDlp = await getBridge()
          ?.call('yt.resolveFallback', { videoId }, { timeoutMs: 16_000 })
          .catch(() => null);
        this.checkCurrent(generation);
        if (ytDlp?.url) {
          trackLog.i('playing via yt-dlp desktop fallback', videoId);
          return await this.startInvidiousStream(
            videoId,
            {
              url: ytDlp.url,
              title: ytDlp.title || meta?.title || '',
              author: ytDlp.author || meta?.artist || '',
              durationSec: ytDlp.durationSec || meta?.durationSec || 0,
              codec: ytDlp.codec,
              bitrateKbps: ytDlp.bitrateKbps,
              instance: 'yt-dlp',
            },
            startSec,
            autoplay,
            generation,
          );
        }
      }
      if (offline) {
        trackLog.w('network playback failed; falling back to offline cache', videoId);
        return await this.startOfflineStream(offline.url, offline.meta, startSec, autoplay, generation);
      }
      throw lastError instanceof Error ? lastError : new Error('No YouTube client could stream this track');
    } catch (error) {
      if (!(error instanceof SupersededError)) {
        const offline = await getOfflineTrackBlobUrl(videoId).catch(() => null);
        if (offline && generation === this.generation) {
          return await this.startOfflineStream(offline.url, offline.meta, startSec, autoplay, generation);
        }
        trackLog.e(`load failed: ${describe(error)}`, videoId);
      }
      throw error;
    } finally {
      if (generation === this.generation) this.loading = false;
    }
  }

  private async startRadioStream(
    videoId: string,
    streamUrl: string,
    meta: TrackMeta | null,
    _startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.onYouTube = null;
    this.directStream = { videoId, meta, retried: this.directStream?.videoId === videoId ? this.directStream.retried : false };

    this.audio.src = config.desktop && streamUrl.startsWith('https://') ? proxied(streamUrl) : streamUrl;
    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);
    trackLog.i(`playing live radio stream (${meta?.title ?? streamUrl})`, videoId);
    return {
      videoId,
      title: meta?.title ?? 'Live Radio',
      author: meta?.artist ?? '24/7 Station',
      durationSec: 0,
      thumbnails: meta?.artworkUrl ? [{ url: meta.artworkUrl, width: 0, height: 0 }] : [],
      client: 'Live Radio',
      addon: null,
      format: 'Live Stream',
      stream: {
        codec: 'MP3/AAC',
        itag: null,
        bitrateKbps: 320,
        sampleRateHz: 44100,
        channels: 2,
        mode: 'direct',
      },
      loudnessDb: null,
    };
  }

  private async startWebDavStream(
    streamUrl: string,
    meta: WebDavTrackRecord,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.onYouTube = null;
    this.directStream = {
      videoId: meta.videoId,
      meta: { title: meta.title, artist: meta.artist, album: null, durationSec: null, artworkUrl: null },
      retried: this.directStream?.videoId === meta.videoId ? this.directStream.retried : false,
    };

    this.audio.src = streamUrl;
    if (startSec > 0) this.audio.currentTime = startSec;
    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', meta.videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);
    trackLog.i(`playing WebDAV/NAS file (${meta.fileName})`, meta.videoId);
    return {
      videoId: meta.videoId,
      title: meta.title,
      author: meta.artist,
      durationSec: Number.isFinite(this.audio.duration) ? Math.round(this.audio.duration) : 0,
      thumbnails: [],
      client: `NAS (${meta.serverName})`,
      addon: null,
      format: meta.mime.split('/')[1]?.toUpperCase() || 'NAS Audio',
      stream: {
        codec: meta.mime.split('/')[1]?.toUpperCase() ?? null,
        itag: null,
        bitrateKbps: null,
        sampleRateHz: null,
        channels: null,
        mode: 'direct',
      },
      loudnessDb: null,
    };
  }

  private async startInvidiousStream(
    videoId: string,
    inv: InvidiousAudioResult,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.onYouTube = null;
    this.directStream = null;

    this.audio.src = inv.url;
    if (startSec > 0) this.audio.currentTime = startSec;
    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);
    return {
      videoId,
      title: inv.title,
      author: inv.author,
      durationSec: inv.durationSec || (Number.isFinite(this.audio.duration) ? Math.round(this.audio.duration) : 0),
      thumbnails: [],
      client: `Invidious (${inv.instance})`,
      addon: null,
      format: `${inv.codec ?? 'Audio'} ${inv.bitrateKbps ?? ''}kbps`.trim(),
      stream: {
        codec: inv.codec,
        itag: null,
        bitrateKbps: inv.bitrateKbps,
        sampleRateHz: null,
        channels: null,
        mode: 'direct',
      },
      loudnessDb: null,
    };
  }

  private async startLocalStream(
    blobUrl: string,
    meta: LocalTrackRecord,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.onYouTube = null;
    this.directStream = null;

    this.audio.src = blobUrl;
    if (startSec > 0) this.audio.currentTime = startSec;
    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', meta.videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);
    trackLog.i(`playing local file (${meta.fileName})`, meta.videoId);
    return {
      videoId: meta.videoId,
      title: meta.title,
      author: meta.artist,
      durationSec: meta.durationSec ?? (Number.isFinite(this.audio.duration) ? Math.round(this.audio.duration) : 0),
      thumbnails: [],
      client: 'Local File',
      addon: null,
      format: meta.mime.split('/')[1]?.toUpperCase() || 'Local Audio',
      stream: {
        codec: meta.mime.split('/')[1]?.toUpperCase() ?? null,
        itag: null,
        bitrateKbps: null,
        sampleRateHz: null,
        channels: null,
        mode: 'direct',
      },
      loudnessDb: null,
    };
  }

  private async startOfflineStream(
    blobUrl: string,
    meta: OfflineTrackMeta,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.onYouTube = null;
    this.directStream = null;

    this.audio.src = blobUrl;
    if (startSec > 0) this.audio.currentTime = startSec;
    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', meta.videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);
    trackLog.i(`playing from offline cache (${meta.mime})`, meta.videoId);
    return {
      videoId: meta.videoId,
      title: meta.title,
      author: meta.artist,
      durationSec: meta.durationSec ?? (Number.isFinite(this.audio.duration) ? Math.round(this.audio.duration) : 0),
      thumbnails: meta.artworkUrl ? [{ url: meta.artworkUrl, width: 0, height: 0 }] : [],
      client: 'Offline Cache',
      addon: null,
      format: 'Offline Cached',
      stream: {
        codec: meta.mime.split('/')[1]?.toUpperCase() ?? null,
        itag: null,
        bitrateKbps: null,
        sampleRateHz: null,
        channels: null,
        mode: 'direct',
      },
      loudnessDb: null,
    };
  }

  private checkCurrent(generation: number) {
    if (generation !== this.generation) throw new SupersededError('Replaced by a newer load');
  }

  /** Starts the track's addon lookup. It runs to an answer, whether or not playback waits for it. */
  private lookUp(meta: TrackMeta, timeoutMs?: number): Lookup {
    const abort = new AbortController();
    this.trackAbort = abort;
    const lookup: Lookup = { promise: Promise.resolve(null), settled: false, value: null };
    lookup.promise = addonStreamFor(targetOf(meta), abort.signal, { timeoutMs })
      .catch((error: unknown) => {
        trackLog.w(`addon lookup failed: ${describe(error)}`);
        return null;
      })
      .then((value) => {
        lookup.settled = true;
        lookup.value = abort.signal.aborted ? null : value;
        return lookup.value;
      });
    return lookup;
  }

  /** Ends whatever the last track was still looking for. */
  private abandonTrack() {
    this.trackAbort?.abort();
    this.trackAbort = null;
    if (this.onYouTube) endUpgrade(this.onYouTube.videoId);
    this.onYouTube = null;
  }

  /** The addon's copy, played; null when it wouldn't play, so YouTube does (and no second look tries it again). */
  private async playAddon(
    player: shaka.Player,
    videoId: string,
    resolved: ResolvedAddonStream,
    meta: TrackMeta,
    startSec: number,
    autoplay: boolean,
    generation: number,
    started: number,
  ): Promise<LoadedTrack | null> {
    try {
      const track = await this.startAddonStream(player, videoId, resolved, meta, startSec, autoplay, generation);
      trackLog.i(`playing from ${track.client}, ${track.format}, first audio after ${Math.round(performance.now() - started)}ms`, videoId);
      return track;
    } catch (error) {
      if (error instanceof SupersededError) throw error;
      trackLog.w(`${resolved.sourceName} wouldn't play (${describe(error)}); playing from YouTube`, videoId);
      refuseUpgrades(videoId);
      return null;
    }
  }

  /**
   * The second look (QualityUpgrade): a track playing YouTube's own copy is
   * looked for again, and an addon's copy swapped in mid-song when it is the
   * same recording (runtime within the length tolerance of what's playing)
   * and clearly better (worthSwapping). A lossy first upgrade gets one more
   * pass for lossless, with itself as the floor. Each swap is a short break
   * in the audio, so every doubt is a no.
   *
   * [inFlight] is the lookup that lost the race: what it returns is what would
   * have played had it been quicker, so it is waited on rather than repeated.
   *
   * @returns whether a better copy was swapped in.
   */
  private async secondLook(
    videoId: string,
    meta: TrackMeta,
    playingKbps: number | null,
    inFlight: Promise<ResolvedAddonStream | null> | null,
    byHand: boolean,
  ): Promise<boolean> {
    if (!byHand && upgradesRefused(videoId)) return false;
    await ensureAddonsLoaded();
    if (!useAddons.getState().playFromAddons || !activeAddons().length) return false;
    const abort = (this.trackAbort ??= new AbortController());
    let generation = this.generation;
    beginUpgrade(videoId);
    let floor: { kbps: number | null; servedBy: string | null } = { kbps: playingKbps, servedBy: null };
    let swapped = false;
    try {
      for (let pass = 0; pass < 2; pass++) {
        const found = await this.findBetter(videoId, meta, floor, pass === 0 ? inFlight : null, abort.signal);
        if (!found || abort.signal.aborted || generation !== this.generation) return swapped;
        const remaining = this.audio.duration - this.audio.currentTime;
        if (!byHand && Number.isFinite(remaining) && remaining < 35) return swapped;
        const result = await this.swapIn(videoId, meta, found);
        if (result === 'stopped') return swapped;
        swapped = true;
        if (result === 'merged' || isLossless(found.format) === true) return true;
        generation = this.generation;
        floor = { kbps: found.format.kbps, servedBy: found.configId };
      }
      return swapped;
    } catch (error) {
      trackLog.w(`second look failed: ${describe(error)}`, videoId);
      return swapped;
    } finally {
      endUpgrade(videoId);
    }
  }

  /** A copy that clears the bar against what's playing, or null (QualityUpgrade.lookAgain). */
  private async findBetter(
    videoId: string,
    meta: TrackMeta,
    floor: { kbps: number | null; servedBy: string | null },
    inFlight: Promise<ResolvedAddonStream | null> | null,
    signal: AbortSignal,
  ): Promise<ResolvedAddonStream | null> {
    const playingSec = Number.isFinite(this.audio.duration) && this.audio.duration > 0 ? Math.round(this.audio.duration) : null;
    const durationSec = targetDuration(meta.durationSec, playingSec);
    const slack = lengthSlackSec();
    const refusal = (candidate: ResolvedAddonStream): string | null => {
      if (!sameRecording(candidate.durationSec, durationSec, slack)) {
        return `runs ${candidate.durationSec ?? '?'}s against ${durationSec ?? '?'}s playing, outside ±${slack}s`;
      }
      if (!worthSwapping(candidate.format, floor.kbps)) return `isn't enough better than ${floor.kbps ?? '?'} kbps`;
      return null;
    };
    let exclude = floor.servedBy;
    if (inFlight) {
      const late = await inFlight;
      if (signal.aborted) return null;
      // It ran to an answer with no time limit: nothing there means nothing to find.
      if (!late) return null;
      const why = refusal(late);
      if (!why) return late;
      trackLog.d(`${late.sourceName}'s ${summary(late.format)} ${why}; asking the others`, videoId);
      exclude = late.configId;
    }
    const fresh = await addonStreamFor({ ...targetOf(meta), durationSec }, signal, { exclude });
    if (signal.aborted) return null;
    if (!fresh) {
      trackLog.d(`no better copy of '${meta.title}' on the addons`, videoId);
      return null;
    }
    const why = refusal(fresh);
    if (why) {
      trackLog.d(`${fresh.sourceName}'s ${summary(fresh.format)} ${why}; keeping what's playing`, videoId);
      return null;
    }
    return fresh;
  }

  /** Loads an already-resolved addon stream onto this engine's deck at [startSec]. */
  async loadAddonStream(
    videoId: string,
    stream: ResolvedAddonStream,
    meta: TrackMeta | null,
    startSec: number,
    autoplay: boolean,
  ): Promise<LoadedTrack> {
    const generation = ++this.generation;
    this.loading = true;
    this.abandonTrack();
    try {
      return await this.startAddonStream(await this.ensurePlayer(), videoId, stream, meta, startSec, autoplay, generation);
    } finally {
      if (generation === this.generation) this.loading = false;
    }
  }

  /** Merges or cuts over to [stream] where the track is. Back to YouTube, for good this launch, if it won't play. */
  private async swapIn(videoId: string, meta: TrackMeta, stream: ResolvedAddonStream): Promise<'swapped' | 'merged' | 'stopped'> {
    if (this.onMergeSource) {
      const merged = await this.onMergeSource(videoId, meta, stream);
      if (merged === 'merged') {
        this.onYouTube = null;
        return 'merged';
      }
      if (merged === 'cancelled') return 'stopped';
      if (merged === 'failed') {
        refuseUpgrades(videoId);
        return 'stopped';
      }
    }

    const at = this.audio.currentTime;
    const wasPlaying = !this.audio.paused;
    const generation = ++this.generation;
    this.loading = true;
    trackLog.i(`upgrading to ${summary(stream.format)} from ${stream.sourceName} at ${at.toFixed(1)}s`, videoId);
    try {
      const track = await this.startAddonStream(await this.ensurePlayer(), videoId, stream, meta, at, wasPlaying, generation);
      this.onRecovered(track);
      return 'swapped';
    } catch (error) {
      if (error instanceof SupersededError) return 'stopped';
      trackLog.w(`the upgrade to ${stream.sourceName} wouldn't play (${describe(error)}); back to YouTube`, videoId);
      refuseUpgrades(videoId);
      this.resumeOnYouTube(videoId, meta, at, wasPlaying);
      return 'stopped';
    } finally {
      if (generation === this.generation) this.loading = false;
    }
  }

  /** The same track from YouTube's own copy, where it was. */
  private resumeOnYouTube(videoId: string, meta: TrackMeta | null, at: number, wasPlaying: boolean) {
    this.load(videoId, { startSec: at, autoplay: wasPlaying, meta, youtubeOnly: true })
      .then((track) => this.onRecovered(track))
      .catch((failure: unknown) => {
        if (failure instanceof SupersededError) return;
        void this.stop();
        this.onFatal(videoId, describe(failure), failure instanceof UnplayableError);
      });
  }

  /**
   * "Upgrade quality" (PlaybackService.upgradeQualityNow): the playing track,
   * on YouTube's own copy, looked for again now. Clears a revert and a broken
   * upgrade, and asks the addons afresh rather than replaying cached answers.
   *
   * @returns whether a better copy was swapped in; null when there's nothing to look for.
   */
  async upgradeNow(): Promise<boolean | null> {
    const on = this.onYouTube;
    if (!on || this.loading || useUpgrades.getState().upgrading.includes(on.videoId)) return null;
    unpin(on.videoId);
    allowUpgrades(on.videoId);
    clearAddonLookups();
    trackLog.i('upgrade asked for by hand', on.videoId);
    const swapped = await this.secondLook(on.videoId, on.meta, on.kbps, null, true);
    if (!swapped) noteNothingBetter(on.videoId);
    return swapped;
  }

  /**
   * "Revert to original": the playing substitute back to YouTube's own
   * upload, where it is, and kept there (no lookup or second look) until the
   * listener asks for an upgrade.
   */
  revertToOriginal(): boolean {
    const playing = this.addonPlaying;
    if (!playing || isAddonKey(playing.key) || this.loading) return false;
    pin(playing.key);
    trackLog.i('reverted to the original by hand', playing.key);
    this.resumeOnYouTube(playing.key, playing.meta, this.audio.currentTime, !this.audio.paused);
    return true;
  }

  /**
   * An addon's stream through Shaka: a DASH or HLS manifest, or a plain file
   * (src= on the element). Every request goes through bitchord-media:// on
   * the desktop app. Refused when it's far shorter than the recording: an
   * addon's 30-second preview under a full-length row.
   */
  private async startAddonStream(
    player: shaka.Player,
    key: string,
    resolved: ResolvedAddonStream,
    meta: TrackMeta | null,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    await player.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = null;
    this.direct = null;
    // The SABR adapter's dispose() unregisters Shaka's http(s) schemes; the addon's go through ours too.
    for (const scheme of ['http', 'https', MEDIA_SCHEME]) {
      shaka.net.NetworkingEngine.registerScheme(scheme, shaka.net.HttpFetchPlugin.parse, shaka.net.NetworkingEngine.PluginPriority.FALLBACK);
    }
    this.proxyMedia = true;
    this.onYouTube = null;
    this.directStream = null;
    this.addonPlaying = { key, meta, retried: this.addonPlaying?.key === key ? this.addonPlaying.retried : false };

    const isManifest = resolved.transport === 'dash' || resolved.transport === 'hls';
    const needsDesktopTranscode =
      !isManifest &&
      config.desktop &&
      ['alac', 'dsf', 'dff', 'ape', 'wv'].includes(resolved.format.codec ?? '');
    const loadDirectAudio = async (srcUrl: string) => {
      await timed(`${resolved.sourceName} load`, key, async () => {
        this.audio.src = srcUrl;
        if (startSec > 0) {
          await new Promise<void>((resolve) => {
            const onMeta = () => {
              this.audio.removeEventListener('loadedmetadata', onMeta);
              if (Number.isFinite(this.audio.duration) && startSec < this.audio.duration) {
                this.audio.currentTime = startSec;
              }
              resolve();
            };
            if (this.audio.readyState >= HTMLMediaElement.HAVE_METADATA) onMeta();
            else this.audio.addEventListener('loadedmetadata', onMeta, { once: true });
          });
        }
      });
    };

    if (isManifest) {
      await timed(`${resolved.sourceName} load`, key, () =>
        player.load(
          proxied(resolved.url, resolved.headers),
          startSec,
          mimeTypeFor(resolved.transport, resolved.format.codec),
        ),
      );
    } else {
      const baseProxy = proxied(resolved.url, resolved.headers);
      const initialUrl =
        needsDesktopTranscode && !baseProxy.includes('_bc_transcode=')
          ? `${baseProxy}${baseProxy.includes('?') ? '&' : '?'}_bc_transcode=flac`
          : baseProxy;
      await loadDirectAudio(initialUrl);
    }
    this.checkCurrent(generation);

    // A manifest offering several renditions: the richest one.
    const variants = isManifest ? player.getVariantTracks() : [];
    const best = [...variants].sort((a, b) => (b.audioBandwidth ?? b.bandwidth) - (a.audioBandwidth ?? a.bandwidth))[0];
    if (best && !best.active) player.selectVariantTrack(best, true);
    const variant = best ?? variants.find((t) => t.active) ?? null;

    const playAndWait = async () => {
      if (autoplay) {
        await this.audio.play().catch((error: unknown) => {
          if (error instanceof DOMException && error.name === 'NotAllowedError') {
            trackLog.w('autoplay was blocked by the browser; waiting for a tap', key);
          } else throw error;
        });
      }
      await this.firstAudio(generation);
    };

    try {
      await playAndWait();
    } catch (err) {
      if (!isManifest && config.desktop && !resolved.url.includes('_bc_transcode=')) {
        const baseProxy = proxied(resolved.url, resolved.headers);
        const transcodedUrl = `${baseProxy}${baseProxy.includes('?') ? '&' : '?'}_bc_transcode=flac`;
        trackLog.w(`${resolved.sourceName} direct decode failed; retrying via FFmpeg FLAC transcode`, key);
        await loadDirectAudio(transcodedUrl);
        this.checkCurrent(generation);
        await playAndWait();
      } else {
        throw err;
      }
    }

    const length = Number.isFinite(this.audio.duration) && this.audio.duration > 0 ? this.audio.duration : isManifest ? player.seekRange().end : 0;
    const expected = meta?.durationSec ?? resolved.durationSec;
    if (expected && length > 0 && length < expected - lengthSlackSec()) {
      await player.unload();
      if (!isManifest) this.audio.removeAttribute('src');
      throw new Error(`the stream is ${Math.round(length)}s, too short for a ${expected}s recording (a preview?)`);
    }

    const { format } = resolved;
    return {
      videoId: key,
      title: meta?.title ?? '',
      author: meta?.artist ?? '',
      durationSec: expected ?? Math.round(length),
      thumbnails: meta?.artworkUrl ? [{ url: meta.artworkUrl, width: 0, height: 0 }] : [],
      client: resolved.sourceName,
      addon: { configId: resolved.configId, name: resolved.sourceName },
      format: summary(format),
      stream: {
        codec: format.codec?.toUpperCase() ?? codecName(variant?.audioCodec ?? null),
        itag: null,
        bitrateKbps: format.kbps ?? (variant ? Math.round((variant.audioBandwidth ?? variant.bandwidth) / 1000) || null : null),
        sampleRateHz: format.sampleRateHz ?? variant?.audioSamplingRate ?? null,
        channels: resolved.channels ?? variant?.channelsCount ?? null,
        bitDepth: format.bitDepth,
        mode: 'addon',
      },
      loudnessDb: null,
    };
  }

  /**
   * The addon stream stopped mid-track (an expired URL, a CDN refusing): a
   * picked addon row asks its addon once more for a fresh URL; a YouTube
   * track carries on from YouTube where it stopped.
   */
  private recoverAddon(error: shaka.util.Error) {
    const playing = this.addonPlaying;
    if (!playing || this.loading || error.severity !== shaka.util.Error.Severity.CRITICAL) return;
    trackLog.w(`addon stream failed: ${describe(error)}`, playing.key);
    const resumeAt = this.audio.currentTime;
    const wasPlaying = !this.audio.paused;
    const picked = isAddonKey(playing.key);
    if (picked && playing.retried) {
      this.addonPlaying = null;
      void this.stop();
      this.onFatal(playing.key, describe(error), false);
      return;
    }
    this.addonPlaying = picked ? { ...playing, retried: true } : null;
    // A substitute that broke isn't offered again this launch (refuseUpgrades).
    if (!picked) refuseUpgrades(playing.key);
    const reload: Promise<LoadedTrack> = picked
      ? streamForKey(playing.key, { fresh: true }).then(async (resolved) => {
          if (!resolved) throw new UnplayableError('The addon has no stream for this track');
          const generation = ++this.generation;
          return this.startAddonStream(await this.ensurePlayer(), playing.key, resolved, playing.meta, resumeAt, wasPlaying, generation);
        })
      : this.load(playing.key, { startSec: resumeAt, autoplay: wasPlaying, meta: playing.meta, youtubeOnly: true });
    reload
      .then((track) => this.onRecovered(track))
      .catch((failure: unknown) => {
        if (failure instanceof SupersededError) return;
        void this.stop();
        this.onFatal(playing.key, describe(failure), failure instanceof UnplayableError);
      });
  }

  /** Recovers a live radio or WebDAV stream once if <audio> drops mid-playback. */
  private recoverDirectStream(msg: string) {
    const ds = this.directStream;
    if (!ds || this.loading) return;
    trackLog.w(`direct stream failed (${msg}); ${ds.retried ? 'giving up' : 'reconnecting'}`, ds.videoId);
    if (ds.retried) {
      this.directStream = null;
      void this.stop();
      this.onFatal(ds.videoId, msg, false);
      return;
    }
    const resumeAt = ds.videoId.startsWith('radio:') ? 0 : this.audio.currentTime;
    const wasPlaying = !this.audio.paused;
    this.directStream = { ...ds, retried: true };
    this.load(ds.videoId, { startSec: resumeAt, autoplay: wasPlaying, meta: ds.meta })
      .then((track) => this.onRecovered(track))
      .catch((failure: unknown) => {
        if (failure instanceof SupersededError) return;
        this.directStream = null;
        void this.stop();
        this.onFatal(ds.videoId, describe(failure), failure instanceof UnplayableError);
      });
  }

  private async startStream(
    player: shaka.Player,
    resolved: ResolvedPlayer,
    startSec: number,
    autoplay: boolean,
    generation: number,
  ): Promise<LoadedTrack> {
    const { videoId, client, info, signed } = resolved;
    await player.unload();
    this.adapter?.dispose();
    this.adapter = null;
    this.current = { videoId, client, signed };
    this.direct = null;
    this.proxyMedia = false;
    this.addonPlaying = null;
    this.directStream = null;

    const direct = hasDirectAudio(info);
    const manifest = direct ? await this.directManifest(resolved) : await this.sabrManifest(player, resolved);
    this.checkCurrent(generation);
    const mode = direct ? 'direct' : 'SABR';

    await timed(`${client} ${mode} load`, videoId, () =>
      player.load(`data:application/dash+xml;base64,${btoa(manifest)}`, startSec, 'application/dash+xml'),
    );
    this.checkCurrent(generation);
    const selected = this.selectAudio(player);
    const format = `${selected.label} ${mode}`;
    if (direct) this.direct = resolved;

    if (autoplay) {
      await this.audio.play().catch((error: unknown) => {
        // Autoplay without a gesture is refused; the track is loaded and the
        // play button will start it.
        if (error instanceof DOMException && error.name === 'NotAllowedError') {
          trackLog.w('autoplay was blocked by the browser; waiting for a tap', videoId);
        } else throw error;
      });
    }
    await this.firstAudio(generation);

    const basic = info.basic_info;
    return {
      videoId,
      title: basic.title ?? '',
      author: basic.author ?? '',
      durationSec: basic.duration ?? Math.round(player.seekRange().end),
      thumbnails: [...(basic.thumbnail ?? [])]
        .map((t) => ({ url: t.url, width: t.width, height: t.height }))
        .sort((a, b) => b.width - a.width),
      client,
      addon: null,
      format,
      stream: { ...selected.stats, mode },
      loudnessDb: info.player_config?.audio_config?.loudness_db ?? null,
    };
  }

  /**
   * A plain DASH manifest over the response's own audio URLs, which Shaka
   * fetches by byte range. This is how Android plays YouTube: InnerTubeX runs
   * with SABR off and plays the direct URLs a client like VISIONOS returns.
   * YouTube.js deciphers each URL (signature and n parameter) with the player
   * script while rendering the manifest.
   */
  private async directManifest({ videoId, client, info }: ResolvedPlayer): Promise<string> {
    // The SABR adapter's dispose() unregisters Shaka's http(s) schemes
    // outright; put Shaka's own fetch plugin back before a plain load.
    for (const scheme of ['http', 'https']) {
      shaka.net.NetworkingEngine.registerScheme(
        scheme,
        shaka.net.HttpFetchPlugin.parse,
        shaka.net.NetworkingEngine.PluginPriority.FALLBACK,
      );
    }
    // BotGuard clients attach the streaming token to every media URL, as
    // InnerTubeX does on Android (`pot`, bound to the videoId).
    const pot = usesWebPo(client) ? await botguard.mint(videoId) : undefined;
    return info.toDash({
      format_filter: (format) => format.has_video || !format.has_audio,
      url_transformer: (url) => {
        if (pot) url.searchParams.set('pot', pot);
        return url;
      },
      manifest_options: { include_thumbnails: false },
    });
  }

  /**
   * The playing track's picture, if it's a music video: its video-only
   * renditions from the same response, as a DASH manifest for a second,
   * muted player. Null for a song (YouTube's square art track), for a track
   * that streams over SABR, and while nothing is loaded.
   *
   * [height] keeps only the renditions of that height, which is how a picked
   * quality is held: Shaka would otherwise drop every codec but the preferred
   * one (StreamUtils.chooseCodecsAndFilterManifest), and YouTube's H.264
   * ladder stops at 1080p, so 1440p and 2160p are only reachable with the
   * manifest cut down to them.
   */
  async videoStream(height: number | null = null, maxHeight: number | null = null): Promise<VideoStream | null> {
    const resolved = this.direct;
    if (!resolved) return null;
    const { videoId, client, info } = resolved;
    const pictures = (info.streaming_data?.adaptive_formats ?? []).filter(
      (f) => f.has_video && !f.has_audio && f.width && f.height && (f.url || f.signature_cipher || f.cipher),
    );
    const largest = pictures.sort((a, b) => b.width! * b.height! - a.width! * a.height!)[0];
    if (!largest || largest.width! / largest.height! < MIN_VIDEO_ASPECT) return null;
    const heights = [...new Set(pictures.map((f) => f.height!))].sort((a, b) => b - a);
    let wanted = height !== null && heights.includes(height) ? height : null;
    if (wanted === null && maxHeight !== null && heights.length > 0) {
      const capped = heights.filter((h) => h <= maxHeight);
      wanted = capped.length > 0 ? capped[0]! : heights[heights.length - 1]!;
    }
    const pot = usesWebPo(client) ? await botguard.mint(videoId) : undefined;
    const manifest = await info.toDash({
      // YouTube.js drops the formats this returns true for.
      format_filter: (format) => !format.has_video || format.has_audio || (wanted !== null && format.height !== wanted),
      url_transformer: (url) => {
        if (pot) url.searchParams.set('pot', pot);
        return url;
      },
      manifest_options: { include_thumbnails: false },
    });
    return { videoId, manifest, aspect: largest.width! / largest.height!, heights };
  }

  /** The SABR session: googlevideo's adapter in front of Shaka (Kira, googlevideo's example). */
  private async sabrManifest(player: shaka.Player, { videoId, client, info, yt }: ResolvedPlayer): Promise<string> {
    const streaming = info.streaming_data!;
    const sessionClient = yt.session.context.client;
    // Kira and googlevideo's example describe the session's own client here.
    const adapter = new SabrStreamingAdapter({
      playerAdapter: new ShakaPlayerAdapter(),
      clientInfo: {
        osName: sessionClient.osName,
        osVersion: sessionClient.osVersion,
        clientName: parseInt(Constants.CLIENT_NAME_IDS[sessionClient.clientName as keyof typeof Constants.CLIENT_NAME_IDS]),
        clientVersion: sessionClient.clientVersion,
      },
    });

    // The GVS token is bound to the videoId. A cold-start token answers at
    // once and the real one is minted in the background, so a VOD never
    // waits on BotGuard (Kira).
    const coldStart = await botguard.coldStartToken(videoId);
    let webPoToken: string | undefined;
    let minting = false;
    adapter.onMintPoToken(async () => {
      if (!webPoToken && !minting) {
        minting = true;
        void botguard.mint(videoId).then((token) => {
          webPoToken = token;
          minting = false;
        });
      }
      return webPoToken ?? coldStart;
    });

    adapter.onReloadPlayerResponse(async (reloadContext) => {
      trackLog.d(`SABR asked for a fresh player response (${client})`, videoId);
      const response = await playerRequest(yt, videoId, client, reloadContext);
      const reloaded = new YT.VideoInfo([response], yt.actions, Utils.generateRandomString(16));
      adapter.setStreamingURL(await yt.session.player!.decipher(reloaded.streaming_data?.server_abr_streaming_url));
      adapter.setUstreamerConfig(
        (reloaded.player_config ?? info.player_config)?.media_common_config.media_ustreamer_request_config
          ?.video_playback_ustreamer_config,
      );
    });

    adapter.attach(player);
    this.adapter = adapter;

    adapter.setStreamingURL(await yt.session.player!.decipher(streaming.server_abr_streaming_url));
    adapter.setUstreamerConfig(info.player_config?.media_common_config.media_ustreamer_request_config?.video_playback_ustreamer_config);
    adapter.setServerAbrFormats(streaming.adaptive_formats.map(buildSabrFormat));

    return info.toDash({
      manifest_options: { is_sabr: true, captions_format: 'vtt', include_thumbnails: false },
    });
  }

  /** Picks Opus 251 (else AAC 140): the preferred codec's highest bitrate, avoiding DRC renditions. */
  private selectAudio(player: shaka.Player): { label: string; stats: Omit<StreamStats, 'mode'> } {
    const tracks = player.getVariantTracks().filter((t) => !/drc/i.test(t.originalAudioId ?? ''));
    const statsOf = (t: shaka.extern.Track) => ({
      codec: codecName(t.audioCodec),
      itag: (t.originalAudioId ?? '').split('-')[0] || null,
      bitrateKbps: Math.round((t.audioBandwidth ?? t.bandwidth) / 1000) || null,
      sampleRateHz: t.audioSamplingRate,
      channels: t.channelsCount,
    });
    for (const codec of this.preferredCodecs) {
      const best = tracks
        .filter((t) => t.audioCodec?.startsWith(codec))
        .sort((a, b) => (b.audioBandwidth ?? b.bandwidth) - (a.audioBandwidth ?? a.bandwidth))[0];
      if (best) {
        if (!best.active) player.selectVariantTrack(best, true);
        const itag = (best.originalAudioId ?? '').split('-')[0];
        return { label: `${itag} ${codec} ${Math.round((best.audioBandwidth ?? best.bandwidth) / 1000)}kbps`, stats: statsOf(best) };
      }
    }
    const active = player.getVariantTracks().find((t) => t.active);
    return active
      ? { label: `${active.originalAudioId} ${active.audioCodec}`, stats: statsOf(active) }
      : { label: 'unknown', stats: { codec: null, itag: null, bitrateKbps: null, sampleRateHz: null, channels: null } };
  }

  /** Resolves once the element has data to play, or rejects after the timeout. */
  private firstAudio(generation: number): Promise<void> {
    const audio = this.audio;
    if (audio.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) return Promise.resolve();
    return new Promise((resolve, reject) => {
      const done = () => {
        clearTimeout(timer);
        audio.removeEventListener('canplay', done);
        if (generation !== this.generation) reject(new SupersededError('Replaced by a newer load'));
        else resolve();
      };
      const timer = setTimeout(() => {
        audio.removeEventListener('canplay', done);
        reject(new Error(`no audio within ${FIRST_AUDIO_TIMEOUT_MS / 1000}s`));
      }, FIRST_AUDIO_TIMEOUT_MS);
      audio.addEventListener('canplay', done);
    });
  }

  /**
   * After the track started: if googlevideo refused this client (HTTP 401/403,
   * or stream protection saying a token is required), exclude it and pick the
   * track up on the next client where it stopped. Anything else is the
   * server's pacing or a transient failure, which the failure callback retries.
   */
  private onShakaError(error: shaka.util.Error) {
    if (this.addonPlaying) return this.recoverAddon(error);
    const current = this.current;
    const line = `Shaka error ${error.code} (severity ${error.severity}): ${describe(error)}`;
    if (!isRefusal(error)) {
      trackLog.d(line, current?.videoId ?? null);
      return;
    }
    trackLog.w(line, current?.videoId ?? null);
    if (this.loading || !current || error.severity !== shaka.util.Error.Severity.CRITICAL) return;
    // Recover once per track and client; later errors from the same stream are echoes.
    this.current = null;
    excludeClient(current.videoId, current.client, `stream error ${error.code}`, current.signed);
    const resumeAt = this.audio.currentTime;
    const wasPlaying = !this.audio.paused;
    this.load(current.videoId, { startSec: resumeAt, autoplay: wasPlaying })
      .then((track) => this.onRecovered(track))
      .catch((failure: unknown) => {
        if (failure instanceof SupersededError) return;
        void this.stop();
        this.onFatal(current.videoId, describe(failure), failure instanceof UnplayableError);
      });
  }

  private armStallWatchdog() {
    this.clearStallWatchdog();
    if (this.loading || this.audio.paused || this.audio.ended || (!this.current && !this.addonPlaying)) return;
    this.stallTimer = window.setTimeout(() => {
      this.stallTimer = null;
      if (this.loading || this.audio.paused || this.audio.ended) return;
      if (this.audio.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) return;
      const id = this.addonPlaying?.key ?? this.current?.videoId ?? null;
      trackLog.w('mid-playback stall >8s; retrying stream', id);
      this.player?.retryStreaming(0.5);
      this.stallEscalationTimer = window.setTimeout(() => {
        this.stallEscalationTimer = null;
        this.recoverFromStall();
      }, 5_000);
    }, 8_000);
  }

  private clearStallWatchdog() {
    if (this.stallTimer !== null) {
      window.clearTimeout(this.stallTimer);
      this.stallTimer = null;
    }
    if (this.stallEscalationTimer !== null) {
      window.clearTimeout(this.stallEscalationTimer);
      this.stallEscalationTimer = null;
    }
  }

  private recoverFromStall() {
    if (this.loading || this.audio.paused || this.audio.ended) return;
    if (this.audio.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) return;
    if (this.addonPlaying) {
      trackLog.w('addon stream still stalled after retry; failing over', this.addonPlaying.key);
      this.recoverAddon(
        new shaka.util.Error(shaka.util.Error.Severity.CRITICAL, shaka.util.Error.Category.NETWORK, shaka.util.Error.Code.HTTP_ERROR, 'Stall timeout'),
      );
      return;
    }
    const current = this.current;
    if (!current) return;
    trackLog.w('YouTube stream still stalled after retry; switching client', current.videoId);
    this.current = null;
    excludeClient(current.videoId, current.client, 'mid-playback stall', current.signed);
    const resumeAt = this.audio.currentTime;
    const wasPlaying = !this.audio.paused;
    this.load(current.videoId, { startSec: resumeAt, autoplay: wasPlaying })
      .then((track) => this.onRecovered(track))
      .catch((failure: unknown) => {
        if (failure instanceof SupersededError) return;
        void this.stop();
        this.onFatal(current.videoId, describe(failure), failure instanceof UnplayableError);
      });
  }

  /** Called by StreamQualityMonitor when >4s of -85 dBFS dead air is detected on an addon stream. */
  failoverDeadAir(): void {
    const playing = this.addonPlaying;
    if (!playing || this.loading) return;
    trackLog.w('dead-air silence detected on addon stream; failing over', playing.key);
    this.recoverAddon(
      new shaka.util.Error(shaka.util.Error.Severity.CRITICAL, shaka.util.Error.Category.MEDIA, shaka.util.Error.Code.MEDIA_SOURCE_OPERATION_FAILED, 'Dead-air silence'),
    );
  }

  /** Refreshes a stale addon or signed stream after a long pause (>4 min) or sleep/wake if needed. */
  async refreshIfStale(): Promise<boolean> {
    if (this.loading) return false;
    const pausedMs = this.lastPausedAt ? Date.now() - this.lastPausedAt : 0;
    const stalePause = pausedMs > 4 * 60_000;
    if (!stalePause && !this.audio.error) return false;
    if (this.addonPlaying && (this.audio.error || (stalePause && this.audio.readyState < HTMLMediaElement.HAVE_FUTURE_DATA))) {
      trackLog.i('refreshing stale addon stream after pause/wake', this.addonPlaying.key);
      this.recoverAddon(
        new shaka.util.Error(shaka.util.Error.Severity.CRITICAL, shaka.util.Error.Category.NETWORK, shaka.util.Error.Code.HTTP_ERROR, 'Stale stream refresh'),
      );
      return true;
    }
    if (this.current && this.audio.error) {
      const current = this.current;
      this.current = null;
      const resumeAt = this.audio.currentTime;
      const wasPlaying = !this.audio.paused;
      this.load(current.videoId, { startSec: resumeAt, autoplay: wasPlaying })
        .then((track) => this.onRecovered(track))
        .catch(() => {});
      return true;
    }
    if (this.directStream && (this.audio.error || (stalePause && this.directStream.videoId.startsWith('radio:')))) {
      this.recoverDirectStream('Stale stream refresh');
      return true;
    }
    return false;
  }

  async stop(): Promise<void> {
    this.generation++;
    this.clearStallWatchdog();
    this.abandonTrack();
    this.current = null;
    this.direct = null;
    this.addonPlaying = null;
    this.directStream = null;
    await this.player?.unload();
    this.adapter?.dispose();
    this.adapter = null;
    collectGarbage();
  }
}

/** The codec under its usual name rather than its RFC 6381 string (the phone's codecLabel). */
function codecName(codec: string | null): string | null {
  if (!codec) return null;
  if (codec.startsWith('opus')) return 'Opus';
  if (codec.startsWith('mp4a')) return 'AAC';
  if (codec.startsWith('ec-3')) return 'E-AC-3';
  if (codec.startsWith('ac-3')) return 'AC-3';
  return codec.toUpperCase();
}

/** Whether the response carries audio URLs to fetch directly (VISIONOS does; the web clients only offer SABR). */
function hasDirectAudio(info: YT.VideoInfo): boolean {
  return !!info.streaming_data?.adaptive_formats.some((f) => f.has_audio && !f.has_video && (f.url || f.signature_cipher || f.cipher));
}

/** googlevideo saying no to this client, as opposed to pacing or a network blip. */
function isRefusal(error: shaka.util.Error): boolean {
  const status = error.data?.[1];
  if (error.code === shaka.util.Error.Code.BAD_HTTP_STATUS && (status === 401 || status === 403)) return true;
  // The adapter's "Server streaming error": stream protection status 3, a token is required.
  return error.code === shaka.util.Error.Code.HTTP_ERROR && error.data?.[0] === 'Server streaming error';
}

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

function describe(error: unknown): string {
  if (error instanceof shaka.util.Error) {
    const detail = error.data?.[1];
    const status = typeof detail === 'number' ? ` HTTP ${detail}` : detail instanceof Error ? ` (${detail.message})` : '';
    const uri = typeof error.data?.[0] === 'string' ? ` ${error.data[0].slice(0, 80)}` : '';
    return `Shaka ${error.code}${status}${uri}`;
  }
  return error instanceof Error ? error.message : String(error);
}
