/**
 * Pure parser for anime search input mirroring Android `AnimeSearchQuery.kt`.
 * Supports `tag:<label>`, `tag：<label>`, case-insensitive prefix, and trailing keywords (`tag：科幻 青春`).
 */
export interface ParsedAnimeSearchQuery {
  keyword: string;
  tag: string;
  isEmpty: boolean;
}

const TAG_PREFIX_RE = /^tag[:：]/i;

export function parseAnimeSearchQuery(raw: string): ParsedAnimeSearchQuery {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { keyword: '', tag: '', isEmpty: true };
  }
  const prefixMatch = TAG_PREFIX_RE.exec(trimmed);
  if (!prefixMatch) {
    return { keyword: trimmed, tag: '', isEmpty: false };
  }
  const rest = trimmed.slice(prefixMatch[0].length).trimStart();
  if (!rest) {
    return { keyword: '', tag: '', isEmpty: true };
  }
  const wsIndex = rest.search(/\s/);
  if (wsIndex < 0) {
    return { keyword: '', tag: rest, isEmpty: false };
  }
  const tag = rest.slice(0, wsIndex).trim();
  const keyword = rest.slice(wsIndex + 1).trim();
  return { keyword, tag, isEmpty: tag.length === 0 && keyword.length === 0 };
}

export function formatTagQuery(tag: string): string {
  return `tag:${tag.trim()}`;
}
