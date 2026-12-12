import { describe, expect, it } from 'vitest';
import { inspectAudioHeaderBytes, parseTotalBytes, probeStreamUrl } from './probe';

describe('parseTotalBytes', () => {
  it('extracts total length from Content-Range', () => {
    expect(parseTotalBytes('bytes 0-4095/28412340', '4096', 206)).toBe(28412340);
  });

  it('uses Content-Length on HTTP 200 when Content-Range is absent', () => {
    expect(parseTotalBytes(null, '1250000', 200)).toBe(1250000);
    expect(parseTotalBytes(null, '4096', 206)).toBeNull();
  });
});

describe('inspectAudioHeaderBytes', () => {
  it('accepts FLAC, MP3, MP4/M4A, Ogg, and WAV magic bytes', () => {
    expect(inspectAudioHeaderBytes(new Uint8Array([0x66, 0x4c, 0x61, 0x43, 0, 0]))).toEqual({ valid: true }); // fLaC
    expect(inspectAudioHeaderBytes(new Uint8Array([0x49, 0x44, 0x33, 4, 0]))).toEqual({ valid: true }); // ID3
    expect(inspectAudioHeaderBytes(new Uint8Array([0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70]))).toEqual({ valid: true }); // ftyp
    expect(inspectAudioHeaderBytes(new Uint8Array([0x4f, 0x67, 0x67, 0x53]))).toEqual({ valid: true }); // OggS
    expect(inspectAudioHeaderBytes(new Uint8Array([0x52, 0x49, 0x46, 0x46]))).toEqual({ valid: true }); // RIFF
  });

  it('rejects HTML, JSON, and plain text error payloads', () => {
    const html = new TextEncoder().encode('<!DOCTYPE html><html><body>403 Forbidden</body></html>');
    const json = new TextEncoder().encode('{"error":"expired"}');
    const text = new TextEncoder().encode('Access Denied by CDN');
    expect(inspectAudioHeaderBytes(html)).toEqual({ valid: false, reason: 'html_or_json_payload' });
    expect(inspectAudioHeaderBytes(json)).toEqual({ valid: false, reason: 'html_or_json_payload' });
    expect(inspectAudioHeaderBytes(text)).toEqual({ valid: false, reason: 'unexpected_text_payload' });
  });
});

describe('probeStreamUrl', () => {
  it('rejects HTTP 403/404 and tiny files', async () => {
    const forbidden = await probeStreamUrl('https://cdn.example/track.flac', null, async () =>
      new Response(null, { status: 403 }),
    );
    expect(forbidden).toEqual({ ok: false, reason: 'http_403' });

    const tiny = await probeStreamUrl('https://cdn.example/track.flac', null, async () =>
      new Response(new Uint8Array([0x66, 0x4c, 0x61, 0x43]), {
        status: 206,
        headers: { 'content-type': 'audio/flac', 'content-range': 'bytes 0-3/12000' },
      }),
    );
    expect(tiny.ok).toBe(false);
    expect(tiny.reason).toBe('too_small:12000');
  });

  it('accepts valid FLAC stream with 206 Partial Content', async () => {
    const ok = await probeStreamUrl('https://cdn.example/track.flac', null, async () =>
      new Response(new Uint8Array([0x66, 0x4c, 0x61, 0x43, 0x00, 0x00, 0x00, 0x22]), {
        status: 206,
        headers: { 'content-type': 'audio/flac', 'content-range': 'bytes 0-7/32000000' },
      }),
    );
    expect(ok.ok).toBe(true);
    expect(ok.contentLength).toBe(32000000);
  });

  it('validates DASH and HLS manifests', async () => {
    const badDash = await probeStreamUrl('https://cdn.example/stream.mpd', 'dash', async () =>
      new Response('<html><body>Error</body></html>', { status: 200, headers: { 'content-type': 'application/dash+xml' } }),
    );
    expect(badDash.ok).toBe(false);

    const goodDash = await probeStreamUrl('https://cdn.example/stream.mpd', 'dash', async () =>
      new Response('<MPD xmlns="urn:mpeg:dash:schema:mpd:2011"></MPD>', {
        status: 200,
        headers: { 'content-type': 'application/dash+xml' },
      }),
    );
    expect(goodDash.ok).toBe(true);
  });
});
