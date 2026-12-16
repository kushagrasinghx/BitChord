import { describe, expect, it } from 'vitest';
import { tagAudioFile } from './mediaTagger';

const decoder = new TextDecoder();
const encoder = new TextEncoder();

function readU32Be(bytes: Uint8Array, at: number): number {
  return ((bytes[at]! << 24) | (bytes[at + 1]! << 16) | (bytes[at + 2]! << 8) | bytes[at + 3]!) >>> 0;
}

function readU32Le(bytes: Uint8Array, at: number): number {
  return (bytes[at]! | (bytes[at + 1]! << 8) | (bytes[at + 2]! << 16) | (bytes[at + 3]! << 24)) >>> 0;
}

function makeBox(type: string, ...chunks: Uint8Array[]): Uint8Array {
  const size = 8 + chunks.reduce((sum, c) => sum + c.byteLength, 0);
  const out = new Uint8Array(size);
  const view = new DataView(out.buffer);
  view.setUint32(0, size);
  for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i) & 0xff;
  let pos = 8;
  for (const chunk of chunks) {
    out.set(chunk, pos);
    pos += chunk.byteLength;
  }
  return out;
}

function concat(...parts: Uint8Array[]): Uint8Array {
  const total = parts.reduce((sum, p) => sum + p.byteLength, 0);
  const out = new Uint8Array(total);
  let pos = 0;
  for (const part of parts) {
    out.set(part, pos);
    pos += part.byteLength;
  }
  return out;
}

function parseFlacBlocks(bytes: Uint8Array): { blocks: { type: number; last: boolean; payload: Uint8Array }[]; audio: Uint8Array } {
  const blocks: { type: number; last: boolean; payload: Uint8Array }[] = [];
  let pos = 4;
  while (pos + 4 <= bytes.byteLength) {
    const header = bytes[pos]!;
    const last = (header & 0x80) !== 0;
    const type = header & 0x7f;
    const len = (bytes[pos + 1]! << 16) | (bytes[pos + 2]! << 8) | bytes[pos + 3]!;
    const start = pos + 4;
    blocks.push({ type, last, payload: bytes.subarray(start, start + len) });
    pos = start + len;
    if (last) break;
  }
  return { blocks, audio: bytes.subarray(pos) };
}

function parseMp4Children(bytes: Uint8Array, start = 0, end = bytes.byteLength): { type: string; offset: number; size: number; content: number; end: number }[] {
  const out: { type: string; offset: number; size: number; content: number; end: number }[] = [];
  let pos = start;
  while (pos + 8 <= end) {
    const size = readU32Be(bytes, pos);
    const type = String.fromCharCode(bytes[pos + 4]!, bytes[pos + 5]!, bytes[pos + 6]!, bytes[pos + 7]!);
    out.push({ type, offset: pos, size, content: pos + 8, end: pos + size });
    pos += size;
  }
  return out;
}

describe('mediaTagger', () => {
  it('embeds Vorbis comments and front cover art into FLAC without disturbing audio frames', () => {
    const streamInfo = new Uint8Array(34).fill(0x11);
    const oldComment = encoder.encode('OLD');
    const audioFrames = new Uint8Array([0xff, 0xf8, 0x99, 0xaa, 0xbb]);

    const rawFlac = concat(
      encoder.encode('fLaC'),
      new Uint8Array([0x00, 0x00, 0x00, 34]),
      streamInfo,
      new Uint8Array([0x04, 0x00, 0x00, oldComment.byteLength]),
      oldComment,
      new Uint8Array([0x81, 0x00, 0x00, 4]), // PADDING (last=true)
      new Uint8Array(4),
      audioFrames,
    );

    const coverJpeg = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x12, 0x34]);
    const tagged = tagAudioFile(rawFlac, 'flac', {
      title: 'Night Dancer',
      artist: 'imase',
      album: 'BON VOYAGE',
      albumArtist: 'imase',
      trackNumber: 4,
      lyrics: '[00:01.00]Demo line',
      cover: coverJpeg,
      coverIsPng: false,
    });

    expect(decoder.decode(tagged.subarray(0, 4))).toBe('fLaC');
    const { blocks, audio } = parseFlacBlocks(tagged);
    expect(blocks.map((b) => [b.type, b.last])).toEqual([
      [0, false],
      [4, false],
      [6, true],
    ]);
    expect(blocks[0]!.payload).toEqual(streamInfo);
    expect(audio).toEqual(audioFrames);

    // Inspect Vorbis comments
    const vc = blocks[1]!.payload;
    let p = 0;
    const vendorLen = readU32Le(vc, p);
    p += 4;
    expect(decoder.decode(vc.subarray(p, p + vendorLen))).toBe('BitChord');
    p += vendorLen;
    const count = readU32Le(vc, p);
    p += 4;
    const comments: string[] = [];
    for (let i = 0; i < count; i++) {
      const len = readU32Le(vc, p);
      p += 4;
      comments.push(decoder.decode(vc.subarray(p, p + len)));
      p += len;
    }
    expect(p).toBe(vc.byteLength);
    expect(comments).toEqual([
      'TITLE=Night Dancer',
      'ARTIST=imase',
      'ALBUM=BON VOYAGE',
      'ALBUMARTIST=imase',
      'TRACKNUMBER=4',
      'LYRICS=[00:01.00]Demo line',
    ]);

    // Inspect FLAC PICTURE block
    const pic = blocks[2]!.payload;
    expect(readU32Be(pic, 0)).toBe(3); // front cover
    const mimeLen = readU32Be(pic, 4);
    expect(decoder.decode(pic.subarray(8, 8 + mimeLen))).toBe('image/jpeg');
    const coverStart = 8 + mimeLen + 20 + 4;
    expect(readU32Be(pic, coverStart - 4)).toBe(coverJpeg.byteLength);
    expect(pic.subarray(coverStart)).toEqual(coverJpeg);
  });

  it('embeds iTunes udta/meta/ilst atoms and shifts stco offsets cleanly in M4A', () => {
    const ftyp = makeBox('ftyp', encoder.encode('M4A \0\0\0\0'));
    const stcoBody = new Uint8Array(4 + 4 + 4);
    const stcoView = new DataView(stcoBody.buffer);
    stcoView.setUint32(4, 1); // 1 chunk offset entry
    stcoView.setUint32(8, 0); // placeholder, patched below once moov size known
    const stco = makeBox('stco', stcoBody);
    const stbl = makeBox('stbl', stco);
    const minf = makeBox('minf', stbl);
    const mdia = makeBox('mdia', minf);
    const trak = makeBox('trak', mdia);
    const moov = makeBox('moov', trak);
    const oldMdatStart = ftyp.byteLength + moov.byteLength;
    const mdatPayloadOffset = oldMdatStart + 8;
    const mdat = makeBox('mdat', new Uint8Array([0xaa, 0xbb, 0xcc, 0xdd]));

    const rawM4a = concat(ftyp, moov, mdat);
    // Walk moov -> trak -> mdia -> minf -> stbl -> stco and point entry 0 at mdat's payload
    const moovBox = parseMp4Children(rawM4a).find((b) => b.type === 'moov')!;
    const trakBox = parseMp4Children(rawM4a, moovBox.content, moovBox.end)[0]!;
    const mdiaBox = parseMp4Children(rawM4a, trakBox.content, trakBox.end)[0]!;
    const minfBox = parseMp4Children(rawM4a, mdiaBox.content, mdiaBox.end)[0]!;
    const stblBox = parseMp4Children(rawM4a, minfBox.content, minfBox.end)[0]!;
    const stcoBox = parseMp4Children(rawM4a, stblBox.content, stblBox.end)[0]!;
    const stcoEntryOffset = stcoBox.content + 8;
    new DataView(rawM4a.buffer).setUint32(stcoEntryOffset, mdatPayloadOffset);

    const coverPng = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    const tagged = tagAudioFile(rawM4a, 'm4a', {
      title: 'Starlight',
      artist: 'Muse',
      album: 'Black Holes',
      albumArtist: 'Muse',
      trackNumber: 2,
      lyrics: '[00:05.00]Far away',
      cover: coverPng,
      coverIsPng: true,
    });

    const top = parseMp4Children(tagged);
    expect(top.map((b) => b.type)).toEqual(['ftyp', 'moov', 'mdat']);
    const taggedMoov = top[1]!;
    const moovDelta = taggedMoov.size - moov.byteLength;
    expect(moovDelta).toBeGreaterThan(0);

    // Check stco shifted by exact moov growth and points straight at mdat payload bytes
    const newMdat = top[2]!;
    const shiftedChunkOffset = readU32Be(tagged, stcoEntryOffset);
    expect(shiftedChunkOffset).toBe(mdatPayloadOffset + moovDelta);
    expect(tagged.subarray(shiftedChunkOffset, shiftedChunkOffset + 4)).toEqual(
      new Uint8Array([0xaa, 0xbb, 0xcc, 0xdd]),
    );
    expect(shiftedChunkOffset).toBe(newMdat.offset + 8);

    // Inspect moov -> udta -> meta -> ilst atoms
    const udta = parseMp4Children(tagged, taggedMoov.content, taggedMoov.end).find((b) => b.type === 'udta')!;
    const meta = parseMp4Children(tagged, udta.content, udta.end).find((b) => b.type === 'meta')!;
    const metaChildren = parseMp4Children(tagged, meta.content + 4, meta.end);
    expect(metaChildren.map((b) => b.type)).toEqual(['hdlr', 'ilst']);
    const ilstItems = parseMp4Children(tagged, metaChildren[1]!.content, metaChildren[1]!.end);
    expect(ilstItems.map((b) => b.type)).toEqual(['©nam', '©ART', '©alb', 'aART', 'trkn', '©lyr', 'covr']);

    const textOf = (atomType: string) => {
      const item = ilstItems.find((b) => b.type === atomType)!;
      const data = parseMp4Children(tagged, item.content, item.end)[0]!;
      expect(readU32Be(tagged, data.content)).toBe(1);
      return decoder.decode(tagged.subarray(data.content + 8, data.end));
    };
    expect(textOf('©nam')).toBe('Starlight');
    expect(textOf('©ART')).toBe('Muse');
    expect(textOf('©alb')).toBe('Black Holes');
    expect(textOf('aART')).toBe('Muse');
    expect(textOf('©lyr')).toBe('[00:05.00]Far away');

    const trknData = parseMp4Children(tagged, ilstItems.find((b) => b.type === 'trkn')!.content, ilstItems.find((b) => b.type === 'trkn')!.end)[0]!;
    expect(readU32Be(tagged, trknData.content)).toBe(0);
    expect(tagged[trknData.content + 8 + 3]).toBe(2);

    const covrData = parseMp4Children(tagged, ilstItems.find((b) => b.type === 'covr')!.content, ilstItems.find((b) => b.type === 'covr')!.end)[0]!;
    expect(readU32Be(tagged, covrData.content)).toBe(14); // PNG indicator
    expect(tagged.subarray(covrData.content + 8, covrData.end)).toEqual(coverPng);
  });
});
