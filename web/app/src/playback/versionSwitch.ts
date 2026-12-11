import { create } from 'zustand';
import { fetchWatchNext, searchSongs, searchVideos } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import { queries, ranked } from '@/data/match/trackMatcher';
import { ytAuthSnapshot } from '@/extension/useYtAuth';
import { trackLog } from './trackLog';

/**
 * Convert to Audio / Convert to Video (the phone's version switch): the
 * playing track swapped for its other cut, the catalogue song for its music
 * video or back, landing on the same moment.
 *
 * YouTube Music pairs the two itself, in the watch queue its own Song/Video
 * switch reads (YtMusicRepository.officialVersion), and says how they line up:
 * a `segmentMap` of the stretches both cuts share. That pairing is asked first
 * because it is an answer, not a guess. Only when it offers none (signed out,
 * or a video that isn't official) is the other cut searched for, and then the
 * switch keeps the same position, as the phone does without its measured
 * alignment.
 */

// ── YouTube's time map (VersionTimeMap.kt) ──────────────────────────────────────────────

export interface Segment {
  fromStartMs: number;
  toStartMs: number;
  durationMs: number;
}

export class VersionTimeMap {
  readonly segments: Segment[];

  constructor(segments: Segment[]) {
    if (!segments.length) throw new Error('a time map needs at least one segment');
    this.segments = [...segments].sort((a, b) => a.fromStartMs - b.fromStartMs);
  }

  /**
   * Where [positionMs] in the playing cut falls in the other one. Exact inside
   * a shared stretch; outside one (a video's spoken intro, a skit between
   * verses) there is no matching moment, so it lands where the music picks up
   * again, and past the last stretch at its end.
   */
  map(positionMs: number): number {
    for (const s of this.segments) {
      if (positionMs < s.fromStartMs) return s.toStartMs;
      const into = positionMs - s.fromStartMs;
      if (into < s.durationMs) return s.toStartMs + into;
    }
    const last = this.segments[this.segments.length - 1]!;
    return last.toStartMs + last.durationMs;
  }

  /** The same pairing read from the other side. */
  inverted(): VersionTimeMap {
    return new VersionTimeMap(this.segments.map((s) => ({ fromStartMs: s.toStartMs, toStartMs: s.fromStartMs, durationMs: s.durationMs })));
  }
}

// ── Reading the watch queue ──────────────────────────────────────────────────────────────

type Raw = Record<string, unknown>;
const ATV = 'MUSIC_VIDEO_TYPE_ATV';

function collect(root: unknown, key: string, out: Raw[] = []): Raw[] {
  if (Array.isArray(root)) root.forEach((v) => collect(v, key, out));
  else if (root && typeof root === 'object') {
    for (const [k, v] of Object.entries(root as Raw)) {
      if (k === key && v && typeof v === 'object') out.push(v as Raw);
      collect(v, key, out);
    }
  }
  return out;
}

const obj = (v: unknown): Raw | null => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Raw) : null);
const runs = (v: unknown): string =>
  ((obj(v)?.runs as Raw[] | undefined) ?? []).map((r) => String(r.text ?? '')).join('') || String(obj(v)?.simpleText ?? '');

/** The row's music-video type: ATV for the song, OMV or UGC for a video; null when YouTube left it out. */
function videoType(row: Raw): string | null {
  const config = obj(obj(obj(obj(row.navigationEndpoint)?.watchEndpoint)?.watchEndpointMusicSupportedConfigs)?.watchEndpointMusicConfig);
  return typeof config?.musicVideoType === 'string' ? config.musicVideoType : null;
}

function secondsOf(text: string): number | null {
  const parts = text.split(':').map(Number);
  if (!parts.length || parts.some((n) => !Number.isFinite(n))) return null;
  return parts.reduce((total, n) => total * 60 + n, 0);
}

/** A watch-queue row as a track (InnertubeParser.panelSong). */
function rowTrack(row: Raw): Track | null {
  const videoId = typeof row.videoId === 'string' ? row.videoId : null;
  const title = runs(row.title);
  if (!videoId || !title) return null;
  // The byline is "Artist • Album • Year" for a song, "Artist • 417M views • 2.4M likes" for a video.
  const bylineRuns = (obj(row.longBylineText)?.runs as Raw[] | undefined) ?? [];
  const before = bylineRuns.slice(0, Math.max(0, bylineRuns.findIndex((r) => String(r.text).includes('•')))) as Raw[];
  const credits = (before.length ? before : bylineRuns.slice(0, 1)).filter((r) => !/^\s*[&,]\s*$/.test(String(r.text)));
  const artists = credits.map((r) => ({
    name: String(r.text).trim(),
    id: (obj(obj(r.navigationEndpoint)?.browseEndpoint)?.browseId as string | undefined) ?? null,
  }));
  const albumRun = bylineRuns.find((r) => String(obj(obj(r.navigationEndpoint)?.browseEndpoint)?.browseId ?? '').startsWith('MPRE'));
  const thumbs = ((obj(row.thumbnail)?.thumbnails as Raw[] | undefined) ?? []).sort((a, b) => Number(b.width ?? 0) - Number(a.width ?? 0));
  return {
    videoId,
    title,
    artists: artists.filter((a) => a.name),
    album: albumRun ? { name: String(albumRun.text), id: String(obj(obj(albumRun.navigationEndpoint)?.browseEndpoint)?.browseId) } : null,
    durationSec: secondsOf(runs(row.lengthText)),
    explicit: JSON.stringify(row.badges ?? '').includes('EXPLICIT'),
    thumbnail: typeof thumbs[0]?.url === 'string' ? thumbs[0].url : null,
    index: null,
    plays: null,
  };
}

/** A counterpart's `segmentMap`; int64s arrive as strings, so both forms are read (timeMapOf). */
function timeMapOf(counterpart: Raw): VersionTimeMap | null {
  const segments = ((obj(counterpart.segmentMap)?.segment as Raw[] | undefined) ?? []).flatMap((s) => {
    const from = Number(s.primaryVideoStartTimeMilliseconds);
    const to = Number(s.counterpartVideoStartTimeMilliseconds);
    const length = Number(s.durationMilliseconds);
    return Number.isFinite(from) && Number.isFinite(to) && length > 0 ? [{ fromStartMs: from, toStartMs: to, durationMs: length }] : [];
  });
  return segments.length ? new VersionTimeMap(segments) : null;
}

export interface VersionInfo {
  /** Whether the track asked about is a music video (else the catalogue song). */
  isVideo: boolean;
  /** The asked-about track as YouTube's own row has it: its credits, when the queue's row had none. */
  self: Track | null;
  /** YouTube's own other cut, with its time map from the asked-about side; null when it pairs none. */
  official: { track: Track; map: VersionTimeMap | null } | null;
}

/**
 * What YouTube Music says about [videoId]: song or video, and its paired cut
 * (InnertubeParser.parseVersionPair). The pair may come back either way round,
 * the asked-about track as the primary or as the counterpart.
 */
export function parseVersions(root: unknown, videoId: string): VersionInfo | null {
  for (const wrapper of collect(root, 'playlistPanelVideoWrapperRenderer')) {
    const primary = obj(obj(wrapper.primaryRenderer)?.playlistPanelVideoRenderer);
    const counterparts = ((wrapper.counterpart as Raw[] | undefined) ?? []).filter(obj);
    const renderer = (c: Raw) => obj(obj(c.counterpartRenderer)?.playlistPanelVideoRenderer);
    if (!primary) continue;
    if (primary.videoId === videoId) {
      const match = counterparts.find((c) => renderer(c));
      const other = match && renderer(match);
      const track = other && rowTrack(other);
      if (!match || !track) continue;
      return { isVideo: isVideoRow(primary, other!), self: rowTrack(primary), official: { track, map: timeMapOf(match) } };
    }
    const asCounterpart = counterparts.find((c) => renderer(c)?.videoId === videoId);
    if (!asCounterpart) continue;
    const self = renderer(asCounterpart)!;
    const track = rowTrack(primary);
    if (!track) continue;
    return { isVideo: isVideoRow(self, primary), self: rowTrack(self), official: { track, map: timeMapOf(asCounterpart)?.inverted() ?? null } };
  }
  // No pair: the track's own row still says what it is.
  const own = collect(root, 'playlistPanelVideoRenderer').find((row) => row.videoId === videoId);
  if (!own) return null;
  const type = videoType(own);
  return { isVideo: type ? type !== ATV : !rowTrack(own)?.album, self: rowTrack(own), official: null };
}

/** Which of a pair is the video: by type, or, where YouTube left the types out, by the other half's. */
function isVideoRow(self: Raw, other: Raw): boolean {
  const mine = videoType(self);
  if (mine) return mine !== ATV;
  const theirs = videoType(other);
  return theirs ? theirs === ATV : !rowTrack(self)?.album;
}

// ── Asking, with memory ───────────────────────────────────────────────────────────────

const known = new Map<string, VersionInfo>();

/** Remembers [a]'s other cut as [b] both ways, so switching back lands on the row it came from. */
function rememberPair(a: Track, aIsVideo: boolean, b: Track, map: VersionTimeMap | null) {
  known.set(a.videoId, { isVideo: aIsVideo, self: a, official: { track: b, map } });
  known.set(b.videoId, { isVideo: !aIsVideo, self: b, official: { track: a, map: map?.inverted() ?? null } });
}

/** Song or video, and YouTube's own other cut if it pairs one. Throws when the watch queue can't be read. */
export async function versionsOf(track: Track): Promise<VersionInfo> {
  const held = known.get(track.videoId);
  if (held) return held;
  const root = await fetchWatchNext(track.videoId, ytAuthSnapshot().signedIn);
  const info = parseVersions(root, track.videoId) ?? { isVideo: !track.album, self: null, official: null };
  if (info.official) rememberPair(track, info.isVideo, info.official.track, info.official.map);
  else known.set(track.videoId, info);
  trackLog.d(
    `versions: ${info.isVideo ? 'video' : 'song'}; ${info.official ? `YouTube pairs ${info.official.track.videoId} (${info.official.map?.segments.length ?? 0} segments)` : 'no official pair'}`,
    track.videoId,
  );
  return info;
}

const artistLine = (track: Track) => track.artists.map((a) => a.name).join(', ');

/**
 * The other cut of [track]: YouTube's pair, else the best search match
 * (resolveAudio / resolveVideo). Null when there is none. A searched pair has
 * no time map: the switch keeps the position.
 */
export async function otherVersionOf(track: Track): Promise<{ track: Track; isVideo: boolean; map: VersionTimeMap | null } | null> {
  const info = await versionsOf(track);
  if (info.official) return { track: info.official.track, isVideo: !info.isVideo, map: info.official.map };
  const wantVideo = !info.isVideo;
  // A queue row from a top-result card can carry no credits; YouTube's own row for it always does.
  const artist = artistLine(track) || (info.self ? artistLine(info.self) : '');
  if (!artist) {
    // With no artist to hold a match to, a search lands on any song of the same name: no switch beats a wrong one.
    trackLog.w(`versions: no official pair, and no artist to search '${track.title}' by`, track.videoId);
    return null;
  }
  // Video timing includes intros and outros the song doesn't have, so runtimes aren't held against each other.
  const target = { title: track.title, artist, durationSec: null, isVideo: info.isVideo };
  for (const query of queries(target)) {
    const found = await (wantVideo ? searchVideos(query) : searchSongs(query)).catch(() => [] as Track[]);
    const candidates = found
      .filter((t) => t.videoId && t.videoId !== track.videoId)
      .map((t) => ({ title: t.title, artist: artistLine(t), durationSec: t.durationSec, album: t.album?.name ?? null, track: t }));
    const best = ranked(candidates, target)[0];
    if (best) {
      trackLog.d(`versions: no official pair; '${track.title}' -> '${best.title}' (${best.track.videoId}) by search`, track.videoId);
      rememberPair(track, info.isVideo, best.track, null);
      return { track: best.track, isVideo: wantVideo, map: null };
    }
  }
  trackLog.w(`versions: no ${wantVideo ? 'video' : 'song'} version of '${track.title}'`, track.videoId);
  return null;
}

// ── State the menu reads ─────────────────────────────────────────────────────────────

export const useVersionSwitch = create<{
  /** The track a switch is running for: its menu row says so and waits. */
  switching: string | null;
  /** Tracks with no other cut to switch to, found by trying. */
  missing: string[];
}>()(() => ({ switching: null, missing: [] }));

export function markMissing(videoId: string): void {
  const { missing } = useVersionSwitch.getState();
  if (!missing.includes(videoId)) useVersionSwitch.setState({ missing: [...missing, videoId].slice(-200) });
}
