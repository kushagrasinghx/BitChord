import { describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';

const mockFetchTrackMotion = vi.fn();
const mockFetchCanvas = vi.fn();

vi.mock('@/data/apple/motionArt', () => ({
  fetchTrackMotion: (...args: unknown[]) => mockFetchTrackMotion(...args),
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
  it('selects the highest-bandwidth variant URL from an HLS master playlist', () => {
    const master = [
      '#EXTM3U',
      '#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=540x540',
      'low/prog.m3u8',
      '#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1080x1080',
      'high/prog.m3u8',
    ].join('\n');
    expect(selectHlsVariantUrl(master, 'https://cdn.example.com/art/master.m3u8')).toBe(
      'https://cdn.example.com/art/high/prog.m3u8',
    );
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
