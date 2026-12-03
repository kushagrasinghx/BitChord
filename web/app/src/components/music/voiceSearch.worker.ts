import { env, pipeline } from '@huggingface/transformers';
import wasmFactory from 'voice-onnx-runtime/ort-wasm-simd-threaded.asyncify.mjs?url';
import wasmBinary from 'voice-onnx-runtime/ort-wasm-simd-threaded.asyncify.wasm?url';
import type { VoiceSearchResponse } from './voiceSearch';

env.allowLocalModels = false;
env.useWasmCache = false;
env.backends.onnx.wasm!.numThreads = 1;
env.backends.onnx.wasm!.wasmPaths = { mjs: wasmFactory, wasm: wasmBinary };

self.onmessage = async ({ data }: MessageEvent<Float32Array>) => {
  try {
    const recognize = await pipeline('automatic-speech-recognition', 'onnx-community/whisper-tiny', {
      revision: 'ff4177021cc41f7db950912b73ea4fdf7d01d8e7',
      dtype: 'q8',
      device: 'wasm',
    });
    postMessage({ status: 'transcribing' } satisfies VoiceSearchResponse);
    const result = await recognize(data, { task: 'transcribe', max_new_tokens: 64 });
    const text = (Array.isArray(result) ? result[0]?.text : result.text)?.trim() ?? '';
    postMessage({ status: 'complete', text } satisfies VoiceSearchResponse);
  } catch (error) {
    console.warn('BitChord: local voice recognition failed', error);
    postMessage({ status: 'failed' } satisfies VoiceSearchResponse);
  }
};
