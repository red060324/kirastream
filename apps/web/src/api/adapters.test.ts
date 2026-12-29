import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ErrorData } from 'hls.js';
import { ApiError, WebApiClient } from './webClient';
import { DanmakuSocket } from './danmakuSocket';
import { getOrCreateWatchPartyClientId, WatchPartySocket } from './watchPartySocket';
import { HlsPlaybackController, type HlsLikeInstance, type HlsLikeModule } from '../media/hlsController';
import { createSafeStorage } from '../domain/safeStorage';

class MockWebSocket {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSING = 2;
  static readonly CLOSED = 3;
  static instances: MockWebSocket[] = [];

  readonly CONNECTING = 0;
  readonly OPEN = 1;
  readonly CLOSING = 2;
  readonly CLOSED = 3;

  readonly url: string;
  readyState = MockWebSocket.CONNECTING;
  sent: string[] = [];
  closed = false;

  onopen: ((ev: Event) => void) | null = null;
  onmessage: ((ev: MessageEvent) => void) | null = null;
  onerror: ((ev: Event) => void) | null = null;
  onclose: ((ev: CloseEvent) => void) | null = null;

  constructor(url: string) {
    this.url = url;
    MockWebSocket.instances.push(this);
  }

  send(data: string): void {
    this.sent.push(data);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.readyState = MockWebSocket.CLOSED;
    this.onclose?.(new CloseEvent('close', { code: 1000 }));
  }

  emitOpen(): void {
    this.readyState = MockWebSocket.OPEN;
    this.onopen?.(new Event('open'));
  }

  emitMessage(payload: unknown): void {
    this.onmessage?.(new MessageEvent('message', { data: JSON.stringify(payload) }));
  }

  emitAbnormalClose1006(): void {
    this.readyState = MockWebSocket.CLOSED;
    this.onclose?.(new CloseEvent('close', { code: 1006 }));
  }
}

function createMockHlsFactory(supported = true) {
  const created: Array<{
    instance: HlsLikeInstance;
    listeners: Map<string, (event: string, data: ErrorData) => void>;
    stopLoad: ReturnType<typeof vi.fn>;
    detachMedia: ReturnType<typeof vi.fn>;
    destroy: ReturnType<typeof vi.fn>;
    recoverMediaError: ReturnType<typeof vi.fn>;
    loadSource: ReturnType<typeof vi.fn>;
    attachMedia: ReturnType<typeof vi.fn>;
    off: ReturnType<typeof vi.fn>;
  }> = [];

  class FakeHls implements HlsLikeInstance {
    static isSupported = vi.fn(() => supported);
    static Events = { ERROR: 'hlsError' };
    static ErrorTypes = {
      NETWORK_ERROR: 'networkError',
      MEDIA_ERROR: 'mediaError',
      OTHER_ERROR: 'otherError',
    };

    private listeners = new Map<string, (event: string, data: ErrorData) => void>();
    stopLoad = vi.fn();
    detachMedia = vi.fn();
    destroy = vi.fn();
    recoverMediaError = vi.fn();
    loadSource = vi.fn();
    attachMedia = vi.fn();
    off = vi.fn((event: string) => {
      this.listeners.delete(event);
    });

    constructor(_config?: Record<string, unknown>) {
      created.push({
        instance: this,
        listeners: this.listeners,
        stopLoad: this.stopLoad,
        detachMedia: this.detachMedia,
        destroy: this.destroy,
        recoverMediaError: this.recoverMediaError,
        loadSource: this.loadSource,
        attachMedia: this.attachMedia,
        off: this.off,
      });
    }

    on(event: string, listener: (event: string, data: ErrorData) => void): void {
      this.listeners.set(event, listener);
    }
  }

  const mod: HlsLikeModule = { default: FakeHls };
  return { mod, FakeHls, created };
}

afterEach(() => {
  MockWebSocket.instances = [];
  vi.useRealTimers();
});

describe('V-10.b / V-11.a / V-11.b / V-12.a: HlsPlaybackController Safari-first, error matrix, cancel race & teardown', () => {
  it('uses native HLS on Safari dual-true capability without ever importing hls.js', async () => {
    const video = document.createElement('video');
    vi.spyOn(video, 'canPlayType').mockReturnValue('maybe');
    const loadHls = vi.fn();
    const controller = new HlsPlaybackController({ loadHls });

    const outcome = await controller.attach(
      video,
      'https://cdn.example/live/ep1.m3u8?token=1',
      { onError: vi.fn() },
    );

    expect(outcome).toBe('native');
    expect(loadHls).not.toHaveBeenCalled();
    expect(video.src).toContain('ep1.m3u8?token=1');
  });

  it('ignores non-fatal errors, destroys immediately on fatal NETWORK_ERROR & OTHER_ERROR, recovers fatal MEDIA_ERROR at most once, and handles import reject & unsupported browsers', async () => {
    const video = document.createElement('video');
    vi.spyOn(video, 'canPlayType').mockReturnValue('');
    const { mod, created } = createMockHlsFactory(true);
    const onError = vi.fn();
    const controller = new HlsPlaybackController({ loadHls: async () => mod });

    const outcome = await controller.attach(
      video,
      'https://cdn.example/live/ep1.m3u8?token=1',
      { onError },
    );
    expect(outcome).toBe('hls.js');
    expect(created).toHaveLength(1);
    const first = created[0];
    expect(first.loadSource).toHaveBeenCalledWith('https://cdn.example/live/ep1.m3u8?token=1');
    expect(first.attachMedia).toHaveBeenCalledWith(video);

    const emitErr = first.listeners.get('hlsError')!;
    // Non-fatal NETWORK_ERROR & MEDIA_ERROR MUST NOT destroy or recover
    emitErr('hlsError', { fatal: false, type: 'networkError' } as ErrorData);
    emitErr('hlsError', { fatal: false, type: 'mediaError' } as ErrorData);
    expect(first.destroy).not.toHaveBeenCalled();
    expect(first.recoverMediaError).not.toHaveBeenCalled();
    expect(onError).not.toHaveBeenCalled();

    // Fatal MEDIA_ERROR #1 -> recoverMediaError() once, no destroy
    emitErr('hlsError', { fatal: true, type: 'mediaError' } as ErrorData);
    expect(first.recoverMediaError).toHaveBeenCalledTimes(1);
    expect(first.destroy).not.toHaveBeenCalled();

    // Fatal MEDIA_ERROR #2 -> teardown + decode error
    emitErr('hlsError', { fatal: true, type: 'mediaError' } as ErrorData);
    expect(first.stopLoad).toHaveBeenCalledTimes(1);
    expect(first.detachMedia).toHaveBeenCalledTimes(1);
    expect(first.destroy).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenLastCalledWith(expect.objectContaining({ kind: 'hls_decode' }));

    // Fatal NETWORK_ERROR -> immediate teardown + CORS/network error
    onError.mockClear();
    await controller.attach(video, 'https://cdn.example/live/ep2.m3u8', { onError });
    const second = created[1];
    second.listeners.get('hlsError')!('hlsError', { fatal: true, type: 'networkError' } as ErrorData);
    expect(second.destroy).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenLastCalledWith(expect.objectContaining({ kind: 'hls_cors_network' }));

    // Fatal OTHER_ERROR -> immediate teardown + readable fallback error
    onError.mockClear();
    await controller.attach(video, 'https://cdn.example/live/ep3.m3u8', { onError });
    const third = created[2];
    third.listeners.get('hlsError')!('hlsError', { fatal: true, type: 'otherError' } as ErrorData);
    expect(third.destroy).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenLastCalledWith(expect.objectContaining({ kind: 'unknown' }));

    // Dynamic import('hls.js') reject -> zero unhandled rejection, readable importError
    onError.mockClear();
    const failController = new HlsPlaybackController({
      loadHls: async () => {
        throw new Error('ChunkLoadError');
      },
    });
    const failOutcome = await failController.attach(video, 'https://cdn.example/a.m3u8', { onError });
    expect(failOutcome).toBe('error');
    expect(onError).toHaveBeenCalledWith(expect.objectContaining({ kind: 'hls_import' }));

    // Neither native HLS nor MSE supported -> unsupported error
    onError.mockClear();
    const { mod: unsupportedMod } = createMockHlsFactory(false);
    const unsupController = new HlsPlaybackController({ loadHls: async () => unsupportedMod });
    const unsupOutcome = await unsupController.attach(video, 'https://cdn.example/a.m3u8', { onError });
    expect(unsupOutcome).toBe('unsupported');
    expect(onError).toHaveBeenCalledWith(expect.objectContaining({ kind: 'hls_unsupported' }));
  });

  it('cancels suspended import("hls.js") when switching to MP4 before resolve (zero stale mount)', async () => {
    const video = document.createElement('video');
    vi.spyOn(video, 'canPlayType').mockReturnValue('');
    const { mod, created } = createMockHlsFactory(true);

    let resolveImport!: (m: HlsLikeModule) => void;
    const pendingImport = new Promise<HlsLikeModule>((r) => {
      resolveImport = r;
    });

    const controller = new HlsPlaybackController({ loadHls: () => pendingImport });
    const hlsAttachPromise = controller.attach(video, 'https://cdn.example/slow.m3u8', {
      onError: vi.fn(),
    });

    // User switches to MP4 while import('hls.js') is still pending
    const mp4Outcome = await controller.attach(video, 'https://cdn.example/fast.mp4', {
      onError: vi.fn(),
    });
    expect(mp4Outcome).toBe('native');

    // Now resolve the stale import
    resolveImport(mod);
    const staleOutcome = await hlsAttachPromise;
    expect(staleOutcome).toBe('cancelled');
    expect(created).toHaveLength(0);
    expect(video.src).toContain('fast.mp4');
  });
});

describe('V-14.b / V-15.a: WatchPartySocket 1006->HTTP 404 probe, sessionStorage isolation, grace-safe dispose & explicit leave', () => {
  it.each(['online', 'offline'])('retires an in-flight %s leave on route disposal without a late callback', async (mode) => {
    const onStatusChange = vi.fn();
    const leaveWatchPartyRoom = vi.fn().mockResolvedValue({ roomCode: 'LIVE04', destroyed: true });
    const socket = new WatchPartySocket({
      apiBaseUrl: 'https://api.example.com',
      apiClient: { getWatchPartyRoom: vi.fn(), leaveWatchPartyRoom },
      roomCode: 'LIVE04',
      nickname: 'Eve',
      callbacks: { onFrame: vi.fn(), onStatusChange },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
    });
    socket.connect();
    const ws = MockWebSocket.instances[0];
    ws.emitOpen();
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    if (mode === 'offline') ws.emitAbnormalClose1006();
    const pending = socket.leaveRoom();
    socket.disposeWithoutLeaving();
    expect(vi.getTimerCount()).toBe(0);
    expect(ws.readyState).toBe(MockWebSocket.CLOSED);
    await vi.advanceTimersByTimeAsync(30_000);
    await pending;

    expect(ws.sent).toEqual(mode === 'online' ? [JSON.stringify({ type: 'leave' })] : []);
    expect(leaveWatchPartyRoom).toHaveBeenCalledTimes(mode === 'online' ? 0 : 1);
    expect(onStatusChange).not.toHaveBeenCalledWith('closed');
    expect(MockWebSocket.instances).toHaveLength(1);
  });

  it('isolates clientId per sessionStorage tab, stops reconnecting after WS 1006 + HTTP 404 probe, and handles explicit leave online/offline', async () => {
    vi.useFakeTimers();

    // Dual-tab sessionStorage isolation: each tab owns an isolated sessionStorage instance
    const makeTabStorage = () => {
      const store = new Map<string, string>();
      return createSafeStorage('session', () => ({
        getItem: (k: string) => store.get(k) ?? null,
        setItem: (k: string, v: string) => {
          store.set(k, v);
        },
        removeItem: (k: string) => {
          store.delete(k);
        },
      }) as unknown as Storage);
    };
    const tabA = makeTabStorage();
    const tabB = makeTabStorage();
    const idA = getOrCreateWatchPartyClientId(tabA);
    const idB = getOrCreateWatchPartyClientId(tabB);
    expect(idA).not.toBe(idB);
    expect(getOrCreateWatchPartyClientId(tabA)).toBe(idA);

    // 1. Standard browser CloseEvent 1006 -> HTTP GET /rooms/EXPIRE returns 404 -> halt reconnect for 60s
    const getRoom = vi.fn().mockRejectedValue(new ApiError(404, 'NOT_FOUND', 'expired'));
    const leaveRoomHttp = vi.fn().mockResolvedValue({ roomCode: 'EXPIRE', destroyed: true });
    const statuses: string[] = [];

    const sock1 = new WatchPartySocket({
      apiBaseUrl: 'https://api.example.com',
      apiClient: { getWatchPartyRoom: getRoom, leaveWatchPartyRoom: leaveRoomHttp },
      roomCode: 'EXPIRE',
      nickname: 'Alice',
      callbacks: { onFrame: vi.fn(), onStatusChange: (s) => statuses.push(s) },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
    });
    sock1.connect();
    expect(MockWebSocket.instances).toHaveLength(1);
    MockWebSocket.instances[0].emitOpen();
    MockWebSocket.instances[0].emitAbnormalClose1006();

    await vi.advanceTimersByTimeAsync(60_000);
    expect(getRoom).toHaveBeenCalledTimes(1);
    expect(MockWebSocket.instances).toHaveLength(1); // ZERO new WS reconnects after 404!
    expect(statuses).toContain('expired');

    // 2. Route unmount disposeWithoutLeaving sends ZERO "leave" and ZERO POST /leave, no reconnects in 30s
    MockWebSocket.instances = [];
    const getRoomOk = vi.fn().mockResolvedValue({ roomCode: 'LIVE01', members: [] });
    const leaveHttp2 = vi.fn().mockResolvedValue({ roomCode: 'LIVE01', destroyed: false });
    const sock2 = new WatchPartySocket({
      apiBaseUrl: 'https://api.example.com',
      apiClient: { getWatchPartyRoom: getRoomOk, leaveWatchPartyRoom: leaveHttp2 },
      roomCode: 'LIVE01',
      nickname: 'Bob',
      callbacks: { onFrame: vi.fn(), onStatusChange: vi.fn() },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
    });
    sock2.connect();
    const ws2 = MockWebSocket.instances[0];
    ws2.emitOpen();
    sock2.disposeWithoutLeaving();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(ws2.sent).toEqual([]);
    expect(leaveHttp2).not.toHaveBeenCalled();
    expect(MockWebSocket.instances).toHaveLength(1);

    // 3. Explicit leaveRoom while OPEN sends {"type":"leave"} and falls back after 300ms timeout
    MockWebSocket.instances = [];
    const sock3 = new WatchPartySocket({
      apiBaseUrl: 'https://api.example.com',
      apiClient: { getWatchPartyRoom: getRoomOk, leaveWatchPartyRoom: leaveHttp2 },
      roomCode: 'LIVE02',
      nickname: 'Carol',
      callbacks: { onFrame: vi.fn(), onStatusChange: vi.fn() },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
      leaveCloseTimeoutMs: 300,
    });
    sock3.connect();
    const ws3 = MockWebSocket.instances[0];
    ws3.emitOpen();
    const leavePromise = sock3.leaveRoom();
    expect(ws3.sent).toEqual([JSON.stringify({ type: 'leave' })]);
    await vi.advanceTimersByTimeAsync(299);
    expect(ws3.closed).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await leavePromise;
    expect(ws3.closed).toBe(true);
    expect(leaveHttp2).not.toHaveBeenCalled();

    // 4. Explicit leaveRoom while disconnected calls POST /leave
    MockWebSocket.instances = [];
    const leaveHttpOffline = vi.fn().mockResolvedValue({ roomCode: 'LIVE03', destroyed: true });
    const sock4 = new WatchPartySocket({
      apiBaseUrl: 'https://api.example.com',
      apiClient: { getWatchPartyRoom: getRoomOk, leaveWatchPartyRoom: leaveHttpOffline },
      roomCode: 'LIVE03',
      nickname: 'Dave',
      callbacks: { onFrame: vi.fn(), onStatusChange: vi.fn() },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
    });
    sock4.connect();
    MockWebSocket.instances[0].emitAbnormalClose1006();
    await sock4.leaveRoom();
    expect(leaveHttpOffline).toHaveBeenCalledWith('LIVE03');
  });

  it('normalizes Go null slices and protects DanmakuSocket against post-close frames', async () => {
    const client = new WebApiClient({
      baseUrl: 'https://api.example.com',
      fetchImpl: vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({ sort: 'heat', tag: '', items: null, limit: 20, offset: 0, hasMore: false }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    });
    const popular = await client.getPopular({ sort: 'heat' });
    expect(popular.items).toEqual([]);

    const onDanmaku = vi.fn();
    const onOnlineCount = vi.fn();
    const dmSock = new DanmakuSocket({
      apiBaseUrl: 'https://api.example.com',
      episodeId: 40060201,
      callbacks: { onDanmaku, onOnlineCount, onStatusChange: vi.fn() },
      WebSocketCtor: MockWebSocket as unknown as typeof WebSocket,
    });
    dmSock.connect();
    const ws = MockWebSocket.instances[0];
    ws.emitOpen();
    ws.emitMessage({ type: 'room_stats', onlineCount: 42 });
    expect(onOnlineCount).toHaveBeenCalledWith(42);
    dmSock.close();
    ws.emitMessage({ type: 'danmaku', payload: { id: 1, content: 'stale' } });
    expect(onDanmaku).not.toHaveBeenCalled();
  });
});
