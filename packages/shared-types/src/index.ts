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
  rank?: number;
}

export type RelatedSubjectKind = 'anime' | 'music';

export interface RelatedSubject {
  bgmId: number;
  kind: RelatedSubjectKind;
  relation: string;
  title: string;
  titleCn: string;
  coverUrl: string;
}

export interface RelationsResponse {
  bgmId: number;
  items: RelatedSubject[];
}

export interface AnimeCharacter {
  id: number;
  name: string;
  relation: string;
  avatarUrl: string;
  cvName: string;
}

export interface CharactersResponse {
  bgmId: number;
  items: AnimeCharacter[];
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
  sortNumber?: number;
  episodeType?: number;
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
  tag?: string;
  items: AnimeSummary[];
  total: number;
}

export interface SyncResponse {
  syncedCount: number;
  syncedAt: string;
}

export type DanmakuMode = 1 | 2 | 3; // 1=scroll, 2=top, 3=bottom

export interface DanmakuItem {
  id: number;
  episodeId: number;
  timeMs: number;
  timeBucket: number;
  mode: DanmakuMode;
  color: string;
  content: string;
  senderName: string;
  isSpoiler: boolean;
  createdAt: string;
}

export interface SendDanmakuRequest {
  timeMs: number;
  mode?: DanmakuMode;
  color?: string;
  content: string;
  senderName?: string;
}

export interface DanmakuBucketResponse {
  episodeId: number;
  bucket: number;
  bucketSizeMs: number;
  items: DanmakuItem[];
}

export interface DanmakuHeatmapResponse {
  episodeId: number;
  windowSec: number;
  maxCount: number;
  buckets: number[];
}

export interface WatchProgressItem {
  profileId: string;
  episodeId: number;
  positionMs: number;
  durationMs: number;
  deviceName: string;
  version: number;
  updatedAt: string;
}

export interface UpsertProgressRequest {
  profileId?: string;
  positionMs: number;
  durationMs?: number;
  deviceName?: string;
  expectedVersion: number;
}

export interface WatchHistoryResponse {
  profileId: string;
  items: WatchProgressItem[];
}

export interface FileFingerprintItem {
  fileHash16m: string;
  fileSize: number;
  episodeId: number;
  titleHint: string;
}

export interface AdminOverviewResponse {
  activeRooms: number;
  onlineConnections: number;
  totalDanmakus: number;
  filterWordCount: number;
  trackedProgressCount: number;
  fingerprintCount: number;
  serverVersion: string;
}

export interface FilterWordsResponse {
  words: string[];
  count: number;
}

export interface AiRecommendItem {
  anime: AnimeSummary;
  tags: string[];
  summary: string;
  score: number;
  matchedReasons: string[];
}

export interface AiRecommendResponse {
  query: string;
  mode: string;
  items: AiRecommendItem[];
}

export interface AiIndexStatusResponse {
  mode: string;
  model: string;
  indexedCount: number;
  lastReindexedAt: string;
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

export type CoverPath = `pic/${string}` | `r/${400 | 800}/pic/${string}`;
