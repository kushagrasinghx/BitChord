// BitChord Link: when BitChord's sign-in page asks, sends this browser's
// YouTube Music (Google) or Spotify cookies to the BitChord app on this PC,
// and keeps sending as they change until the sign-in completes (15 minutes
// at most). Nothing is sent anywhere but 127.0.0.1, and nothing happens
// unless a BitChord sign-in page is open.

const DOMAINS = {
  google: ['google.com', 'youtube.com'],
  spotify: ['spotify.com'],
};
const WINDOW_MS = 15 * 60 * 1000;

async function pending() {
  const { link } = await chrome.storage.session.get('link');
  if (!link || Date.now() > link.until) return null;
  return link;
}

async function push(link) {
  const domains = DOMAINS[link.service];
  if (!domains) return;
  const all = (await Promise.all(domains.map((domain) => chrome.cookies.getAll({ domain })))).flat();
  const cookies = all.map((c) => ({
    name: c.name,
    value: c.value,
    domain: c.hostOnly ? c.domain.replace(/^\./, '') : c.domain.startsWith('.') ? c.domain : `.${c.domain}`,
    path: c.path,
    secure: c.secure,
    httpOnly: c.httpOnly,
    sameSite: { no_restriction: 'None', lax: 'Lax', strict: 'Strict' }[c.sameSite],
    expires: c.session ? undefined : c.expirationDate,
  }));
  try {
    const res = await fetch(link.endpoint, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ cookies }),
    });
    const { done } = await res.json();
    if (done) await chrome.storage.session.remove('link');
  } catch {
    // BitChord closed or the sign-in was cancelled.
    await chrome.storage.session.remove('link');
  }
}

chrome.runtime.onMessage.addListener((message) => {
  if (message?.type !== 'bitchord-link' || !DOMAINS[message.service]) return;
  const link = { service: message.service, endpoint: message.endpoint, until: Date.now() + WINDOW_MS };
  void chrome.storage.session.set({ link }).then(() => push(link));
});

let timer;
chrome.cookies.onChanged.addListener(({ cookie }) => {
  const host = cookie.domain.replace(/^\./, '');
  if (!/(^|\.)(google\.com|youtube\.com|spotify\.com)$/.test(host)) return;
  clearTimeout(timer);
  timer = setTimeout(async () => {
    const link = await pending();
    if (link) await push(link);
  }, 800);
});
