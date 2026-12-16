import { describe, expect, it } from 'vitest';
import { assembleFlacFromCmaf } from './manifestFile';

function u32be(n: number): Uint8Array {
  const b = new Uint8Array(4);
  new DataView(b.buffer).setUint32(0, n, false);
  return b;
}

function box(type: string, ...parts: Uint8Array[]): Uint8Array {
  const payloadLen = parts.reduce((sum, p) => sum + p.byteLength, 0);
  const out = new Uint8Array(8 + payloadLen);
  out.set(u32be(out.byteLength), 0);
  for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i);
  let at = 8;
  for (const p of parts) {
    out.set(p, at);
    at += p.byteLength;
  }
  return out;
}

function fullBox(type: string, version: number, flags: number, payload: Uint8Array): Uint8Array {
  const header = new Uint8Array(4);
  header[0] = version & 0xff;
  header[1] = (flags >>> 16) & 0xff;
  header[2] = (flags >>> 8) & 0xff;
  header[3] = flags & 0xff;
  return box(type, header, payload);
}

function makeCmafInit(): Uint8Array {
  const tkhdPayload = new Uint8Array(80);
  new DataView(tkhdPayload.buffer).setUint32(8, 1, false);
  const tkhd = fullBox('tkhd', 0, 1, tkhdPayload);

  const mdhdPayload = new Uint8Array(20);
  new DataView(mdhdPayload.buffer).setUint32(8, 44100, false);
  const mdhd = fullBox('mdhd', 0, 0, mdhdPayload);

  const streamInfo = new Uint8Array(34);
  streamInfo[10] = (44100 >> 12) & 0xff;
  streamInfo[11] = (44100 >> 4) & 0xff;
  streamInfo[12] = ((44100 & 0x0f) << 4) | (1 << 1);
  streamInfo[13] = 0xf0;
  const dflaPayload = new Uint8Array(4 + 34);
  dflaPayload[0] = 0x80;
  dflaPayload[3] = 34;
  dflaPayload.set(streamInfo, 4);
  const dfla = fullBox('dfLa', 0, 0, dflaPayload);

  const fLaC = box('fLaC', new Uint8Array(28), dfla);
  const stsd = box('stsd', new Uint8Array(8), fLaC);
  const stbl = box('stbl', stsd);
  const minf = box('minf', stbl);
  const mdia = box('mdia', mdhd, minf);
  const trak = box('trak', tkhd, mdia);
  const mvex = box('mvex', fullBox('trex', 0, 0, new Uint8Array(20)));
  return box('moov', trak, mvex);
}

function makeFragment(sampleSizes: number[], sampleDuration: number, startTag: number): Uint8Array {
  const tfhd = fullBox('tfhd', 0, 0, u32be(1));
  const trunPayload = new Uint8Array(8 + sampleSizes.length * 8);
  const tv = new DataView(trunPayload.buffer);
  tv.setUint32(0, sampleSizes.length, false);
  // Placeholder dataOffset overwritten once moof size is known.
  const totalData = sampleSizes.reduce((s, n) => s + n, 0);
  const frames = new Uint8Array(totalData);
  let fAt = 0;
  for (let i = 0; i < sampleSizes.length; i++) {
    tv.setUint32(8 + i * 8, sampleDuration, false);
    tv.setUint32(8 + i * 8 + 4, sampleSizes[i]!, false);
    frames[fAt] = 0xff;
    frames[fAt + 1] = (startTag + i) & 0xff;
    fAt += sampleSizes[i]!;
  }
  const trun = fullBox('trun', 0, 0x000301, trunPayload);
  const traf = box('traf', tfhd, trun);
  const moof = box('moof', traf);
  // dataOffset relative to moof start = moof.byteLength + 8 (mdat header).
  new DataView(moof.buffer, moof.byteLength - trun.byteLength + 16, 4).setInt32(0, moof.byteLength + 8, false);
  const mdat = box('mdat', frames);
  const seg = new Uint8Array(moof.byteLength + mdat.byteLength);
  seg.set(moof, 0);
  seg.set(mdat, moof.byteLength);
  return seg;
}

describe('assembleFlacFromCmaf', () => {
  it('writes a sorted SEEKTABLE pointing to exact frame byte offsets across VBR fragments', () => {
    const init = makeCmafInit();
    // 30 frames * 4096 samples = ~2.79s at 44100 Hz, varying sizes.
    const sizes = Array.from({ length: 30 }, (_, i) => (i < 15 ? 48 : 320));
    const seg1 = makeFragment(sizes.slice(0, 15), 4096, 0);
    const seg2 = makeFragment(sizes.slice(15), 4096, 15);

    const flac = assembleFlacFromCmaf(init, [seg1, seg2]);
    expect(String.fromCharCode(...flac.subarray(0, 4))).toBe('fLaC');

    // Block 0: STREAMINFO (not last), Block 1: SEEKTABLE (last).
    expect(flac[4]! & 0x80).toBe(0);
    expect(flac[4]! & 0x7f).toBe(0);
    const siLen = (flac[5]! << 16) | (flac[6]! << 8) | flac[7]!;
    expect(siLen).toBe(34);

    const stHdrAt = 8 + siLen;
    expect(flac[stHdrAt]! & 0x80).toBe(0x80);
    expect(flac[stHdrAt]! & 0x7f).toBe(3);
    const stLen = (flac[stHdrAt + 1]! << 16) | (flac[stHdrAt + 2]! << 8) | flac[stHdrAt + 3]!;
    expect(stLen % 18).toBe(0);
    expect(stLen / 18).toBeGreaterThanOrEqual(5);

    const audioStart = stHdrAt + 4 + stLen;
    const view = new DataView(flac.buffer, flac.byteOffset);
    let prevSample = -1;
    for (let p = stHdrAt + 4; p < audioStart; p += 18) {
      const sampleNum = view.getUint32(p, false) * 0x1_0000_0000 + view.getUint32(p + 4, false);
      const offset = view.getUint32(p + 8, false) * 0x1_0000_0000 + view.getUint32(p + 12, false);
      const samples = view.getUint16(p + 16, false);
      expect(sampleNum).toBeGreaterThan(prevSample);
      expect(samples).toBe(4096);
      const frameIdx = Math.round(sampleNum / 4096);
      expect(flac[audioStart + offset]).toBe(0xff);
      expect(flac[audioStart + offset + 1]).toBe(frameIdx & 0xff);
      prevSample = sampleNum;
    }
  });
});
