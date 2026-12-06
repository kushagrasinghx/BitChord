import { describe, expect, it } from 'vitest';
import { extractTrackCuts } from './api';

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
