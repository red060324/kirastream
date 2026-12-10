import type {
  AnimeDetailResponse,
  CalendarResponse,
  SearchResponse,
} from '@kirastream/shared-types';

const DEFAULT_API_BASE = 'http://127.0.0.1:8080';

async function resolveApiBase(): Promise<string> {
  if (window.kirastream) {
    const info = await window.kirastream.getAppInfo();
    if (info.apiBaseUrl) {
      return info.apiBaseUrl;
    }
  }
  return import.meta.env.VITE_API_BASE_URL || DEFAULT_API_BASE;
}

async function requestJson<T>(path: string): Promise<T> {
  const base = await resolveApiBase();
  const res = await fetch(`${base}${path}`);
  if (!res.ok) {
    const body = (await res.json().catch(() => ({}))) as { message?: string };
    throw new Error(body.message || `API request failed (${res.status})`);
  }
  return (await res.json()) as T;
}

export const catalogApi = {
  getCalendar: () => requestJson<CalendarResponse>('/api/v1/catalog/calendar'),
  getAnimeDetail: (bgmId: number) =>
    requestJson<AnimeDetailResponse>(`/api/v1/catalog/animes/${bgmId}`),
  searchAnimes: (query: string) =>
    requestJson<SearchResponse>(
      `/api/v1/catalog/search?q=${encodeURIComponent(query.trim())}`,
    ),
};
