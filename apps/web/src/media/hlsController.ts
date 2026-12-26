import type Hls from 'hls.js';
import type { ErrorData } from 'hls.js';
import {
  classifyHlsError,
  isHlsUrl,
  selectPlaybackEngine,
  type NormalizedPlaybackError,
} from '../domain/urlSafety';

export interface HlsLikeInstance {
  on(event: string, listener: (event: string, data: ErrorData) => void): void;
  off?(event: string, listener: (event: string, data: ErrorData) => void): void;
  loadSource(url: string): void;
  attachMedia(video: HTMLVideoElement): void;
  recoverMediaError(): void;
  stopLoad(): void;
  detachMedia(): void;
  destroy(): void;
}

export interface HlsLikeModule {
  default: {
    new (config?: Record<string, unknown>): HlsLikeInstance;
    isSupported(): boolean;
    Events: { ERROR: string };
    ErrorTypes: { NETWORK_ERROR: string; MEDIA_ERROR: string; OTHER_ERROR?: string };
  };
}

export type HlsModuleLoader = () => Promise<HlsLikeModule>;

export type HlsAttachOutcome = 'native' | 'hls.js' | 'unsupported' | 'cancelled' | 'error';

export interface HlsAttachCallbacks {
  onError: (err: NormalizedPlaybackError) => void;
}

export interface HlsControllerOptions {
  loadHls?: HlsModuleLoader;
}

function defaultLoadHls(): Promise<HlsLikeModule> {
  return import('hls.js') as unknown as Promise<HlsLikeModule>;
}

export function detectNativeHlsSupport(video: HTMLVideoElement): boolean {
  if (typeof video.canPlayType !== 'function') return false;
  return (
    video.canPlayType('application/vnd.apple.mpegurl') !== '' ||
    video.canPlayType('application/x-mpegurl') !== ''
  );
}

/**
 * Deterministic HLS playback controller:
 * - Zero top-level value imports of 'hls.js' (import type only -> pure on-demand chunk).
 * - Safari/iOS WebKit native HLS ALWAYS takes precedence over MSE/hls.js (zero hls.js download).
 * - Monotonic generation guard cancels stale async `import('hls.js')` resolves on source switch/unmount.
 * - Ignores non-fatal (fatal: false) transient events; recovers fatal MEDIA_ERROR at most once;
 *   immediately tears down on fatal NETWORK_ERROR and all other fatal error types.
 * - Keeps default anonymous fetch/XHR (withCredentials: false) for public CORS CDNs.
 */
export class HlsPlaybackController {
  private readonly loadHls: HlsModuleLoader;
  private generation = 0;
  private activeHls: HlsLikeInstance | null = null;
  private activeErrorEvent: string | null = null;
  private activeErrorListener: ((event: string, data: ErrorData) => void) | null = null;
  private activeDestroyedFlag: { destroyed: boolean } | null = null;

  constructor(options?: HlsControllerOptions) {
    this.loadHls = options?.loadHls ?? defaultLoadHls;
  }

  async attach(
    video: HTMLVideoElement,
    url: string,
    callbacks: HlsAttachCallbacks,
  ): Promise<HlsAttachOutcome> {
    this.teardown();
    const myGen = ++this.generation;

    if (!isHlsUrl(url)) {
      video.src = url;
      return 'native';
    }

    const nativeSupported = detectNativeHlsSupport(video);
    // Safari / iOS WebKit native-first path: never even import hls.js when native HLS is available
    if (nativeSupported) {
      video.src = url;
      return 'native';
    }

    let mod: HlsLikeModule;
    try {
      mod = await this.loadHls();
    } catch {
      if (myGen !== this.generation) {
        return 'cancelled';
      }
      callbacks.onError(classifyHlsError('importError'));
      return 'error';
    }

    if (myGen !== this.generation) {
      return 'cancelled';
    }

    const HlsCtor = mod.default;
    const engine = selectPlaybackEngine(url, {
      nativeHlsSupported: false,
      hlsJsSupported: typeof HlsCtor?.isSupported === 'function' && HlsCtor.isSupported(),
    });

    if (engine === 'unsupported') {
      callbacks.onError(classifyHlsError('unsupported'));
      return 'unsupported';
    }

    const instance = new HlsCtor({
      enableWorker: true,
      lowLatencyMode: false,
      maxBufferLength: 30,
      xhrSetup: (xhr: XMLHttpRequest) => {
        xhr.withCredentials = false;
      },
    } satisfies Partial<Hls['config']>);

    const destroyedBox = { destroyed: false };
    let mediaRecoveryAttempts = 0;

    const onError = (_event: string, data: ErrorData) => {
      if (destroyedBox.destroyed || myGen !== this.generation) {
        return;
      }
      if (!data?.fatal) {
        return;
      }
      if (data.type === HlsCtor.ErrorTypes.MEDIA_ERROR) {
        if (mediaRecoveryAttempts < 1) {
          mediaRecoveryAttempts += 1;
          instance.recoverMediaError();
          return;
        }
        this.teardown();
        callbacks.onError(classifyHlsError('mediaError'));
        return;
      }
      if (data.type === HlsCtor.ErrorTypes.NETWORK_ERROR) {
        this.teardown();
        callbacks.onError(classifyHlsError('networkError'));
        return;
      }
      // Fallback for MUX_ERROR / KEY_SYSTEM_ERROR / OTHER_ERROR / unknown fatal errors
      this.teardown();
      callbacks.onError(classifyHlsError('otherError'));
    };

    this.activeHls = instance;
    this.activeErrorEvent = HlsCtor.Events.ERROR;
    this.activeErrorListener = onError;
    this.activeDestroyedFlag = destroyedBox;

    instance.on(HlsCtor.Events.ERROR, onError);
    instance.loadSource(url);
    instance.attachMedia(video);

    return 'hls.js';
  }

  teardown(): void {
    this.generation += 1;
    if (this.activeDestroyedFlag) {
      this.activeDestroyedFlag.destroyed = true;
      this.activeDestroyedFlag = null;
    }
    const instance = this.activeHls;
    const eventName = this.activeErrorEvent;
    const listener = this.activeErrorListener;
    this.activeHls = null;
    this.activeErrorEvent = null;
    this.activeErrorListener = null;

    if (instance) {
      if (eventName && listener && typeof instance.off === 'function') {
        try {
          instance.off(eventName, listener);
        } catch {
          // Ignore listener removal errors during shutdown
        }
      }
      try {
        instance.stopLoad();
      } catch {
        // Best-effort teardown
      }
      try {
        instance.detachMedia();
      } catch {
        // Best-effort teardown
      }
      try {
        instance.destroy();
      } catch {
        // Best-effort teardown
      }
    }
  }
}
