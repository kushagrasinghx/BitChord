export type SpectralStatus = 'unknown' | 'full-bandwidth' | 'upsampled';

/**
 * Analyzes an FFT magnitude buffer (0-255 per bin from AnalyserNode.getByteFrequencyData)
 * to detect a hard brick-wall roll-off above ~16.5 kHz typical of lossy-to-FLAC upsamples.
 */
export function analyzeSpectrumRolloff(
  bins: Uint8Array,
  sampleRateHz: number,
): 'quiet' | 'full-bandwidth' | 'upsampled' {
  if (!Number.isFinite(sampleRateHz) || sampleRateHz < 40_000 || bins.length < 32) {
    return 'quiet';
  }
  const nyquist = sampleRateHz / 2;
  const binHz = nyquist / bins.length;

  let midSum = 0;
  let midCount = 0;
  let highSum = 0;
  let highCount = 0;

  for (let i = 0; i < bins.length; i++) {
    const freq = (i + 0.5) * binHz;
    if (freq >= 6_000 && freq <= 12_000) {
      midSum += bins[i]!;
      midCount++;
    } else if (freq >= 16_500 && freq <= 20_000) {
      highSum += bins[i]!;
      highCount++;
    }
  }

  if (midCount === 0 || highCount === 0) return 'quiet';
  const midAvg = midSum / midCount;
  const highAvg = highSum / highCount;

  if (midAvg < 38) return 'quiet';
  if (highAvg <= 6) return 'upsampled';
  return 'full-bandwidth';
}

export function computeRmsDbfs(samples: Float32Array): number {
  if (samples.length === 0) return -120;
  let sumSq = 0;
  for (let i = 0; i < samples.length; i++) {
    const s = samples[i]!;
    sumSq += s * s;
  }
  const rms = Math.sqrt(sumSq / samples.length);
  if (rms <= 1e-6) return -120;
  return Math.max(-120, 20 * Math.log10(rms));
}

export function isDeadAirSamples(samples: Float32Array, thresholdDbfs = -85): boolean {
  return computeRmsDbfs(samples) < thresholdDbfs;
}

export class StreamQualityMonitor {
  private claimedLossless = false;
  private spectralStatus: SpectralStatus = 'unknown';
  private upsampledHits = 0;
  private fullHits = 0;
  private deadAirCount = 0;
  private freqBuf: Uint8Array<ArrayBuffer> | null = null;
  private timeBuf: Float32Array<ArrayBuffer> | null = null;

  reset(claimedLossless: boolean): void {
    this.claimedLossless = claimedLossless;
    this.spectralStatus = 'unknown';
    this.upsampledHits = 0;
    this.fullHits = 0;
    this.deadAirCount = 0;
  }

  status(): SpectralStatus {
    return this.spectralStatus;
  }

  sample(
    analyser: AnalyserNode,
    sampleRateHz: number,
    isPlaying: boolean,
  ): { spectralStatus: SpectralStatus; deadAirDetected: boolean } {
    if (!isPlaying) {
      this.deadAirCount = 0;
      return { spectralStatus: this.spectralStatus, deadAirDetected: false };
    }

    const freqLen = analyser.frequencyBinCount;
    const fftLen = analyser.fftSize;
    if (!this.freqBuf || this.freqBuf.length !== freqLen) {
      this.freqBuf = new Uint8Array(new ArrayBuffer(freqLen));
    }
    if (!this.timeBuf || this.timeBuf.length !== fftLen) {
      this.timeBuf = new Float32Array(new ArrayBuffer(fftLen * 4));
    }

    analyser.getFloatTimeDomainData(this.timeBuf);
    let deadAirDetected = false;
    if (isDeadAirSamples(this.timeBuf)) {
      this.deadAirCount++;
      if (this.deadAirCount >= 4) deadAirDetected = true;
    } else {
      this.deadAirCount = 0;
    }

    if (this.claimedLossless && this.spectralStatus === 'unknown' && !deadAirDetected) {
      analyser.getByteFrequencyData(this.freqBuf);
      const verdict = analyzeSpectrumRolloff(this.freqBuf, sampleRateHz);
      if (verdict === 'upsampled') {
        this.upsampledHits++;
        if (this.upsampledHits >= 6 && this.fullHits <= 1) {
          this.spectralStatus = 'upsampled';
        }
      } else if (verdict === 'full-bandwidth') {
        this.fullHits++;
        if (this.fullHits >= 3) {
          this.spectralStatus = 'full-bandwidth';
        }
      }
    }

    return { spectralStatus: this.spectralStatus, deadAirDetected };
  }
}

export interface FlacStreamInfo {
  valid: boolean;
  sampleRateHz: number;
  channels: number;
  bitsPerSample: number;
  totalSamples: number;
}

/**
 * Parses a FLAC file's `fLaC` magic and mandatory 34-byte STREAMINFO block
 * to verify claimed bit depth, sample rate, and channel layout without external decoders.
 */
export function inspectFlacStreamInfo(bytes: Uint8Array): FlacStreamInfo | null {
  if (bytes.byteLength < 42) return null;
  if (bytes[0] !== 0x66 || bytes[1] !== 0x4c || bytes[2] !== 0x61 || bytes[3] !== 0x43) {
    return null;
  }
  const blockType = bytes[4]! & 0x7f;
  const blockLen = (bytes[5]! << 16) | (bytes[6]! << 8) | bytes[7]!;
  if (blockType !== 0 || blockLen < 34) return null;

  const s = 8; // Start of STREAMINFO payload.
  const sampleRateHz = (bytes[s + 10]! << 12) | (bytes[s + 11]! << 4) | (bytes[s + 12]! >> 4);
  const channels = ((bytes[s + 12]! >> 1) & 0x07) + 1;
  const bitsPerSample = (((bytes[s + 12]! & 0x01) << 4) | (bytes[s + 13]! >> 4)) + 1;
  const highSamples = bytes[s + 13]! & 0x0f;
  const lowSamples =
    ((bytes[s + 14]! << 24) >>> 0) + (bytes[s + 15]! << 16) + (bytes[s + 16]! << 8) + bytes[s + 17]!;
  const totalSamples = highSamples * 4294967296 + lowSamples;

  if (sampleRateHz <= 0 || bitsPerSample < 4 || bitsPerSample > 32) {
    return { valid: false, sampleRateHz, channels, bitsPerSample, totalSamples };
  }
  return { valid: true, sampleRateHz, channels, bitsPerSample, totalSamples };
}
