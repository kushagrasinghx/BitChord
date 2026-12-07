import { describe, expect, it } from 'vitest';
import { isMusicItemCurrent, isQueueSourceCurrent, isTrackRowCurrent, normalizeListId } from './nowPlayingMatch';

describe('normalizeListId', () => {
  it('strips YouTube Music VL browse prefixes', () => {
    expect(normalizeListId('VLPL12345')).toBe('PL12345');
    expect(normalizeListId('PL12345')).toBe('PL12345');
    expect(normalizeListId(null)).toBe('');
  });
});

describe('isQueueSourceCurrent', () => {
  it('matches YouTube playlists with or without VL prefix', () => {
    const source = { title: 'Mix', type: 'playlist' as const, id: 'VLPLabc' };
    expect(isQueueSourceCurrent(source, 'playlist', 'PLabc')).toBe(true);
    expect(isQueueSourceCurrent(source, 'playlist', 'VLPLabc')).toBe(true);
    expect(isQueueSourceCurrent(source, 'playlist', 'PLother')).toBe(false);
  });

  it('matches Spotify playlists, albums, and library sections accurately', () => {
    expect(
      isQueueSourceCurrent({ title: 'Discover', type: 'playlist', id: 'spotify:37i9dQ' }, 'spotify-playlist', '37i9dQ'),
    ).toBe(true);
    expect(isQueueSourceCurrent({ title: 'Album', type: 'album', id: 'MPREb_1' }, 'album', 'MPREb_1')).toBe(true);
    expect(isQueueSourceCurrent({ title: 'Songs', type: 'library', id: 'songs' }, 'library', 'songs')).toBe(true);
  });
});

describe('isMusicItemCurrent', () => {
  it('matches playing songs, videos, playlists, and albums when a track is loaded', () => {
    const playlistSource = { title: 'Chill', type: 'playlist' as const, id: 'VLPL99' };
    expect(isMusicItemCurrent('vid1', playlistSource, { kind: 'song', id: 'vid1' })).toBe(true);
    expect(isMusicItemCurrent('vid1', playlistSource, { kind: 'playlist', id: 'PL99' })).toBe(true);
    expect(isMusicItemCurrent(null, playlistSource, { kind: 'playlist', id: 'PL99' })).toBe(false);
    expect(isMusicItemCurrent('vid1', playlistSource, { kind: 'artist', id: 'UC1' })).toBe(false);
  });
});

describe('isTrackRowCurrent', () => {
  it('matches via aliasVideoIds or normalized title + fallbackArtists when cut videoIds differ', () => {
    const nowPlaying = {
      videoId: 'audioCutId',
      aliasVideoIds: ['origMvId'],
      title: 'Young Dumb & Broke',
      artist: 'Khalid',
      durationSec: 203,
    };
    const albumSource = { title: 'American Teen', type: 'album' as const, id: 'MPREb_123' };

    expect(
      isTrackRowCurrent(nowPlaying, albumSource, {
        videoId: 'origMvId',
        title: 'Young Dumb & Broke',
        artists: [],
        durationSec: 203,
      }),
    ).toBe(true);

    // Different YouTube duplicate upload ID with empty row artists + album fallbackArtists.
    expect(
      isTrackRowCurrent(
        { videoId: 'otherUploadId', title: 'Young Dumb & Broke', artist: 'Khalid', durationSec: 203 },
        albumSource,
        { videoId: 'albumRowId', title: 'Young Dumb & Broke', artists: [], durationSec: 203 },
        { source: albumSource, fallbackArtists: [{ name: 'Khalid', id: null }] },
      ),
    ).toBe(true);

    // Different artist with same title should not match.
    expect(
      isTrackRowCurrent(
        { videoId: 'otherUploadId', title: 'Saved', artist: 'Someone Else', durationSec: 207 },
        null,
        { videoId: 'albumRow5', title: 'Saved', artists: [{ name: 'Khalid', id: null }], durationSec: 207 },
      ),
    ).toBe(false);
  });
});
