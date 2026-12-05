/**
 * A small `browser.*` (WebExtension) API implemented on Electron, so the
 * companion extension's own code (web/extension/lib, entrypoints/background)
 * runs unchanged in the desktop app's main process.
 *
 * What maps to what:
 * - storage.local          → a JSON file in userData
 * - cookies                → the app session's cookie jar
 * - declarativeNetRequest  → session.webRequest (page requests) and the
 *                            fetch wrapper below (the "extension's own"
 *                            requests, DNR's tabIds: [-1])
 * - tabs / scripting       → in-app BrowserWindows
 * - permissions            → always granted (the desktop app is the extension)
 * - runtime messaging      → IPC with the app window (see main.ts / preload.ts)
 */
import { app, BrowserWindow, type Session } from 'electron';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

type Listener<A extends unknown[] = any[]> = (...args: A) => unknown;

function event<A extends unknown[] = any[]>() {
  const listeners = new Set<Listener<A>>();
  return {
    addListener: (l: Listener<A>) => void listeners.add(l),
    removeListener: (l: Listener<A>) => void listeners.delete(l),
    hasListener: (l: Listener<A>) => listeners.has(l),
    listeners,
    emit: (...args: A) => [...listeners].map((l) => l(...args)),
  };
}

export const RUNTIME_ID = 'bitchord-desktop';
const EXTENSION_BASE = `chrome-extension://${RUNTIME_ID}`;

let ses: Session | null = null;
let appWindow: () => BrowserWindow | null = () => null;
/** Opens one of the extension's own pages (discord.html, grant.html). */
let extensionPage: (path: string) => Promise<void> = async () => {};
/** Lets main.ts take a URL (a sign-in) instead of opening a window for it. */
let openTab: (url: string) => boolean = () => false;

// ---- storage.local ---------------------------------------------------------------

let store: Record<string, unknown> | null = null;
const storeFile = () => join(app.getPath('userData'), 'extension-storage.json');

function loadStore(): Record<string, unknown> {
  if (store) return store;
  try {
    store = existsSync(storeFile()) ? JSON.parse(readFileSync(storeFile(), 'utf8')) : {};
  } catch {
    store = {};
  }
  return store!;
}

let saveTimer: NodeJS.Timeout | undefined;
function saveStore(): void {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    try {
      writeFileSync(storeFile(), JSON.stringify(store ?? {}));
    } catch (error) {
      console.error('BitChord: saving extension storage failed', error);
    }
  }, 100);
}

const storageChanged = event<[Record<string, { oldValue?: unknown; newValue?: unknown }>, string]>();

const clone = <T>(v: T): T => (v === undefined ? v : JSON.parse(JSON.stringify(v)));

const local = {
  async get(keys?: string | string[] | Record<string, unknown> | null) {
    const s = loadStore();
    if (keys == null) return clone(s);
    const out: Record<string, unknown> = {};
    if (typeof keys === 'string') keys = [keys];
    if (Array.isArray(keys)) {
      for (const k of keys) if (k in s) out[k] = clone(s[k]);
    } else {
      for (const [k, d] of Object.entries(keys)) out[k] = k in s ? clone(s[k]) : d;
    }
    return out;
  },
  async set(items: Record<string, unknown>) {
    const s = loadStore();
    const changes: Record<string, { oldValue?: unknown; newValue?: unknown }> = {};
    for (const [k, v] of Object.entries(items)) {
      changes[k] = { oldValue: s[k], newValue: clone(v) };
      s[k] = clone(v);
    }
    saveStore();
    storageChanged.emit(changes, 'local');
  },
  async remove(keys: string | string[]) {
    const s = loadStore();
    const changes: Record<string, { oldValue?: unknown }> = {};
    for (const k of typeof keys === 'string' ? [keys] : keys) {
      if (k in s) {
        changes[k] = { oldValue: s[k] };
        delete s[k];
      }
    }
    saveStore();
    storageChanged.emit(changes, 'local');
  },
};

// ---- declarativeNetRequest ----------------------------------------------------------

interface HeaderOp {
  header: string;
  operation: 'set' | 'remove' | 'append';
  value?: string;
}
interface Rule {
  id: number;
  priority?: number;
  condition: { urlFilter?: string; initiatorDomains?: string[]; tabIds?: number[]; resourceTypes?: string[] };
  action: { type: string; requestHeaders?: HeaderOp[]; responseHeaders?: HeaderOp[] };
}
interface CompiledRule extends Rule {
  regex: RegExp;
}

const dynamicRules = new Map<number, CompiledRule>();
const sessionRules = new Map<number, CompiledRule>();

/** DNR urlFilter syntax (`||`, `|`, `*`, `^`) as a regular expression. */
function compileFilter(filter = '*'): RegExp {
  let source = '';
  let rest = filter;
  if (rest.startsWith('||')) {
    source = '^[a-z][a-z0-9+.-]*://([^/?#]*\\.)?';
    rest = rest.slice(2);
  } else if (rest.startsWith('|')) {
    source = '^';
    rest = rest.slice(1);
  }
  let end = '';
  if (rest.endsWith('|')) {
    end = '$';
    rest = rest.slice(0, -1);
  }
  for (const ch of rest) {
    if (ch === '*') source += '.*';
    else if (ch === '^') source += '(?:[^a-zA-Z0-9_.%-]|$)';
    else source += ch.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&');
  }
  return new RegExp(source + end, 'i');
}

function updateRules(target: Map<number, CompiledRule>, opts: { removeRuleIds?: number[]; addRules?: Rule[] }): void {
  for (const id of opts.removeRuleIds ?? []) target.delete(id);
  for (const rule of opts.addRules ?? []) target.set(rule.id, { ...rule, regex: compileFilter(rule.condition.urlFilter) });
}

/** Requests the app window makes (DNR: initiatorDomains = the site) or the main process makes (tabIds: [-1]). */
type Source = 'page' | 'own';

const PAGE_TYPES: Record<string, string> = { xhr: 'xmlhttprequest', media: 'media' };

function matching(url: string, source: Source, resourceType?: string): CompiledRule[] {
  const out: CompiledRule[] = [];
  for (const rules of [dynamicRules, sessionRules]) {
    for (const rule of rules.values()) {
      if (rule.action.type !== 'modifyHeaders') continue;
      const own = rule.condition.tabIds?.includes(-1) ?? false;
      if (source === 'own' ? !own : own) continue;
      if (source === 'page' && rule.condition.resourceTypes && resourceType) {
        const t = PAGE_TYPES[resourceType] ?? resourceType;
        if (!rule.condition.resourceTypes.includes(t)) continue;
      }
      if (rule.regex.test(url)) out.push(rule);
    }
  }
  // Lowest priority first, so the highest priority's operation is applied last and wins.
  return out.sort((a, b) => (a.priority ?? 1) - (b.priority ?? 1));
}

/** Applies header operations to a plain header record (case-insensitive names). */
export function applyHeaderOps(headers: Record<string, string | string[]>, ops: HeaderOp[]): void {
  for (const op of ops) {
    const lower = op.header.toLowerCase();
    const existing = Object.keys(headers).filter((k) => k.toLowerCase() === lower);
    if (op.operation === 'remove') {
      for (const k of existing) delete headers[k];
    } else if (op.operation === 'set') {
      for (const k of existing) delete headers[k];
      headers[op.header] = op.value ?? '';
    } else if (op.operation === 'append') {
      const prev = existing.length ? headers[existing[0]!] : undefined;
      for (const k of existing) delete headers[k];
      headers[op.header] = prev ? `${Array.isArray(prev) ? prev.join(', ') : prev}; ${op.value ?? ''}` : (op.value ?? '');
    }
  }
}

function installWebRequest(session: Session): void {
  const isApp = (webContentsId?: number) => {
    const win = appWindow();
    return !!win && !win.isDestroyed() && webContentsId === win.webContents.id;
  };

  session.webRequest.onBeforeSendHeaders((details, callback) => {
    if (!isApp(details.webContentsId)) return callback({});
    const rules = matching(details.url, 'page', details.resourceType);
    if (!rules.length) return callback({});
    const headers = { ...details.requestHeaders } as Record<string, string>;
    for (const rule of rules) applyHeaderOps(headers, rule.action.requestHeaders ?? []);
    callback({ requestHeaders: headers });
  });

  session.webRequest.onHeadersReceived((details, callback) => {
    if (!isApp(details.webContentsId)) return callback({});
    const rules = matching(details.url, 'page', details.resourceType);
    const ops = rules.flatMap((r) => r.action.responseHeaders ?? []);
    if (!ops.length) return callback({});
    const headers = { ...(details.responseHeaders ?? {}) } as Record<string, string[]>;
    applyHeaderOps(headers as Record<string, string | string[]>, ops);
    for (const k of Object.keys(headers)) if (!Array.isArray(headers[k])) headers[k] = [headers[k] as unknown as string];
    callback({ responseHeaders: headers });
  });
}

/**
 * The main process's `fetch`: the app session's network stack (its cookie
 * jar when `credentials: 'include'`), with the DNR session rules for the
 * extension's own requests applied to the headers first.
 */
async function ownFetch(input: RequestInfo | URL, init: RequestInit = {}): Promise<Response> {
  if (!ses) throw new TypeError('BitChord: network is not ready yet');
  const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
  const headers: Record<string, string> = {};
  new Headers(init.headers ?? (input instanceof Request ? input.headers : undefined)).forEach((v, k) => (headers[k] = v));
  for (const rule of matching(url, 'own')) applyHeaderOps(headers, rule.action.requestHeaders ?? []);
  const credentials = init.credentials ?? 'omit';
  return ses.fetch(url, {
    ...init,
    headers,
    credentials,
    // Cookies from the jar only when asked for; an explicit Cookie header (Spotify's token) is kept either way.
    ...({ useSessionCookies: credentials === 'include' } as object),
    bypassCustomProtocolHandlers: true,
  } as RequestInit);
}

// ---- cookies ------------------------------------------------------------------------

const cookieChanged = event<[{ cookie: Electron.Cookie & { domain: string }; removed: boolean; cause: string }]>();

// ---- tabs (in-app windows) -----------------------------------------------------------

const tabs = new Map<number, BrowserWindow>();
let nextTabId = 1;

export function openAuthWindow(url: string, opts: { parent?: BrowserWindow | null; closeOn?: RegExp } = {}): BrowserWindow {
  const win = new BrowserWindow({
    width: 520,
    height: 720,
    parent: opts.parent ?? undefined,
    autoHideMenuBar: true,
    backgroundColor: '#1f1f1f',
    webPreferences: { session: ses!, contextIsolation: true, sandbox: true },
  });
  const id = nextTabId++;
  tabs.set(id, win);
  (win as BrowserWindow & { tabId?: number }).tabId = id;
  win.on('closed', () => tabs.delete(id));
  if (opts.closeOn) {
    const check = (_: unknown, target: string) => {
      if (opts.closeOn!.test(target)) setTimeout(() => !win.isDestroyed() && win.close(), 800);
    };
    win.webContents.on('did-navigate', check);
  }
  void win.loadURL(url);
  return win;
}

function tabOf(win: BrowserWindow) {
  const id = (win as BrowserWindow & { tabId?: number }).tabId!;
  return { id, url: win.isDestroyed() ? '' : win.webContents.getURL(), active: win.isFocused() };
}

function patternRegex(pattern: string): RegExp {
  return new RegExp('^' + pattern.split('*').map((p) => p.replace(/[.+?^${}()|[\]\\/]/g, '\\$&')).join('.*') + '$');
}

// ---- the `browser` object ----------------------------------------------------------------

const onMessage = event<[unknown, { id: string; origin?: string; url?: string }, (r: unknown) => void]>();
const onConnect = event<[unknown]>();
const onInstalled = event();
const onStartup = event();

export const browser = {
  runtime: {
    id: RUNTIME_ID,
    getURL: (path: string) => `${EXTENSION_BASE}${path.startsWith('/') ? '' : '/'}${path}`,
    getManifest: () => ({ version: app.getVersion(), manifest_version: 3, name: 'BitChord Desktop' }),
    getPlatformInfo: async () => ({ os: process.platform === 'win32' ? 'win' : process.platform, arch: process.arch }),
    onMessage,
    onConnect,
    onMessageExternal: event(),
    onConnectExternal: event(),
    onInstalled,
    onStartup,
    lastError: undefined,
  },
  storage: { local, session: local, onChanged: storageChanged },
  cookies: {
    async get({ url, name }: { url: string; name: string }) {
      const [cookie] = await ses!.cookies.get({ url, name });
      return cookie ?? null;
    },
    async getAll(filter: Electron.CookiesGetFilter) {
      return ses!.cookies.get(filter);
    },
    onChanged: cookieChanged,
  },
  declarativeNetRequest: {
    async updateDynamicRules(opts: { removeRuleIds?: number[]; addRules?: Rule[] }) {
      updateRules(dynamicRules, opts);
    },
    async updateSessionRules(opts: { removeRuleIds?: number[]; addRules?: Rule[] }) {
      updateRules(sessionRules, opts);
    },
  },
  permissions: {
    contains: async () => true,
    request: async () => true,
  },
  tabs: {
    async create({ url }: { url: string; active?: boolean }) {
      if (url.startsWith(EXTENSION_BASE)) {
        await extensionPage(new URL(url).pathname);
        return { id: -1, url };
      }
      if (openTab(url)) return { id: -1, url };
      const closeOn = /accounts\.spotify\.com/.test(url) ? /^https:\/\/open\.spotify\.com\//
        : /accounts\.google\.com/.test(url) ? /^https:\/\/music\.youtube\.com\//
        : undefined;
      return tabOf(openAuthWindow(url, { parent: appWindow(), closeOn }));
    },
    async query({ url }: { url?: string | string[] } = {}) {
      const patterns = (url === undefined ? [] : Array.isArray(url) ? url : [url]).map(patternRegex);
      return [...tabs.values()]
        .filter((w) => !w.isDestroyed())
        .map(tabOf)
        .filter((t) => !patterns.length || patterns.some((p) => p.test(t.url)));
    },
    async remove(id: number | number[]) {
      for (const i of Array.isArray(id) ? id : [id]) tabs.get(i)?.close();
    },
  },
  scripting: {
    async executeScript({ target, func, args = [] }: { target: { tabId: number }; func: (...a: unknown[]) => unknown; args?: unknown[] }) {
      const win = tabs.get(target.tabId);
      if (!win || win.isDestroyed()) throw new Error(`No tab ${target.tabId}`);
      const result = await win.webContents.executeJavaScript(`(${func.toString()})(...${JSON.stringify(args)})`, true);
      return [{ result }];
    },
  },
};

/** WXT's entrypoint wrapper: the background's main runs once the shim is initialised. */
let backgroundMain: (() => void) | null = null;
export function defineBackground(main: (() => void) | { main: () => void }) {
  backgroundMain = typeof main === 'function' ? main : main.main;
  return {};
}

export function initShim(options: {
  session: Session;
  appWindow: () => BrowserWindow | null;
  extensionPage: (path: string) => Promise<void>;
  openTab?: (url: string) => boolean;
  firstRun: boolean;
}): void {
  ses = options.session;
  appWindow = options.appWindow;
  extensionPage = options.extensionPage;
  if (options.openTab) openTab = options.openTab;
  (globalThis as { fetch: typeof fetch }).fetch = ownFetch as typeof fetch;
  installWebRequest(ses);
  ses.cookies.on('changed', (_e, cookie, cause, removed) => {
    cookieChanged.emit({ cookie: { ...cookie, domain: cookie.domain ?? '' }, removed, cause });
  });
  backgroundMain?.();
  // Dynamic rules don't persist across runs here, so both events fire every launch.
  if (options.firstRun) onInstalled.emit({ reason: 'install' });
  onStartup.emit();
}
