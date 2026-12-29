import type {
  AiRecommendRequest,
  AiRecommendResponse,
  AnimeDetailResponse,
  CalendarResponse,
  CharactersResponse,
  CreateWatchPartyRequest,
  CreateWatchPartyResponse,
  DanmakuBucketResponse,
  DanmakuHeatmapResponse,
  DanmakuItem,
  ErrorResponse,
  LeaveWatchPartyResponse,
  PopularResponse,
  ProgressConflictResponse,
  RelationsResponse,
  SearchResponse,
  SendDanmakuRequest,
  UpsertProgressRequest,
  WatchHistoryResponse,
  WatchPartyRoomView,
  WatchProgressItem,
} from '@kirastream/shared-types';
import { validateSyncProfileId } from '../domain/progressSync';
import { sanitizeHttpUrl } from '../domain/urlSafety';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly retryAfterSec?: number;

  constructor(status: number, code: string, message: string, retryAfterSec?: number) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.retryAfterSec = retryAfterSec;
  }
}

export function resolveApiBaseUrl(configured?: string): string {
  const raw = (configured ?? import.meta.env.VITE_API_BASE_URL ?? '').trim();
  if (!raw) return '';
  const safe = sanitizeHttpUrl(raw);
  if (!safe) return '';
  return safe.replace(/\/+$/, '');
}

export function deriveWsBaseUrl(apiBaseUrl: string): string {
  const trimmed = apiBaseUrl.trim();
  if (trimmed) {
    const parsed = new URL(trimmed);
    parsed.protocol = parsed.protocol === 'https:' ? 'wss:' : 'ws:';
    return parsed.toString().replace(/\/+$/, '');
  }
  if (typeof window !== 'undefined') {
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    return `${protocol}//${window.location.host}`;
  }
  return 'ws://localhost:8080';
}

export function buildWebWatchPartyShareUrl(roomCode: string): string {
  const normalized = roomCode.trim().toUpperCase();
  if (typeof window !== 'undefined' && window.location.origin && window.location.origin !== 'null') {
    return `${window.location.origin}/watch-party/${encodeURIComponent(normalized)}`;
  }
  return `/watch-party/${encodeURIComponent(normalized)}`;
}

async function parseErrorBody(resp: Response): Promise<{ code: string; message: string }> {
  try {
    const data = (await resp.json()) as Partial<ErrorResponse>;
    return {
      code: data.code || `HTTP_${resp.status}`,
      message: data.message || `请求失败（HTTP ${resp.status}）`,
    };
  } catch {
    return {
      code: `HTTP_${resp.status}`,
      message: `请求失败（HTTP ${resp.status}）`,
    };
  }
}

function parseRetryAfter(resp: Response): number | undefined {
  const raw = resp.headers.get('Retry-After');
  if (!raw) return undefined;
  const parsed = Number.parseInt(raw, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : undefined;
}

export interface WebApiClientOptions {
  baseUrl?: string;
  fetchImpl?: typeof fetch;
}

export class WebApiClient {
  readonly baseUrl: string;
  private readonly fetchImpl: typeof fetch;

  constructor(options?: WebApiClientOptions) {
    this.baseUrl = options?.baseUrl !== undefined ? options.baseUrl.replace(/\/+$/, '') : resolveApiBaseUrl();
    this.fetchImpl = options?.fetchImpl ?? ((input, init) => globalThis.fetch(input, init));
  }

  private url(path: string): string {
    return `${this.baseUrl}${path}`;
  }

  private async requestJson<T>(path: string, init?: RequestInit): Promise<T> {
    const resp = await this.fetchImpl(this.url(path), init);
    if (!resp.ok) {
      const err = await parseErrorBody(resp);
      throw new ApiError(resp.status, err.code, err.message, parseRetryAfter(resp));
    }
    return (await resp.json()) as T;
  }

  async getPopular(
    params: { sort?: string; tag?: string; limit?: number; offset?: number },
    signal?: AbortSignal,
  ): Promise<PopularResponse> {
    const qs = new URLSearchParams();
    if (params.sort) qs.set('sort', params.sort);
    if (params.tag) qs.set('tag', params.tag);
    if (params.limit !== undefined) qs.set('limit', String(params.limit));
    if (params.offset !== undefined) qs.set('offset', String(params.offset));
    const query = qs.toString();
    const data = await this.requestJson<PopularResponse>(
      `/api/v1/catalog/popular${query ? `?${query}` : ''}`,
      { signal },
    );
    return {
      ...data,
      items: Array.isArray(data.items) ? data.items : [],
    };
  }

  async getCalendar(
    params?: { year?: number; season?: number },
    signal?: AbortSignal,
  ): Promise<CalendarResponse> {
    const qs = new URLSearchParams();
    if (params?.year !== undefined && params?.season !== undefined) {
      qs.set('year', String(params.year));
      qs.set('season', String(params.season));
    }
    const query = qs.toString();
    const data = await this.requestJson<CalendarResponse>(
      `/api/v1/catalog/calendar${query ? `?${query}` : ''}`,
      { signal },
    );
    return {
      ...data,
      days: Array.isArray(data.days)
        ? data.days.map((d) => ({ ...d, items: Array.isArray(d.items) ? d.items : [] }))
        : [],
    };
  }

  async getAnimeDetail(bgmId: number, signal?: AbortSignal): Promise<AnimeDetailResponse> {
    const data = await this.requestJson<AnimeDetailResponse>(`/api/v1/catalog/animes/${bgmId}`, {
      signal,
    });
    return {
      ...data,
      aliases: Array.isArray(data.aliases) ? data.aliases : undefined,
      tags: Array.isArray(data.tags) ? data.tags : [],
      episodes: Array.isArray(data.episodes) ? data.episodes : [],
      officialSites: Array.isArray(data.officialSites) ? data.officialSites : [],
    };
  }

  async getAnimeRelations(bgmId: number, signal?: AbortSignal): Promise<RelationsResponse> {
    const data = await this.requestJson<RelationsResponse>(
      `/api/v1/catalog/animes/${bgmId}/relations`,
      { signal },
    );
    return { ...data, items: Array.isArray(data.items) ? data.items : [] };
  }

  async getAnimeCharacters(bgmId: number, signal?: AbortSignal): Promise<CharactersResponse> {
    const data = await this.requestJson<CharactersResponse>(
      `/api/v1/catalog/animes/${bgmId}/characters`,
      { signal },
    );
    return { ...data, items: Array.isArray(data.items) ? data.items : [] };
  }

  async searchCatalog(
    params: { q?: string; tag?: string; limit?: number },
    signal?: AbortSignal,
  ): Promise<SearchResponse> {
    const qs = new URLSearchParams();
    if (params.q) qs.set('q', params.q);
    if (params.tag) qs.set('tag', params.tag);
    if (params.limit !== undefined) qs.set('limit', String(params.limit));
    const data = await this.requestJson<SearchResponse>(`/api/v1/catalog/search?${qs.toString()}`, {
      signal,
    });
    return { ...data, items: Array.isArray(data.items) ? data.items : [] };
  }

  async recommendAnimes(req: AiRecommendRequest, signal?: AbortSignal): Promise<AiRecommendResponse> {
    const data = await this.requestJson<AiRecommendResponse>('/api/v1/ai/recommend', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(req),
      signal,
    });
    return {
      ...data,
      items: Array.isArray(data.items)
        ? data.items.map((item) => ({
            ...item,
            tags: Array.isArray(item.tags) ? item.tags : [],
            matchedReasons: Array.isArray(item.matchedReasons) ? item.matchedReasons : [],
          }))
        : [],
    };
  }

  async getEpisodeDanmaku(episodeId: number, signal?: AbortSignal): Promise<DanmakuBucketResponse> {
    const data = await this.requestJson<DanmakuBucketResponse>(
      `/api/v1/danmaku/${episodeId}?all=1`,
      { signal },
    );
    return { ...data, items: Array.isArray(data.items) ? data.items : [] };
  }

  async sendDanmaku(
    episodeId: number,
    payload: SendDanmakuRequest,
    signal?: AbortSignal,
  ): Promise<DanmakuItem> {
    return this.requestJson<DanmakuItem>(`/api/v1/danmaku/${episodeId}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
      signal,
    });
  }

  async getDanmakuHeatmap(
    episodeId: number,
    durationSec = 1440,
    signal?: AbortSignal,
  ): Promise<DanmakuHeatmapResponse> {
    const data = await this.requestJson<DanmakuHeatmapResponse>(
      `/api/v1/danmaku/${episodeId}/heatmap?durationSec=${Math.max(60, Math.round(durationSec))}`,
      { signal },
    );
    return { ...data, buckets: Array.isArray(data.buckets) ? data.buckets : [] };
  }

  async getWatchProgress(
    profileId: string,
    episodeId: number,
    signal?: AbortSignal,
  ): Promise<WatchProgressItem | null> {
    const check = validateSyncProfileId(profileId);
    if (!check.valid) {
      throw new ApiError(400, 'INVALID_PROFILE_ID', check.reason);
    }
    const qs = new URLSearchParams({ profileId: check.profileId });
    const resp = await this.fetchImpl(
      this.url(`/api/v1/sync/progress/${episodeId}?${qs.toString()}`),
      { signal },
    );
    if (resp.status === 404) {
      return null;
    }
    if (!resp.ok) {
      const err = await parseErrorBody(resp);
      throw new ApiError(resp.status, err.code, err.message, parseRetryAfter(resp));
    }
    return (await resp.json()) as WatchProgressItem;
  }

  async upsertWatchProgress(
    episodeId: number,
    payload: UpsertProgressRequest,
    signal?: AbortSignal,
  ): Promise<
    | { ok: true; item: WatchProgressItem }
    | { ok: false; conflict: ProgressConflictResponse }
  > {
    const check = validateSyncProfileId(payload.profileId ?? '');
    if (!check.valid) {
      throw new ApiError(400, 'INVALID_PROFILE_ID', check.reason);
    }
    const resp = await this.fetchImpl(this.url(`/api/v1/sync/progress/${episodeId}`), {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ...payload, profileId: check.profileId }),
      signal,
    });
    if (resp.status === 409) {
      const conflict = (await resp.json()) as ProgressConflictResponse;
      return { ok: false, conflict };
    }
    if (!resp.ok) {
      const err = await parseErrorBody(resp);
      throw new ApiError(resp.status, err.code, err.message, parseRetryAfter(resp));
    }
    const item = (await resp.json()) as WatchProgressItem;
    return { ok: true, item };
  }

  async listWatchHistory(
    profileId: string,
    limit = 30,
    signal?: AbortSignal,
  ): Promise<WatchHistoryResponse> {
    const check = validateSyncProfileId(profileId);
    if (!check.valid) {
      throw new ApiError(400, 'INVALID_PROFILE_ID', check.reason);
    }
    const qs = new URLSearchParams({
      profileId: check.profileId,
      limit: String(limit),
    });
    const data = await this.requestJson<WatchHistoryResponse>(
      `/api/v1/sync/history?${qs.toString()}`,
      { signal },
    );
    return { ...data, items: Array.isArray(data.items) ? data.items : [] };
  }

  async createWatchPartyRoom(
    payload: CreateWatchPartyRequest,
    signal?: AbortSignal,
  ): Promise<CreateWatchPartyResponse> {
    return this.requestJson<CreateWatchPartyResponse>('/api/v1/watch-party/rooms', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
      signal,
    });
  }

  async getWatchPartyRoom(code: string, signal?: AbortSignal): Promise<WatchPartyRoomView> {
    const normalized = encodeURIComponent(code.trim().toUpperCase());
    const data = await this.requestJson<WatchPartyRoomView>(
      `/api/v1/watch-party/rooms/${normalized}`,
      { signal },
    );
    return { ...data, members: Array.isArray(data.members) ? data.members : [] };
  }

  async leaveWatchPartyRoom(code: string, signal?: AbortSignal): Promise<LeaveWatchPartyResponse> {
    const normalized = encodeURIComponent(code.trim().toUpperCase());
    return this.requestJson<LeaveWatchPartyResponse>(
      `/api/v1/watch-party/rooms/${normalized}/leave`,
      { method: 'POST', signal },
    );
  }
}

export const webApiClient = new WebApiClient();
