import { proxied } from '@/addons/media';
import { highestArtwork } from '@/lib/artwork';

export interface MediaTagMetadata {
  title: string;
  artist: string;
  album?: string | null;
  albumArtist?: string | null;
  trackNumber?: number | null;
  lyrics?: string | null;
  cover?: Uint8Array | null;
  coverIsPng?: boolean;
}

export interface FetchedCover {
  bytes: Uint8Array;
  isPng: boolean;
}

const utf8Encoder = new TextEncoder();
const MAX_FLAC_BLOCK_BYTES = (1 << 24) - 1;
const FLAC_BLOCK_HEADER = 4;
const FLAC_TYPE_STREAMINFO = 0;
const FLAC_TYPE_PADDING = 1;
const FLAC_TYPE_VORBIS_COMMENT = 4;
const FLAC_TYPE_PICTURE = 6;
const FLAC_PICTURE_FRONT_COVER = 3;
const FLAC_VENDOR = 'BitChord';

const MP4_CONTAINERS = new Set(['moov', 'trak', 'mdia', 'minf', 'stbl']);
const COVER_FETCH_TIMEOUT_MS = 8_000;

function readU32(bytes: Uint8Array, at: number): number {
  return ((bytes[at]! << 24) | (bytes[at + 1]! << 16) | (bytes[at + 2]! << 8) | bytes[at + 3]!) >>> 0;
}

function writeU32Be(bytes: Uint8Array, at: number, value: number): void {
  const v = value >>> 0;
  bytes[at] = (v >>> 24) & 0xff;
  bytes[at + 1] = (v >>> 16) & 0xff;
  bytes[at + 2] = (v >>> 8) & 0xff;
  bytes[at + 3] = v & 0xff;
}

function writeU32Le(bytes: Uint8Array, at: number, value: number): void {
  const v = value >>> 0;
  bytes[at] = v & 0xff;
  bytes[at + 1] = (v >>> 8) & 0xff;
  bytes[at + 2] = (v >>> 16) & 0xff;
  bytes[at + 3] = (v >>> 24) & 0xff;
}

function readU64(bytes: Uint8Array, at: number): number {
  const hi = readU32(bytes, at);
  const lo = readU32(bytes, at + 4);
  return hi * 0x1_0000_0000 + lo;
}

function writeU64Be(bytes: Uint8Array, at: number, value: number): void {
  const hi = Math.floor(value / 0x1_0000_0000);
  const lo = value >>> 0;
  writeU32Be(bytes, at, hi);
  writeU32Be(bytes, at + 4, lo);
}

function asciiBytes(text: string): Uint8Array {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) out[i] = text.charCodeAt(i) & 0x7f;
  return out;
}

function latin1Bytes(text: string): Uint8Array {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) out[i] = text.charCodeAt(i) & 0xff;
  return out;
}

function concatBytes(chunks: Uint8Array[]): Uint8Array {
  let total = 0;
  for (const c of chunks) total += c.byteLength;
  const out = new Uint8Array(total);
  let pos = 0;
  for (const c of chunks) {
    out.set(c, pos);
    pos += c.byteLength;
  }
  return out;
}

function isPngBytes(bytes: Uint8Array, contentType: string | null): boolean {
  if (bytes.byteLength >= 4 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) {
    return true;
  }
  if (bytes.byteLength >= 2 && bytes[0] === 0xff && bytes[1] === 0xd8) {
    return false;
  }
  return contentType?.toLowerCase().includes('png') ?? false;
}

function isWebpBytes(bytes: Uint8Array): boolean {
  return (
    bytes.byteLength >= 12 &&
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  );
}

async function fetchImageUrl(url: string): Promise<FetchedCover | null> {
  const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
  const timer = controller ? setTimeout(() => controller.abort(), COVER_FETCH_TIMEOUT_MS) : null;
  try {
    const res = await fetch(url, {
      mode: 'cors',
      credentials: 'omit',
      signal: controller?.signal,
    });
    if (!res.ok) return null;
    const bytes = new Uint8Array(await res.arrayBuffer());
    if (!bytes.byteLength || isWebpBytes(bytes)) return null;
    return { bytes, isPng: isPngBytes(bytes, res.headers.get('content-type')) };
  } catch {
    return null;
  } finally {
    if (timer !== null) clearTimeout(timer);
  }
}

/**
 * Fetches high-resolution front cover art for a downloaded track, falling back
 * to the original URL and desktop media proxy when CORS blocks direct reads.
 */
export async function fetchTrackCover(thumbnailUrl: string | null | undefined): Promise<FetchedCover | null> {
  if (!thumbnailUrl) return null;
  const candidates = new Set<string>([highestArtwork(thumbnailUrl), thumbnailUrl]);
  for (const url of candidates) {
    const direct = await fetchImageUrl(url);
    if (direct) return direct;
  }
  for (const url of candidates) {
    if (!url.startsWith('http://') && !url.startsWith('https://')) continue;
    const viaProxy = await fetchImageUrl(proxied(url));
    if (viaProxy) return viaProxy;
  }
  return null;
}

function buildVorbisComment(meta: MediaTagMetadata): Uint8Array | null {
  const fields: string[] = [];
  if (meta.title.trim()) fields.push(`TITLE=${meta.title.trim()}`);
  if (meta.artist.trim()) fields.push(`ARTIST=${meta.artist.trim()}`);
  if (meta.album?.trim()) fields.push(`ALBUM=${meta.album.trim()}`);
  if (meta.albumArtist?.trim()) fields.push(`ALBUMARTIST=${meta.albumArtist.trim()}`);
  if (meta.trackNumber && meta.trackNumber > 0) fields.push(`TRACKNUMBER=${meta.trackNumber}`);
  if (meta.lyrics?.trim()) fields.push(`LYRICS=${meta.lyrics.trim()}`);
  if (!fields.length) return null;

  const vendor = utf8Encoder.encode(FLAC_VENDOR);
  const encodedFields = fields.map((f) => utf8Encoder.encode(f));
  let total = 4 + vendor.byteLength + 4;
  for (const f of encodedFields) total += 4 + f.byteLength;

  // Vorbis comment payloads inside FLAC metadata blocks omit the trailing
  // Vorbis packet framing bit, matching FlacTagger.kt.
  const out = new Uint8Array(total);
  writeU32Le(out, 0, vendor.byteLength);
  out.set(vendor, 4);
  let pos = 4 + vendor.byteLength;
  writeU32Le(out, pos, encodedFields.length);
  pos += 4;
  for (const f of encodedFields) {
    writeU32Le(out, pos, f.byteLength);
    out.set(f, pos + 4);
    pos += 4 + f.byteLength;
  }
  return out;
}

function buildFlacPicture(cover: Uint8Array, isPng: boolean): Uint8Array {
  const mime = asciiBytes(isPng ? 'image/png' : 'image/jpeg');
  const out = new Uint8Array(4 + 4 + mime.byteLength + 4 * 5 + 4 + cover.byteLength);
  let pos = 0;
  writeU32Be(out, pos, FLAC_PICTURE_FRONT_COVER);
  pos += 4;
  writeU32Be(out, pos, mime.byteLength);
  pos += 4;
  out.set(mime, pos);
  pos += mime.byteLength;
  // description len (0), width (0), height (0), depth (0), colors (0)
  pos += 20;
  writeU32Be(out, pos, cover.byteLength);
  pos += 4;
  out.set(cover, pos);
  return out;
}

interface FlacBlock {
  type: number;
  payload: Uint8Array;
}

/**
 * Rewrites a FLAC stream's metadata header to embed Vorbis comments and front
 * cover art while leaving all audio frames intact.
 */
export function tagFlac(bytes: Uint8Array, meta: MediaTagMetadata): Uint8Array {
  if (
    bytes.byteLength < 8 ||
    bytes[0] !== 0x66 ||
    bytes[1] !== 0x4c ||
    bytes[2] !== 0x61 ||
    bytes[3] !== 0x43
  ) {
    return bytes;
  }

  const kept: FlacBlock[] = [];
  let pos = 4;
  while (pos + FLAC_BLOCK_HEADER <= bytes.byteLength) {
    const header = bytes[pos]!;
    const last = (header & 0x80) !== 0;
    const type = header & 0x7f;
    const len = (bytes[pos + 1]! << 16) | (bytes[pos + 2]! << 8) | bytes[pos + 3]!;
    const dataStart = pos + FLAC_BLOCK_HEADER;
    const dataEnd = dataStart + len;
    if (dataEnd > bytes.byteLength) return bytes;

    if (
      type !== FLAC_TYPE_PADDING &&
      type !== FLAC_TYPE_VORBIS_COMMENT &&
      type !== FLAC_TYPE_PICTURE
    ) {
      kept.push({ type, payload: bytes.subarray(dataStart, dataEnd) });
    }

    pos = dataEnd;
    if (last) break;
  }

  if (kept.length === 0 || kept[0]!.type !== FLAC_TYPE_STREAMINFO) return bytes;
  const audioStart = pos;

  const extra: FlacBlock[] = [];
  const comment = buildVorbisComment(meta);
  if (comment && comment.byteLength <= MAX_FLAC_BLOCK_BYTES) {
    extra.push({ type: FLAC_TYPE_VORBIS_COMMENT, payload: comment });
  }
  if (meta.cover && meta.cover.byteLength > 0) {
    const pic = buildFlacPicture(meta.cover, Boolean(meta.coverIsPng));
    if (pic.byteLength <= MAX_FLAC_BLOCK_BYTES) {
      extra.push({ type: FLAC_TYPE_PICTURE, payload: pic });
    }
  }
  if (!extra.length) return bytes;

  const blocks = [...kept, ...extra];
  const audio = bytes.subarray(audioStart);
  let total = 4 + audio.byteLength;
  for (const b of blocks) total += FLAC_BLOCK_HEADER + b.payload.byteLength;

  const out = new Uint8Array(total);
  out.set(asciiBytes('fLaC'), 0);
  let outPos = 4;
  for (let i = 0; i < blocks.length; i++) {
    const block = blocks[i]!;
    const len = block.payload.byteLength;
    const isLast = i === blocks.length - 1;
    out[outPos] = (isLast ? 0x80 : 0) | (block.type & 0x7f);
    out[outPos + 1] = (len >>> 16) & 0xff;
    out[outPos + 2] = (len >>> 8) & 0xff;
    out[outPos + 3] = len & 0xff;
    out.set(block.payload, outPos + FLAC_BLOCK_HEADER);
    outPos += FLAC_BLOCK_HEADER + len;
  }
  out.set(audio, outPos);
  return out;
}

interface BoxRef {
  type: string;
  offset: number;
  headerLen: number;
  size: number;
  rawSize32: number;
  contentOffset: number;
  end: number;
}

function parseMp4Boxes(bytes: Uint8Array, start: number, end: number): BoxRef[] {
  const out: BoxRef[] = [];
  let pos = start;
  while (pos + 8 <= end) {
    const rawSize32 = readU32(bytes, pos);
    const type = String.fromCharCode(
      bytes[pos + 4]!,
      bytes[pos + 5]!,
      bytes[pos + 6]!,
      bytes[pos + 7]!,
    );
    let headerLen = 8;
    let size = rawSize32;
    if (rawSize32 === 1) {
      if (pos + 16 > end) break;
      size = readU64(bytes, pos + 8);
      headerLen = 16;
    } else if (rawSize32 === 0) {
      size = end - pos;
    }
    if (size < headerLen || pos + size > end) break;
    out.push({
      type,
      offset: pos,
      headerLen,
      size,
      rawSize32,
      contentOffset: pos + headerLen,
      end: pos + size,
    });
    pos += size;
  }
  return out;
}

function mp4Box(fourCc: string, payload: Uint8Array): Uint8Array {
  const out = new Uint8Array(8 + payload.byteLength);
  writeU32Be(out, 0, out.byteLength);
  // Latin-1 keeps copyright-prefixed atom types (e.g. `©nam`) single-byte per char.
  out.set(latin1Bytes(fourCc), 4);
  out.set(payload, 8);
  return out;
}

function dataAtom(typeIndicator: number, payload: Uint8Array): Uint8Array {
  const body = new Uint8Array(8 + payload.byteLength);
  writeU32Be(body, 0, typeIndicator);
  body.set(payload, 8);
  return mp4Box('data', body);
}

function textItem(fourCc: string, value: string): Uint8Array {
  return mp4Box(fourCc, dataAtom(1, utf8Encoder.encode(value)));
}

function trackNumberItem(trackNumber: number): Uint8Array {
  const payload = new Uint8Array(8);
  payload[2] = (trackNumber >>> 8) & 0xff;
  payload[3] = trackNumber & 0xff;
  return mp4Box('trkn', dataAtom(0, payload));
}

function coverItem(cover: Uint8Array, isPng: boolean): Uint8Array {
  return mp4Box('covr', dataAtom(isPng ? 14 : 13, cover));
}

function buildUdtaAtom(items: Uint8Array[]): Uint8Array {
  const ilst = mp4Box('ilst', concatBytes(items));
  const hdlrBody = new Uint8Array(25);
  hdlrBody.set(latin1Bytes('mdir'), 8);
  const hdlr = mp4Box('hdlr', hdlrBody);

  const metaPayload = new Uint8Array(4 + hdlr.byteLength + ilst.byteLength);
  metaPayload.set(hdlr, 4);
  metaPayload.set(ilst, 4 + hdlr.byteLength);
  return mp4Box('udta', mp4Box('meta', metaPayload));
}

function collectOffsetBoxes(bytes: Uint8Array, box: BoxRef, out: BoxRef[]): void {
  if (box.type === 'stco' || box.type === 'co64') {
    out.push(box);
    return;
  }
  if (MP4_CONTAINERS.has(box.type)) {
    for (const child of parseMp4Boxes(bytes, box.contentOffset, box.end)) {
      collectOffsetBoxes(bytes, child, out);
    }
  }
}

function patchOffsetBoxes(bytes: Uint8Array, boxes: BoxRef[], oldMoovEnd: number, delta: number): void {
  for (const box of boxes) {
    const countPos = box.contentOffset + 4;
    if (countPos + 4 > box.end) continue;
    const count = readU32(bytes, countPos);
    let pos = countPos + 4;
    if (box.type === 'stco') {
      for (let i = 0; i < count && pos + 4 <= box.end; i++) {
        const off = readU32(bytes, pos);
        if (off >= oldMoovEnd) writeU32Be(bytes, pos, off + delta);
        pos += 4;
      }
    } else if (box.type === 'co64') {
      for (let i = 0; i < count && pos + 8 <= box.end; i++) {
        const off = readU64(bytes, pos);
        if (off >= oldMoovEnd) writeU64Be(bytes, pos, off + delta);
        pos += 8;
      }
    }
  }
}

/**
 * Embeds iTunes-style `moov/udta/meta/ilst` atoms into an M4A/MP4 buffer and
 * shifts `stco`/`co64` chunk offsets when `moov` expands before `mdat`.
 */
export function tagMp4(bytes: Uint8Array, meta: MediaTagMetadata): Uint8Array {
  const items: Uint8Array[] = [];
  if (meta.title.trim()) items.push(textItem('©nam', meta.title.trim()));
  if (meta.artist.trim()) items.push(textItem('©ART', meta.artist.trim()));
  if (meta.album?.trim()) items.push(textItem('©alb', meta.album.trim()));
  if (meta.albumArtist?.trim()) items.push(textItem('aART', meta.albumArtist.trim()));
  if (meta.trackNumber && meta.trackNumber > 0) items.push(trackNumberItem(meta.trackNumber));
  if (meta.lyrics?.trim()) items.push(textItem('©lyr', meta.lyrics.trim()));
  if (meta.cover && meta.cover.byteLength > 0) {
    items.push(coverItem(meta.cover, Boolean(meta.coverIsPng)));
  }
  if (!items.length) return bytes;

  const moov = parseMp4Boxes(bytes, 0, bytes.byteLength).find((b) => b.type === 'moov');
  if (!moov) return bytes;

  const udta = buildUdtaAtom(items);
  const moovChildren = parseMp4Boxes(bytes, moov.contentOffset, moov.end);
  const trailingUdta = moovChildren[moovChildren.length - 1]?.type === 'udta'
    ? moovChildren[moovChildren.length - 1]!
    : null;

  const replaceStart = trailingUdta ? trailingUdta.offset : moov.end;
  const delta = udta.byteLength - (trailingUdta ? trailingUdta.size : 0);

  const prefix = bytes.slice(0, replaceStart);
  if (moov.rawSize32 !== 0) {
    if (moov.headerLen === 16) {
      writeU64Be(prefix, moov.offset + 8, moov.size + delta);
    } else {
      writeU32Be(prefix, moov.offset, moov.size + delta);
    }
  }

  const offsetBoxes: BoxRef[] = [];
  collectOffsetBoxes(bytes, moov, offsetBoxes);
  patchOffsetBoxes(prefix, offsetBoxes, moov.end, delta);

  const suffix = bytes.subarray(moov.end);
  const out = new Uint8Array(prefix.byteLength + udta.byteLength + suffix.byteLength);
  out.set(prefix, 0);
  out.set(udta, prefix.byteLength);
  out.set(suffix, prefix.byteLength + udta.byteLength);
  return out;
}

/** Embeds title, artist, album, lyrics, and cover art into supported downloaded audio files. */
export function tagAudioFile(bytes: Uint8Array, ext: string, meta: MediaTagMetadata): Uint8Array {
  try {
    const normalized = ext.toLowerCase().replace(/^\./, '');
    if (normalized === 'flac') return tagFlac(bytes, meta);
    if (normalized === 'm4a' || normalized === 'mp4') return tagMp4(bytes, meta);
    return bytes;
  } catch {
    return bytes;
  }
}
