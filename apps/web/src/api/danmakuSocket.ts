import type { DanmakuItem, DanmakuWsOutboundFrame } from '@kirastream/shared-types';
import { deriveWsBaseUrl } from './webClient';

export type DanmakuSocketStatus = 'connecting' | 'connected' | 'disconnected';

export interface DanmakuSocketCallbacks {
  onDanmaku: (item: DanmakuItem) => void;
  onOnlineCount: (count: number) => void;
  onStatusChange: (status: DanmakuSocketStatus) => void;
}

export interface DanmakuSocketOptions {
  apiBaseUrl: string;
  episodeId: number;
  callbacks: DanmakuSocketCallbacks;
  WebSocketCtor?: typeof WebSocket;
}

/**
 * Managed per-episode Danmaku WebSocket connection with bounded reconnect
 * and strict episode-scoped cancellation so stale frames never pollute switched episodes.
 */
export class DanmakuSocket {
  private readonly url: string;
  private readonly callbacks: DanmakuSocketCallbacks;
  private readonly WebSocketCtor: typeof WebSocket;

  private ws: WebSocket | null = null;
  private closed = false;
  private reconnectAttempts = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(options: DanmakuSocketOptions) {
    const wsBase = deriveWsBaseUrl(options.apiBaseUrl);
    this.url = `${wsBase}/api/v1/ws/danmaku/${options.episodeId}`;
    this.callbacks = options.callbacks;
    this.WebSocketCtor = options.WebSocketCtor ?? WebSocket;
  }

  connect(): void {
    if (this.closed) return;
    this.clearReconnectTimer();
    this.callbacks.onStatusChange('connecting');

    let socket: WebSocket;
    try {
      socket = new this.WebSocketCtor(this.url);
    } catch {
      this.callbacks.onStatusChange('disconnected');
      this.scheduleReconnect();
      return;
    }

    this.ws = socket;

    socket.onopen = () => {
      if (this.closed || this.ws !== socket) return;
      this.reconnectAttempts = 0;
      this.callbacks.onStatusChange('connected');
    };

    socket.onmessage = (event: MessageEvent) => {
      if (this.closed || this.ws !== socket) return;
      if (typeof event.data !== 'string') return;
      let frame: DanmakuWsOutboundFrame;
      try {
        frame = JSON.parse(event.data) as DanmakuWsOutboundFrame;
      } catch {
        return;
      }
      if (frame.type === 'danmaku' && frame.payload) {
        this.callbacks.onDanmaku(frame.payload);
      } else if (frame.type === 'room_stats' && typeof frame.onlineCount === 'number') {
        this.callbacks.onOnlineCount(frame.onlineCount);
      }
    };

    socket.onerror = () => {
      // onclose handles reconnect transitions uniformly
    };

    socket.onclose = () => {
      if (this.ws === socket) {
        this.ws = null;
      }
      if (this.closed) return;
      this.callbacks.onStatusChange('disconnected');
      this.scheduleReconnect();
    };
  }

  close(): void {
    this.closed = true;
    this.clearReconnectTimer();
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

  private clearReconnectTimer(): void {
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private scheduleReconnect(): void {
    if (this.closed || this.reconnectAttempts >= 6) return;
    const delayMs = Math.min(15_000, 1_000 * 2 ** this.reconnectAttempts);
    this.reconnectAttempts += 1;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, delayMs);
  }
}
