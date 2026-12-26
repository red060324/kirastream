export type CoverVariant = 400 | 800;
export type CoverLoadState = 'primary' | 'queued_fallback' | 'fallback' | 'placeholder';

const PRIMARY_PROXY_ORIGIN = 'https://proxy.redverse.top';
const ALLOWED_BANGUMI_HOSTS = new Set(['proxy.redverse.top', 'lain.bgm.tv']);
const COVER_PATH_WHITELIST_RE = /^(?:r\/(?:400|800)\/)?pic\/(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_.-]+$/;
const VARIANT_PREFIX_RE = /^r\/(?:400|800)\//;

/**
 * Extracts a strictly allowlisted relative Bangumi `pic/...` path.
 * Rejects `..` traversal segments, non-Bangumi hosts, and arbitrary URLs.
 */
export function extractAllowedBangumiCoverPath(rawUrl: string): string | null {
  const trimmed = rawUrl.trim();
  if (!trimmed) return null;
  // Reject literal or percent-encoded path traversal before WHATWG URL normalization resolves it
  if (/(?:\.\.|%2e%2e|\\|%5c)/i.test(trimmed)) {
    return null;
  }

  let candidatePath: string | null = null;

  if (trimmed.startsWith('/api/v1/img/')) {
    candidatePath = trimmed.slice('/api/v1/img/'.length);
  } else {
    let parsed: URL;
    try {
      parsed = new URL(trimmed);
    } catch {
      return null;
    }
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
      return null;
    }
    const host = parsed.hostname.toLowerCase();
    if (ALLOWED_BANGUMI_HOSTS.has(host)) {
      let p = parsed.pathname.replace(/^\/+/, '');
      if (host === 'proxy.redverse.top') {
        if (!p.startsWith('img/')) return null;
        p = p.slice('img/'.length);
      }
      candidatePath = p;
    } else if (parsed.pathname.startsWith('/api/v1/img/')) {
      candidatePath = parsed.pathname.slice('/api/v1/img/'.length);
    } else {
      return null;
    }
  }

  if (!candidatePath) return null;
  let decoded: string;
  try {
    decoded = decodeURIComponent(candidatePath);
  } catch {
    return null;
  }

  if (decoded.includes('..') || decoded.includes('\\') || !COVER_PATH_WHITELIST_RE.test(decoded)) {
    return null;
  }

  return decoded.replace(VARIANT_PREFIX_RE, '');
}

export function buildPrimaryCoverUrl(rawUrl: string, variant: CoverVariant = 400): string | null {
  const picPath = extractAllowedBangumiCoverPath(rawUrl);
  if (!picPath) return null;
  return `${PRIMARY_PROXY_ORIGIN}/img/r/${variant}/${picPath}`;
}

export function buildFallbackCoverUrl(
  rawUrl: string,
  variant: CoverVariant,
  apiBaseUrl: string,
): string | null {
  const picPath = extractAllowedBangumiCoverPath(rawUrl);
  if (!picPath) return null;
  const base = apiBaseUrl.replace(/\/+$/, '');
  return `${base}/api/v1/img/r/${variant}/${picPath}`;
}

export function nextCoverStateOnError(current: CoverLoadState, hasFallbackUrl: boolean): CoverLoadState {
  if (current === 'primary') {
    return hasFallbackUrl ? 'queued_fallback' : 'placeholder';
  }
  return 'placeholder';
}

interface PendingPermit {
  cancelled: boolean;
  grant: () => void;
  cancelResolve: () => void;
}

/**
 * Strict sliding-window rate limiter protecting Go backend `IPRateLimiter(15, 30)`
 * when many cover images fail over to `/api/v1/img/` simultaneously.
 * Guarantees <= maxPerWindow permits in ANY rolling windowMs interval and cancels queued entries on unmount.
 */
export class CoverFallbackLimiter {
  private readonly maxPerWindow: number;
  private readonly windowMs: number;
  private readonly now: () => number;
  private grantedAt: number[] = [];
  private queue: PendingPermit[] = [];
  private timerId: ReturnType<typeof setTimeout> | null = null;

  constructor(options?: { maxPerWindow?: number; windowMs?: number; now?: () => number }) {
    this.maxPerWindow = options?.maxPerWindow ?? 8;
    this.windowMs = options?.windowMs ?? 1000;
    this.now = options?.now ?? (() => Date.now());
  }

  acquire(signal?: AbortSignal): { promise: Promise<boolean>; cancel: () => void } {
    if (signal?.aborted) {
      return { promise: Promise.resolve(false), cancel: () => {} };
    }

    let entry!: PendingPermit;
    let onAbort: (() => void) | null = null;

    const cleanupSignal = () => {
      if (signal && onAbort) {
        signal.removeEventListener('abort', onAbort);
        onAbort = null;
      }
    };

    const promise = new Promise<boolean>((resolve) => {
      entry = {
        cancelled: false,
        grant: () => {
          cleanupSignal();
          resolve(true);
        },
        cancelResolve: () => {
          cleanupSignal();
          resolve(false);
        },
      };
    });

    const cancel = () => {
      if (entry.cancelled) return;
      entry.cancelled = true;
      const idx = this.queue.indexOf(entry);
      if (idx >= 0) {
        this.queue.splice(idx, 1);
      }
      entry.cancelResolve();
      if (this.queue.length === 0 && this.timerId !== null) {
        clearTimeout(this.timerId);
        this.timerId = null;
      }
    };

    if (signal) {
      onAbort = cancel;
      signal.addEventListener('abort', onAbort, { once: true });
    }

    this.queue.push(entry);
    this.drain();

    return { promise, cancel };
  }

  pendingCount(): number {
    return this.queue.length;
  }

  reset(): void {
    if (this.timerId !== null) {
      clearTimeout(this.timerId);
      this.timerId = null;
    }
    const remaining = this.queue.splice(0, this.queue.length);
    for (const item of remaining) {
      item.cancelled = true;
      item.cancelResolve();
    }
    this.grantedAt = [];
  }

  private prune(currentNow: number): void {
    const cutoff = currentNow - this.windowMs;
    while (this.grantedAt.length > 0 && this.grantedAt[0] <= cutoff) {
      this.grantedAt.shift();
    }
  }

  private drain(): void {
    const currentNow = this.now();
    this.prune(currentNow);

    while (this.queue.length > 0 && this.grantedAt.length < this.maxPerWindow) {
      const next = this.queue.shift()!;
      if (next.cancelled) continue;
      this.grantedAt.push(currentNow);
      next.grant();
    }

    if (this.queue.length === 0) {
      if (this.timerId !== null) {
        clearTimeout(this.timerId);
        this.timerId = null;
      }
      return;
    }

    if (this.timerId === null && this.grantedAt.length > 0) {
      const waitMs = Math.max(1, this.grantedAt[0] + this.windowMs - currentNow);
      this.timerId = setTimeout(() => {
        this.timerId = null;
        this.drain();
      }, waitMs);
    }
  }
}

export const sharedCoverFallbackLimiter = new CoverFallbackLimiter({
  maxPerWindow: 8,
  windowMs: 1000,
});
