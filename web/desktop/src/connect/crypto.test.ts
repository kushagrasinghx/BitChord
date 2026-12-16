import { describe, expect, it } from 'vitest';
import { agree, Channel, generateKeyPair, pairingCode, pairingKey, sessionKeys, transcript } from './crypto';

/**
 * The same vector as the phone's ConnectCryptoTest. A difference between the
 * two is a phone and a PC that can never pair: change both or neither.
 */
const hex = (s: string) => Buffer.from(s, 'hex');

describe('Connect crypto', () => {
  it('matches the phone', () => {
    const client = generateKeyPair(hex('11'.repeat(32)));
    const server = generateKeyPair(hex('22'.repeat(32)));
    const clientNonce = hex('000102030405060708090a0b0c0d0e0f');
    const serverNonce = hex('101112131415161718191a1b1c1d1e1f');
    expect(client.pub.toString('hex')).toBe(
      '040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794',
    );
    const shared = agree(client.ecdh, server.pub);
    expect(shared.equals(agree(server.ecdh, client.pub))).toBe(true);
    expect(shared.toString('hex')).toBe('ccfc261f58193c98ca4ad4a53bbac6f0ee29bc4d48438090446908622ca79af6');

    const script = transcript('pc-1', 'phone-1', clientNonce, serverNonce, client.pub, server.pub);
    expect(script.toString('hex')).toBe('917f3df64a233368e3e6fd15c9a0299a88097a7e5f5c85373af37c212eb2cecd');
    expect(pairingCode(shared, script)).toBe('015679');

    const key = pairingKey(shared, script);
    expect(key.toString('hex')).toBe('4395c41fe2edb50476682d294cc441beb83c3721cb756b86afe3a516db84d6bb');
    const [c2s, s2c] = sessionKeys(key, clientNonce, serverNonce);
    expect(c2s.toString('hex')).toBe('5a1cc364da8fec0cff7e5e1e14bab99412c950ea5b07f52ebad3144feed8c4cd');
    expect(s2c.toString('hex')).toBe('5e0773202f352971f0ee9669dadf26d312e69dcb487e563f048af3bf45471565');

    const frame = new Channel(c2s, s2c).seal(Buffer.from('{"t":"ready"}'));
    expect(frame.toString('hex')).toBe('0000000000000001127adc3851297a36a8a24bdb9988b8f379cba30a0503bff86b86cd81b0');
    const phone = new Channel(s2c, c2s);
    expect(phone.open(frame)?.toString()).toBe('{"t":"ready"}');
    expect(phone.open(frame)).toBeNull();
  });
});
