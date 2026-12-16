import { describe, expect, it } from 'vitest';
import { parseVersions, VersionTimeMap } from './versionSwitch';

const row = (videoId: string, type: string, byline: string[]) => ({
  videoId,
  title: { runs: [{ text: `Title ${videoId}` }] },
  longBylineText: { runs: byline.map((text) => ({ text })) },
  lengthText: { runs: [{ text: '4:10' }] },
  navigationEndpoint: { watchEndpoint: { watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType: type } } } },
});

const SONG = row('song1', 'MUSIC_VIDEO_TYPE_ATV', ['Artist', ' • ', 'Album', ' • ', '2020']);
const VIDEO = row('video1', 'MUSIC_VIDEO_TYPE_OMV', ['Artist', ' • ', '417M views']);

/** A watch queue pairing the video (primary) with the song (counterpart): the video opens with a 12 s intro. */
const response = {
  contents: [
    {
      playlistPanelVideoWrapperRenderer: {
        primaryRenderer: { playlistPanelVideoRenderer: VIDEO },
        counterpart: [
          {
            counterpartRenderer: { playlistPanelVideoRenderer: SONG },
            segmentMap: {
              segment: [{ primaryVideoStartTimeMilliseconds: '12000', counterpartVideoStartTimeMilliseconds: '0', durationMilliseconds: '200000' }],
            },
          },
        ],
      },
    },
  ],
};

describe('VersionTimeMap', () => {
  const map = new VersionTimeMap([{ fromStartMs: 12_000, toStartMs: 0, durationMs: 200_000 }]);
  it('is exact inside a shared stretch', () => expect(map.map(72_000)).toBe(60_000));
  it('lands where the music starts during an intro', () => expect(map.map(5_000)).toBe(0));
  it('lands at the end past the last stretch', () => expect(map.map(230_000)).toBe(200_000));
  it('reads backwards', () => expect(map.inverted().map(60_000)).toBe(72_000));
});

describe('parseVersions', () => {
  it('reads the pair from the primary side', () => {
    const info = parseVersions(response, 'video1')!;
    expect(info.isVideo).toBe(true);
    expect(info.official?.track.videoId).toBe('song1');
    expect(info.official?.track.album?.name ?? null).toBe(null);
    expect(info.official?.map?.map(72_000)).toBe(60_000);
  });
  it('reads it from the counterpart side, with the map inverted', () => {
    const info = parseVersions(response, 'song1')!;
    expect(info.isVideo).toBe(false);
    expect(info.official?.track.videoId).toBe('video1');
    expect(info.official?.map?.map(60_000)).toBe(72_000);
  });
  it('says what an unpaired row is', () => {
    const lone = { contents: [{ playlistPanelVideoRenderer: SONG }] };
    const info = parseVersions(lone, 'song1')!;
    expect(info.isVideo).toBe(false);
    expect(info.official).toBe(null);
    expect(info.self?.artists.map((a) => a.name)).toEqual(['Artist']);
  });
});
