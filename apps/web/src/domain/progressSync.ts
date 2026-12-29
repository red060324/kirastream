import type {
  ProgressConflictResponse,
  UpsertProgressRequest,
  WatchProgressItem,
} from '@kirastream/shared-types';
import type { SafeStorage } from './safeStorage';

const PROFILE_ID_REGEX = /^[a-zA-Z0-9_-]{3,64}$/;
const PROFILE_STORAGE_KEY = 'kirastream:web:sync:profileId';
const LOCAL_HISTORY_STORAGE_KEY = 'kirastream:web:local:history';

export type ProfileIdValidationResult =
  | { valid: true; profileId: string }
  | { valid: false; reason: string };

export interface LocalWatchRecord {
  episodeId: number;
  bgmId?: number;
  title?: string;
  positionMs: number;
  durationMs: number;
  updatedAt: string;
}

/**
 * Validates cross-device sync profileId aligned with Android `SettingsValidator` (`^[a-zA-Z0-9_-]{3,64}$`),
 * strictly blocking empty strings, shared `"default"` (case-insensitive), and wildcard `"*"`.
 */
export function validateSyncProfileId(raw: string): ProfileIdValidationResult {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { valid: false, reason: '同步 ID 不能为空，请填写或一键生成独立同步 ID' };
  }
  if (trimmed === '*') {
    return { valid: false, reason: '禁止使用通配符 "*" 作为同步 ID' };
  }
  if (trimmed.toLowerCase() === 'default') {
    return { valid: false, reason: '禁止使用公共 "default" 同步 ID，以免与他人互相覆盖进度' };
  }
  if (!PROFILE_ID_REGEX.test(trimmed)) {
    return {
      valid: false,
      reason: '同步 ID 需为 3–64 位字母、数字、下划线或短横线（与 Android 端一致）',
    };
  }
  return { valid: true, profileId: trimmed };
}

/**
 * Generates a high-entropy `ks_` + 20-hex (80-bit) profileId fully compatible with Android's validator.
 */
export function generateHighEntropyProfileId(
  getBytes?: (len: number) => Uint8Array,
): string {
  const byteLen = 10; // 20 hex characters (within 16-24 hex spec, 80 bits entropy)
  let bytes: Uint8Array;
  if (getBytes) {
    bytes = getBytes(byteLen);
  } else if (typeof globalThis.crypto?.getRandomValues === 'function') {
    bytes = new Uint8Array(byteLen);
    globalThis.crypto.getRandomValues(bytes);
  } else {
    bytes = new Uint8Array(byteLen);
    for (let i = 0; i < byteLen; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  return `ks_${hex}`;
}

export function loadSavedCloudProfileId(storage: SafeStorage): string | null {
  const saved = storage.getItem(PROFILE_STORAGE_KEY);
  if (!saved) return null;
  const check = validateSyncProfileId(saved);
  return check.valid ? check.profileId : null;
}

export function saveCloudProfileId(storage: SafeStorage, rawProfileId: string): ProfileIdValidationResult {
  const check = validateSyncProfileId(rawProfileId);
  if (!check.valid) return check;
  storage.setItem(PROFILE_STORAGE_KEY, check.profileId);
  return check;
}

export function clearCloudProfileId(storage: SafeStorage): void {
  storage.removeItem(PROFILE_STORAGE_KEY);
}

export function loadLocalWatchHistory(storage: SafeStorage): LocalWatchRecord[] {
  const raw = storage.getItem(LOCAL_HISTORY_STORAGE_KEY);
  if (!raw) return [];
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter(
        (item): item is LocalWatchRecord =>
          typeof item === 'object' &&
          item !== null &&
          typeof (item as LocalWatchRecord).episodeId === 'number' &&
          typeof (item as LocalWatchRecord).positionMs === 'number' &&
          typeof (item as LocalWatchRecord).durationMs === 'number' &&
          typeof (item as LocalWatchRecord).updatedAt === 'string',
      )
      .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  } catch {
    return [];
  }
}

export function saveLocalWatchRecord(
  storage: SafeStorage,
  record: Omit<LocalWatchRecord, 'updatedAt'> & { updatedAt?: string },
): LocalWatchRecord[] {
  const nextRecord: LocalWatchRecord = {
    episodeId: record.episodeId,
    bgmId: record.bgmId,
    title: record.title,
    positionMs: Math.max(0, Math.round(record.positionMs)),
    durationMs: Math.max(0, Math.round(record.durationMs)),
    updatedAt: record.updatedAt ?? new Date().toISOString(),
  };
  const existing = loadLocalWatchHistory(storage).filter((r) => r.episodeId !== nextRecord.episodeId);
  const merged = [nextRecord, ...existing].slice(0, 100);
  storage.setItem(LOCAL_HISTORY_STORAGE_KEY, JSON.stringify(merged));
  return merged;
}

export function getLocalWatchRecord(storage: SafeStorage, episodeId: number): LocalWatchRecord | null {
  return loadLocalWatchHistory(storage).find((r) => r.episodeId === episodeId) ?? null;
}

export interface ProgressSyncTransport {
  getProgress(profileId: string, episodeId: number): Promise<WatchProgressItem | null>;
  upsertProgress(
    episodeId: number,
    payload: UpsertProgressRequest,
  ): Promise<
    | { ok: true; item: WatchProgressItem }
    | { ok: false; conflict: ProgressConflictResponse }
  >;
}

export interface SaveProgressResult {
  synced: boolean;
  item?: WatchProgressItem;
  conflictExhausted?: boolean;
  stale?: boolean;
}

interface PendingSave {
  positionMs: number;
  durationMs: number;
  deviceName: string;
  resolvers: Array<(res: SaveProgressResult) => void>;
}

/**
 * Per-(profileId, episodeId) single-flight serial CAS write coordinator.
 * - Normalizes missing remote progress (HTTP 404 -> null) to expectedVersion = 0.
 * - Coalesces concurrent writes per key so only one PUT is in flight at a time.
 * - Retries bounded 409 VERSION_CONFLICT (up to maxConflictRetries, handling latest.version === 0).
 * - Discards stale responses whenever active scope (profileId, episodeId) changes.
 */
export class ProgressSyncCoordinator {
  private readonly transport: ProgressSyncTransport;
  private readonly maxConflictRetries: number;
  private readonly versions = new Map<string, number>();
  private readonly inFlight = new Set<string>();
  private readonly queued = new Map<string, PendingSave>();
  private activeScopeKey: string | null = null;
  private scopeGeneration = 0;

  constructor(transport: ProgressSyncTransport, options?: { maxConflictRetries?: number }) {
    this.transport = transport;
    this.maxConflictRetries = options?.maxConflictRetries ?? 2;
  }

  private scopeKey(profileId: string, episodeId: number): string {
    return `${profileId}::${episodeId}`;
  }

  setActiveScope(profileId: string | null, episodeId: number | null): void {
    this.scopeGeneration += 1;
    if (!profileId || !episodeId) {
      this.activeScopeKey = null;
      return;
    }
    const check = validateSyncProfileId(profileId);
    this.activeScopeKey = check.valid ? this.scopeKey(check.profileId, episodeId) : null;
  }

  getKnownVersion(profileId: string, episodeId: number): number {
    return this.versions.get(this.scopeKey(profileId, episodeId)) ?? 0;
  }

  async loadRemoteProgress(profileId: string, episodeId: number): Promise<WatchProgressItem | null> {
    const check = validateSyncProfileId(profileId);
    if (!check.valid) {
      throw new Error(check.reason);
    }
    const key = this.scopeKey(check.profileId, episodeId);
    const generationAtStart = this.scopeGeneration;
    const item = await this.transport.getProgress(check.profileId, episodeId);
    if (this.activeScopeKey !== null && (this.activeScopeKey !== key || this.scopeGeneration !== generationAtStart)) {
      return null;
    }
    this.versions.set(key, item ? item.version : 0);
    return item;
  }

  saveProgress(params: {
    profileId: string;
    episodeId: number;
    positionMs: number;
    durationMs: number;
    deviceName?: string;
  }): Promise<SaveProgressResult> {
    const check = validateSyncProfileId(params.profileId);
    if (!check.valid) {
      return Promise.reject(new Error(check.reason));
    }
    const profileId = check.profileId;
    const key = this.scopeKey(profileId, params.episodeId);
    const generationAtEnqueue = this.scopeGeneration;

    return new Promise<SaveProgressResult>((resolve) => {
      const existing = this.queued.get(key);
      if (existing) {
        existing.positionMs = params.positionMs;
        existing.durationMs = params.durationMs;
        existing.deviceName = params.deviceName ?? 'Web';
        existing.resolvers.push(resolve);
      } else {
        this.queued.set(key, {
          positionMs: params.positionMs,
          durationMs: params.durationMs,
          deviceName: params.deviceName ?? 'Web',
          resolvers: [resolve],
        });
      }

      if (!this.inFlight.has(key)) {
        void this.drainKey(key, profileId, params.episodeId, generationAtEnqueue);
      }
    });
  }

  private async drainKey(
    key: string,
    profileId: string,
    episodeId: number,
    generationAtStart: number,
  ): Promise<void> {
    this.inFlight.add(key);
    try {
      while (this.queued.has(key)) {
        const batch = this.queued.get(key)!;
        this.queued.delete(key);

        let expectedVersion = this.versions.get(key) ?? 0;
        let finalResult: SaveProgressResult = { synced: false, conflictExhausted: true };

        for (let attempt = 0; attempt <= this.maxConflictRetries; attempt += 1) {
          const response = await this.transport.upsertProgress(episodeId, {
            profileId,
            positionMs: Math.max(0, Math.round(batch.positionMs)),
            durationMs: Math.max(0, Math.round(batch.durationMs)),
            deviceName: batch.deviceName,
            expectedVersion,
          });

          const isStale =
            this.activeScopeKey !== null &&
            (this.activeScopeKey !== key || this.scopeGeneration !== generationAtStart);

          if (response.ok) {
            if (isStale) {
              finalResult = { synced: false, stale: true };
            } else {
              this.versions.set(key, response.item.version);
              finalResult = { synced: true, item: response.item };
            }
            break;
          }

          if (isStale) {
            finalResult = { synced: false, stale: true };
            break;
          }

          // Absorb server latest.version (explicitly handling latest.version === 0)
          const serverLatestVersion = response.conflict.latest?.version ?? 0;
          this.versions.set(key, serverLatestVersion);
          expectedVersion = serverLatestVersion;
          finalResult = { synced: false, conflictExhausted: true, item: response.conflict.latest };
        }

        for (const resolve of batch.resolvers) {
          resolve(finalResult);
        }
      }
    } finally {
      this.inFlight.delete(key);
    }
  }
}
