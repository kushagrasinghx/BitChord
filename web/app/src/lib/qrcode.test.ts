import { describe, expect, it } from 'vitest';
import { encodeQrCode, qrMatrixToSvgPath, type QrMatrix } from './qrcode';

// Independent ISO/IEC 18004 verifier: extracts format/version info, unmasks modules,
// reads zigzag codewords, verifies Reed-Solomon syndromes == 0 in GF(256) for every
// block, and decodes the Byte-mode UTF-8 payload back to a string.

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255]!;
})();

function gfMul(a: number, b: number): number {
  return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a]! + GF_LOG[b]!]!;
}

const LEVEL_M_BLOCKS: Record<
  number,
  { ecPerBlock: number; g1Blocks: number; g1Data: number; g2Blocks: number; g2Data: number; alignment: number[] }
> = {
  1: { ecPerBlock: 10, g1Blocks: 1, g1Data: 16, g2Blocks: 0, g2Data: 0, alignment: [] },
  2: { ecPerBlock: 16, g1Blocks: 1, g1Data: 28, g2Blocks: 0, g2Data: 0, alignment: [6, 18] },
  3: { ecPerBlock: 26, g1Blocks: 1, g1Data: 44, g2Blocks: 0, g2Data: 0, alignment: [6, 22] },
  4: { ecPerBlock: 18, g1Blocks: 2, g1Data: 32, g2Blocks: 0, g2Data: 0, alignment: [6, 26] },
  5: { ecPerBlock: 24, g1Blocks: 2, g1Data: 43, g2Blocks: 0, g2Data: 0, alignment: [6, 30] },
  6: { ecPerBlock: 16, g1Blocks: 4, g1Data: 27, g2Blocks: 0, g2Data: 0, alignment: [6, 34] },
  7: { ecPerBlock: 18, g1Blocks: 4, g1Data: 31, g2Blocks: 0, g2Data: 0, alignment: [6, 22, 38] },
  8: { ecPerBlock: 22, g1Blocks: 2, g1Data: 38, g2Blocks: 2, g2Data: 39, alignment: [6, 24, 42] },
  9: { ecPerBlock: 22, g1Blocks: 3, g1Data: 36, g2Blocks: 2, g2Data: 37, alignment: [6, 26, 46] },
  10: { ecPerBlock: 26, g1Blocks: 4, g1Data: 43, g2Blocks: 1, g2Data: 44, alignment: [6, 28, 50] },
};

function maskBit(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0:
      return (r + c) % 2 === 0;
    case 1:
      return r % 2 === 0;
    case 2:
      return c % 3 === 0;
    case 3:
      return (r + c) % 3 === 0;
    case 4:
      return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5:
      return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6:
      return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    case 7:
      return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    default:
      throw new Error(`Invalid mask ${mask}`);
  }
}

function decodeAndVerifyQr(qr: QrMatrix): string {
  const { version, size, modules } = qr;
  expect(size).toBe(version * 4 + 17);
  const at = (r: number, c: number) => modules[r * size + c]!;

  // 1. Fixed dark module at (size - 8, 8)
  expect(at(size - 8, 8)).toBe(true);

  // 2. Read both format copies and verify BCH + equality + EC Level M (00)
  const tlCoords: [number, number][] = [
    [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8],
    [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8],
  ];
  let fmt1 = 0;
  for (const [r, c] of tlCoords) fmt1 = (fmt1 << 1) | (at(r, c) ? 1 : 0);
  let fmt2 = 0;
  for (let i = 0; i < 7; i++) fmt2 = (fmt2 << 1) | (at(size - 1 - i, 8) ? 1 : 0);
  for (let i = 0; i < 8; i++) fmt2 = (fmt2 << 1) | (at(8, size - 8 + i) ? 1 : 0);
  expect(fmt1).toBe(fmt2);

  const unmaskedFmt = fmt1 ^ 0x5412;
  // Verify BCH remainder == 0
  let fmtRem = unmaskedFmt;
  for (let i = 14; i >= 10; i--) {
    if ((fmtRem >>> i) & 1) fmtRem ^= 0x537 << (i - 10);
  }
  expect(fmtRem).toBe(0);

  const ecIndicator = (unmaskedFmt >>> 13) & 0b11;
  expect(ecIndicator).toBe(0b00); // Level M
  const mask = (unmaskedFmt >>> 10) & 0b111;

  // 3. Verify version info blocks for V >= 7
  if (version >= 7) {
    let v1 = 0;
    let v2 = 0;
    for (let i = 17; i >= 0; i--) {
      const r = Math.floor(i / 3);
      const c = size - 11 + (i % 3);
      v1 = (v1 << 1) | (at(r, c) ? 1 : 0);
      v2 = (v2 << 1) | (at(c, r) ? 1 : 0);
    }
    expect(v1).toBe(v2);
    expect(v1 >>> 12).toBe(version);
    let vRem = v1;
    for (let i = 17; i >= 12; i--) {
      if ((vRem >>> i) & 1) vRem ^= 0x1f25 << (i - 12);
    }
    expect(vRem).toBe(0);
  }

  // 4. Mark function modules to read only data/EC bits
  const info = LEVEL_M_BLOCKS[version]!;
  const isFunc = new Array<boolean>(size * size).fill(false);
  const markFunc = (r: number, c: number) => {
    if (r >= 0 && c >= 0 && r < size && c < size) isFunc[r * size + c] = true;
  };
  for (const [top, left] of [[0, 0], [0, size - 7], [size - 7, 0]] as const) {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) markFunc(top + dr, left + dc);
    }
  }
  for (let i = 0; i < size; i++) {
    markFunc(6, i);
    markFunc(i, 6);
  }
  for (const r of info.alignment) {
    for (const c of info.alignment) {
      if ((r <= 8 && c <= 8) || (r <= 8 && c >= size - 9) || (r >= size - 9 && c <= 8)) continue;
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) markFunc(r + dr, c + dc);
      }
    }
  }
  for (let i = 0; i <= 8; i++) {
    markFunc(8, i);
    markFunc(i, 8);
  }
  for (let i = 0; i < 8; i++) {
    markFunc(8, size - 1 - i);
    markFunc(size - 1 - i, 8);
  }
  if (version >= 7) {
    for (let r = 0; r < 6; r++) {
      for (let c = size - 11; c < size - 8; c++) {
        markFunc(r, c);
        markFunc(c, r);
      }
    }
  }

  // 5. Read bits in zigzag order and unmask
  const bits: number[] = [];
  let upward = true;
  for (let rightCol = size - 1; rightCol >= 1; rightCol -= 2) {
    if (rightCol === 6) rightCol = 5;
    for (let step = 0; step < size; step++) {
      const row = upward ? size - 1 - step : step;
      for (let dc = 0; dc < 2; dc++) {
        const col = rightCol - dc;
        if (isFunc[row * size + col]) continue;
        const raw = at(row, col);
        bits.push(maskBit(mask, row, col) ? (raw ? 0 : 1) : raw ? 1 : 0);
      }
    }
    upward = !upward;
  }

  const totalCodewords =
    info.g1Blocks * (info.g1Data + info.ecPerBlock) + info.g2Blocks * (info.g2Data + info.ecPerBlock);
  expect(Math.floor(bits.length / 8)).toBe(totalCodewords);
  const codewords = new Uint8Array(totalCodewords);
  for (let i = 0; i < totalCodewords; i++) {
    let b = 0;
    for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j]!;
    codewords[i] = b;
  }

  // 6. De-interleave data + EC blocks and check every Reed-Solomon syndrome == 0
  const totalBlocks = info.g1Blocks + info.g2Blocks;
  const dataLens = [
    ...Array<number>(info.g1Blocks).fill(info.g1Data),
    ...Array<number>(info.g2Blocks).fill(info.g2Data),
  ];
  const dataBlocks = dataLens.map((len) => new Uint8Array(len));
  const ecBlocks = Array.from({ length: totalBlocks }, () => new Uint8Array(info.ecPerBlock));

  let idx = 0;
  const maxDataLen = Math.max(...dataLens);
  for (let col = 0; col < maxDataLen; col++) {
    for (let b = 0; b < totalBlocks; b++) {
      if (col < dataBlocks[b]!.length) dataBlocks[b]![col] = codewords[idx++]!;
    }
  }
  for (let col = 0; col < info.ecPerBlock; col++) {
    for (let b = 0; b < totalBlocks; b++) {
      ecBlocks[b]![col] = codewords[idx++]!;
    }
  }

  // Check polynomial evaluation at roots alpha^0 .. alpha^(ecPerBlock-1) == 0
  for (let b = 0; b < totalBlocks; b++) {
    const full = new Uint8Array(dataBlocks[b]!.length + info.ecPerBlock);
    full.set(dataBlocks[b]!, 0);
    full.set(ecBlocks[b]!, dataBlocks[b]!.length);
    for (let root = 0; root < info.ecPerBlock; root++) {
      const alpha = GF_EXP[root]!;
      let acc = 0;
      for (let i = 0; i < full.length; i++) {
        acc = gfMul(acc, alpha) ^ full[i]!;
      }
      expect(acc).toBe(0);
    }
  }

  // 7. Reassemble data bitstream and decode Byte mode payload
  const dataBytes = new Uint8Array(dataLens.reduce((a, b) => a + b, 0));
  let pos = 0;
  for (const blk of dataBlocks) {
    dataBytes.set(blk, pos);
    pos += blk.length;
  }
  let bitPos = 0;
  const readBits = (n: number) => {
    let v = 0;
    for (let i = 0; i < n; i++) {
      const b = (dataBytes[bitPos >>> 3]! >>> (7 - (bitPos & 7))) & 1;
      v = (v << 1) | b;
      bitPos++;
    }
    return v;
  };
  expect(readBits(4)).toBe(0b0100); // Byte mode
  const len = readBits(version <= 9 ? 8 : 16);
  const payload = new Uint8Array(len);
  for (let i = 0; i < len; i++) payload[i] = readBits(8);
  return new TextDecoder().decode(payload);
}

describe('encodeQrCode', () => {
  it('round-trips short, medium, and realistic Version 7-10 pairing URIs with valid RS syndromes', () => {
    const samples = [
      'HELLO',
      'https://bitchord.in',
      'bitchord-connect://pair?host=192.168.1.42&port=17420&pin=482910&id=550e8400-e29b-41d4-a716-446655440000&name=BitChord%20Desktop',
      'bitchord-connect://pair?host=100.64.12.99&port=17420&pin=123456&id=550e8400-e29b-41d4-a716-446655440000&name=Studio%20PC%20%E2%99%AB%20Extra%20Long%20Hostname%20Test',
      'x'.repeat(213), // exact Version 10 max byte capacity
    ];

    for (const sample of samples) {
      const matrix = encodeQrCode(sample);
      expect(matrix).not.toBeNull();
      expect(decodeAndVerifyQr(matrix!)).toBe(sample);
    }

    // Check Version 7+ (multi-block + version info) and Version 10 (16-bit byte count)
    expect(encodeQrCode(samples[2]!)!.version).toBeGreaterThanOrEqual(7);
    expect(encodeQrCode(samples[4]!)!.version).toBe(10);
    // Overflow past Version 10 returns null cleanly
    expect(encodeQrCode('x'.repeat(214))).toBeNull();
  });

  it('builds a non-empty compact SVG path with quiet-zone offsets', () => {
    const matrix = encodeQrCode('bitchord-connect://pair?host=192.168.1.5&port=17420&pin=1234');
    expect(matrix).not.toBeNull();
    const path = qrMatrixToSvgPath(matrix!, 4);
    expect(path.startsWith('M4,4h7v1h-7z')).toBe(true); // top-left finder bar
  });
});
