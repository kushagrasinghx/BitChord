import crypto from 'node:crypto';

/**
 * BitChord Connect's cryptography, byte for byte what the phone's
 * ConnectCrypto.kt does. Change one and the other together, and keep the
 * shared vector in crypto.test.ts (and ConnectCryptoTest on Android) passing.
 *
 * Pairing is an ephemeral P-256 ECDH whose six-digit code both screens show;
 * the pairing key comes out of the same secret. Each connection derives one
 * AES-256-GCM key per direction from it and both hellos' nonces; a frame is an
 * 8-byte big-endian counter, then the sealed JSON and its tag.
 */

const PAIR_CONTEXT = 'bitchord-connect/v1 pair';
const KEY_INFO = 'bitchord-connect/v1 key';
const SESSION_INFO = 'bitchord-connect/v1 session';
export const NONCE_BYTES = 16;
const TAG_BYTES = 16;

export const nonce = (): Buffer => crypto.randomBytes(NONCE_BYTES);

export const randomId = (): string => crypto.randomBytes(12).toString('hex');

/** An ephemeral P-256 key pair: its public half as X9.62 uncompressed, 65 bytes. */
export function generateKeyPair(privateKey?: Buffer): { ecdh: crypto.ECDH; pub: Buffer } {
  const ecdh = crypto.createECDH('prime256v1');
  if (privateKey) ecdh.setPrivateKey(privateKey);
  else ecdh.generateKeys();
  return { ecdh, pub: ecdh.getPublicKey(undefined, 'uncompressed') };
}

/** The shared X coordinate, 32 bytes. */
export function agree(ecdh: crypto.ECDH, peerPub: Buffer): Buffer {
  if (peerPub.length !== 65 || peerPub[0] !== 4) throw new Error('not an uncompressed P-256 point');
  return ecdh.computeSecret(peerPub);
}

export function transcript(
  clientId: string,
  serverId: string,
  clientNonce: Buffer,
  serverNonce: Buffer,
  clientPub: Buffer,
  serverPub: Buffer,
): Buffer {
  const zero = Buffer.from([0]);
  return crypto
    .createHash('sha256')
    .update(PAIR_CONTEXT)
    .update(zero)
    .update(clientId)
    .update(zero)
    .update(serverId)
    .update(zero)
    .update(clientNonce)
    .update(serverNonce)
    .update(clientPub)
    .update(serverPub)
    .digest();
}

export function pairingCode(shared: Buffer, script: Buffer): string {
  const mac = crypto.createHmac('sha256', shared).update(script).digest();
  const n = mac.readUInt32BE(0) & 0x7fffffff;
  return String(n % 1_000_000).padStart(6, '0');
}

export const pairingKey = (shared: Buffer, script: Buffer): Buffer => hkdf(shared, script, KEY_INFO, 32);

/** The dialler's sending key and the listener's, in that order. */
export function sessionKeys(key: Buffer, clientNonce: Buffer, serverNonce: Buffer): [Buffer, Buffer] {
  const okm = hkdf(key, Buffer.concat([clientNonce, serverNonce]), SESSION_INFO, 64);
  return [okm.subarray(0, 32), okm.subarray(32, 64)];
}

export function hkdf(ikm: Buffer, salt: Buffer, info: string, length: number): Buffer {
  return Buffer.from(crypto.hkdfSync('sha256', ikm, salt, Buffer.from(info), length));
}

/** One session's two directions: seals with a rising counter, opens only frames above the last. */
export class Channel {
  private sent = 0n;
  private received = 0n;

  constructor(
    private readonly sendKey: Buffer,
    private readonly receiveKey: Buffer,
  ) {}

  seal(plain: Buffer): Buffer {
    const counter = ++this.sent;
    const cipher = crypto.createCipheriv('aes-256-gcm', this.sendKey, iv(counter));
    const body = Buffer.concat([cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
    const head = Buffer.alloc(8);
    head.writeBigUInt64BE(counter);
    return Buffer.concat([head, body]);
  }

  /** Null for anything forged, damaged or replayed. */
  open(frame: Buffer): Buffer | null {
    if (frame.length < 8 + TAG_BYTES) return null;
    const counter = frame.readBigUInt64BE(0);
    if (counter <= this.received) return null;
    try {
      const decipher = crypto.createDecipheriv('aes-256-gcm', this.receiveKey, iv(counter));
      decipher.setAuthTag(frame.subarray(frame.length - TAG_BYTES));
      const plain = Buffer.concat([decipher.update(frame.subarray(8, frame.length - TAG_BYTES)), decipher.final()]);
      this.received = counter;
      return plain;
    } catch {
      return null;
    }
  }
}

function iv(counter: bigint): Buffer {
  const out = Buffer.alloc(12);
  out.writeBigUInt64BE(counter, 4);
  return out;
}
