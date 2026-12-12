import type { AudioHardwareStatus, DetectedExtension } from '@bitchord/shared/bridge';
import { create } from 'zustand';
import type { Track } from '@/data/music/types';
import { getBridge } from '@/extension/bridge';
import { extensionQueryKey } from '@/extension/useExtension';
import { artworkAtPixels } from '@/lib/artwork';
import { queryClient } from '@/lib/queryClient';
import {
  buildMoodRankedAutoplayDetailed,
  classifyListenOutcome,
  parsePlayCount,
  recordMoodFeedback,
  rerankQueuedAutoplay,
  syncAcousticFingerprintFromAutomix,
  type EnergyArc,
  type MoodMode,
} from '@/playback/mood/moodEngine';
import {
  applyJump,
  asEntry,
  BACK_RESTARTS_AFTER_SEC,
  buildContextQueue,
  buildOneOffQueue,
  playedUserQueueIndices,
  sectionedOrder,
  shuffledStartingOrder,
  shuffledUpcomingOrder,
  upcomingUserQueueIndices,
  userQueueInsertionIndex,
  type QueueEntry,
  type QueueSource,
} from '@/playback/queue/timeline';
import { summary } from '@/addons/format';
import type { ResolvedAddonStream } from '@/addons/resolve';
import { equalPowerCrossfade } from '@/playback/equalPowerFade';
import { trackLog } from '@/playback/trackLog';
import {
  DEFAULT_DSP_SETTINGS,
  isDspActive,
  isDspBypassed,
  normalizeEqBands,
  presetBandsFor,
  type EqPresetId,
} from '@/playback/dsp/audioDsp';
import { StreamQualityMonitor, type SpectralStatus } from '@/playback/dsp/qualityCheck';
import { computeRmsDbfs, SILENCE_SKIP_RATE, SilenceDetector } from '@/playback/dsp/silenceDetector';
import type { LoadedTrack, SourceMergeResult, StreamStats, TrackMeta, YouTubeEngine } from '@/playback/youtube/engine';
import type { AutomixGraph, AutoDJSnapshot } from '@/playback/automix';
import { markOutroPreserved, type AutomixOutroMode } from '@/playback/automix/analysis/outroClassifier';

export function refreshAutomixOutro(videoId?: string): void {
  graph?.dj.invalidateOutroPlan(videoId);
}

export interface NowPlaying {
  videoId: string;
  /** Original videoIds before Prefer Music Only / Convert to Audio/Video swapped the entry's cut. */
  aliasVideoIds?: string[];
  title: string;
  artist: string;
  /** Largest available; size it for display with sizedArtwork(). */
  artworkUrl: string | null;
  durationSec: number;
  /** "251 opus 140kbps via VISIONOS", once known; for the debug panel. */
  streamInfo: string | null;
  /** The audio stream field by field, once known; for stats for nerds. */
  stream: (StreamStats & { client: string }) | null;
  /** Human format summary returned by the engine (e.g. "FLAC 24-bit / 96kHz"). */
  format?: string | null;
  /** Source loudness metadata from YouTube player_config, in dB. */
  loudnessDb?: number | null;
}

export interface AudioPipelineRuntime {
  webAudioActive: boolean;
  audioContextState: AudioContextState | null;
  outputSampleRateHz: number | null;
  baseLatencyMs: number | null;
  outputLatencyMs: number | null;
  sinkId: string | null;
  bufferedAheadSec: number | null;
  playbackRate: number | null;
  deckGain: number;
  spectralStatus: SpectralStatus;
  hardwareSampleRateHz: number | null;
  hardwareDeviceName: string | null;
  exclusiveModeActive: boolean;
  dspBypassed: boolean;
  bitPerfectMode: boolean;
}

export type PlayerStatus = 'idle' | 'loading' | 'playing' | 'paused' | 'buffering' | 'error';
export type RepeatMode = 'off' | 'all' | 'one';

/** Crossfade lengths offered, in seconds; 0 is off. */
export const CROSSFADE_CHOICES = [0, 3, 6, 9, 12] as const;

/** Playback speeds offered. */
export const PLAYBACK_SPEED_CHOICES = [0.5, 0.75, 0.9, 1, 1.1, 1.25, 1.5, 1.75, 2] as const;

interface Settings {
  shuffle: boolean;
  repeat: RepeatMode;
  /** Keep playing similar music (YouTube Music radio) when the queue runs out. */
  autoplay: boolean;
  /** Active mood target for AutoPlay & Radio ranking ('auto' adapts to session & time of day). */
  mood: MoodMode;
  /** Energy trajectory across AutoPlay tracks. */
  energyArc: EnergyArc;
  /** Exploration budget (0 = familiar, 0.2 = balanced, 0.5 = discovery). */
  discoveryRatio: number;
  /** Surface underrated (<250K plays) & unplayed-artist gems before mainstream hits. */
  gemHunter: boolean;
  /** EBU R128 loudness leveling (preserves album dynamics in album context). */
  loudnessNormalization: boolean;
  /** ReplayGain target: 'album' preserves album dynamics; 'track' normalizes every song equally. */
  replayGainMode: 'track' | 'album';
  /** Real-time 10-band parametric EQ & AutoEQ headphone curves. */
  eqEnabled: boolean;
  eqPreset: EqPresetId;
  eqBands: number[];
  /** Binaural headphone crossfeed for natural speaker-like soundstage. */
  crossfeed: boolean;
  /** Binaural room virtualizer for Spatial Stage soundstage. */
  spatialStage: boolean;
  /** Late-night dynamic range compression. */
  nightMode: boolean;
  /** Real-time mid-side vocal attenuation (0 to 1) for Sing / Karaoke mode. */
  vocalReduction: number;
  volume: number;
  muted: boolean;
  crossfadeSec: number;
  /** AutoMix: beat-matched, phrase-aligned DJ blends between tracks (playback/automix). Overrides crossfadeSec. */
  automix: boolean;
  /** AutoMix's blend length, in bars: a maximum, shortened for weak beat grids. */
  automixBars: number;
  /** How AutoMix handles expressive song outros ('smart' | 'full-outros' | 'club-mix'). */
  automixOutroMode: AutomixOutroMode;
  /** Stats for nerds: the stream's codec, bitrate and sample rate, and what Automix is doing, under the artist. */
  showNerdStats: boolean;
  /** Play a music video as its catalogue song (the phone's "Prefer music-only version"). */
  preferMusicOnly: boolean;
  /** Playback speed multiplier (0.5x to 2.0x). */
  playbackSpeed: number;
  /** Fast-forward through extended silent passages. */
  skipSilence: boolean;
  /** Preferred audio output deviceId ('default' for OS default). */
  outputDeviceId: string;
  /** Bit-Perfect Direct Mode: bypasses EQ, crossfeed, spatial stage, night mode, vocal reduction, loudness leveling, and crossfade/AutoMix. */
  bitPerfectMode: boolean;
  /** Automatically match macOS CoreAudio hardware sample rate to the playing lossless stream. */
  autoSampleRateSwitch: boolean;
  /** Exclusive DAC Mode (macOS CoreAudio Hog Mode): bypasses system mixer when playing lossless audio. */
  exclusiveAudioMode: boolean;
}

interface PlayerState extends Settings {
  /** The whole timeline: what played, what plays, what's next (playback/queue/timeline.ts). */
  queue: QueueEntry[];
  /** The playing entry in [queue]; -1 when nothing is loaded. */
  index: number;
  nowPlaying: NowPlaying | null;
  status: PlayerStatus;
  error: string | null;
  /** Bumped whenever the audio element in front changes (crossfade swaps them). */
  deck: number;
  /** Monotonic counters bumped by previous()/next() so UI skip icons animate on keyboard/thumbar skips too. */
  prevPulse: number;
  nextPulse: number;
  /** AutoMix's loop, while it runs: what it plans and when. */
  automixState: AutoDJSnapshot | null;
  /** A loop mix is playing from its decks: read the position from getPlayhead(), not the element. */
  mixing: boolean;

  /** Plays [tracks] as the context (an album, a playlist), from [startIndex]. */
  playTracks: (tracks: Track[], startIndex: number, source: QueueSource) => void;
  /** Plays one song on its own (search, home); AutoPlay carries on after it. */
  playTrack: (track: Track, source: QueueSource) => void;
  /**
   * "Start radio": the song's station (YouTube Music's RDAMVM mix). A song
   * already playing keeps playing and its station replaces what's after it.
   */
  startRadio: (track: Track) => Promise<void>;
  /** Plays a bare video id (the Debug page). */
  playVideo: (videoId: string, hint?: Partial<Omit<NowPlaying, 'videoId'>>) => Promise<void>;
  playNext: (tracks: Track[], source?: QueueSource | null) => void;
  addToQueue: (tracks: Track[], source?: QueueSource | null) => void;
  /** Tapping a row in Up Next (QueueTimeline.computeJumpOrder). */
  jumpTo: (index: number) => void;
  removeAt: (index: number) => void;
  /** 1-tap vibe steering on an upcoming AutoPlay row ('more' boosts & re-seeds; 'less' skips & re-ranks). */
  steerAutoplay: (mode: 'more' | 'less', index: number) => void;
  /** Moves an upcoming row; both indices are into [queue] and after the playing one. */
  move: (from: number, to: number) => void;
  /** "Clear": the upcoming hand-queued tracks. The album or playlist and AutoPlay stay. */
  clearUpNext: () => void;
  next: () => void;
  previous: () => void;
  togglePlay: () => void;
  seek: (seconds: number) => void;
  toggleShuffle: () => void;
  cycleRepeat: () => void;
  setAutoplay: (on: boolean) => void;
  setMood: (mood: MoodMode) => void;
  setEnergyArc: (arc: EnergyArc) => void;
  setDiscoveryRatio: (ratio: number) => void;
  setGemHunter: (on: boolean) => void;
  setLoudnessNormalization: (on: boolean) => void;
  setReplayGainMode: (mode: 'track' | 'album') => void;
  setEqEnabled: (on: boolean) => void;
  setEqPreset: (preset: EqPresetId) => void;
  setEqBand: (index: number, gainDb: number) => void;
  setCrossfeed: (on: boolean) => void;
  setSpatialStage: (on: boolean) => void;
  setNightMode: (on: boolean) => void;
  setVocalReduction: (amount: number) => void;
  setVolume: (volume: number) => void;
  toggleMute: () => void;
  setCrossfade: (seconds: number) => void;
  setAutomix: (on: boolean) => void;
  setAutomixBars: (bars: number) => void;
  setAutomixOutroMode: (mode: AutomixOutroMode) => void;
  setShowNerdStats: (on: boolean) => void;
  setPreferMusicOnly: (on: boolean) => void;
  setPlaybackSpeed: (speed: number) => void;
  setSkipSilence: (on: boolean) => void;
  setOutputDeviceId: (deviceId: string) => Promise<void>;
  setBitPerfectMode: (on: boolean) => void;
  setAutoSampleRateSwitch: (on: boolean) => void;
  setExclusiveAudioMode: (on: boolean) => void;
}

// ---- Settings, kept across visits ---------------------------------------------------

const SETTINGS_KEY = 'bitchord:player';
const DEFAULT_SETTINGS: Settings = {
  shuffle: false,
  repeat: 'off',
  autoplay: true,
  mood: 'auto',
  energyArc: 'steady',
  discoveryRatio: 0.2,
  gemHunter: false,
  loudnessNormalization: true,
  replayGainMode: 'album',
  ...DEFAULT_DSP_SETTINGS,
  volume: 1,
  muted: false,
  crossfadeSec: 0,
  automix: false,
  automixBars: 16,
  automixOutroMode: 'smart',
  showNerdStats: false,
  preferMusicOnly: false,
  playbackSpeed: 1,
  skipSilence: false,
  outputDeviceId: 'default',
  bitPerfectMode: false,
  autoSampleRateSwitch: true,
  exclusiveAudioMode: false,
};

function loadSettings(): Settings {
  try {
    return { ...DEFAULT_SETTINGS, ...(JSON.parse(localStorage.getItem(SETTINGS_KEY) ?? '{}') as Partial<Settings>) };
  } catch {
    return DEFAULT_SETTINGS;
  }
}

function saveSettings(state: Settings) {
  const {
    shuffle,
    repeat,
    autoplay,
    mood,
    energyArc,
    discoveryRatio,
    gemHunter,
    loudnessNormalization,
    replayGainMode,
    eqEnabled,
    eqPreset,
    eqBands,
    crossfeed,
    spatialStage,
    nightMode,
    vocalReduction,
    volume,
    muted,
    crossfadeSec,
    automix,
    automixBars,
    automixOutroMode,
    showNerdStats,
    preferMusicOnly,
    playbackSpeed,
    skipSilence,
    outputDeviceId,
    bitPerfectMode,
    autoSampleRateSwitch,
    exclusiveAudioMode,
  } = state;
  localStorage.setItem(
    SETTINGS_KEY,
    JSON.stringify({
      shuffle,
      repeat,
      autoplay,
      mood,
      energyArc,
      discoveryRatio,
      gemHunter,
      loudnessNormalization,
      replayGainMode,
      eqEnabled,
      eqPreset,
      eqBands,
      crossfeed,
      spatialStage,
      nightMode,
      vocalReduction,
      volume,
      muted,
      crossfadeSec,
      automix,
      automixBars,
      automixOutroMode,
      showNerdStats,
      preferMusicOnly,
      playbackSpeed,
      skipSilence,
      outputDeviceId,
      bitPerfectMode,
      autoSampleRateSwitch,
      exclusiveAudioMode,
    }),
  );
}

// ---- Decks: two engines, so a crossfade can play the next track under this one ------------

interface Deck {
  engine: YouTubeEngine;
  audio: HTMLAudioElement;
  /** The crossfade's share of the volume, 0–1. */
  gain: number;
}

let decks: Deck[] | null = null;
let decksPromise: Promise<Deck[]> | null = null;
let active = 0;
/**
 * Position in seconds for a track restored on startup before the audio deck is
 * loaded. Cleared once `startAt` or `prefetchRestoredTrack` finishes loading.
 */
let restoredPositionSec: number | null = null;
/** Background prefetch state for a restored/synced track before the user clicks Play. */
let prefetching: { token: number; videoId: string; startPlay: boolean; seekToSec: number | null } | null = null;
let prefetchedVideoId: string | null = null;
let applyingPrefetch = false;

export function isApplyingPrefetch(): boolean {
  return applyingPrefetch;
}

/** The audio element in front, if playback has started at least once. */
export function getAudio(): HTMLAudioElement | null {
  return decks?.[active]?.audio ?? null;
}

/**
 * "Upgrade quality" for the song in front: its addons asked again now (engine.upgradeNow).
 * Null when it isn't on YouTube's own copy, or a look is already running.
 */
export function upgradeQuality(): Promise<boolean | null> {
  return decks?.[active]?.engine.upgradeNow() ?? Promise.resolve(null);
}

/** "Revert to original": the song in front, from an addon back to YouTube's own upload. */
export function revertToOriginal(): boolean {
  return decks?.[active]?.engine.revertToOriginal() ?? false;
}

/**
 * Where the song in front is, in seconds, and whether it's moving. Its
 * element, except while a loop mix plays it from a deck: then the mix's own
 * beat clock, which loops and follows the tempo ramp (the element is paused
 * underneath). The lyrics and the seek bars read this.
 */
export function getPlayhead(): { sec: number; paused: boolean } | null {
  const audio = getAudio();
  const { mixing, nowPlaying } = usePlayer.getState();
  if (mixing && graph && nowPlaying) {
    const sec = graph.dj.mixPlayhead(nowPlaying.videoId);
    if (sec !== null) return { sec, paused: false };
  }
  if (audio && (!prefetching || prefetching.startPlay)) return { sec: audio.currentTime, paused: audio.paused };
  if (nowPlaying && restoredPositionSec !== null) return { sec: restoredPositionSec, paused: true };
  return null;
}

let lastHardwareStatus: AudioHardwareStatus | null = null;
let lastAppliedHardwareRate: { deviceId: string | number; hz: number } | null = null;

function hasAudioCapability(): boolean {
  const detected = queryClient.getQueryData<DetectedExtension | null>(extensionQueryKey);
  return !!detected?.info.capabilities.includes('audio');
}

async function refreshHardwareAudioStatus(): Promise<AudioHardwareStatus | null> {
  if (!hasAudioCapability()) return null;
  const bridge = getBridge();
  if (!bridge) return null;
  try {
    const status = await bridge.call('audio.status', {});
    lastHardwareStatus = status;
    return status;
  } catch {
    return null;
  }
}

async function syncHardwareSampleRate(targetRateHz: number | null | undefined, isLossless: boolean): Promise<void> {
  const { autoSampleRateSwitch, bitPerfectMode } = usePlayer.getState();
  if (!hasAudioCapability()) return;
  if (!autoSampleRateSwitch && !bitPerfectMode) return;
  if (!isLossless || !targetRateHz || !Number.isFinite(targetRateHz) || targetRateHz <= 0) return;
  const bridge = getBridge();
  if (!bridge) return;
  const activeDeviceId = lastHardwareStatus?.deviceId ?? 'default';
  if (
    lastAppliedHardwareRate &&
    lastAppliedHardwareRate.deviceId === activeDeviceId &&
    lastAppliedHardwareRate.hz === targetRateHz &&
    lastHardwareStatus?.nominalSampleRateHz === targetRateHz
  ) {
    return;
  }
  try {
    const res = await bridge.call('audio.setSampleRate', { sampleRateHz: targetRateHz });
    lastHardwareStatus = res;
    if (res.supported && res.nominalSampleRateHz > 0) {
      lastAppliedHardwareRate = { deviceId: res.deviceId || activeDeviceId, hz: res.nominalSampleRateHz };
    }
    if (res.error) {
      trackLog.w(`CoreAudio sample-rate switch: ${res.error}`);
    } else if (res.supported) {
      trackLog.i(`CoreAudio hardware rate -> ${res.nominalSampleRateHz} Hz (${res.deviceName})`);
    }
  } catch (error) {
    trackLog.w(`CoreAudio sample-rate switch failed: ${String(error)}`);
  }
}

async function syncExclusiveAudioMode(enabled: boolean): Promise<void> {
  if (!hasAudioCapability()) return;
  const bridge = getBridge();
  if (!bridge) return;
  try {
    const res = await bridge.call('audio.setExclusiveMode', { enabled });
    lastHardwareStatus = res;
    if (res.error) {
      trackLog.w(`CoreAudio exclusive mode: ${res.error}`);
    } else if (res.supported) {
      trackLog.i(`CoreAudio exclusive mode ${res.exclusiveMode ? 'enabled' : 'disabled'} on ${res.deviceName}`);
    }
  } catch (error) {
    trackLog.w(`CoreAudio exclusive mode failed: ${String(error)}`);
  }
}

/** Live runtime snapshot of the active Web Audio / HTMLAudioElement graph for the Audio Pipeline dialog. */
export function getAudioPipelineRuntime(): AudioPipelineRuntime {
  const deck = decks?.[active] ?? null;
  const audio = deck?.audio ?? null;
  const ctx = graph?.ctx ?? null;

  let bufferedAheadSec: number | null = null;
  if (audio && audio.buffered.length > 0) {
    const t = audio.currentTime;
    for (let i = 0; i < audio.buffered.length; i++) {
      const start = audio.buffered.start(i);
      const end = audio.buffered.end(i);
      if (t >= start - 0.1 && t <= end) {
        bufferedAheadSec = Math.max(0, end - t);
        break;
      }
    }
  }

  const sinkFromCtx = ctx && 'sinkId' in ctx && typeof (ctx as AudioContext & { sinkId?: unknown }).sinkId === 'string'
    ? ((ctx as AudioContext & { sinkId: string }).sinkId || 'default')
    : null;
  const sinkFromAudio = audio && 'sinkId' in audio && typeof (audio as HTMLAudioElement & { sinkId?: unknown }).sinkId === 'string'
    ? ((audio as HTMLAudioElement & { sinkId: string }).sinkId || 'default')
    : null;

  const baseLatencySec = ctx?.baseLatency;
  const outputLatencySec = ctx && 'outputLatency' in ctx ? (ctx as AudioContext & { outputLatency?: number }).outputLatency : undefined;

  return {
    webAudioActive: ctx !== null,
    audioContextState: ctx?.state ?? null,
    outputSampleRateHz: ctx?.sampleRate ?? null,
    baseLatencyMs: typeof baseLatencySec === 'number' && Number.isFinite(baseLatencySec) && baseLatencySec > 0 ? Math.round(baseLatencySec * 1000) : null,
    outputLatencyMs: typeof outputLatencySec === 'number' && Number.isFinite(outputLatencySec) && outputLatencySec > 0 ? Math.round(outputLatencySec * 1000) : null,
    sinkId: sinkFromCtx ?? sinkFromAudio,
    bufferedAheadSec: bufferedAheadSec !== null ? Math.round(bufferedAheadSec * 10) / 10 : null,
    playbackRate: audio && Number.isFinite(audio.playbackRate) ? audio.playbackRate : null,
    deckGain: deck?.gain ?? 1,
    spectralStatus: qualityMonitor.status(),
    hardwareSampleRateHz: lastHardwareStatus?.supported ? lastHardwareStatus.nominalSampleRateHz : null,
    hardwareDeviceName: lastHardwareStatus?.supported && lastHardwareStatus.deviceName ? lastHardwareStatus.deviceName : null,
    exclusiveModeActive: Boolean(lastHardwareStatus?.supported && lastHardwareStatus.exclusiveMode),
    dspBypassed: isDspBypassed(currentDspSettings()),
    bitPerfectMode: usePlayer.getState().bitPerfectMode,
  };
}

const qualityMonitor = new StreamQualityMonitor();
let qualityMonitorTimer: number | null = null;
let loggedUpsampleForId: string | null = null;
let wakeListenersBound = false;

function ensureQualityMonitorLoop(): void {
  if (typeof window === 'undefined') return;
  if (!wakeListenersBound) {
    wakeListenersBound = true;
    const onWake = () => {
      const { status } = usePlayer.getState();
      if (graph?.ctx.state === 'suspended' && (status === 'playing' || status === 'buffering')) {
        void graph.ctx.resume();
      }
      if (status === 'playing' || status === 'buffering') {
        void decks?.[active]?.engine.refreshIfStale();
      }
    };
    window.addEventListener('online', onWake);
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible') onWake();
    });
  }
  if (qualityMonitorTimer !== null) return;
  qualityMonitorTimer = window.setInterval(() => {
    const { status, nowPlaying } = usePlayer.getState();
    const analyser = graph?.analyser;
    if (!analyser || !graph || status !== 'playing' || !nowPlaying) return;
    const result = qualityMonitor.sample(analyser, graph.ctx.sampleRate, true);
    if (result.spectralStatus === 'upsampled' && loggedUpsampleForId !== nowPlaying.videoId) {
      loggedUpsampleForId = nowPlaying.videoId;
      trackLog.w('spectral check: lossless stream rolls off sharply above 16 kHz (possible lossy transcode)', nowPlaying.videoId);
    }
    if (result.deadAirDetected && nowPlaying.stream?.mode === 'addon') {
      decks?.[active]?.engine.failoverDeadAir();
    }
  }, 1000);
}

/** Exposes the WebAudio AnalyserNode when the DSP/Automix graph is active. */
export function getAudioAnalyser(): AnalyserNode | null {
  return graph?.analyser ?? null;
}

/** The running Automix blend's beat (phase 0 on the beat), for the seek bar's pulse; null between blends. */
export function getMixBeat(): { phase: number | null } | null {
  return graph?.dj.mixBeat() ?? null;
}

function getDecks(): Promise<Deck[]> {
  decksPromise ??= (async () => {
    // Shaka, YouTube.js and googlevideo are the heavy part of the app; they
    // load on the first play, not with the page (prompt §3).
    const { YouTubeEngine } = await import('@/playback/youtube/engine');
    decks = [0, 1].map((n) => {
      const audio = new Audio();
      audio.preload = 'auto';
      // Media from another origin is silent inside an AudioContext unless it
      // is fetched with CORS (prompt §6, the Web Audio caveat).
      audio.crossOrigin = 'anonymous';
      const engine = new YouTubeEngine(audio);
      const deck: Deck = { engine, audio, gain: 1 };
      engine.onFatal = (videoId, message) => {
        if (decks?.[active] !== deck) return;
        trackLog.e(`stopped: ${message}`, videoId);
        usePlayer.setState({ status: 'error', error: message });
      };
      engine.onRecovered = (track) => {
        if (decks?.[active] !== deck) return;
        // Keep YouTube Music's title and artist: without the queue's track the
        // video's own ("Doja Cat - Woman" by "dojacatVEVO") would replace them.
        const { queue, index } = usePlayer.getState();
        const entry = queue[index];
        applyTrack(track, entry?.track.videoId === track.videoId ? entry.track : undefined);
      };
      engine.onMergeSource = (videoId, meta, stream) => swapSourceUpgrade(deck, videoId, meta, stream);
      bindElement(deck, n);
      return deck;
    });
    applyVolumes();
    applyPlaybackRate();
    void applyOutputDevice(usePlayer.getState().outputDeviceId);
    // For browser-driven tests: the elements aren't in the DOM.
    if (import.meta.env.DEV) Object.defineProperty(window, '__bcAudio', { get: getAudio, configurable: true });
    return decks;
  })();
  return decksPromise;
}

const silenceDetector = new SilenceDetector();
let silenceTimer: number | null = null;
let silenceBuffer: Float32Array<ArrayBuffer> | null = null;
let silenceSkipping = false;

function clampSpeed(speed: number): number {
  return Math.min(2, Math.max(0.5, Math.round(speed * 100) / 100));
}

function applyPlaybackRate(): void {
  const { playbackSpeed, bitPerfectMode } = usePlayer.getState();
  const base = bitPerfectMode ? 1 : clampSpeed(playbackSpeed);
  const rate = !bitPerfectMode && silenceSkipping ? SILENCE_SKIP_RATE : base;
  for (const deck of decks ?? []) {
    if (Math.abs(deck.audio.playbackRate - rate) > 0.005) {
      deck.audio.playbackRate = rate;
    }
  }
}

async function applyOutputDevice(deviceId: string): Promise<void> {
  const sinkTarget = !deviceId || deviceId === 'default' ? '' : deviceId;
  const ctx = graph?.ctx as (AudioContext & { setSinkId?: (id: string) => Promise<void> }) | undefined;
  if (ctx && typeof ctx.setSinkId === 'function') {
    try {
      await ctx.setSinkId(sinkTarget);
    } catch {
      // Fallback to element-level setSinkId or default device.
    }
  }
  for (const deck of decks ?? []) {
    const audioWithSink = deck.audio as HTMLAudioElement & { setSinkId?: (id: string) => Promise<void> };
    if (typeof audioWithSink.setSinkId === 'function') {
      try {
        await audioWithSink.setSinkId(sinkTarget);
      } catch {
        // Ignore unsupported device errors.
      }
    }
  }
}

function syncSkipSilence(): void {
  if (typeof window === 'undefined') return;
  const { skipSilence, bitPerfectMode } = usePlayer.getState();
  if (!skipSilence || bitPerfectMode) {
    if (silenceTimer !== null) {
      window.clearInterval(silenceTimer);
      silenceTimer = null;
    }
    if (silenceSkipping) {
      silenceSkipping = false;
      applyPlaybackRate();
    }
    silenceDetector.reset();
    return;
  }
  if (!graph && decks) {
    void ensureAutomix().then((g) => {
      if (g) void g.ctx.resume();
    });
  }
  if (silenceTimer !== null) return;
  silenceTimer = window.setInterval(() => {
    const { status, skipSilence: enabled, automix, bitPerfectMode: bitPerfect } = usePlayer.getState();
    const analyser = graph?.analyser;
    if (!enabled || bitPerfect || !analyser || status !== 'playing' || automix) {
      if (silenceSkipping) {
        silenceSkipping = false;
        applyPlaybackRate();
      }
      silenceDetector.reset();
      return;
    }
    if (!silenceBuffer || silenceBuffer.length !== analyser.fftSize) {
      silenceBuffer = new Float32Array(new ArrayBuffer(analyser.fftSize * 4));
    }
    analyser.getFloatTimeDomainData(silenceBuffer);
    const skipping = silenceDetector.update(silenceBuffer, performance.now());
    if (skipping !== silenceSkipping) {
      silenceSkipping = skipping;
      applyPlaybackRate();
    }
  }, 100);
}

// ---- Sleep timer (playback/sleepTimer.ts drives these) -------------------------------

/** The sleep timer's fade, 0–1, on top of the volume. */
let sleepGain = 1;
/** "After this song": called as the song ends, which then stops instead of moving on. */
let stopAfterTrack: (() => void) | null = null;

export function setSleepGain(gain: number): void {
  const next = Math.min(1, Math.max(0, gain));
  if (Math.abs(next - sleepGain) < 0.002) return;
  sleepGain = next;
  applyVolumes();
}

export function setStopAfterTrack(callback: (() => void) | null): void {
  stopAfterTrack = callback;
}

/** The sleep timer running out: playback pauses where it is. */
export function pauseForSleep(): void {
  const { status } = usePlayer.getState();
  const audio = getAudio();
  if (graph?.dj.loopMixing) cancelCrossfade();
  if (prefetching) prefetching.startPlay = false;
  if (status === 'playing' || status === 'buffering' || (audio && !audio.paused)) usePlayer.getState().togglePlay();
  else if (status === 'loading') usePlayer.setState({ status: 'paused' });
}

function loudnessGain(): number {
  const { loudnessNormalization, bitPerfectMode, replayGainMode, nowPlaying, queue, index, shuffle } = usePlayer.getState();
  if (bitPerfectMode || !loudnessNormalization) return 1;
  // Preserve mastering dynamics when playing an unshuffled album straight through in album mode.
  if (replayGainMode === 'album' && queue[index]?.source?.type === 'album' && !shuffle) return 1;
  const db = nowPlaying?.loudnessDb;
  if (typeof db !== 'number' || !Number.isFinite(db)) return 1;
  return Math.min(1.35, Math.max(0.55, Math.pow(10, -db / 20)));
}

function applyVolumes() {
  const { volume, muted, bitPerfectMode } = usePlayer.getState();
  const effectiveVolume = bitPerfectMode ? (muted ? 0 : 1) : (muted ? 0 : Math.min(1, Math.max(0, volume)));
  const level = effectiveVolume * sleepGain * loudnessGain();
  if (graph) {
    // Routed through Web Audio: the elements stay at 1 and the graph carries volume, leveling, and the fade.
    const now = graph.ctx.currentTime;
    graph.master.gain.setTargetAtTime(level, now, 0.015);
    (decks ?? []).forEach((deck, n) => {
      deck.audio.volume = 1;
      graph!.decks[n]!.fader.gain.setTargetAtTime(deck.gain, now, 0.015);
    });
    return;
  }
  for (const deck of decks ?? []) deck.audio.volume = Math.min(1, Math.max(0, level * deck.gain));
}

// ---- AutoMix (playback/automix): the two decks routed through Web Audio, mixed like a DJ ----

let graph: AutomixGraph | null = null;
let graphPromise: Promise<AutomixGraph | null> | null = null;
/** The track AutoMix loaded on the back deck, for the handoff. */
let mixLoaded: { videoId: string; track: LoadedTrack } | null = null;
/**
 * A loop mix is running: the decks carry the sound and both elements are
 * paused or started by the mix, so their pause, waiting and ended events
 * aren't the user's and mustn't move the player.
 */
let holding = false;

/** Builds the Web Audio graph and the mix loop over the decks, once. */
function ensureAutomix(): Promise<AutomixGraph | null> {
  const all = decks;
  if (!all) return Promise.resolve(null);
  graphPromise ??= import('@/playback/automix').then(({ createAutomixGraph, analyzer }) => {
    const built = createAutomixGraph(
      all.map((d) => d.audio),
      (routed) => ({
        front: () => routed[active]!,
        back: () => routed[1 - active]!,
        current: () => {
          // A party doesn't mix: every member would blend on their own clock (the phone stops too).
          if (partyHooks?.inParty()) return null;
          const { queue, index, status } = usePlayer.getState();
          const entry = queue[index];
          return entry && status === 'playing' ? queued(entry) : null;
        },
        next: () => {
          // The sleep timer stops at this song's end: nothing to blend into.
          if (stopAfterTrack) return null;
          const plan = planNext(true);
          if (plan?.kind !== 'index') return null;
          const entry = plan.queue[plan.index]!;
          // Prefer Music Only: a blend plans against the song, never the video.
          if (musicOnlyActive() && !musicOnlyAnswered.has(entry.track.videoId)) {
            void convertMusicOnly(plan.index);
            return null;
          }
          return queued(entry);
        },
        upcoming: (limit) => {
          if (stopAfterTrack) return [];
          const { queue, index } = usePlayer.getState();
          if (index < 0) return [];
          return queue.slice(index + 1, index + 1 + limit).map(queued);
        },
        loadBack: async (videoId) => {
          const back = all[1 - active]!;
          back.gain = 1;
          applyVolumes();
          const entry = usePlayer.getState().queue.find((e) => e.track.videoId === videoId);
          try {
            const track = await back.engine.load(videoId, { autoplay: false, meta: entry ? metaOf(entry.track) : null, inParty: inParty(), youtubeFirst: true });
            mixLoaded = { videoId, track };
            return true;
          } catch (error) {
            if (!(error instanceof Error && error.name === 'SupersededError')) {
              trackLog.w(`automix couldn't load the next track: ${String(error)}`, videoId);
            }
            return false;
          }
        },
        handoff: automixHandoff,
        sungSpans,
        hold: (on) => {
          holding = on;
          usePlayer.setState(on ? { status: 'playing', mixing: true } : { mixing: false });
        },
        finished: () => {
          void all[1 - active]!.engine.stop().catch(() => {});
        },
      }),
      (snap) => usePlayer.setState({ automixState: snap }),
      {
        sampleRate:
          lastHardwareStatus?.supported && lastHardwareStatus.nominalSampleRateHz > 0
            ? lastHardwareStatus.nominalSampleRateHz
            : undefined,
      },
    );
    graph = built;
    applyVolumes();
    void applyOutputDevice(usePlayer.getState().outputDeviceId);
    if (import.meta.env.DEV) Object.assign(window, { __bcAutomix: built, __bcAnalyzer: analyzer });
    return built;
  });
  return graphPromise;
}

function queued(entry: QueueEntry) {
  return {
    videoId: entry.track.videoId,
    title: entry.track.title,
    artist: artistNames(entry.track),
    albumId: entry.track.album?.id ?? null,
    albumName: entry.track.album?.name ?? null,
    trackIndex: entry.track.index ?? null,
    sourceType: entry.source?.type ?? null,
    shuffled: usePlayer.getState().shuffle,
  };
}

/** How long the loop mix waits for a song's lyrics before planning from the vocal mask alone. */
const LYRICS_WAIT_MS = 8000;

/**
 * Where a queued song is sung, from its synced lyrics (the same lookup, and
 * cache, as the lyrics panel). Null when it has no synced lyrics or they
 * don't arrive in time; the loop mix then falls back on the vocal mask.
 */
async function sungSpans(videoId: string) {
  const { queue } = usePlayer.getState();
  const track = queue.find((e) => e.track.videoId === videoId)?.track;
  if (!track) return null;
  const [{ lookupLyrics }, { endMs, hasKnownEnd, isGap }, { sungSpansFromLines }] = await Promise.all([
    import('@/lyrics/repository'),
    import('@/lyrics/model'),
    import('@/playback/automix'),
  ]);
  const found = await Promise.race([
    lookupLyrics({
      videoId,
      title: track.title,
      artist: artistNames(track),
      durationMs: Math.round((track.durationSec ?? 0) * 1000),
      album: track.album?.name ?? null,
    }).catch(() => null),
    new Promise<null>((r) => setTimeout(() => r(null), LYRICS_WAIT_MS)),
  ]);
  if (!found?.synced) return null;
  return sungSpansFromLines(
    found.lines.map((l) => ({ timeMs: l.timeMs, endMs: hasKnownEnd(l) ? endMs(l) : null, blank: isGap(l) })),
  );
}

/** The blend's midpoint: the incoming track is the one playing now, as far as everything else knows. */
function automixHandoff() {
  if (!decks) return;
  const loaded = mixLoaded;
  mixLoaded = null;
  const outgoingVideoId = usePlayer.getState().nowPlaying?.videoId ?? null;
  const plan = planNext(true);
  const entry = plan?.kind === 'index' ? plan.queue[plan.index] : undefined;
  if (!plan || plan.kind !== 'index' || !entry || !loaded || entry.track.videoId !== loaded.videoId) {
    trackLog.w('automix handoff found the queue moved; playing on', loaded?.videoId ?? null);
    graph?.dj.cancel();
    return;
  }
  if (outgoingVideoId) {
    lastAutomixHandoff = { videoId: outgoingVideoId, at: Date.now() };
  }
  active = 1 - active;
  usePlayer.setState((s) => ({ queue: plan.queue, index: plan.index, deck: s.deck + 1, status: 'playing' }));
  applyTrack(loaded.track, entry.track);
  afterTrackStarted();
  intent();
}

function currentDspSettings(s = usePlayer.getState()) {
  return {
    eqEnabled: s.eqEnabled,
    eqPreset: s.eqPreset,
    eqBands: s.eqBands,
    crossfeed: s.crossfeed,
    spatialStage: s.spatialStage,
    nightMode: s.nightMode,
    vocalReduction: s.vocalReduction,
    bitPerfect: s.bitPerfectMode,
  };
}

/** Applies DSP settings to the WebAudio graph, building the graph if any DSP feature or Automix is active. */
function syncAudioDsp() {
  const state = usePlayer.getState();
  const dsp = currentDspSettings(state);
  if (graph) {
    graph.dsp.apply(dsp);
    return;
  }
  if (!state.bitPerfectMode && (state.automix || isDspActive(dsp))) {
    void ensureAutomix().then((g) => {
      if (!g) return;
      void g.ctx.resume();
      g.dsp.apply(currentDspSettings());
    });
  }
}

/** Starts or stops the mix loop to match the setting; the first start builds the graph. */
function syncAutomix() {
  syncAudioDsp();
  if (!usePlayer.getState().automix || usePlayer.getState().bitPerfectMode) {
    graph?.dj.stop();
    return;
  }
  void ensureAutomix().then((g) => {
    const { automix, automixBars, automixOutroMode } = usePlayer.getState();
    if (!g || !automix) return;
    void g.ctx.resume();
    g.dsp.apply(currentDspSettings());
    g.dj.transitionBars = automixBars;
    g.dj.outroMode = automixOutroMode;
    g.dj.start();
  });
}

function extensionReady(): boolean {
  const detected = queryClient.getQueryData<DetectedExtension | null>(extensionQueryKey);
  return !!detected?.info.capabilities.includes('yt');
}

const artistNames = (track: Track) => track.artists.map((a) => a.name).join(', ');

/** What the engine needs to find a queued track on an addon. */
function metaOf(track: Track): TrackMeta {
  return {
    title: track.title,
    artist: artistNames(track),
    album: track.album?.name ?? null,
    durationSec: track.durationSec,
    artworkUrl: track.thumbnail,
  };
}

function hintOf(track: Track, aliasVideoIds?: string[]): NowPlaying {
  return {
    videoId: track.videoId,
    aliasVideoIds,
    title: track.title,
    artist: artistNames(track),
    artworkUrl: track.thumbnail,
    durationSec: track.durationSec ?? 0,
    streamInfo: null,
    stream: null,
    format: null,
    loudnessDb: null,
  };
}

// ---- Prefer Music Only --------------------------------------------------------------
//
// The phone's MusicOnlyPlayback: a music video plays as its catalogue song, and
// never starts as the video first. A row's watch-queue entry pairs the two cuts,
// so the song is one lookup away. The playing row and the next one are converted
// ahead of time, which lets crossfade and Automix plan against the song.

/** How long a row waits for its audio version before playing the video's own audio. */
const MUSIC_ONLY_TIMEOUT_MS = 15_000;

/** Videos already answered, so a crossfade waits for the answer instead of starting the video. */
const musicOnlyAnswered = new Set<string>();
const musicOnlyPending = new Map<string, Promise<void>>();

/** Off in a party, where everyone hears the one cut. */
function musicOnlyActive(): boolean {
  return usePlayer.getState().preferMusicOnly && !partyHooks?.inParty();
}

/** The catalogue cut of [videoId], through the same cached lookup the player menu uses. */
function musicOnlyCut(videoId: string): Promise<Track | null> {
  return Promise.race([
    queryClient.fetchQuery({
      queryKey: ['music', 'audio-version', videoId],
      queryFn: async () => (await import('@/data/music/api')).fetchAudioVersion(videoId),
      staleTime: Infinity,
      retry: 0,
    }),
    new Promise<null>((resolve) => setTimeout(() => resolve(null), MUSIC_ONLY_TIMEOUT_MS)),
  ]).catch(() => null);
}

/**
 * Replaces queue[at] with its catalogue cut when it is a music video. A lookup
 * that finds nothing settles the row: it plays the video's own audio, without
 * the picture. Coalesced per video id, so a crossfade waiting on the answer
 * does not ask again on every tick.
 */
function convertMusicOnly(at: number): Promise<void> {
  if (!musicOnlyActive()) {
    console.warn('[music-only] inactive (setting off or in party)');
    return Promise.resolve();
  }
  const entry = usePlayer.getState().queue[at];
  if (!entry) return Promise.resolve();
  if (musicOnlyAnswered.has(entry.track.videoId)) {
    console.warn('[music-only] already answered', entry.track.videoId);
    return Promise.resolve();
  }
  const videoId = entry.track.videoId;
  const running = musicOnlyPending.get(videoId);
  if (running) return running;
  const run = (async () => {
    try {
      const cut = await musicOnlyCut(videoId);
      if (!cut || cut.videoId === videoId) {
        musicOnlyAnswered.add(videoId);
        console.warn('[music-only] no audio version for', videoId);
        return;
      }
      if (!musicOnlyActive()) return;
      const current = usePlayer.getState();
      const now = current.queue[at];
      // The queue may have moved while the lookup ran; only replace the same row.
      if (!now || now.entryId !== entry.entryId || now.track.videoId !== videoId) return;
      const track: Track = {
        ...cut,
        index: now.track.index,
        plays: now.track.plays,
        thumbnail: cut.thumbnail ?? now.track.thumbnail,
      };
      const aliases = [...new Set([...(now.aliasVideoIds ?? []), videoId])];
      usePlayer.setState({ queue: current.queue.map((e, i) => (i === at ? { ...now, track, aliasVideoIds: aliases } : e)) });
      musicOnlyAnswered.add(videoId);
      musicOnlyAnswered.add(cut.videoId);
      console.warn('[music-only] converted', videoId, '->', cut.videoId, cut.title);
      trackLog.i(`music only: '${now.track.title}' plays as its catalogue song`, cut.videoId);
    } finally {
      musicOnlyPending.delete(videoId);
    }
  })();
  musicOnlyPending.set(videoId, run);
  return run;
}

/** Converts the row after the playing one, so a crossfade or blend can start the song, not the video. */
function convertNextMusicOnly(): void {
  if (!musicOnlyActive()) return;
  const { index } = usePlayer.getState();
  if (index >= 0) void convertMusicOnly(index + 1);
}

// ---- Listen Together's two doors (playback/PartySync.kt) ----------------------------
//
// Every user action reports an intent through [partyHooks]; that is how the
// party hears about it. What the party does to this player goes through
// [partyPlayer] instead, which reports nothing, so a correction can never
// come back around as a control.

export interface PartyHooks {
  /** The user did something to playback, or the queue moved on by itself. */
  onIntent(): void;
  /** True when a resume must wait for the party's scheduled start (partySync starts it). */
  shouldDeferPlay(): boolean;
  /** A listener in a host-locked party: play/pause is theirs alone. True when handled. */
  onLockedTransport(playing: boolean): boolean;
  /** In a party, AutoPlay is the party's: one elected member tops up the shared queue. */
  inParty(): boolean;
}

let partyHooks: PartyHooks | null = null;
export function setPartyHooks(hooks: PartyHooks | null): void {
  partyHooks = hooks;
}
const intent = () => partyHooks?.onIntent();
const inParty = () => !!partyHooks?.inParty();

// ---- Store ------------------------------------------------------------------------

/** Each load gets a number; an answer for an older one is dropped. */
let loadToken = 0;
/** Canonical positions of the queue before shuffle, for turning it off again. */
let canonical: Map<string, number> | null = null;
/** Tracks the most recent AutoMix handoff so quick back-skips rescue that song's outro. */
let lastAutomixHandoff: { videoId: string; at: number } | null = null;

export const usePlayer = create<PlayerState>()((set, get) => ({
  ...loadSettings(),
  queue: [],
  index: -1,
  nowPlaying: null,
  status: 'idle',
  error: null,
  deck: 0,
  prevPulse: 0,
  nextPulse: 0,
  automixState: null,
  mixing: false,

  playTracks(tracks, startIndex, source) {
    if (!tracks.length) return;
    const { queue, index, shuffle } = get();
    const built = buildContextQueue(queue, index, tracks, startIndex, source);
    if (shuffle) {
      canonical = positions(built.timeline);
      set({ queue: shuffledStartingOrder(built.timeline, built.startIndex) });
      void startAt(0);
    } else {
      canonical = null;
      set({ queue: built.timeline });
      void startAt(built.startIndex);
    }
    intent();
  },

  playTrack(track, source) {
    const { queue, index } = get();
    canonical = null;
    set({ queue: buildOneOffQueue(queue, index, track, source) });
    void startAt(0);
    intent();
  },

  async startRadio(track) {
    const source: QueueSource = { title: `${track.title} Radio`, type: 'radio', id: `RDAMVM${track.videoId}` };
    const before = get();
    const alreadyPlaying = before.queue[before.index]?.track.videoId === track.videoId;
    if (alreadyPlaying) {
      // The song plays on; the rest of the queue is about to be its station.
      set({ queue: before.queue.slice(0, before.index + 1) });
    } else {
      canonical = null;
      set({ queue: [asEntry(track, 'context', source)] });
      void startAt(0);
    }
    intent();
    try {
      const { fetchRadio } = await import('@/data/music/api');
      const { candidates, seedIsVideo } = await fetchRadio(track.videoId);
      const now = get();
      // Moved on while the station loaded: it's no longer wanted.
      if (now.queue[now.index]?.track.videoId !== track.videoId) return;
      const extra = buildMoodRankedAutoplayDetailed({
        existing: now.queue.map((e) => e.track),
        radioCandidates: candidates,
        limit: RADIO_LENGTH,
        preferVideo: seedIsVideo && !musicOnlyActive(),
        mood: now.mood,
        energyArc: now.energyArc,
        discoveryRatio: now.discoveryRatio,
        gemHunter: now.gemHunter,
      });
      set({
        queue: [...now.queue, ...extra.map((item) => asEntry(item.track, 'context', source, undefined, item.reason))],
      });
      scheduleAutoplayPreanalysis(extra.map((item) => item.track));
      exhaustedSeeds.delete(track.videoId);
      trackLog.i(`radio: ${extra.length} tracks from ${track.title}`, track.videoId);
    } catch (error) {
      trackLog.w(`couldn't load the radio: ${String(error)}`, track.videoId);
      throw error;
    }
  },

  async playVideo(videoId, hint = {}) {
    get().playTrack(
      {
        videoId,
        title: hint.title ?? '',
        artists: hint.artist ? [{ name: hint.artist, id: null }] : [],
        album: null,
        durationSec: hint.durationSec ?? null,
        explicit: false,
        thumbnail: hint.artworkUrl ?? null,
        index: null,
        plays: null,
      },
      { title: 'Debug', type: 'other' },
    );
  },

  playNext(tracks, source = null) {
    insertUser(tracks, source, true);
    intent();
  },

  addToQueue(tracks, source = null) {
    insertUser(tracks, source, false);
    intent();
  },

  jumpTo(target) {
    const { queue, index } = get();
    if (target === index) return;
    const jumped = applyJump(queue, index, target);
    if (!jumped) return;
    set({ queue: jumped.timeline });
    void startAt(jumped.index);
    intent();
  },

  removeAt(at) {
    const { queue, index } = get();
    if (at === index || at < 0 || at >= queue.length) return;
    const removed = queue[at];
    if (removed?.tier === 'autoplay') {
      recordMoodFeedback(removed.track, 'skip');
    }
    set({ queue: queue.filter((_, i) => i !== at), index: at < index ? index - 1 : index });
    if (removed?.tier === 'autoplay') rerankAutoplayQueue();
    void refillAutoplay();
    intent();
  },

  steerAutoplay(mode, at) {
    const { queue, index } = get();
    const target = queue[at];
    if (!target || at <= index) return;
    if (mode === 'less') {
      recordMoodFeedback(target.track, 'skip');
      set({ queue: queue.filter((_, i) => i !== at) });
      rerankAutoplayQueue();
      void refillAutoplay(true);
      intent();
      return;
    }
    recordMoodFeedback(target.track, 'favorite');
    const nextQueue = [...queue];
    const [picked] = nextQueue.splice(at, 1);
    if (picked) nextQueue.splice(index + 1, 0, { ...picked, reason: 'Boosted by you' });
    set({ queue: nextQueue });
    autoplaySeed = null;
    rerankAutoplayQueue();
    void refillAutoplay(true);
    intent();
  },

  move(from, to) {
    const { queue, index } = get();
    if (from <= index || to <= index || from >= queue.length || to >= queue.length || from === to) return;
    const next = [...queue];
    const [entry] = next.splice(from, 1);
    next.splice(to, 0, entry!);
    set({ queue: next });
    intent();
  },

  clearUpNext() {
    const { queue, index } = get();
    const drop = new Set(upcomingUserQueueIndices(queue.map((e) => e.tier), index));
    set({ queue: queue.filter((_, i) => !drop.has(i)) });
    intent();
  },

  next() {
    set((s) => ({ nextPulse: s.nextPulse + 1 }));
    void advance(false).then(intent);
  },

  previous() {
    set((s) => ({ prevPulse: s.prevPulse + 1 }));
    const { index, queue, repeat, automix } = get();
    const audio = getAudio();
    if (audio && audio.currentTime > BACK_RESTARTS_AFTER_SEC) return get().seek(0);
    if (automix && lastAutomixHandoff && Date.now() - lastAutomixHandoff.at <= 15_000) {
      markOutroPreserved(lastAutomixHandoff.videoId);
      lastAutomixHandoff = null;
    }
    if (index > 0) void startAt(index - 1);
    else if (repeat === 'all' && queue.length > 1) void startAt(queue.length - 1);
    else return get().seek(0);
    intent();
  },

  togglePlay() {
    // A loop mix holds both elements paused: settle it onto a playing song first.
    if (graph?.dj.loopMixing) cancelCrossfade();
    const audio = getAudio();
    const { nowPlaying, status, index } = get();
    if (!nowPlaying) return;
    if (prefetching && prefetching.videoId === nowPlaying.videoId) {
      prefetching.startPlay = !prefetching.startPlay;
      usePlayer.setState({ status: prefetching.startPlay ? 'loading' : 'paused' });
      intent();
      return;
    }
    const resuming = !audio || audio.paused || status === 'error';
    // A routed graph left suspended (no gesture when it was built) would play silence.
    if (resuming) void graph?.ctx.resume();
    // A listener in a party the host has locked: the press moves this device alone.
    if (partyHooks?.onLockedTransport(resuming)) return;
    if (!audio || status === 'error') {
      // A stopped, restored, or failed track starts again from where it was.
      void startAt(index, { startSec: audio?.currentTime ?? restoredPositionSec ?? 0 });
    } else if (audio.paused) {
      // In a party, a resume waits for the instant the server schedules for everyone.
      if (!partyHooks?.shouldDeferPlay()) {
        void decks?.[active]?.engine.refreshIfStale().then((refreshed) => {
          if (!refreshed) void audio.play().catch((e: unknown) => trackLog.w(`play() refused: ${String(e)}`));
        });
      }
    } else {
      cancelCrossfade();
      audio.pause();
    }
    intent();
  },

  seek(seconds) {
    const audio = getAudio();
    const { nowPlaying } = get();
    if (!audio || (prefetching && nowPlaying && prefetching.videoId === nowPlaying.videoId)) {
      if (!nowPlaying) return;
      const limit = nowPlaying.durationSec > 0 ? nowPlaying.durationSec : seconds;
      const clamped = Math.max(0, Math.min(seconds, limit));
      restoredPositionSec = clamped;
      if (prefetching) prefetching.seekToSec = clamped;
      usePlayer.setState((s) => ({ deck: s.deck + 1 }));
      return;
    }
    cancelCrossfade();
    if (
      get().automix &&
      nowPlaying &&
      nowPlaying.durationSec > 0 &&
      seconds < audio.currentTime &&
      seconds >= Math.max(0, nowPlaying.durationSec - 35)
    ) {
      markOutroPreserved(nowPlaying.videoId);
      graph?.dj.invalidateOutroPlan(nowPlaying.videoId);
    }
    audio.currentTime = Math.max(0, Math.min(seconds, audio.duration || seconds));
    updatePositionState();
    intent();
  },

  toggleShuffle() {
    const { queue, index, shuffle } = get();
    const head = queue.slice(0, index + 1);
    const upcoming = queue.slice(index + 1);
    if (!shuffle) {
      canonical = positions(queue);
      const order = shuffledUpcomingOrder(upcoming.map((e) => e.tier));
      set({ shuffle: true, queue: [...head, ...order.map((i) => upcoming[i]!)] });
    } else {
      // Back to the order the queue had, by section; tracks added since keep their place at the end.
      const known = canonical ?? new Map<string, number>();
      const restored = upcoming
        .map((entry, i) => ({ i, at: known.get(entry.entryId) ?? Number.MAX_SAFE_INTEGER - upcoming.length + i }))
        .sort((a, b) => a.at - b.at)
        .map((x) => x.i);
      const order = sectionedOrder(restored, upcoming.map((e) => e.tier));
      canonical = null;
      set({ shuffle: false, queue: [...head, ...order.map((i) => upcoming[i]!)] });
    }
    saveSettings(get());
  },

  cycleRepeat() {
    const repeat: RepeatMode = { off: 'all', all: 'one', one: 'off' }[get().repeat] as RepeatMode;
    set({ repeat });
    saveSettings(get());
    if (repeat === 'off') void refillAutoplay(true);
  },

  setAutoplay(autoplay) {
    set({ autoplay });
    saveSettings(get());
    if (autoplay) void refillAutoplay(true);
    else {
      // Turning it off takes the radio out of what's to come.
      const { queue, index } = get();
      set({ queue: queue.filter((e, i) => i <= index || e.tier !== 'autoplay') });
    }
  },

  setMood(mood) {
    set({ mood });
    saveSettings(get());
    const { queue, index, autoplay, repeat } = get();
    set({ queue: queue.filter((e, i) => i <= index || e.tier !== 'autoplay') });
    autoplaySeed = null;
    if (autoplay && repeat === 'off' && index >= 0) {
      void refillAutoplay(true);
    }
  },

  setEnergyArc(energyArc) {
    set({ energyArc });
    saveSettings(get());
    const { queue, index, autoplay, repeat } = get();
    set({ queue: queue.filter((e, i) => i <= index || e.tier !== 'autoplay') });
    autoplaySeed = null;
    if (autoplay && repeat === 'off' && index >= 0) {
      void refillAutoplay(true);
    }
  },

  setDiscoveryRatio(discoveryRatio) {
    const clamped = Math.min(0.6, Math.max(0, discoveryRatio));
    set({ discoveryRatio: clamped });
    saveSettings(get());
    const { queue, index, autoplay, repeat } = get();
    set({ queue: queue.filter((e, i) => i <= index || e.tier !== 'autoplay') });
    autoplaySeed = null;
    if (autoplay && repeat === 'off' && index >= 0) {
      void refillAutoplay(true);
    }
  },

  setGemHunter(gemHunter) {
    set({ gemHunter });
    saveSettings(get());
    const { queue, index, autoplay, repeat } = get();
    set({ queue: queue.filter((e, i) => i <= index || e.tier !== 'autoplay') });
    autoplaySeed = null;
    if (autoplay && repeat === 'off' && index >= 0) {
      void refillAutoplay(true);
    }
  },

  setLoudnessNormalization(loudnessNormalization) {
    set({ loudnessNormalization });
    applyVolumes();
    saveSettings(get());
  },

  setReplayGainMode(replayGainMode) {
    set({ replayGainMode });
    applyVolumes();
    saveSettings(get());
  },

  setEqEnabled(eqEnabled) {
    set({ eqEnabled });
    syncAudioDsp();
    saveSettings(get());
  },

  setEqPreset(eqPreset) {
    const eqBands = eqPreset === 'custom' ? normalizeEqBands(get().eqBands) : presetBandsFor(eqPreset);
    set({ eqPreset, eqBands, eqEnabled: eqPreset === 'flat' ? get().eqEnabled : true });
    syncAudioDsp();
    saveSettings(get());
  },

  setEqBand(index, gainDb) {
    if (index < 0 || index >= 10) return;
    const next = normalizeEqBands(get().eqBands);
    next[index] = Math.max(-12, Math.min(12, Math.round(gainDb * 2) / 2));
    set({ eqEnabled: true, eqPreset: 'custom', eqBands: next });
    syncAudioDsp();
    saveSettings(get());
  },

  setCrossfeed(crossfeed) {
    set({ crossfeed });
    syncAudioDsp();
    saveSettings(get());
  },

  setSpatialStage(spatialStage) {
    set({ spatialStage });
    syncAudioDsp();
    saveSettings(get());
  },

  setNightMode(nightMode) {
    set({ nightMode });
    syncAudioDsp();
    saveSettings(get());
  },

  setVocalReduction(vocalReduction) {
    set({ vocalReduction: Math.max(0, Math.min(1, vocalReduction)) });
    syncAudioDsp();
    saveSettings(get());
  },

  setVolume(volume) {
    const clamped = Math.min(1, Math.max(0, volume));
    set({ volume: clamped, muted: false });
    applyVolumes();
    saveSettings(get());
    if (get().bitPerfectMode && hasAudioCapability() && lastHardwareStatus?.supported && lastHardwareStatus.hardwareVolume !== null) {
      void getBridge()
        ?.call('audio.setHardwareVolume', { volume: clamped })
        .then((res) => {
          if (res) lastHardwareStatus = res;
        })
        .catch(() => {});
    }
  },

  toggleMute() {
    set({ muted: !get().muted });
    applyVolumes();
    saveSettings(get());
  },

  setCrossfade(crossfadeSec) {
    set({ crossfadeSec, automix: false });
    saveSettings(get());
    syncAutomix();
  },

  setAutomix(automix) {
    set({ automix, automixState: automix ? get().automixState : null });
    saveSettings(get());
    syncAutomix();
  },

  setAutomixBars(automixBars) {
    set({ automixBars });
    saveSettings(get());
    if (graph) graph.dj.transitionBars = automixBars;
  },

  setAutomixOutroMode(automixOutroMode) {
    set({ automixOutroMode });
    saveSettings(get());
    if (graph) graph.dj.outroMode = automixOutroMode;
  },


  setShowNerdStats(showNerdStats) {
    set({ showNerdStats });
    saveSettings(get());
  },

  setPreferMusicOnly(preferMusicOnly) {
    set({ preferMusicOnly });
    saveSettings(get());
    if (!preferMusicOnly) return;
    const { index, status } = get();
    if (index < 0) return;
    // A video already playing is swapped for its song, at the same position.
    const audio = getAudio();
    const swapping = !!audio && (status === 'playing' || status === 'paused' || status === 'buffering' || status === 'error');
    const startSec = audio?.currentTime ?? 0;
    const autoplay = status !== 'paused';
    const before = get().queue[index]?.track.videoId;
    void convertMusicOnly(index).then(() => {
      const state = get();
      if (!swapping || state.index !== index || state.queue[index]?.track.videoId === before) return;
      void startAt(index, { startSec, autoplay });
    });
    void convertMusicOnly(index + 1);
  },

  setPlaybackSpeed(speed) {
    const playbackSpeed = clampSpeed(speed);
    set({ playbackSpeed });
    applyPlaybackRate();
    saveSettings(get());
  },

  setSkipSilence(skipSilence) {
    set({ skipSilence });
    syncSkipSilence();
    saveSettings(get());
  },

  async setOutputDeviceId(outputDeviceId) {
    const next = outputDeviceId || 'default';
    set({ outputDeviceId: next });
    saveSettings(get());
    await applyOutputDevice(next);
  },

  setBitPerfectMode(bitPerfectMode) {
    set({ bitPerfectMode });
    syncAudioDsp();
    syncAutomix();
    applyPlaybackRate();
    syncSkipSilence();
    applyVolumes();
    saveSettings(get());
    const s = get();
    if (bitPerfectMode && s.nowPlaying?.stream) {
      const claimedLossless = !!(s.nowPlaying.stream.bitDepth || /^(FLAC|ALAC|WAV|PCM|AIFF)$/i.test(s.nowPlaying.stream.codec ?? ''));
      void syncHardwareSampleRate(s.nowPlaying.stream.sampleRateHz, claimedLossless);
    } else if (!bitPerfectMode && !s.autoSampleRateSwitch && !s.exclusiveAudioMode && hasAudioCapability()) {
      void getBridge()?.call('audio.restore', {}).then((res) => {
        if (res) lastHardwareStatus = res;
      }).catch(() => {});
    }
  },

  setAutoSampleRateSwitch(autoSampleRateSwitch) {
    set({ autoSampleRateSwitch });
    saveSettings(get());
    const s = get();
    if (autoSampleRateSwitch && s.nowPlaying?.stream) {
      const claimedLossless = !!(s.nowPlaying.stream.bitDepth || /^(FLAC|ALAC|WAV|PCM|AIFF)$/i.test(s.nowPlaying.stream.codec ?? ''));
      void syncHardwareSampleRate(s.nowPlaying.stream.sampleRateHz, claimedLossless);
    }
  },

  setExclusiveAudioMode(exclusiveAudioMode) {
    set({ exclusiveAudioMode });
    saveSettings(get());
    void syncExclusiveAudioMode(exclusiveAudioMode);
  },
}));

// For browser-driven tests, next to __bcAudio.
if (import.meta.env.DEV) {
  Object.assign(window, {
    __bcPlayer: usePlayer,
    // AutoMix's analysis self-test: expect BPM ≈ 123.93 and Camelot 8A.
    __automixSelfTest: () => import('@/playback/automix/analysis/selftest').then((m) => m.analysisSelfTest()),
  });
}

function positions(queue: readonly QueueEntry[]): Map<string, number> {
  return new Map(queue.map((e, i) => [e.entryId, i]));
}

function insertUser(tracks: Track[], source: QueueSource | null, isNext: boolean) {
  if (!tracks.length) return;
  const { queue, index } = usePlayer.getState();
  const entries = tracks.map((t) => asEntry(t, 'user', source));
  if (index < 0) {
    usePlayer.setState({ queue: entries });
    void startAt(0);
    return;
  }
  const at = userQueueInsertionIndex(queue, index, isNext);
  usePlayer.setState({ queue: [...queue.slice(0, at), ...entries, ...queue.slice(at)] });
}

// ---- Loading and moving through the queue -------------------------------------------

/** Live engagement tracker for Spotify BaRT-style <30s skip vs >80% completion rewards. */
let activeListen: { track: Track; maxSec: number } | null = null;

function flushListenFeedback(reason?: 'ended' | 'repeat'): void {
  if (!activeListen) return;
  const { track, maxSec } = activeListen;
  if (reason === 'repeat') {
    recordMoodFeedback(track, 'repeat');
    activeListen.maxSec = 0;
    return;
  }
  activeListen = null;
  if (reason === 'ended') {
    recordMoodFeedback(track, 'complete');
    return;
  }
  if (maxSec >= 2) {
    const outcome = classifyListenOutcome(maxSec, track.durationSec);
    recordMoodFeedback(track, outcome);
    if (outcome === 'skip') rerankAutoplayQueue();
  }
}

function rerankAutoplayQueue() {
  const { queue, index, mood, energyArc, discoveryRatio, gemHunter } = usePlayer.getState();
  if (index < 0 || index >= queue.length - 1) return;
  const head = queue.slice(0, index + 1);
  const upcoming = queue.slice(index + 1);
  const manual = upcoming.filter((e) => e.tier !== 'autoplay');
  const auto = upcoming.filter((e) => e.tier === 'autoplay');
  if (auto.length <= 1) return;
  const anchorTracks = [...head.map((e) => e.track), ...manual.map((e) => e.track)];
  const reranked = rerankQueuedAutoplay(
    anchorTracks,
    auto.map((e) => e.track),
    { mood, energyArc, discoveryRatio, gemHunter },
  );
  const byId = new Map(auto.map((e) => [e.track.videoId, e]));
  const nextAuto: QueueEntry[] = [];
  for (const item of reranked) {
    const orig = byId.get(item.track.videoId);
    if (orig) nextAuto.push({ ...orig, reason: item.reason });
  }
  if (nextAuto.length !== auto.length) return;
  usePlayer.setState({ queue: [...head, ...manual, ...nextAuto] });
}

/** Loads queue[at] into the deck in front and plays it. `auto` marks a move the player made on its own. */
async function startAt(at: number, { startSec = 0, auto = false, autoplay = true } = {}): Promise<void> {
  const state = usePlayer.getState();
  let entry = state.queue[at];
  if (!entry) return;
  if (activeListen && activeListen.track.videoId !== entry.track.videoId) {
    flushListenFeedback();
  }
  activeListen = { track: entry.track, maxSec: startSec };
  prefetching = null;
  prefetchedVideoId = null;
  restoredPositionSec = null;
  cancelCrossfade();
  const token = ++loadToken;

  if (!extensionReady() && !entry.track.videoId.startsWith('local:') && !entry.track.videoId.startsWith('webdav:') && !entry.track.videoId.startsWith('radio:')) {
    usePlayer.setState({
      index: at,
      nowPlaying: { ...hintOf(entry.track), title: entry.track.title || 'Can’t play this here yet' },
      status: 'error',
      error: 'YouTube playback needs the BitChord extension.',
    });
    return;
  }

  usePlayer.setState({ index: at, nowPlaying: hintOf(entry.track, entry.aliasVideoIds), status: 'loading', error: null });
  updateMediaSession(usePlayer.getState().nowPlaying);
  try {
    // Prefer Music Only: the song, not the video, is what the deck loads.
    if (musicOnlyActive()) {
      await convertMusicOnly(at);
      if (token !== loadToken) return;
      const converted = usePlayer.getState().queue[at];
      if (!converted) return;
      if (converted.track.videoId !== entry.track.videoId) {
        entry = converted;
        usePlayer.setState({ nowPlaying: hintOf(entry.track, entry.aliasVideoIds) });
        updateMediaSession(usePlayer.getState().nowPlaying);
      }
    }
    const all = await getDecks();
    const deck = all[active]!;
    all[1 - active]!.engine.stop().catch(() => {});
    deck.gain = 1;
    applyVolumes();
    const track = await deck.engine.load(entry.track.videoId, { startSec, autoplay, meta: metaOf(entry.track), inParty: inParty() });
    if (token !== loadToken) return;
    applyTrack(track, entry.track);
    if (!autoplay) usePlayer.setState({ status: 'paused' });
    afterTrackStarted();
    convertNextMusicOnly();
    syncAutomix();
  } catch (error) {
    if (token !== loadToken || (error instanceof Error && error.name === 'SupersededError')) return;
    const message = error instanceof Error ? error.message : String(error);
    usePlayer.setState({ status: 'error', error: message });
    // A track the player reached on its own that can't play is skipped, as on the phone.
    if (auto && planNext(true)) {
      trackLog.w(`skipping: ${message}`, entry.track.videoId);
      setTimeout(() => {
        if (token === loadToken) void advance(true);
      }, 1500);
    }
  }
}

type NextPlan = { kind: 'repeat-one' } | { kind: 'index'; queue: QueueEntry[]; index: number };

/**
 * What comes after the playing track, without doing it. `auto` is a track
 * ending (repeat-one replays it); a Next tap moves on regardless.
 */
function planNext(auto: boolean): NextPlan | null {
  const { queue, index, repeat } = usePlayer.getState();
  if (auto && repeat === 'one') return { kind: 'repeat-one' };
  if (index + 1 < queue.length) return { kind: 'index', queue, index: index + 1 };
  if (repeat !== 'off' && queue.length) {
    // Round again: the hand-queued tracks have had their turn; the context repeats.
    const tiers = queue.map((e) => e.tier);
    const played = new Set(playedUserQueueIndices(tiers, index));
    const kept = queue.filter((e, i) => !played.has(i) && (e.tier !== 'user' || i > index));
    return kept.length ? { kind: 'index', queue: kept, index: 0 } : null;
  }
  return null;
}

async function advance(auto: boolean, autoplay = true): Promise<void> {
  let plan = planNext(auto);
  if (!plan && usePlayer.getState().autoplay) {
    await refillAutoplay(true);
    plan = planNext(auto);
  }
  if (!plan) {
    // The end: leave the last track loaded and paused, as a music app does.
    if (auto) usePlayer.setState({ status: 'paused' });
    return;
  }
  if (plan.kind === 'repeat-one') {
    flushListenFeedback('repeat');
    const audio = getAudio();
    if (audio) {
      audio.currentTime = 0;
      if (autoplay) void audio.play();
      else usePlayer.setState({ status: 'paused' });
    }
    return;
  }
  usePlayer.setState({ queue: plan.queue });
  await startAt(plan.index, { auto, autoplay });
}

/** Once a track is under way: prune hand-queued tracks already played, and top up AutoPlay. */
function afterTrackStarted() {
  const { queue, index } = usePlayer.getState();
  const played = new Set(playedUserQueueIndices(queue.map((e) => e.tier), index));
  if (played.size) {
    usePlayer.setState({
      queue: queue.filter((_, i) => !played.has(i)),
      index: index - [...played].filter((i) => i < index).length,
    });
  }
  const playing = usePlayer.getState().queue[usePlayer.getState().index]?.track;
  if (playing) void syncAcousticFingerprintFromAutomix(playing.videoId);
  void refillAutoplay();
  warmNextAddonSearch();
}

/** Asks the addons about the next 2 tracks ahead of time, so skips and gapless transitions start without waiting on their search. */
function warmNextAddonSearch() {
  const { queue, index } = usePlayer.getState();
  const upcoming = [queue[index + 1]?.track, queue[index + 2]?.track].filter(
    (t): t is Track => Boolean(t && t.title && !t.videoId.startsWith('radio:') && !t.videoId.startsWith('local:')),
  );
  if (!upcoming.length) return;
  void import('@/addons/resolve').then(({ warmAddonSearch }) => {
    for (const track of upcoming) warmAddonSearch(metaOf(track));
  });
}

// ---- AutoPlay ---------------------------------------------------------------------

/**
 * How many AutoPlay tracks wait after the playing one (Autoplay.MAX_QUEUED_AUTOPLAY).
 * Topped back up on every track change, as on the phone: a suggestion that
 * starts playing is replaced by a new one at the end, rather than the whole
 * station arriving in one burst once the queue has run dry.
 */
const MAX_QUEUED_AUTOPLAY = 10;
/** How many songs "Start radio" queues (the phone's radio page). */
const RADIO_LENGTH = 25;
let refilling: Promise<void> | null = null;
/** The track the last top-up was seeded from, so one track isn't asked about twice. */
let autoplaySeed: string | null = null;
/** Seeds that gave nothing new, so the same empty radio isn't asked for again. */
const exhaustedSeeds = new Set<string>();

/** Recent non-skipped YouTube seeds for Multi-Seed Radio Blending (2-3 track context fusion). */
const recentSeeds: Track[] = [];
let analyzerHooked = false;

function recordRecentSeed(track: Track) {
  if (!track.videoId || track.videoId.startsWith('src:')) return;
  const idx = recentSeeds.findIndex((t) => t.videoId === track.videoId);
  if (idx >= 0) recentSeeds.splice(idx, 1);
  recentSeeds.unshift(track);
  if (recentSeeds.length > 3) recentSeeds.length = 3;
}

function scheduleAutoplayPreanalysis(tracks: readonly Track[]) {
  if (partyHooks?.inParty() || !tracks.length) return;
  void import('@/playback/automix')
    .then(({ analyzer }) => {
      if (!analyzerHooked) {
        analyzerHooked = true;
        analyzer.subscribe(() => {
          const cur = usePlayer.getState();
          let syncedUpcoming = false;
          for (const entry of cur.queue.slice(Math.max(0, cur.index), cur.index + 6)) {
            if (analyzer.statusOf(entry.track.videoId) === 'done') {
              void syncAcousticFingerprintFromAutomix(entry.track.videoId).then((fp) => {
                if (fp && !syncedUpcoming) {
                  syncedUpcoming = true;
                  rerankAutoplayQueue();
                }
              });
            }
          }
        });
      }
      for (const track of tracks.slice(0, 3)) {
        if (track.videoId.startsWith('src:')) continue;
        analyzer.request(
          track.videoId,
          { title: track.title, artist: artistNames(track), album: track.album?.name },
          false,
        );
      }
    })
    .catch(() => {});
}

function pickDeepCutHop(
  candidates: ReadonlyArray<{ track: Track }>,
  excludeIds: Set<string>,
): Track | null {
  let best: Track | null = null;
  let bestPlays = Infinity;
  for (const c of candidates) {
    if (excludeIds.has(c.track.videoId) || c.track.videoId.startsWith('src:') || exhaustedSeeds.has(c.track.videoId)) {
      continue;
    }
    const plays = parsePlayCount(c.track.plays);
    if (plays !== null && plays < bestPlays) {
      bestPlays = plays;
      best = c.track;
    } else if (!best && plays === null) {
      best = c.track;
    }
  }
  return best;
}

/**
 * [anySeed]: when the playing track's radio has nothing new left, seed from
 * the latest earlier track in the queue whose radio still might (the empty
 * queue watchdog, ensureAutoplay).
 */
function refillAutoplay(force = false, anySeed = false): Promise<void> {
  const { autoplay, repeat, queue, index } = usePlayer.getState();
  if (!autoplay || repeat !== 'off' || index < 0) return Promise.resolve();
  // A party's AutoPlay goes through the server (party/partySync.ts), never straight onto this queue.
  if (partyHooks?.inParty()) return Promise.resolve();
  const needed = MAX_QUEUED_AUTOPLAY - queue.slice(index + 1).filter((e) => e.tier === 'autoplay').length;
  if (needed <= 0) return Promise.resolve();
  // Seeded from the playing track (loadAutoplayForCurrentTrack), not the queue's tail.
  const playing = queue[index]?.track;
  // An addon's row (src:…) has no YouTube radio: the latest YouTube track before it seeds instead.
  const seedable = (id: string) => !exhaustedSeeds.has(id) && !id.startsWith('src:');
  let seed = playing;
  if (seed && !seedable(seed.videoId) && (anySeed || seed.videoId.startsWith('src:'))) {
    seed = queue
      .slice(0, index)
      .reverse()
      .find((e) => seedable(e.track.videoId))?.track;
  }
  if (!playing || !seed || exhaustedSeeds.has(seed.videoId)) return Promise.resolve();
  if (!force && autoplaySeed === seed.videoId) return Promise.resolve();
  autoplaySeed = seed.videoId;
  recordRecentSeed(seed);
  const secondarySeed = recentSeeds.find((s) => s.videoId !== seed.videoId && !exhaustedSeeds.has(s.videoId));

  refilling ??= (async () => {
    try {
      const { fetchRadio } = await import('@/data/music/api');
      const [primaryRadio, secondaryRadio] = await Promise.all([
        fetchRadio(seed.videoId),
        secondarySeed ? fetchRadio(secondarySeed.videoId).catch(() => null) : Promise.resolve(null),
      ]);
      const currentAtFetch = usePlayer.getState();
      let combinedCandidates = secondaryRadio
        ? [...primaryRadio.candidates, ...secondaryRadio.candidates]
        : [...primaryRadio.candidates];

      // 2-hop deep-cut crawl when Gem Hunter or high exploration is active.
      if (currentAtFetch.gemHunter || currentAtFetch.discoveryRatio >= 0.45) {
        const hopSeed = pickDeepCutHop(
          combinedCandidates,
          new Set([seed.videoId, ...(secondarySeed ? [secondarySeed.videoId] : [])]),
        );
        if (hopSeed) {
          const deepRadio = await fetchRadio(hopSeed.videoId).catch(() => null);
          if (deepRadio?.candidates.length) {
            combinedCandidates = [...combinedCandidates, ...deepRadio.candidates];
          }
        }
      }

      const current = usePlayer.getState();
      const existingTracks = current.queue.map((e) => e.track);
      let extra = buildMoodRankedAutoplayDetailed({
        existing: existingTracks,
        radioCandidates: combinedCandidates,
        limit: needed,
        // Music-only stations stay on catalogue cuts even when a video seeded them.
        preferVideo: primaryRadio.seedIsVideo && !musicOnlyActive(),
        mood: current.mood,
        energyArc: current.energyArc,
        discoveryRatio: current.discoveryRatio,
        gemHunter: current.gemHunter,
      });

      // Fallback seed if the primary seed's radio yielded nothing new.
      if (!extra.length) {
        exhaustedSeeds.add(seed.videoId);
        const fallbackSeed =
          recentSeeds.find((s) => s.videoId !== seed.videoId && !exhaustedSeeds.has(s.videoId)) ??
          current.queue
            .slice(0, current.index)
            .reverse()
            .find((e) => seedable(e.track.videoId))?.track;
        if (fallbackSeed) {
          const fallbackRadio = await fetchRadio(fallbackSeed.videoId).catch(() => null);
          if (fallbackRadio?.candidates.length) {
            extra = buildMoodRankedAutoplayDetailed({
              existing: existingTracks,
              radioCandidates: fallbackRadio.candidates,
              limit: needed,
              preferVideo: fallbackRadio.seedIsVideo && !musicOnlyActive(),
              mood: current.mood,
              energyArc: current.energyArc,
              discoveryRatio: current.discoveryRatio,
              gemHunter: current.gemHunter,
            });
          }
        }
      }

      if (!extra.length) return;
      const source: QueueSource = { title: `${seed.title} Radio`, type: 'radio', id: `RDAMVM${seed.videoId}` };
      // Still on the same track? One that moved on gets its own top-up.
      if (current.queue[current.index]?.track.videoId !== playing.videoId || !current.autoplay) {
        autoplaySeed = null;
        return;
      }
      usePlayer.setState({
        queue: [...current.queue, ...extra.map((item) => asEntry(item.track, 'autoplay', source, undefined, item.reason))],
      });
      scheduleAutoplayPreanalysis(extra.map((item) => item.track));
      trackLog.i(`AutoPlay added ${extra.length} tracks from ${seed.title}'s radio`, seed.videoId);
    } catch (error) {
      trackLog.w(`AutoPlay couldn't load the radio: ${String(error)}`, seed.videoId);
      autoplaySeed = null;
    } finally {
      refilling = null;
    }
  })();
  return refilling;
}

/** How often an empty AutoPlay is asked for again while a track plays. */
const EMPTY_RETRY_MS = 15_000;
let lastEmptyRetry = 0;

/**
 * The watchdog for an AutoPlay that is on but has nothing after the playing
 * track. A top-up runs only when a track starts, so a radio that failed to
 * load (a network blip, the extension not ready yet), one dropped because the
 * track changed while it loaded, or a seed whose radio had nothing new left
 * the queue empty until the music stopped. Called as the track plays.
 */
function ensureAutoplay() {
  const { autoplay, repeat, queue, index, status } = usePlayer.getState();
  if (!autoplay || repeat !== 'off' || index < 0 || status !== 'playing' || partyHooks?.inParty()) return;
  if (index + 1 < queue.length || refilling) return;
  // Only addon rows so far: no YouTube radio to ask for (refillAutoplay's seed).
  if (queue.slice(0, index + 1).every((e) => e.track.videoId.startsWith('src:'))) return;
  const now = Date.now();
  if (now - lastEmptyRetry < EMPTY_RETRY_MS) return;
  lastEmptyRetry = now;
  trackLog.i('AutoPlay is on but nothing is queued; asking for the radio again', queue[index]?.track.videoId ?? null);
  void refillAutoplay(true, true);
}

// ---- Crossfade ----------------------------------------------------------------------

/**
 * The fade is stepped by a timer, not requestAnimationFrame: Chrome stops
 * frames altogether in a background tab, or a window covered by another,
 * which is where music usually plays from. The new track then sat at volume
 * 0 under the old one's end, silent until the tab was looked at again.
 * Timers keep running there (at most a second apart), and each step works
 * the volumes out from the clock, so a late step only lands further along.
 */
const FADE_STEP_MS = 40;

let fade: { token: number; frame: number; pending: boolean } | null = null;

function cancelCrossfade() {
  // AutoMix's blend or preloaded next track goes the same way as a fade: the deck in front plays on.
  if (graph && (graph.dj.mixing || mixLoaded)) {
    mixLoaded = null;
    graph.dj.cancel();
    if (decks) void decks[1 - active]!.engine.stop().catch(() => {});
  } else graph?.dj.cancel();
  if (!fade) return;
  clearTimeout(fade.frame);
  const wasPending = fade.pending;
  fade = null;
  if (!decks) return;
  // Whichever deck isn't in front stops; the one in front plays on at full volume.
  void decks[1 - active]!.engine.stop().catch(() => {});
  decks[active]!.gain = 1;
  applyVolumes();
  if (wasPending) loadToken++;
}

/** Called as the track in front plays: within the crossfade length of its end, start the next one underneath. */
function maybeCrossfade() {
  const state = usePlayer.getState();
  if (!decks || fade || stopAfterTrack || state.automix || state.bitPerfectMode || !state.crossfadeSec || state.status !== 'playing') return;
  const front = decks[active]!;
  const remaining = front.audio.duration - front.audio.currentTime;
  if (!Number.isFinite(remaining) || remaining > state.crossfadeSec || remaining < 1) return;
  const plan = planNext(true);
  if (!plan || plan.kind !== 'index') return;

  const entry = plan.queue[plan.index]!;
  // Prefer Music Only: wait for the song before starting the next track, never the video.
  if (musicOnlyActive() && !musicOnlyAnswered.has(entry.track.videoId)) {
    void convertMusicOnly(plan.index);
    return;
  }

  const back = decks[1 - active]!;
  const token = ++loadToken;
  fade = { token, frame: 0, pending: true };
  back.gain = 0;
  applyVolumes();
  trackLog.i(`crossfading into the next track over ${Math.round(remaining)}s`, entry.track.videoId);

  back.engine
    .load(entry.track.videoId, { autoplay: true, meta: metaOf(entry.track), inParty: inParty(), youtubeFirst: true })
    .then((track) => {
      if (!fade || fade.token !== token || !decks) return;
      fade.pending = false;
      const from = front;
      const to = back;
      // The new track is the one playing now, as far as everything else knows.
      active = 1 - active;
      usePlayer.setState((s) => ({ queue: plan.queue, index: plan.index, deck: s.deck + 1, status: 'playing' }));
      applyTrack(track, entry.track);
      afterTrackStarted();

      const length = Math.max(0.5, Math.min(from.audio.duration - from.audio.currentTime, usePlayer.getState().crossfadeSec)) * 1000;
      const started = performance.now();
      const step = () => {
        if (!fade || fade.token !== token) return;
        const t = Math.min(1, (performance.now() - started) / length);
        // Equal-power: the sum stays level through the middle.
        from.gain = Math.cos((t * Math.PI) / 2);
        to.gain = Math.sin((t * Math.PI) / 2);
        applyVolumes();
        if (t < 1 && !from.audio.ended) fade.frame = window.setTimeout(step, FADE_STEP_MS);
        else {
          fade = null;
          to.gain = 1;
          from.gain = 1;
          void from.engine.stop().catch(() => {});
          applyVolumes();
        }
      };
      step();
    })
    .catch((error: unknown) => {
      if (!fade || fade.token !== token) return;
      trackLog.w(`crossfade load failed: ${String(error)}; the next track starts when this one ends`, entry.track.videoId);
      fade = null;
      back.gain = 1;
      void back.engine.stop().catch(() => {});
      applyVolumes();
      // If the track in front already ended while this loaded, move on now.
      if (front.audio.ended) void advance(true);
    });
}

// ---- Convert to Audio / Video ----------------------------------------------------------

/** How long the two cuts overlap when one replaces the other (the phone's smoothSwapCurrentTrackVersion). */
const VERSION_FADE_MS = 1000;

/**
 * Convert to Audio / Convert to Video: the song in front swapped for its other
 * cut, landing on the same moment by YouTube's own time map where it pairs the
 * two (playback/versionSwitch.ts). The other cut loads on the spare deck while
 * this one plays on, then the two crossfade, so the switch has no gap. The
 * queue entry keeps its place and id; only its track changes.
 *
 * Not in a Listen Together party (which cut to hear is a local choice, and the
 * party plays one track for everyone), and not while a crossfade or Automix
 * blend is using the spare deck.
 */
export async function convertVersion(): Promise<void> {
  const { queue, index } = usePlayer.getState();
  const entry = queue[index];
  if (!entry || !decks || inParty() || entry.track.videoId.startsWith('src:')) return;
  const { otherVersionOf, markMissing, useVersionSwitch } = await import('@/playback/versionSwitch');
  if (useVersionSwitch.getState().switching) return;
  const stillHere = () => usePlayer.getState().queue[usePlayer.getState().index]?.entryId === entry.entryId;
  useVersionSwitch.setState({ switching: entry.track.videoId });
  try {
    const other = await otherVersionOf(entry.track);
    if (!stillHere()) return;
    if (!other) {
      markMissing(entry.track.videoId);
      return;
    }
    await swapVersion(entry, other.track, other.map, other.isVideo);
  } catch (error) {
    trackLog.w(`version switch failed: ${error instanceof Error ? error.message : String(error)}`, entry.track.videoId);
  } finally {
    useVersionSwitch.setState({ switching: null });
  }
}

async function swapVersion(entry: QueueEntry, target: Track, map: { map(ms: number): number } | null, targetIsVideo: boolean) {
  if (!decks) return;
  if (fade || graph?.dj.mixing || mixLoaded) {
    trackLog.d('version switch skipped: a blend is using the other deck', entry.track.videoId);
    return;
  }
  const front = decks[active]!;
  const back = decks[1 - active]!;
  const wasPlaying = !front.audio.paused;
  // Where this moment of the playing cut is in the other one.
  const landing = () => {
    const sec = getPlayhead()?.sec ?? front.audio.currentTime;
    return Math.max(0, map ? map.map(sec * 1000) / 1000 : sec);
  };
  const startSec = landing();
  trackLog.i(
    `converting to ${targetIsVideo ? 'video' : 'audio'} ${target.videoId}: ${front.audio.currentTime.toFixed(1)}s -> ${startSec.toFixed(1)}s${map ? " by YouTube's time map" : ''}`,
    entry.track.videoId,
  );
  const token = ++loadToken;
  fade = { token, frame: 0, pending: true };
  back.gain = 0;
  applyVolumes();
  let track: LoadedTrack;
  try {
    // A music video is heard for its own audio, so no addon stands in for it.
    track = await back.engine.load(target.videoId, { startSec, autoplay: wasPlaying, meta: metaOf(target), isVideo: targetIsVideo });
  } catch (error) {
    if (fade?.token === token) {
      fade = null;
      back.gain = 1;
      void back.engine.stop().catch(() => {});
      applyVolumes();
    }
    throw error;
  }
  if (!fade || fade.token !== token || !decks) return;
  // This cut played on while that one loaded: land on where it is now.
  if (wasPlaying) back.audio.currentTime = landing();
  fade.pending = false;
  const from = front;
  const to = back;
  active = 1 - active;
  usePlayer.setState((s) => ({
    queue: s.queue.map((e) =>
      e.entryId === entry.entryId
        ? { ...e, track: target, aliasVideoIds: [...new Set([...(e.aliasVideoIds ?? []), entry.track.videoId])] }
        : e,
    ),
    deck: s.deck + 1,
    status: wasPlaying ? 'playing' : 'paused',
  }));
  const updatedEntry = usePlayer.getState().queue.find((e) => e.entryId === entry.entryId);
  applyTrack(track, target, updatedEntry?.aliasVideoIds);
  syncAutomix();

  const finish = () => {
    fade = null;
    to.gain = 1;
    from.gain = 1;
    void from.engine.stop().catch(() => {});
    applyVolumes();
  };
  if (!wasPlaying) return finish();
  const started = performance.now();
  const step = () => {
    if (!fade || fade.token !== token) return;
    const t = Math.min(1, (performance.now() - started) / VERSION_FADE_MS);
    from.gain = Math.cos((t * Math.PI) / 2);
    to.gain = Math.sin((t * Math.PI) / 2);
    applyVolumes();
    if (t < 1) fade.frame = window.setTimeout(step, FADE_STEP_MS);
    else finish();
  };
  step();
}

// ---- Seamless Source Upgrade Merger (Equal-Power Crossfade) ---------------------------

/** Transition duration T (in seconds) for merging a normal source into an upgraded lossless source. */
const SOURCE_MERGE_DURATION_SEC = 0.75;
const MERGE_STEP_MS = 16;

function waitForAudioSeek(audio: HTMLAudioElement, targetSec: number, timeoutMs = 2500): Promise<void> {
  return new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      window.clearTimeout(timer);
      audio.removeEventListener('seeked', finish);
      audio.removeEventListener('canplay', finish);
      resolve();
    };
    const timer = window.setTimeout(finish, timeoutMs);
    audio.addEventListener('seeked', finish, { once: true });
    audio.currentTime = Math.max(0, targetSec);
    if (!audio.seeking && audio.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) finish();
  });
}

async function swapSourceUpgrade(
  fromDeck: Deck,
  videoId: string,
  meta: TrackMeta,
  stream: ResolvedAddonStream,
): Promise<SourceMergeResult> {
  if (!decks || decks[active] !== fromDeck || fade || graph?.dj.mixing || mixLoaded) {
    return 'unavailable';
  }
  const front = fromDeck;
  const remaining = front.audio.duration - front.audio.currentTime;
  if (Number.isFinite(remaining) && remaining < 30 && (usePlayer.getState().automix || usePlayer.getState().crossfadeSec > 0)) {
    return 'unavailable';
  }
  const back = decks[1 - active]!;
  const token = ++loadToken;
  fade = { token, frame: 0, pending: true };
  back.gain = 0;
  applyVolumes();

  const initialAt = front.audio.currentTime;
  trackLog.i(`merging ${summary(stream.format)} from ${stream.sourceName} via equal-power crossfade at ${initialAt.toFixed(1)}s`, videoId);

  let track: LoadedTrack;
  try {
    track = await back.engine.loadAddonStream(videoId, stream, meta, initialAt, false);
  } catch (error) {
    if (fade?.token === token) {
      fade = null;
      back.gain = 1;
      void back.engine.stop().catch(() => {});
      applyVolumes();
      return 'failed';
    }
    trackLog.d(`source merge aborted during load (${String(error)})`, videoId);
    return 'cancelled';
  }

  if (!fade || fade.token !== token || !decks || decks[active] !== front) {
    back.gain = 1;
    void back.engine.stop().catch(() => {});
    applyVolumes();
    return 'cancelled';
  }

  const wasPlaying = !front.audio.paused;
  // Re-align the newly buffered lossless deck to the normal deck's live playhead before fading.
  const driftSec = Math.abs(back.audio.currentTime - front.audio.currentTime);
  if (driftSec > 0.04) {
    await waitForAudioSeek(back.audio, front.audio.currentTime);
  }

  if (!fade || fade.token !== token || !decks || decks[active] !== front) {
    back.gain = 1;
    void back.engine.stop().catch(() => {});
    applyVolumes();
    return 'cancelled';
  }

  const stillPlaying = !front.audio.paused;
  if (stillPlaying) {
    try {
      await back.audio.play();
    } catch (error: unknown) {
      if (error instanceof DOMException && error.name === 'NotAllowedError') {
        trackLog.w('autoplay was blocked by the browser during source merge', videoId);
      } else {
        if (fade?.token === token) {
          fade = null;
          back.gain = 1;
          void back.engine.stop().catch(() => {});
          applyVolumes();
          return 'failed';
        }
        return 'cancelled';
      }
    }
    const postPlayDrift = Math.abs(back.audio.currentTime - front.audio.currentTime);
    if (postPlayDrift > 0.045) {
      back.audio.currentTime = Math.max(0, front.audio.currentTime);
    }
  }

  fade.pending = false;
  const from = front;
  const to = back;
  active = 1 - active;
  const { queue, index } = usePlayer.getState();
  const entry = queue[index];
  usePlayer.setState((s) => ({ deck: s.deck + 1, status: stillPlaying ? 'playing' : 'paused' }));
  applyTrack(track, entry?.track.videoId === track.videoId ? entry.track : undefined);

  const finish = () => {
    fade = null;
    to.gain = 1;
    from.gain = 1;
    void from.engine.stop().catch(() => {});
    applyVolumes();
  };

  if (!stillPlaying || !wasPlaying) {
    finish();
    return 'merged';
  }

  const t0 = to.audio.currentTime;
  const wallStarted = performance.now();
  const maxWallMs = (SOURCE_MERGE_DURATION_SEC + 2) * 1000;

  const step = () => {
    if (!fade || fade.token !== token) return;
    const { u, gainA, gainB } = equalPowerCrossfade(to.audio.currentTime, t0, SOURCE_MERGE_DURATION_SEC);
    from.gain = gainA;
    to.gain = gainB;
    applyVolumes();
    if (u < 1 && !from.audio.ended && performance.now() - wallStarted < maxWallMs) {
      fade.frame = window.setTimeout(step, MERGE_STEP_MS);
    } else {
      finish();
    }
  };
  step();
  return 'merged';
}

function applyTrack(track: LoadedTrack, from?: Track, aliasVideoIds?: string[]) {
  const activeEntry = usePlayer.getState().queue[usePlayer.getState().index];
  const resolvedAliases = aliasVideoIds ?? (activeEntry?.track.videoId === track.videoId ? activeEntry.aliasVideoIds : undefined);
  const nowPlaying: NowPlaying = {
    videoId: track.videoId,
    aliasVideoIds: resolvedAliases,
    // YouTube Music metadata (from the queue) beats the video's own title.
    title: from?.title || track.title,
    // Auto-generated YouTube channels are named "Artist - Topic".
    artist: (from && artistNames(from)) || track.author.replace(/ - Topic$/, ''),
    artworkUrl: from?.thumbnail ?? track.thumbnails[0]?.url ?? null,
    durationSec: track.durationSec || from?.durationSec || 0,
    streamInfo: `${track.format} via ${track.client}`,
    stream: { ...track.stream, client: track.client },
    format: track.format,
    loudnessDb: track.loudnessDb,
  };
  usePlayer.setState({ nowPlaying, error: null });
  const claimedLossless = !!(track.stream.bitDepth || /^(FLAC|ALAC|WAV|PCM|AIFF)$/i.test(track.stream.codec ?? ''));
  qualityMonitor.reset(claimedLossless);
  loggedUpsampleForId = null;
  ensureQualityMonitorLoop();
  void refreshHardwareAudioStatus().then(() => {
    void syncHardwareSampleRate(track.stream.sampleRateHz, claimedLossless);
    if (usePlayer.getState().exclusiveAudioMode) {
      void syncExclusiveAudioMode(true);
    }
  });
  silenceDetector.reset();
  silenceSkipping = false;
  applyPlaybackRate();
  syncSkipSilence();
  applyVolumes();
  updateMediaSession(nowPlaying);
  followVideo();
}

/** A music video's picture follows the deck in front (playback/youtube/videoDeck.ts, loaded with the engine). */
function followVideo() {
  const deck = decks?.[active];
  if (!deck) return;
  void import('@/playback/youtube/videoDeck').then((m) => m.followVideo(deck.engine, deck.audio));
}

const endedListeners = new Set<() => void>();
/** Called when the track in front plays to its end, before the queue moves on; a repeat-one loop included. */
export function onTrackEnded(listener: () => void): () => void {
  endedListeners.add(listener);
  return () => endedListeners.delete(listener);
}

/** The elements' own events are the source of truth for play state; only the deck in front speaks. */
function bindElement(deck: Deck, n: number) {
  const element = deck.audio;
  const inFront = () => active === n;
  const set = (status: PlayerStatus) => {
    if (!inFront() || holding) return;
    if (prefetching && !prefetching.startPlay) return;
    if (usePlayer.getState().status === 'error' && status !== 'playing') return;
    usePlayer.setState({ status });
  };
  element.addEventListener('playing', () => set('playing'));
  element.addEventListener('pause', () => {
    if (!element.ended) set('paused');
  });
  element.addEventListener('waiting', () => set('buffering'));
  element.addEventListener('ended', () => {
    if (!inFront() || holding) return;
    flushListenFeedback('ended');
    endedListeners.forEach((listener) => listener());
    // The sleep timer's "After this song": the next one is loaded, paused.
    if (stopAfterTrack) {
      const done = stopAfterTrack;
      stopAfterTrack = null;
      if (fade?.pending) cancelCrossfade();
      void advance(true, false).then(done);
      return;
    }
    // The track ran out before the crossfade's next one could start: give up
    // on the fade and play the next track here. Waiting on it was silence for
    // as long as that load took, which on a slow or failing load (each client
    // gets 15 s for first audio) came to half a minute.
    if (fade?.pending) cancelCrossfade();
    // AutoMix's outgoing track ran out before the blend's midpoint (a stall): the incoming one is already playing.
    if (graph?.dj.forceHandoff()) return;
    // The queue moving on by itself is the user's intent, as far as a party is concerned.
    void advance(true).then(intent);
  });
  element.addEventListener('timeupdate', () => {
    if (!inFront()) return;
    if (activeListen && Number.isFinite(element.currentTime)) {
      activeListen.maxSec = Math.max(activeListen.maxSec, element.currentTime);
    }
    maybeCrossfade();
    ensureAutoplay();
  });
  for (const event of ['durationchange', 'ratechange', 'seeked'] as const) {
    element.addEventListener(event, () => {
      if (inFront()) updatePositionState();
    });
  }
  element.addEventListener('play', () => {
    if (inFront() && 'mediaSession' in navigator) navigator.mediaSession.playbackState = 'playing';
  });
  element.addEventListener('pause', () => {
    if (inFront() && 'mediaSession' in navigator) navigator.mediaSession.playbackState = 'paused';
  });
}

// ---- Media Session (prompt §5.2 step 6) ---------------------------------------------

let handlersBound = false;

function updateMediaSession(track: NowPlaying | null) {
  if (!('mediaSession' in navigator)) return;
  const session = navigator.mediaSession;
  if (!track) {
    session.metadata = null;
    return;
  }
  session.metadata = new MediaMetadata({
    title: track.title,
    artist: track.artist,
    artwork: track.artworkUrl
      ? [96, 256, 512].map((px) => ({ src: artworkAtPixels(track.artworkUrl!, px), sizes: `${px}x${px}` }))
      : [],
  });

  if (handlersBound) return;
  handlersBound = true;
  const handle = (action: MediaSessionAction, handler: MediaSessionActionHandler | null) => {
    try {
      session.setActionHandler(action, handler);
    } catch {
      // Not every browser knows every action.
    }
  };
  const player = () => usePlayer.getState();
  // Through the store, so a party hears about them like any other press.
  // A loop mix holds the elements paused while it plays: that's playing, for the keys.
  const sounding = () => graph?.dj.loopMixing || getAudio()?.paused === false;
  handle('play', () => !sounding() && player().togglePlay());
  handle('pause', () => sounding() && player().togglePlay());
  handle('seekto', (details) => {
    if (details.seekTime !== undefined) player().seek(details.seekTime);
  });
  handle('seekbackward', (details) => player().seek((getAudio()?.currentTime ?? 0) - (details.seekOffset ?? 10)));
  handle('seekforward', (details) => player().seek((getAudio()?.currentTime ?? 0) + (details.seekOffset ?? 10)));
  handle('previoustrack', () => player().previous());
  handle('nexttrack', () => player().next());
}

function updatePositionState() {
  const audio = getAudio();
  if (!audio || !('mediaSession' in navigator) || !Number.isFinite(audio.duration) || audio.duration <= 0) return;
  try {
    navigator.mediaSession.setPositionState({
      duration: audio.duration,
      playbackRate: audio.playbackRate,
      position: Math.min(audio.currentTime, audio.duration),
    });
  } catch {
    // Position past duration during a seek; the next event corrects it.
  }
}

// ---- The party's door (party/partySync.ts): moves the player, reports nothing ----------

const PARTY_SOURCE: QueueSource = { title: 'Listen Together', type: 'queue' };

export const partyPlayer = {
  /** Puts the party's running order on the player at [index], at [startSec]; starts it only when [play]. */
  load(tracks: Track[], tiers: ('user' | 'autoplay')[], index: number, startSec: number, play: boolean): Promise<void> {
    canonical = null;
    usePlayer.setState({ queue: tracks.map((t, i) => asEntry(t, tiers[i] ?? 'user', PARTY_SOURCE)) });
    return startAt(index, { startSec, autoplay: play });
  },
  play(): void {
    const audio = getAudio();
    if (audio?.paused) void audio.play().catch((e: unknown) => trackLog.w(`party play() refused: ${String(e)}`));
  },
  pause(): void {
    const audio = getAudio();
    if (audio && !audio.paused) {
      cancelCrossfade();
      audio.pause();
    }
  },
  seekTo(seconds: number): void {
    const audio = getAudio();
    if (!audio) return;
    cancelCrossfade();
    audio.currentTime = Math.max(0, seconds);
    updatePositionState();
  },
  /** Replaces everything after the playing track; the playing track is left alone. */
  setUpcoming(tracks: Track[], tiers: ('user' | 'autoplay')[]): void {
    const { queue, index } = usePlayer.getState();
    if (index < 0) return;
    usePlayer.setState({ queue: [...queue.slice(0, index + 1), ...tracks.map((t, i) => asEntry(t, tiers[i] ?? 'user', PARTY_SOURCE))] });
  },
};

/**
 * Restores the last played track in a paused state at [positionSec] so the user
 * can continue from where they left off. Does nothing if playback has already begun.
 */
export function restoreLastPlayback({
  track,
  positionSec,
  source,
  replace = false,
}: {
  track: Track;
  positionSec: number;
  source?: QueueSource | null;
  replace?: boolean;
}): boolean {
  const state = usePlayer.getState();
  if (!replace && (state.nowPlaying !== null || state.queue.length > 0)) return false;
  prefetching = null;
  prefetchedVideoId = null;
  const duration = track.durationSec ?? 0;
  const clamped = duration > 0 ? Math.max(0, Math.min(positionSec, duration)) : Math.max(0, positionSec);
  restoredPositionSec = clamped;
  const nowPlaying = hintOf(track);
  usePlayer.setState((s) => ({
    queue: [asEntry(track, 'context', source ?? { title: 'Continue Listening', type: 'other' })],
    index: 0,
    nowPlaying,
    status: 'paused',
    error: null,
    deck: s.deck + 1,
  }));
  updateMediaSession(nowPlaying);
  return true;
}

/**
 * Quietly resolves and buffers the restored/synced track on the front deck
 * (with autoplay off) so clicking Play starts playback immediately.
 */
export async function prefetchRestoredTrack(): Promise<void> {
  const { queue, index, nowPlaying, status } = usePlayer.getState();
  if (!nowPlaying || index < 0 || status !== 'paused' || !extensionReady()) return;
  let entry = queue[index];
  if (!entry || entry.track.videoId !== nowPlaying.videoId) return;
  if (prefetchedVideoId === entry.track.videoId || prefetching?.videoId === entry.track.videoId) return;

  const token = ++loadToken;
  const job = { token, videoId: entry.track.videoId, startPlay: false, seekToSec: null as number | null };
  prefetching = job;
  const startSec = restoredPositionSec ?? 0;

  try {
    if (musicOnlyActive()) {
      await convertMusicOnly(index);
      if (token !== loadToken) return;
      const converted = usePlayer.getState().queue[index];
      if (!converted) return;
      if (converted.track.videoId !== entry.track.videoId) {
        entry = converted;
        job.videoId = entry.track.videoId;
        applyingPrefetch = true;
        try {
          usePlayer.setState({ nowPlaying: hintOf(entry.track) });
          updateMediaSession(usePlayer.getState().nowPlaying);
        } finally {
          applyingPrefetch = false;
        }
      }
    }

    const all = await getDecks();
    if (token !== loadToken) return;
    const deck = all[active]!;
    all[1 - active]!.engine.stop().catch(() => {});
    deck.gain = 1;
    applyVolumes();
    const track = await deck.engine.load(entry.track.videoId, { startSec, autoplay: false });
    if (token !== loadToken) return;

    if (job.seekToSec !== null) deck.audio.currentTime = job.seekToSec;
    const shouldPlay = job.startPlay;
    prefetching = null;
    prefetchedVideoId = entry.track.videoId;
    restoredPositionSec = null;

    applyingPrefetch = true;
    try {
      applyTrack(track, entry.track);
      if (shouldPlay && !partyHooks?.shouldDeferPlay()) {
        void deck.audio.play().catch((e: unknown) => trackLog.w(`play() refused: ${String(e)}`));
      } else {
        usePlayer.setState((s) => ({ status: 'paused', deck: s.deck + 1 }));
      }
    } finally {
      applyingPrefetch = false;
    }

    afterTrackStarted();
    convertNextMusicOnly();
    syncAutomix();
  } catch (error) {
    if (prefetching === job) prefetching = null;
    if (!(error instanceof Error && error.name === 'SupersededError')) {
      trackLog.d(`prefetch skipped: ${String(error)}`, entry.track.videoId);
    }
  }
}
