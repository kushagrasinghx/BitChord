import shaka from 'shaka-player/dist/shaka-player.compiled';
import { collectGarbage } from '@/lib/gc';
import { getVideoElement, qualityLabel, setVideoQuality, useVideo, type VideoQuality } from '@/state/video';
import { trackLog } from '../trackLog';
import type { YouTubeEngine } from './engine';

/**
 * A music video's picture, as Apple Music plays one: a second Shaka player,
 * video only and muted, on the shared <video> element (state/video.ts),
 * held to the audio element of the deck in front. The audio stays the clock;
 * the picture follows it, nudging its rate for small drift and seeking for
 * large. It streams only while a surface shows it, and drops to 144p in miniplayer.
 */

/** Past this the picture jumps to the audio; under it, its rate is nudged. */
const SEEK_DRIFT_SEC = 0.35;
const IGNORE_DRIFT_SEC = 0.02;
const SYNC_EVERY_MS = 250;

/** Miniplayer cap: lowest-memory 144p stream with minimal MSE buffer when only the 60×34 pill is visible. */
export const MINI_VIDEO_MAX_HEIGHT = 144;
const MINI_START_BPS = 150_000;
const MINI_BUFFER_GOAL_SEC = 8;
const MINI_BUFFER_BEHIND_SEC = 4;

/** Fullscreen Auto parameters: capped to 1080p H.264 with trimmed MSE buffers to contain memory.
 *  The start estimate stays low so the first frame lands from a small
 *  segment almost immediately; ABR ramps up within seconds. */
const AUTO_START_BPS = 1_200_000;
const AUTO_MAX_HEIGHT = 1080;
const FULL_BUFFER_GOAL_SEC = 20;
const FULL_BUFFER_BEHIND_SEC = 10;

let player: shaka.Player | null = null;
let source: { engine: YouTubeEngine; audio: HTMLAudioElement } | null = null;
/** The video whose manifest is loaded (or loading) in the picture player, and at which quality/tier. */
let loaded: string | null = null;
let loadedQuality: VideoQuality | null = null;
let loadedMini: boolean | null = null;
let generation = 0;
let timer: ReturnType<typeof setInterval> | null = null;
let listening: HTMLAudioElement | null = null;

async function ensurePlayer(): Promise<shaka.Player> {
  if (player) return player;
  const created = new shaka.Player();
  created.configure({
    manifest: { disableAudio: true, disableText: true, disableThumbnails: true },
    // H.264 first: every browser decodes it in hardware. A picked height above
    // the H.264 ladder arrives as a manifest with only that height in it
    // (engine.videoStream), so this falls through to VP9 or AV1 there.
    preferredVideoCodecs: ['avc1', 'vp9', 'av01'],
    preferredDecodingAttributes: ['smooth', 'powerEfficient'],
    streaming: {
      bufferingGoal: FULL_BUFFER_GOAL_SEC,
      rebufferingGoal: 0.5,
      bufferBehind: FULL_BUFFER_BEHIND_SEC,
      retryParameters: { maxAttempts: 2, baseDelay: 1000, backoffFactor: 2, fuzzFactor: 0.5, timeout: 30_000 },
    },
  });
  await created.attach(getVideoElement());
  created.addEventListener('error', (event) => {
    const error = (event as unknown as { detail: shaka.util.Error }).detail;
    trackLog.d(`video: Shaka error ${error.code} (severity ${error.severity})`, loaded);
  });
  // Auto moves between renditions as it measures the connection; the switcher shows where it landed.
  for (const event of ['adaptation', 'variantchanged'] as const) {
    created.addEventListener(event, () => reportActive(created));
  }
  player = created;
  return created;
}

/** Holds the picture at [quality] or caps cleanly to 144p when only the miniplayer surface is showing. */
function configureQuality(target: shaka.Player, quality: VideoQuality, miniOnly: boolean) {
  target.configure({
    streaming: {
      bufferingGoal: miniOnly ? MINI_BUFFER_GOAL_SEC : FULL_BUFFER_GOAL_SEC,
      bufferBehind: miniOnly ? MINI_BUFFER_BEHIND_SEC : FULL_BUFFER_BEHIND_SEC,
    },
    abr: {
      enabled: !miniOnly && quality === 'auto',
      defaultBandwidthEstimate: miniOnly ? MINI_START_BPS : AUTO_START_BPS,
      restrictions: {
        maxHeight: miniOnly ? MINI_VIDEO_MAX_HEIGHT : quality === 'auto' ? AUTO_MAX_HEIGHT : Infinity,
      },
    },
  });
}

function reportActive(target: shaka.Player) {
  const active = target.getVariantTracks().find((t) => t.active);
  useVideo.setState({ activeHeight: active?.height ?? null });
}

/** The deck in front changed track, or recovered it: show its picture, if it has one. */
export function followVideo(engine: YouTubeEngine, audio: HTMLAudioElement): void {
  source = { engine, audio };
  listen(audio);
  void refresh();
}

/** Nothing is playing: drop the picture. */
export function stopVideo(): void {
  source = null;
  void refresh();
}

useVideo.subscribe((state, previous) => {
  const hadSurface = previous.surfaces > 0;
  const hasSurface = state.surfaces > 0;
  const wasMiniOnly = hadSurface && previous.fullSurfaces === 0;
  const isMiniOnly = hasSurface && state.fullSurfaces === 0;
  if (hasSurface !== hadSurface || isMiniOnly !== wasMiniOnly || (!isMiniOnly && state.quality !== previous.quality)) {
    void refresh();
  }
});

if (typeof document !== 'undefined') {
  document.addEventListener('visibilitychange', () => {
    const video = getVideoElement();
    if (document.hidden) {
      if (!video.paused) video.pause();
    } else {
      sync();
    }
  });
}

async function refresh(): Promise<void> {
  const run = ++generation;
  const { surfaces, fullSurfaces, quality } = useVideo.getState();
  const miniOnly = surfaces > 0 && fullSurfaces === 0;
  const wanted = source && surfaces > 0 ? source : null;
  const stream = wanted
    ? await wanted.engine
        .videoStream(miniOnly ? null : quality === 'auto' ? null : quality, miniOnly ? MINI_VIDEO_MAX_HEIGHT : null)
        .catch(() => null)
    : null;
  if (run !== generation) return;
  if (!stream) {
    await unload();
    return;
  }
  if (stream.videoId === loaded && quality === loadedQuality && miniOnly === loadedMini) return;
  // A quality or mini/full tier change reloads the same picture, picking up where it was.
  // Its surface stays on screen through the swap so we avoid flashing back to static art.
  const resumeAt = wanted!.audio.currentTime;
  // Keep the player attached across tracks: unload + load is far cheaper
  // than destroy + recreate + reattach on every switch.
  await unload(true);
  loaded = stream.videoId;
  loadedQuality = quality;
  loadedMini = miniOnly;
  try {
    const shakaPlayer = await ensurePlayer();
    configureQuality(shakaPlayer, quality, miniOnly);
    await shakaPlayer.load(`data:application/dash+xml;base64,${btoa(stream.manifest)}`, resumeAt, 'application/dash+xml');
    if (run !== generation) return;
    // Show the picture now, don't wait for the first frame: the surface
    // swaps to the <video> element immediately and sync() starts it as
    // soon as data lands (it re-checks on every audio event + tick).
    const active = shakaPlayer.getVariantTracks().find((t) => t.active);
    const label = miniOnly ? `mini ${active?.height ?? '?'}p` : quality === 'auto' ? 'auto' : qualityLabel(quality);
    trackLog.i(`video: ${active?.height ?? '?'}p ${active?.videoCodec ?? ''} (${label})`, stream.videoId);
    useVideo.setState({ videoId: stream.videoId, aspect: stream.aspect, heights: stream.heights, activeHeight: active?.height ?? null });
    sync();
    timer ??= setInterval(sync, SYNC_EVERY_MS);
  } catch (error) {
    if (run !== generation) return;
    trackLog.w(`video: couldn't load the picture: ${error instanceof Error ? error.message : String(error)}`, stream.videoId);
    loaded = null;
    loadedQuality = null;
    loadedMini = null;
    useVideo.setState({ videoId: null });
    // A height this machine can't decode shouldn't cost the picture: back to Auto, which is H.264.
    if (!miniOnly && quality !== 'auto') {
      trackLog.w(`video: ${qualityLabel(quality)} wouldn't play; back to Auto`, stream.videoId);
      setVideoQuality('auto');
    }
  }
}

/** Stops the picture player; [keepPicture] keeps Shaka attached for a seamless same-video reload. */
async function unload(keepPicture = false): Promise<void> {
  if (timer) clearInterval(timer);
  timer = null;
  loaded = null;
  loadedQuality = null;
  loadedMini = null;
  if (!keepPicture) {
    useVideo.setState({ videoId: null, heights: [], activeHeight: null });
    if (player) {
      await player.destroy().catch(() => {});
      player = null;
    }
    const video = getVideoElement();
    if (video.getAttribute('src') || video.src) {
      video.removeAttribute('src');
      video.load();
    }
    collectGarbage();
    return;
  }
  await player?.unload().catch(() => {});
}

function listen(audio: HTMLAudioElement) {
  if (listening === audio) return;
  for (const type of ['play', 'pause', 'seeked', 'ratechange'] as const) {
    listening?.removeEventListener(type, sync);
    audio.addEventListener(type, sync);
  }
  listening = audio;
}

/** Holds the picture to the audio: same play state, same rate, the same moment. */
function sync() {
  const audio = source?.audio;
  const video = getVideoElement();
  if (!audio || !loaded || useVideo.getState().videoId !== loaded || video.readyState < HTMLMediaElement.HAVE_METADATA) return;
  if (typeof document !== 'undefined' && document.hidden) {
    if (!video.paused) video.pause();
    return;
  }
  const drift = video.currentTime - audio.currentTime;
  if (Math.abs(drift) > SEEK_DRIFT_SEC || audio.paused) {
    if (Math.abs(drift) > IGNORE_DRIFT_SEC) video.currentTime = audio.currentTime;
    video.playbackRate = audio.playbackRate;
  } else {
    // Catch up (or wait) over about a second, rather than jumping.
    const nudge = Math.abs(drift) > IGNORE_DRIFT_SEC ? Math.max(-0.1, Math.min(0.1, -drift)) : 0;
    video.playbackRate = audio.playbackRate * (1 + nudge);
  }
  if (audio.paused && !video.paused) video.pause();
  else if (!audio.paused && video.paused) void video.play().catch(() => {});
}
