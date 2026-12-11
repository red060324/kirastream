import type {
  AdminOverviewResponse,
  AiIndexStatusResponse,
  FilterWordsResponse,
  SyncResponse,
  WatchHistoryResponse,
} from '@kirastream/shared-types';

const API_BASE = import.meta.env.VITE_API_BASE_URL || 'http://127.0.0.1:8080';

async function fetchJson<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers ?? {}),
    },
  });
  if (!res.ok) {
    const errBody = (await res.json().catch(() => ({}))) as { message?: string };
    throw new Error(errBody.message || `Request failed (${res.status})`);
  }
  return (await res.json()) as T;
}

export const adminApi = {
  getOverview: () => fetchJson<AdminOverviewResponse>('/api/v1/admin/overview'),
  getFilterWords: () => fetchJson<FilterWordsResponse>('/api/v1/admin/filter/words'),
  addFilterWord: (word: string) =>
    fetchJson<FilterWordsResponse>('/api/v1/admin/filter/words', {
      method: 'POST',
      body: JSON.stringify({ word }),
    }),
  removeFilterWord: (word: string) =>
    fetchJson<FilterWordsResponse>(
      `/api/v1/admin/filter/words?word=${encodeURIComponent(word)}`,
      { method: 'DELETE' },
    ),
  triggerBangumiSync: () =>
    fetchJson<SyncResponse>('/api/v1/catalog/sync', { method: 'POST' }),
  getWatchHistory: () =>
    fetchJson<WatchHistoryResponse>('/api/v1/sync/history?profileId=*&limit=20'),
  getAiIndexStatus: () =>
    fetchJson<AiIndexStatusResponse>('/api/v1/admin/ai/index-status'),
  triggerAiReindex: () =>
    fetchJson<AiIndexStatusResponse>('/api/v1/admin/ai/reindex', { method: 'POST' }),
};
