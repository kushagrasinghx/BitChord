// A small harness for the injected compatibility layer: it runs init.js in a
// fake page and checks the desktop API, the bridge relay and the proxy rewrite.
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';

const source = readFileSync(new URL('../src-tauri/src/platform/init.js', import.meta.url), 'utf8')
  .replaceAll('__BC_PLATFORM__', 'win32')
  .replaceAll('__BC_PROXY_ORIGIN__', 'http://127.0.0.1:43117')
  .replaceAll('__BC_PROXY_TOKEN__', 'token123')
  .replaceAll('__BC_CALLBACK_URL__', 'http://127.0.0.1:43117/__callback/token123')
  .replaceAll('__BC_DEV__', 'false');

const invokes = [];
const posted = [];
const listeners = new Map();
let originalFetch = async () => new Response('ok');
const fetched = [];

class FakeRequest {
  constructor(url, init) {
    this.url = String(url);
    this.init = init;
  }
}

const window = {
  location: { origin: 'http://127.0.0.1:43117', href: 'http://127.0.0.1:43117/' },
  addEventListener(type, handler) {
    listeners.set(type, handler);
  },
  postMessage(message, origin) {
    posted.push({ message, origin });
  },
  fetch: (input, init) => {
    fetched.push({ input: input instanceof FakeRequest ? input.url : String(input), init });
    return originalFetch(input, init);
  },
  __TAURI_INTERNALS__: {
    invoke(cmd, payload, options) {
      invokes.push({ cmd, payload, options });
      if (cmd === 'plugin:event|listen') return Promise.resolve(Math.floor(Math.random() * 1000));
      if (cmd === 'bridge_call') return Promise.resolve({ channel: 'bitchord-bridge', direction: 'to-page', id: payload.request.id, ok: true, result: { version: 'test' } });
      return Promise.resolve(null);
    },
    transformCallback(callback) {
      return callback;
    }
  },
  Request: FakeRequest,
  URL,
  WebSocket: class FakeWebSocket {
    constructor(url, protocols) {
      this.url = url;
      this.protocols = protocols;
    }
    static CONNECTING = 0;
    static OPEN = 1;
    static CLOSING = 2;
    static CLOSED = 3;
  },
  XMLHttpRequest: class {
    open() {}
  },
  MutationObserver: class {
    observe() {}
  }
};
window.window = window;
window.self = window;
window.document = {
  readyState: 'complete',
  documentElement: {},
  addEventListener() {},
  querySelectorAll() { return []; }
};
window.navigator = { userAgent: 'test' };

const context = vm.createContext({
  window, document: window.document, location: window.location,
  MutationObserver: window.MutationObserver, console,
  Request: FakeRequest, URL, WebSocket: window.WebSocket,
  XMLHttpRequest: window.XMLHttpRequest, fetch: window.fetch
});
vm.runInContext(source, context, { filename: 'init.js' });

assert.equal(window.bitchordDesktop.platform, 'win32');
assert.equal(typeof window.bitchordDesktop.settings.get, 'function');

// The bridge relay: a page message becomes a bridge_call and its answer comes
// back as a window message.
const message = listeners.get('message');
assert.ok(message, 'a message listener is registered');
message({ source: window, origin: window.location.origin, data: { channel: 'bitchord-bridge', protocol: 1, direction: 'to-extension', id: 'abc', method: 'ping', params: {} } });
await new Promise((resolve) => setTimeout(resolve, 10));
const bridge = invokes.find((call) => call.cmd === 'bridge_call');
assert.ok(bridge, 'bridge_call is invoked');
assert.equal(bridge.payload.request.method, 'ping');
assert.ok(posted.some((entry) => entry.message.id === 'abc' && entry.message.ok === true));

// Fetch and WebSocket are redirected to the proxy, with the URL kept intact.
await window.fetch('https://music.youtube.com/youtubei/v1/browse?x=1');
assert.ok(fetched[0].input.startsWith('http://127.0.0.1:43117/__p/token123/'));
assert.ok(decodeURIComponent(fetched[0].input).includes('https://music.youtube.com/youtubei/v1/browse?x=1'));

// Addon media is proxied without an Origin, through its own route.
await window.fetch('bitchord-media://tidal.example.test/a.flac');
assert.ok(fetched.at(-1).input.includes('/__m/token123/'));
assert.ok(decodeURIComponent(fetched.at(-1).input).includes('https://tidal.example.test/a.flac'));

const socket = new window.WebSocket('wss://party.example.test/ws/parties/ABC', ['bitchord.v1']);
assert.ok(socket.url.startsWith('ws://127.0.0.1:43117/__ws/token123/'));
assert.ok(decodeURIComponent(socket.url).includes('wss://party.example.test/ws/parties/ABC'));
assert.deepEqual(socket.protocols, ['bitchord.v1']);

// The app's own origin is left alone.
await window.fetch('http://127.0.0.1:43117/assets/app.js');
assert.equal(fetched.at(-1).input, 'http://127.0.0.1:43117/assets/app.js');

// Tauri's own IPC is never proxied: on Windows it is fetched over
// `http://ipc.localhost` (an http URL), on macOS/Linux over the custom
// `ipc://localhost` scheme. Rewriting it would kill every invoke, so the
// site fell back to "Needs the extension" on Windows.
await window.fetch('http://ipc.localhost/bridge_call');
assert.equal(fetched.at(-1).input, 'http://ipc.localhost/bridge_call');

await window.fetch('ipc://localhost/bridge_call');
assert.equal(fetched.at(-1).input, 'ipc://localhost/bridge_call');

await window.fetch('https://asset.localhost/icon.png');
assert.equal(fetched.at(-1).input, 'https://asset.localhost/icon.png');

// Plain `localhost` with a port (a development server) is still proxied.
await window.fetch('http://localhost:8787/parties/ABC');
assert.ok(fetched.at(-1).input.includes('/__p/token123/http%3A%2F%2Flocalhost%3A8787'));

console.log('init.js: desktop API, bridge relay, fetch and WebSocket rewriting all pass');
