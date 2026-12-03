import { useEffect, useRef, useState } from 'react';

const MAX_RECORDING_MS = 8_000;
const TRANSCRIPTION_TIMEOUT_MS = 120_000;
const SPEECH_SAMPLE_RATE = 16_000;

export type VoiceSearchResponse =
  | { status: 'transcribing' }
  | { status: 'complete'; text: string }
  | { status: 'failed' };

async function record(signal: AbortSignal, onStart: (stop: () => void) => void): Promise<Blob> {
  const stream = await navigator.mediaDevices.getUserMedia({ audio: true, video: false });
  try {
    signal.throwIfAborted();
    const recorder = new MediaRecorder(stream);
    return await new Promise<Blob>((resolve, reject) => {
      const chunks: Blob[] = [];
      const stop = () => {
        if (recorder.state === 'recording') recorder.stop();
      };
      function cleanup() {
        clearTimeout(timer);
        signal.removeEventListener('abort', abort);
      }
      function abort() {
        cleanup();
        stop();
        reject(signal.reason);
      }
      const timer = setTimeout(stop, MAX_RECORDING_MS);
      signal.addEventListener('abort', abort, { once: true });
      recorder.ondataavailable = ({ data }) => { if (data.size > 0) chunks.push(data); };
      recorder.onstop = () => {
        cleanup();
        if (!signal.aborted) resolve(new Blob(chunks, { type: recorder.mimeType }));
      };
      recorder.onerror = () => {
        cleanup();
        reject(new Error('Microphone recording failed.'));
      };
      try {
        recorder.start();
        onStart(stop);
      } catch (error) {
        cleanup();
        reject(error);
      }
    });
  } finally {
    for (const track of stream.getTracks()) track.stop();
  }
}

async function decode(recording: Blob): Promise<Float32Array<ArrayBuffer>> {
  const context = new AudioContext({ sampleRate: SPEECH_SAMPLE_RATE });
  try {
    const buffer = await context.decodeAudioData(await recording.arrayBuffer());
    const mono = new Float32Array(buffer.length);
    for (let c = 0; c < buffer.numberOfChannels; c++) {
      const channel = buffer.getChannelData(c);
      for (let i = 0; i < channel.length; i++) mono[i] = mono[i]! + channel[i]! / buffer.numberOfChannels;
    }
    return mono;
  } finally {
    await context.close();
  }
}

function transcribe(audio: Float32Array<ArrayBuffer>, signal: AbortSignal, onReady: () => void): Promise<string> {
  signal.throwIfAborted();
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./voiceSearch.worker.ts', import.meta.url), { type: 'module' });
    function cleanup() {
      signal.removeEventListener('abort', abort);
      clearTimeout(timeout);
      worker.terminate();
    }
    function fail() {
      cleanup();
      reject(new Error('Voice recognition could not finish.'));
    }
    function abort() {
      cleanup();
      reject(signal.reason);
    }
    const timeout = setTimeout(fail, TRANSCRIPTION_TIMEOUT_MS);
    signal.addEventListener('abort', abort, { once: true });
    worker.onerror = fail;
    worker.onmessage = ({ data }: MessageEvent<VoiceSearchResponse>) => {
      if (signal.aborted) return;
      if (data.status === 'transcribing') {
        onReady();
      } else if (data.status === 'complete') {
        cleanup();
        resolve(data.text);
      } else {
        fail();
      }
    };
    try {
      worker.postMessage(audio, [audio.buffer]);
    } catch {
      fail();
    }
  });
}

type VoiceState = 'idle' | 'permission' | 'recording' | 'preparing' | 'transcribing' | 'empty' | 'unavailable' | 'failed';
type VoiceSession = { controller: AbortController; stop?: () => void };

export function useVoiceSearch(enabled: boolean, onQuery: (query: string) => void) {
  const [state, setState] = useState<VoiceState>('idle');
  const session = useRef<VoiceSession | null>(null);
  const submit = useRef(onQuery);
  useEffect(() => { submit.current = onQuery; }, [onQuery]);

  function cancel() {
    session.current?.controller.abort();
    session.current = null;
    setState('idle');
  }

  useEffect(() => {
    if (!enabled) return;
    const onVisibilityChange = () => { if (document.hidden) cancel(); };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      document.removeEventListener('visibilitychange', onVisibilityChange);
      session.current?.controller.abort();
      session.current = null;
    };
  }, [enabled]);

  async function start() {
    if (!enabled || session.current) return;
    const request: VoiceSession = { controller: new AbortController() };
    session.current = request;
    const { signal } = request.controller;
    setState('permission');
    let recorded = false;
    try {
      const clip = await record(signal, (stop) => {
        request.stop = stop;
        recorded = true;
        setState('recording');
      });
      request.stop = undefined;
      signal.throwIfAborted();
      if (!clip.size) {
        setState('empty');
        return;
      }
      setState('preparing');
      const audio = await decode(clip);
      signal.throwIfAborted();
      if (!audio.some((sample) => Math.abs(sample) > 0.005)) {
        setState('empty');
        return;
      }
      const text = await transcribe(audio, signal, () => setState('transcribing'));
      signal.throwIfAborted();
      setState(text ? 'idle' : 'empty');
      if (text) submit.current(text);
    } catch {
      if (!signal.aborted) setState(recorded ? 'failed' : 'unavailable');
    } finally {
      if (session.current === request) session.current = null;
    }
  }

  const busy = state === 'permission' || state === 'recording' || state === 'preparing' || state === 'transcribing';
  return { state, busy, start, stop: () => session.current?.stop?.(), cancel };
}
