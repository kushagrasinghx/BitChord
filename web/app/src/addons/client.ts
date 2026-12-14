import { BridgeCallError } from '@bitchord/shared/bridge';
import { getBridge } from '@/extension/bridge';
import { trackLog } from '@/playback/trackLog';
import { bestQualityOption, parseManifest, parseSearch, parseStream, isPlayable, QUALITY_KEY, type AddonManifest, type AddonStream, type AddonTrack } from './models';

/**
 * One addon server, and every question this app asks it (AddonClient.kt).
 * The requests go through the desktop app's main process (`addon.fetch`),
 * which has no CORS to answer to and adds addon auth's headers itself.
 */

/** Something about the addon or its URL that trying again won't fix. Shown to the user as is. */
export class AddonRejected extends Error {
  override readonly name = 'AddonRejected';
}

/** The addon is briefly not answering: down, overloaded, rate limiting. */
export class AddonUnavailable extends Error {
  override readonly name = 'AddonUnavailable';
}

/** The addon answered, and doesn't hold what was asked for. A miss, not a fault. */
export class AddonNotFound extends Error {
  override readonly name = 'AddonNotFound';
  constructor() {
    super('Not held by this addon');
  }
}

/** Re-fetched within a sitting, so a new settings schema or resource is picked up (MANIFEST_TTL_MS). */
const MANIFEST_TTL_MS = 10 * 60_000;
const SEARCH_TTL_MS = 10 * 60_000;
/** Short: a stream URL's expiry isn't ours to set. */
const STREAM_TTL_MS = 5 * 60_000;
const MAX_RETRIES = 2;
const BACKOFF_BASE_MS = 500;
const BACKOFF_CAP_MS = 8000;
/** The main process gives an addon 45 s; this waits a little longer for its answer. */
const CALL_TIMEOUT_MS = 50_000;
/** Circuit breaker: after 3 consecutive 5xx/timeout failures, trip a 5-minute cooldown. */
const CIRCUIT_FAILURE_THRESHOLD = 3;
const CIRCUIT_COOLDOWN_MS = 5 * 60_000;
const LATENCY_WINDOW = 8;
/** An ordinary word, so a working addon usually answers with rows (AddonClient.PROBE_QUERY). */
const PROBE_QUERY = 'music';

export type CircuitState = 'closed' | 'open' | 'half-open';

export interface AddonCircuitSnapshot {
  state: CircuitState;
  consecutiveFailures: number;
  cooldownUntil: number;
  avgLatencyMs: number | null;
  lastError: string | null;
}

/** The `atmos` hint's key, and its "off": a stereo row picked by hand must not be swapped for the Atmos one. */
const ATMOS_KEY = 'atmos';
const ATMOS_OFF = /^(0|false|off|no|none|never|stereo)$/i;

/**
 * A base URL from whatever was pasted: the addon's root or any `.json`
 * document under it, with the document dropped. The query is kept, and goes
 * with every request: an addon URL like `…/manifest.json?sources=tidal`
 * configures the addon through it, as its path can carry a private token.
 */
export function normalizeBase(raw: string): string {
  const trimmed = raw.trim();
  let url: URL;
  try {
    url = new URL(trimmed);
  } catch {
    return trimmed.replace(/\/+$/, '');
  }
  let path = url.pathname.replace(/\/+$/, '');
  const last = path.slice(path.lastIndexOf('/') + 1);
  if (/\.json$/i.test(last)) path = path.slice(0, -last.length).replace(/\/+$/, '');
  return `${url.protocol}//${url.host}${path}${url.search}`;
}

/** `{base}/{segments…}?{base query}&{params}`, each segment encoded so an id holding `/` can't change the endpoint. */
export function endpoint(base: string, segments: string[], params: Record<string, string> = {}): string {
  const url = new URL(base);
  url.pathname = `${url.pathname.replace(/\/+$/, '')}/${segments.map(encodeURIComponent).join('/')}`;
  for (const [key, value] of Object.entries(params)) url.searchParams.set(key, value);
  return url.toString();
}

export const manifestUrl = (base: string) => endpoint(base, ['manifest.json']);

/** An addon URL with its path and query hidden, for logs: both can carry the user's private token. */
export function redact(url: string): string {
  try {
    const { protocol, host } = new URL(url);
    return `${protocol}//${host}/***`;
  } catch {
    return '***';
  }
}

/** Answers shared while in flight and kept for [ttl] once they succeed (SharedCalls.kt). */
class SharedCalls<T> {
  private readonly entries = new Map<string, { promise: Promise<T>; doneAt: number | null }>();

  constructor(private readonly ttlMs: number) {}

  get(key: string, run: () => Promise<T>): Promise<T> {
    const held = this.entries.get(key);
    if (held && (held.doneAt === null || Date.now() - held.doneAt < this.ttlMs)) return held.promise;
    const entry: { promise: Promise<T>; doneAt: number | null } = { promise: Promise.resolve(null as T), doneAt: null };
    entry.promise = run().then(
      (value) => {
        entry.doneAt = Date.now();
        return value;
      },
      (error: unknown) => {
        if (this.entries.get(key) === entry) this.entries.delete(key);
        throw error;
      },
    );
    if (this.entries.size > 200) this.entries.clear();
    this.entries.set(key, entry);
    return entry.promise;
  }

  /** Completed answers only; calls on the wire stay shared. */
  clearCompleted(): void {
    for (const [key, entry] of this.entries) if (entry.doneAt !== null) this.entries.delete(key);
  }

  clear(): void {
    this.entries.clear();
  }
}

const keyOf = (...parts: string[]) => parts.map((p) => `${p.length}:${p}`).join('|');

export class AddonClient {
  readonly baseUrl: string;
  private readonly manifests = new SharedCalls<AddonManifest>(MANIFEST_TTL_MS);
  private readonly searches = new SharedCalls<AddonTrack[]>(SEARCH_TTL_MS);
  private readonly streams = new SharedCalls<AddonStream>(STREAM_TTL_MS);
  /** A 429 is about the server, not one request: everything waits it out. */
  private quietUntil = 0;
  /** Learned from the manifest or a `401 WWW-Authenticate: BitChord`; until then nothing is sent. */
  private authRequired = false;
  private consecutiveFailures = 0;
  private cooldownUntil = 0;
  private halfOpenInFlight = false;
  private lastError: string | null = null;
  private readonly latencies: number[] = [];

  /** [pickedQuality]: the `quality` value chosen for this addon, or null for its first option. */
  constructor(
    rawBaseUrl: string,
    private readonly pickedQuality: string | null = null,
  ) {
    this.baseUrl = normalizeBase(rawBaseUrl);
  }

  /** What the addon says it is, or a failure saying why it can't be used. */
  manifest(): Promise<AddonManifest> {
    return this.manifests.get(this.baseUrl, async () => {
      let manifest: AddonManifest;
      try {
        manifest = parseManifest(await this.fetchJson(manifestUrl(this.baseUrl)));
      } catch (error) {
        if (error instanceof AddonNotFound) throw new AddonRejected('No manifest at that URL');
        throw error;
      }
      if (!manifest.id) throw new AddonRejected('That URL answered, but not with an addon manifest');
      if (!isPlayable(manifest)) throw new AddonRejected(`This addon declares ${manifest.resources.join(', ')}; BitChord needs search`);
      if (manifest.requiresBitChordAuth) this.authRequired = true;
      return manifest;
    });
  }

  /** Any JSON document under the addon, for identifying one that names its manifest differently. */
  fetchDocument(url: string): Promise<unknown> {
    return this.fetchJson(url);
  }

  /** Whether `/search` answers, asked without a manifest. Zero rows is a success. */
  async probeSearch(): Promise<number> {
    return parseSearch(await this.fetchJson(endpoint(this.baseUrl, ['search'], { q: PROBE_QUERY }))).length;
  }

  /** Tracks the addon holds for [query]; [title] and [artist] go along apart so it can tell them from `q`. */
  async search(query: string, title = '', artist = ''): Promise<AddonTrack[]> {
    const q = query.trim();
    if (!q) return [];
    const params = await this.settingsFor(false);
    if (title.trim()) params.title = title.trim();
    if (artist.trim()) params.artist = artist.trim();
    return this.searches.get(keyOf(q, JSON.stringify(params)), async () => {
      trackLog.d(`addon search ${redact(this.baseUrl)} q="${q}" quality=${params[QUALITY_KEY] ?? ''}`);
      return parseSearch(await this.fetchJson(endpoint(this.baseUrl, ['search'], { ...params, q })));
    });
  }

  /** A playable URL for one of the addon's own ids. [stereoOnly]: a stereo row picked by hand. */
  async stream(
    trackId: string,
    stereoOnly = false,
    context?: { isrc?: string | null; durationSec?: number | null },
  ): Promise<AddonStream> {
    const params = await this.settingsFor(stereoOnly);
    if (context?.isrc?.trim()) params.isrc = context.isrc.trim();
    if (context?.durationSec != null && Number.isFinite(context.durationSec) && context.durationSec > 0) {
      params.durationSec = String(Math.round(context.durationSec));
    }
    return this.streams.get(keyOf(trackId, JSON.stringify(params)), async () =>
      parseStream(await this.fetchJson(endpoint(this.baseUrl, ['stream', trackId], params))),
    );
  }

  /**
   * The query parameters every request carries (AddonClient.settingsFor): the
   * addon's declared defaults first, then `quality` set to the listener's pick
   * from the addon's own list, else its first option. Desktop always asks for
   * the best: there is no metered connection to budget for. The manifest is
   * read best-effort, so an addon whose manifest is briefly down still searches.
   */
  private async settingsFor(stereoOnly: boolean): Promise<Record<string, string>> {
    const manifest = await this.manifest().catch(() => null);
    const declared = manifest?.settings ?? [];
    const params: Record<string, string> = {};
    for (const setting of declared) if (setting.key && setting.defaultValue !== null) params[setting.key] = setting.defaultValue;
    const options = declared.find((s) => s.key === QUALITY_KEY)?.options ?? [];
    const optionValues = options.map((o) => o.value);
    const chosen = !manifest
      ? this.pickedQuality
      : ((this.pickedQuality && optionValues.includes(this.pickedQuality) ? this.pickedQuality : null) ?? bestQualityOption(options) ?? optionValues[0] ?? null);
    params[QUALITY_KEY] = chosen ?? 'LOSSLESS';
    if (stereoOnly) {
      const atmos = declared.find((s) => s.key === ATMOS_KEY);
      if (!atmos) delete params[ATMOS_KEY];
      else params[ATMOS_KEY] = atmos.options.map((o) => o.value).find((v) => ATMOS_OFF.test(v)) ?? '0';
    }
    return params;
  }

  /** One GET through the main process, with the addon's own back-pressure and circuit breaker honoured. */
  private async fetchJson(url: string): Promise<unknown> {
    const bridge = getBridge();
    if (!bridge) throw new AddonUnavailable('Addons need the BitChord desktop app');

    const now = Date.now();
    if (this.cooldownUntil > now) {
      throw new AddonUnavailable(this.lastError ? `Addon in cooldown (${this.lastError})` : 'Addon in cooldown after repeated failures');
    }
    const isHalfOpenProbe = this.cooldownUntil > 0 && this.cooldownUntil <= now;
    if (isHalfOpenProbe && this.halfOpenInFlight) {
      throw new AddonUnavailable('Addon recovery probe in flight');
    }
    if (isHalfOpenProbe) this.halfOpenInFlight = true;

    const recordSuccess = (elapsedMs: number) => {
      this.consecutiveFailures = 0;
      this.cooldownUntil = 0;
      this.halfOpenInFlight = false;
      this.lastError = null;
      this.latencies.push(elapsedMs);
      if (this.latencies.length > LATENCY_WINDOW) this.latencies.shift();
    };

    const recordTransientFailure = (reason: string) => {
      this.halfOpenInFlight = false;
      this.consecutiveFailures += 1;
      this.lastError = reason;
      if (isHalfOpenProbe || this.consecutiveFailures >= CIRCUIT_FAILURE_THRESHOLD) {
        this.cooldownUntil = Date.now() + CIRCUIT_COOLDOWN_MS;
        trackLog.w(`addon circuit open for 5m (${redact(this.baseUrl)}): ${reason}`);
      }
    };

    for (let attempt = 0; ; attempt++) {
      const wait = this.quietUntil - Date.now();
      if (wait > 0) await new Promise((r) => setTimeout(r, wait));
      const started = performance.now();
      let response;
      try {
        response = await bridge.call('addon.fetch', { url, auth: this.authRequired }, { timeoutMs: CALL_TIMEOUT_MS });
      } catch (error) {
        if (error instanceof BridgeCallError) {
          if (error.code === 'unauthenticated' || error.code === 'forbidden') {
            this.halfOpenInFlight = false;
            throw new AddonRejected(error.message);
          }
          recordTransientFailure(error.message);
          throw new AddonUnavailable(error.message);
        }
        this.halfOpenInFlight = false;
        throw error;
      }
      if (response.authed) this.authRequired = true;
      const { status } = response;
      const elapsedMs = Math.round(performance.now() - started);
      if (status >= 200 && status < 300) {
        if (!response.body.trim()) {
          this.halfOpenInFlight = false;
          throw new AddonRejected('Empty response');
        }
        try {
          const parsed = JSON.parse(response.body) as unknown;
          recordSuccess(elapsedMs);
          return parsed;
        } catch {
          this.halfOpenInFlight = false;
          throw new AddonRejected('The addon didn’t answer with JSON');
        }
      }
      if (status === 404) {
        recordSuccess(elapsedMs);
        throw new AddonNotFound();
      }
      // A 5xx is a bad minute, worth asking again next track; a 4xx won't change by retrying.
      if (status >= 500) {
        recordTransientFailure(`HTTP ${status}`);
        throw new AddonUnavailable(`HTTP ${status}`);
      }
      if (status !== 429) {
        this.halfOpenInFlight = false;
        throw new AddonRejected(`HTTP ${status}`);
      }
      if (attempt >= MAX_RETRIES) {
        recordTransientFailure('Rate limited (HTTP 429)');
        throw new AddonUnavailable('This addon is rate limiting BitChord');
      }
      const stated = Number(response.headers['retry-after']) * 1000;
      const backoff = Math.min(BACKOFF_CAP_MS, Math.max(BACKOFF_BASE_MS, Number.isFinite(stated) && stated > 0 ? stated : BACKOFF_BASE_MS << attempt));
      this.quietUntil = Date.now() + backoff;
    }
  }

  /** Current circuit breaker and rolling latency snapshot for health UI & diagnostics. */
  getCircuitSnapshot(): AddonCircuitSnapshot {
    const now = Date.now();
    const state: CircuitState = this.cooldownUntil > now ? 'open' : this.cooldownUntil > 0 ? 'half-open' : 'closed';
    const avgLatencyMs = this.latencies.length ? Math.round(this.latencies.reduce((a, b) => a + b, 0) / this.latencies.length) : null;
    return {
      state,
      consecutiveFailures: this.consecutiveFailures,
      cooldownUntil: this.cooldownUntil,
      avgLatencyMs,
      lastError: this.lastError,
    };
  }

  resetCircuit(): void {
    this.consecutiveFailures = 0;
    this.cooldownUntil = 0;
    this.halfOpenInFlight = false;
    this.lastError = null;
  }

  /** Whether this computer can get addon auth's credentials for this addon, without asking the addon. */
  async checkAuth(): Promise<void> {
    const bridge = getBridge();
    if (!bridge) throw new AddonUnavailable('Addons need the BitChord desktop app');
    try {
      await bridge.call('addon.checkAuth', { url: this.baseUrl }, { timeoutMs: 30_000 });
    } catch (error) {
      if (error instanceof BridgeCallError && error.code === 'unauthenticated') throw new AddonRejected(error.message);
      throw new AddonUnavailable(error instanceof Error ? error.message : String(error));
    }
  }

  /** For an explicit retry: the next lookups ask the network again. */
  clearCompletedTrackCalls(): void {
    this.searches.clearCompleted();
    this.streams.clearCompleted();
  }

  clear(): void {
    this.manifests.clear();
    this.searches.clear();
    this.streams.clear();
    this.quietUntil = 0;
    this.authRequired = false;
    this.resetCircuit();
    this.latencies.length = 0;
  }
}
