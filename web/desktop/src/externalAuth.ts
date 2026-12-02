import { app, BrowserWindow, session, shell } from 'electron';
import { existsSync, mkdirSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { authState, invalidateAccounts } from '../../extension/lib/ytAuth';
import { setDetailsForCookie, writeYtAuthCookies, writeYtAuthMeta, type SavedCookie, type SavedSameSite } from './ytSession';

const SIGN_IN_URL =
  'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/';

function mapSameSite(raw: unknown): SavedSameSite | undefined {
  if (raw === 'Strict') return 'strict';
  if (raw === 'Lax') return 'lax';
  if (raw === 'None') return 'no_restriction';
  return undefined;
}

function findPreferredBrowser(): { name: string; path: string } | null {
  const local = process.env.LOCALAPPDATA || '';
  const pf = process.env['ProgramFiles'] || 'C:\\Program Files';
  const pf86 = process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)';
  const candidates: [string, string][] = [
    ['Edge', `${pf86}\\Microsoft\\Edge\\Application\\msedge.exe`],
    ['Edge', `${pf}\\Microsoft\\Edge\\Application\\msedge.exe`],
    ['Edge', `${local}\\Microsoft\\Edge\\Application\\msedge.exe`],
    ['Chrome', `${pf}\\Google\\Chrome\\Application\\chrome.exe`],
    ['Chrome', `${pf86}\\Google\\Chrome\\Application\\chrome.exe`],
    ['Chrome', `${local}\\Google\\Chrome\\Application\\chrome.exe`],
    ['Brave', `${pf}\\BraveSoftware\\Brave-Browser\\Application\\brave.exe`],
    ['Brave', `${local}\\BraveSoftware\\Brave-Browser\\Application\\brave.exe`],
  ];
  for (const [name, p] of candidates) {
    if (existsSync(p)) return { name, path: p };
  }
  return null;
}

async function captureCookiesViaCdp(profileDir: string): Promise<SavedCookie[]> {
  const portFile = join(profileDir, 'DevToolsActivePort');
  // Launch headless reader with same profile.
  const browser = findPreferredBrowser();
  if (!browser) return [];
  try { rmSync(portFile, { force: true }); } catch {}

  const { spawn } = await import('node:child_process');
  const reader = spawn(browser.path, [
    `--user-data-dir=${profileDir}`,
    '--headless=new',
    '--disable-background-mode',
    '--remote-debugging-port=0',
    '--remote-debugging-address=127.0.0.1',
    'about:blank',
  ], { detached: false, stdio: 'ignore' });

  let endpoint: { port: number; path: string } | null = null;
  for (let i = 0; i < 40; i++) {
    await new Promise((r) => setTimeout(r, 100));
    if (existsSync(portFile)) {
      try {
        const content = readFileSync(portFile, 'utf8');
        const lines = content.split(/\r?\n/);
        const rawPort = lines[0]?.trim();
        const path = lines[1]?.trim();
        if (rawPort && path) {
          const port = parseInt(rawPort, 10);
          if (!isNaN(port)) { endpoint = { port, path }; break; }
        }
      } catch {}
    }
  }
  if (!endpoint) { try { reader.kill(); } catch {} return []; }

  const cookies: SavedCookie[] = [];
  try {
    const ws = new WebSocket(`ws://127.0.0.1:${endpoint.port}${endpoint.path}`);
    await new Promise<void>((resolve, reject) => {
      const timeout = setTimeout(() => { try { ws.close(); } catch {} reject(new Error('ws timeout')); }, 10000);
      ws.onopen = () => {
        ws.send(JSON.stringify({ id: 1, method: 'Storage.getCookies' }));
      };
      ws.onmessage = (ev) => {
        try {
          const msg = JSON.parse(String(ev.data));
          if (msg.id === 1) {
            clearTimeout(timeout);
            const list = msg?.result?.cookies;
            if (Array.isArray(list)) {
              for (const c of list) {
                const domain = String(c.domain || '');
                if (/(^|\.)(youtube\.com|google\.com)$/.test(domain.replace(/^\./, ''))) {
                  const name = String(c.name || '');
                  const value = String(c.value || '');
                  if (name && value) {
                    const expires = typeof c.expires === 'number' && c.expires > 0 ? c.expires : undefined;
                    const sameSite = mapSameSite(c.sameSite);
                    cookies.push({
                      name,
                      value,
                      domain,
                      path: String(c.path || '/'),
                      secure: Boolean(c.secure),
                      httpOnly: Boolean(c.httpOnly),
                      hostOnly: !domain.startsWith('.'),
                      ...(expires !== undefined && { expirationDate: expires }),
                      ...(sameSite !== undefined && { sameSite }),
                    });
                  }
                }
              }
            }
            try { ws.close(); } catch {}
            resolve();
          }
        } catch {}
      };
      ws.onerror = () => { clearTimeout(timeout); try { ws.close(); } catch {} reject(new Error('ws error')); };
    });
  } catch (e) {
    console.warn('[BitChord Auth] CDP capture failed:', e);
  }
  try { reader.kill(); } catch {}
  return cookies;
}

export async function startExternalGoogleSignIn(): Promise<boolean> {
  const browser = findPreferredBrowser();
  if (!browser) {
    // Fall back to system browser (no cookie capture).
    await shell.openExternal(SIGN_IN_URL);
    return false;
  }

  const profileDir = join(app.getPath('userData'), 'browser_sign_in', browser.name);
  mkdirSync(profileDir, { recursive: true });
  const portFile = join(profileDir, 'DevToolsActivePort');
  try { rmSync(portFile, { force: true }); } catch {}

  const { spawn } = await import('node:child_process');
  let child: ReturnType<typeof spawn>;
  try {
    child = spawn(browser.path, [
      `--user-data-dir=${profileDir}`,
      '--disable-background-mode',
      '--no-first-run',
      '--no-default-browser-check',
      '--new-window',
      SIGN_IN_URL,
    ], { detached: false, stdio: 'ignore' });
  } catch (e) {
    console.warn('[BitChord Auth] failed to launch browser:', e);
    await shell.openExternal(SIGN_IN_URL);
    return false;
  }

  console.log(`[BitChord Auth] Launched ${browser.name} for Google sign-in`);

  // Wait for the browser window to close.
  await new Promise<void>((resolve) => {
    child.on('exit', () => resolve());
    child.on('error', () => resolve());
  });

  console.log('[BitChord Auth] Browser closed, capturing cookies...');

  // Small delay to let the profile flush.
  await new Promise((r) => setTimeout(r, 600));

  const cookies = await captureCookiesViaCdp(profileDir);
  const hasSigning = cookies.some((c) => c.name === 'SAPISID' || c.name === '__Secure-3PAPISID' || c.name === '__Secure-1PAPISID');

  if (!hasSigning) {
    console.warn('[BitChord Auth] No SAPISID cookie captured');
    return false;
  }

  // Persist to config/yt-auth.json right away so sign-in survives restarts.
  writeYtAuthCookies(cookies);

  // Inject cookies into the Electron session so the existing ytAuth flow reads them.
  for (const c of cookies) {
    try {
      await session.defaultSession.cookies.set(setDetailsForCookie(c));
    } catch {
      // ignore individual cookie failures
    }
  }

  console.log('[BitChord Auth] Cookies injected, SAPISID present');

  try {
    invalidateAccounts();
    const state = await authState(true);
    writeYtAuthMeta({ auth: state });
    for (const w of BrowserWindow.getAllWindows()) {
      if (!w.isDestroyed()) w.webContents.send('bitchord-bridge:event', { event: 'yt.authState', data: state });
    }
  } catch (e) {
    console.warn('[BitChord Auth] Failed to refresh yt.authState:', e);
  }

  return true;
}