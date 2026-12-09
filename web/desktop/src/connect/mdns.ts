import dgram from 'node:dgram';
import { CONNECT_MDNS_SERVICE_TYPE, CONNECT_PROTOCOL_VERSION } from '@bitchord/shared/connect';

const MDNS_ADDR = '224.0.0.251';
const MDNS_PORT = 5353;
const DNS_SD_META = '_services._dns-sd._udp.local.';

const TYPE_A = 1;
const TYPE_PTR = 12;
const TYPE_TXT = 16;
const TYPE_SRV = 33;
const TYPE_ANY = 255;

const CLASS_IN = 0x0001;
const CLASS_IN_FLUSH = 0x8001;
const TTL_SECONDS = 120;

export interface MdnsServiceSpec {
  deviceId: string;
  deviceName: string;
  port: number;
  appVersion: string;
  getAddresses: () => string[];
}

function sanitizeHostLabel(name: string): string {
  const cleaned = name.replace(/[^a-zA-Z0-9-]/g, '').slice(0, 32);
  return cleaned || 'bitchord-pc';
}

function buildInstanceName(deviceName: string, deviceId: string): string {
  const shortId = deviceId.replace(/[^a-zA-Z0-9]/g, '').slice(0, 6);
  const base = deviceName.trim() || 'BitChord PC';
  const candidate = shortId ? `${base} (${shortId})` : base;
  // DNS labels are capped at 63 UTF-8 bytes.
  let out = candidate;
  while (Buffer.byteLength(out, 'utf8') > 63) {
    out = out.slice(0, -1);
  }
  return out || 'BitChord PC';
}

/** Encodes a dotted DNS name as RFC 1035 length-prefixed labels terminated by a zero byte. */
export function encodeDnsName(name: string): Buffer {
  const labels = name
    .replace(/\.+$/, '')
    .split('.')
    .filter((label) => label.length > 0);
  const chunks: Buffer[] = [];
  for (const label of labels) {
    const raw = Buffer.from(label, 'utf8').subarray(0, 63);
    chunks.push(Buffer.from([raw.length]), raw);
  }
  chunks.push(Buffer.from([0]));
  return Buffer.concat(chunks);
}

/** Decodes a DNS name at `offset`, following RFC 1035 compression pointers safely. */
export function decodeDnsName(packet: Buffer, offset: number): { name: string; nextOffset: number } | null {
  const labels: string[] = [];
  let pos = offset;
  let nextOffset = -1;
  let jumps = 0;

  while (pos < packet.length) {
    const len = packet[pos]!;
    if (len === 0) {
      if (nextOffset < 0) nextOffset = pos + 1;
      return { name: `${labels.join('.')}.`, nextOffset };
    }
    if ((len & 0xc0) === 0xc0) {
      if (pos + 1 >= packet.length || ++jumps > 16) return null;
      const ptr = ((len & 0x3f) << 8) | packet[pos + 1]!;
      if (ptr >= packet.length) return null;
      if (nextOffset < 0) nextOffset = pos + 2;
      pos = ptr;
      continue;
    }
    if ((len & 0xc0) !== 0 || pos + 1 + len > packet.length) return null;
    labels.push(packet.subarray(pos + 1, pos + 1 + len).toString('utf8'));
    pos += 1 + len;
  }
  return null;
}

function encodeResourceRecord(name: string, type: number, cls: number, ttl: number, rdata: Buffer): Buffer {
  const encodedName = encodeDnsName(name);
  const meta = Buffer.alloc(10);
  meta.writeUInt16BE(type, 0);
  meta.writeUInt16BE(cls, 2);
  meta.writeUInt32BE(ttl, 4);
  meta.writeUInt16BE(rdata.length, 8);
  return Buffer.concat([encodedName, meta, rdata]);
}

function encodeTxtRdata(entries: Record<string, string>): Buffer {
  const parts: Buffer[] = [];
  for (const [k, v] of Object.entries(entries)) {
    const raw = Buffer.from(`${k}=${v}`, 'utf8').subarray(0, 255);
    parts.push(Buffer.from([raw.length]), raw);
  }
  return parts.length > 0 ? Buffer.concat(parts) : Buffer.from([0]);
}

function encodeSrvRdata(port: number, target: string): Buffer {
  const head = Buffer.alloc(6);
  head.writeUInt16BE(0, 0); // priority
  head.writeUInt16BE(0, 2); // weight
  head.writeUInt16BE(port & 0xffff, 4);
  return Buffer.concat([head, encodeDnsName(target)]);
}

function encodeIpv4Rdata(ip: string): Buffer | null {
  const parts = ip.split('.');
  if (parts.length !== 4) return null;
  const bytes = parts.map((p) => Number(p));
  if (bytes.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return Buffer.from(bytes);
}

/**
 * Builds a complete mDNS DNS-SD response packet advertising `_bitchord-connect._tcp.local.`
 * with IPv4 A records only (never link-local IPv6 AAAA records that break Android NSD).
 */
export function buildMdnsResponsePacket(spec: MdnsServiceSpec, ttl = TTL_SECONDS): Buffer {
  const instanceLabel = buildInstanceName(spec.deviceName, spec.deviceId);
  const serviceFullName = `${instanceLabel}.${CONNECT_MDNS_SERVICE_TYPE}`;
  const hostName = `${sanitizeHostLabel(spec.deviceName)}.local.`;
  const addresses = spec.getAddresses();

  const records: Buffer[] = [
    encodeResourceRecord(DNS_SD_META, TYPE_PTR, CLASS_IN, ttl, encodeDnsName(CONNECT_MDNS_SERVICE_TYPE)),
    encodeResourceRecord(CONNECT_MDNS_SERVICE_TYPE, TYPE_PTR, CLASS_IN, ttl, encodeDnsName(serviceFullName)),
    encodeResourceRecord(serviceFullName, TYPE_SRV, CLASS_IN_FLUSH, ttl, encodeSrvRdata(spec.port, hostName)),
    encodeResourceRecord(
      serviceFullName,
      TYPE_TXT,
      CLASS_IN_FLUSH,
      ttl,
      encodeTxtRdata({
        id: spec.deviceId,
        name: spec.deviceName,
        v: String(CONNECT_PROTOCOL_VERSION),
        platform: 'pc',
        app: spec.appVersion,
      }),
    ),
  ];

  for (const ip of addresses) {
    const rdata = encodeIpv4Rdata(ip);
    if (rdata) {
      records.push(encodeResourceRecord(hostName, TYPE_A, CLASS_IN_FLUSH, ttl, rdata));
    }
  }

  const header = Buffer.alloc(12);
  header.writeUInt16BE(0, 0); // mDNS transaction ID is always 0
  header.writeUInt16BE(0x8400, 2); // QR=1, AA=1 (authoritative response)
  header.writeUInt16BE(0, 4); // QDCOUNT
  header.writeUInt16BE(records.length, 6); // ANCOUNT
  header.writeUInt16BE(0, 8); // NSCOUNT
  header.writeUInt16BE(0, 10); // ARCOUNT

  return Buffer.concat([header, ...records]);
}

interface ParsedQuestion {
  name: string;
  type: number;
  unicast: boolean;
}

/** Parses the question section of an incoming mDNS query packet (`QR == 0`). */
export function parseMdnsQuestions(packet: Buffer): ParsedQuestion[] {
  if (packet.length < 12) return [];
  const flags = packet.readUInt16BE(2);
  if ((flags & 0x8000) !== 0) return []; // Ignore responses; only answer queries.
  const qdCount = packet.readUInt16BE(4);
  if (qdCount === 0 || qdCount > 32) return [];

  const questions: ParsedQuestion[] = [];
  let offset = 12;
  for (let i = 0; i < qdCount; i++) {
    const decoded = decodeDnsName(packet, offset);
    if (!decoded || decoded.nextOffset + 4 > packet.length) break;
    const type = packet.readUInt16BE(decoded.nextOffset);
    const qclass = packet.readUInt16BE(decoded.nextOffset + 2);
    offset = decoded.nextOffset + 4;
    questions.push({
      name: decoded.name.toLowerCase(),
      type,
      unicast: (qclass & 0x8000) !== 0,
    });
  }
  return questions;
}

/**
 * Lightweight, zero-dependency IPv4 mDNS DNS-SD responder for `_bitchord-connect._tcp.local.`.
 * Degrades gracefully (`active = false`) if UDP 5353 cannot be bound on a restricted host.
 */
export class MdnsAdvertiser {
  private socket: dgram.Socket | null = null;
  private active = false;
  private spec: MdnsServiceSpec | null = null;
  private repeatTimer: ReturnType<typeof setTimeout> | null = null;
  private refreshTimer: ReturnType<typeof setInterval> | null = null;
  private readonly onStateChange: (active: boolean) => void;

  constructor(onStateChange: (active: boolean) => void) {
    this.onStateChange = onStateChange;
  }

  get isActive(): boolean {
    return this.active;
  }

  start(spec: MdnsServiceSpec): void {
    this.stop();
    this.spec = spec;

    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    this.socket = sock;

    sock.on('error', () => {
      this.setActive(false);
    });

    sock.on('message', (msg, rinfo) => {
      if (!this.spec || !this.active) return;
      this.handleQuery(msg, rinfo);
    });

    try {
      sock.bind(MDNS_PORT, () => {
        if (this.socket !== sock) return;
        let joined = false;
        const addresses = spec.getAddresses();
        for (const ip of addresses) {
          try {
            sock.addMembership(MDNS_ADDR, ip);
            joined = true;
          } catch {
            // Skip interfaces that refuse multicast membership.
          }
        }
        if (!joined) {
          try {
            sock.addMembership(MDNS_ADDR);
          } catch {
            // Still try multicast send below; error event marks inactive if needed.
          }
        }
        try {
          sock.setMulticastTTL(255);
          sock.setMulticastLoopback(true);
        } catch {
          // Non-fatal on restricted sockets.
        }

        this.setActive(true);
        this.announce(TTL_SECONDS);
        this.repeatTimer = setTimeout(() => this.announce(TTL_SECONDS), 1000);
        this.refreshTimer = setInterval(() => this.announce(TTL_SECONDS), 60_000);
      });
    } catch {
      this.stop();
    }
  }

  stop(): void {
    if (this.repeatTimer) {
      clearTimeout(this.repeatTimer);
      this.repeatTimer = null;
    }
    if (this.refreshTimer) {
      clearInterval(this.refreshTimer);
      this.refreshTimer = null;
    }
    if (this.socket) {
      const closing = this.socket;
      this.socket = null;
      const finishClose = () => {
        try {
          closing.close();
        } catch {
          // Ignore already-closed sockets.
        }
      };
      if (this.active && this.spec) {
        try {
          closing.unref();
        } catch {
          // Ignore if already closed.
        }
        this.sendGoodbyeAndClose(closing, this.spec, finishClose);
      } else {
        finishClose();
      }
    }
    this.spec = null;
    this.setActive(false);
  }

  private setActive(next: boolean): void {
    if (this.active === next) return;
    this.active = next;
    this.onStateChange(next);
  }

  private sendGoodbyeAndClose(sock: dgram.Socket, spec: MdnsServiceSpec, onDone: () => void): void {
    const packet = buildMdnsResponsePacket(spec, 0);
    const addresses = spec.getAddresses();
    const targets = addresses.length > 0 ? addresses : [null];
    let remaining = targets.length;
    let closed = false;
    const done = () => {
      if (closed) return;
      if (--remaining <= 0) {
        closed = true;
        onDone();
      }
    };
    for (const ip of targets) {
      try {
        if (ip) sock.setMulticastInterface(ip);
        sock.send(packet, MDNS_PORT, MDNS_ADDR, done);
      } catch {
        done();
      }
    }
  }

  private announce(ttl: number): void {
    if (!this.socket || !this.spec) return;
    const packet = buildMdnsResponsePacket(this.spec, ttl);
    const addresses = this.spec.getAddresses();
    if (addresses.length === 0) {
      try {
        this.socket.send(packet, MDNS_PORT, MDNS_ADDR);
      } catch {
        // Non-fatal.
      }
      return;
    }
    for (const ip of addresses) {
      try {
        this.socket.setMulticastInterface(ip);
        this.socket.send(packet, MDNS_PORT, MDNS_ADDR);
      } catch {
        try {
          this.socket.send(packet, MDNS_PORT, MDNS_ADDR);
        } catch {
          // Skip unreachable interface.
        }
      }
    }
  }

  private handleQuery(msg: Buffer, rinfo: dgram.RemoteInfo): void {
    if (!this.socket || !this.spec) return;
    const questions = parseMdnsQuestions(msg);
    if (questions.length === 0) return;

    const instanceName = `${buildInstanceName(this.spec.deviceName, this.spec.deviceId)}.${CONNECT_MDNS_SERVICE_TYPE}`.toLowerCase();
    const hostName = `${sanitizeHostLabel(this.spec.deviceName)}.local.`.toLowerCase();
    const serviceType = CONNECT_MDNS_SERVICE_TYPE.toLowerCase();

    let matched = false;
    let unicast = false;
    for (const q of questions) {
      const relevantName =
        q.name === DNS_SD_META ||
        q.name === serviceType ||
        q.name === instanceName ||
        q.name === hostName;
      const relevantType =
        q.type === TYPE_ANY ||
        q.type === TYPE_PTR ||
        q.type === TYPE_SRV ||
        q.type === TYPE_TXT ||
        q.type === TYPE_A;
      if (relevantName && relevantType) {
        matched = true;
        if (q.unicast) unicast = true;
      }
    }

    if (!matched) return;
    const response = buildMdnsResponsePacket(this.spec, TTL_SECONDS);
    if (unicast && rinfo.address && rinfo.port > 0) {
      try {
        this.socket.send(response, rinfo.port, rinfo.address);
        return;
      } catch {
        // Fall through to multicast response.
      }
    }
    this.announce(TTL_SECONDS);
  }
}
