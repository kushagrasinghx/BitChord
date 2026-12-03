// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useVoiceSearch, type VoiceSearchResponse } from './voiceSearch';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

class Recorder {
  state: RecordingState = 'inactive';
  mimeType = 'audio/webm';
  ondataavailable?: (event: { data: Blob }) => void;
  onstop?: () => void;

  start() { this.state = 'recording'; }
  stop() {
    this.state = 'inactive';
    this.ondataavailable?.({ data: new Blob(['voice']) });
    this.onstop?.();
  }
}

class TranscriptionWorker {
  onmessage?: (event: { data: VoiceSearchResponse }) => void;
  terminate = vi.fn();
  postMessage = vi.fn();

  constructor() { workers.push(this); }
}

const workers: TranscriptionWorker[] = [];
const stopTrack = vi.fn();
const inputStream = { getTracks: () => [{ stop: stopTrack }] };
const getUserMedia = vi.fn<() => Promise<typeof inputStream>>();
let voice: ReturnType<typeof useVoiceSearch>;
let host: HTMLDivElement;
let root: Root;
let onQuery: ReturnType<typeof vi.fn<(query: string) => void>>;

function Harness() {
  voice = useVoiceSearch(true, onQuery);
  return null;
}

beforeEach(() => {
  workers.length = 0;
  stopTrack.mockReset();
  getUserMedia.mockReset().mockResolvedValue(inputStream);
  vi.stubGlobal('navigator', { mediaDevices: { getUserMedia } });
  vi.stubGlobal('MediaRecorder', Recorder);
  vi.stubGlobal('AudioContext', class {
    decodeAudioData = async () => ({
      length: 1,
      numberOfChannels: 1,
      getChannelData: () => new Float32Array([0.5]),
    });
    close = async () => {};
  });
  vi.stubGlobal('Worker', TranscriptionWorker);
  onQuery = vi.fn();
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  act(() => root.render(<Harness />));
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

describe('desktop voice search', () => {
  it('releases the microphone before transcribing and submits the recognized text', async () => {
    await act(async () => { void voice.start(); });
    expect(getUserMedia).toHaveBeenCalledWith({ audio: true, video: false });
    expect(voice.state).toBe('recording');

    await act(async () => voice.stop());
    expect(stopTrack).toHaveBeenCalledOnce();
    expect(voice.state).toBe('preparing');
    const worker = workers[0]!;
    expect(worker.postMessage).toHaveBeenCalledOnce();

    act(() => worker.onmessage?.({ data: { status: 'transcribing' } }));
    expect(voice.state).toBe('transcribing');
    await act(async () => worker.onmessage?.({ data: { status: 'complete', text: '宇多田ヒカル' } }));
    expect(onQuery).toHaveBeenCalledWith('宇多田ヒカル');
    expect(worker.terminate).toHaveBeenCalledOnce();
    expect(voice.state).toBe('idle');
  });

  it('stops a microphone stream that arrives after cancellation', async () => {
    let resolvePermission!: (stream: typeof inputStream) => void;
    getUserMedia.mockReturnValueOnce(new Promise((resolve) => { resolvePermission = resolve; }));
    await act(async () => { void voice.start(); });
    expect(voice.state).toBe('permission');
    act(() => voice.cancel());

    await act(async () => resolvePermission(inputStream));
    expect(stopTrack).toHaveBeenCalledOnce();
    expect(workers).toHaveLength(0);
    expect(onQuery).not.toHaveBeenCalled();
    expect(voice.state).toBe('idle');
  });

  it('discards a transcription if the listener cancels it', async () => {
    await act(async () => { void voice.start(); });
    await act(async () => voice.stop());
    const worker = workers[0]!;
    await act(async () => voice.cancel());
    await act(async () => worker.onmessage?.({ data: { status: 'complete', text: 'stale query' } }));
    expect(worker.terminate).toHaveBeenCalledOnce();
    expect(onQuery).not.toHaveBeenCalled();
    expect(voice.state).toBe('idle');
  });
});
