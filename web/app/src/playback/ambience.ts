import { create } from 'zustand';

export type AmbienceSoundId = 'off' | 'rain' | 'brown' | 'cafe' | 'white';
export type PomodoroPhase = 'idle' | 'focus' | 'break';

export const AMBIENCE_SOUNDS: ReadonlyArray<{ id: AmbienceSoundId; label: string; description: string }> = [
  { id: 'off', label: 'Off', description: 'No ambient background layer' },
  { id: 'rain', label: 'Warm Rain', description: 'Soft filtered rainfall texture' },
  { id: 'brown', label: 'Brown Noise', description: 'Deep low-frequency focus rumble' },
  { id: 'cafe', label: 'Café Murmur', description: 'Warm mid-band room ambience' },
  { id: 'white', label: 'White Noise', description: 'Crisp full-spectrum masking' },
];

export const POMODORO_PRESETS = [15, 25, 45, 60] as const;

const STORAGE_KEY = 'bitchord:focus-ambience';

interface PersistedAmbience {
  sound: AmbienceSoundId;
  volume: number;
  pomodoroMinutes: number;
  pauseMusicOnFinish: boolean;
}

const DEFAULTS: PersistedAmbience = {
  sound: 'off',
  volume: 0.35,
  pomodoroMinutes: 25,
  pauseMusicOnFinish: true,
};

function loadPersisted(): PersistedAmbience {
  if (typeof localStorage === 'undefined') return DEFAULTS;
  try {
    const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<PersistedAmbience>;
    const validSound = AMBIENCE_SOUNDS.some((s) => s.id === raw.sound) ? raw.sound! : DEFAULTS.sound;
    return {
      sound: validSound,
      volume: typeof raw.volume === 'number' && Number.isFinite(raw.volume) ? Math.min(1, Math.max(0, raw.volume)) : DEFAULTS.volume,
      pomodoroMinutes: typeof raw.pomodoroMinutes === 'number' && raw.pomodoroMinutes >= 5 ? raw.pomodoroMinutes : DEFAULTS.pomodoroMinutes,
      pauseMusicOnFinish: typeof raw.pauseMusicOnFinish === 'boolean' ? raw.pauseMusicOnFinish : DEFAULTS.pauseMusicOnFinish,
    };
  } catch {
    return DEFAULTS;
  }
}

function savePersisted(data: PersistedAmbience): void {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(data));
  } catch {
    // Ignore storage errors.
  }
}

export function formatFocusCountdown(remainingMs: number): string {
  const totalSec = Math.max(0, Math.ceil(remainingMs / 1000));
  const min = Math.floor(totalSec / 60);
  const sec = totalSec % 60;
  return `${String(min).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
}

export function generateNoiseSamples(kind: Exclude<AmbienceSoundId, 'off'>, length: number): Float32Array<ArrayBuffer> {
  const out = new Float32Array(new ArrayBuffer(length * 4));
  let lastOut = 0;
  let b0 = 0;
  let b1 = 0;
  let b2 = 0;
  for (let i = 0; i < length; i++) {
    const white = Math.random() * 2 - 1;
    if (kind === 'white') {
      out[i] = white * 0.25;
    } else if (kind === 'brown') {
      lastOut = (lastOut + 0.02 * white) / 1.02;
      out[i] = lastOut * 2.2;
    } else if (kind === 'rain') {
      b0 = 0.99765 * b0 + white * 0.099046;
      b1 = 0.963 * b1 + white * 0.2965164;
      b2 = 0.57 * b2 + white * 1.0526913;
      out[i] = (b0 + b1 + b2 + white * 0.1848) * 0.08;
    } else {
      // Cafe murmur: warm pink/brown blend with slow amplitude modulation.
      b0 = 0.995 * b0 + white * 0.07;
      const mod = 0.75 + 0.25 * Math.sin((i / length) * Math.PI * 6);
      out[i] = b0 * 0.55 * mod;
    }
  }
  return out;
}

// ---- Procedural Web Audio Engine ----

let audioCtx: AudioContext | null = null;
let sourceNode: AudioBufferSourceNode | null = null;
let gainNode: GainNode | null = null;
let activeSound: AmbienceSoundId = 'off';

function stopNoiseGraph(): void {
  try {
    sourceNode?.stop();
  } catch {
    // Ignore already stopped.
  }
  sourceNode?.disconnect();
  sourceNode = null;
  activeSound = 'off';
}

function syncNoiseGraph(sound: AmbienceSoundId, volume: number): void {
  if (typeof window === 'undefined') return;
  if (sound === 'off') {
    stopNoiseGraph();
    return;
  }
  const Ctor = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
  if (!Ctor) return;
  if (!audioCtx) {
    audioCtx = new Ctor();
    gainNode = audioCtx.createGain();
    gainNode.connect(audioCtx.destination);
  }
  if (audioCtx.state === 'suspended') void audioCtx.resume();
  if (gainNode) {
    gainNode.gain.setTargetAtTime(Math.min(1, Math.max(0, volume)), audioCtx.currentTime, 0.05);
  }
  if (activeSound === sound && sourceNode) return;

  stopNoiseGraph();
  const sampleRate = audioCtx.sampleRate || 44100;
  const frames = sampleRate * 4;
  const buffer = audioCtx.createBuffer(1, frames, sampleRate);
  buffer.copyToChannel(generateNoiseSamples(sound, frames), 0);

  const src = audioCtx.createBufferSource();
  src.buffer = buffer;
  src.loop = true;

  const filter = audioCtx.createBiquadFilter();
  if (sound === 'rain') {
    filter.type = 'lowpass';
    filter.frequency.value = 1800;
  } else if (sound === 'brown') {
    filter.type = 'lowpass';
    filter.frequency.value = 420;
  } else if (sound === 'cafe') {
    filter.type = 'bandpass';
    filter.frequency.value = 650;
    filter.Q.value = 0.7;
  } else {
    filter.type = 'lowpass';
    filter.frequency.value = 8000;
  }

  src.connect(filter);
  filter.connect(gainNode!);
  src.start();
  sourceNode = src;
  activeSound = sound;
}

// ---- Focus / Pomodoro Timer ----

let pomodoroTimer: ReturnType<typeof setTimeout> | null = null;

export interface FocusAmbienceState extends PersistedAmbience {
  pomodoroEndsAt: number | null;
  pomodoroPhase: PomodoroPhase;
  setSound: (sound: AmbienceSoundId) => void;
  setVolume: (volume: number) => void;
  setPomodoroMinutes: (minutes: number) => void;
  setPauseMusicOnFinish: (on: boolean) => void;
  startPomodoro: (minutes?: number, onComplete?: () => void) => void;
  stopPomodoro: () => void;
}

export const useFocusAmbience = create<FocusAmbienceState>()((set, get) => {
  const initial = loadPersisted();
  const persist = () => {
    const s = get();
    savePersisted({
      sound: s.sound,
      volume: s.volume,
      pomodoroMinutes: s.pomodoroMinutes,
      pauseMusicOnFinish: s.pauseMusicOnFinish,
    });
  };

  return {
    ...initial,
    pomodoroEndsAt: null,
    pomodoroPhase: 'idle',

    setSound(sound) {
      set({ sound });
      persist();
      syncNoiseGraph(sound, get().volume);
    },

    setVolume(volume) {
      const clamped = Math.min(1, Math.max(0, volume));
      set({ volume: clamped });
      persist();
      syncNoiseGraph(get().sound, clamped);
    },

    setPomodoroMinutes(pomodoroMinutes) {
      set({ pomodoroMinutes });
      persist();
    },

    setPauseMusicOnFinish(pauseMusicOnFinish) {
      set({ pauseMusicOnFinish });
      persist();
    },

    startPomodoro(minutes, onComplete) {
      if (pomodoroTimer) {
        clearTimeout(pomodoroTimer);
        pomodoroTimer = null;
      }
      const mins = minutes ?? get().pomodoroMinutes;
      const endsAt = Date.now() + mins * 60_000;
      set({ pomodoroMinutes: mins, pomodoroEndsAt: endsAt, pomodoroPhase: 'focus' });
      pomodoroTimer = setTimeout(() => {
        pomodoroTimer = null;
        set({ pomodoroEndsAt: null, pomodoroPhase: 'idle' });
        onComplete?.();
      }, mins * 60_000);
    },

    stopPomodoro() {
      if (pomodoroTimer) {
        clearTimeout(pomodoroTimer);
        pomodoroTimer = null;
      }
      set({ pomodoroEndsAt: null, pomodoroPhase: 'idle' });
    },
  };
});
