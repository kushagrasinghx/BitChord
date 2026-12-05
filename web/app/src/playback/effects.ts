/**
 * The sound chain after the player's master volume: Sound Check, a 10-band
 * equalizer with a preamp, stereo width, a safety limiter, then an analyser
 * for the visualizer.
 *
 *   master → soundCheck → preamp → 10 peaking/shelf bands → width (mid/side)
 *          → limiter → analyser → destination
 *
 * Every stage is transparent at its neutral setting, so the chain changes
 * nothing until a setting does.
 */
import { create } from 'zustand';
import { persist } from 'zustand/middleware';

export const EQ_BANDS = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000] as const;

export const EQ_PRESETS: Record<string, number[]> = {
  Flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  'Bass Booster': [6, 5, 4, 2.5, 1, 0, 0, 0, 0, 0],
  'Bass Reducer': [-6, -5, -4, -2.5, -1, 0, 0, 0, 0, 0],
  'Treble Booster': [0, 0, 0, 0, 0, 1, 2.5, 4, 5, 6],
  'Vocal Booster': [-2, -2, -1, 1, 3.5, 4, 3, 1.5, 0, -1],
  Acoustic: [4, 4, 3, 1, 2, 2, 3, 3.5, 3, 2],
  Electronic: [4.5, 4, 1, 0, -2, 2, 1, 1.5, 4, 5],
  'Hip-Hop': [5, 4, 1.5, 3, -1, -1, 1.5, -0.5, 2, 3],
  Pop: [-1.5, -1, 0, 2, 4, 4, 2, 0, -1, -1.5],
  Rock: [5, 4, 3, 1.5, -0.5, -1, 0.5, 2.5, 3.5, 4.5],
  Classical: [4.5, 3.5, 3, 2.5, -1.5, -1.5, 0, 2, 3, 4],
  Jazz: [4, 3, 1.5, 2, -1.5, -1.5, 0, 1.5, 3, 3.5],
  'Late Night': [3, 2.5, 1.5, 0.5, 0, 0, -0.5, -1.5, -2.5, -3.5],
  Loudness: [6, 4, 0, 0, -2, 0, -1, -5, 5, 1],
  Spoken: [-3.5, -1, 0, 1, 3.5, 5, 5, 4.5, 3, 0],
};

export interface SoundSettings {
  eqOn: boolean;
  /** A preset's name, or 'Custom' once a band is moved. */
  preset: string;
  bands: number[];
  /** dB before the bands, to make room for boosts. */
  preamp: number;
  /** Plays every song at the same loudness, from YouTube's own loudness measure. */
  soundCheck: boolean;
  /** 0 is mono, 1 as recorded, up to 2 wider. */
  width: number;
  /**
   * Headphone virtualizer: each channel placed as a speaker in front of you
   * (HRTF) with a little room around it. Not Dolby Atmos: YouTube Music only
   * streams stereo, so this places that stereo in space.
   */
  spatial: boolean;
}

interface SoundState extends SoundSettings {
  setEq: (on: boolean) => void;
  setPreset: (name: string) => void;
  setBand: (index: number, db: number) => void;
  setPreamp: (db: number) => void;
  setSoundCheck: (on: boolean) => void;
  setWidth: (width: number) => void;
  setSpatial: (on: boolean) => void;
  reset: () => void;
}

const DEFAULTS: SoundSettings = {
  eqOn: false,
  preset: 'Flat',
  bands: [...EQ_PRESETS.Flat!],
  preamp: 0,
  soundCheck: false,
  width: 1,
  spatial: false,
};

export const useSound = create<SoundState>()(
  persist(
    (set) => ({
      ...DEFAULTS,
      setEq: (eqOn) => set({ eqOn }),
      setPreset: (preset) => set({ preset, bands: [...(EQ_PRESETS[preset] ?? EQ_PRESETS.Flat!)], eqOn: true }),
      setBand: (index, db) =>
        set((s) => {
          const bands = [...s.bands];
          bands[index] = Math.max(-12, Math.min(12, db));
          return { bands, preset: 'Custom', eqOn: true };
        }),
      setPreamp: (preamp) => set({ preamp: Math.max(-12, Math.min(6, preamp)) }),
      setSoundCheck: (soundCheck) => set({ soundCheck }),
      setWidth: (width) => set({ width: Math.max(0, Math.min(2, width)) }),
      setSpatial: (spatial) => set({ spatial }),
      reset: () => set({ ...DEFAULTS, bands: [...DEFAULTS.bands] }),
    }),
    { name: 'bitchord:sound', version: 1 },
  ),
);

/** Whether anything needs the sound routed through Web Audio. */
export function soundNeedsGraph(s: SoundSettings = useSound.getState()): boolean {
  return s.eqOn || s.soundCheck || s.spatial || Math.abs(s.width - 1) > 0.01;
}

// ---- The chain ----------------------------------------------------------------------------

interface Chain {
  ctx: AudioContext;
  soundCheck: GainNode;
  preamp: GainNode;
  bands: BiquadFilterNode[];
  mid: GainNode;
  side: GainNode;
  dry: GainNode;
  wet: GainNode;
  limiter: DynamicsCompressorNode;
  analyser: AnalyserNode;
}

let chain: Chain | null = null;
let loudnessDb: number | null = null;

const db = (value: number) => Math.pow(10, value / 20);

/** Inserts the chain between [master] and the speakers. Called once, when the graph is built. */
export function attachEffects(ctx: AudioContext, master: GainNode): void {
  if (chain) return;
  const soundCheck = new GainNode(ctx, { gain: 1 });
  const preamp = new GainNode(ctx, { gain: 1 });
  const bands = EQ_BANDS.map(
    (frequency, i) =>
      new BiquadFilterNode(ctx, {
        type: i === 0 ? 'lowshelf' : i === EQ_BANDS.length - 1 ? 'highshelf' : 'peaking',
        frequency,
        Q: 1.1,
        gain: 0,
      }),
  );

  // Stereo width as mid/side: L' = M + wS, R' = M − wS.
  const splitter = new ChannelSplitterNode(ctx, { numberOfOutputs: 2 });
  const merger = new ChannelMergerNode(ctx, { numberOfInputs: 2 });
  const mid = new GainNode(ctx, { gain: 0.5 });
  const side = new GainNode(ctx, { gain: 0.5 });
  const invert = (gain: number) => new GainNode(ctx, { gain });
  // mid = (L + R) / 2, side = (L − R) / 2 · width
  splitter.connect(mid, 0);
  splitter.connect(mid, 1);
  const rNeg = invert(-1);
  splitter.connect(side, 0);
  splitter.connect(rNeg, 1);
  rNeg.connect(side);
  // L' = mid + side, R' = mid − side
  const sideNeg = invert(-1);
  mid.connect(merger, 0, 0);
  mid.connect(merger, 0, 1);
  side.connect(merger, 0, 0);
  side.connect(sideNeg);
  sideNeg.connect(merger, 0, 1);

  // A brick-wall-ish limiter: only touches peaks a boost pushed over full scale.
  const limiter = new DynamicsCompressorNode(ctx, { threshold: -1, knee: 0, ratio: 20, attack: 0.002, release: 0.12 });
  const analyser = new AnalyserNode(ctx, { fftSize: 2048, smoothingTimeConstant: 0.78 });

  master.disconnect();
  master.connect(soundCheck);
  soundCheck.connect(preamp);
  let node: AudioNode = preamp;
  for (const band of bands) {
    node.connect(band);
    node = band;
  }
  node.connect(splitter);
  // Spatial: each channel through an HRTF panner at ±35°, slightly ahead, plus a small room.
  const dry = new GainNode(ctx, { gain: 1 });
  const wet = new GainNode(ctx, { gain: 0 });
  merger.connect(dry);
  dry.connect(limiter);
  const spread = new ChannelSplitterNode(ctx, { numberOfOutputs: 2 });
  merger.connect(spread);
  const virtualBus = new GainNode(ctx, { gain: 1 });
  for (const [channel, angle] of [
    [0, -35],
    [1, 35],
  ] as const) {
    const rad = (angle * Math.PI) / 180;
    const panner = new PannerNode(ctx, {
      panningModel: 'HRTF',
      distanceModel: 'inverse',
      positionX: Math.sin(rad),
      positionY: 0.05,
      positionZ: -Math.cos(rad),
      refDistance: 1,
    });
    spread.connect(panner, channel);
    panner.connect(virtualBus);
  }
  const room = new ConvolverNode(ctx, { buffer: roomImpulse(ctx), disableNormalization: false });
  const roomLevel = new GainNode(ctx, { gain: 0.16 });
  virtualBus.connect(wet);
  virtualBus.connect(room);
  room.connect(roomLevel);
  roomLevel.connect(wet);
  wet.connect(limiter);
  limiter.connect(analyser);
  analyser.connect(ctx.destination);

  chain = { ctx, soundCheck, preamp, bands, mid, side, dry, wet, limiter, analyser };
  apply(useSound.getState());
}

function apply(s: SoundSettings): void {
  if (!chain) return;
  const now = chain.ctx.currentTime;
  const ramp = (param: AudioParam, value: number) => param.setTargetAtTime(value, now, 0.03);
  chain.bands.forEach((band, i) => ramp(band.gain, s.eqOn ? (s.bands[i] ?? 0) : 0));
  ramp(chain.preamp.gain, s.eqOn ? db(s.preamp) : 1);
  ramp(chain.side.gain, 0.5 * s.width);
  ramp(chain.soundCheck.gain, s.soundCheck ? soundCheckGain() : 1);
  ramp(chain.dry.gain, s.spatial ? 0 : 1);
  // The HRTF pair comes out a little quieter than the dry stereo.
  ramp(chain.wet.gain, s.spatial ? 1.25 : 0);
}

/** A short, soft stereo room: decaying noise, darker as it fades. */
function roomImpulse(ctx: BaseAudioContext): AudioBuffer {
  const seconds = 0.9;
  const length = Math.floor(ctx.sampleRate * seconds);
  const buffer = ctx.createBuffer(2, length, ctx.sampleRate);
  for (let c = 0; c < 2; c++) {
    const data = buffer.getChannelData(c);
    let last = 0;
    for (let i = 0; i < length; i++) {
      const t = i / length;
      const noise = Math.random() * 2 - 1;
      // a one-pole low-pass that closes as the tail decays
      const k = 0.55 + 0.4 * t;
      last = last * k + noise * (1 - k);
      data[i] = last * Math.pow(1 - t, 3.2) * (i < ctx.sampleRate * 0.012 ? 0 : 1);
    }
  }
  return buffer;
}

/**
 * YouTube's loudness_db is how far the song sits above its −14 LUFS-like
 * target; turning it down by that, or up by at most 6 dB, levels songs.
 */
function soundCheckGain(): number {
  if (loudnessDb === null) return 1;
  return db(Math.max(-15, Math.min(6, -loudnessDb)));
}

/** The playing song's loudness, for Sound Check; set on every track change. */
export function setTrackLoudness(value: number | null): void {
  loudnessDb = value;
  apply(useSound.getState());
}

/** The analyser at the end of the chain, once sound is routed through it. */
export function getAnalyser(): AnalyserNode | null {
  return chain?.analyser ?? null;
}

useSound.subscribe((s) => apply(s));
