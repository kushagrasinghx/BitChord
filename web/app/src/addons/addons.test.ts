import { describe, expect, it } from 'vitest';
import manifestFixture from '../../../fixtures/addon/manifest.json';
import searchFixture from '../../../fixtures/addon/search-let-down.json';
import streamFixture from '../../../fixtures/addon/stream-let-down.json';
import { ranked, sharesArtist, withinSeconds } from '@/data/match/trackMatcher';
import { endpoint, manifestUrl, normalizeBase, redact } from './client';
import { formatOf, isBetter, isLossless, qualityTier, summary, unplayable } from './format';
import { mimeTypeFor } from './media';
import { bestQualityOption, asFlag, parseManifest, parseSearch, parseStream, qualityOptions } from './models';
import { inspectPcmOrDsfHeader } from './probe';
import { hasVersionMismatch, parseTrackKey, trackKey } from './resolve';

const TOKEN = 'eyJ2Ijo3.abc-DEF_123';

describe('addon URLs', () => {
  it('drops a pasted manifest.json and keeps the query, which configures the addon', () => {
    const base = normalizeBase(`https://addon.example/${TOKEN}/quality/manifest.json?sources=tidal`);
    expect(base).toBe(`https://addon.example/${TOKEN}/quality?sources=tidal`);
    expect(manifestUrl(base)).toBe(`https://addon.example/${TOKEN}/quality/manifest.json?sources=tidal`);
  });

  it('accepts the root, with or without a trailing slash', () => {
    expect(normalizeBase('https://addon.example/abc/')).toBe('https://addon.example/abc');
    expect(normalizeBase(' https://addon.example ')).toBe('https://addon.example');
    expect(normalizeBase('https://addon.example/x/addon.json')).toBe('https://addon.example/x');
  });

  it('puts an id in one path segment, so a / or ? in it cannot change the endpoint', () => {
    const url = endpoint('https://addon.example/t?sources=tidal', ['stream', 'tidal:1/../x?y'], { quality: 'LOSSLESS' });
    expect(url).toBe('https://addon.example/t/stream/tidal%3A1%2F..%2Fx%3Fy?sources=tidal&quality=LOSSLESS');
  });

  it('hides path and query (they hold the token) in logs', () => {
    expect(redact(`https://addon.example/${TOKEN}/quality?sources=tidal`)).toBe('https://addon.example/***');
  });
});

describe('addon answers (captured from a live addon)', () => {
  it('reads the manifest: settings defaults and no auth flag', () => {
    const manifest = parseManifest(manifestFixture);
    expect(manifest.id).toBe('com.unified.music.quality');
    expect(manifest.resources).toContain('search');
    expect(manifest.requiresBitChordAuth).toBe(false);
    expect(manifest.settings.find((s) => s.key === 'atmos_codec')?.defaultValue).toBe('off');
    // Its only select is Atmos, not quality: nothing to pick.
    expect(qualityOptions(manifest)).toEqual([]);
  });

  it('reads search rows', () => {
    const rows = parseSearch(searchFixture);
    expect(rows[0]).toMatchObject({ id: 'tidal:58990515', title: 'Let Down', artist: 'Radiohead', durationSec: 299, isDolbyAtmos: false });
    expect(qualityTier(`${rows[0]!.audioQuality} ${rows[0]!.format}`)).toBe('LOSSLESS');
  });

  it('matches the recording among the rows: same title, artist and runtime', () => {
    const target = { title: 'Let Down', artist: 'Radiohead', durationSec: 299, album: 'OK Computer' };
    const rows = parseSearch(searchFixture).map((r) => ({ title: r.title, artist: r.artist, durationSec: r.durationSec, album: r.album, id: r.id }));
    const matches = ranked(rows, target).filter((m) => sharesArtist(target.artist, m.artist) && withinSeconds(m, target, 5));
    expect(matches.map((m) => m.id)).toEqual(['tidal:58990515']);
  });

  it('reads a Tidal DASH stream as 16-bit FLAC in a manifest', () => {
    const stream = parseStream(streamFixture);
    expect(stream.transport).toBe('dash');
    expect(stream.isEncrypted).toBe(false);
    const format = formatOf(stream, stream.url);
    expect(format).toMatchObject({ codec: 'flac', bitDepth: 16 });
    expect(isLossless(format)).toBe(true);
    expect(unplayable(format)).toBeNull();
    expect(mimeTypeFor(stream.transport, format.codec)).toBe('application/dash+xml');
    expect(summary(format)).toBe('FLAC · 16-bit');
  });
});

describe('formats', () => {
  it('reads quality from labels when the fields are missing', () => {
    const stream = parseStream({ url: 'https://cdn.example/a.flac', quality: 'Hi-Res FLAC 24-bit 96kHz' });
    expect(formatOf(stream, stream.url)).toMatchObject({ codec: 'flac', bitDepth: 24, sampleRateHz: 96000 });
  });

  it('treats a bitrate over 3000 as bits per second', () => {
    expect(parseStream({ url: 'x', bitrate: 320000 }).kbps).toBe(320);
    expect(parseStream({ url: 'x', bitrate: 1411 }).kbps).toBe(1411);
  });

  it('ranks lossless over lossy, then depth and rate', () => {
    const flac16 = { codec: 'flac', kbps: null, sampleRateHz: 44100, bitDepth: 16 };
    const flac24 = { codec: 'flac', kbps: null, sampleRateHz: 96000, bitDepth: 24 };
    const mp3 = { codec: 'mp3', kbps: 320, sampleRateHz: 44100, bitDepth: null };
    expect(isBetter(flac16, mp3)).toBe(true);
    expect(isBetter(mp3, flac16)).toBe(false);
    expect(isBetter(flac24, flac16)).toBe(true);
  });

  it('refuses what Chromium can’t decode unless desktop transcoding is available', () => {
    expect(unplayable({ codec: 'eac3-joc', kbps: null, sampleRateHz: null, bitDepth: null })).not.toBeNull();
    expect(unplayable({ codec: 'alac', kbps: null, sampleRateHz: null, bitDepth: null })).not.toBeNull();
    expect(unplayable({ codec: 'alac', kbps: null, sampleRateHz: null, bitDepth: null }, true)).toBeNull();
  });

  it('refuses an encrypted rendition, however the addon spells it', () => {
    expect(parseStream({ url: 'x', encrypted: 'widevine' }).isEncrypted).toBe(true);
    expect(parseStream({ url: 'x', encrypted: 'none' }).isEncrypted).toBe(false);
    expect(parseStream({ url: 'x', encrypted: false }).isEncrypted).toBe(false);
  });
});

describe('manifest switches and keys', () => {
  it('reads flags however they are written, and nothing else', () => {
    expect([asFlag(1), asFlag('true'), asFlag('1'), asFlag(true)]).toEqual([true, true, true, true]);
    expect([asFlag(0), asFlag('false'), asFlag('off')]).toEqual([false, false, false]);
    expect([asFlag(null), asFlag('maybe'), asFlag({})]).toEqual([null, null, null]);
    expect(parseManifest({ id: 'a', bitchordAuth: '1' }).requiresBitChordAuth).toBe(true);
  });

  it('round-trips an addon row key, ids with separators included', () => {
    const key = trackKey('cfg-1', 'tidal:58990515::x');
    expect(parseTrackKey(key)).toEqual({ configId: 'cfg-1', trackId: 'tidal:58990515::x' });
    expect(parseTrackKey('dQw4w9WgXcQ')).toBeNull();
  });

  it('guards against unrequested version-tag mismatches', () => {
    expect(hasVersionMismatch('Let Down', 'Let Down (Acoustic)')).toBe(true);
    expect(hasVersionMismatch('Let Down', 'Let Down (Live at Glastonbury)')).toBe(true);
    expect(hasVersionMismatch('Let Down (Acoustic)', 'Let Down (Acoustic)')).toBe(false);
    expect(hasVersionMismatch('Let Down', 'Let Down (Remastered)')).toBe(false);
  });

  it('picks the highest quality tier regardless of list order', () => {
    expect(
      bestQualityOption([
        { value: 'MP3_320', label: 'MP3 320' },
        { value: 'FLAC', label: 'CD Lossless' },
        { value: 'HI_RES_LOSSLESS', label: 'Hi-Res 24-bit' },
      ]),
    ).toBe('HI_RES_LOSSLESS');
  });

  it('parses WAV header sample rate, bit depth, and channels', () => {
    const wav = new Uint8Array(44);
    wav.set([0x52, 0x49, 0x46, 0x46, 0x24, 0, 0, 0, 0x57, 0x41, 0x56, 0x45]);
    wav.set([0x66, 0x6d, 0x74, 0x20, 16, 0, 0, 0], 12);
    wav[20] = 1;
    wav[22] = 2;
    wav[24] = 0x00; wav[25] = 0x77; wav[26] = 0x01; wav[27] = 0x00;
    wav[34] = 24;
    expect(inspectPcmOrDsfHeader(wav)).toEqual({ sampleRateHz: 96000, bitDepth: 24, channels: 2 });
  });
});
