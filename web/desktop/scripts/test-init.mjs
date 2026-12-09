// A small harness for the injected compatibility layer: it runs init.js in a
// fake page and checks the desktop API, the bridge relay, the proxy rewrite,
// the media-element src rewrite and the sign-in link routing.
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
const eventHandlers = new Map();
let originalFetch = async () => new Response('ok');
const fetched = [];

class FakeRequest {
  constructor(url, init) {
    this.url = String(url);
    this.init = init;
  }
}

// A media element whose src lives on the prototype, as in a real browser, so
// the compatibility layer's descriptor patch applies.
const mediaValues = new WeakMap();
class HTMLMediaElement {
  get src() { return mediaValues.get(this) ?? ''; }
  set src(value) { mediaValues.set(this, String(value)); }
  load() {}
}
class HTMLSourceElement extends HTMLMediaElement {}
class FakeElement {
  setAttribute(name, value) {
    if (String(name).toLowerCase() === 'src') this.src = value;
    else this[`attr:${name}`] = value;
  }
}
Object.setPrototypeOf(HTMLMediaElement.prototype, FakeElement.prototype);

const window = {
  location: { origin: 'http://127.0.0.1:43117', href: 'http://127.0.0.1:43117/' },
  addEventListener(type, handler) {
    listeners.set(type, handler);
  },
  removeEventListener() {},
  postMessage(message, origin) {
    posted.push({ message, origin });
  },
  open(url) {
    invokes.push({ cmd: 'window.open', payload: { url } });
    return { name: 'a real window' };
  },
  fetch: (input, init) => {
    fetched.push({ input: input instanceof FakeRequest ? input.url : String(input), init });
    return originalFetch(input, init);
  },
  __TAURI_INTERNALS__: {
    invoke(cmd, payload, options) {
      invokes.push({ cmd, payload, options });
      if (cmd === 'plugin:event|listen') {
        eventHandlers.set(payload.event, payload.handler);
        return Promise.resolve(Math.floor(Math.random() * 1000));
      }
      if (cmd === 'bridge_call') {
        if (bridgeCallResult instanceof Error) return Promise.reject(bridgeCallResult);
        return Promise.resolve(bridgeCallResult ?? { channel: 'bitchord-bridge', direction: 'to-page', id: payload.request.id, ok: true, result: { version: 'test' } });
      }
      if (cmd === 'failing_call') return Promise.reject(new Error('no such command'));
      return Promise.resolve(null);
    },
    transformCallback(callback) {
      return callback;
    }
  },
  Request: FakeRequest,
  URL,
  HTMLMediaElement,
  HTMLSourceElement,
  Element: FakeElement,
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
  addEventListener(type, handler) {
    listeners.set(type, handler);
  },
  querySelectorAll() { return []; }
};
window.navigator = { userAgent: 'test' };

// Lets a test choose what bridge_call answers (or rejects with).
let bridgeCallResult = null;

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

// A failing bridge call answers as a well-formed error envelope, not silence.
posted.length = 0;
bridgeCallResult = new Error('the bridge is gone');
message({ source: window, origin: window.location.origin, data: { channel: 'bitchord-bridge', protocol: 1, direction: 'to-extension', id: 'err1', method: 'ping', params: {} } });
await new Promise((resolve) => setTimeout(resolve, 10));
const failure = posted.find((entry) => entry.message.id === 'err1');
assert.ok(failure, 'the failed call is answered');
assert.equal(failure.message.ok, false);
assert.equal(failure.message.error.code, 'internal');
bridgeCallResult = null;

// A bridge push event is re-posted with the envelope the page expects.
posted.length = 0;
const eventHandler = eventHandlers.get('bitchord-bridge:event');
assert.ok(eventHandler, 'the bridge event is listened for');
eventHandler({ payload: { event: 'yt.authState', data: { signedIn: true } } });
assert.ok(posted.some((entry) => entry.message.direction === 'event' && entry.message.payload.event === 'yt.authState'));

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

// Addon media on the audio element (src= mode, Shaka's plain files): the src
// is rewritten to the proxy route, exactly as the patched fetch would.
const audio = new HTMLMediaElement();
audio.src = 'bitchord-media://tidal.example.test/stream/abc.flac?token=x%2By';
assert.ok(
  audio.src.startsWith('http://127.0.0.1:43117/__m/token123/'),
  'a media src is rewritten to the proxy',
);
assert.ok(decodeURIComponent(audio.src).includes('https://tidal.example.test/stream/abc.flac?token=x%2By'), 'the target survives double-encoded');
const sourceElement = new HTMLSourceElement();
sourceElement.setAttribute('src', 'bitchord-media://cdn.example.test/seg/1.m4s');
assert.ok(sourceElement.src.startsWith('http://127.0.0.1:43117/__m/token123/'), 'a <source> src is rewritten too');
// A same-origin src is left untouched.
audio.src = 'http://127.0.0.1:43117/assets/picture.jpg';
assert.equal(audio.src, 'http://127.0.0.1:43117/assets/picture.jpg');
// A data: URL is left untouched.
audio.src = 'data:audio/wav;base64,AAAA';
assert.equal(audio.src, 'data:audio/wav;base64,AAAA');

// window.open routes through the app (sign-in hosts get the app's own window,
// everything else the system browser) and opens no real window.
invokes.length = 0;
const opened = window.open('https://accounts.google.com/ServiceLogin?service=youtube');
assert.equal(opened, null, 'window.open opens nothing itself');
assert.equal(
  JSON.stringify(invokes.filter((call) => call.cmd === 'open_url').map((call) => call.payload)),
  JSON.stringify([{ url: 'https://accounts.google.com/ServiceLogin?service=youtube' }]),
);
// An empty window.open (about:blank, popup tricks) is left to the browser.
const empty = window.open('about:blank');
assert.notEqual(empty, null, 'an empty window.open still returns a window');

// A target="_blank" link click is routed, not left to the webview: WebView2
// does not always raise the new-window request for anchors.
invokes.length = 0;
const click = listeners.get('click');
assert.ok(click, 'a click listener is registered');
const anchor = Object.assign(new FakeElement(), {
  href: 'https://accounts.google.com/AddSession',
  nodeName: 'A',
  getAttribute(name) { return name === 'target' ? '_blank' : null; },
  closest() { return this; }
});
let prevented = false;
click({ button: 0, defaultPrevented: false, ctrlKey: false, metaKey: false, shiftKey: false, preventDefault() { prevented = true; }, stopPropagation() {}, target: anchor });
assert.ok(prevented, 'the click is not left to the webview');
assert.equal(
  JSON.stringify(invokes.filter((call) => call.cmd === 'open_url').map((call) => call.payload)),
  JSON.stringify([{ url: 'https://accounts.google.com/AddSession' }]),
);

// A plain left click on an ordinary link stays with the page.
invokes.length = 0;
prevented = false;
const plain = Object.assign(new FakeElement(), {
  href: 'http://127.0.0.1:43117/queue',
  nodeName: 'A',
  getAttribute() { return null; },
  closest() { return this; }
});
click({ button: 0, defaultPrevented: false, ctrlKey: false, metaKey: false, shiftKey: false, preventDefault() { prevented = true; }, stopPropagation() {}, target: plain });
assert.ok(!prevented, 'an ordinary click is not touched');
assert.equal(invokes.filter((call) => call.cmd === 'open_url').length, 0);

// A ctrl-click (the browser's "open in new window") is routed, as Electron's
// setWindowOpenHandler saw it.
prevented = false;
click({ button: 0, defaultPrevented: false, ctrlKey: true, metaKey: false, shiftKey: false, preventDefault() { prevented = true; }, stopPropagation() {}, target: plain });
assert.ok(prevented, 'a ctrl-click is routed');
assert.equal(
  JSON.stringify(invokes.filter((call) => call.cmd === 'open_url').map((call) => call.payload)),
  JSON.stringify([{ url: 'http://127.0.0.1:43117/queue' }]),
);

// Downloads: the bytes ride the raw invoke body with the name and extension
// in headers, the shape commands.rs expects.
invokes.length = 0;
const saved = await window.bitchordDesktop.downloads.save('AC/DC: Back in Black?', 'flac', new Uint8Array([1, 2, 3]));
const download = invokes.find((call) => call.cmd === 'downloads_save');
assert.ok(download, 'downloads_save is invoked');
assert.ok(download.payload instanceof Uint8Array, 'the bytes are the raw body');
assert.deepEqual(
  { name: download.options?.headers?.['x-bc-name'], ext: download.options?.headers?.['x-bc-ext'] },
  { name: 'AC/DC: Back in Black?', ext: 'flac' },
);

console.log('init.js: desktop API, bridge relay, fetch/XHR/WebSocket rewriting, media src, link routing and downloads all pass');
