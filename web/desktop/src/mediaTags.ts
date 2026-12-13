import { open, type FileHandle } from 'node:fs/promises';

export interface MediaFileTags {
  title: string | null;
  artist: string | null;
  album: string | null;
  durationSec: number;
  hasCover: boolean;
}

export interface EmbeddedCover {
  bytes: Buffer;
  mime: string;
}

const MAX_METADATA_CHUNK = 16 * 1024 * 1024;
const EMPTY_TAGS: MediaFileTags = { title: null, artist: null, album: null, durationSec: 0, hasCover: false };

async function readRange(handle: FileHandle, offset: number, length: number): Promise<Buffer> {
  const buf = Buffer.allocUnsafe(length);
  const { bytesRead } = await handle.read(buf, 0, length, offset);
  return buf.subarray(0, bytesRead);
}

// ── FLAC ──────────────────────────────────────────────────────────────────────

function parseVorbisComment(payload: Buffer): { title: string | null; artist: string | null; album: string | null } {
  let title: string | null = null;
  let artist: string | null = null;
  let album: string | null = null;
  if (payload.byteLength < 8) return { title, artist, album };

  const vendorLen = payload.readUInt32LE(0);
  let pos = 4 + vendorLen;
  if (pos + 4 > payload.byteLength) return { title, artist, album };
  const count = payload.readUInt32LE(pos);
  pos += 4;

  for (let i = 0; i < count && pos + 4 <= payload.byteLength; i++) {
    const len = payload.readUInt32LE(pos);
    pos += 4;
    if (pos + len > payload.byteLength) break;
    const raw = payload.toString('utf8', pos, pos + len);
    pos += len;
    const eq = raw.indexOf('=');
    if (eq <= 0) continue;
    const key = raw.slice(0, eq).toUpperCase();
    const val = raw.slice(eq + 1).trim();
    if (!val) continue;
    if (key === 'TITLE' && !title) title = val;
    else if (key === 'ARTIST' && !artist) artist = val;
    else if (key === 'ALBUM' && !album) album = val;
  }
  return { title, artist, album };
}

function parseFlacPicture(payload: Buffer): EmbeddedCover | null {
  if (payload.byteLength < 32) return null;
  let pos = 4; // skip pictureType
  const mimeLen = payload.readUInt32BE(pos);
  pos += 4;
  if (pos + mimeLen + 20 > payload.byteLength) return null;
  const mime = payload.toString('ascii', pos, pos + mimeLen) || 'image/jpeg';
  pos += mimeLen;
  const descLen = payload.readUInt32BE(pos);
  pos += 4 + descLen + 16; // desc + width/height/depth/colors
  if (pos + 4 > payload.byteLength) return null;
  const dataLen = payload.readUInt32BE(pos);
  pos += 4;
  if (pos + dataLen > payload.byteLength || dataLen === 0) return null;
  return { bytes: payload.subarray(pos, pos + dataLen), mime };
}

async function readFlac(handle: FileHandle, wantCover: boolean): Promise<{ tags: MediaFileTags; cover: EmbeddedCover | null }> {
  const tags: MediaFileTags = { ...EMPTY_TAGS };
  let cover: EmbeddedCover | null = null;
  let pos = 4;

  for (;;) {
    const hdr = await readRange(handle, pos, 4);
    if (hdr.byteLength < 4) break;
    const last = (hdr[0]! & 0x80) !== 0;
    const type = hdr[0]! & 0x7f;
    const len = (hdr[1]! << 16) | (hdr[2]! << 8) | hdr[3]!;
    pos += 4;

    if (len > MAX_METADATA_CHUNK) break;
    if (type === 0 && len >= 18) {
      const si = await readRange(handle, pos, 18);
      if (si.byteLength >= 18) {
        const rate = (si[10]! << 12) | (si[11]! << 4) | (si[12]! >> 4);
        const totalHi = si[13]! & 0x0f;
        const totalLo = si.readUInt32BE(14);
        const totalSamples = totalHi * 0x1_0000_0000 + totalLo;
        if (rate > 0 && totalSamples > 0) tags.durationSec = Math.round(totalSamples / rate);
      }
    } else if (type === 4) {
      const vc = parseVorbisComment(await readRange(handle, pos, len));
      tags.title ??= vc.title;
      tags.artist ??= vc.artist;
      tags.album ??= vc.album;
    } else if (type === 6) {
      tags.hasCover = true;
      if (wantCover && !cover) {
        cover = parseFlacPicture(await readRange(handle, pos, len));
      }
    }

    pos += len;
    if (last) break;
  }

  return { tags, cover };
}

// ── MP4 / M4A ─────────────────────────────────────────────────────────────────

interface BoxSpan {
  type: string;
  offset: number;
  content: number;
  end: number;
}

function scanChildBoxes(buf: Buffer, start: number, end: number): BoxSpan[] {
  const out: BoxSpan[] = [];
  let pos = start;
  while (pos + 8 <= end) {
    let size = buf.readUInt32BE(pos);
    const type = buf.toString('latin1', pos + 4, pos + 8);
    let header = 8;
    if (size === 1) {
      if (pos + 16 > end) break;
      const hi = buf.readUInt32BE(pos + 8);
      const lo = buf.readUInt32BE(pos + 12);
      size = hi * 0x1_0000_0000 + lo;
      header = 16;
    } else if (size === 0) {
      size = end - pos;
    }
    if (size < header || pos + size > end) break;
    out.push({ type, offset: pos, content: pos + header, end: pos + size });
    pos += size;
  }
  return out;
}

async function findTopLevelBox(handle: FileHandle, fileSize: number, targetType: string): Promise<BoxSpan | null> {
  let pos = 0;
  while (pos + 8 <= fileSize) {
    const hdr = await readRange(handle, pos, 16);
    if (hdr.byteLength < 8) break;
    let size = hdr.readUInt32BE(0);
    const type = hdr.toString('latin1', 4, 8);
    let header = 8;
    if (size === 1) {
      if (hdr.byteLength < 16) break;
      size = hdr.readUInt32BE(8) * 0x1_0000_0000 + hdr.readUInt32BE(12);
      header = 16;
    } else if (size === 0) {
      size = fileSize - pos;
    }
    if (size < header || pos + size > fileSize) break;
    if (type === targetType) {
      return { type, offset: pos, content: pos + header, end: pos + size };
    }
    pos += size;
  }
  return null;
}

function parseMvhdDuration(buf: Buffer, content: number, end: number): number {
  if (content + 20 > end) return 0;
  const version = buf[content]!;
  if (version === 1) {
    if (content + 32 > end) return 0;
    const timescale = buf.readUInt32BE(content + 20);
    const hi = buf.readUInt32BE(content + 24);
    const lo = buf.readUInt32BE(content + 28);
    const duration = hi * 0x1_0000_0000 + lo;
    return timescale > 0 && duration > 0 ? Math.round(duration / timescale) : 0;
  }
  const timescale = buf.readUInt32BE(content + 12);
  const duration = buf.readUInt32BE(content + 16);
  return timescale > 0 && duration > 0 ? Math.round(duration / timescale) : 0;
}

async function readMp4(
  handle: FileHandle,
  fileSize: number,
  wantCover: boolean,
): Promise<{ tags: MediaFileTags; cover: EmbeddedCover | null }> {
  const tags: MediaFileTags = { ...EMPTY_TAGS };
  let cover: EmbeddedCover | null = null;
  const moovSpan = await findTopLevelBox(handle, fileSize, 'moov');
  if (!moovSpan || moovSpan.end - moovSpan.offset > MAX_METADATA_CHUNK) return { tags, cover };

  const moovBuf = await readRange(handle, moovSpan.content, moovSpan.end - moovSpan.content);
  const children = scanChildBoxes(moovBuf, 0, moovBuf.byteLength);

  const mvhd = children.find((b) => b.type === 'mvhd');
  if (mvhd) tags.durationSec = parseMvhdDuration(moovBuf, mvhd.content, mvhd.end);

  const udta = children.find((b) => b.type === 'udta');
  if (!udta) return { tags, cover };
  const meta = scanChildBoxes(moovBuf, udta.content, udta.end).find((b) => b.type === 'meta');
  if (!meta || meta.content + 4 > meta.end) return { tags, cover };
  const ilst = scanChildBoxes(moovBuf, meta.content + 4, meta.end).find((b) => b.type === 'ilst');
  if (!ilst) return { tags, cover };

  for (const item of scanChildBoxes(moovBuf, ilst.content, ilst.end)) {
    const data = scanChildBoxes(moovBuf, item.content, item.end).find((b) => b.type === 'data');
    if (!data || data.content + 8 > data.end) continue;
    const typeFlag = moovBuf.readUInt32BE(data.content) & 0x00ffffff;
    const payload = moovBuf.subarray(data.content + 8, data.end);
    if (!payload.byteLength) continue;

    if (item.type === 'covr') {
      tags.hasCover = true;
      if (wantCover && !cover) {
        const mime = typeFlag === 14 ? 'image/png' : 'image/jpeg';
        cover = { bytes: Buffer.from(payload), mime };
      }
      continue;
    }

    if (typeFlag === 1 || typeFlag === 0) {
      const value = payload.toString('utf8').replace(/\0+$/, '').trim();
      if (!value) continue;
      if (item.type === '©nam' && !tags.title) tags.title = value;
      else if (item.type === '©ART' && !tags.artist) tags.artist = value;
      else if (item.type === '©alb' && !tags.album) tags.album = value;
    }
  }

  return { tags, cover };
}

async function inspectFile(
  filePath: string,
  wantCover: boolean,
): Promise<{ tags: MediaFileTags; cover: EmbeddedCover | null }> {
  const handle = await open(filePath, 'r');
  try {
    const stats = await handle.stat();
    const head = await readRange(handle, 0, 12);
    if (head.byteLength < 8) return { tags: { ...EMPTY_TAGS }, cover: null };

    if (head.subarray(0, 4).toString('ascii') === 'fLaC') {
      return await readFlac(handle, wantCover);
    }
    if (head.subarray(4, 8).toString('ascii') === 'ftyp') {
      return await readMp4(handle, stats.size, wantCover);
    }
    return { tags: { ...EMPTY_TAGS }, cover: null };
  } catch {
    return { tags: { ...EMPTY_TAGS }, cover: null };
  } finally {
    await handle.close();
  }
}

/** Reads embedded metadata tags, duration, and cover presence directly from a downloaded file. */
export async function readMediaTags(filePath: string): Promise<MediaFileTags> {
  return (await inspectFile(filePath, false)).tags;
}

/** Extracts the embedded front-cover image from a downloaded FLAC or M4A file. */
export async function readEmbeddedCover(filePath: string): Promise<EmbeddedCover | null> {
  return (await inspectFile(filePath, true)).cover;
}
