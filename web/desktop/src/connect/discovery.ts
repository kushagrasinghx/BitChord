import { execFile } from 'node:child_process';
import dgram from 'node:dgram';
import os from 'node:os';
import { CONNECT_SERVICE } from '@bitchord/shared/connect';

/**
 * Finding phones running BitChord on this computer's networks.
 *
 * **mDNS, one-shot.** A query for `_bitchord._tcp.local` goes out from an
 * ephemeral port on every IPv4 interface. RFC 6762 §6.7 has a responder answer
 * such a query by unicast, straight back to that port. That matters on
 * Windows twice over: its own mDNS service already holds port 5353, and its
 * firewall drops unsolicited inbound UDP on a "Public" network, which a phone
 * hotspot or a USB tether usually is. A reply to a packet this computer just
 * sent is not unsolicited.
 *
 * **The gateway.** On a phone's hotspot or USB tether the phone *is* the
 * default gateway, and mDNS over those links is the least dependable of all,
 * so the gateway is always a candidate to dial as well.
 *
 * Nothing here trusts what it finds: a candidate is only an address to dial,
 * and who answers is settled by the handshake's keys.
 */

export interface Found {
  /** The phone's Connect id (its TXT `id`); null from a gateway guess until it says hello. */
  id: string | null;
  name: string | null;
  host: string;
  port: number;
  via: 'mdns' | 'gateway' | 'remembered';
}

const MDNS_GROUP = '224.0.0.251';
const MDNS_PORT = 5353;
const SERVICE = `${CONNECT_SERVICE}.local`;

/** Asks every interface at once; what answers within [waitMs]. */
export async function browse(waitMs = 1500): Promise<Found[]> {
  const found = new Map<string, Found>();
  const query = encodeQuery(SERVICE);
  const sockets = ipv4Interfaces().map(
    (address) =>
      new Promise<void>((resolve) => {
        const socket = dgram.createSocket({ type: 'udp4', reuseAddr: true });
        const done = () => {
          try {
            socket.close();
          } catch {
            /* closed already */
          }
          resolve();
        };
        socket.on('error', done);
        socket.on('message', (packet, rinfo) => {
          for (const entry of parseResponse(packet, rinfo.address)) {
            const key = entry.id ?? `${entry.host}:${entry.port}`;
            if (!found.has(key)) found.set(key, entry);
          }
        });
        socket.bind(0, address, () => {
          try {
            socket.setMulticastInterface(address);
            socket.setMulticastTTL(255);
            socket.send(query, MDNS_PORT, MDNS_GROUP);
            // Twice: the first packet on a link that just came up is often lost.
            setTimeout(() => socket.send(query, MDNS_PORT, MDNS_GROUP), 300);
          } catch {
            return done();
          }
          setTimeout(done, waitMs);
        });
      }),
  );
  await Promise.all(sockets);
  return [...found.values()];
}

/** This computer's IPv4 addresses, the loopback and link-local ones left out. */
export function ipv4Interfaces(): string[] {
  return Object.values(os.networkInterfaces())
    .flat()
    .filter((i): i is os.NetworkInterfaceInfo => !!i && i.family === 'IPv4' && !i.internal && !i.address.startsWith('169.254.'))
    .map((i) => i.address);
}

/** A short fingerprint of the networks this computer is on, to notice when it moves. */
export const networkSignature = () => ipv4Interfaces().sort().join(',');

/**
 * The default gateways, read off the routing table — the phone, on a hotspot
 * or tether. Falls back to each subnet's `.1`, which is where Android puts
 * itself on most of them.
 */
export async function gateways(): Promise<string[]> {
  const read = await routeTable().catch(() => '');
  const out = new Set<string>();
  for (const match of read.matchAll(/\b(\d{1,3}(?:\.\d{1,3}){3})\b/g)) {
    const ip = match[1]!;
    if (isGatewayCandidate(ip, read)) out.add(ip);
  }
  for (const address of ipv4Interfaces()) {
    const parts = address.split('.');
    out.add(`${parts[0]}.${parts[1]}.${parts[2]}.1`);
  }
  // Not this computer itself.
  for (const own of ipv4Interfaces()) out.delete(own);
  return [...out].filter((ip) => !ip.startsWith('0.') && !ip.startsWith('255.') && !ip.startsWith('127.'));
}

function routeTable(): Promise<string> {
  const [cmd, args]: [string, string[]] =
    process.platform === 'win32'
      ? ['route', ['print', '-4', '0.0.0.0']]
      : process.platform === 'darwin'
        ? ['netstat', ['-rn', '-f', 'inet']]
        : ['ip', ['-4', 'route', 'show', 'default']];
  return new Promise((resolve, reject) =>
    execFile(cmd, args, { timeout: 3000, windowsHide: true }, (error, stdout) => (error ? reject(error) : resolve(stdout))),
  );
}

/** Only the gateway column of default-route lines, as each platform prints them. */
function isGatewayCandidate(ip: string, table: string): boolean {
  for (const line of table.split(/\r?\n/)) {
    if (!line.includes(ip)) continue;
    const cols = line.trim().split(/\s+/);
    if (process.platform === 'win32' && cols[0] === '0.0.0.0' && cols[1] === '0.0.0.0' && cols[2] === ip) return true;
    if (process.platform === 'darwin' && cols[0] === 'default' && cols[1] === ip) return true;
    if (process.platform === 'linux' && cols[0] === 'default' && cols[1] === 'via' && cols[2] === ip) return true;
  }
  return false;
}

// ---- DNS, the little of it mDNS needs -----------------------------------------------------

const TYPE_A = 1;
const TYPE_PTR = 12;
const TYPE_TXT = 16;
const TYPE_SRV = 33;
/** The QU bit: "answer me by unicast". */
const UNICAST_RESPONSE = 0x8000;

function encodeName(name: string): Buffer {
  const parts = name.split('.').filter(Boolean);
  return Buffer.concat([...parts.map((p) => Buffer.concat([Buffer.from([Buffer.byteLength(p)]), Buffer.from(p)])), Buffer.from([0])]);
}

export function encodeQuery(name: string): Buffer {
  const header = Buffer.alloc(12);
  header.writeUInt16BE(1, 4); // one question
  const tail = Buffer.alloc(4);
  tail.writeUInt16BE(TYPE_PTR, 0);
  tail.writeUInt16BE(UNICAST_RESPONSE | 1, 2);
  return Buffer.concat([header, encodeName(name), tail]);
}

function readName(packet: Buffer, offset: number, depth = 0): [string, number] {
  const labels: string[] = [];
  let at = offset;
  let end = -1;
  while (at < packet.length) {
    const len = packet[at]!;
    if (len === 0) {
      at += 1;
      break;
    }
    if ((len & 0xc0) === 0xc0) {
      if (depth > 10 || at + 1 >= packet.length) throw new Error('bad name');
      const pointer = ((len & 0x3f) << 8) | packet[at + 1]!;
      if (end < 0) end = at + 2;
      const [rest] = readName(packet, pointer, depth + 1);
      if (rest) labels.push(rest);
      at = -1;
      break;
    }
    labels.push(packet.toString('utf8', at + 1, at + 1 + len));
    at += 1 + len;
  }
  return [labels.join('.'), end >= 0 ? end : at];
}

interface DnsRecord {
  name: string;
  type: number;
  data: Buffer;
  dataAt: number;
}

/** Every PTR/SRV/TXT/A record in a response, then the services they add up to. */
export function parseResponse(packet: Buffer, from: string): Found[] {
  try {
    if (packet.length < 12 || (packet.readUInt16BE(2) & 0x8000) === 0) return [];
    const counts = [4, 6, 8, 10].map((o) => packet.readUInt16BE(o));
    let at = 12;
    for (let q = 0; q < counts[0]!; q++) at = readName(packet, at)[1] + 4;
    const records: DnsRecord[] = [];
    const total = counts[1]! + counts[2]! + counts[3]!;
    for (let r = 0; r < total && at < packet.length; r++) {
      const [name, next] = readName(packet, at);
      const type = packet.readUInt16BE(next);
      const len = packet.readUInt16BE(next + 8);
      const dataAt = next + 10;
      records.push({ name: name.toLowerCase(), type, data: packet.subarray(dataAt, dataAt + len), dataAt });
      at = dataAt + len;
    }

    const instances = records
      .filter((r) => r.type === TYPE_PTR && r.name === SERVICE.toLowerCase())
      .map((r) => readName(packet, r.dataAt)[0]);
    return instances.flatMap((instance) => {
      const key = instance.toLowerCase();
      const srv = records.find((r) => r.type === TYPE_SRV && r.name === key);
      if (!srv) return [];
      const port = srv.data.readUInt16BE(4);
      const target = readName(packet, srv.dataAt + 6)[0].toLowerCase();
      const a = records.find((r) => r.type === TYPE_A && r.name === target && r.data.length === 4);
      const host = a ? [...a.data].join('.') : from;
      const txt = records.find((r) => r.type === TYPE_TXT && r.name === key);
      const attrs = txt ? parseTxt(txt.data) : {};
      return [
        {
          id: attrs.id ?? null,
          name: instance.slice(0, instance.length - SERVICE.length - 1),
          host,
          port,
          via: 'mdns' as const,
        },
      ];
    });
  } catch {
    return [];
  }
}

function parseTxt(data: Buffer): Record<string, string> {
  const out: Record<string, string> = {};
  let at = 0;
  while (at < data.length) {
    const len = data[at]!;
    const entry = data.toString('utf8', at + 1, at + 1 + len);
    const eq = entry.indexOf('=');
    if (eq > 0) out[entry.slice(0, eq).toLowerCase()] = entry.slice(eq + 1);
    at += 1 + len;
  }
  return out;
}
