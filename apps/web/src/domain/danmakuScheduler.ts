import type { DanmakuItem } from '@kirastream/shared-types';

export interface ScheduledDanmaku {
  item: DanmakuItem;
  trackIndex: number;
  durationMs: number;
}

export interface DanmakuQueryResult {
  active: ScheduledDanmaku[];
  scanned: number;
}

export interface DanmakuSchedulerOptions {
  maxScrollTracks?: number;
  maxPinnedTracks?: number;
  scrollDurationMs?: number;
  pinnedDurationMs?: number;
  minScrollGapMs?: number;
}

/**
 * Collision-free multi-track danmaku scheduler matching Android `DanmakuTrackScheduler.kt`
 * with Web-optimized time-indexed cursor + binary search for 3000-item episodes and backward seeks.
 * Preserves negative external IDs (-cid) and >32-bit safe integer snowflake IDs with zero bitwise ops.
 */
export class DanmakuTrackScheduler {
  private readonly maxScrollTracks: number;
  private readonly maxPinnedTracks: number;
  private readonly scrollDurationMs: number;
  private readonly pinnedDurationMs: number;
  private readonly minScrollGapMs: number;

  private scrollTrackFreeAt: number[];
  private topTrackFreeAt: number[];
  private bottomTrackFreeAt: number[];

  private byId = new Map<number, DanmakuItem>();
  private scheduled: ScheduledDanmaku[] = [];
  private maxDurationMs = 0;
  private cursorIndex = 0;
  private lastPositionMs = Number.NEGATIVE_INFINITY;

  constructor(options?: DanmakuSchedulerOptions) {
    this.maxScrollTracks = options?.maxScrollTracks ?? 6;
    this.maxPinnedTracks = options?.maxPinnedTracks ?? 3;
    this.scrollDurationMs = options?.scrollDurationMs ?? 7_500;
    this.pinnedDurationMs = options?.pinnedDurationMs ?? 4_000;
    this.minScrollGapMs = options?.minScrollGapMs ?? 1_400;

    this.scrollTrackFreeAt = new Array<number>(this.maxScrollTracks).fill(Number.NEGATIVE_INFINITY);
    this.topTrackFreeAt = new Array<number>(this.maxPinnedTracks).fill(Number.NEGATIVE_INFINITY);
    this.bottomTrackFreeAt = new Array<number>(this.maxPinnedTracks).fill(Number.NEGATIVE_INFINITY);
  }

  /**
   * Replaces the full batch, deduplicating by exact numeric ID (supporting negative & >32-bit IDs).
   */
  scheduleBatch(items: readonly DanmakuItem[]): ScheduledDanmaku[] {
    this.byId.clear();
    for (const item of items) {
      if (!this.byId.has(item.id)) {
        this.byId.set(item.id, item);
      }
    }
    return this.rebuildSchedule();
  }

  /**
   * Inserts a single danmaku (from HTTP POST 201 or WS broadcast), deduplicating by exact item.id
   * regardless of arrival order. Returns true if newly inserted, false if duplicate.
   */
  upsertItem(item: DanmakuItem): boolean {
    if (this.byId.has(item.id)) {
      return false;
    }
    this.byId.set(item.id, item);

    // Fast path: append in chronological order when >= last scheduled item
    const last = this.scheduled[this.scheduled.length - 1];
    if (!last || item.timeMs >= last.item.timeMs) {
      const placed = this.allocateTrack(item);
      if (placed) {
        this.scheduled.push(placed);
        if (placed.durationMs > this.maxDurationMs) {
          this.maxDurationMs = placed.durationMs;
        }
      }
      return true;
    }

    // Out-of-order insertion: rebuild deterministically to keep track collision-free & sorted
    this.rebuildSchedule();
    return true;
  }

  size(): number {
    return this.byId.size;
  }

  allItems(): DanmakuItem[] {
    return Array.from(this.byId.values());
  }

  allScheduled(): readonly ScheduledDanmaku[] {
    return this.scheduled;
  }

  /**
   * Fast indexed query returning active danmakus at `positionMs` plus scanned element count.
   * Resets cursor cleanly on backward seek.
   */
  queryActiveAt(positionMs: number, hideSpoilers = false): DanmakuQueryResult {
    const list = this.scheduled;
    const n = list.length;
    if (n === 0) {
      this.cursorIndex = 0;
      this.lastPositionMs = positionMs;
      return { active: [], scanned: 0 };
    }

    const windowStart = positionMs - this.maxDurationMs;

    // On backward seek or large forward jump, binary-search the first item with timeMs >= windowStart.
    if (positionMs < this.lastPositionMs || positionMs - this.lastPositionMs > this.maxDurationMs) {
      this.cursorIndex = this.lowerBoundByTime(windowStart);
    } else {
      while (this.cursorIndex < n && list[this.cursorIndex].item.timeMs < windowStart) {
        this.cursorIndex += 1;
      }
    }
    this.lastPositionMs = positionMs;

    const active: ScheduledDanmaku[] = [];
    let scanned = 0;
    for (let i = this.cursorIndex; i < n; i += 1) {
      const s = list[i];
      scanned += 1;
      if (s.item.timeMs > positionMs) {
        break;
      }
      if (
        (!hideSpoilers || !s.item.isSpoiler) &&
        positionMs >= s.item.timeMs &&
        positionMs <= s.item.timeMs + s.durationMs
      ) {
        active.push(s);
      }
    }

    return { active, scanned };
  }

  activeAt(positionMs: number, hideSpoilers = false): ScheduledDanmaku[] {
    return this.queryActiveAt(positionMs, hideSpoilers).active;
  }

  /**
   * Reference linear baseline for testing equivalence against indexed queryActiveAt.
   */
  activeAtLinear(positionMs: number, hideSpoilers = false): ScheduledDanmaku[] {
    return this.scheduled.filter(
      (s) =>
        (!hideSpoilers || !s.item.isSpoiler) &&
        positionMs >= s.item.timeMs &&
        positionMs <= s.item.timeMs + s.durationMs,
    );
  }

  reset(): void {
    this.byId.clear();
    this.scheduled = [];
    this.maxDurationMs = 0;
    this.cursorIndex = 0;
    this.lastPositionMs = Number.NEGATIVE_INFINITY;
    this.resetTracks();
  }

  private resetTracks(): void {
    this.scrollTrackFreeAt.fill(Number.NEGATIVE_INFINITY);
    this.topTrackFreeAt.fill(Number.NEGATIVE_INFINITY);
    this.bottomTrackFreeAt.fill(Number.NEGATIVE_INFINITY);
  }

  private rebuildSchedule(): ScheduledDanmaku[] {
    this.resetTracks();
    const sorted = Array.from(this.byId.values()).sort((a, b) => a.timeMs - b.timeMs || a.id - b.id);
    const out: ScheduledDanmaku[] = [];
    let maxDur = 0;
    for (const item of sorted) {
      const placed = this.allocateTrack(item);
      if (placed) {
        out.push(placed);
        if (placed.durationMs > maxDur) {
          maxDur = placed.durationMs;
        }
      }
    }
    this.scheduled = out;
    this.maxDurationMs = maxDur;
    this.cursorIndex = 0;
    this.lastPositionMs = Number.NEGATIVE_INFINITY;
    return out;
  }

  private allocateTrack(item: DanmakuItem): ScheduledDanmaku | null {
    if (item.mode === 2) {
      const track = this.findAvailableTrack(this.topTrackFreeAt, item.timeMs);
      if (track === null) return null;
      this.topTrackFreeAt[track] = item.timeMs + this.pinnedDurationMs;
      return { item, trackIndex: track, durationMs: this.pinnedDurationMs };
    }
    if (item.mode === 3) {
      const track = this.findAvailableTrack(this.bottomTrackFreeAt, item.timeMs);
      if (track === null) return null;
      this.bottomTrackFreeAt[track] = item.timeMs + this.pinnedDurationMs;
      return { item, trackIndex: track, durationMs: this.pinnedDurationMs };
    }
    const track = this.findAvailableTrack(this.scrollTrackFreeAt, item.timeMs);
    if (track === null) return null;
    const extraGap = Math.min(item.content.length * 45, 1_600);
    this.scrollTrackFreeAt[track] = item.timeMs + this.minScrollGapMs + extraGap;
    return { item, trackIndex: track, durationMs: this.scrollDurationMs };
  }

  private findAvailableTrack(freeAt: number[], nowMs: number): number | null {
    for (let i = 0; i < freeAt.length; i += 1) {
      if (freeAt[i] <= nowMs) return i;
    }
    return null;
  }

  private lowerBoundByTime(targetMs: number): number {
    let lo = 0;
    let hi = this.scheduled.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.scheduled[mid].item.timeMs < targetMs) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }
}
