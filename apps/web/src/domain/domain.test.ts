import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DanmakuItem, EpisodeItem, WatchProgressItem } from '@kirastream/shared-types';
import {
  buildFallbackCoverUrl,
  buildPrimaryCoverUrl,
  CoverFallbackLimiter,
  extractAllowedBangumiCoverPath,
  nextCoverStateOnError,
} from './coverUrl';
import { DanmakuTrackScheduler } from './danmakuScheduler';
import {
  computeIsolatedEpisodeKey,
  decodeEpisodeContext,
  resolveCatalogEpisodeKey,
  resolveEpisode,
} from './episodeIdentity';
import {
  clearCloudProfileId,
  generateHighEntropyProfileId,
  loadLocalWatchHistory,
  loadSavedCloudProfileId,
  ProgressSyncCoordinator,
  saveCloudProfileId,
  saveLocalWatchRecord,
  validateSyncProfileId,
  type ProgressSyncTransport,
} from './progressSync';
import { createSafeStorage } from './safeStorage';
import { formatTagQuery, parseAnimeSearchQuery } from './searchQuery';
import {
  classifyHlsError,
  classifyMediaError,
  isHlsUrl,
  sanitizeHttpUrl,
  selectPlaybackEngine,
  validateMediaUrl,
} from './urlSafety';
import { WatchPartySyncController } from './watchPartySync';

afterEach(() => {
  vi.useRealTimers();
});

describe('V-10.a: Kotlin ResolvedEpisode 64-bit golden vectors & context decode', () => {
  const sampleEpisodes: EpisodeItem[] = [
    {
      bgmEpId: 1234567,
      epNumber: 1,
      sortNumber: 1,
      episodeType: 0,
      title: 'The Journey Begins',
      titleCn: '冒险的终点',
      airDate: '2023-09-29',
      duration: '24:00',
    },
    {
      bgmEpId: 1234568,
      epNumber: 12.5,
      sortNumber: 12.5,
      episodeType: 0,
      title: 'Recap',
      titleCn: '总集篇',
      airDate: '2023-12-22',
      duration: '24:00',
    },
    {
      bgmEpId: 1234569,
      epNumber: 100,
      sortNumber: 100,
      episodeType: 0,
      title: 'Ep 100',
      titleCn: '第一百话',
      airDate: '2024-06-01',
      duration: '24:00',
    },
    {
      bgmEpId: 1234570,
      epNumber: 2,
      sortNumber: 14, // sortNumber != epNumber (cross-season continuous numbering)
      episodeType: 0,
      title: 'Second Season Ep 2',
      titleCn: '第二季第二话',
      airDate: '2025-01-10',
      duration: '24:00',
    },
    {
      bgmEpId: 1234571,
      epNumber: 5,
      sortNumber: 5,
      episodeType: 0,
      title: 'Duplicate A',
      titleCn: '重复编号甲',
      airDate: '2025-02-01',
      duration: '24:00',
    },
    {
      bgmEpId: 1234572,
      epNumber: 5,
      sortNumber: 5,
      episodeType: 0,
      title: 'Duplicate B',
      titleCn: '重复编号乙',
      airDate: '2025-02-08',
      duration: '24:00',
    },
  ];

  it('matches Tier 1 regular episodes, Tier 2 bgmEpId episodes, and exact Kotlin negative-64-bit Tier 3 golden vector', () => {
    // 1. Tier 1 regular episode
    const r1 = resolveEpisode(400602, '第1话 冒险的终点', 0, sampleEpisodes);
    expect(r1.key).toBe(40060201);
    expect(Number.isSafeInteger(r1.key)).toBe(true);
    expect(decodeEpisodeContext(r1.key)).toEqual({
      tier: 'regular',
      episodeId: 40060201,
      bgmId: 400602,
      epNumber: 1,
    });

    // 2. Tier 2 decimal 12.5, ep 100, sortNumber != epNumber, duplicate epNumber disambiguated by Chinese title
    const rDecimal = resolveEpisode(400602, '第12.5话 总集篇', 1, sampleEpisodes);
    expect(rDecimal.key).toBe(1_000_000_000_000_000 + 400602 * 100_000_000 + 1234568);
    expect(decodeEpisodeContext(rDecimal.key)).toEqual({
      tier: 'bgm_episode',
      episodeId: rDecimal.key,
      bgmId: 400602,
      bgmEpId: 1234568,
    });

    const r100 = resolveEpisode(400602, 'EP 100 第一百话', 2, sampleEpisodes);
    expect(r100.key).toBe(1_000_000_000_000_000 + 400602 * 100_000_000 + 1234569);

    const rSortDiff = resolveEpisode(400602, '第14话 第二季第二话', 3, sampleEpisodes);
    expect(rSortDiff.key).toBe(1_000_000_000_000_000 + 400602 * 100_000_000 + 1234570);

    const rDupDisambiguated = resolveEpisode(400602, '第5话 重复编号乙', 5, sampleEpisodes);
    expect(rDupDisambiguated.episode?.bgmEpId).toBe(1234572);
    expect(rDupDisambiguated.key).toBe(1_000_000_000_000_000 + 400602 * 100_000_000 + 1234572);

    // 3. Tier 3 negative 64-bit signed Long hash golden vector (Kotlin ushr(1) vs broken signed shift)
    const goldenNegHash = computeIsolatedEpisodeKey(400602, 'SP10 葬送的芙莉莲特别篇', 9);
    expect(goldenNegHash).toBe(8096313307505121);
    expect(goldenNegHash).not.toBe(7724276452729313); // signed-shift bug value
    expect(Number.isSafeInteger(goldenNegHash)).toBe(true);

    const rSpecial = resolveEpisode(400602, 'SP10 葬送的芙莉莲特别篇', 9, sampleEpisodes);
    expect(rSpecial.key).toBe(8096313307505121);
    expect(decodeEpisodeContext(rSpecial.key)).toEqual({
      tier: 'isolated',
      episodeId: 8096313307505121,
      bgmId: null,
    });

    // 4. UTF-16 surrogate pair stability (matches Kotlin Char.code iteration)
    const surrogateKey = computeIsolatedEpisodeKey(400602, 'SP🌟特别篇', 0);
    expect(Number.isSafeInteger(surrogateKey)).toBe(true);
    expect(surrogateKey).toBeGreaterThanOrEqual(8_000_000_000_000_000);
    expect(surrogateKey).toBeLessThan(9_000_000_000_000_000);

    // 5. Direct catalog item helper consistency
    expect(resolveCatalogEpisodeKey(400602, sampleEpisodes[0], 0, sampleEpisodes)).toBe(40060201);
    expect(resolveCatalogEpisodeKey(400602, sampleEpisodes[3], 3, sampleEpisodes)).toBe(
      1_000_000_000_000_000 + 400602 * 100_000_000 + 1234570,
    );
  });
});

describe('V-5.a: Cover whitelist, one-shot fallback state machine, and cancellable sliding-window limiter', () => {
  it('enforces Bangumi path whitelist and blocks traversal or non-Bangumi hosts', () => {
    expect(
      extractAllowedBangumiCoverPath('https://proxy.redverse.top/img/pic/cover/l/13/c5/400602_ZI8Yg.jpg'),
    ).toBe('pic/cover/l/13/c5/400602_ZI8Yg.jpg');
    expect(
      buildPrimaryCoverUrl('https://lain.bgm.tv/pic/cover/l/13/c5/400602_ZI8Yg.jpg', 400),
    ).toBe('https://proxy.redverse.top/img/r/400/pic/cover/l/13/c5/400602_ZI8Yg.jpg');
    expect(
      buildFallbackCoverUrl('https://proxy.redverse.top/img/r/800/pic/cover/l/13/c5/400602_ZI8Yg.jpg', 400, ''),
    ).toBe('/api/v1/img/r/400/pic/cover/l/13/c5/400602_ZI8Yg.jpg');

    // Non-Bangumi host & path traversal blocked -> null (zero /api/v1/img/ calls)
    expect(extractAllowedBangumiCoverPath('https://evil.example.com/pic/cover/1.jpg')).toBeNull();
    expect(
      buildFallbackCoverUrl('https://proxy.redverse.top/img/pic/cover/../../etc/passwd', 400, ''),
    ).toBeNull();
    expect(
      buildFallbackCoverUrl('https://proxy.redverse.top/img/pic/cover/%2e%2e/secret.jpg', 400, ''),
    ).toBeNull();

    // One-shot fallback state machine prevents infinite retry loop
    expect(nextCoverStateOnError('primary', true)).toBe('queued_fallback');
    expect(nextCoverStateOnError('primary', false)).toBe('placeholder');
    expect(nextCoverStateOnError('fallback', true)).toBe('placeholder');
  });

  it('caps permits to <= 8 in every rolling 1000ms window and cancels queued entries on unmount', async () => {
    vi.useFakeTimers();
    const limiter = new CoverFallbackLimiter({ maxPerWindow: 8, windowMs: 1000 });
    const grantedTimes: number[] = [];

    const handles = Array.from({ length: 30 }, () => {
      const h = limiter.acquire();
      void h.promise.then((ok) => {
        if (ok) grantedTimes.push(Date.now());
      });
      return h;
    });

    await vi.advanceTimersByTimeAsync(5000);
    await Promise.all(handles.map((h) => h.promise));

    expect(grantedTimes).toHaveLength(30);
    // Strict sliding window: for every timestamp t, count in [t, t + 1000) <= 8
    for (const start of grantedTimes) {
      const inWindow = grantedTimes.filter((t) => t >= start && t < start + 1000).length;
      expect(inWindow).toBeLessThanOrEqual(8);
    }

    // Cancellation on unmount: queue 20, immediately cancel queued items after initial burst
    limiter.reset();
    let grantedAfterUnmount = 0;
    const unmountHandles = Array.from({ length: 20 }, () => {
      const h = limiter.acquire();
      void h.promise.then((ok) => {
        if (ok) grantedAfterUnmount += 1;
      });
      return h;
    });
    await Promise.resolve();
    expect(grantedAfterUnmount).toBe(8);
    expect(limiter.pendingCount()).toBe(12);

    // Unmount cancels remaining 12 queued tasks
    for (const h of unmountHandles) h.cancel();
    expect(limiter.pendingCount()).toBe(0);

    await vi.advanceTimersByTimeAsync(5000);
    expect(grantedAfterUnmount).toBe(8);
  });
});

describe('V-8.a / V-10.b / V-11.a: Search query parser, URL safety, isHlsUrl & Safari-first selectPlaybackEngine', () => {
  it('parses full-width/case-insensitive tag queries and treats blank input as empty', () => {
    expect(parseAnimeSearchQuery('')).toEqual({ keyword: '', tag: '', isEmpty: true });
    expect(parseAnimeSearchQuery('   ')).toEqual({ keyword: '', tag: '', isEmpty: true });
    expect(parseAnimeSearchQuery('tag:')).toEqual({ keyword: '', tag: '', isEmpty: true });
    expect(parseAnimeSearchQuery('TAG：科幻 青春')).toEqual({
      keyword: '青春',
      tag: '科幻',
      isEmpty: false,
    });
    expect(formatTagQuery('奇幻')).toBe('tag:奇幻');
  });

  it('blocks XSS protocols, HTTPS mixed content, query-spoofed .m3u8, and prioritizes Safari native HLS', () => {
    expect(sanitizeHttpUrl('javascript:alert(1)')).toBeNull();
    expect(sanitizeHttpUrl('data:text/html,<h1>x</h1>')).toBeNull();
    expect(sanitizeHttpUrl('file:///etc/passwd')).toBeNull();
    expect(sanitizeHttpUrl('https://bgm.tv/subject/400602')).toBe('https://bgm.tv/subject/400602');

    // Mixed content check on HTTPS page
    expect(validateMediaUrl('http://example.com/a.mp4', 'https:').kind).toBe('mixed_content');
    expect(validateMediaUrl('http://example.com/a.m3u8', 'https:').kind).toBe('mixed_content');
    expect(validateMediaUrl('javascript:void(0)', 'https:').kind).toBe('invalid_protocol');
    expect(validateMediaUrl('https://cdn.example/ep1.m3u8?token=1', 'https:').ok).toBe(true);

    // isHlsUrl boundaries
    expect(isHlsUrl('https://cdn.example/live/ep1.M3U8?token=1')).toBe(true);
    expect(isHlsUrl('https://cdn.example/video.mp4?ref=a.m3u8')).toBe(false);
    expect(isHlsUrl('blob:https://example.com/uuid')).toBe(false);

    // Safari dual-true capability MUST select 'native'
    expect(
      selectPlaybackEngine('https://cdn.example/live/ep1.m3u8?token=1', {
        nativeHlsSupported: true,
        hlsJsSupported: true,
      }),
    ).toBe('native');
    // Chrome/Edge/Firefox -> 'hls.js'
    expect(
      selectPlaybackEngine('https://cdn.example/live/ep1.m3u8?token=1', {
        nativeHlsSupported: false,
        hlsJsSupported: true,
      }),
    ).toBe('hls.js');
    // Neither supported -> 'unsupported'
    expect(
      selectPlaybackEngine('https://cdn.example/live/ep1.m3u8?token=1', {
        nativeHlsSupported: false,
        hlsJsSupported: false,
      }),
    ).toBe('unsupported');
    // Non-HLS always 'native'
    expect(
      selectPlaybackEngine('https://cdn.example/video.mp4', {
        nativeHlsSupported: false,
        hlsJsSupported: true,
      }),
    ).toBe('native');

    // Error classifications
    expect(classifyMediaError(2).kind).toBe('network');
    expect(classifyMediaError(3).kind).toBe('decode');
    expect(classifyMediaError(4).kind).toBe('src_not_supported');
    expect(classifyHlsError('networkError').kind).toBe('hls_cors_network');
    expect(classifyHlsError('mediaError').kind).toBe('hls_decode');
    expect(classifyHlsError('importError').kind).toBe('hls_import');
    expect(classifyHlsError('unsupported').kind).toBe('hls_unsupported');
  });
});

describe('V-10.b: DanmakuTrackScheduler dedup race, backward seek, and 3000-item indexed benchmark', () => {
  const makeDanmaku = (id: number, timeMs: number, content = '弹幕'): DanmakuItem => ({
    id,
    episodeId: 40060201,
    timeMs,
    timeBucket: Math.floor(timeMs / 180_000),
    mode: 1,
    color: '#FFFFFF',
    content,
    senderName: 'Web',
    isSpoiler: false,
    createdAt: '2026-12-26T00:00:00Z',
  });

  it('deduplicates HTTP-first and WS-first arrival races for negative and >32-bit snowflake IDs', () => {
    const scheduler = new DanmakuTrackScheduler();
    scheduler.scheduleBatch([makeDanmaku(-123456, 1000, 'dandan'), makeDanmaku(1840000000000000, 2000, 'snow')]);
    expect(scheduler.size()).toBe(2);

    // Order 1: HTTP response arrives first, then WS broadcast with same ID
    expect(scheduler.upsertItem(makeDanmaku(99, 5000, 'order1'))).toBe(true);
    expect(scheduler.upsertItem(makeDanmaku(99, 5000, 'order1'))).toBe(false);
    expect(scheduler.size()).toBe(3);

    // Order 2: WS pushes ID=100 first, then HTTP 201 returns same ID=100
    expect(scheduler.upsertItem(makeDanmaku(100, 6000, 'order2'))).toBe(true);
    expect(scheduler.upsertItem(makeDanmaku(100, 6000, 'order2'))).toBe(false);
    expect(scheduler.size()).toBe(4);
  });

  it('matches linear baseline 100% on 3000 items including backward seek (1200s -> 10s) with far fewer visited items', () => {
    const scheduler = new DanmakuTrackScheduler();
    const items: DanmakuItem[] = [];
    for (let i = 0; i < 3000; i += 1) {
      items.push(makeDanmaku(i < 1500 ? -(i + 1) : 1840000000000000 + i, i * 480, `dm-${i}`));
    }
    scheduler.scheduleBatch(items);

    // Seek forward to 1200s, then backward seek to 10s
    const at1200 = scheduler.queryActiveAt(1_200_000);
    expect(at1200.active.map((s) => s.item.id)).toEqual(
      scheduler.activeAtLinear(1_200_000).map((s) => s.item.id),
    );

    const afterBackSeek = scheduler.queryActiveAt(10_000);
    expect(afterBackSeek.active.map((s) => s.item.id)).toEqual(
      scheduler.activeAtLinear(10_000).map((s) => s.item.id),
    );
    expect(afterBackSeek.active.length).toBeGreaterThan(0);

    // 200-query batch verifying exact equivalence + tiny average visited element count vs 3000
    let totalScanned = 0;
    for (let q = 0; q < 200; q += 1) {
      const pos = (q * 7_100) % 1_400_000;
      const indexed = scheduler.queryActiveAt(pos);
      const linear = scheduler.activeAtLinear(pos);
      expect(indexed.active.map((s) => s.item.id)).toEqual(linear.map((s) => s.item.id));
      totalScanned += indexed.scanned;
    }
    const avgScanned = totalScanned / 200;
    expect(avgScanned).toBeLessThan(80);
  });
});

describe('V-13.a: WatchPartySyncController echo suppression, 8s self-heal, drift & Autoplay guard', () => {
  it('preserves the room clock when seeking during playback or pause', () => {
    const ctrl = new WatchPartySyncController();
    ctrl.onRemoteSyncApplied(1000, true, 0, false);
    ctrl.onRemoteSeek(2000, 16_000);
    expect(ctrl.expectedPositionMs(2750)).toBe(16_750);
    ctrl.onRemoteSyncApplied(3000, false, 17_000, false);
    ctrl.onRemoteSeek(4000, 5000);
    expect(ctrl.expectedPositionMs(4750)).toBe(5000);
  });

  it('suppresses echo until canplay + 400ms settle, self-heals after 8s, calibrates drift > 2.5s, and blocks Autoplay pause echo', () => {
    const ctrl = new WatchPartySyncController();
    // Unattached video in restricted room NEVER broadcasts
    expect(ctrl.shouldBroadcastLocalEvent(1000, 'play')).toBe(false);

    ctrl.setMediaAttached(true);
    ctrl.onRemoteSyncApplied(1000, true, 60_000, true);
    expect(ctrl.shouldBroadcastLocalEvent(1500, 'seek')).toBe(false);
    expect(ctrl.shouldBroadcastLocalEvent(8999, 'play')).toBe(false);

    // Ready + 400ms settle unlocks local control
    ctrl.onPlaybackReady(2000);
    expect(ctrl.shouldBroadcastLocalEvent(2399, 'play')).toBe(false);
    expect(ctrl.shouldBroadcastLocalEvent(2400, 'play')).toBe(true);

    // 8001ms safety self-heal if stream never emits canplay
    ctrl.onRemoteSyncApplied(10_000, true, 70_000, true);
    expect(ctrl.shouldBroadcastLocalEvent(18_000, 'seek')).toBe(false);
    expect(ctrl.shouldBroadcastLocalEvent(18_001, 'seek')).toBe(true);

    // Drift check: <= 2500ms ignored, > 2500ms calibrated
    ctrl.onRemoteSyncApplied(20_000, true, 100_000, false);
    expect(ctrl.evaluateDrift(40_000, 118_000, true, false)).toBeNull(); // 2000ms drift
    expect(ctrl.evaluateDrift(40_000, 116_000, true, false)).toBe(120_000); // 4000ms drift

    // Autoplay NotAllowedError suppresses outbound pause broadcast until user resumes
    ctrl.onAutoplayBlocked(50_000);
    expect(ctrl.isAutoplayBlocked()).toBe(true);
    expect(ctrl.shouldBroadcastLocalEvent(52_000, 'pause')).toBe(false);
    ctrl.clearAutoplayBlocked();
    expect(ctrl.shouldBroadcastLocalEvent(52_000, 'pause')).toBe(true);
  });
});

describe('V-16.a / V-17.a: ProgressSync validation, high-entropy ks_ ID, SafeStorage fallback & single-flight CAS queue', () => {
  it('blocks empty, default, wildcard *, and invalid symbols while generating 16-24 hex ks_ IDs', () => {
    for (const bad of ['', '   ', 'default', 'DEFAULT', '*', ' * ', 'ab', 'bad id!', 'a'.repeat(65)]) {
      expect(validateSyncProfileId(bad).valid, `should reject ${JSON.stringify(bad)}`).toBe(false);
    }
    const generated = generateHighEntropyProfileId();
    expect(generated).toMatch(/^ks_[0-9a-f]{16,24}$/);
    expect(validateSyncProfileId(generated).valid).toBe(true);
  });

  it('falls back to in-memory storage when localStorage/sessionStorage throws SecurityError or QuotaExceededError', () => {
    const throwingLocal = {
      getItem: () => {
        throw new DOMException('Blocked', 'SecurityError');
      },
      setItem: () => {
        throw new DOMException('Full', 'QuotaExceededError');
      },
      removeItem: () => {
        throw new DOMException('Blocked', 'SecurityError');
      },
    } as unknown as Storage;
    const throwingSession = {
      getItem: () => {
        throw new DOMException('Blocked', 'SecurityError');
      },
      setItem: () => {
        throw new DOMException('Full', 'QuotaExceededError');
      },
      removeItem: () => {
        throw new DOMException('Blocked', 'SecurityError');
      },
    } as unknown as Storage;

    const local = createSafeStorage('local', () => throwingLocal);
    const session = createSafeStorage('session', () => throwingSession);

    local.setItem('k1', 'v1');
    session.setItem('s1', 'sv1');
    expect(local.isMemoryFallback()).toBe(true);
    expect(session.isMemoryFallback()).toBe(true);
    expect(local.getItem('k1')).toBe('v1');
    expect(session.getItem('s1')).toBe('sv1');

    // Local history & cloud binding/unbinding remain intact without losing local data
    saveLocalWatchRecord(local, { episodeId: 40060201, bgmId: 400602, positionMs: 45_000, durationMs: 1_440_000 });
    expect(saveCloudProfileId(local, 'ks_0123456789abcdef0123').valid).toBe(true);
    expect(loadSavedCloudProfileId(local)).toBe('ks_0123456789abcdef0123');
    clearCloudProfileId(local);
    expect(loadSavedCloudProfileId(local)).toBeNull();
    expect(loadLocalWatchHistory(local)).toHaveLength(1);
  });

  it('normalizes GET 404 to version=0, serializes writes, retries 409 (including latest.version===0), caps retries, and discards stale episode responses', async () => {
    const calls: Array<{ ep: number; expectedVersion: number; pos: number }> = [];
    let mode: 'conflict_3' | 'conflict_zero' | 'always_conflict' | 'stale_delay' = 'conflict_3';
    let attemptCount = 0;
    let releaseSlow!: () => void;

    const transport: ProgressSyncTransport = {
      async getProgress() {
        return null; // 404 normalized
      },
      async upsertProgress(episodeId, payload) {
        calls.push({ ep: episodeId, expectedVersion: payload.expectedVersion, pos: payload.positionMs });
        attemptCount += 1;

        if (mode === 'conflict_3' && attemptCount === 1) {
          return {
            ok: false,
            conflict: {
              code: 'VERSION_CONFLICT',
              message: 'conflict',
              latest: {
                profileId: payload.profileId ?? '',
                episodeId,
                positionMs: 10_000,
                durationMs: 100_000,
                deviceName: 'Android',
                version: 3,
                updatedAt: '2026-12-26T00:00:00Z',
              },
            },
          };
        }
        if (mode === 'conflict_zero' && attemptCount === 1) {
          return {
            ok: false,
            conflict: {
              code: 'VERSION_CONFLICT',
              message: 'conflict zero',
              latest: {
                profileId: payload.profileId ?? '',
                episodeId,
                positionMs: 0,
                durationMs: 0,
                deviceName: 'Web',
                version: 0,
                updatedAt: '2026-12-26T00:00:00Z',
              },
            },
          };
        }
        if (mode === 'always_conflict') {
          return {
            ok: false,
            conflict: {
              code: 'VERSION_CONFLICT',
              message: 'conflict loop',
              latest: {
                profileId: payload.profileId ?? '',
                episodeId,
                positionMs: 0,
                durationMs: 0,
                deviceName: 'Other',
                version: payload.expectedVersion + 1,
                updatedAt: '2026-12-26T00:00:00Z',
              },
            },
          };
        }
        if (mode === 'stale_delay') {
          await new Promise<void>((r) => {
            releaseSlow = r;
          });
        }
        const saved: WatchProgressItem = {
          profileId: payload.profileId ?? '',
          episodeId,
          positionMs: payload.positionMs,
          durationMs: payload.durationMs ?? 0,
          deviceName: payload.deviceName ?? 'Web',
          version: payload.expectedVersion + 1,
          updatedAt: '2026-12-26T00:00:05Z',
        };
        return { ok: true, item: saved };
      },
    };

    const coord = new ProgressSyncCoordinator(transport, { maxConflictRetries: 2 });
    const profileId = 'ks_0123456789abcdef0123';
    coord.setActiveScope(profileId, 40060201);

    // 1. GET 404 -> version = 0
    expect(await coord.loadRemoteProgress(profileId, 40060201)).toBeNull();
    expect(coord.getKnownVersion(profileId, 40060201)).toBe(0);

    // 2. Concurrent saves serialize (single-flight) & coalesce queued updates + recover 409 latest.version=3
    const p1 = coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 20_000, durationMs: 100_000 });
    const p2 = coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 25_000, durationMs: 100_000 });
    const p3 = coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 30_000, durationMs: 100_000 });
    const [r1, r2, r3] = await Promise.all([p1, p2, p3]);
    expect(r1.synced).toBe(true);
    expect(r2.synced).toBe(true);
    expect(r3.synced).toBe(true);
    // p1: v0 -> 409(v3) -> v3->v4; p2+p3 coalesced into single follow-up write: v4->v5 at pos=30_000
    expect(calls).toEqual([
      { ep: 40060201, expectedVersion: 0, pos: 20_000 },
      { ep: 40060201, expectedVersion: 3, pos: 20_000 },
      { ep: 40060201, expectedVersion: 4, pos: 30_000 },
    ]);
    expect(coord.getKnownVersion(profileId, 40060201)).toBe(5);

    // 3. 409 with latest.version === 0
    mode = 'conflict_zero';
    attemptCount = 0;
    const rZero = await coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 40_000, durationMs: 100_000 });
    expect(rZero.synced).toBe(true);
    expect(rZero.item?.version).toBe(1);

    // 4. Persistent 409 terminates after bounded retries (initial + 2 retries = 3 PUTs)
    mode = 'always_conflict';
    attemptCount = 0;
    const rExhaust = await coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 50_000, durationMs: 100_000 });
    expect(rExhaust.synced).toBe(false);
    expect(rExhaust.conflictExhausted).toBe(true);
    expect(attemptCount).toBe(3);

    // 5. Stale response discarded on episode switch
    mode = 'stale_delay';
    const slowSave = coord.saveProgress({ profileId, episodeId: 40060201, positionMs: 60_000, durationMs: 100_000 });
    coord.setActiveScope(profileId, 40060202);
    releaseSlow();
    const staleRes = await slowSave;
    expect(staleRes.stale).toBe(true);
    expect(coord.getKnownVersion(profileId, 40060202)).toBe(0);
  });
});
