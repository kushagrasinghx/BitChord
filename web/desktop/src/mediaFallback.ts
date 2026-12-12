import { execFile, spawn, type ChildProcessByStdio } from 'node:child_process';
import { existsSync } from 'node:fs';
import type { Readable } from 'node:stream';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

const YT_DLP_CANDIDATES = [
  process.env.BITCHORD_YTDLP_PATH,
  '/opt/homebrew/bin/yt-dlp',
  '/usr/local/bin/yt-dlp',
  '/usr/bin/yt-dlp',
  'yt-dlp',
].filter((p): p is string => Boolean(p));

const FFMPEG_CANDIDATES = [
  process.env.BITCHORD_FFMPEG_PATH,
  '/opt/homebrew/bin/ffmpeg',
  '/usr/local/bin/ffmpeg',
  '/usr/bin/ffmpeg',
  'ffmpeg',
].filter((p): p is string => Boolean(p));

function findBinary(candidates: string[]): string | null {
  for (const bin of candidates) {
    if (!bin.includes('/')) return bin;
    if (existsSync(bin)) return bin;
  }
  return null;
}

export interface YtDlpAudioResult {
  url: string;
  title: string;
  author: string;
  durationSec: number;
  codec: string | null;
  bitrateKbps: number | null;
}

/**
 * Resolves a YouTube video's best audio-only stream via local `yt-dlp` when
 * InnerTube and Invidious both fail.
 */
export async function resolveYtDlpAudio(videoId: string): Promise<YtDlpAudioResult | null> {
  if (!/^[a-zA-Z0-9_-]{6,20}$/.test(videoId)) return null;
  const bin = findBinary(YT_DLP_CANDIDATES);
  if (!bin) return null;

  try {
    const { stdout } = await execFileAsync(
      bin,
      [
        '--dump-single-json',
        '--no-warnings',
        '--no-playlist',
        '-f',
        'bestaudio[acodec^=opus]/bestaudio/best',
        `https://www.youtube.com/watch?v=${videoId}`,
      ],
      { timeout: 14_000, maxBuffer: 4 * 1024 * 1024 },
    );
    const info = JSON.parse(stdout) as {
      url?: string;
      title?: string;
      uploader?: string;
      channel?: string;
      artist?: string;
      duration?: number;
      acodec?: string;
      abr?: number;
      tbr?: number;
    };
    if (!info.url) return null;
    const kbps = info.abr ? Math.round(info.abr) : info.tbr ? Math.round(info.tbr) : null;
    return {
      url: info.url,
      title: info.title ?? '',
      author: info.artist ?? info.channel ?? info.uploader ?? '',
      durationSec: Number.isFinite(info.duration) ? Math.round(info.duration!) : 0,
      codec: info.acodec ? info.acodec.toUpperCase() : null,
      bitrateKbps: kbps,
    };
  } catch {
    return null;
  }
}

/**
 * Spawns `ffmpeg` to transcode any unsupported audio container/codec (DSD,
 * ALAC, WavPack, APE, WMA, raw TS) into lossless FLAC on stdout for
 * `bitchord-media://` playback.
 */
export function spawnFfmpegFlacStream(
  inputUrl: string,
  headers?: Record<string, string>,
): ChildProcessByStdio<null, Readable, null> | null {
  const bin = findBinary(FFMPEG_CANDIDATES);
  if (!bin) return null;
  const args = ['-hide_banner', '-loglevel', 'error'];
  if (/^https?:\/\//i.test(inputUrl) && headers) {
    const ua = headers['User-Agent'] ?? headers['user-agent'];
    if (ua) args.push('-user_agent', ua);
    const headerLines = Object.entries(headers)
      .filter(([k]) => k.toLowerCase() !== 'user-agent')
      .map(([k, v]) => `${k}: ${v}`)
      .join('\r\n');
    if (headerLines) args.push('-headers', `${headerLines}\r\n`);
  }
  args.push('-i', inputUrl, '-vn', '-c:a', 'flac', '-compression_level', '2', '-f', 'flac', 'pipe:1');
  return spawn(bin, args, { stdio: ['ignore', 'pipe', 'ignore'] });
}
