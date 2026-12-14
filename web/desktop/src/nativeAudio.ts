import { app } from 'electron';
import { spawn, type ChildProcessByStdio } from 'node:child_process';
import type { Readable, Writable } from 'node:stream';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import {
  errorResponse,
  okResponse,
  type AudioHardwareStatus,
  type BridgeRequest,
  type BridgeResponse,
} from '@bitchord/shared/bridge';

interface HelperStatus {
  supported: boolean;
  deviceId: number;
  deviceName: string;
  nominalSampleRateHz: number;
  supportedSampleRates: number[];
  hogPid: number;
  isExclusiveByUs: boolean;
  volume: number | null;
  error?: string | null;
}

interface HelperResponse {
  id?: number | null;
  ok: boolean;
  status: HelperStatus;
}

const UNSUPPORTED_STATUS: AudioHardwareStatus = {
  supported: false,
  platform: process.platform,
  deviceId: 0,
  deviceName: 'System Default',
  nominalSampleRateHz: 0,
  supportedSampleRates: [],
  exclusiveMode: false,
  hardwareVolume: null,
  error: process.platform === 'darwin' ? 'CoreAudio helper unavailable' : 'Only supported on macOS',
};

function helperBinaryPath(): string | null {
  if (process.platform !== 'darwin') return null;
  const local = join(__dirname, 'BitChordAudioHelper');
  const unpacked = local.replace(/app\.asar([\\/])/, 'app.asar.unpacked$1');
  if (unpacked !== local && existsSync(unpacked)) return unpacked;
  if (existsSync(local)) return local;
  return null;
}

function mapStatus(raw: HelperStatus): AudioHardwareStatus {
  return {
    supported: Boolean(raw.supported),
    platform: process.platform,
    deviceId: raw.deviceId ?? 0,
    deviceName: raw.deviceName || 'System Default',
    nominalSampleRateHz: raw.nominalSampleRateHz ?? 0,
    supportedSampleRates: Array.isArray(raw.supportedSampleRates) ? raw.supportedSampleRates : [],
    exclusiveMode: Boolean(raw.isExclusiveByUs),
    hardwareVolume: typeof raw.volume === 'number' ? raw.volume : null,
    error: raw.error ?? null,
  };
}

type HelperDaemon = ChildProcessByStdio<Writable, Readable, null>;

let daemon: HelperDaemon | null = null;
let stdoutBuffer = '';
let nextCmdId = 1;
const pending = new Map<number, { resolve: (res: HelperResponse) => void; reject: (err: Error) => void; timer: ReturnType<typeof setTimeout> }>();

function ensureDaemon(): HelperDaemon | null {
  if (daemon && !daemon.killed && daemon.exitCode === null) return daemon;
  const bin = helperBinaryPath();
  if (!bin) return null;

  const child = spawn(bin, ['--daemon'], {
    stdio: ['pipe', 'pipe', 'ignore'],
  });
  stdoutBuffer = '';

  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk: string) => {
    stdoutBuffer += chunk;
    let idx: number;
    while ((idx = stdoutBuffer.indexOf('\n')) >= 0) {
      const line = stdoutBuffer.slice(0, idx).trim();
      stdoutBuffer = stdoutBuffer.slice(idx + 1);
      if (!line) continue;
      try {
        const parsed = JSON.parse(line) as HelperResponse;
        if (typeof parsed.id === 'number') {
          const entry = pending.get(parsed.id);
          if (entry) {
            clearTimeout(entry.timer);
            pending.delete(parsed.id);
            entry.resolve(parsed);
          }
        }
      } catch {
        // Ignore malformed helper output.
      }
    }
  });

  child.on('exit', () => {
    if (daemon === child) daemon = null;
    for (const [id, entry] of pending) {
      clearTimeout(entry.timer);
      entry.reject(new Error('BitChordAudioHelper exited'));
      pending.delete(id);
    }
  });

  child.on('error', (err) => {
    if (daemon === child) daemon = null;
    for (const [id, entry] of pending) {
      clearTimeout(entry.timer);
      entry.reject(err);
      pending.delete(id);
    }
  });

  daemon = child;
  return child;
}

async function sendCommand(payload: Record<string, unknown>): Promise<AudioHardwareStatus> {
  const child = ensureDaemon();
  if (!child) return UNSUPPORTED_STATUS;

  const id = nextCmdId++;
  const resp = await new Promise<HelperResponse>((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error('CoreAudio helper timed out'));
    }, 4000);
    pending.set(id, { resolve, reject, timer });
    try {
      child.stdin.write(`${JSON.stringify({ id, ...payload })}\n`);
    } catch (err) {
      clearTimeout(timer);
      pending.delete(id);
      reject(err instanceof Error ? err : new Error(String(err)));
    }
  });

  const mapped = mapStatus(resp.status);
  if (!resp.ok && mapped.error) {
    return mapped;
  }
  return mapped;
}

export function isAudioRequest(request: BridgeRequest): boolean {
  return request.method.startsWith('audio.');
}

export async function handleAudioRequest(request: BridgeRequest): Promise<BridgeResponse> {
  try {
    switch (request.method) {
      case 'audio.status':
        return okResponse<'audio.status'>(request.id, await sendCommand({ cmd: 'status' }));
      case 'audio.setSampleRate': {
        const { sampleRateHz } = (request as BridgeRequest<'audio.setSampleRate'>).params;
        if (!Number.isFinite(sampleRateHz) || sampleRateHz <= 0) {
          return errorResponse(request.id, 'internal', 'Invalid sampleRateHz');
        }
        return okResponse<'audio.setSampleRate'>(request.id, await sendCommand({ cmd: 'setRate', hz: sampleRateHz }));
      }
      case 'audio.setExclusiveMode': {
        const { enabled } = (request as BridgeRequest<'audio.setExclusiveMode'>).params;
        const enable = Boolean(enabled);
        if (!enable) {
          return okResponse<'audio.setExclusiveMode'>(request.id, await sendCommand({ cmd: 'setHog', enabled: false }));
        }
        const metrics = app.getAppMetrics();
        const audioProc = metrics.find(
          (m) =>
            m.type === 'Utility' &&
            (m.name?.toLowerCase().includes('audio') ||
              (m as { serviceName?: string }).serviceName?.toLowerCase().includes('audio')),
        );
        if (!audioProc?.pid) {
          const current = await sendCommand({ cmd: 'status' });
          return okResponse<'audio.setExclusiveMode'>(request.id, {
            ...current,
            exclusiveMode: false,
            error: 'Audio output process not active yet — start playback first',
          });
        }
        return okResponse<'audio.setExclusiveMode'>(
          request.id,
          await sendCommand({ cmd: 'setHog', enabled: true, pid: audioProc.pid }),
        );
      }
      case 'audio.setHardwareVolume': {
        const { volume } = (request as BridgeRequest<'audio.setHardwareVolume'>).params;
        if (!Number.isFinite(volume)) {
          return errorResponse(request.id, 'internal', 'Invalid volume');
        }
        return okResponse<'audio.setHardwareVolume'>(
          request.id,
          await sendCommand({ cmd: 'setVolume', volume: Math.max(0, Math.min(1, volume)) }),
        );
      }
      case 'audio.restore':
        return okResponse<'audio.restore'>(request.id, await sendCommand({ cmd: 'restore' }));
      default:
        return errorResponse(request.id, 'unsupported', `${request.method} is not supported`);
    }
  } catch (error) {
    return errorResponse(request.id, 'internal', error instanceof Error ? error.message : String(error));
  }
}

export function disposeNativeAudio(): void {
  if (!daemon) return;
  const child = daemon;
  daemon = null;
  try {
    child.stdin.write(`${JSON.stringify({ id: nextCmdId++, cmd: 'restore' })}\n`);
    child.stdin.end();
  } catch {
    try {
      child.kill();
    } catch {
      // Ignore already exited child.
    }
  }
}
