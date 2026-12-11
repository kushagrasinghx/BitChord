import { create } from 'zustand';
import { isDolbyAtmos, isLossless, type StreamFormat } from './format';

/**
 * The second look (QualityUpgrade.kt): a YouTube Music track that started on
 * YouTube's own stream is looked for again on the addons while it plays, and
 * the addon's copy is swapped in when it is the same recording and clearly
 * better. The engine does the looking and the swapping (engine.ts); this file
 * holds the rules and the state the player's menu and stats read.
 */

/** A lossy copy has to beat what's playing by this much to be worth the break in the audio (UPGRADE_MIN_GAIN_KBPS). */
export const UPGRADE_MIN_GAIN_KBPS = 96;

/** Further apart than this, the catalogue's runtime is believed over the stream's (TrackMatcher.DURATION_LIMIT_SEC). */
const SEVERE_MISMATCH_SEC = 30;

/**
 * Whether [candidate] is enough better than what's playing to cut over to
 * (SourceResolver.worthSwapping). Lossless always is. A lossy copy needs a
 * wide margin: bitrate compares poorly across codecs, so a narrow one would
 * buy a seam for nothing. An unknown bitrate on either side is a no.
 */
export function worthSwapping(candidate: StreamFormat, playingKbps: number | null): boolean {
  if (isLossless(candidate) === true || isDolbyAtmos(candidate)) return true;
  if (candidate.kbps == null || playingKbps == null) return false;
  return candidate.kbps - playingKbps >= UPGRADE_MIN_GAIN_KBPS;
}

/** Two runtimes close enough to be one recording, for a swap mid-song (sameRecordingAs). Unknown is a no. */
export function sameRecording(candidateSec: number | null, playingSec: number | null, slackSec: number): boolean {
  if (candidateSec == null || playingSec == null) return false;
  return Math.abs(candidateSec - playingSec) <= slackSec;
}

/**
 * The runtime a replacement is held to (effectiveTargetDuration): what's
 * playing, unless it is so far from the catalogue's (a video edit under an
 * album track) that the catalogue's is the one to find.
 */
export function targetDuration(expectedSec: number | null, playingSec: number | null): number | null {
  if (expectedSec != null && playingSec != null && Math.abs(expectedSec - playingSec) > SEVERE_MISMATCH_SEC) return expectedSec;
  return playingSec ?? expectedSec;
}

// ── State ──────────────────────────────────────────────────────────────────────────

const PINNED_KEY = 'bitchord:original-version';
const PINNED_KEPT = 500;
/** How long "No better copy found" stays on the menu row after a manual try. */
const NOTE_MS = 15_000;

interface UpgradeState {
  /** Tracks with a second look running: the menu row is greyed and stats say so. */
  upgrading: string[];
  /** Tracks the listener put back on YouTube's own copy ("Revert to original"); kept across launches, as on the phone. */
  pinned: string[];
  /** What a manual upgrade found nothing better for, briefly. */
  noBetter: { videoId: string; until: number } | null;
}

function loadPinned(): string[] {
  try {
    const saved = JSON.parse(localStorage.getItem(PINNED_KEY) ?? '[]') as unknown;
    return Array.isArray(saved) ? saved.filter((id): id is string => typeof id === 'string') : [];
  } catch {
    return [];
  }
}

export const useUpgrades = create<UpgradeState>()(() => ({ upgrading: [], pinned: loadPinned(), noBetter: null }));

function savePinned(pinned: string[]) {
  useUpgrades.setState({ pinned });
  localStorage.setItem(PINNED_KEY, JSON.stringify(pinned));
}

export const isPinned = (videoId: string) => useUpgrades.getState().pinned.includes(videoId);

export function pin(videoId: string): void {
  if (isPinned(videoId)) return;
  savePinned([...useUpgrades.getState().pinned, videoId].slice(-PINNED_KEPT));
}

export function unpin(videoId: string): void {
  if (isPinned(videoId)) savePinned(useUpgrades.getState().pinned.filter((id) => id !== videoId));
}

export function beginUpgrade(videoId: string): void {
  const { upgrading, noBetter } = useUpgrades.getState();
  useUpgrades.setState({
    upgrading: upgrading.includes(videoId) ? upgrading : [...upgrading, videoId],
    noBetter: noBetter?.videoId === videoId ? null : noBetter,
  });
}

export function endUpgrade(videoId: string): void {
  const { upgrading } = useUpgrades.getState();
  if (upgrading.includes(videoId)) useUpgrades.setState({ upgrading: upgrading.filter((id) => id !== videoId) });
}

export function noteNothingBetter(videoId: string): void {
  useUpgrades.setState({ noBetter: { videoId, until: Date.now() + NOTE_MS } });
  setTimeout(() => {
    if (useUpgrades.getState().noBetter?.videoId === videoId) useUpgrades.setState({ noBetter: null });
  }, NOTE_MS);
}

/**
 * Tracks whose substitute broke playback (refuseUpgrades): the search is
 * deterministic, so asking again would hand back the same dead stream. For
 * this launch only; "Upgrade quality" clears it.
 */
const refused = new Set<string>();
export const refuseUpgrades = (videoId: string) => void refused.add(videoId);
export const upgradesRefused = (videoId: string) => refused.has(videoId);
export const allowUpgrades = (videoId: string) => void refused.delete(videoId);
