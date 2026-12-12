import type { LyricsSourceId } from './sources';

export type ProviderBucket = 'regional' | 'global';
export type ProviderOutcome = 'word' | 'line' | 'plain' | 'missing';

interface ProviderStat {
  wordHits: number;
  lineHits: number;
  plainHits: number;
  misses: number;
  avgLatencyMs: number;
  samples: number;
  updatedAt: number;
}

type StatsStore = Record<ProviderBucket, Partial<Record<LyricsSourceId, ProviderStat>>>;

const KEY = 'bitchord:lyrics-provider-stats';
const INDIC_RE = /[\u0900-\u0DFF]/;

export function detectLyricsBucket(title: string, artist: string): ProviderBucket {
  const combined = `${title} ${artist}`;
  if (INDIC_RE.test(combined)) return 'regional';
  if (/\b(?:bollywood|tollywood|punjabi|bengali|tamil|telugu|malayalam|kannada|marathi|rabindra|sufi|ghazal|arijit|shreya|pritam|anupam|rahman|diljit|sidhu|karan aujla|nucleya|coke studio)\b/i.test(combined)) {
    return 'regional';
  }
  return 'global';
}

function emptyStore(): StatsStore {
  return { regional: {}, global: {} };
}

function loadStats(): StatsStore {
  if (typeof localStorage === 'undefined') return emptyStore();
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? '{}') as Partial<StatsStore>;
    return {
      regional: raw.regional && typeof raw.regional === 'object' ? raw.regional : {},
      global: raw.global && typeof raw.global === 'object' ? raw.global : {},
    };
  } catch {
    return emptyStore();
  }
}

function saveStats(store: StatsStore) {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(KEY, JSON.stringify(store));
  } catch {
    // Ignore quota errors.
  }
}

export function recordProviderOutcome(
  source: LyricsSourceId,
  outcome: ProviderOutcome,
  latencyMs: number,
  bucket: ProviderBucket,
) {
  const store = loadStats();
  const prev = store[bucket][source] ?? {
    wordHits: 0,
    lineHits: 0,
    plainHits: 0,
    misses: 0,
    avgLatencyMs: latencyMs,
    samples: 0,
    updatedAt: Date.now(),
  };

  // Gentle decay so stats stay responsive to provider changes over time.
  const decay = prev.samples >= 30 ? 0.92 : 1;
  const next: ProviderStat = {
    wordHits: prev.wordHits * decay + (outcome === 'word' ? 1 : 0),
    lineHits: prev.lineHits * decay + (outcome === 'line' ? 1 : 0),
    plainHits: prev.plainHits * decay + (outcome === 'plain' ? 1 : 0),
    misses: prev.misses * decay + (outcome === 'missing' ? 1 : 0),
    avgLatencyMs:
      prev.samples === 0
        ? latencyMs
        : Math.round(prev.avgLatencyMs * 0.75 + Math.min(8000, Math.max(50, latencyMs)) * 0.25),
    samples: Math.min(40, prev.samples + 1),
    updatedAt: Date.now(),
  };

  store[bucket][source] = next;
  saveStats(store);
}

function providerScore(stat: ProviderStat | undefined): number {
  if (!stat || stat.samples < 2) return 0;
  const total = stat.wordHits + stat.lineHits + stat.plainHits + stat.misses;
  if (total <= 0) return 0;
  const qualityPoints = stat.wordHits * 3.2 + stat.lineHits * 1.7 + stat.plainHits * 0.6 - stat.misses * 0.45;
  const hitRate = qualityPoints / total;
  const latencyPenalty = Math.min(0.6, stat.avgLatencyMs / 6000);
  return hitRate - latencyPenalty;
}

/**
 * Re-ranks enabled sources using adaptive hit-rate & quality telemetry.
 * Genius stays last unless its score strongly beats alternatives, since it is a scraper fallback.
 */
export function rankEnabledSources(
  sources: readonly LyricsSourceId[],
  bucket: ProviderBucket,
): LyricsSourceId[] {
  const store = loadStats();
  const bucketStats = store[bucket];
  const baseIndex = new Map<LyricsSourceId, number>(sources.map((id, i) => [id, i]));

  return [...sources].sort((a, b) => {
    const scoreA = providerScore(bucketStats[a]);
    const scoreB = providerScore(bucketStats[b]);
    if (Math.abs(scoreB - scoreA) > 0.12) {
      return scoreB - scoreA;
    }
    return (baseIndex.get(a) ?? 0) - (baseIndex.get(b) ?? 0);
  });
}
