export const EQ_BAND_FREQUENCIES = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000] as const;

export type EqBands = readonly [number, number, number, number, number, number, number, number, number, number];

export type EqPresetId =
  | 'flat'
  | 'airpods-max'
  | 'airpods-pro-2'
  | 'sony-xm5'
  | 'hd600'
  | 'bass-boost'
  | 'vocal-clarity'
  | 'custom';

export interface EqPreset {
  id: EqPresetId;
  label: string;
  description: string;
  bands: EqBands;
}

export const ZERO_EQ_BANDS: EqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];

export const EQ_PRESETS: readonly EqPreset[] = [
  {
    id: 'flat',
    label: 'Flat (Reference)',
    description: 'Uncolored studio response',
    bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  },
  {
    id: 'airpods-max',
    label: 'AirPods Max (AutoEQ)',
    description: 'Harman target: lifts upper-mid presence & air',
    bands: [-0.5, 0.5, 0.5, -1.0, 0.5, 1.5, 2.5, 1.5, 0.5, 1.5],
  },
  {
    id: 'airpods-pro-2',
    label: 'AirPods Pro 2 (AutoEQ)',
    description: 'Harman target: tightens sub-bass & vocal clarity',
    bands: [1.0, 0.5, -1.0, -1.5, 0.5, 1.5, 2.0, 1.0, 0.5, 1.5],
  },
  {
    id: 'sony-xm5',
    label: 'Sony WH-1000XM5 (AutoEQ)',
    description: 'Harman target: tames mid-bass bloat & opens treble',
    bands: [-1.0, -2.5, -3.5, -1.5, 1.0, 2.0, 3.0, 2.5, 1.5, 1.0],
  },
  {
    id: 'hd600',
    label: 'Sennheiser HD 600 (AutoEQ)',
    description: 'Harman target: restores deep sub-bass extension',
    bands: [4.5, 3.5, 1.5, -0.5, -0.5, 0, -0.5, 0.5, 1.0, 1.5],
  },
  {
    id: 'bass-boost',
    label: 'Deep Bass',
    description: 'Clean sub-bass & punch without muddying vocals',
    bands: [4.5, 4.0, 2.5, 0.5, -0.5, 0, 0.5, 1.0, 1.0, 0.5],
  },
  {
    id: 'vocal-clarity',
    label: 'Vocal Clarity',
    description: 'Brings lead vocals & acoustic detail forward',
    bands: [-1.5, -1.0, -1.0, -0.5, 1.5, 2.5, 3.0, 2.0, 1.0, 0.5],
  },
];

export interface DspSettings {
  eqEnabled: boolean;
  eqPreset: EqPresetId;
  eqBands: number[];
  crossfeed: boolean;
  spatialStage: boolean;
  nightMode: boolean;
  /** 0 (off) to 1 (full mid-side vocal cancellation). */
  vocalReduction: number;
  /** True when Bit-Perfect Direct Mode forces a pure unity bypass of all DSP stages. */
  bitPerfect?: boolean;
}

export const DEFAULT_DSP_SETTINGS: DspSettings = {
  eqEnabled: false,
  eqPreset: 'flat',
  eqBands: [...ZERO_EQ_BANDS],
  crossfeed: false,
  spatialStage: false,
  nightMode: false,
  vocalReduction: 0,
  bitPerfect: false,
};

export function clampEqGainDb(db: number): number {
  if (!Number.isFinite(db)) return 0;
  return Math.max(-12, Math.min(12, Math.round(db * 2) / 2));
}

export function normalizeEqBands(bands: readonly number[] | undefined | null): number[] {
  return EQ_BAND_FREQUENCIES.map((_, i) => clampEqGainDb(bands?.[i] ?? 0));
}

export function presetBandsFor(preset: EqPresetId): number[] {
  const found = EQ_PRESETS.find((p) => p.id === preset);
  return found ? [...found.bands] : [...ZERO_EQ_BANDS];
}

export function isDspActive(settings: DspSettings): boolean {
  if (settings.bitPerfect) return false;
  return (
    settings.eqEnabled ||
    settings.crossfeed ||
    settings.spatialStage ||
    settings.nightMode ||
    settings.vocalReduction > 0.01
  );
}

export function isDspBypassed(settings: DspSettings): boolean {
  return Boolean(settings.bitPerfect) || !isDspActive(settings);
}

export interface DspChain {
  input: GainNode;
  output: GainNode;
  analyser: AnalyserNode;
  isBypassed: () => boolean;
  apply: (settings: DspSettings) => void;
  dispose: () => void;
}

function createRoomImpulse(ctx: AudioContext): AudioBuffer {
  const durationSec = 0.085;
  const length = Math.max(1, Math.floor(ctx.sampleRate * durationSec));
  const buffer = ctx.createBuffer(2, length, ctx.sampleRate);
  for (let ch = 0; ch < 2; ch += 1) {
    const data = buffer.getChannelData(ch);
    data[0] = 0.72;
    const tapOffsets = ch === 0 ? [0.009, 0.017, 0.029, 0.044, 0.063] : [0.011, 0.021, 0.033, 0.049, 0.068];
    for (let i = 0; i < tapOffsets.length; i += 1) {
      const idx = Math.floor(tapOffsets[i]! * ctx.sampleRate);
      if (idx > 0 && idx < length) {
        data[idx] = (i % 2 === 0 ? 1 : -1) * 0.24 * Math.exp(-i * 0.45);
      }
    }
  }
  return buffer;
}

/**
 * Real-time WebAudio audiophile DSP chain:
 * Input -> 10-Band Parametric EQ -> Night Mode Compressor -> Headphone Crossfeed -> Vocal Remover (Mid-Side) -> Spatial Stage -> Analyser -> Output.
 */
export function createDspChain(ctx: AudioContext, destination: AudioNode): DspChain {
  const input = new GainNode(ctx, { gain: 1 });
  const output = new GainNode(ctx, { gain: 1 });
  const analyser = ctx.createAnalyser();
  analyser.fftSize = 256;
  analyser.smoothingTimeConstant = 0.82;

  // 1. 10-Band Parametric EQ
  const eqFilters = EQ_BAND_FREQUENCIES.map((freq, idx) => {
    const filter = ctx.createBiquadFilter();
    filter.type = idx === 0 ? 'lowshelf' : idx === EQ_BAND_FREQUENCIES.length - 1 ? 'highshelf' : 'peaking';
    filter.frequency.value = freq;
    filter.Q.value = 1.2;
    filter.gain.value = 0;
    return filter;
  });

  // 2. Night Mode Dynamic Range Compressor (bypassed via dry/wet or gentle ratio)
  const compressor = ctx.createDynamicsCompressor();
  compressor.threshold.value = -24;
  compressor.knee.value = 18;
  compressor.ratio.value = 4;
  compressor.attack.value = 0.008;
  compressor.release.value = 0.22;
  const compMakeup = new GainNode(ctx, { gain: 1.28 });
  const compWet = new GainNode(ctx, { gain: 0 });
  const compDry = new GainNode(ctx, { gain: 1 });
  const compSum = new GainNode(ctx, { gain: 1 });

  // 3. Headphone Crossfeed (subtle 0.3ms delayed low-passed opposite channel bleed)
  const cfSplitter = ctx.createChannelSplitter(2);
  const cfMerger = ctx.createChannelMerger(2);
  const cfLowL = ctx.createBiquadFilter();
  cfLowL.type = 'lowpass';
  cfLowL.frequency.value = 700;
  const cfLowR = ctx.createBiquadFilter();
  cfLowR.type = 'lowpass';
  cfLowR.frequency.value = 700;
  const cfDelayL = ctx.createDelay(0.01);
  cfDelayL.delayTime.value = 0.0003;
  const cfDelayR = ctx.createDelay(0.01);
  cfDelayR.delayTime.value = 0.0003;
  const cfDirectGain = new GainNode(ctx, { gain: 1 });
  const cfCrossGain = new GainNode(ctx, { gain: 0 });
  const cfSum = new GainNode(ctx, { gain: 1 });

  // 4. Real-Time Vocal Remover (Mid-Side L-R in vocal band 280Hz-3.8kHz, preserving sub-bass)
  const vrDry = new GainNode(ctx, { gain: 1 });
  const vrWet = new GainNode(ctx, { gain: 0 });
  const vrSplitter = ctx.createChannelSplitter(2);
  const vrInvR = new GainNode(ctx, { gain: -1 });
  const vrInvL = new GainNode(ctx, { gain: -1 });
  const vrMidHighpass = ctx.createBiquadFilter();
  vrMidHighpass.type = 'highpass';
  vrMidHighpass.frequency.value = 260;
  const vrSideDiffL = new GainNode(ctx, { gain: 0.72 });
  const vrSideDiffR = new GainNode(ctx, { gain: 0.72 });
  const vrBassLowpass = ctx.createBiquadFilter();
  vrBassLowpass.type = 'lowpass';
  vrBassLowpass.frequency.value = 240;
  const vrBassGain = new GainNode(ctx, { gain: 0.5 });
  const vrMerger = ctx.createChannelMerger(2);
  const vrSum = new GainNode(ctx, { gain: 1 });

  // 5. Spatial Stage (Binaural early-reflection virtualizer)
  const spConvolver = ctx.createConvolver();
  spConvolver.normalize = true;
  spConvolver.buffer = createRoomImpulse(ctx);
  const spDry = new GainNode(ctx, { gain: 1 });
  const spWet = new GainNode(ctx, { gain: 0 });
  const spSum = new GainNode(ctx, { gain: 1 });

  // True hardware-style unity bypass path vs. 5-stage FX path
  let bypassed = true;
  const bypassGain = new GainNode(ctx, { gain: 1 });
  const fxInputGain = new GainNode(ctx, { gain: 0 });

  // Wire Input -> bypassGain -> Analyser (pure unity path)
  input.connect(bypassGain);
  bypassGain.connect(analyser);

  // Wire Input -> fxInputGain -> EQ chain -> compSum
  input.connect(fxInputGain);
  let prev: AudioNode = fxInputGain;
  for (const filter of eqFilters) {
    prev.connect(filter);
    prev = filter;
  }
  prev.connect(compDry);
  prev.connect(compressor);
  compressor.connect(compMakeup);
  compMakeup.connect(compWet);
  compDry.connect(compSum);
  compWet.connect(compSum);

  // Wire compSum -> Crossfeed -> cfSum
  compSum.connect(cfSplitter);
  cfSplitter.connect(cfDirectGain, 0); // L direct
  cfDirectGain.connect(cfMerger, 0, 0);
  // Wait: we want separate L & R direct gains, so let's route direct L->L and R->R via two gains or direct unity when crossfeed off
  const cfDirectR = new GainNode(ctx, { gain: 1 });
  cfSplitter.connect(cfDirectR, 1);
  cfDirectR.connect(cfMerger, 0, 1);
  // Crossfeed L -> R and R -> L
  cfSplitter.connect(cfLowL, 0);
  cfLowL.connect(cfDelayL);
  cfDelayL.connect(cfCrossGain);
  cfCrossGain.connect(cfMerger, 0, 1);

  const cfCrossGainR = new GainNode(ctx, { gain: 0 });
  cfSplitter.connect(cfLowR, 1);
  cfLowR.connect(cfDelayR);
  cfDelayR.connect(cfCrossGainR);
  cfCrossGainR.connect(cfMerger, 0, 0);
  cfMerger.connect(cfSum);

  // Wire cfSum -> Vocal Remover -> vrSum
  cfSum.connect(vrDry);
  vrDry.connect(vrSum);

  cfSum.connect(vrSplitter);
  // L - R -> Side L
  vrSplitter.connect(vrSideDiffL, 0);
  vrSplitter.connect(vrInvR, 1);
  vrInvR.connect(vrSideDiffL);
  // R - L -> Side R
  vrSplitter.connect(vrSideDiffR, 1);
  vrSplitter.connect(vrInvL, 0);
  vrInvL.connect(vrSideDiffR);
  // Preserve mono sub-bass (<240Hz) so kick & bassline stay intact
  cfSum.connect(vrBassLowpass);
  vrBassLowpass.connect(vrBassGain);

  vrSideDiffL.connect(vrMidHighpass);
  vrMidHighpass.connect(vrMerger, 0, 0);
  vrSideDiffR.connect(vrMerger, 0, 1);
  vrBassGain.connect(vrMerger, 0, 0);
  vrBassGain.connect(vrMerger, 0, 1);
  vrMerger.connect(vrWet);
  vrWet.connect(vrSum);

  // Wire vrSum -> Spatial Stage -> Analyser -> Output
  vrSum.connect(spDry);
  vrSum.connect(spConvolver);
  spConvolver.connect(spWet);
  spDry.connect(spSum);
  spWet.connect(spSum);

  spSum.connect(analyser);
  analyser.connect(output);
  output.connect(destination);

  const apply = (settings: DspSettings) => {
    const now = ctx.currentTime;
    bypassed = isDspBypassed(settings);
    bypassGain.gain.setTargetAtTime(bypassed ? 1 : 0, now, 0.015);
    fxInputGain.gain.setTargetAtTime(bypassed ? 0 : 1, now, 0.015);

    const bands = normalizeEqBands(settings.eqBands);
    eqFilters.forEach((filter, i) => {
      const targetGain = !bypassed && settings.eqEnabled ? (bands[i] ?? 0) : 0;
      filter.gain.setTargetAtTime(targetGain, now, 0.02);
    });

    const night = !bypassed && settings.nightMode ? 1 : 0;
    compWet.gain.setTargetAtTime(night, now, 0.03);
    compDry.gain.setTargetAtTime(1 - night, now, 0.03);

    const cross = !bypassed && settings.crossfeed ? 0.24 : 0;
    const direct = !bypassed && settings.crossfeed ? 0.86 : 1;
    cfDirectGain.gain.setTargetAtTime(direct, now, 0.025);
    cfDirectR.gain.setTargetAtTime(direct, now, 0.025);
    cfCrossGain.gain.setTargetAtTime(cross, now, 0.025);
    cfCrossGainR.gain.setTargetAtTime(cross, now, 0.025);

    const vr = bypassed ? 0 : Math.max(0, Math.min(1, settings.vocalReduction));
    vrWet.gain.setTargetAtTime(vr, now, 0.025);
    vrDry.gain.setTargetAtTime(1 - vr, now, 0.025);

    const spatial = !bypassed && settings.spatialStage ? 0.42 : 0;
    spWet.gain.setTargetAtTime(spatial, now, 0.03);
    spDry.gain.setTargetAtTime(!bypassed && settings.spatialStage ? 0.68 : 1, now, 0.03);
  };

  const dispose = () => {
    try {
      input.disconnect();
      output.disconnect();
      analyser.disconnect();
    } catch {
      // Ignore already-disconnected nodes.
    }
  };

  return { input, output, analyser, isBypassed: () => bypassed, apply, dispose };
}
