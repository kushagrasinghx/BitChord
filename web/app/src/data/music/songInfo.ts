import { collect, fetchAlbum, fetchTrackLinks, runsText, type Raw } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import { getMusicClient } from '@/playback/youtube/innertube';

export interface SongCredit {
  role: string;
  names: string[];
  text: string;
}

export interface SongInfoData {
  album: string | null;
  releaseYear: string | null;
  releaseDate: string | null;
  views: string | null;
  likes: string | null;
  comments: string | null;
  credits: SongCredit[];
  failed: boolean;
}

/**
 * YouTube-style short count matching Android `SongInfoRepository.compactCount`:
 * 950 -> "950", 1234 -> "1.2K", 100000 -> "100K", 2345678 -> "2.3M".
 * Truncates rather than rounds so 999999 never formats as "1000K".
 */
export function compactCount(raw: string): string {
  if (!/^\d+$/.test(raw.trim())) return raw;
  const n = Number(raw.trim());
  if (!Number.isFinite(n) || n < 0) return raw;
  const units: [number, string][] = [
    [1_000_000_000, 'B'],
    [1_000_000, 'M'],
    [1_000, 'K'],
  ];
  for (const [unit, suffix] of units) {
    if (n >= unit) {
      const whole = Math.floor(n / unit);
      if (whole >= 10) return `${whole}${suffix}`;
      const tenth = Math.floor(((n % unit) * 10) / unit);
      return tenth === 0 ? `${whole}${suffix}` : `${whole}.${tenth}${suffix}`;
    }
  }
  return String(n);
}

function splitCreditNames(strings: string[]): string[] {
  const joined = strings.join('').trim();
  if (!joined) return [];
  const parts = joined
    .split(/\r?\n+|\s*[•·]\s*|\s*,\s+(?=[A-Z"'(\u00C0-\u024F])/)
    .map((s) => s.trim().replace(/[,•·]+$/, '').trim())
    .filter(Boolean);
  return parts.length ? parts : [joined];
}

function dedupeCredits(credits: SongCredit[]): SongCredit[] {
  const seen = new Set<string>();
  const out: SongCredit[] = [];
  for (const credit of credits) {
    const key = `${credit.role.toLowerCase()}::${credit.text.toLowerCase()}`;
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(credit);
  }
  return out;
}

function nodeText(node: unknown): string {
  if (typeof node === 'string') return node;
  if (Array.isArray(node)) return node.map(nodeText).join('');
  if (!node || typeof node !== 'object') return '';
  const obj = node as Raw;
  const direct = runsText(obj);
  if (direct) return direct;
  if ('text' in obj) return nodeText(obj.text);
  if ('content' in obj && typeof obj.content === 'string') return obj.content;
  return '';
}

function rendererText(node: unknown): string {
  const nested = collect(node, 'text')
    .map((t) => nodeText(t))
    .find((s) => s.trim().length > 0);
  return nested || nodeText(node);
}

function cleanRole(raw: string): string {
  return raw.trim().replace(/:+$/, '').trim();
}

/** Parses `MPTC*` song credits browse pages and shelf fallbacks (Android `parseCreditsPage`). */
export function parseSongCreditsPage(root: unknown): SongCredit[] {
  const credits: SongCredit[] = [];

  for (const section of collect(root, 'dismissableDialogContentSectionRenderer')) {
    const role = cleanRole(nodeText(section.title));
    const names = splitCreditNames([nodeText(section.subtitle)]);
    if (role && names.length) credits.push({ role, names, text: names.join(', ') });
  }
  if (credits.length) return dedupeCredits(credits);

  for (const item of collect(root, 'musicResponsiveListItemRenderer')) {
    const flex = Array.isArray(item.flexColumns) ? item.flexColumns : [];
    const role = cleanRole(rendererText(flex[0]));
    const rawNames =
      flex.length > 1
        ? flex.slice(1).flatMap((col) => splitCreditNames([rendererText(col)]))
        : splitCreditNames([nodeText(item.subtitle)]);
    if (role && rawNames.length) credits.push({ role, names: rawNames, text: rawNames.join(', ') });
  }
  if (credits.length) return dedupeCredits(credits);

  for (const shelf of [...collect(root, 'musicShelfRenderer'), ...collect(root, 'musicCarouselShelfRenderer')]) {
    const role = cleanRole(nodeText(shelf.header));
    const contents = Array.isArray(shelf.contents) ? shelf.contents : [];
    const names = contents.flatMap((c) => splitCreditNames([nodeText(c)]));
    if (role && names.length) credits.push({ role, names, text: names.join(', ') });
  }
  return dedupeCredits(credits);
}

/** Extracts `Released on: YYYY-MM-DD` from catalogue track descriptions. */
export function parseReleaseDateFromDescription(description: string | null | undefined): string | null {
  if (!description) return null;
  for (const line of description.split(/\r?\n/)) {
    const match = /^Released on:\s*(\d{4}-\d{2}-\d{2})$/i.exec(line.trim());
    if (match) return match[1]!;
  }
  return null;
}

function withDigit(text: string): string | null {
  const trimmed = text.trim();
  return /\d/.test(trimmed) ? trimmed : null;
}

export function parseMusicSectionCredits(root: unknown): SongCredit[] {
  const sections = collect(root, 'videoDescriptionMusicSectionRenderer');
  if (!sections.length) return [];
  const credits: SongCredit[] = [];
  for (const section of sections) {
    const rows = [
      ...collect(section, 'infoRowRenderer'),
      ...collect(section, 'metadataRowRenderer'),
      ...collect(section, 'premiumMetadataRowRenderer'),
    ];
    for (const row of rows) {
      const role = nodeText(row.title).trim();
      const value = [
        nodeText(row.defaultMetadata),
        nodeText(row.expandedMetadata),
        nodeText(row.contents),
        nodeText(row.content),
      ]
        .join('')
        .replace(/\n/g, ' ')
        .trim();
      const names = splitCreditNames([value]);
      if (role && names.length) credits.push({ role, names, text: names.join(', ') });
    }
    if (!credits.length) {
      for (const lockup of collect(section, 'carouselLockupRenderer')) {
        for (const row of collect(lockup, 'infoRowRenderer')) {
          const role = nodeText(row.title).trim();
          const value = `${nodeText(row.defaultMetadata)}${nodeText(row.expandedMetadata)}`.trim();
          if (role && value) credits.push({ role, names: [value], text: value });
        }
      }
    }
  }
  return dedupeCredits(credits);
}

export function parseWatchPlayerInfo(playerData: unknown, videoId: string): {
  releaseDate: string | null;
  views: string | null;
} {
  const details = (playerData as Raw | undefined)?.videoDetails as Raw | undefined;
  if (!details || details.videoId !== videoId) {
    return { releaseDate: null, views: null };
  }
  const rawViews = typeof details.viewCount === 'string' ? details.viewCount : null;
  const views = rawViews && /^\d+$/.test(rawViews) ? rawViews : null;
  const desc = typeof details.shortDescription === 'string' ? details.shortDescription : null;
  return { releaseDate: parseReleaseDateFromDescription(desc), views };
}

export function parseWatchNextInfo(nextData: unknown): {
  likes: string | null;
  comments: string | null;
  credits: SongCredit[];
} {
  const primary = collect(nextData, 'videoPrimaryInfoRenderer')[0];
  let likes: string | null = null;
  if (primary) {
    const newLike = collect(primary, 'likeButtonViewModel')
      .flatMap((lb) => collect(lb, 'buttonViewModel'))
      .map((btn) => (typeof btn.title === 'string' ? withDigit(btn.title) : null))
      .find(Boolean);
    const oldLike = collect(primary, 'toggleButtonRenderer')
      .find((tb) => (tb.defaultIcon as Raw | undefined)?.iconType === 'LIKE')
      ?.defaultText;
    likes = newLike ?? (oldLike ? withDigit(nodeText(oldLike)) : null);
  }
  if (!likes) {
    likes =
      collect(nextData, 'likeButtonViewModel')
        .flatMap((lb) => collect(lb, 'buttonViewModel'))
        .map((btn) => (typeof btn.title === 'string' ? withDigit(btn.title) : null))
        .find(Boolean) ?? null;
  }

  const commentsFromHeader = collect(nextData, 'commentsHeaderRenderer')
    .map((h) => withDigit(nodeText(h.countText)))
    .find(Boolean);
  const commentsFromEntry = collect(nextData, 'commentsEntryPointHeaderRenderer')
    .map((h) => withDigit(nodeText(h.commentCount)))
    .find(Boolean);
  const commentsFromPanel = collect(nextData, 'engagementPanelSectionListRenderer')
    .filter(
      (p) =>
        p.targetId === 'engagement-panel-comments-section' ||
        p.panelIdentifier === 'engagement-panel-comments-section',
    )
    .flatMap((p) => collect(p, 'engagementPanelTitleHeaderRenderer'))
    .map((h) => withDigit(nodeText(h.contextualInfo)))
    .find(Boolean);

  return {
    likes,
    comments: commentsFromHeader ?? commentsFromEntry ?? commentsFromPanel ?? null,
    credits: parseMusicSectionCredits(nextData),
  };
}

function findCreditsBrowseEndpoint(root: unknown, videoId: string): { browseId: string; params?: string } | null {
  const isCreditsBrowse = (browse: Raw) => {
    const id = typeof browse.browseId === 'string' ? browse.browseId : '';
    const supported = browse.browseEndpointContextSupportedConfigs as Raw | undefined;
    const config = supported?.browseEndpointContextMusicConfig as Raw | undefined;
    const pageType = typeof config?.pageType === 'string' ? config.pageType : '';
    return pageType.includes('CREDIT') || id.startsWith('MPTC');
  };

  const rows = collect(root, 'playlistPanelVideoRenderer').filter((r) => r.videoId === videoId);
  const scopes: unknown[] = rows.length ? [...rows, root] : [root];
  for (const scope of scopes) {
    const items = collect(scope, 'menuNavigationItemRenderer');
    for (const nav of items) {
      const browse = (nav.navigationEndpoint as Raw | undefined)?.browseEndpoint as Raw | undefined;
      if (browse && isCreditsBrowse(browse) && typeof browse.browseId === 'string') {
        return {
          browseId: browse.browseId,
          ...(typeof browse.params === 'string' ? { params: browse.params } : {}),
        };
      }
    }
    for (const nav of items) {
      const browse = (nav.navigationEndpoint as Raw | undefined)?.browseEndpoint as Raw | undefined;
      if (browse && /credit/i.test(nodeText(nav)) && typeof browse.browseId === 'string') {
        return {
          browseId: browse.browseId,
          ...(typeof browse.params === 'string' ? { params: browse.params } : {}),
        };
      }
    }
  }
  const direct = collect(root, 'browseEndpoint').find(isCreditsBrowse);
  return direct && typeof direct.browseId === 'string'
    ? {
        browseId: direct.browseId,
        ...(typeof direct.params === 'string' ? { params: direct.params } : {}),
      }
    : null;
}

async function fetchYtmCredits(videoId: string): Promise<SongCredit[]> {
  const yt = await getMusicClient();
  try {
    const direct = await yt.actions.execute('/browse', { browseId: `MPTC${videoId}`, client: 'YTMUSIC', parse: false });
    const parsed = parseSongCreditsPage(direct.data);
    if (parsed.length) return parsed;
  } catch {
    // Fall back to looking up the credits menu endpoint on /next.
  }
  const next = await yt.actions.execute('/next', { videoId, client: 'YTMUSIC', parse: false });
  const endpoint = findCreditsBrowseEndpoint(next.data, videoId);
  if (!endpoint) return [];
  const page = await yt.actions.execute('/browse', {
    browseId: endpoint.browseId,
    ...(endpoint.params ? { params: endpoint.params } : {}),
    client: 'YTMUSIC',
    parse: false,
  });
  return parseSongCreditsPage(page.data);
}

/** Loads Android-parity Song Info metadata for one track (views, likes, comments, release date/year, album, credits). */
export async function fetchSongInfo(videoId: string, track: Track): Promise<SongInfoData> {
  if (!/^[A-Za-z0-9_-]{11}$/.test(videoId)) {
    return {
      album: track.album?.name ?? null,
      releaseYear: null,
      releaseDate: null,
      views: null,
      likes: null,
      comments: null,
      credits: [],
      failed: false,
    };
  }

  const yt = await getMusicClient();

  const statsPromise = Promise.all([
    yt.actions.execute('/player', {
      videoId,
      contentCheckOk: true,
      racyCheckOk: true,
      client: 'WEB',
      parse: false,
    }),
    yt.actions.execute('/next', { videoId, client: 'WEB', parse: false }),
  ]).then(([playerRes, nextRes]) => ({
    ...parseWatchPlayerInfo(playerRes.data, videoId),
    ...parseWatchNextInfo(nextRes.data),
  }));

  const creditsPromise = fetchYtmCredits(videoId).catch(() => [] as SongCredit[]);

  const releasePromise = (async () => {
    let albumName = track.album?.name ?? null;
    let albumId = track.album?.id ?? null;
    if (!albumId) {
      const linked = await fetchTrackLinks(videoId);
      albumName = albumName ?? linked?.album?.name ?? null;
      albumId = linked?.album?.id ?? null;
    }
    let releaseYear: string | null = null;
    if (albumId) {
      const albumPage = await fetchAlbum(albumId);
      albumName = albumName ?? albumPage.title;
      const sourceText = [albumPage.subtitle, albumPage.meta].filter(Boolean).join(' • ');
      const yearMatch = /\b(?:19|20)\d{2}\b/.exec(sourceText);
      releaseYear = yearMatch ? yearMatch[0] : null;
    }
    return { album: albumName, releaseYear };
  })();

  const [statsRes, ytmCredits, releaseRes] = await Promise.all([
    statsPromise.then(
      (value) => ({ ok: true as const, value }),
      () => ({ ok: false as const, value: null }),
    ),
    creditsPromise,
    releasePromise.then(
      (value) => ({ ok: true as const, value }),
      () => ({ ok: false as const, value: null }),
    ),
  ]);

  const stats = statsRes.value;
  const release = releaseRes.value;
  return {
    album: release?.album ?? track.album?.name ?? null,
    releaseYear: release?.releaseYear ?? null,
    releaseDate: stats?.releaseDate ?? null,
    views: stats?.views ?? null,
    likes: stats?.likes ?? null,
    comments: stats?.comments ?? null,
    credits: ytmCredits.length ? ytmCredits : (stats?.credits ?? []),
    failed: !statsRes.ok || !releaseRes.ok,
  };
}
