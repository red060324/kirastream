import type {
  SyncControlAction,
  WatchPartyInboundFrame,
  WatchPartyOutboundFrame,
} from '@kirastream/shared-types';
import { safeSessionStorage, type SafeStorage } from '../domain/safeStorage';
import { ApiError, deriveWsBaseUrl, type WebApiClient } from './webClient';

const CLIENT_ID_SESSION_KEY = 'kirastream:web:watch-party:clientId';

export type WatchPartySocketStatus = 'connecting' | 'connected' | 'reconnecting' | 'expired' | 'closed';

export interface WatchPartySocketCallbacks {
  onFrame: (frame: WatchPartyOutboundFrame) => void;
  onStatusChange: (status: WatchPartySocketStatus) => void;
}

export interface WatchPartySocketOptions {
  apiBaseUrl: string;
  apiClient: Pick<WebApiClient, 'getWatchPartyRoom' | 'leaveWatchPartyRoom'>;
  roomCode: string;
  nickname: string;
  callbacks: WatchPartySocketCallbacks;
  sessionStorageImpl?: SafeStorage;
  WebSocketCtor?: typeof WebSocket;
  leaveCloseTimeoutMs?: number;
}

/**
 * Per-tab stable clientId stored in sessionStorage (survives F5 refresh & backgrounding,
 * isolated across multiple tabs in the same browser so tabs never silently kick each other).
 */
export function getOrCreateWatchPartyClientId(storage: SafeStorage = safeSessionStorage): string {
  const existing = storage.getItem(CLIENT_ID_SESSION_KEY);
  if (existing && existing.length >= 8) {
    return existing;
  }
  const bytes = new Uint8Array(12);
  if (typeof globalThis.crypto?.getRandomValues === 'function') {
    globalThis.crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < bytes.length; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  const id = `wp_${Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')}`;
  storage.setItem(CLIENT_ID_SESSION_KEY, id);
  return id;
}

/**
 * Managed WatchParty WebSocket client:
 * - Never sends "leave" on beforeunload/pagehide/unmount (preserves Go 5-minute empty-room grace window).
 * - On abnormal close (standard browser CloseEvent 1006), probes HTTP GET /rooms/{code} BEFORE reconnecting;
 *   halts immediately with 'expired' when HTTP 404 is returned.
 * - Explicit leaveRoom(): sends flat {"type":"leave"} when WS OPEN and awaits server close (300ms fallback),
 *   or calls POST /rooms/{code}/leave when disconnected.
 * - Reconnects cleanly on document visibilitychange (hidden -> visible) and window online events.
 */
export class WatchPartySocket {
  readonly roomCode: string;
  readonly clientId: string;

  private readonly apiBaseUrl: string;
  private readonly apiClient: Pick<WebApiClient, 'getWatchPartyRoom' | 'leaveWatchPartyRoom'>;
  private readonly nickname: string;
  private readonly callbacks: WatchPartySocketCallbacks;
  private readonly WebSocketCtor: typeof WebSocket;
  private readonly leaveCloseTimeoutMs: number;

  private ws: WebSocket | null = null;
  private disposed = false;
  private expired = false;
  private leaving = false;
  private probing = false;
  private reconnectAttempts = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private probeAbort: AbortController | null = null;
  private boundVisibilityHandler: (() => void) | null = null;
  private boundOnlineHandler: (() => void) | null = null;

  constructor(options: WatchPartySocketOptions) {
    this.roomCode = options.roomCode.trim().toUpperCase();
    this.apiBaseUrl = options.apiBaseUrl;
    this.apiClient = options.apiClient;
    this.nickname = options.nickname.trim() || '游客';
    this.callbacks = options.callbacks;
    this.WebSocketCtor = options.WebSocketCtor ?? WebSocket;
    this.leaveCloseTimeoutMs = options.leaveCloseTimeoutMs ?? 300;
    this.clientId = getOrCreateWatchPartyClientId(options.sessionStorageImpl ?? safeSessionStorage);
  }

  connect(): void {
    if (this.disposed || this.expired || this.leaving) return;
    this.attachLifecycleListeners();
    this.openSocket();
  }

  sendChat(content: string): boolean {
    const trimmed = content.trim();
    if (!trimmed) return false;
    return this.sendFrame({ type: 'chat', content: trimmed });
  }

  sendSync(action: SyncControlAction, positionMs: number): boolean {
    return this.sendFrame({
      type: 'sync',
      action,
      positionMs: Math.max(0, Math.round(positionMs)),
    });
  }

  /**
   * Explicit user click on "Leave Room".
   * WS OPEN: sends flat {"type":"leave"} and waits for server close (with 300ms timeout fallback).
   * WS not OPEN: calls POST /api/v1/watch-party/rooms/{code}/leave.
   */
  async leaveRoom(): Promise<void> {
    if (this.leaving) return;
    this.leaving = true;
    this.disposed = true;
    this.clearTimersAndListeners();

    const socket = this.ws;
    const isOpen = socket !== null && socket.readyState === this.WebSocketCtor.OPEN;

    if (isOpen && socket) {
      await new Promise<void>((resolve) => {
        let settled = false;
        const finish = () => {
          if (settled) return;
          settled = true;
          clearTimeout(timeoutId);
          socket.onopen = null;
          socket.onmessage = null;
          socket.onerror = null;
          socket.onclose = null;
          this.ws = null;
          resolve();
        };
        const timeoutId = setTimeout(() => {
          try {
            socket.close();
          } catch {
            // Ignore close errors
          }
          finish();
        }, this.leaveCloseTimeoutMs);

        socket.onclose = finish;
        try {
          const frame: WatchPartyInboundFrame = { type: 'leave' };
          socket.send(JSON.stringify(frame));
        } catch {
          try {
            socket.close();
          } catch {
            // Ignore close errors
          }
          finish();
        }
      });
    } else {
      this.closeLocalSocketOnly();
      try {
        await this.apiClient.leaveWatchPartyRoom(this.roomCode);
      } catch {
        // Best-effort offline cleanup
      }
    }

    this.callbacks.onStatusChange('closed');
  }

  /**
   * Local-only teardown on route unmount / refresh.
   * NEVER sends "leave" or POST /leave so Go's 5-minute empty-room grace window stays intact.
   */
  disposeWithoutLeaving(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.clearTimersAndListeners();
    this.closeLocalSocketOnly();
  }

  private buildWsUrl(): string {
    const wsBase = deriveWsBaseUrl(this.apiBaseUrl);
    const qs = new URLSearchParams({
      room: this.roomCode,
      user: this.nickname,
      clientId: this.clientId,
    });
    return `${wsBase}/api/v1/watch-party/ws?${qs.toString()}`;
  }

  private sendFrame(frame: WatchPartyInboundFrame): boolean {
    if (!this.ws || this.ws.readyState !== this.WebSocketCtor.OPEN) {
      return false;
    }
    try {
      this.ws.send(JSON.stringify(frame));
      return true;
    } catch {
      return false;
    }
  }

  private openSocket(): void {
    if (this.disposed || this.expired || this.leaving) return;
    this.clearReconnectTimer();
    this.callbacks.onStatusChange(this.reconnectAttempts > 0 ? 'reconnecting' : 'connecting');

    let socket: WebSocket;
    try {
      socket = new this.WebSocketCtor(this.buildWsUrl());
    } catch {
      this.scheduleProbeReconnect();
      return;
    }

    this.ws = socket;

    socket.onopen = () => {
      if (this.disposed || this.ws !== socket) return;
      this.reconnectAttempts = 0;
      this.callbacks.onStatusChange('connected');
    };

    socket.onmessage = (event: MessageEvent) => {
      if (this.disposed || this.ws !== socket) return;
      if (typeof event.data !== 'string') return;
      let frame: WatchPartyOutboundFrame;
      try {
        frame = JSON.parse(event.data) as WatchPartyOutboundFrame;
      } catch {
        return;
      }
      this.callbacks.onFrame(frame);
    };

    socket.onerror = () => {
      // onclose drives probe + reconnect uniformly
    };

    socket.onclose = () => {
      if (this.ws === socket) {
        this.ws = null;
      }
      if (this.disposed || this.expired || this.leaving) return;
      this.scheduleProbeReconnect();
    };
  }

  private scheduleProbeReconnect(immediate = false): void {
    if (this.disposed || this.expired || this.leaving || this.probing) return;
    this.clearReconnectTimer();
    this.callbacks.onStatusChange('reconnecting');

    const delayMs = immediate ? 0 : Math.min(15_000, 1_000 * 2 ** this.reconnectAttempts);
    this.reconnectAttempts += 1;

    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      void this.probeAndReconnect();
    }, delayMs);
  }

  private async probeAndReconnect(): Promise<void> {
    if (this.disposed || this.expired || this.leaving || this.probing) return;
    this.probing = true;
    const ac = new AbortController();
    this.probeAbort = ac;

    try {
      await this.apiClient.getWatchPartyRoom(this.roomCode, ac.signal);
      this.probing = false;
      this.probeAbort = null;
      if (this.disposed || this.expired || this.leaving) return;
      this.openSocket();
    } catch (err) {
      this.probing = false;
      this.probeAbort = null;
      if (this.disposed || this.leaving) return;
      if (err instanceof ApiError && err.status === 404) {
        this.expired = true;
        this.clearTimersAndListeners();
        this.callbacks.onStatusChange('expired');
        return;
      }
      if (this.reconnectAttempts < 6) {
        this.scheduleProbeReconnect();
      }
    }
  }

  private attachLifecycleListeners(): void {
    if (typeof document !== 'undefined' && !this.boundVisibilityHandler) {
      this.boundVisibilityHandler = () => {
        if (this.disposed || this.expired || this.leaving) return;
        if (document.visibilityState === 'visible') {
          const isOpen = this.ws !== null && this.ws.readyState === this.WebSocketCtor.OPEN;
          if (!isOpen && !this.probing) {
            this.reconnectAttempts = 0;
            this.scheduleProbeReconnect(true);
          }
        }
      };
      document.addEventListener('visibilitychange', this.boundVisibilityHandler);
    }

    if (typeof window !== 'undefined' && !this.boundOnlineHandler) {
      this.boundOnlineHandler = () => {
        if (this.disposed || this.expired || this.leaving) return;
        const isOpen = this.ws !== null && this.ws.readyState === this.WebSocketCtor.OPEN;
        if (!isOpen && !this.probing) {
          this.reconnectAttempts = 0;
          this.scheduleProbeReconnect(true);
        }
      };
      window.addEventListener('online', this.boundOnlineHandler);
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private clearTimersAndListeners(): void {
    this.clearReconnectTimer();
    if (this.probeAbort) {
      this.probeAbort.abort();
      this.probeAbort = null;
    }
    if (typeof document !== 'undefined' && this.boundVisibilityHandler) {
      document.removeEventListener('visibilitychange', this.boundVisibilityHandler);
      this.boundVisibilityHandler = null;
    }
    if (typeof window !== 'undefined' && this.boundOnlineHandler) {
      window.removeEventListener('online', this.boundOnlineHandler);
      this.boundOnlineHandler = null;
    }
  }

  private closeLocalSocketOnly(): void {
    const socket = this.ws;
    this.ws = null;
    if (socket) {
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      socket.onclose = null;
      try {
        socket.close();
      } catch {
        // Ignore close errors
      }
    }
  }
}
