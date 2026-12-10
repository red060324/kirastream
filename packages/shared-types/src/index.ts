/**
 * Shared cross-process & cloud API contracts for KiraStream.
 * Synchronized with docs/api/openapi.yaml via kirastream-contract-bridge.
 */

export interface HealthResponse {
  status: 'ok' | 'degraded';
  service: string;
  version: string;
}

export const IPC_CHANNELS = {
  APP_GET_VERSION: 'kirastream:app:get-version',
  MEDIA_RESOLVE_STREAM: 'kirastream:media:resolve-stream',
  MEDIA_HASH_FILE_16M: 'kirastream:media:hash-file-16m',
} as const;

export type IpcChannel = (typeof IPC_CHANNELS)[keyof typeof IPC_CHANNELS];
