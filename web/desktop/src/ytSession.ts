import type { YtAuthState } from '@bitchord/shared/bridge';
import { session } from 'electron';
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { appRoot } from './appPaths';

/**
 * TEMPORARY: a copy of the YouTube/Google session cookies and yt-auth state in
 * the app's config folder (config/yt-auth.json), so a sign-in captured from an
 * external browser survives a restart even when Chromium treats the injected
 * cookies as session cookies.
 *
 * The file holds live Google session cookies. Treat it like a password: it is
 * plain JSON in the user's Music folder, which is why this is a stopgap rather
 * than the final sign-in design.
 */

export type SavedSameSite = 'unspecified' | 'no_restriction' | 'lax' | 'strict';

export interface SavedCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  secure: boolean;
  httpOnly: boolean;
  hostOnly: boolean;
  /** Seconds since the epoch; absent for a session cookie (restored as long-lived). */
  expirationDate?: number;
  sameSite?: SavedSameSite;
}

export interface SavedYtAuthPrefs {
  connected: boolean;
  selectedChannelId: string | null;
}

export interface SavedYtAuthSummary {
  signedIn: boolean;
  connected: boolean;
  activeId: string | null;
  activeName: string | null;
  authUser: string | null;
}

interface SavedYtAuth {
  savedAt: number;
  cookies: SavedCookie[];
  prefs?: SavedYtAuthPrefs;
  auth?: SavedYtAuthSummary | null;
}

/** How long a session cookie is kept when it's written back. */
const COOKIE_LIFETIME_SEC = 400 * 24 * 60 * 60;

/** Where a cookie's auth lives. Reading all three catches host-only and domain cookies. */
const COOKIE_URLS = ['https://music.youtube.com/', 'https://www.youtube.com/', 'https://accounts.google.com/'];

/** The cookies that carry the session (ytAuth.ts's SIGNING_COOKIES). */
const SIGNING_COOKIES = ['SAPISID', '__Secure-3PAPISID', '__Secure-1PAPISID'];

let pendingWrite: ReturnType<typeof setTimeout> | undefined;
let latestAuthFile: SavedYtAuth | null = null;

function authFile(): string {
  return join(appRoot(), 'config', 'yt-auth.json');
}

function isYtDomain(domain: string | undefined): boolean {
  return !!domain && /(^|\.)(youtube\.com|google\.com)$/.test(domain.replace(/^\./, ''));
}

function isYtCookie(cookie: Pick<SavedCookie, 'domain'>): boolean {
  return isYtDomain(cookie.domain);
}

function readFile(): SavedYtAuth | null {
  try {
    const parsed = JSON.parse(readFileSync(authFile(), 'utf8')) as Partial<SavedYtAuth>;
    if (!Array.isArray(parsed.cookies)) return null;
    return {
      savedAt: Number(parsed.savedAt) || 0,
      cookies: parsed.cookies.filter((c) => c?.name && c.value && isYtCookie(c)),
      ...(parsed.prefs && typeof parsed.prefs === 'object'
        ? {
            prefs: {
              connected: parsed.prefs.connected !== false,
              selectedChannelId: typeof parsed.prefs.selectedChannelId === 'string' ? parsed.prefs.selectedChannelId : null,
            },
          }
        : {}),
      ...(parsed.auth !== undefined ? { auth: parsed.auth } : {}),
    };
  } catch {
    return null;
  }
}

function writeFile(data: SavedYtAuth): void {
  latestAuthFile = data;
  const file = authFile();
  mkdirSync(dirname(file), { recursive: true });
  const temp = `${file}.tmp`;
  writeFileSync(temp, JSON.stringify(data, null, 2), { mode: 0o600 });
  renameSync(temp, file);
}

/** Writes the cookies captured by the sign-in flow, or by a cookie change, preserving saved yt-auth metadata. */
export function writeYtAuthCookies(cookies: SavedCookie[]): void {
  const seen = new Map<string, SavedCookie>();
  for (const cookie of cookies) {
    if (!cookie?.name || !cookie.value || !isYtCookie(cookie)) continue;
    seen.set(`${cookie.name}|${cookie.domain}|${cookie.path}`, cookie);
  }
  const existing = latestAuthFile ?? readFile();
  writeFile({
    savedAt: Date.now(),
    cookies: [...seen.values()],
    ...(existing?.prefs && { prefs: existing.prefs }),
    ...(existing?.auth !== undefined && { auth: existing.auth }),
  });
}

/** Reads the saved yt-auth preferences (`connected`, `selectedChannelId`) from config/yt-auth.json. */
export function readYtAuthPrefs(): SavedYtAuthPrefs | null {
  return (latestAuthFile ?? readFile())?.prefs ?? null;
}

/** Updates yt-auth preferences and/or active account summary in config/yt-auth.json. */
export function writeYtAuthMeta(meta: { prefs?: SavedYtAuthPrefs; auth?: YtAuthState | null }): void {
  try {
    const existing = latestAuthFile ?? readFile() ?? { savedAt: Date.now(), cookies: [] };
    const next: SavedYtAuth = {
      ...existing,
      savedAt: Date.now(),
      ...(meta.prefs !== undefined && { prefs: meta.prefs }),
      ...(meta.auth !== undefined && {
        auth: meta.auth
          ? {
              signedIn: meta.auth.signedIn,
              connected: meta.auth.connected,
              activeId: meta.auth.active?.id ?? null,
              activeName: meta.auth.active?.name ?? null,
              authUser: meta.auth.active?.authUser ?? null,
            }
          : null,
      }),
    };
    writeFile(next);
  } catch (error) {
    console.warn('BitChord: could not save YouTube auth metadata', error);
  }
}

/** Everything the app's session currently holds for YouTube and Google. */
export async function captureYtCookies(): Promise<SavedCookie[]> {
  const found = new Map<string, SavedCookie>();
  for (const url of COOKIE_URLS) {
    for (const cookie of await session.defaultSession.cookies.get({ url })) {
      const domain = cookie.domain ?? '';
      if (!isYtDomain(domain)) continue;
      const path = cookie.path || '/';
      found.set(`${cookie.name}|${domain}|${path}`, {
        name: cookie.name,
        value: cookie.value,
        domain,
        path,
        secure: cookie.secure ?? false,
        httpOnly: cookie.httpOnly ?? false,
        hostOnly: cookie.hostOnly ?? !domain.startsWith('.'),
        ...(cookie.expirationDate && { expirationDate: cookie.expirationDate }),
        sameSite: cookie.sameSite,
      });
    }
  }
  return [...found.values()];
}

export async function saveYtCookies(): Promise<void> {
  try {
    writeYtAuthCookies(await captureYtCookies());
  } catch (error) {
    console.warn('BitChord: could not save the YouTube session', error);
  }
}

/** True when the session already has a cookie the SAPISIDHASH can be signed over. */
async function hasSigningCookie(): Promise<boolean> {
  for (const name of SIGNING_COOKIES) {
    const [cookie] = await session.defaultSession.cookies.get({ url: 'https://music.youtube.com/', name }).catch(() => []);
    if (cookie?.value) return true;
  }
  return false;
}

export function setDetailsForCookie(cookie: SavedCookie): Electron.CookiesSetDetails {
  const host = cookie.domain.replace(/^\./, '');
  const isHostPrefix = cookie.name.startsWith('__Host-');
  const secure = cookie.secure || isHostPrefix || cookie.name.startsWith('__Secure-');
  return {
    url: `https://${host}/`,
    name: cookie.name,
    value: cookie.value,
    ...(cookie.hostOnly || isHostPrefix ? {} : { domain: cookie.domain.startsWith('.') ? cookie.domain : `.${cookie.domain}` }),
    path: isHostPrefix ? '/' : cookie.path || '/',
    secure,
    httpOnly: cookie.httpOnly,
    expirationDate:
      cookie.expirationDate && cookie.expirationDate > Date.now() / 1000
        ? cookie.expirationDate
        : Math.floor(Date.now() / 1000) + COOKIE_LIFETIME_SEC,
    ...(cookie.sameSite && { sameSite: cookie.sameSite }),
  };
}

/**
 * Puts the saved cookies back before the window opens. Chromium usually keeps
 * them itself; this is the fallback for a session that was lost (a fresh
 * profile, or cookies the sign-in flow injected without an expiry).
 */
export async function restoreYtCookies(): Promise<number> {
  const saved = readFile();
  if (await hasSigningCookie()) {
    // Session already holds cookies in Chromium; ensure config/yt-auth.json isn't empty.
    if (!saved?.cookies.length) await saveYtCookies();
    return 0;
  }
  if (!saved?.cookies.length) return 0;
  let restored = 0;
  for (const cookie of saved.cookies) {
    try {
      await session.defaultSession.cookies.set(setDetailsForCookie(cookie));
      restored++;
    } catch (error) {
      console.warn(`BitChord: could not restore the ${cookie.name} cookie`, error);
    }
  }
  if (restored) console.log(`BitChord: restored ${restored} YouTube cookies from config/yt-auth.json`);
  return restored;
}

/**
 * Keeps config/yt-auth.json in step with the session, so a cookie refreshed
 * during the run (or removed on sign-out) is what the next start restores.
 */
export function watchYtCookies(): void {
  session.defaultSession.cookies.on('changed', (_event, cookie) => {
    if (!isYtDomain(cookie.domain)) return;
    if (pendingWrite) clearTimeout(pendingWrite);
    pendingWrite = setTimeout(() => {
      pendingWrite = undefined;
      void saveYtCookies();
    }, 1000);
  });
}

/** Flushes any pending cookie save before quitting. */
export function flushYtCookies(): void {
  if (pendingWrite) {
    clearTimeout(pendingWrite);
    pendingWrite = undefined;
  }
  void saveYtCookies();
}
