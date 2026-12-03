import type { useVoiceSearch as useDesktopVoiceSearch } from './voiceSearch';

// The hosted site does not ship the desktop transcription worker or WASM.
export function useVoiceSearch(): ReturnType<typeof useDesktopVoiceSearch> {
  return { state: 'idle', busy: false, start: async () => {}, stop: () => {}, cancel: () => {} };
}
