export interface SafeStorage {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
  isMemoryFallback(): boolean;
}

/**
 * Wraps browser localStorage / sessionStorage with transparent in-memory Map fallback
 * whenever restricted environments (Safari private mode, iframe sandbox, QuotaExceededError) throw.
 */
export function createSafeStorage(
  kind: 'local' | 'session',
  getCustomBackend?: () => Storage,
): SafeStorage {
  const memory = new Map<string, string>();
  let fallback = false;

  const getBackend = (): Storage | null => {
    if (fallback) return null;
    try {
      if (getCustomBackend) {
        return getCustomBackend();
      }
      if (typeof window === 'undefined') {
        fallback = true;
        return null;
      }
      return kind === 'local' ? window.localStorage : window.sessionStorage;
    } catch {
      fallback = true;
      return null;
    }
  };

  return {
    getItem(key: string): string | null {
      const backend = getBackend();
      if (!backend) return memory.get(key) ?? null;
      try {
        return backend.getItem(key);
      } catch {
        fallback = true;
        return memory.get(key) ?? null;
      }
    },

    setItem(key: string, value: string): void {
      memory.set(key, value);
      const backend = getBackend();
      if (!backend) return;
      try {
        backend.setItem(key, value);
      } catch {
        fallback = true;
      }
    },

    removeItem(key: string): void {
      memory.delete(key);
      const backend = getBackend();
      if (!backend) return;
      try {
        backend.removeItem(key);
      } catch {
        fallback = true;
      }
    },

    isMemoryFallback(): boolean {
      return fallback;
    },
  };
}

export const safeLocalStorage = createSafeStorage('local');
export const safeSessionStorage = createSafeStorage('session');
