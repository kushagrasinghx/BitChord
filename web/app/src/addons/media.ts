import { config } from '@/config';

/**
 * An addon's media URL as the player fetches it. On the desktop app,
 * `https://host/path` becomes `bitchord-media://host/path`, which the main
 * process fetches without an Origin (web/desktop/src/addons.ts): Tidal's CDN
 * answers 403 to any request that carries one, and a reply without CORS
 * headers would be silent inside Web Audio. Everything else is left alone.
 */
export const MEDIA_SCHEME = 'bitchord-media';

export function proxied(url: string, headers?: Record<string, string> | null): string {
  if (!config.desktop) return url;
  const isHttps = url.startsWith('https://');
  const isHttp = url.startsWith('http://');
  if (!isHttps && !isHttp) return url;
  const rest = isHttps ? url.slice('https://'.length) : url.slice('http://'.length);
  const parsed = new URL(`${MEDIA_SCHEME}://${rest}`);
  if (isHttp) parsed.searchParams.set('_bc_scheme', 'http');
  if (headers && Object.keys(headers).length > 0) {
    const json = JSON.stringify(headers);
    const bytes = new TextEncoder().encode(json);
    let bin = '';
    for (const b of bytes) bin += String.fromCharCode(b);
    const b64 = btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    parsed.searchParams.set('_bc_hdrs', b64);
  }
  return parsed.toString();
}

/** The MIME type to hand Shaka for a stream, from its transport and codec; undefined to let Shaka ask. */
export function mimeTypeFor(transport: 'hls' | 'dash' | null, codec: string | null): string | undefined {
  if (transport === 'dash') return 'application/dash+xml';
  if (transport === 'hls') return 'application/x-mpegurl';
  switch (codec) {
    case 'flac':
      return 'audio/flac';
    case 'mp3':
      return 'audio/mpeg';
    case 'aac':
    case 'he-aac':
    case 'm4a':
    case 'mp4':
      return 'audio/mp4';
    case 'ogg':
    case 'opus':
    case 'vorbis':
      return 'audio/ogg';
    case 'webm':
      return 'audio/webm';
    case 'wav':
      return 'audio/wav';
    default:
      return undefined;
  }
}
