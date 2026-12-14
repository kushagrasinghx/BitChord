import { app, net, protocol, safeStorage, type CustomScheme } from 'electron';
import crypto, { type KeyObject } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { createReadStream, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, normalize } from 'node:path';
import querystring from 'node:querystring';
import { Readable } from 'node:stream';
import vm from 'node:vm';
import zlib from 'node:zlib';
import {
  errorResponse,
  okResponse,
  type AddonAuthState,
  type AddonFetchParams,
  type AddonFetchResult,
  type BridgeErrorCode,
  type BridgeRequest,
  type BridgeResponse,
} from '@bitchord/shared/bridge';
import { spawnFfmpegFlacStream } from './mediaFallback';

/**
 * Addons on the desktop app (AddonClient.kt and AddonAuth.kt on Android).
 *
 * The page decides what to ask an addon; the requests themselves are made
 * here, for three reasons:
 *
 * - **CORS.** Addons answer the Android app, which sends no Origin. Many don't
 *   allow cross-site requests at all, and none allows the auth headers.
 * - **Credentials stay here.** Addon auth's token and its key never reach the
 *   page, as the extension keeps cookies (bridge protocol).
 * - **Media hosts refuse an Origin.** Tidal's CDN answers 403 to any request
 *   carrying one, so audio is fetched through `bitchord-media://`, below.
 */

// ---- Auth service ----------------------------------------------------------------

/**
 * The service that issues addon tokens (bitchordAddonAuth). Set at build time
 * from BITCHORD_ADDON_AUTH_URL (web/app/.env.local, or the CI secret), so the
 * address isn't in the source; the same variable at run time overrides it for
 * a staging deployment. Empty: addon auth isn't configured in this build.
 */
declare const __ADDON_AUTH_URL__: string;
const AUTH_URL = (process.env.BITCHORD_ADDON_AUTH_URL || __ADDON_AUTH_URL__).trim().replace(/\/+$/, '');

const TOKEN_HEADER = 'X-BitChord-Token';
const PROOF_HEADER = 'X-BitChord-Proof';
const PROOF_CONTEXT = 'bitchord-addon-proof/v1';
const DESKTOP_CONTEXT = 'bitchord-desktop-attest/v1';

/** Refreshed this long before expiry, so a request never carries a token about to lapse. */
const REFRESH_BEFORE_MS = 5 * 60_000;
/** One proof covers a burst of requests to the same host; addons accept one for 120 s. */
const PROOF_REUSE_MS = 30_000;
/** After the service says no. Asking sooner gets the same answer. */
const REFUSED_BACKOFF_MS = 15 * 60_000;
/** After a network failure or a busy service. */
const TRANSIENT_BACKOFF_MS = 30_000;

/** A refusal the page shows as a broken addon (`unauthenticated`) or an outage (`network`). */
class AddonError extends Error {
  constructor(
    message: string,
    readonly code: BridgeErrorCode,
  ) {
    super(message);
  }
}

class AttestRefused extends Error {
  constructor(
    message: string,
    readonly backoffMs = REFUSED_BACKOFF_MS,
  ) {
    super(message);
  }
}

interface Session {
  token: string;
  expiresAtMs: number;
  key: KeyObject;
  tokenHash: string;
}

interface Refusal {
  message: string;
  untilMs: number;
  transient: boolean;
}

const b64url = (bytes: Buffer | Uint8Array) => Buffer.from(bytes).toString('base64url');
const sha256 = (text: string) => crypto.createHash('sha256').update(text).digest();

// ---- What's kept on disk ------------------------------------------------------------

/** A string encrypted with the OS keychain when it has one (DPAPI, Keychain, libsecret), else as is. */
interface Sealed {
  sealed: boolean;
  localAes?: boolean;
  data: string;
}

interface Stored {
  sources?: Sealed;
  session?: { token: string; expiresAt: number; key: Sealed };
  clockOffset?: number;
}

const USE_OS_KEYCHAIN = process.platform !== 'darwin' || process.env.BITCHORD_USE_KEYCHAIN === '1';

function localKey(): Buffer {
  const keyPath = join(app.getPath('userData'), 'bitchord-local.key');
  try {
    if (existsSync(keyPath)) {
      const buf = Buffer.from(readFileSync(keyPath, 'utf8').trim(), 'hex');
      if (buf.length === 32) return buf;
    }
  } catch {
    // Regenerate below if unreadable.
  }
  const fresh = crypto.randomBytes(32);
  mkdirSync(dirname(keyPath), { recursive: true });
  writeFileSync(keyPath, fresh.toString('hex'), { mode: 0o600 });
  return fresh;
}

function seal(text: string, sensitive = true): Sealed {
  if (sensitive && AUTH_URL && USE_OS_KEYCHAIN && safeStorage.isEncryptionAvailable()) {
    return { sealed: true, data: safeStorage.encryptString(text).toString('base64') };
  }
  if (sensitive) {
    const iv = crypto.randomBytes(12);
    const cipher = crypto.createCipheriv('aes-256-gcm', localKey(), iv);
    const enc = Buffer.concat([cipher.update(text, 'utf8'), cipher.final()]);
    const tag = cipher.getAuthTag();
    return { sealed: true, localAes: true, data: Buffer.concat([iv, tag, enc]).toString('base64') };
  }
  return { sealed: false, data: text };
}

function unseal(value: Sealed | undefined): string | null {
  if (!value) return null;
  try {
    if (value.localAes) {
      const raw = Buffer.from(value.data, 'base64');
      const iv = raw.subarray(0, 12);
      const tag = raw.subarray(12, 28);
      const enc = raw.subarray(28);
      const decipher = crypto.createDecipheriv('aes-256-gcm', localKey(), iv);
      decipher.setAuthTag(tag);
      return Buffer.concat([decipher.update(enc), decipher.final()]).toString('utf8');
    }
    if (value.sealed) {
      if (!USE_OS_KEYCHAIN) return null;
      return safeStorage.decryptString(Buffer.from(value.data, 'base64'));
    }
    return value.data;
  } catch {
    return null;
  }
}

let stored: Stored | null = null;
const storeFile = () => join(app.getPath('userData'), 'bitchord-addons.json');

function readStore(): Stored {
  if (stored) return stored;
  try {
    stored = JSON.parse(readFileSync(storeFile(), 'utf8')) as Stored;
  } catch {
    stored = {};
  }
  return stored;
}

function writeStore(change: Partial<Stored>): void {
  stored = { ...readStore(), ...change };
  for (const key of Object.keys(change) as (keyof Stored)[]) if (change[key] === undefined) delete stored[key];
  const file = storeFile();
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(`${file}.tmp`, JSON.stringify(stored), { mode: 0o600 });
  renameSync(`${file}.tmp`, file);
}

// ---- Addon auth ------------------------------------------------------------------

let session: Session | null = null;
let refusal: Refusal | null = null;
let clockOffsetMs = 0;
let attesting: Promise<Session> | null = null;
const proofs = new Map<string, { madeAt: number; header: string }>();

/** Restores the last token, so a restart doesn't cost a fresh check-in. */
function restoreSession(): void {
  const saved = readStore();
  clockOffsetMs = saved.clockOffset ?? 0;
  const pem = unseal(saved.session?.key);
  if (!saved.session || !pem || saved.session.expiresAt <= Date.now()) return;
  try {
    session = {
      token: saved.session.token,
      expiresAtMs: saved.session.expiresAt,
      key: crypto.createPrivateKey(pem),
      tokenHash: b64url(sha256(saved.session.token)),
    };
  } catch {
    session = null;
  }
}

function usable(s: Session | null, rejectedToken: string | null): Session | null {
  return s && s.token !== rejectedToken && s.expiresAtMs - REFRESH_BEFORE_MS > Date.now() ? s : null;
}

function standingRefusal(): Refusal | null {
  return refusal && refusal.untilMs > Date.now() ? refusal : null;
}

function raise(r: Refusal): never {
  throw new AddonError(r.message, r.transient ? 'network' : 'unauthenticated');
}

async function currentSession(rejectedToken: string | null): Promise<Session> {
  const held = usable(session, rejectedToken);
  if (held) return held;
  // One check-in at a time: a burst of requests waits for the same one.
  attesting ??= (async () => {
    try {
      const again = usable(session, rejectedToken);
      if (again) return again;
      const standing = standingRefusal();
      if (standing) raise(standing);
      let fresh: Session;
      try {
        fresh = await attest();
      } catch (error) {
        if (error instanceof AttestRefused) {
          console.warn(`BitChord: addon auth: ${error.message}`);
          refusal = { message: error.message, untilMs: Date.now() + error.backoffMs, transient: false };
        } else {
          console.warn('BitChord: addon auth: the verification service didn’t answer', error);
          refusal = {
            message: 'Couldn’t reach BitChord’s addon verification service',
            untilMs: Date.now() + TRANSIENT_BACKOFF_MS,
            transient: true,
          };
        }
        raise(refusal);
      }
      refusal = null;
      session = fresh;
      proofs.clear();
      writeStore({
        session: { token: fresh.token, expiresAt: fresh.expiresAtMs, key: seal(fresh.key.export({ type: 'pkcs8', format: 'pem' }) as string) },
        clockOffset: clockOffsetMs,
      });
      return fresh;
    } finally {
      attesting = null;
    }
  })();
  return attesting;
}

/** One call to the auth service. Its refusals are AttestRefused; anything else is transient. */
async function service(path: string, init?: RequestInit): Promise<unknown> {
  if (!AUTH_URL) throw new AttestRefused('This build of BitChord has no addon verification service configured');
  const response = await net.fetch(`${AUTH_URL}${path}`, {
    ...init,
    headers: { Accept: 'application/json', ...(init?.body ? { 'Content-Type': 'application/json' } : {}) },
    credentials: 'omit',
    signal: AbortSignal.timeout(20_000),
  });
  const text = await response.text();
  if (response.ok) return JSON.parse(text) as unknown;
  if (response.status === 429 || response.status >= 500) throw new Error(`auth service HTTP ${response.status}`);
  let error: { error?: string; message?: string } = {};
  try {
    error = JSON.parse(text) as typeof error;
  } catch {
    // Not JSON: the status says enough.
  }
  if (response.status === 404) {
    throw new AttestRefused('BitChord’s addon verification service doesn’t support the desktop app yet');
  }
  throw new AttestRefused(
    `BitChord couldn’t verify this computer: ${error.message || `HTTP ${response.status}`}`,
    error.error === 'outdated_app' ? TRANSIENT_BACKOFF_MS : REFUSED_BACKOFF_MS,
  );
}

/**
 * The desktop check-in (POST /v1/attest-desktop): a fresh P-256 key, the
 * service's challenge signed with it. A desktop has no hardware attestation,
 * so the service admits any desktop and marks its token `sl: "desktop"`; the
 * key binds the token to this install, and the proofs below are made with it,
 * as on the phone.
 */
async function attest(): Promise<Session> {
  const started = Date.now();
  const challenge = (await service('/v1/challenge')) as { challenge: string; serverTime: number };
  // NTP-style midpoint: proofs are timed against the addon's clock, and PCs drift too.
  clockOffsetMs = challenge.serverTime - (started + Date.now()) / 2;

  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
  const { kty, crv, x, y } = publicKey.export({ format: 'jwk' });
  const signature = crypto.sign('sha256', Buffer.from(`${DESKTOP_CONTEXT}\n${challenge.challenge}`), {
    key: privateKey,
    dsaEncoding: 'ieee-p1363',
  });
  const answer = (await service('/v1/attest-desktop', {
    method: 'POST',
    body: JSON.stringify({
      challenge: challenge.challenge,
      publicKey: { kty, crv, x, y },
      signature: b64url(signature),
      platform: process.platform,
      version: app.getVersion(),
    }),
  })) as { token: string; expiresAt: number };
  console.info(`BitChord: addon auth: verified until ${new Date(answer.expiresAt).toISOString()}`);
  return { token: answer.token, expiresAtMs: answer.expiresAt, key: privateKey, tokenHash: b64url(sha256(answer.token)) };
}

/** Lowercase, no port, no brackets, no trailing dot: what the addon-side verifiers compare. */
function normalizeHost(host: string): string {
  return host.trim().toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
}

function proof(s: Session, host: string): string {
  const cacheKey = `${host}|${s.tokenHash}`;
  const now = Date.now();
  const cached = proofs.get(cacheKey);
  if (cached && now - cached.madeAt < PROOF_REUSE_MS) return cached.header;
  const timestamp = Math.round(now + clockOffsetMs);
  const message = `${PROOF_CONTEXT}\n${host}\n${timestamp}\n${s.tokenHash}`;
  const signature = crypto.sign('sha256', Buffer.from(message), { key: s.key, dsaEncoding: 'ieee-p1363' });
  const header = `v1.${timestamp}.${b64url(signature)}`;
  if (proofs.size > 64) proofs.clear();
  proofs.set(cacheKey, { madeAt: now, header });
  return header;
}

/**
 * The two headers for one request to [url]'s host. HTTPS only: over plain HTTP
 * anyone on the network could lift the token and a proof and replay them
 * within the proof's lifetime. Loopback is the exception, for addon developers.
 */
async function authHeaders(url: URL, rejectedToken: string | null): Promise<Record<string, string>> {
  const loopback = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
  if (url.protocol !== 'https:' && !loopback) {
    throw new AddonError('This addon asks for BitChord verification but isn’t using HTTPS', 'unauthenticated');
  }
  const s = await currentSession(rejectedToken);
  return { [TOKEN_HEADER]: s.token, [PROOF_HEADER]: proof(s, normalizeHost(url.hostname)) };
}

function rejectionMessage(code: string | null): string {
  if (code === 'stale_proof') return 'This addon rejected the request because its clock, or this computer’s, is wrong';
  if (code === 'unavailable') return 'This addon couldn’t check BitChord’s verification right now';
  return `This addon didn’t accept BitChord’s verification${code ? ` (${code})` : ''}`;
}

function authState(): AddonAuthState {
  const held = usable(session, null);
  return {
    verified: !!held,
    expiresAt: held?.expiresAtMs ?? null,
    problem: standingRefusal()?.message ?? null,
  };
}

// ---- Addon requests --------------------------------------------------------------

const USER_AGENT = () => `BitChord/v${app.getVersion()} (desktop; ${process.platform})`;

/**
 * One addon GET. A `401` carrying `WWW-Authenticate: BitChord` is the addon
 * asking for auth: sent again at once with credentials. `expired` or
 * `invalid_token` gets one fresh token and one more try; any other refusal is
 * final and says why. Everything else (404, 429, 5xx) goes back to the page,
 * whose client reads them (addons/client.ts).
 */
async function addonFetch(params: AddonFetchParams): Promise<AddonFetchResult> {
  let url: URL;
  try {
    url = new URL(params.url);
  } catch {
    throw new AddonError('That is not a usable address', 'forbidden');
  }
  if (url.hostname === 'bitchord-ext.local') return handleLocalExtFetch(url);
  if (url.protocol !== 'https:' && url.protocol !== 'http:') throw new AddonError('Addons are reached over HTTP(S)', 'forbidden');

  let auth = params.auth === true;
  let authRetries = 0;
  let rejected: string | null = null;
  for (;;) {
    const headers: Record<string, string> = { Accept: 'application/json', 'User-Agent': USER_AGENT(), ...(params.headers ?? {}) };
    let sentToken: string | null = null;
    if (auth) {
      Object.assign(headers, await authHeaders(url, rejected));
      sentToken = headers[TOKEN_HEADER] ?? null;
    }
    let response: Response;
    try {
      response = await net.fetch(url.toString(), {
        method: params.method ?? 'GET',
        headers,
        credentials: 'omit',
        // A cold-caching addon can take half a minute before it answers at all (AddonClient.kt).
        signal: AbortSignal.timeout(45_000),
      });
    } catch (error) {
      const timedOut = error instanceof Error && (error.name === 'TimeoutError' || error.name === 'AbortError');
      throw new AddonError(timedOut ? 'The addon didn’t answer in time' : `Couldn’t reach the addon: ${String(error)}`, 'network');
    }
    const challenge = response.status === 401 ? response.headers.get('www-authenticate') : null;
    if (challenge && /^\s*BitChord/i.test(challenge)) {
      const code = /error="([^"]*)"/.exec(challenge)?.[1] ?? null;
      await response.body?.cancel().catch(() => {});
      if (authRetries >= 2) throw new AddonError(rejectionMessage(code), 'unauthenticated');
      if (!auth) auth = true;
      else if (code === 'expired' || code === 'invalid_token') rejected = sentToken;
      else throw new AddonError(rejectionMessage(code), 'unauthenticated');
      authRetries++;
      continue;
    }
    const out: Record<string, string> = {};
    response.headers.forEach((value, key) => (out[key] = value));
    return { status: response.status, headers: out, body: await response.text(), bodyEncoding: 'text', url: response.url || url.toString(), authed: auth };
  }
}

// ---- The bridge's addon.* methods ------------------------------------------------------

export function isAddonRequest(request: BridgeRequest): boolean {
  return request.method.startsWith('addon.') || request.method.startsWith('webdav.');
}

async function webdavRequest(params: BridgeRequest<'webdav.request'>['params']): Promise<{ status: number; headers: Record<string, string>; body: string }> {
  let parsed: URL;
  try {
    parsed = new URL(params.url);
  } catch {
    throw new AddonError('Invalid WebDAV URL', 'forbidden');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new AddonError('WebDAV requires HTTP or HTTPS', 'forbidden');
  }
  const response = await net.fetch(parsed.toString(), {
    method: params.method,
    headers: { 'User-Agent': USER_AGENT(), ...(params.headers ?? {}) },
    body: params.body,
    credentials: 'omit',
    signal: AbortSignal.timeout(30_000),
  });
  const outHeaders: Record<string, string> = {};
  response.headers.forEach((v, k) => {
    outHeaders[k] = v;
  });
  return {
    status: response.status,
    headers: outHeaders,
    body: params.method === 'HEAD' ? '' : await response.text(),
  };
}

export async function handleAddonRequest(request: BridgeRequest): Promise<BridgeResponse> {
  try {
    switch (request.method) {
      case 'addon.fetch':
        return okResponse<'addon.fetch'>(request.id, await addonFetch((request as BridgeRequest<'addon.fetch'>).params));
      case 'webdav.request':
        return okResponse<'webdav.request'>(request.id, await webdavRequest((request as BridgeRequest<'webdav.request'>).params));
      case 'addon.checkAuth':
        await authHeaders(new URL((request as BridgeRequest<'addon.checkAuth'>).params.url), null);
        return okResponse<'addon.checkAuth'>(request.id, authState());
      case 'addon.loadSources': {
        await restoreInstalledPackages();
        const text = unseal(readStore().sources);
        let sources: unknown[] | null = null;
        try {
          sources = text ? (JSON.parse(text) as unknown[]) : null;
        } catch {
          sources = null;
        }
        return okResponse<'addon.loadSources'>(request.id, {
          sources: Array.isArray(sources) ? sources.map(rewriteLoopbackSource) : null,
        });
      }
      case 'addon.saveSources': {
        const { sources } = (request as BridgeRequest<'addon.saveSources'>).params;
        if (!Array.isArray(sources)) return errorResponse(request.id, 'internal', 'sources must be a list');
        writeStore({ sources: seal(JSON.stringify(sources), false) });
        return okResponse<'addon.saveSources'>(request.id, {});
      }
      case 'addon.installPackage': {
        const pkg = await installSflxPackage((request as BridgeRequest<'addon.installPackage'>).params);
        return okResponse<'addon.installPackage'>(request.id, {
          id: pkg.id,
          name: pkg.name,
          version: pkg.version,
          baseUrl: pkg.baseUrl,
          qualityOptions: pkg.qualityOptions,
        });
      }
      case 'addon.uninstallPackage': {
        const { id } = (request as BridgeRequest<'addon.uninstallPackage'>).params;
        return okResponse<'addon.uninstallPackage'>(request.id, { removed: uninstallSflxPackage(id) });
      }
      case 'addon.listPackages':
        return okResponse<'addon.listPackages'>(request.id, { packages: listSflxPackages() });
      case 'addon.getPackageSettings':
        return okResponse<'addon.getPackageSettings'>(
          request.id,
          await getSflxPackageSettings((request as BridgeRequest<'addon.getPackageSettings'>).params.id),
        );
      case 'addon.savePackageSettings':
        await saveSflxPackageSettings(
          (request as BridgeRequest<'addon.savePackageSettings'>).params.id,
          (request as BridgeRequest<'addon.savePackageSettings'>).params.values,
        );
        return okResponse<'addon.savePackageSettings'>(request.id, {});
      default:
        return errorResponse(request.id, 'unsupported', `${request.method} isn't available in this version of the app.`);
    }
  } catch (error) {
    const code: BridgeErrorCode = error instanceof AddonError ? error.code : 'internal';
    return errorResponse(request.id, code, error instanceof Error ? error.message : String(error));
  }
}

// ---- Addon audio: bitchord-media:// ---------------------------------------------------

/**
 * `bitchord-media://host/path?query` is `https://host/path?query`, fetched by
 * the main process and handed to the page with CORS headers. The page asks
 * for addon audio this way (addons/media.ts): media CDNs see no Origin, which
 * Tidal's refuses with a 403, and the answer can be read by Web Audio. The
 * URL keeps the original's shape, so a DASH manifest's relative segment URLs
 * resolve to the same scheme.
 */
export const MEDIA_SCHEME = 'bitchord-media';

export const mediaScheme: CustomScheme = {
  scheme: MEDIA_SCHEME,
  privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true },
};

/** Request headers worth passing on to the media host; nothing that identifies the page. */
const FORWARDED = ['range', 'if-range', 'accept'];
const EXPOSED = 'Content-Length, Content-Range, Content-Type, Accept-Ranges';

// ---- In-app .sflx / .spotiflac-ext JS Runtime & In-Process Router ---------------------

interface SflxQualityOption {
  value: string;
  label: string;
}

interface SflxInstalledPackage {
  id: string;
  name: string;
  version: string;
  dir: string;
  manifest: Record<string, unknown>;
  qualityOptions: SflxQualityOption[];
  baseUrl: string;
}

interface LoadedExtension {
  pkg: SflxInstalledPackage;
  exportsObj: Record<string, unknown>;
  storage: ReturnType<typeof createExtensionStorage>;
  localFiles: Map<string, string>;
  initError: string | null;
}

const loadedExtensions = new Map<string, LoadedExtension>();
let packagesRestored: Promise<void> | null = null;

const extensionsRoot = () => join(app.getPath('userData'), 'extensions');
const sanitizeExtId = (raw: string) =>
  raw.trim().toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '') || 'extension';

function rewriteLoopbackSource(raw: unknown): unknown {
  if (!raw || typeof raw !== 'object') return raw;
  const s = raw as Record<string, unknown>;
  const base = typeof s.baseUrl === 'string' ? s.baseUrl : '';
  const pkgMatch = /^http:\/\/(?:127\.0\.0\.1:\d+|bitchord-ext\.local)\/ext\/([^/?#]+)/.exec(base);
  const pkgId = pkgMatch?.[1] ? decodeURIComponent(pkgMatch[1]) : null;
  const active = pkgId ? loadedExtensions.get(pkgId) : undefined;
  return active ? { ...s, baseUrl: active.pkg.baseUrl } : raw;
}

function extractZipEntries(buf: Buffer): Map<string, Buffer> {
  const entries = new Map<string, Buffer>();
  let eocdOffset = -1;
  const minOffset = Math.max(0, buf.length - 65557);
  for (let i = buf.length - 22; i >= minOffset; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocdOffset = i;
      break;
    }
  }
  if (eocdOffset === -1) throw new Error('Invalid .sflx / .spotiflac-ext archive (not a ZIP file)');

  const totalEntries = buf.readUInt16LE(eocdOffset + 10);
  let cdOffset = buf.readUInt32LE(eocdOffset + 16);
  for (let i = 0; i < totalEntries; i++) {
    if (cdOffset + 46 > buf.length || buf.readUInt32LE(cdOffset) !== 0x02014b50) break;
    const compression = buf.readUInt16LE(cdOffset + 10);
    const compressedSize = buf.readUInt32LE(cdOffset + 20);
    const nameLen = buf.readUInt16LE(cdOffset + 28);
    const extraLen = buf.readUInt16LE(cdOffset + 30);
    const commentLen = buf.readUInt16LE(cdOffset + 32);
    const localHeaderOffset = buf.readUInt32LE(cdOffset + 42);
    const rawName = buf.subarray(cdOffset + 46, cdOffset + 46 + nameLen).toString('utf8');
    cdOffset += 46 + nameLen + extraLen + commentLen;

    if (rawName.endsWith('/')) continue;
    const normName = normalize(rawName).replace(/\\/g, '/').replace(/^\/+/, '');
    if (!normName || normName.startsWith('..') || normName.includes('/../')) continue;
    if (localHeaderOffset + 30 > buf.length || buf.readUInt32LE(localHeaderOffset) !== 0x04034b50) continue;
    const localNameLen = buf.readUInt16LE(localHeaderOffset + 26);
    const localExtraLen = buf.readUInt16LE(localHeaderOffset + 28);
    const dataStart = localHeaderOffset + 30 + localNameLen + localExtraLen;
    const compressedData = buf.subarray(dataStart, dataStart + compressedSize);
    if (compression === 0) entries.set(normName, Buffer.from(compressedData));
    else if (compression === 8) entries.set(normName, zlib.inflateRawSync(compressedData));
  }

  const keys = [...entries.keys()];
  if (keys.length > 0 && keys.every((k) => k.includes('/'))) {
    const firstDir = keys[0]!.split('/')[0]!;
    if (firstDir && keys.every((k) => k.startsWith(`${firstDir}/`))) {
      const stripped = new Map<string, Buffer>();
      for (const [k, v] of entries) stripped.set(k.slice(firstDir.length + 1), v);
      return stripped;
    }
  }
  return entries;
}

function createExtensionStorage(dir: string) {
  const file = join(dir, 'storage.json');
  let cache: Record<string, unknown> = {};
  try {
    if (existsSync(file)) cache = JSON.parse(readFileSync(file, 'utf8')) as Record<string, unknown>;
  } catch {
    cache = {};
  }
  const persist = () => {
    try {
      mkdirSync(dir, { recursive: true });
      writeFileSync(file, JSON.stringify(cache), { mode: 0o600 });
    } catch {
      // Ignore storage write errors.
    }
  };
  return {
    get: (key: string, fallback?: unknown) => (key in cache ? cache[key] : fallback ?? null),
    set: (key: string, value: unknown) => {
      cache[key] = value;
      persist();
    },
    remove: (key: string) => {
      delete cache[key];
      persist();
    },
    clear: () => {
      cache = {};
      persist();
    },
    getAll: () => ({ ...cache }),
  };
}

function isDomainAllowed(urlStr: string, allowedDomains?: string[]): boolean {
  if (!allowedDomains || allowedDomains.length === 0) return true;
  let hostname = '';
  try {
    hostname = new URL(urlStr).hostname.toLowerCase();
  } catch {
    return false;
  }
  return allowedDomains.some((raw) => {
    const domain = raw.trim().toLowerCase().replace(/^\*\./, '').replace(/^\./, '');
    return domain ? hostname === domain || hostname.endsWith(`.${domain}`) : false;
  });
}

function normalizeHeaders(raw?: unknown): Record<string, string> {
  if (!raw) return {};
  if (typeof Headers !== 'undefined' && raw instanceof Headers) {
    const out: Record<string, string> = {};
    raw.forEach((v, k) => {
      out[k] = v;
    });
    return out;
  }
  if (Array.isArray(raw)) {
    const out: Record<string, string> = {};
    for (const pair of raw) {
      if (Array.isArray(pair) && pair.length >= 2) out[String(pair[0])] = String(pair[1]);
    }
    return out;
  }
  if (typeof raw === 'object') {
    const out: Record<string, string> = {};
    for (const [k, v] of Object.entries(raw as Record<string, unknown>)) {
      if (v !== undefined && v !== null) out[k] = String(v);
    }
    return out;
  }
  return {};
}

function serializeRequestBody(body: unknown, headers: Record<string, string>): BodyInit | undefined {
  if (body === undefined || body === null) return undefined;
  if (typeof body === 'string') return body;
  if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) {
    if (!Object.keys(headers).some((k) => k.toLowerCase() === 'content-type')) {
      headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
    }
    return body.toString();
  }
  if (typeof FormData !== 'undefined' && body instanceof FormData) return body;
  if (Buffer.isBuffer(body) || body instanceof Uint8Array || body instanceof ArrayBuffer) {
    return body as BodyInit;
  }
  if (typeof body === 'object') {
    if (!Object.keys(headers).some((k) => k.toLowerCase() === 'content-type')) {
      headers['Content-Type'] = 'application/json';
    }
    return JSON.stringify(body);
  }
  return String(body);
}

async function hostHttpRequest(
  url: string,
  init: { method?: string; headers?: unknown; body?: unknown; signal?: AbortSignal } = {},
  allowedDomains?: string[],
) {
  if (!isDomainAllowed(url, allowedDomains)) {
    let host = url;
    try {
      host = new URL(url).hostname;
    } catch {
      // keep raw url
    }
    throw new Error(`Extension is not allowed to access domain "${host}"`);
  }
  const reqHeaders: Record<string, string> = { 'User-Agent': USER_AGENT(), ...normalizeHeaders(init.headers) };
  const serializedBody = serializeRequestBody(init.body, reqHeaders);
  const timeoutSignal = AbortSignal.timeout(30_000);
  const signal =
    init.signal && typeof AbortSignal !== 'undefined' && 'any' in AbortSignal
      ? AbortSignal.any([init.signal, timeoutSignal])
      : (init.signal ?? timeoutSignal);
  const response = await net.fetch(url, {
    method: init.method ?? 'GET',
    headers: reqHeaders,
    body: serializedBody,
    credentials: 'omit',
    signal,
  });
  const bodyText = await response.text();
  const headers: Record<string, string> = {};
  response.headers.forEach((v, k) => {
    headers[k] = v;
  });
  return {
    status: response.status,
    statusCode: response.status,
    ok: response.ok,
    url: response.url || url,
    redirected: response.redirected,
    headers,
    body: bodyText,
    text: async () => bodyText,
    json: async () => JSON.parse(bodyText) as unknown,
    arrayBuffer: async () => Buffer.from(bodyText, 'utf8').buffer,
  };
}

function loadExtensionFromDir(id: string, dir: string): LoadedExtension {
  const manifestPath = join(dir, 'manifest.json');
  const indexPath = existsSync(join(dir, 'index.js')) ? join(dir, 'index.js') : join(dir, 'main.js');
  if (!existsSync(manifestPath) || !existsSync(indexPath)) {
    throw new Error(`Extension "${id}" is missing manifest.json or index.js`);
  }
  const manifest = JSON.parse(readFileSync(manifestPath, 'utf8')) as Record<string, unknown>;
  const code = readFileSync(indexPath, 'utf8');
  const extStorage = createExtensionStorage(dir);
  const perms = manifest.permissions && typeof manifest.permissions === 'object' ? (manifest.permissions as Record<string, unknown>) : null;
  const netPerms = perms?.network && typeof perms.network === 'object' ? (perms.network as Record<string, unknown>) : null;
  const rawDomains =
    netPerms?.domains ??
    netPerms?.allowedDomains ??
    perms?.domains ??
    manifest.allowedDomains ??
    manifest.domains;
  const allowedDomains = Array.isArray(rawDomains)
    ? rawDomains.map((d) => String(d).trim()).filter(Boolean)
    : [];
  const exportsObj: Record<string, unknown> = {};
  const moduleObj = { exports: exportsObj };

  const hostHttpDownload = async (
    url: string,
    destPath: string,
    opts?: { headers?: unknown; method?: string },
  ): Promise<{ path: string; filePath: string; size: number; status: number }> => {
    if (!isDomainAllowed(url, allowedDomains)) {
      throw new Error(`Extension is not allowed to download from "${new URL(url).hostname}"`);
    }
    const reqHeaders: Record<string, string> = { 'User-Agent': USER_AGENT(), ...normalizeHeaders(opts?.headers) };
    const response = await net.fetch(url, {
      method: opts?.method ?? 'GET',
      headers: reqHeaders,
      credentials: 'omit',
      signal: AbortSignal.timeout(60_000),
    });
    if (!response.ok) throw new Error(`HTTP ${response.status} downloading ${url}`);
    const buf = Buffer.from(await response.arrayBuffer());
    const resolved = destPath.startsWith('/') ? destPath : join(dir, normalize(destPath).replace(/^\/+/, ''));
    mkdirSync(dirname(resolved), { recursive: true });
    writeFileSync(resolved, buf);
    return { path: resolved, filePath: resolved, size: buf.length, status: response.status };
  };

  const httpApi = {
    get: (url: string, headers?: Record<string, string>) => hostHttpRequest(url, { method: 'GET', headers }, allowedDomains),
    post: (url: string, body?: unknown, headers?: Record<string, string>) =>
      hostHttpRequest(
        url,
        {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', ...(headers ?? {}) },
          body: typeof body === 'string' ? body : body != null ? JSON.stringify(body) : undefined,
        },
        allowedDomains,
      ),
    request: (opts: { url: string; method?: string; headers?: Record<string, string>; body?: unknown }) =>
      hostHttpRequest(
        opts.url,
        {
          method: opts.method ?? 'GET',
          headers: opts.headers,
          body: typeof opts.body === 'string' ? opts.body : opts.body != null ? JSON.stringify(opts.body) : undefined,
        },
        allowedDomains,
      ),
    download: hostHttpDownload,
  };

  const settingsProxy = new Proxy(extStorage as Record<string, unknown>, {
    get(target, prop) {
      if (typeof prop === 'string' && !(prop in target)) return extStorage.get(prop);
      return Reflect.get(target, prop);
    },
  });

  const sandbox: Record<string, unknown> = {
    console: {
      log: (...args: unknown[]) => console.info(`[ext:${id}]`, ...args),
      warn: (...args: unknown[]) => console.warn(`[ext:${id}]`, ...args),
      error: (...args: unknown[]) => console.error(`[ext:${id}]`, ...args),
      debug: (...args: unknown[]) => console.debug(`[ext:${id}]`, ...args),
    },
    module: moduleObj,
    exports: exportsObj,
    registerExtension: (extDef: Record<string, unknown>) => {
      if (extDef && typeof extDef === 'object') {
        Object.assign(exportsObj, extDef);
      }
    },
    fetch: (url: string, init?: { method?: string; headers?: unknown; body?: unknown; signal?: AbortSignal }) =>
      hostHttpRequest(url, init, allowedDomains),
    http: httpApi,
    gob: { http: httpApi },
    downloadFile: hostHttpDownload,
    storage: extStorage,
    extStorage,
    settings: settingsProxy,
    config: settingsProxy,
    credentials: {
      get: (key: string) => {
        const raw = extStorage.get(`__cred_${key}`);
        if (raw && typeof raw === 'object' && 'sealed' in (raw as Record<string, unknown>)) {
          const plain = unseal(raw as Sealed);
          if (plain === null) return null;
          try {
            return JSON.parse(plain) as unknown;
          } catch {
            return plain;
          }
        }
        return raw;
      },
      set: (key: string, val: unknown) => {
        extStorage.set(`__cred_${key}`, seal(JSON.stringify(val), true));
      },
      remove: (key: string) => extStorage.remove(`__cred_${key}`),
    },
    file: {
      read: (rel: string) => readFileSync(join(dir, normalize(rel).replace(/^\/+/, '')), 'utf8'),
      write: (rel: string, data: string | Buffer) => {
        const out = join(dir, normalize(rel).replace(/^\/+/, ''));
        mkdirSync(dirname(out), { recursive: true });
        writeFileSync(out, data);
        return out;
      },
      exists: (rel: string) => existsSync(join(dir, normalize(rel).replace(/^\/+/, ''))),
      delete: (rel: string) => rmSync(join(dir, normalize(rel).replace(/^\/+/, '')), { force: true }),
    },
    utils: {
      md5: (s: string) => crypto.createHash('md5').update(s).digest('hex'),
      sha256: (s: string) => crypto.createHash('sha256').update(s).digest('hex'),
      hmacSha256: (key: string, msg: string) => crypto.createHmac('sha256', key).update(msg).digest('hex'),
      base64Encode: (s: string) => Buffer.from(s, 'utf8').toString('base64'),
      base64Decode: (s: string) => Buffer.from(s, 'base64').toString('utf8'),
      base64UrlEncode: (s: string | Uint8Array) => Buffer.from(s).toString('base64url'),
      randomBytes: (n = 32) => crypto.randomBytes(n).toString('hex'),
      uuid: () => crypto.randomUUID(),
      randomUserAgent: () => {
        const major = 124 + Math.floor(Math.random() * 20);
        const build = 6200 + Math.floor(Math.random() * 1200);
        const patch = 100 + Math.floor(Math.random() * 190);
        return `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${major}.0.${build}.${patch} Safari/537.36`;
      },
    },
    URL,
    URLSearchParams,
    AbortController,
    AbortSignal,
    Headers,
    FormData,
    Request,
    Response,
    ReadableStream,
    TextEncoder,
    TextDecoder,
    Buffer,
    crypto: crypto.webcrypto,
    require: (modName: string): unknown => {
      const clean = modName.replace(/^node:/, '');
      switch (clean) {
        case 'crypto':
          return crypto;
        case 'path':
          return { join, dirname, normalize };
        case 'url':
          return { URL, URLSearchParams };
        case 'querystring':
          return querystring;
        case 'events':
          return { EventEmitter };
        case 'stream':
          return { Readable };
        case 'buffer':
          return { Buffer };
        case 'zlib':
          return zlib;
        case 'util':
          return { TextEncoder, TextDecoder };
        default:
          throw new Error(`Module '${modName}' is not available in the extension sandbox`);
      }
    },
    atob: (s: string) => Buffer.from(s, 'base64').toString('binary'),
    btoa: (s: string) => Buffer.from(s, 'binary').toString('base64'),
    setTimeout,
    clearTimeout,
    setInterval,
    clearInterval,
    setImmediate,
    clearImmediate,
    process: { env: {}, platform: process.platform, version: process.version },
  };
  sandbox.globalThis = sandbox;
  sandbox.global = sandbox;
  sandbox.self = sandbox;

  const context = vm.createContext(sandbox);
  let initError: string | null = null;
  try {
    vm.runInContext(code, context, { filename: `${id}/index.js`, timeout: 5_000 });
  } catch (error) {
    initError = error instanceof Error ? error.message : String(error);
    console.warn(`BitChord: extension "${id}" threw during init:`, error);
  }

  const rawModuleExports =
    moduleObj.exports && typeof moduleObj.exports === 'object' ? (moduleObj.exports as Record<string, unknown>) : {};
  const defaultExports =
    rawModuleExports.default && typeof rawModuleExports.default === 'object'
      ? (rawModuleExports.default as Record<string, unknown>)
      : {};
  const finalExports: Record<string, unknown> = { ...exportsObj, ...rawModuleExports, ...defaultExports };
  // Also copy top-level functions from VM context onto finalExports so resolveExtFn finds either pattern.
  for (const fnName of [
    'customSearch',
    'searchTracks',
    'search',
    'searchMusic',
    'checkAvailability',
    'getStreamUrl',
    'getDownloadUrl',
    'resolveStream',
    'downloadTrack',
    'download',
    'getTrackUrl',
    'getLyrics',
    'searchLyrics',
    'lyrics',
  ]) {
    if (typeof finalExports[fnName] !== 'function' && typeof sandbox[fnName] === 'function') {
      finalExports[fnName] = sandbox[fnName];
    }
  }

  const rawQualityOpts = Array.isArray(manifest.qualityOptions) ? manifest.qualityOptions : [];
  const qualityOptions: SflxQualityOption[] = rawQualityOpts
    .filter((q): q is Record<string, unknown> => !!q && typeof q === 'object')
    .map((q) => ({ value: String(q.id ?? q.value ?? ''), label: String(q.label ?? q.name ?? q.id ?? q.value ?? '') }))
    .filter((q) => q.value);

  const pkg: SflxInstalledPackage = {
    id,
    name: String(manifest.displayName ?? manifest.display_name ?? manifest.name ?? id),
    version: String(manifest.version ?? '1.0.0'),
    dir,
    manifest,
    qualityOptions,
    baseUrl: `http://bitchord-ext.local/ext/${encodeURIComponent(id)}`,
  };
  const entry: LoadedExtension = { pkg, exportsObj: finalExports, storage: extStorage, localFiles: new Map(), initError };
  loadedExtensions.set(id, entry);
  return entry;
}

function normalizeExtTrack(raw: unknown): Record<string, unknown> | null {
  if (!raw || typeof raw !== 'object') return null;
  const t = raw as Record<string, unknown>;
  const id = String(t.id ?? t.trackId ?? t.track_id ?? t.isrc ?? '');
  const title = String(t.title ?? t.name ?? '');
  if (!id || !title) return null;
  const artist =
    typeof t.artist === 'string'
      ? t.artist
      : Array.isArray(t.artists)
        ? t.artists.map((a) => (typeof a === 'string' ? a : (a as Record<string, unknown>)?.name ?? '')).filter(Boolean).join(', ')
        : String(t.artistName ?? t.artist_name ?? '');
  let duration: number | null = null;
  const rawDur = t.duration ?? t.durationSec ?? t.duration_sec;
  if (typeof rawDur === 'string' && /^\d{1,2}:\d{2}(:\d{2})?$/.test(rawDur.trim())) {
    const segs = rawDur.trim().split(':').map(Number);
    duration = segs.reduce((acc, n) => acc * 60 + n, 0);
  } else if (rawDur !== undefined && rawDur !== null && rawDur !== '') {
    let d = Number(rawDur);
    if (Number.isFinite(d) && d > 14_400) d = d / 1000;
    if (Number.isFinite(d) && d > 0) duration = Math.round(d);
  } else {
    const ms = Number(t.durationMs ?? t.duration_ms ?? 0);
    if (Number.isFinite(ms) && ms > 0) duration = Math.round(ms / 1000);
  }
  return {
    id,
    title,
    artist,
    album: String(t.album ?? t.albumName ?? t.album_name ?? ''),
    duration,
    artworkURL: t.artworkURL ?? t.artworkUrl ?? t.artwork ?? t.coverUrl ?? t.cover ?? t.thumbnail ?? null,
    format: String(t.format ?? t.audioFormat ?? ''),
    audioQuality: String(t.audioQuality ?? t.quality ?? ''),
    streamURL: t.streamURL ?? t.streamUrl ?? t.url ?? null,
    isrc: t.isrc ?? null,
  };
}

function resolveExtFn(ext: LoadedExtension, names: string[]): ((...args: unknown[]) => unknown) | null {
  for (const name of names) {
    const fn = ext.exportsObj[name];
    if (typeof fn === 'function') return fn.bind(ext.exportsObj) as (...args: unknown[]) => unknown;
  }
  return null;
}

async function handleLocalExtFetch(url: URL): Promise<AddonFetchResult> {
  await restoreInstalledPackages();
  const jsonReply = (status: number, body: unknown): AddonFetchResult => ({
    status,
    headers: { 'content-type': 'application/json; charset=utf-8' },
    body: JSON.stringify(body),
    bodyEncoding: 'text',
    url: url.toString(),
    authed: false,
  });

  const parts = url.pathname.split('/').filter(Boolean);
  if (parts[0] !== 'ext' || !parts[1]) return jsonReply(404, { error: 'Not found' });
  const ext = loadedExtensions.get(decodeURIComponent(parts[1]));
  if (!ext) return jsonReply(404, { error: 'Extension not installed' });
  const route = parts[2] ?? '';

  try {
    if (route === 'manifest.json') {
      if (ext.initError) return jsonReply(500, { error: `Extension failed to load: ${ext.initError}` });
      const searchFn = resolveExtFn(ext, ['customSearch', 'searchTracks', 'search', 'searchMusic']);
      if (!searchFn) return jsonReply(500, { error: 'Extension exposes no search handler' });
      const manifestSettings = Array.isArray(ext.pkg.manifest.settings) ? [...ext.pkg.manifest.settings] : [];
      const hasQualitySetting = manifestSettings.some(
        (s) => s && typeof s === 'object' && String((s as Record<string, unknown>).key ?? (s as Record<string, unknown>).id) === 'quality',
      );
      const settings = [
        ...manifestSettings,
        ...(!hasQualitySetting && ext.pkg.qualityOptions.length
          ? [{ key: 'quality', default: ext.pkg.qualityOptions[0]!.value, options: ext.pkg.qualityOptions }]
          : []),
      ];
      const resources = ['search'];
      if (resolveExtFn(ext, ['getStreamUrl', 'getDownloadUrl', 'resolveStream', 'downloadTrack', 'download', 'getTrackUrl'])) {
        resources.push('stream');
      }
      if (resolveExtFn(ext, ['getLyrics', 'searchLyrics', 'lyrics'])) resources.push('lyrics');
      if (resolveExtFn(ext, ['getAlbum', 'getArtist', 'getPlaylist', 'enrichTrack', 'homeFeed'])) resources.push('metadata');
      return jsonReply(200, {
        id: ext.pkg.id,
        name: ext.pkg.name,
        version: ext.pkg.version,
        resources,
        settings,
        allowDownloads: true,
        bitchordAuth: false,
      });
    }
    if (route === 'search') {
      const q = url.searchParams.get('q') ?? '';
      const title = url.searchParams.get('title') ?? '';
      const artist = url.searchParams.get('artist') ?? '';
      const quality = url.searchParams.get('quality') ?? 'LOSSLESS';
      const searchStr = q || `${title} ${artist}`.trim();
      const fn = resolveExtFn(ext, ['customSearch', 'searchTracks', 'search', 'searchMusic']);
      if (!fn) return jsonReply(200, { tracks: [] });
      const extractList = (res: unknown): unknown[] => {
        if (Array.isArray(res)) return res;
        if (res && typeof res === 'object') {
          const obj = res as Record<string, unknown>;
          const arr = obj.tracks ?? obj.items ?? obj.results ?? obj.songs ?? obj.data;
          if (Array.isArray(arr)) return arr;
          if (arr && typeof arr === 'object') {
            const inner = arr as Record<string, unknown>;
            const nested = inner.tracks ?? inner.items ?? inner.results ?? inner.songs;
            if (Array.isArray(nested)) return nested;
          }
        }
        return [];
      };
      const searchAttempts: Array<() => unknown> = [
        () => fn(searchStr, 20, 0),
        () => fn(searchStr, 0, 20),
        () => fn(searchStr, { limit: 20, offset: 0 }),
        ...(title && artist ? [() => fn(title, artist)] : []),
        () => fn({ query: searchStr, q: searchStr, title, artist, quality, offset: 0, limit: 20 }),
      ];
      let list: unknown[] = [];
      for (const attempt of searchAttempts) {
        try {
          const raw = await Promise.resolve(attempt());
          list = extractList(raw);
          if (list.length > 0) break;
        } catch {
          // try next signature
        }
      }
      const tracks: Record<string, unknown>[] = [];
      for (const item of list) {
        const norm = normalizeExtTrack(item);
        if (norm) {
          ext.localFiles.set(`track:${String(norm.id)}`, JSON.stringify(item));
          tracks.push(norm);
        }
      }
      return jsonReply(200, { tracks });
    }
    if (route === 'stream' && parts[3]) {
      const trackId = decodeURIComponent(parts[3]);
      const quality = url.searchParams.get('quality') ?? 'LOSSLESS';
      const isrcParam = url.searchParams.get('isrc');
      const durationParam = Number(url.searchParams.get('durationSec'));
      let cachedTrack: Record<string, unknown> | null = null;
      const rawCached = ext.localFiles.get(`track:${trackId}`);
      if (rawCached) {
        try {
          cachedTrack = JSON.parse(rawCached) as Record<string, unknown>;
        } catch {
          cachedTrack = null;
        }
      }
      const dlDir = join(app.getPath('temp'), 'bitchord-ext-dl', sanitizeExtId(ext.pkg.id), crypto.randomUUID());
      mkdirSync(dlDir, { recursive: true });
      const defaultOutPath = join(dlDir, `${sanitizeExtId(trackId)}.flac`);
      const trackArg: Record<string, unknown> = { ...(cachedTrack ?? { id: trackId, trackId }) };
      if (isrcParam && !trackArg.isrc) trackArg.isrc = isrcParam;
      if (Number.isFinite(durationParam) && durationParam > 0 && !trackArg.duration && !trackArg.durationSec) {
        trackArg.duration = durationParam;
        trackArg.durationSec = durationParam;
        trackArg.durationMs = Math.round(durationParam * 1000);
        trackArg.duration_ms = trackArg.durationMs;
      }
      const checkFn = resolveExtFn(ext, ['checkAvailability']);
      if (checkFn) {
        try {
          const avail = await Promise.resolve(checkFn(trackArg, quality));
          if (avail === false || (avail && typeof avail === 'object' && (avail as Record<string, unknown>).available === false)) {
            return jsonReply(404, { error: 'Track not available on this extension' });
          }
        } catch {
          // Some extensions expect a full track object in checkAvailability; proceed to stream resolver.
        }
      }
      const fn = resolveExtFn(ext, ['getStreamUrl', 'getDownloadUrl', 'resolveStream', 'downloadTrack', 'download', 'getTrackUrl']);
      if (!fn) return jsonReply(404, { error: 'Extension does not expose a stream/download resolver' });

      const parseStreamObj = (res: unknown): Record<string, unknown> | null => {
        if (typeof res === 'string' && res.trim()) return { url: res.trim(), quality };
        if (res && typeof res === 'object') {
          const raw = res as Record<string, unknown>;
          const nestedData = raw.data && typeof raw.data === 'object' && !Array.isArray(raw.data) ? (raw.data as Record<string, unknown>) : null;
          const obj = nestedData ? { ...raw, ...nestedData } : raw;
          const firstInUrls = Array.isArray(obj.urls) && typeof obj.urls[0] === 'string' ? obj.urls[0] : '';
          let streamUrl = String(obj.url ?? obj.streamUrl ?? obj.streamURL ?? obj.downloadUrl ?? obj.download_url ?? obj.link ?? firstInUrls ?? '');
          const filePath = typeof obj.filePath === 'string' ? obj.filePath : typeof obj.path === 'string' ? obj.path : '';
          if (!streamUrl && filePath && existsSync(filePath)) {
            streamUrl = `http://bitchord-ext.local/ext/${encodeURIComponent(ext.pkg.id)}/file?p=${encodeURIComponent(filePath)}`;
          }
          const inlineManifest = typeof obj.manifest === 'string' && obj.manifest.trim() ? obj.manifest : null;
          if (!streamUrl && inlineManifest) {
            const manifestKey = `manifest:${crypto.randomUUID()}`;
            ext.localFiles.set(manifestKey, inlineManifest);
            streamUrl = `http://bitchord-ext.local/ext/${encodeURIComponent(ext.pkg.id)}/manifest?k=${encodeURIComponent(manifestKey)}`;
          }
          if (streamUrl) {
            return {
              url: streamUrl,
              format: obj.format ?? obj.container ?? '',
              codec: obj.codec ?? obj.fileCodec ?? null,
              container: obj.container ?? obj.containerFormat ?? null,
              manifest: inlineManifest ? null : (obj.manifest ?? null),
              mediaType:
                obj.mediaType ??
                (inlineManifest?.trimStart().startsWith('<')
                  ? 'application/dash+xml'
                  : inlineManifest?.includes('#EXTM3U')
                    ? 'application/vnd.apple.mpegurl'
                    : null),
              encrypted: obj.encrypted ?? false,
              headers: obj.headers ?? null,
              atmos: obj.atmos ?? false,
              quality: obj.quality ?? obj.audioQuality ?? quality,
              sampleRate: obj.sampleRate ?? obj.sample_rate ?? null,
              bitDepth: obj.bitDepth ?? obj.bit_depth ?? null,
              bitrate: obj.bitrate ?? null,
              mimeType: obj.mimeType ?? obj.mime_type ?? null,
              error: obj.error ?? null,
            };
          }
        }
        // Fallback: if the extension wrote an audio file into dlDir without returning its path.
        const written = readdirSync(dlDir).find((f) => /\.(flac|alac|m4a|mp3|wav|ogg|opus|dsf|dff|wv|ape)$/i.test(f));
        if (written) {
          const full = join(dlDir, written);
          const extFmt = written.split('.').pop()?.toLowerCase() ?? '';
          return {
            url: `http://bitchord-ext.local/ext/${encodeURIComponent(ext.pkg.id)}/file?p=${encodeURIComponent(full)}`,
            format: extFmt,
            quality,
          };
        }
        return null;
      };

      const richArg = { ...trackArg, id: trackId, trackId, quality, outputDir: dlDir, outputPath: defaultOutPath };
      const attempts: Array<() => unknown> = [
        () => fn(trackId, quality),
        () => fn(trackArg, quality),
        () => fn(richArg),
        () => fn(trackArg, dlDir, quality),
      ];
      let lastErr: unknown = null;
      for (const invoke of attempts) {
        try {
          const res = await Promise.resolve(invoke());
          const parsed = parseStreamObj(res);
          if (parsed) return jsonReply(200, parsed);
        } catch (err) {
          lastErr = err;
        }
      }
      if (lastErr) {
        const msg = lastErr instanceof Error ? lastErr.message : String(lastErr);
        console.warn(`[ext:${ext.pkg.id}] stream miss for ${trackId}: ${msg}`);
        return jsonReply(404, { error: msg });
      }
      return jsonReply(404, { error: 'No stream returned by extension' });
    }
    if (route === 'manifest') {
      const k = url.searchParams.get('k') ?? '';
      const raw = ext.localFiles.get(k);
      if (!raw) return jsonReply(404, { error: 'Manifest not found' });
      const ct = raw.trimStart().startsWith('<') ? 'application/dash+xml' : 'application/vnd.apple.mpegurl';
      return {
        status: 200,
        headers: { 'content-type': ct },
        body: raw,
        bodyEncoding: 'text',
        url: url.toString(),
        authed: false,
      };
    }
    if (route === 'lyrics') {
      const fn = resolveExtFn(ext, ['getLyrics', 'searchLyrics', 'lyrics']);
      if (!fn) return jsonReply(404, { error: 'No lyrics handler' });
      return jsonReply(200, (await Promise.resolve(fn({ title: url.searchParams.get('title') ?? '', artist: url.searchParams.get('artist') ?? '' }))) ?? {});
    }
    return jsonReply(404, { error: 'Unknown extension endpoint' });
  } catch (error) {
    return jsonReply(500, { error: error instanceof Error ? error.message : String(error) });
  }
}

async function installSflxPackage(params: BridgeRequest<'addon.installPackage'>['params']): Promise<SflxInstalledPackage> {
  if (params.runtime === 'python') {
    throw new Error(`${params.name} requires the Python runtime and cannot run in the JS extension host.`);
  }
  let archiveBuf: Buffer;
  if (params.archiveBase64) {
    archiveBuf = Buffer.from(params.archiveBase64, 'base64');
  } else if (params.downloadUrl) {
    const res = await net.fetch(params.downloadUrl, { credentials: 'omit', signal: AbortSignal.timeout(30_000) });
    if (!res.ok) throw new Error(`HTTP ${res.status} downloading ${params.name}`);
    archiveBuf = Buffer.from(await res.arrayBuffer());
  } else {
    throw new Error('Missing downloadUrl or archiveBase64 for extension package');
  }
  if (params.sha256) {
    const digest = crypto.createHash('sha256').update(archiveBuf).digest('hex');
    if (digest.toLowerCase() !== params.sha256.trim().toLowerCase()) {
      throw new Error(`SHA-256 verification failed for ${params.name}`);
    }
  }
  const entries = extractZipEntries(archiveBuf);
  const manifestBuf = entries.get('manifest.json');
  const indexBuf = entries.get('index.js') ?? entries.get('main.js');
  if (!manifestBuf) throw new Error(`${params.name} archive must contain manifest.json`);
  if (!indexBuf) {
    if (entries.has('main.py') || entries.has('__init__.py')) {
      throw new Error(`${params.name} is a Python-only extension and requires the Python runtime.`);
    }
    throw new Error(`${params.name} archive must contain index.js`);
  }
  const manifestJson = JSON.parse(manifestBuf.toString('utf8')) as Record<string, unknown>;
  const safeId = sanitizeExtId(String(manifestJson.id ?? manifestJson.name ?? params.id));
  const dir = join(extensionsRoot(), safeId);
  mkdirSync(dir, { recursive: true });
  for (const [relPath, content] of entries) {
    const outPath = join(dir, relPath);
    mkdirSync(dirname(outPath), { recursive: true });
    writeFileSync(outPath, content);
  }
  return loadExtensionFromDir(safeId, dir).pkg;
}

function uninstallSflxPackage(id: string): boolean {
  const safeId = sanitizeExtId(id);
  loadedExtensions.delete(safeId);
  const dir = join(extensionsRoot(), safeId);
  if (existsSync(dir)) {
    rmSync(dir, { recursive: true, force: true });
    return true;
  }
  return false;
}

function listSflxPackages() {
  return [...loadedExtensions.values()].map((e) => ({
    id: e.pkg.id,
    name: e.pkg.name,
    version: e.pkg.version,
    baseUrl: e.pkg.baseUrl,
    running: true,
  }));
}

async function getSflxPackageSettings(id: string) {
  await restoreInstalledPackages();
  const safeId = sanitizeExtId(id);
  const ext = loadedExtensions.get(safeId);
  if (!ext) throw new Error(`Extension "${id}" is not installed`);
  const rawSettings = Array.isArray(ext.pkg.manifest.settings) ? ext.pkg.manifest.settings : [];
  const schema = rawSettings
    .filter((s): s is Record<string, unknown> => !!s && typeof s === 'object' && typeof (s.key ?? s.id) === 'string')
    .map((s) => {
      const key = String(s.key ?? s.id);
      const rawOpts = Array.isArray(s.options) ? s.options : [];
      const options = rawOpts
        .map((o) =>
          typeof o === 'string'
            ? { value: o, label: o }
            : o && typeof o === 'object'
              ? { value: String((o as Record<string, unknown>).value ?? (o as Record<string, unknown>).id ?? ''), label: String((o as Record<string, unknown>).label ?? (o as Record<string, unknown>).name ?? (o as Record<string, unknown>).value ?? '') }
              : null,
        )
        .filter((o): o is { value: string; label: string } => !!o && !!o.value);
      return {
        key,
        label: String(s.label ?? s.name ?? key),
        type: String(s.type ?? (s.secret ? 'password' : options.length > 0 ? 'select' : 'string')),
        description: typeof s.description === 'string' ? s.description : undefined,
        secret: s.secret === true || s.type === 'password',
        defaultValue: s.default ?? s.defaultValue,
        options: options.length > 0 ? options : undefined,
      };
    });
  return {
    schema,
    values: ext.storage.getAll(),
  };
}

async function saveSflxPackageSettings(id: string, values: Record<string, unknown>) {
  await restoreInstalledPackages();
  const safeId = sanitizeExtId(id);
  const ext = loadedExtensions.get(safeId);
  if (!ext) throw new Error(`Extension "${id}" is not installed`);
  for (const [k, v] of Object.entries(values ?? {})) {
    if (v === '' || v === null || v === undefined) ext.storage.remove(k);
    else ext.storage.set(k, v);
  }
}

function restoreInstalledPackages(): Promise<void> {
  packagesRestored ??= (async () => {
    const root = extensionsRoot();
    if (!existsSync(root)) return;
    for (const name of readdirSync(root)) {
      const dir = join(root, name);
      try {
        if (statSync(dir).isDirectory() && existsSync(join(dir, 'manifest.json'))) {
          loadExtensionFromDir(name, dir);
        }
      } catch (error) {
        console.warn(`BitChord: failed to restore extension "${name}":`, error);
      }
    }
  })();
  return packagesRestored;
}

export function serveAddonMedia(pageOrigin: string): void {
  restoreSession();
  void restoreInstalledPackages();
  protocol.handle(MEDIA_SCHEME, async (request) => {
    // Only the player's own page: a sign-in window shares this session.
    const origin = request.headers.get('origin');
    if (origin && origin !== pageOrigin) return new Response(null, { status: 403 });
    const cors = { 'Access-Control-Allow-Origin': origin ?? pageOrigin, 'Access-Control-Expose-Headers': EXPOSED, Vary: 'Origin' };
    if (request.method === 'OPTIONS') {
      return new Response(null, {
        status: 204,
        headers: { ...cors, 'Access-Control-Allow-Methods': 'GET, HEAD', 'Access-Control-Allow-Headers': 'Range' },
      });
    }
    if (request.method !== 'GET' && request.method !== 'HEAD') return new Response(null, { status: 405, headers: cors });
    const source = new URL(request.url);
    const useHttp = source.searchParams.get('_bc_scheme') === 'http';
    const basicAuth = source.searchParams.get('_bc_auth');
    const hdrsRaw = source.searchParams.get('_bc_hdrs');
    const transcodeMode = source.searchParams.get('_bc_transcode');
    source.searchParams.delete('_bc_scheme');
    source.searchParams.delete('_bc_auth');
    source.searchParams.delete('_bc_hdrs');
    source.searchParams.delete('_bc_transcode');

    if (source.host === 'bitchord-ext.local' && source.pathname.endsWith('/manifest')) {
      await restoreInstalledPackages();
      const parts = source.pathname.split('/').filter(Boolean);
      const ext = parts[1] ? loadedExtensions.get(decodeURIComponent(parts[1])) : undefined;
      const k = source.searchParams.get('k') ?? '';
      const raw = ext?.localFiles.get(k);
      if (!raw) return new Response(null, { status: 404, headers: cors });
      const ct = raw.trimStart().startsWith('<') ? 'application/dash+xml' : 'application/vnd.apple.mpegurl';
      return new Response(request.method === 'HEAD' ? null : raw, {
        status: 200,
        headers: { ...cors, 'Content-Type': ct },
      });
    }

    if (source.host === 'bitchord-ext.local' && source.pathname.endsWith('/file')) {
      const filePath = source.searchParams.get('p');
      if (!filePath || !existsSync(filePath)) return new Response(null, { status: 404, headers: cors });
      try {
        const extLower = filePath.toLowerCase();
        const needsTranscode = transcodeMode === 'flac' || /\.(dsf|dff|wv|ape|wma)$/.test(extLower);
        if (needsTranscode) {
          if (request.method === 'HEAD') {
            return new Response(null, { status: 200, headers: { ...cors, 'Content-Type': 'audio/flac' } });
          }
          const proc = spawnFfmpegFlacStream(filePath);
          if (proc) {
            const webStream = Readable.toWeb(proc.stdout) as ReadableStream;
            return new Response(webStream, { status: 200, headers: { ...cors, 'Content-Type': 'audio/flac' } });
          }
        }
        const st = statSync(filePath);
        const total = st.size;
        const ct = extLower.endsWith('.flac') ? 'audio/flac' : extLower.endsWith('.wav') ? 'audio/wav' : extLower.endsWith('.m4a') ? 'audio/mp4' : extLower.endsWith('.ogg') ? 'audio/ogg' : 'audio/mpeg';
        const rangeHdr = request.headers.get('range');
        if (rangeHdr) {
          const m = /bytes=(\d+)-(\d*)/.exec(rangeHdr);
          if (m) {
            const start = Number(m[1]);
            const end = m[2] ? Math.min(Number(m[2]), total - 1) : total - 1;
            const len = Math.max(0, end - start + 1);
            const stream = request.method === 'HEAD' ? null : (Readable.toWeb(createReadStream(filePath, { start, end })) as ReadableStream);
            return new Response(stream, {
              status: 206,
              headers: {
                ...cors,
                'Content-Type': ct,
                'Accept-Ranges': 'bytes',
                'Content-Range': `bytes ${start}-${end}/${total}`,
                'Content-Length': String(len),
              },
            });
          }
        }
        const stream = request.method === 'HEAD' ? null : (Readable.toWeb(createReadStream(filePath)) as ReadableStream);
        return new Response(stream, {
          status: 200,
          headers: { ...cors, 'Content-Type': ct, 'Accept-Ranges': 'bytes', 'Content-Length': String(total) },
        });
      } catch {
        return new Response(null, { status: 500, headers: cors });
      }
    }

    const target = `${useHttp ? 'http' : 'https'}://${source.host}${source.pathname}${source.search}`;
    const headers: Record<string, string> = { 'User-Agent': USER_AGENT() };
    if (hdrsRaw) {
      try {
        const extra = JSON.parse(Buffer.from(hdrsRaw, 'base64url').toString('utf8')) as Record<string, string>;
        for (const [k, v] of Object.entries(extra)) {
          if (typeof v === 'string' && !/^(host|origin|referer|cookie|content-length)$/i.test(k)) {
            headers[k] = v;
          }
        }
      } catch {
        // Ignore malformed custom header payload.
      }
    }
    if (basicAuth) headers.Authorization = `Basic ${basicAuth}`;
    if (transcodeMode === 'flac') {
      if (request.method === 'HEAD') {
        return new Response(null, { status: 200, headers: { ...cors, 'Content-Type': 'audio/flac' } });
      }
      const proc = spawnFfmpegFlacStream(target, headers);
      if (proc) {
        const webStream = Readable.toWeb(proc.stdout) as ReadableStream;
        return new Response(webStream, { status: 200, headers: { ...cors, 'Content-Type': 'audio/flac' } });
      }
    }
    for (const name of FORWARDED) {
      const value = request.headers.get(name);
      if (value) headers[name] = value;
    }
    try {
      const upstream = await net.fetch(target, { method: request.method, headers, credentials: 'omit', bypassCustomProtocolHandlers: true });
      const out = new Headers();
      // net.fetch hands back the body decoded, so a compressed answer's length no longer applies.
      const decoded = upstream.headers.has('content-encoding');
      upstream.headers.forEach((value, key) => {
        if (/^(set-cookie|access-control-|content-encoding$|transfer-encoding$)/i.test(key)) return;
        if (decoded && /^content-length$/i.test(key)) return;
        out.set(key, value);
      });
      for (const [key, value] of Object.entries(cors)) out.set(key, value);
      return new Response(request.method === 'HEAD' ? null : upstream.body, { status: upstream.status, statusText: upstream.statusText, headers: out });
    } catch (error) {
      console.warn(`BitChord: addon media fetch failed for ${source.host}`, error);
      return new Response(null, { status: 502, headers: cors });
    }
  });
}
