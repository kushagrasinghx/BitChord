/**
 * Sign-in in the user's own default browser.
 *
 * YouTube Music and Spotify sessions are HttpOnly cookies, which no web page
 * (and no paste-a-code helper) can read. So BitChord starts the user's
 * installed browser itself — Chrome, Edge, Brave, Vivaldi, Opera (DevTools
 * protocol) or Firefox (WebDriver BiDi) — in a separate BitChord profile,
 * waits until the sign-in has produced the session cookie, copies the
 * cookies for that service into the app's own cookie jar, and closes it.
 *
 * Nothing leaves the machine: the browser is driven over 127.0.0.1 only.
 */
import { app, shell, type Session } from 'electron';
import { execFile, spawn, type ChildProcess } from 'node:child_process';
import { openLink } from './linkSignIn';
import { existsSync, mkdirSync } from 'node:fs';
import { createServer } from 'node:net';
import { join } from 'node:path';

export type Service = 'google' | 'spotify';

const SERVICES: Record<Service, { url: string; done: (c: RawCookie) => boolean; domains: RegExp }> = {
  google: {
    url: 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/',
    // SAPISID lands on youtube.com once the sign-in continues to YouTube Music.
    done: (c) => c.name === 'SAPISID' && /youtube\.com$/.test(c.domain),
    domains: /(^|\.)(google\.com|youtube\.com|google\.[a-z.]+)$/,
  },
  spotify: {
    url: 'https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F',
    done: (c) => c.name === 'sp_dc' && /spotify\.com$/.test(c.domain),
    domains: /(^|\.)spotify\.com$/,
  },
};

interface RawCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  secure: boolean;
  httpOnly: boolean;
  sameSite?: string;
  expires?: number;
}

type Kind = 'chromium' | 'firefox';
interface Browser {
  exe: string;
  kind: Kind;
  name: string;
}

// ---- Finding the browser -------------------------------------------------------------

function reg(key: string, value?: string): Promise<string | null> {
  return new Promise((resolve) => {
    const args = ['query', key, ...(value ? ['/v', value] : ['/ve'])];
    execFile('reg', args, { windowsHide: true }, (error, stdout) => {
      if (error) return resolve(null);
      const line = stdout.split(/\r?\n/).find((l) => /REG_(SZ|EXPAND_SZ)/.test(l));
      resolve(line ? line.replace(/^.*REG_(?:EXPAND_)?SZ\s+/, '').trim() : null);
    });
  });
}

function classify(exe: string): Browser | null {
  if (!exe || !existsSync(exe)) return null;
  const base = exe.toLowerCase().split(/[\\/]/).pop()!.replace(/\.exe$/, '');
  if (['firefox', 'librewolf', 'waterfox', 'firefox-esr'].includes(base)) return { exe, kind: 'firefox', name: 'Firefox' };
  const names: Record<string, string> = {
    chrome: 'Chrome',
    'google-chrome': 'Chrome',
    'google-chrome-stable': 'Chrome',
    msedge: 'Edge',
    'microsoft-edge': 'Edge',
    'microsoft-edge-stable': 'Edge',
    brave: 'Brave',
    'brave-browser': 'Brave',
    'brave-browser-stable': 'Brave',
    vivaldi: 'Vivaldi',
    'vivaldi-stable': 'Vivaldi',
    opera: 'Opera',
    launcher: 'Opera',
    chromium: 'Chromium',
    'chromium-browser': 'Chromium',
  };
  return names[base] ? { exe, kind: 'chromium', name: names[base]! } : null;
}

/** Where Linux keeps browser launchers: distro packages, Snap and Flatpak exports. */
const LINUX_BIN = ['/usr/bin', '/usr/local/bin', '/snap/bin', '/var/lib/flatpak/exports/bin', '/opt/google/chrome', '/opt/brave.com/brave'];
const LINUX_NAMES = [
  'brave-browser',
  'brave',
  'google-chrome',
  'google-chrome-stable',
  'chromium',
  'chromium-browser',
  'microsoft-edge',
  'microsoft-edge-stable',
  'vivaldi',
  'vivaldi-stable',
  'opera',
  'firefox',
];
const linuxFind = (name: string) => LINUX_BIN.map((dir) => join(dir, name)).find((p) => existsSync(p)) ?? '';

const KNOWN = () =>
  process.platform === 'linux'
    ? LINUX_NAMES.map(linuxFind).filter(Boolean)
    : [
  join(process.env.ProgramFiles ?? '', 'BraveSoftware/Brave-Browser/Application/brave.exe'),
  join(process.env.LOCALAPPDATA ?? '', 'BraveSoftware/Brave-Browser/Application/brave.exe'),
  join(process.env.ProgramFiles ?? '', 'Google/Chrome/Application/chrome.exe'),
  join(process.env.LOCALAPPDATA ?? '', 'Google/Chrome/Application/chrome.exe'),
  join(process.env['ProgramFiles(x86)'] ?? '', 'Microsoft/Edge/Application/msedge.exe'),
  join(process.env.ProgramFiles ?? '', 'Microsoft/Edge/Application/msedge.exe'),
  join(process.env.LOCALAPPDATA ?? '', 'Vivaldi/Application/vivaldi.exe'),
  join(process.env.LOCALAPPDATA ?? '', 'Programs/Opera/opera.exe'),
      join(process.env.ProgramFiles ?? '', 'Mozilla Firefox/firefox.exe'),
    ];

export interface BrowserChoice {
  id: string;
  name: string;
  isDefault: boolean;
}

/** Every browser BitChord can sign in with, the default first. */
export async function listBrowsers(): Promise<BrowserChoice[]> {
  const def = await defaultBrowser();
  const seen = new Set<string>();
  const out: BrowserChoice[] = [];
  // First: the profile they use every day, with their accounts already in it.
  if (def?.kind === 'chromium') out.push({ id: 'main', name: `My ${def.name} profile`, isDefault: true });
  for (const b of [def, ...KNOWN().map(classify)]) {
    if (!b || seen.has(b.name)) continue;
    seen.add(b.name);
    out.push({ id: b.exe, name: b.kind === 'chromium' ? `${b.name} Guest window` : b.name, isDefault: b === def && def?.kind !== 'chromium' });
  }
  return out;
}

/** Ubuntu's default browser: `xdg-settings` names its .desktop file ("brave-browser.desktop", "firefox_firefox.desktop"). */
function linuxDefault(): Promise<Browser | null> {
  return new Promise((resolve) => {
    execFile('xdg-settings', ['get', 'default-web-browser'], { timeout: 4000 }, (error, stdout) => {
      const desktop = error ? '' : stdout.trim().toLowerCase().replace(/\.desktop$/, '');
      const guess = LINUX_NAMES.find((n) => desktop === n || desktop.startsWith(`${n}_`) || desktop.includes(n.replace('-stable', '')));
      const found = guess ? classify(linuxFind(guess)) : null;
      resolve(found ?? KNOWN().map(classify).find((b) => b?.kind === 'chromium') ?? null);
    });
  });
}

async function defaultBrowser(): Promise<Browser | null> {
  if (process.platform === 'linux') return linuxDefault();
  if (process.platform === 'win32') {
    const progId = await reg('HKCU\\Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\https\\UserChoice', 'ProgId');
    if (progId) {
      const command = await reg(`HKCR\\${progId}\\shell\\open\\command`);
      const exe = command?.match(/^"([^"]+)"/)?.[1] ?? command?.split(' ')[0];
      const found = exe ? classify(exe) : null;
      if (found) return found;
    }
    // Not a browser we can drive (or none set): Edge ships with Windows.
    for (const exe of [
      join(process.env['ProgramFiles(x86)'] ?? '', 'Microsoft\\Edge\\Application\\msedge.exe'),
      join(process.env.ProgramFiles ?? '', 'Microsoft\\Edge\\Application\\msedge.exe'),
      join(process.env.ProgramFiles ?? '', 'Google\\Chrome\\Application\\chrome.exe'),
      join(process.env.LOCALAPPDATA ?? '', 'Google\\Chrome\\Application\\chrome.exe'),
    ]) {
      const found = classify(exe);
      if (found) return found;
    }
  }
  return null;
}

// ---- Driving it ----------------------------------------------------------------------

function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const server = createServer();
    server.listen(0, '127.0.0.1', () => {
      const port = (server.address() as { port: number }).port;
      server.close(() => resolve(port));
    });
    server.on('error', reject);
  });
}

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** A JSON-RPC socket (CDP and BiDi both speak `{id, method, params}`). */
async function rpc(url: string) {
  const ws = new WebSocket(url);
  let id = 0;
  const pending = new Map<number, { resolve: (v: any) => void; reject: (e: Error) => void }>();
  ws.onmessage = (event) => {
    const message = JSON.parse(String(event.data));
    const call = pending.get(message.id);
    if (!call) return;
    pending.delete(message.id);
    if (message.error) call.reject(new Error(typeof message.error === 'string' ? `${message.error}: ${message.message}` : message.error.message));
    else call.resolve(message.result);
  };
  await new Promise<void>((resolve, reject) => {
    ws.onopen = () => resolve();
    ws.onerror = () => reject(new Error(`Can't reach the browser at ${url}`));
  });
  let closed = false;
  ws.onclose = () => {
    closed = true;
    for (const call of pending.values()) call.reject(new Error('The browser was closed'));
    pending.clear();
  };
  return {
    get closed() {
      return closed;
    },
    send(method: string, params: object = {}, sessionId?: string): Promise<any> {
      if (closed) return Promise.reject(new Error('The browser was closed'));
      const i = ++id;
      ws.send(JSON.stringify({ id: i, method, params, ...(sessionId ? { sessionId } : {}) }));
      return new Promise((resolve, reject) => pending.set(i, { resolve, reject }));
    },
    close: () => ws.close(),
  };
}

interface Driver {
  cookies(): Promise<RawCookie[]>;
  quit(): Promise<void>;
  closed(): boolean;
}

async function chromium(browser: Browser, url: string, profile: string): Promise<{ driver: Driver; child: ChildProcess }> {
  const port = await freePort();
  const child = spawn(
    browser.exe,
    [
      `--remote-debugging-port=${port}`,
      '--remote-debugging-address=127.0.0.1',
      `--user-data-dir=${profile}`,
      '--no-first-run',
      '--no-default-browser-check',
      // A Guest window: none of the user's accounts, history or extensions,
      // and nothing kept once it closes. Clearly labelled "Guest" by the browser.
      '--guest',
      '--new-window',
      '--hide-crash-restore-bubble',
      '--disable-session-crashed-bubble',
      url,
    ],
    { detached: false, stdio: 'ignore', windowsHide: false },
  );
  let wsUrl: string | null = null;
  for (let i = 0; i < 60 && !wsUrl; i++) {
    await wait(250);
    try {
      wsUrl = ((await (await fetch(`http://127.0.0.1:${port}/json/version`)).json()) as { webSocketDebuggerUrl: string })
        .webSocketDebuggerUrl;
    } catch {
      // Still starting.
    }
  }
  if (!wsUrl) {
    child.kill();
    throw new Error(`${browser.name} didn't open its debugging port. If it was already running with this profile, close it and try again.`);
  }
  const cdp = await rpc(wsUrl);
  // The profile may restore an earlier sign-in's tabs: keep only this one.
  const wanted = new URL(url).hostname;
  await wait(800);
  try {
    const { targetInfos } = await cdp.send('Target.getTargets');
    const pages = (targetInfos as { targetId: string; type: string; url: string }[]).filter((t) => t.type === 'page');
    if (pages.some((t) => t.url.includes(wanted))) {
      for (const t of pages) if (!t.url.includes(wanted)) await cdp.send('Target.closeTarget', { targetId: t.targetId }).catch(() => undefined);
    }
  } catch {
    // Not fatal: an extra tab is only untidy.
  }
  const sessions = new Map<string, string>();
  return {
    child,
    driver: {
      closed: () => cdp.closed,
      async cookies() {
        // The Guest window is an off-the-record context the browser-level
        // Storage domain can't see, so ask one of its pages instead.
        const { targetInfos } = await cdp.send('Target.getTargets');
        const page = (targetInfos as { type: string; targetId: string }[]).find((t) => t.type === 'page');
        if (!page) return [];
        if (!sessions.has(page.targetId)) {
          const { sessionId } = await cdp.send('Target.attachToTarget', { targetId: page.targetId, flatten: true });
          sessions.set(page.targetId, sessionId as string);
        }
        const { cookies } = (await cdp.send('Network.getAllCookies', {}, sessions.get(page.targetId))) as { cookies: RawCookie[] };
        return cookies.map((c) => ({ ...c, expires: c.expires && c.expires > 0 ? c.expires : undefined }));
      },
      async quit() {
        await cdp.send('Browser.close').catch(() => undefined);
        cdp.close();
      },
    },
  };
}

async function firefox(browser: Browser, url: string, profile: string): Promise<{ driver: Driver; child: ChildProcess }> {
  const port = await freePort();
  const child = spawn(browser.exe, ['--remote-debugging-port', String(port), '-profile', profile, '-no-remote', '-new-instance', url], {
    stdio: 'ignore',
  });
  let bidi: Awaited<ReturnType<typeof rpc>> | null = null;
  for (let i = 0; i < 80 && !bidi; i++) {
    await wait(250);
    try {
      bidi = await rpc(`ws://127.0.0.1:${port}/session`);
    } catch {
      // Still starting.
    }
  }
  if (!bidi) {
    child.kill();
    throw new Error("Firefox didn't open its remote port.");
  }
  await bidi.send('session.new', { capabilities: {} });
  return {
    child,
    driver: {
      closed: () => bidi!.closed,
      async cookies() {
        const { cookies } = await bidi!.send('storage.getCookies', {});
        return (cookies as any[]).map((c) => ({
          name: c.name,
          value: c.value?.value ?? '',
          domain: c.domain,
          path: c.path,
          secure: c.secure,
          httpOnly: c.httpOnly,
          sameSite: c.sameSite,
          expires: c.expiry,
        }));
      },
      async quit() {
        await bidi!.send('browser.close').catch(() => undefined);
        bidi!.close();
        child.kill();
      },
    },
  };
}

// ---- Copying the session --------------------------------------------------------------

function sameSite(value?: string): 'unspecified' | 'no_restriction' | 'lax' | 'strict' {
  switch ((value ?? '').toLowerCase()) {
    case 'none':
      return 'no_restriction';
    case 'lax':
      return 'lax';
    case 'strict':
      return 'strict';
    default:
      return 'unspecified';
  }
}

async function importCookies(ses: Session, cookies: RawCookie[], domains: RegExp): Promise<number> {
  let count = 0;
  for (const c of cookies) {
    const host = c.domain.replace(/^\./, '');
    if (!domains.test(host)) continue;
    const hostOnly = !c.domain.startsWith('.') || c.name.startsWith('__Host-');
    try {
      await ses.cookies.set({
        url: `https://${host}${c.path || '/'}`,
        name: c.name,
        value: c.value,
        ...(hostOnly ? {} : { domain: c.domain }),
        path: c.path || '/',
        secure: c.secure || c.name.startsWith('__Secure-') || c.name.startsWith('__Host-'),
        httpOnly: c.httpOnly,
        sameSite: sameSite(c.sameSite),
        ...(c.expires ? { expirationDate: c.expires } : {}),
      });
      count++;
    } catch (error) {
      console.warn(`BitChord: couldn't copy cookie ${c.name} for ${c.domain}`, error);
    }
  }
  await ses.cookies.flushStore();
  return count;
}

// ---- The flow -------------------------------------------------------------------------

let running: Promise<SignInResult> | null = null;

export interface SignInResult {
  ok: boolean;
  cookies?: number;
  browser?: string;
  message: string;
}

/** Whether a browser BitChord can drive is installed; null means fall back to an in-app window. */
export async function signInBrowserName(): Promise<string | null> {
  return (await defaultBrowser())?.name ?? null;
}

let current: { driver: Driver | null; cancelled: boolean } | null = null;

/** Stops a sign-in in progress and closes the browser it opened. */
export async function cancelSignIn(): Promise<void> {
  if (!current) return;
  current.cancelled = true;
  await current.driver?.quit().catch(() => undefined);
}

/**
 * Sign-in with the user's own browser profile, through BitChord Link
 * (linkSignIn.ts). Chromium browsers only; Firefox uses the separate-window flow.
 */
async function runMainProfile(service: Service, ses: Session, onStatus: (message: string, browser?: string) => void): Promise<SignInResult> {
  const spec = SERVICES[service];
  const browser = await defaultBrowser();
  const name = browser?.name ?? 'your browser';
  const who = service === 'google' ? 'Google' : 'Spotify';
  const link = await openLink(service, spec.url, name, spec.done);
  current = { driver: { cookies: async () => [], closed: () => false, quit: async () => link.finish(false) }, cancelled: false };
  const state = current;
  onStatus(`Opening ${name}…`, name);
  await shell.openExternal(link.url);

  const started = Date.now();
  const deadline = started + 15 * 60_000;
  let said = '';
  const say = (message: string) => {
    if (message !== said) onStatus((said = message), name);
  };
  while (Date.now() < deadline) {
    if (state.cancelled) {
      link.finish(false);
      return { ok: false, browser: name, message: 'Cancelled.' };
    }
    const cookies = link.cookies();
    if (cookies?.some(spec.done)) {
      say('Signed in. Bringing your session into BitChord…');
      await wait(1500); // Sign-in sets a burst of cookies; take the settled set.
      const count = await importCookies(ses, link.cookies() ?? cookies, spec.domains);
      link.finish(true);
      return { ok: true, browser: name, message: `Signed in with your ${name} profile.`, cookies: count };
    }
    if (cookies) say(`Sign in to ${who} in ${name}. BitChord picks it up the moment you're in.`);
    else if (Date.now() - started > 4000) say(`One-time setup: add BitChord Link to ${name}. The page that opened there shows how.`);
    await wait(700);
  }
  link.finish(false);
  return { ok: false, browser: name, message: 'Sign-in timed out after 15 minutes.' };
}

export function browserSignIn(
  service: Service,
  ses: Session,
  onStatus: (message: string, browser?: string) => void,
  browserExe?: string,
): Promise<SignInResult> {
  running ??= (async () => {
    // Default: the user's own profile, unless they picked a separate window or use Firefox.
    if (!browserExe || browserExe === 'main') {
      const browser = await defaultBrowser();
      if (browser?.kind === 'chromium') return runMainProfile(service, ses, onStatus);
    }
    return run(service, ses, onStatus, browserExe === 'main' ? undefined : browserExe);
  })().finally(() => {
    running = null;
    current = null;
  });
  return running;
}

/** Forgets a service's session in the app (the browser's own stays signed in). */
export async function signOut(service: Service, ses: Session): Promise<void> {
  const domains = SERVICES[service].domains;
  for (const cookie of await ses.cookies.get({})) {
    const host = (cookie.domain ?? '').replace(/^\./, '');
    if (!domains.test(host)) continue;
    await ses.cookies.remove(`https://${host}${cookie.path ?? '/'}`, cookie.name).catch(() => undefined);
  }
  await ses.cookies.flushStore();
}

async function run(service: Service, ses: Session, onStatus: (message: string, browser?: string) => void, browserExe?: string): Promise<SignInResult> {
  const browser = (browserExe ? classify(browserExe) : null) ?? (await defaultBrowser());
  if (!browser) return { ok: false, message: 'No supported browser found (Chrome, Edge, Brave, Vivaldi, Opera or Firefox).' };
  const spec = SERVICES[service];
  const profile = join(app.getPath('userData'), 'browser-sign-in', browser.kind === 'firefox' ? 'firefox' : browser.name.toLowerCase());
  mkdirSync(profile, { recursive: true });

  current = { driver: null, cancelled: false };
  const state = current;
  onStatus(`Opening ${browser.name}…`, browser.name);
  const { driver } = browser.kind === 'firefox' ? await firefox(browser, spec.url, profile) : await chromium(browser, spec.url, profile);
  state.driver = driver;
  if (state.cancelled) {
    await driver.quit();
    return { ok: false, browser: browser.name, message: 'Cancelled.' };
  }
  onStatus(`Sign in to ${service === 'google' ? 'Google' : 'Spotify'} in the ${browser.name} ${browser.kind === 'firefox' ? 'window' : 'Guest window'}. Your own ${browser.name} profile isn't touched. BitChord picks it up the moment you're in.`, browser.name);

  const deadline = Date.now() + 15 * 60_000;
  try {
    while (Date.now() < deadline) {
      if (state.cancelled) return { ok: false, browser: browser.name, message: 'Cancelled.' };
      if (driver.closed()) return { ok: false, browser: browser.name, message: `${browser.name} was closed before signing in.` };
      let cookies: RawCookie[] = [];
      try {
        cookies = await driver.cookies();
      } catch {
        if (driver.closed()) continue;
      }
      if (cookies.some(spec.done)) {
        // Sign-in sets a burst of cookies; let it settle, then take the final set.
        onStatus('Signed in. Bringing your session into BitChord…', browser.name);
        await wait(2500);
        const final = await driver.cookies().catch(() => cookies);
        const count = await importCookies(ses, final, spec.domains);
        await driver.quit();
        return { ok: true, browser: browser.name, message: `Signed in with ${browser.name}.`, cookies: count } as SignInResult;
      }
      await wait(1500);
    }
    await driver.quit();
    return { ok: false, browser: browser.name, message: 'Sign-in timed out after 15 minutes.' };
  } catch (error) {
    await driver.quit().catch(() => undefined);
    return { ok: false, browser: browser.name, message: error instanceof Error ? error.message : String(error) };
  }
}
