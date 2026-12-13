import { describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';

const mockFetchTrackMotion = vi.fn();
const mockFetchAlbumMotion = vi.fn().mockResolvedValue(null);
const mockFetchCanvas = vi.fn();

vi.mock('@/data/apple/motionArt', () => ({
  fetchTrackMotion: (...args: unknown[]) => mockFetchTrackMotion(...args),
  fetchAlbumMotion: (...args: unknown[]) => mockFetchAlbumMotion(...args),
}));

vi.mock('@/data/spotify/api', () => ({
  fetchCanvas: (...args: unknown[]) => mockFetchCanvas(...args),
}));

import { downloadAnimatedSongArt, selectHlsVariantUrl } from './animatedArtDownload';

const track: Track = {
  videoId: 'v1',
  title: 'Blinding Lights',
  artists: [{ id: 'UC_W', name: 'The Weeknd' }],
  album: { id: 'MPREb_W', name: 'After Hours' },
  durationSec: 200,
  explicit: false,
  thumbnail: null,
  index: 1,
  plays: null,
};

describe('animatedArtDownload', () => {
  it('selects the highest-bandwidth H.264 variant over HEVC in an HLS master playlist', () => {
    const master = [
      '#EXTM3U',
      '#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=800000,BANDWIDTH=900000,CODECS="avc1.64001f",RESOLUTION=540x540',
      'low/prog.m3u8',
      '#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=3897254,BANDWIDTH=4635000,CODECS="avc1.640020",RESOLUTION=1080x1080',
      'high/avc.m3u8',
      '#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=24970306,BANDWIDTH=30635508,CODECS="hvc1.2.20000000.H150.B0",RESOLUTION=2160x2160',
      'uhd/hevc.m3u8',
    ].join('\n');
    expect(selectHlsVariantUrl(master, 'https://cdn.example.com/art/master.m3u8')).toBe(
      'https://cdn.example.com/art/high/avc.m3u8',
    );
  });

  it('fetches single-file Apple Music BYTERANGE CMAF motion MP4 only once and falls back to album motion', async () => {
    mockFetchTrackMotion.mockResolvedValue(null);
    mockFetchAlbumMotion.mockResolvedValue({
      url: 'https://cdn.example.com/art/master.m3u8',
      fallbackUrl: null,
    });
    const encoder = new TextEncoder();
    const master = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4635000,CODECS="avc1.640020"\nvariant.m3u8';
    const variant = [
      '#EXTM3U',
      '#EXT-X-MAP:URI="video.mp4",BYTERANGE="3@0"',
      '#EXTINF:4.5,',
      '#EXT-X-BYTERANGE:4@3',
      'video.mp4',
      '#EXTINF:4.5,',
      '#EXT-X-BYTERANGE:3@7',
      'video.mp4',
    ].join('\n');
    const mp4Bytes = new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);

    const fetchMock = vi.fn().mockImplementation(async (url: string) => {
      const body = url.endsWith('master.m3u8')
        ? encoder.encode(master)
        : url.endsWith('variant.m3u8')
          ? encoder.encode(variant)
          : mp4Bytes;
      return {
        ok: true,
        arrayBuffer: async () => body.buffer.slice(body.byteOffset, body.byteOffset + body.byteLength),
      };
    });
    vi.stubGlobal('fetch', fetchMock);

    const art = await downloadAnimatedSongArt(track);
    expect(art).not.toBeNull();
    expect(art!.ext).toBe('mp4');
    expect(art!.bytes).toEqual(mp4Bytes);
    // master.m3u8 + variant.m3u8 + video.mp4 once (not once per byte-range segment)
    const videoCalls = fetchMock.mock.calls.filter((c) => String(c[0]).endsWith('video.mp4'));
    expect(videoCalls).toHaveLength(1);
    expect(mockFetchAlbumMotion).toHaveBeenCalledWith('After Hours', 'The Weeknd');

    vi.unstubAllGlobals();
  });

  it('downloads Apple Music CMAF HLS motion artwork as a single MP4 clip', async () => {
    mockFetchTrackMotion.mockResolvedValue({
      url: 'https://cdn.example.com/art/master.m3u8',
      fallbackUrl: null,
    });
    const encoder = new TextEncoder();
    const master = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvariant.m3u8';
    const variant = '#EXTM3U\n#EXT-X-MAP:URI="init.mp4"\nseg1.m4s';
    const initBytes = new Uint8Array([1, 2, 3]);
    const segBytes = new Uint8Array([4, 5, 6, 7]);

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(async (url: string) => {
        const body = url.endsWith('master.m3u8')
          ? encoder.encode(master)
          : url.endsWith('variant.m3u8')
            ? encoder.encode(variant)
            : url.endsWith('init.mp4')
              ? initBytes
              : segBytes;
        return {
          ok: true,
          arrayBuffer: async () => body.buffer.slice(body.byteOffset, body.byteOffset + body.byteLength),
        };
      }),
    );

    const art = await downloadAnimatedSongArt(track);
    expect(art).not.toBeNull();
    expect(art!.ext).toBe('mp4');
    expect(art!.bytes).toEqual(new Uint8Array([1, 2, 3, 4, 5, 6, 7]));
    expect(mockFetchCanvas).not.toHaveBeenCalled();

    vi.unstubAllGlobals();
  });
});
