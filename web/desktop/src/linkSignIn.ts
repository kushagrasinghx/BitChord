/**
 * Sign-in with the browser profile the user already uses (their main Brave,
 * Chrome or Edge profile, with their accounts in it).
 *
 * A browser won't let another program drive or read its everyday profile, so
 * this goes through a small companion extension, BitChord Link
 * (web/desktop/link-extension), added once:
 *
 * 1. BitChord serves a one-time page on 127.0.0.1 behind a random 32-byte
 *    token, and opens it in the default browser (the user's own profile).
 * 2. The extension sees the page and posts the service's cookies to it, then
 *    again whenever they change, so signing in there completes it.
 * 3. Once the service's sign-in cookie is among them, they're copied into
 *    BitChord's session and the link closes.
 *
 * Only this machine can reach the page, it answers only its own token, and it
 * stops after one sign-in, a cancel, or 15 minutes.
 */
import { randomBytes } from 'node:crypto';
import { cpSync, existsSync, mkdirSync } from 'node:fs';
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import { join } from 'node:path';
import { app, clipboard, shell } from 'electron';

export interface LinkCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  secure: boolean;
  httpOnly: boolean;
  sameSite?: string;
  expires?: number;
}

export interface LinkSession {
  url: string;
  /** The extension has answered (so it's installed and enabled). */
  extensionSeen(): boolean;
  /** The latest cookies the extension sent, or null before it has. */
  cookies(): LinkCookie[] | null;
  /** Tells the page (and so the extension) the sign-in is complete. */
  finish(ok: boolean): void;
  close(): void;
}

/** Where the extension is unpacked for "Load unpacked": a stable folder that survives app updates. */
export function linkExtensionFolder(): string {
  const bundled = app.isPackaged ? join(process.resourcesPath, 'link-extension') : join(__dirname, '..', 'link-extension');
  const target = join(app.getPath('userData'), 'BitChord Link');
  try {
    mkdirSync(target, { recursive: true });
    cpSync(bundled, target, { recursive: true, force: true });
  } catch (error) {
    console.warn('BitChord: could not copy BitChord Link', error);
    return existsSync(bundled) ? bundled : target;
  }
  return target;
}

const NAMES = { google: 'YouTube Music', spotify: 'Spotify' } as const;

export async function openLink(
  service: 'google' | 'spotify',
  signInUrl: string,
  browserName: string,
  isDone: (c: LinkCookie) => boolean,
): Promise<LinkSession> {
  const token = randomBytes(32).toString('base64url');
  const folder = linkExtensionFolder();
  let latest: LinkCookie[] | null = null;
  let seen = false;
  let state: 'waiting' | 'done' | 'failed' = 'waiting';

  const send = (res: ServerResponse, status: number, type: string, body: string) => {
    res.writeHead(status, {
      'content-type': type,
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
      'x-content-type-options': 'nosniff',
      'referrer-policy': 'no-referrer',
    });
    res.end(body);
  };
  const json = (res: ServerResponse, value: unknown) => send(res, 200, 'application/json', JSON.stringify(value));

  const readBody = (req: IncomingMessage) =>
    new Promise<string>((resolve, reject) => {
      let size = 0;
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => {
        size += c.length;
        if (size > 2_000_000) return reject(new Error('too large'));
        chunks.push(c);
      });
      req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
      req.on('error', reject);
    });

  const server = createServer(async (req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1');
    const [, key, action = ''] = url.pathname.split('/');
    if (key !== token) return send(res, 404, 'text/plain', 'Not found');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, { 'access-control-allow-origin': '*', 'access-control-allow-methods': 'POST', 'access-control-allow-headers': 'content-type' });
      return res.end();
    }
    if (action === '' && req.method === 'GET') return send(res, 200, 'text/html; charset=utf-8', page());
    if (action === 'status') {
      return json(res, { extension: seen, signedIn: !!latest?.some(isDone), state });
    }
    if (action === 'reveal' && req.method === 'POST') {
      void shell.openPath(folder);
      return json(res, { ok: true });
    }
    if (action === 'copy' && req.method === 'POST') {
      clipboard.writeText(url.searchParams.get('what') === 'folder' ? folder : 'brave://extensions');
      return json(res, { ok: true });
    }
    if (action === 'cookies' && req.method === 'POST') {
      try {
        const body = JSON.parse(await readBody(req)) as { cookies?: LinkCookie[] };
        if (Array.isArray(body.cookies)) {
          seen = true;
          latest = body.cookies.filter((c) => c && typeof c.name === 'string' && typeof c.value === 'string' && typeof c.domain === 'string');
        }
        return json(res, { done: state !== 'waiting' });
      } catch {
        return send(res, 400, 'text/plain', 'Bad request');
      }
    }
    return send(res, 404, 'text/plain', 'Not found');
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const port = (server.address() as { port: number }).port;
  const base = `http://127.0.0.1:${port}/${token}`;
  const extensionsPage = /edge/i.test(browserName) ? 'edge://extensions' : /brave/i.test(browserName) ? 'brave://extensions' : 'chrome://extensions';

  function page(): string {
    const who = NAMES[service];
    const esc = (s: string) => s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!);
    return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="bitchord-link" content="${esc(JSON.stringify({ service, endpoint: `${base}/cookies` }))}">
<title>Sign in to BitChord</title>
<style>
  :root { color-scheme: light dark; --bg:#f5f5f7; --card:rgba(255,255,255,.72); --ink:#1d1d1f; --sub:#6e6e73; --line:rgba(0,0,0,.08); --key:#fa2d48; --well:rgba(0,0,0,.04); }
  @media (prefers-color-scheme: dark) { :root { --bg:#000; --card:rgba(30,30,32,.72); --ink:#f5f5f7; --sub:#98989d; --line:rgba(255,255,255,.1); --well:rgba(255,255,255,.06); } }
  * { box-sizing: border-box; }
  html, body { margin:0; height:100%; }
  body { font: 15px/1.47 -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI Variable Text", "Segoe UI", system-ui, sans-serif; letter-spacing:-.01em; background:var(--bg); color:var(--ink); display:grid; place-items:center; padding:32px; -webkit-font-smoothing:antialiased; }
  body::before { content:""; position:fixed; inset:-20%; background: radial-gradient(40% 35% at 25% 30%, rgba(250,45,72,.28), transparent 70%), radial-gradient(40% 40% at 78% 70%, rgba(94,92,230,.25), transparent 70%); filter: blur(40px); z-index:-1; animation: drift 18s ease-in-out infinite alternate; }
  @keyframes drift { to { transform: translate3d(3%, -2%, 0) scale(1.05); } }
  .card { width:min(460px,100%); background:var(--card); backdrop-filter: blur(40px) saturate(180%); border-radius:22px; padding:36px 34px 28px; box-shadow: 0 0 0 .5px var(--line), 0 30px 80px rgba(0,0,0,.18); text-align:center; animation: rise .5s cubic-bezier(.22,1,.36,1) both; }
  @keyframes rise { from { opacity:0; transform: translateY(12px) scale(.98); } }
  .icon { width:72px; height:72px; margin:0 auto 18px; border-radius:17px; background: linear-gradient(160deg,#ff5e7a,#fa2d48 55%,#c3123a); display:grid; place-items:center; box-shadow: inset 0 1px 0 rgba(255,255,255,.45), 0 8px 24px rgba(250,45,72,.35); }
  .icon svg { width:38px; height:38px; }
  h1 { font: 600 22px/1.2 -apple-system, BlinkMacSystemFont, "SF Pro Display", "Segoe UI Variable Display", "Segoe UI", system-ui, sans-serif; letter-spacing:-.02em; margin:0 0 6px; }
  p { margin:0; color:var(--sub); }
  .steps { text-align:left; margin:22px 0 0; padding:0; list-style:none; background:var(--well); border-radius:14px; }
  .steps li { display:flex; gap:12px; align-items:flex-start; padding:12px 14px; border-top: .5px solid var(--line); }
  .steps li:first-child { border-top:0; }
  .n { flex:none; width:22px; height:22px; border-radius:50%; background:var(--key); color:#fff; font-size:12px; font-weight:600; display:grid; place-items:center; margin-top:1px; }
  code { font: 13px ui-monospace, "SF Mono", "Cascadia Mono", Consolas, monospace; background:var(--well); padding:1px 6px; border-radius:6px; }
  .actions { display:flex; gap:10px; justify-content:center; margin-top:22px; flex-wrap:wrap; }
  button, a.btn { appearance:none; border:0; font:inherit; font-weight:500; padding:7px 16px; border-radius:999px; cursor:default; text-decoration:none; transition: transform .15s, filter .15s, background .2s; }
  .primary { background:var(--key); color:#fff; }
  .secondary { background:var(--well); color:var(--ink); box-shadow: inset 0 0 0 .5px var(--line); }
  button:active, a.btn:active { transform: scale(.96); }
  button:hover, a.btn:hover { filter: brightness(1.08); }
  .spinner { width:20px; height:20px; margin:20px auto 0; border-radius:50%; border:2.5px solid var(--line); border-top-color:var(--key); animation: spin .8s linear infinite; }
  @keyframes spin { to { transform: rotate(360deg); } }
  .check { width:56px; height:56px; margin:18px auto 0; border-radius:50%; background:#34c759; display:grid; place-items:center; animation: pop .45s cubic-bezier(.34,1.56,.64,1) both; }
  @keyframes pop { from { transform: scale(.4); opacity:0; } }
  .fine { font-size:12px; margin-top:18px; }
  [hidden] { display:none !important; }
</style>
</head>
<body>
<main class="card">
  <div class="icon"><svg viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.2" stroke-linecap="round"><path d="M4 8c3-2 5-2 8 0s5 2 8 0"/><path d="M4 12.5c3-2 5-2 8 0s5 2 8 0"/><path d="M4 17c3-2 5-2 8 0s5 2 8 0"/></svg></div>
  <section id="wait">
    <h1>Connecting to BitChord…</h1>
    <p>Looking for BitChord Link in ${esc(browserName)}.</p>
    <div class="spinner"></div>
  </section>
  <section id="setup" hidden>
    <h1>One-time setup</h1>
    <p>Add BitChord Link to ${esc(browserName)} so BitChord can use the ${who} account you're signed in to here.</p>
    <ol class="steps">
      <li><span class="n">1</span><span>Open <code>${extensionsPage}</code> in a new tab. <a href="#" id="copyExt">Copy</a></span></li>
      <li><span class="n">2</span><span>Turn on <b>Developer mode</b> (top right).</span></li>
      <li><span class="n">3</span><span>Click <b>Load unpacked</b> and choose the <b>BitChord Link</b> folder.</span></li>
      <li><span class="n">4</span><span>Come back to this tab. It continues by itself.</span></li>
    </ol>
    <div class="actions">
      <button class="primary" id="reveal">Show BitChord Link Folder</button>
      <button class="secondary" id="copyFolder">Copy Folder Path</button>
    </div>
  </section>
  <section id="signin" hidden>
    <h1>Sign in to ${who}</h1>
    <p>You're not signed in to ${who} in ${esc(browserName)} yet. Sign in, and BitChord picks it up straight away.</p>
    <div class="actions"><a class="btn primary" href="${esc(signInUrl)}" target="_blank" rel="noreferrer">Sign in to ${who}</a></div>
    <div class="spinner"></div>
  </section>
  <section id="done" hidden>
    <h1>You're in</h1>
    <p>BitChord is signed in to ${who}. You can close this tab.</p>
    <div class="check"><svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12.5l4.5 4.5L19 7.5"/></svg></div>
  </section>
  <section id="failed" hidden>
    <h1>Sign-in stopped</h1>
    <p>Start again from BitChord whenever you're ready.</p>
  </section>
  <p class="fine">Your password stays with ${who}. Nothing leaves this PC.</p>
</main>
<script>
  const base = location.pathname.replace(/\\/$/, '');
  const show = (id) => document.querySelectorAll('main > section').forEach((s) => (s.hidden = s.id !== id));
  const post = (path) => fetch(base + path, { method: 'POST' });
  document.getElementById('reveal').onclick = () => post('/reveal');
  document.getElementById('copyFolder').onclick = (e) => { post('/copy?what=folder'); e.target.textContent = 'Copied'; };
  document.getElementById('copyExt').onclick = (e) => { e.preventDefault(); post('/copy?what=ext'); e.target.textContent = 'Copied'; };
  const started = Date.now();
  async function tick() {
    try {
      const s = await (await fetch(base + '/status')).json();
      if (s.state === 'done') return show('done');
      if (s.state === 'failed') return show('failed');
      if (s.extension) show(s.signedIn ? 'wait' : 'signin');
      else if (Date.now() - started > 2500) {
        show('setup');
        sessionStorage.setItem('bc-setup', '1');
      }
    } catch { return show('failed'); }
    setTimeout(tick, 1200);
  }
  tick();
  // Coming back to the tab after adding the extension: reload so it sees the page.
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && !document.documentElement.dataset.bitchordLink && sessionStorage.getItem('bc-setup')) location.reload();
  });
</script>
</body>
</html>`;
  }

  return {
    url: `${base}/`,
    extensionSeen: () => seen,
    cookies: () => latest,
    finish(ok) {
      state = ok ? 'done' : 'failed';
      // Let the page show the result before the link goes away.
      setTimeout(() => server.close(), 20_000).unref();
    },
    close: () => server.close(),
  };
}
