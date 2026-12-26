import type { EpisodeItem } from '@kirastream/shared-types';

export interface ResolvedEpisode {
  key: number;
  episode: EpisodeItem | null;
  index: number;
}

export type DecodedEpisodeContext =
  | { tier: 'regular'; episodeId: number; bgmId: number; epNumber: number }
  | { tier: 'bgm_episode'; episodeId: number; bgmId: number; bgmEpId: number }
  | { tier: 'isolated'; episodeId: number; bgmId: null };

const NUMBERED_RE = /^\s*(?:第\s*|EP\.?\s*|#)?(\d+(?:\.\d+)?)(?:[话話集]|[\s:：_-]|$)/i;
const EXTRA_RE = /^(SP|OVA|OAD|特别篇|特別篇|番外)/i;
const NON_ALNUM_UNICODE_RE = /[^\p{L}\p{N}]/gu;

const TIER2_BASE = 1_000_000_000_000_000;
const TIER3_BASE = 8_000_000_000_000_000;
const TIER2_SUBJECT_MULT = 100_000_000;
const TIER3_BASE_BIG = 8_000_000_000_000_000n;
const TIER3_MOD_BIG = 1_000_000_000_000_000n;

function normalized(value: string): string {
  return value.toLowerCase().replace(NON_ALNUM_UNICODE_RE, '');
}

function singleOrNull<T>(items: readonly T[]): T | null {
  return items.length === 1 ? items[0] : null;
}

/**
 * Exact 64-bit signed Long fold + unsigned right-shift (ushr(1)) matching Kotlin ResolvedEpisode.kt.
 * Iterates UTF-16 code units (charCodeAt) to match Kotlin String.fold over Char.code.
 */
export function computeIsolatedEpisodeKey(subject: number, title: string, index: number): number {
  const input = `${subject}|${title}|${index}`;
  let token = 17n;
  for (let i = 0; i < input.length; i += 1) {
    token = BigInt.asIntN(64, 31n * token + BigInt(input.charCodeAt(i)));
  }
  const shifted = BigInt.asUintN(64, token) >> 1n;
  const key = Number(TIER3_BASE_BIG + (shifted % TIER3_MOD_BIG));
  if (!Number.isSafeInteger(key)) {
    throw new RangeError(`Computed episode key ${key} exceeds JS safe integer range`);
  }
  return key;
}

/**
 * Exact TypeScript mirror of Android `ResolvedEpisode.kt#resolveEpisode`.
 */
export function resolveEpisode(
  subject: number,
  title: string,
  index: number,
  episodes: readonly EpisodeItem[],
): ResolvedEpisode {
  const trimmed = title.trim();
  const special = EXTRA_RE.test(trimmed);
  const text = trimmed.replace(EXTRA_RE, '').trim();
  const numMatch = NUMBERED_RE.exec(text);
  const parsedNumber = numMatch ? Number.parseFloat(numMatch[1]) : null;
  const number = parsedNumber !== null && Number.isFinite(parsedNumber) ? parsedNumber : null;
  const name = normalized(text.replace(NUMBERED_RE, ''));

  const candidates = episodes.filter((ep) => ((ep.episodeType ?? 0) !== 0) === special);
  const named =
    name.length === 0
      ? []
      : candidates.filter((ep) => name === normalized(ep.title) || name === normalized(ep.titleCn));

  let ep: EpisodeItem | null;
  if (number === null) {
    ep = singleOrNull(named);
  } else {
    const pool = named.length > 0 ? named : candidates;
    ep = singleOrNull(
      pool.filter(
        (item) =>
          item.epNumber === number || ((item.sortNumber ?? 0) > 0 && item.sortNumber === number),
      ),
    );
  }

  const regular = ep !== null ? ep.epNumber : number;
  const epSortNumber = ep?.sortNumber ?? 0;

  let key: number;
  if (
    !special &&
    regular !== null &&
    regular >= 1 &&
    regular <= 99 &&
    regular % 1 === 0 &&
    (episodes.length === 0 ||
      (ep !== null && candidates.filter((item) => item.epNumber === regular).length === 1)) &&
    (ep === null || epSortNumber === 0 || epSortNumber === regular)
  ) {
    key = subject * 100 + Math.trunc(regular);
  } else if (
    ep !== null &&
    subject >= 1 &&
    subject <= 69_999_999 &&
    ep.bgmEpId >= 1 &&
    ep.bgmEpId <= 99_999_999
  ) {
    key = TIER2_BASE + subject * TIER2_SUBJECT_MULT + ep.bgmEpId;
  } else {
    key = computeIsolatedEpisodeKey(subject, title, index);
  }

  if (!Number.isSafeInteger(key)) {
    throw new RangeError(`Resolved episode key ${key} is not a safe integer`);
  }

  return { key, episode: ep, index };
}

/**
 * Computes the cross-client episodeId when navigating directly from a Bangumi catalog EpisodeItem.
 */
export function resolveCatalogEpisodeKey(
  subject: number,
  ep: EpisodeItem,
  index: number,
  episodes: readonly EpisodeItem[],
): number {
  const isSpecial = (ep.episodeType ?? 0) !== 0;
  const candidates = episodes.filter((item) => ((item.episodeType ?? 0) !== 0) === isSpecial);
  const epSort = ep.sortNumber ?? 0;

  if (
    !isSpecial &&
    ep.epNumber >= 1 &&
    ep.epNumber <= 99 &&
    ep.epNumber % 1 === 0 &&
    candidates.filter((item) => item.epNumber === ep.epNumber).length === 1 &&
    (epSort === 0 || epSort === ep.epNumber)
  ) {
    return subject * 100 + Math.trunc(ep.epNumber);
  }
  if (subject >= 1 && subject <= 69_999_999 && ep.bgmEpId >= 1 && ep.bgmEpId <= 99_999_999) {
    return TIER2_BASE + subject * TIER2_SUBJECT_MULT + ep.bgmEpId;
  }
  const fallbackLabel = ep.titleCn || ep.title || `EP ${ep.epNumber}`;
  return computeIsolatedEpisodeKey(subject, fallbackLabel, index);
}

/**
 * Reverses Tier 1 and Tier 2 episodeIds back to their Bangumi subject ID.
 * Tier 3 isolated keys (>= 8*10^15) are one-way hashes and explicitly return `bgmId: null`.
 */
export function decodeEpisodeContext(episodeId: number): DecodedEpisodeContext {
  if (!Number.isSafeInteger(episodeId) || episodeId <= 0) {
    return { tier: 'isolated', episodeId, bgmId: null };
  }
  if (episodeId >= TIER3_BASE) {
    return { tier: 'isolated', episodeId, bgmId: null };
  }
  if (episodeId >= TIER2_BASE) {
    const offset = episodeId - TIER2_BASE;
    const bgmId = Math.floor(offset / TIER2_SUBJECT_MULT);
    const bgmEpId = offset % TIER2_SUBJECT_MULT;
    if (bgmId > 0 && bgmEpId > 0) {
      return { tier: 'bgm_episode', episodeId, bgmId, bgmEpId };
    }
    return { tier: 'isolated', episodeId, bgmId: null };
  }
  const bgmId = Math.floor(episodeId / 100);
  const epNumber = episodeId % 100;
  if (bgmId > 0 && epNumber >= 1) {
    return { tier: 'regular', episodeId, bgmId, epNumber };
  }
  return { tier: 'isolated', episodeId, bgmId: null };
}
