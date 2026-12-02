import { getMusicClient } from '@/playback/youtube/innertube';

/** A role ("Written by") and who filled it (SongCredits.kt SongCredit). */
export interface SongCredit {
  role: string;
  names: string[];
}

type Raw = Record<string, unknown>;

const obj = (value: unknown): Raw | undefined => (value && typeof value === 'object' && !Array.isArray(value) ? (value as Raw) : undefined);
const str = (value: unknown): string => (typeof value === 'string' ? value : '');

/** Every object under [name], at any depth, including inside one already found (SongCredits.objectsNamed). */
function objectsNamed(root: unknown, name: string, out: Raw[] = []): Raw[] {
  if (Array.isArray(root)) for (const value of root) objectsNamed(value, name, out);
  else if (root && typeof root === 'object') {
    for (const [key, value] of Object.entries(root)) {
      if (key === name && obj(value)) out.push(value as Raw);
      objectsNamed(value, name, out);
    }
  }
  return out;
}

/** SongCredits.runsText: a string, runs, simpleText or a nested text, as YouTube words it. */
function runsText(node: unknown): string {
  if (typeof node === 'string') return node;
  if (Array.isArray(node)) return node.map(runsText).join('');
  const o = obj(node);
  if (!o) return '';
  if (typeof o.simpleText === 'string') return o.simpleText;
  if (Array.isArray(o.runs)) return o.runs.map((run) => str(obj(run)?.text)).join('');
  return o.text !== undefined ? runsText(o.text) : '';
}

const rendererText = (node: unknown) => objectsNamed(node, 'text').map(runsText).find((t) => t.trim()) ?? runsText(node);

/** Names split at line breaks, bullets, or a comma before a capital ("Jeff Bass, Luis Resto & …"). */
function splitNames(strings: string[]): string[] {
  const joined = strings.join('');
  if (!joined.trim()) return [];
  const names = joined
    .split(/\r?\n+|\s*[•·]\s*|\s*,\s+(?=[\p{Lu}"'])/u)
    .map((n) => n.trim().replace(/[,•·]+$/, ''))
    .filter((n) => n.trim());
  return names.length ? names : [joined.trim()];
}

const distinct = (credits: SongCredit[]) => {
  const seen = new Set<string>();
  return credits.filter((c) => {
    const key = `${c.role.toLowerCase()}\u0000${c.names.join(', ').toLowerCase()}`;
    return !seen.has(key) && (seen.add(key), true);
  });
};

/** SongCredits.parseCreditsPage: the credits on a credits `browse` answer (MPTC…), in YouTube's order. */
export function parseCreditsPage(root: unknown): SongCredit[] {
  const credits: SongCredit[] = [];
  const add = (role: string, names: string[]) => role.trim() && names.length && credits.push({ role: role.trim(), names });
  // The credits page proper: one dialog section per role.
  for (const section of objectsNamed(root, 'dismissableDialogContentSectionRenderer')) {
    add(runsText(section.title), splitNames([runsText(section.subtitle)]));
  }
  if (credits.length) return distinct(credits);
  // List rows: flex column 0 the role, the rest names.
  for (const item of objectsNamed(root, 'musicResponsiveListItemRenderer')) {
    const flex = Array.isArray(item.flexColumns) ? item.flexColumns : [];
    const names = flex.length > 1 ? flex.slice(1).flatMap((c) => splitNames([rendererText(c)])) : splitNames([runsText(item.subtitle)]);
    add(flex.length ? rendererText(flex[0]) : '', names);
  }
  if (credits.length) return distinct(credits);
  // Shelves: the header the role, each row's text names.
  for (const shelf of [...objectsNamed(root, 'musicShelfRenderer'), ...objectsNamed(root, 'musicCarouselShelfRenderer')]) {
    const contents = Array.isArray(shelf.contents) ? shelf.contents : [];
    add(obj(shelf.header) ? runsText(shelf.header) : '', contents.flatMap((c) => splitNames([obj(c) ? runsText(c) : ''])));
  }
  return distinct(credits);
}

/**
 * SongCredits.findCreditsEndpoint: where a `next` answer for [videoId] says
 * its credits are. A menu row whose page type marks it as credits first, then
 * one whose text says so, then any credits browse anywhere.
 */
export function findCreditsEndpoint(root: unknown, videoId: string): { browseId: string; params: string | null } | null {
  const pageType = (browse: Raw) => str(obj(obj(browse.browseEndpointContextSupportedConfigs)?.browseEndpointContextMusicConfig)?.pageType);
  const isCredits = (browse: Raw) => pageType(browse).includes('CREDIT') || str(browse.browseId).startsWith('MPTC');
  const rows = objectsNamed(root, 'playlistPanelVideoRenderer');
  const own = rows.filter((row) => row.videoId === videoId);
  const scopes: unknown[] = [...(own.length ? own : rows), ...(obj(root) ? [root] : [])];
  const asEndpoint = (browse: Raw | undefined) =>
    browse && typeof browse.browseId === 'string' ? { browseId: browse.browseId, params: typeof browse.params === 'string' ? browse.params : null } : null;
  for (const scope of scopes) {
    const items = objectsNamed(scope, 'menuNavigationItemRenderer');
    const browseOf = (nav: Raw) => obj(obj(nav.navigationEndpoint)?.browseEndpoint);
    const byText = items.find((nav) => browseOf(nav) && /credit/i.test(runsText(nav.text)));
    const found = items.map(browseOf).find((b) => b && isCredits(b)) ?? (byText && browseOf(byText));
    if (found) return asEndpoint(found);
  }
  return asEndpoint(objectsNamed(root, 'browseEndpoint').find(isCredits));
}

/**
 * A track's credits, as SongInfoRepository.fetchCredits finds them: YouTube
 * Music's credits page for the track (MPTC + its id) first, else the one its
 * `next` menu links to.
 */
export async function fetchCredits(videoId: string): Promise<SongCredit[]> {
  const yt = await getMusicClient();
  const browse = async (browseId: string, params?: string | null) =>
    (await yt.actions.execute('/browse', { browseId, ...(params && { params }), client: 'YTMUSIC' })).data as unknown;
  // A track without a credits page is answered with an error; the `next` route is still worth asking.
  const direct = await browse(`MPTC${videoId}`).then(parseCreditsPage, () => []);
  if (direct.length) return direct;
  const next = await yt.actions.execute('/next', { videoId, client: 'YTMUSIC' });
  const endpoint = findCreditsEndpoint(next.data, videoId);
  return endpoint ? parseCreditsPage(await browse(endpoint.browseId, endpoint.params)) : [];
}
