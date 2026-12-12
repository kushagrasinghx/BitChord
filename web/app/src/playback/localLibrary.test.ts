import { describe, expect, it } from 'vitest';
import { isLocalVideoId, isSupportedAudioFile, localRecordToTrack, parseAudioFilename } from './localLibrary';

describe('localLibrary', () => {
  it('parses artist and title from standard filenames', () => {
    expect(parseAudioFilename('Daft Punk - Harder Better Faster.flac')).toEqual({
      artist: 'Daft Punk',
      title: 'Harder Better Faster',
    });
    expect(parseAudioFilename('Midnight_City.mp3')).toEqual({
      artist: 'Local File',
      title: 'Midnight City',
    });
  });

  it('validates supported audio extensions and mime types', () => {
    expect(isSupportedAudioFile('song.flac')).toBe(true);
    expect(isSupportedAudioFile('track.m4a')).toBe(true);
    expect(isSupportedAudioFile('clip.opus')).toBe(true);
    expect(isSupportedAudioFile('notes.txt')).toBe(false);
    expect(isSupportedAudioFile('unknown.bin', 'audio/mpeg')).toBe(true);
  });

  it('converts local records to Track objects with local: prefix', () => {
    expect(isLocalVideoId('local:123')).toBe(true);
    expect(isLocalVideoId('dQw4w9WgXcQ')).toBe(false);
    const track = localRecordToTrack({
      id: '123',
      videoId: 'local:123',
      title: 'Test Track',
      artist: 'Test Artist',
      album: null,
      durationSec: 185,
      mime: 'audio/flac',
      sizeBytes: 1024,
      addedAt: 1000,
      fileName: 'Test Artist - Test Track.flac',
    });
    expect(track.videoId).toBe('local:123');
    expect(track.title).toBe('Test Track');
    expect(track.artists[0]?.name).toBe('Test Artist');
    expect(track.durationSec).toBe(185);
  });
});
