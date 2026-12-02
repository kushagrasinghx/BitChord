import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

let musicDir = '';
const cookieJar = new Map<string, Electron.CookiesSetDetails>();

vi.mock('electron', () => ({
  app: {
    getPath: (name: string) => {
      if (name === 'music') return musicDir;
      return musicDir;
    },
  },
  session: {
    defaultSession: {
      cookies: {
        get: async ({ url, name }: { url?: string; name?: string }) => {
          const all = [...cookieJar.values()].map((c) => ({
            name: c.name,
            value: c.value ?? '',
            domain: c.domain ?? new URL(c.url).hostname,
            path: c.path ?? '/',
            secure: c.secure ?? true,
            httpOnly: c.httpOnly ?? false,
            hostOnly: !c.domain,
            expirationDate: c.expirationDate,
            sameSite: c.sameSite ?? 'unspecified',
          }));
          return all.filter((c) => {
            if (name && c.name !== name) return false;
            if (url) {
              const host = new URL(url).hostname;
              const dom = c.domain.replace(/^\./, '');
              return host === dom || host.endsWith(`.${dom}`);
            }
            return true;
          });
        },
        set: async (details: Electron.CookiesSetDetails) => {
          cookieJar.set(`${details.name}|${details.domain ?? details.url}`, details);
        },
        on: () => {},
      },
    },
  },
}));

const {
  readYtAuthPrefs,
  restoreYtCookies,
  setDetailsForCookie,
  writeYtAuthCookies,
  writeYtAuthMeta,
} = await import('./ytSession');

beforeEach(() => {
  musicDir = mkdtempSync(join(tmpdir(), 'bitchord-ytsession-'));
  cookieJar.clear();
});

afterEach(() => {
  rmSync(musicDir, { recursive: true, force: true });
});

describe('ytSession', () => {
  it('stores cookies and yt-auth metadata together in config/yt-auth.json', () => {
    writeYtAuthCookies([
      {
        name: 'SAPISID',
        value: 'secret-sapisid',
        domain: '.youtube.com',
        path: '/',
        secure: true,
        httpOnly: false,
        hostOnly: false,
      },
      {
        name: 'unrelated',
        value: 'ignored',
        domain: '.example.com',
        path: '/',
        secure: true,
        httpOnly: false,
        hostOnly: false,
      },
    ]);

    writeYtAuthMeta({
      prefs: { connected: true, selectedChannelId: '0:own' },
      auth: {
        browserSignedIn: true,
        connected: true,
        signedIn: true,
        accounts: [],
        active: { id: '0:own', name: 'Test User', handle: '@test', avatarUrl: null, brand: false, authUser: '0' },
        problem: null,
      },
    });

    // Updating cookies later preserves prefs and auth metadata.
    writeYtAuthCookies([
      {
        name: 'SAPISID',
        value: 'updated-sapisid',
        domain: '.youtube.com',
        path: '/',
        secure: true,
        httpOnly: false,
        hostOnly: false,
      },
    ]);

    const file = join(musicDir, 'BitChord', 'config', 'yt-auth.json');
    const saved = JSON.parse(readFileSync(file, 'utf8'));
    expect(saved.cookies).toHaveLength(1);
    expect(saved.cookies[0].value).toBe('updated-sapisid');
    expect(readYtAuthPrefs()).toEqual({ connected: true, selectedChannelId: '0:own' });
    expect(saved.auth.activeName).toBe('Test User');
  });

  it('restores saved cookies into the session when signing cookie is absent', async () => {
    writeYtAuthCookies([
      {
        name: 'SAPISID',
        value: 'restored-val',
        domain: '.youtube.com',
        path: '/',
        secure: true,
        httpOnly: false,
        hostOnly: false,
      },
      {
        name: '__Host-GAPS',
        value: 'gaps-val',
        domain: 'accounts.google.com',
        path: '/ignored',
        secure: false,
        httpOnly: true,
        hostOnly: true,
      },
    ]);

    const restored = await restoreYtCookies();
    expect(restored).toBe(2);
    expect(cookieJar.get('SAPISID|.youtube.com')?.value).toBe('restored-val');

    const hostDetails = setDetailsForCookie({
      name: '__Host-GAPS',
      value: 'gaps-val',
      domain: 'accounts.google.com',
      path: '/ignored',
      secure: false,
      httpOnly: true,
      hostOnly: true,
    });
    expect(hostDetails.domain).toBeUndefined();
    expect(hostDetails.path).toBe('/');
    expect(hostDetails.secure).toBe(true);
  });
});
