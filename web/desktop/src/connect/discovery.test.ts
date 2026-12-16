import { describe, expect, it } from 'vitest';
import { encodeQuery, parseResponse } from './discovery';

/** Builds the answer an Android phone's mDNS responder gives to our one-shot query. */
function name(n: string): Buffer {
  return Buffer.concat([...n.split('.').map((p) => Buffer.concat([Buffer.from([Buffer.byteLength(p)]), Buffer.from(p)])), Buffer.from([0])]);
}

function record(owner: string, type: number, data: Buffer): Buffer {
  const head = Buffer.alloc(10);
  head.writeUInt16BE(type, 0);
  head.writeUInt16BE(0x8001, 2);
  head.writeUInt32BE(120, 4);
  head.writeUInt16BE(data.length, 8);
  return Buffer.concat([name(owner), head, data]);
}

function response(): Buffer {
  const header = Buffer.alloc(12);
  header.writeUInt16BE(0x8400, 2);
  header.writeUInt16BE(1, 6); // one answer
  header.writeUInt16BE(3, 10); // three additional
  const instance = 'Pixel 9 Pro._bitchord._tcp.local';
  const srv = Buffer.concat([Buffer.from([0, 0, 0, 0, 0xb8, 0x9f]), name('Android-3.local')]);
  const txt = Buffer.concat(['id=abc123', 'v=1'].map((e) => Buffer.concat([Buffer.from([e.length]), Buffer.from(e)])));
  return Buffer.concat([
    header,
    record('_bitchord._tcp.local', 12, name(instance)),
    record(instance, 33, srv),
    record(instance, 16, txt),
    record('Android-3.local', 1, Buffer.from([192, 168, 43, 1])),
  ]);
}

describe('mDNS', () => {
  it('asks for the service by unicast', () => {
    const q = encodeQuery('_bitchord._tcp.local');
    expect(q.readUInt16BE(4)).toBe(1);
    expect(q.readUInt16BE(q.length - 2)).toBe(0x8001);
  });

  it('reads a phone out of its answer', () => {
    expect(parseResponse(response(), '10.0.0.9')).toEqual([
      { id: 'abc123', name: 'Pixel 9 Pro', host: '192.168.43.1', port: 0xb89f, via: 'mdns' },
    ]);
  });

  it('ignores queries and junk', () => {
    expect(parseResponse(encodeQuery('_bitchord._tcp.local'), '1.2.3.4')).toEqual([]);
    expect(parseResponse(Buffer.from([1, 2, 3]), '1.2.3.4')).toEqual([]);
  });
});
