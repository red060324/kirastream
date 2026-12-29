export interface WatchPartySyncOptions {
  defaultSuppressWindowMs?: number;
  readySettleWindowMs?: number;
  maxAwaitingSeekReadyMs?: number;
  driftThresholdMs?: number;
}

/**
 * Pure state machine mirroring Android `WatchPartySyncController.kt` plus browser-specific guards:
 * 1. Suppresses local echo broadcasts while a remote seek buffers until `canplay` + settle window (8s safety fallback).
 * 2. Detects large drift (> 2.5s) on periodic 20s checks.
 * 3. Suppresses outbound `pause` broadcasts when browser Autoplay Policy rejects remote `play()` with `NotAllowedError`.
 * 4. Prevents unattached/empty `<video>` elements in restricted rooms from emitting bogus sync frames.
 */
export class WatchPartySyncController {
  private readonly defaultSuppressWindowMs: number;
  private readonly readySettleWindowMs: number;
  private readonly maxAwaitingSeekReadyMs: number;
  private readonly driftThresholdMs: number;

  private hasReference = false;
  private refPositionMs = 0;
  private refWallClockMs = 0;
  private refIsPlaying = false;

  private suppressUntilMs = 0;
  private awaitingRemoteSeekReady = false;
  private awaitingSeekDeadlineMs = 0;
  private autoplayBlocked = false;
  private mediaAttached = false;

  constructor(options?: WatchPartySyncOptions) {
    this.defaultSuppressWindowMs = options?.defaultSuppressWindowMs ?? 900;
    this.readySettleWindowMs = options?.readySettleWindowMs ?? 400;
    this.maxAwaitingSeekReadyMs = options?.maxAwaitingSeekReadyMs ?? 8_000;
    this.driftThresholdMs = options?.driftThresholdMs ?? 2_500;
  }

  setMediaAttached(attached: boolean): void {
    this.mediaAttached = attached;
    if (!attached) {
      this.awaitingRemoteSeekReady = false;
      this.awaitingSeekDeadlineMs = 0;
    }
  }

  isMediaAttached(): boolean {
    return this.mediaAttached;
  }

  isAutoplayBlocked(): boolean {
    return this.autoplayBlocked;
  }

  onAutoplayBlocked(nowMs: number, suppressWindowMs = 1_500): void {
    this.autoplayBlocked = true;
    this.suppressUntilMs = Math.max(this.suppressUntilMs, nowMs + suppressWindowMs);
  }

  clearAutoplayBlocked(): void {
    this.autoplayBlocked = false;
  }

  onRemoteSyncApplied(
    nowMs: number,
    isPlaying: boolean,
    positionMs: number,
    didSeek: boolean,
    suppressWindowMs = this.defaultSuppressWindowMs,
  ): void {
    this.hasReference = true;
    this.refPositionMs = Math.max(0, positionMs);
    this.refWallClockMs = nowMs;
    this.refIsPlaying = isPlaying;
    this.suppressUntilMs = Math.max(this.suppressUntilMs, nowMs + suppressWindowMs);
    if (didSeek && this.mediaAttached) {
      this.awaitingRemoteSeekReady = true;
      this.awaitingSeekDeadlineMs = nowMs + this.maxAwaitingSeekReadyMs;
    }
  }

  // A seek changes the room clock's position without changing its playback state.
  onRemoteSeek(nowMs: number, positionMs: number): void {
    this.onRemoteSyncApplied(nowMs, this.refIsPlaying, positionMs, true);
  }

  onLocalPauseForBackground(nowMs: number, suppressWindowMs = 1_000): void {
    this.suppressUntilMs = Math.max(this.suppressUntilMs, nowMs + suppressWindowMs);
  }

  onLocalUserEvent(nowMs: number, isPlaying: boolean, positionMs: number): void {
    this.hasReference = true;
    this.refPositionMs = Math.max(0, positionMs);
    this.refWallClockMs = nowMs;
    this.refIsPlaying = isPlaying;
  }

  onPlaybackReady(nowMs: number): void {
    if (this.awaitingRemoteSeekReady) {
      this.awaitingRemoteSeekReady = false;
      this.awaitingSeekDeadlineMs = 0;
      this.suppressUntilMs = Math.max(this.suppressUntilMs, nowMs + this.readySettleWindowMs);
    }
  }

  shouldBroadcastLocalEvent(nowMs: number, action?: 'play' | 'pause' | 'seek'): boolean {
    if (!this.mediaAttached) {
      return false;
    }
    if (this.autoplayBlocked && action === 'pause') {
      return false;
    }
    if (this.awaitingRemoteSeekReady) {
      if (nowMs <= this.awaitingSeekDeadlineMs) {
        return false;
      }
      // Safety self-heal if stream hung past deadline
      this.awaitingRemoteSeekReady = false;
      this.awaitingSeekDeadlineMs = 0;
    }
    return nowMs >= this.suppressUntilMs;
  }

  expectedPositionMs(nowMs: number): number | null {
    if (!this.hasReference) return null;
    if (!this.refIsPlaying) return this.refPositionMs;
    const elapsedMs = Math.max(0, nowMs - this.refWallClockMs);
    return this.refPositionMs + elapsedMs;
  }

  evaluateDrift(
    nowMs: number,
    localPositionMs: number,
    localIsPlaying: boolean,
    localIsBuffering: boolean,
  ): number | null {
    if (!this.mediaAttached) return null;
    if (!this.hasReference || !this.refIsPlaying || !localIsPlaying || localIsBuffering) return null;
    if (this.awaitingRemoteSeekReady && nowMs <= this.awaitingSeekDeadlineMs) return null;
    if (nowMs < this.suppressUntilMs) return null;

    const elapsedMs = Math.max(0, nowMs - this.refWallClockMs);
    const expectedPosMs = this.refPositionMs + elapsedMs;
    if (Math.abs(localPositionMs - expectedPosMs) > this.driftThresholdMs) {
      return expectedPosMs;
    }
    return null;
  }

  reset(): void {
    this.hasReference = false;
    this.refPositionMs = 0;
    this.refWallClockMs = 0;
    this.refIsPlaying = false;
    this.suppressUntilMs = 0;
    this.awaitingRemoteSeekReady = false;
    this.awaitingSeekDeadlineMs = 0;
    this.autoplayBlocked = false;
    this.mediaAttached = false;
  }
}
