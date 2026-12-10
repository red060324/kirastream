/**
 * Shared cross-process & cloud API contracts for KiraStream.
 * Synchronized with docs/api/openapi.yaml via kirastream-contract-bridge.
 */

export interface HealthResponse {
  status: 'ok' | 'degraded';
  service: string;
  version: string;
}

export interface ErrorResponse {
  code: string;
  message: string;
}

export interface AnimeSummary {
  bgmId: number;
  title: string;
  titleCn: string;
  coverUrl: string;
  airWeekday: number;
  airDate: string;
  rating: number;
  ratingCount: number;
}

export interface CalendarDay {
  weekday: number;
  weekdayCn: string;
  items: AnimeSummary[];
}

export interface CalendarResponse {
  days: CalendarDay[];
  source: string;
  cached: boolean;
}

export interface EpisodeItem {
  bgmEpId: number;
  epNumber: number;
  title: string;
  titleCn: string;
  airDate: string;
  duration: string;
}

export interface OfficialSiteLink {
  site: string;
  url: string;
}

export interface AnimeDetailResponse {
  anime: AnimeSummary;
  summary: string;
  tags: string[];
  episodes: EpisodeItem[];
  officialSites: OfficialSiteLink[];
  demoStreamUrl: string;
}

export interface SearchResponse {
  query: string;
  items: AnimeSummary[];
  total: number;
}

export interface SyncResponse {
  syncedCount: number;
  syncedAt: string;
}

export interface AppInfo {
  version: string;
  platform: string;
  apiBaseUrl: string;
}

export const IPC_CHANNELS = {
  APP_GET_INFO: 'kirastream:app:get-info',
  SHELL_OPEN_EXTERNAL: 'kirastream:shell:open-external',
  MEDIA_RESOLVE_STREAM: 'kirastream:media:resolve-stream',
  MEDIA_HASH_FILE_16M: 'kirastream:media:hash-file-16m',
} as const;

export type IpcChannel = (typeof IPC_CHANNELS)[keyof typeof IPC_CHANNELS];

export interface KiraStreamBridge {
  getAppInfo(): Promise<AppInfo>;
  openExternal(url: string): Promise<boolean>;
}
