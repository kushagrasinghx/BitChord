import { describe, expect, it } from 'vitest';
import type { Track } from './types';
import { extractTrackCuts, pickSongCounterpart, pickVideoCounterpart } from './api';

function panelVideo({
  videoId,
  title,
  musicVideoType,
  album,
  durationSec = 200,
  width = 544,
  height = 544,
}: {
  videoId: string;
  title: string;
  musicVideoType?: string;
  album?: { name: string; id: string } | null;
  durationSec?: number;
  width?: number;
  height?: number;
}) {
  return {
    type: 'PlaylistPanelVideo',
    video_id: videoId,
    title: { toString: () => title },
    artists: [{ name: 'Kendrick Lamar', channel_id: 'UC_kendrick' }],
    album: album ?? undefined,
    duration: { seconds: durationSec },
    badges: [],
    thumbnail: [{ url: `https://img.example/${videoId}.jpg`, width, height }],
    endpoint: musicVideoType
      ? { payload: { watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType } } } }
      : undefined,
  };
}

describe('extractTrackCuts', () => {
  it('extracts both song and video cuts from a wrapper with song primary', () => {
    const row = {
      type: 'PlaylistPanelVideoWrapper',
      primary: panelVideo({
        videoId: 'song-1',
        title: 'HUMBLE.',
        musicVideoType: 'MUSIC_VIDEO_TYPE_ATV',
        album: { name: 'DAMN.', id: 'MPREb_damn' },
        durationSec: 177,
      }),
      counterpart: [
        panelVideo({
          videoId: 'vid-1',
          title: 'Kendrick Lamar - HUMBLE.',
          musicVideoType: 'MUSIC_VIDEO_TYPE_OMV',
          durationSec: 183,
          width: 1280,
          height: 720,
        }),
      ],
    };

    const cuts = extractTrackCuts(row);
    expect(cuts.song?.videoId).toBe('song-1');
    expect(cuts.song?.isVideo).toBeUndefined();
    expect(cuts.song?.album).toEqual({ name: 'DAMN.', id: 'MPREb_damn' });
    expect(cuts.video?.videoId).toBe('vid-1');
    expect(cuts.video?.isVideo).toBe(true);
    expect(cuts.video?.durationSec).toBe(183);
  });

  it('extracts both cuts when the wrapper leads with the music video', () => {
    const row = {
      type: 'PlaylistPanelVideoWrapper',
      primary: panelVideo({
        videoId: 'vid-2',
        title: 'good kid (Official Video)',
        musicVideoType: 'MUSIC_VIDEO_TYPE_OMV',
        durationSec: 260,
        width: 1280,
        height: 720,
      }),
      counterpart: [
        panelVideo({
          videoId: 'song-2',
          title: 'good kid',
          musicVideoType: 'MUSIC_VIDEO_TYPE_ATV',
          album: { name: 'good kid, m.A.A.d city', id: 'MPREb_gkmc' },
          durationSec: 214,
        }),
      ],
    };

    const cuts = extractTrackCuts(row);
    expect(cuts.song?.videoId).toBe('song-2');
    expect(cuts.song?.durationSec).toBe(214);
    expect(cuts.video?.videoId).toBe('vid-2');
    expect(cuts.video?.isVideo).toBe(true);
  });

  it('returns only video for a video-only watch row', () => {
    const row = panelVideo({
      videoId: 'ugc-1',
      title: 'Live Session',
      musicVideoType: 'MUSIC_VIDEO_TYPE_UGC',
      width: 1280,
      height: 720,
    });

    const cuts = extractTrackCuts(row);
    expect(cuts.song).toBeNull();
    expect(cuts.video?.videoId).toBe('ugc-1');
    expect(cuts.video?.isVideo).toBe(true);
  });

  it('falls back to album presence when musicVideoType is absent', () => {
    const songRow = panelVideo({
      videoId: 'song-3',
      title: 'Album Cut',
      album: { name: 'Album', id: 'MPREb_album' },
    });
    const videoRow = panelVideo({
      videoId: 'vid-3',
      title: 'Video Cut',
      album: null,
    });

    expect(extractTrackCuts(songRow)).toMatchObject({ song: { videoId: 'song-3' }, video: null });
    expect(extractTrackCuts(videoRow)).toMatchObject({ song: null, video: { videoId: 'vid-3', isVideo: true } });
  });
});

function songCandidate(partial: Partial<Track> & { videoId: string; title: string }): Track {
  return {
    artists: [{ name: 'Nippa', id: 'UC_nippa' }],
    album: { name: 'Homegrown', id: 'MPREb_homegrown' },
    durationSec: 178,
    explicit: false,
    thumbnail: 'https://img.example/cover.jpg',
    index: null,
    plays: null,
    ...partial,
  };
}

describe('pickSongCounterpart', () => {
  it('matches the studio audio cut for a music video without a /next wrapper', () => {
    const matched = pickSongCounterpart(
      [
        songCandidate({ videoId: 'LAUkisZLpnM', title: 'Bittersweet', isVideo: true }),
        songCandidate({ videoId: 'b0GQAN8DsUs', title: 'Bittersweet', durationSec: 178 }),
        songCandidate({
          videoId: 'other-1',
          title: 'Bittersweet (Remix)',
          artists: [{ name: 'Nippa', id: null }],
        }),
      ],
      { title: 'Bittersweet', artist: 'Nippa', durationSec: 195, album: 'Homegrown', isExplicit: null, isVideo: true },
      'LAUkisZLpnM',
    );
    expect(matched?.videoId).toBe('b0GQAN8DsUs');
  });

  it('ignores songs by unrelated artists', () => {
    const matched = pickSongCounterpart(
      [
        songCandidate({
          videoId: 'wrong-1',
          title: 'Bittersweet',
          artists: [{ name: 'Someone Else', id: null }],
          album: { name: 'Other Album', id: null },
        }),
      ],
      { title: 'Bittersweet', artist: 'Nippa', durationSec: 178, isExplicit: null, isVideo: true },
      'LAUkisZLpnM',
    );
    expect(matched).toBeNull();
  });
});

describe('pickVideoCounterpart', () => {
  it('matches the official artist music video and ignores lyric videos and reuploaders', () => {
    const matched = pickVideoCounterpart(
      [
        songCandidate({
          videoId: 'P36BZUJM9uI',
          title: 'Nippa - Bittersweet (Lyrics)',
          artists: [{ name: 'Nippa', id: null }],
          album: null,
          isVideo: true,
        }),
        songCandidate({
          videoId: 'ga4wu1vxhGg',
          title: 'Nippa - Bittersweet',
          artists: [{ name: 'Underrated Vibes', id: null }],
          album: null,
          isVideo: true,
        }),
        songCandidate({
          videoId: 'LAUkisZLpnM',
          title: 'Bittersweet',
          artists: [{ name: 'Nippa', id: 'UC_nippa' }],
          album: null,
          durationSec: 178,
          isVideo: true,
        }),
      ],
      { title: 'Bittersweet', artist: 'Nippa', durationSec: 178, album: 'Homegrown', isExplicit: null },
      'b0GQAN8DsUs',
    );
    expect(matched?.videoId).toBe('LAUkisZLpnM');
    expect(matched?.isVideo).toBe(true);
  });

  it('pairs slowed & reverb audio tracks with slowed down official visualizers', () => {
    const matched = pickVideoCounterpart(
      [
        songCandidate({
          videoId: 'dsLVrX1OlWk',
          title: 'Jordan Adetunji - KEHLANI (sped up) [Official Visualizer]',
          artists: [{ name: 'Jordan Adetunji', id: 'UC_jordan' }],
          album: null,
          durationSec: 112,
          isVideo: true,
        }),
        songCandidate({
          videoId: 'kWZuIItQ5vk',
          title: 'Jordan Adetunji - KEHLANI (slowed down) [Official Visualizer]',
          artists: [{ name: 'Jordan Adetunji', id: 'UC_jordan' }],
          album: null,
          durationSec: 135,
          isVideo: true,
        }),
      ],
      { title: 'KEHLANI (slowed & reverb)', artist: 'Jordan Adetunji', durationSec: 135, album: 'KEHLANI (slowed & reverb)', isExplicit: null },
      'FDwxU6FH0eg',
    );
    expect(matched?.videoId).toBe('kWZuIItQ5vk');
  });
});
