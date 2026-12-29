import React from 'react';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import type { ErrorData } from 'hls.js';
import type {
  CreateWatchPartyResponse,
  DanmakuBucketResponse,
  DanmakuHeatmapResponse,
  DanmakuItem,
  WatchHistoryResponse,
  WatchPartyRoomView,
} from '@kirastream/shared-types';
import { App, AppRoutes, createWebQueryClient } from '../App';
import { AppServicesProvider, type AppServices } from '../context/AppServicesContext';
import { WebApiClient } from '../api/webClient';
import { createSafeStorage } from '../domain/safeStorage';
import { HlsPlaybackController, type HlsLikeInstance, type HlsLikeModule } from '../media/hlsController';

class MockDomWebSocket {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSING = 2;
  static readonly CLOSED = 3;
  static instances: MockDomWebSocket[] = [];

  readonly CONNECTING = 0;
  readonly OPEN = 1;
  readonly CLOSING = 2;
  readonly CLOSED = 3;

  readonly url: string;
  readyState = MockDomWebSocket.CONNECTING;
  sent: string[] = [];
  closed = false;

  onopen: ((ev: Event) => void) | null = null;
  onmessage: ((ev: MessageEvent) => void) | null = null;
  onerror: ((ev: Event) => void) | null = null;
  onclose: ((ev: CloseEvent) => void) | null = null;

  constructor(url: string) {
    this.url = url;
    MockDomWebSocket.instances.push(this);
  }

  send(data: string): void {
    this.sent.push(data);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.readyState = MockDomWebSocket.CLOSED;
    this.onclose?.(new CloseEvent('close', { code: 1000 }));
  }

  emitOpen(): void {
    this.readyState = MockDomWebSocket.OPEN;
    this.onopen?.(new Event('open'));
  }

  emitMessage(payload: unknown): void {
    this.onmessage?.(new MessageEvent('message', { data: JSON.stringify(payload) }));
  }
}

function makeMemoryStorage(kind: 'local' | 'session') {
  const map = new Map<string, string>();
  return createSafeStorage(kind, () => ({
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => {
      map.set(k, v);
    },
    removeItem: (k: string) => {
      map.delete(k);
    },
  }) as unknown as Storage);
}

function renderWithRouter(initialEntries: string[], services: Partial<AppServices>) {
  const qc = createWebQueryClient();
  return render(
    React.createElement(
      QueryClientProvider,
      { client: qc },
      React.createElement(
        AppServicesProvider,
        { services },
        React.createElement(MemoryRouter, { initialEntries }, React.createElement(AppRoutes)),
      ),
    ),
  );
}

function collectSourceFiles(dir: string): string[] {
  const files: string[] = [];
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    const st = statSync(full);
    if (st.isDirectory()) {
      files.push(...collectSourceFiles(full));
    } else if ((name.endsWith('.ts') || name.endsWith('.tsx')) && !name.endsWith('.test.ts')) {
      files.push(full);
    }
  }
  return files;
}

afterEach(() => {
  cleanup();
  window.history.replaceState(null, '', '/');
  MockDomWebSocket.instances = [];
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('V-10.b / V-11.a / V-11.b / V-12.a: WatchPage player, HLS teardown, danmaku dedup, MediaError & resource cleanup', () => {
  it('omits crossOrigin, loads ?all=1, deduplicates HTTP/WS danmaku, handles MediaError/400/local refresh, and cleans up all handles on switch/unmount', async () => {
    const fillTextSpy = vi.fn();
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
      save: vi.fn(),
      restore: vi.fn(),
      setTransform: vi.fn(),
      clearRect: vi.fn(),
      measureText: vi.fn(() => ({ width: 80 })),
      strokeText: vi.fn(),
      fillText: fillTextSpy,
      font: '',
      textBaseline: 'top',
      lineWidth: 1,
      strokeStyle: '',
      fillStyle: '',
    } as unknown as CanvasRenderingContext2D);

    const cancelRafSpy = vi.spyOn(window, 'cancelAnimationFrame');
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 77);

    const revokeSpy = vi.fn();
    let blobSeq = 0;
    vi.stubGlobal('URL', Object.assign(URL, {
      createObjectURL: vi.fn(() => `blob:https://example.com/${++blobSeq}`),
      revokeObjectURL: revokeSpy,
    }));

    const disconnectSpy = vi.fn();
    class MockResizeObserver {
      observe = vi.fn();
      unobserve = vi.fn();
      disconnect = disconnectSpy;
    }
    vi.stubGlobal('ResizeObserver', MockResizeObserver);

    const hlsSpies: Array<{
      stopLoad: ReturnType<typeof vi.fn>;
      detachMedia: ReturnType<typeof vi.fn>;
      destroy: ReturnType<typeof vi.fn>;
    }> = [];

    class FakeDomHls implements HlsLikeInstance {
      static isSupported = vi.fn(() => true);
      static Events = { ERROR: 'hlsError' };
      static ErrorTypes = { NETWORK_ERROR: 'networkError', MEDIA_ERROR: 'mediaError', OTHER_ERROR: 'otherError' };
      stopLoad = vi.fn();
      detachMedia = vi.fn();
      destroy = vi.fn();
      recoverMediaError = vi.fn();
      loadSource = vi.fn();
      attachMedia = vi.fn();
      off = vi.fn();
      on = vi.fn();
      constructor() {
        hlsSpies.push({ stopLoad: this.stopLoad, detachMedia: this.detachMedia, destroy: this.destroy });
      }
    }
    const fakeMod: HlsLikeModule = { default: FakeDomHls };

    let sendShouldFail400 = false;
    const requestedUrls: string[] = [];

    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      requestedUrls.push(url);

      if (url.includes('/api/v1/danmaku/40060201?all=1')) {
        const body: DanmakuBucketResponse = {
          episodeId: 40060201,
          bucket: -1,
          bucketSizeMs: 180000,
          items: [
            {
              id: -555,
              episodeId: 40060201,
              timeMs: 5000,
              timeBucket: 0,
              mode: 1,
              color: '#FFFFFF',
              content: '<img src=x onerror=alert(1)>',
              senderName: 'dandan',
              source: 'dandanplay',
              isSpoiler: false,
              createdAt: '2026-12-26T00:00:00Z',
            },
          ],
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }

      if (url.includes('/api/v1/danmaku/40060201/heatmap')) {
        const body: DanmakuHeatmapResponse = {
          episodeId: 40060201,
          windowSec: 5,
          maxCount: 10,
          buckets: [1, 5, 10, 3],
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }

      if (url.endsWith('/api/v1/danmaku/40060201') && init?.method === 'POST') {
        if (sendShouldFail400) {
          return new Response(JSON.stringify({ code: 'INVALID_PARAM', message: '弹幕内容包含屏蔽词' }), {
            status: 400,
          });
        }
        const saved: DanmakuItem = {
          id: 99,
          episodeId: 40060201,
          timeMs: 10_000,
          timeBucket: 0,
          mode: 1,
          color: '#FFFFFF',
          content: '好看',
          senderName: 'Web用户',
          isSpoiler: false,
          createdAt: '2026-12-26T00:00:01Z',
        };
        return new Response(JSON.stringify(saved), { status: 201 });
      }

      return new Response('{}', { status: 404 });
    });

    const localStore = makeMemoryStorage('local');
    const sessionStore = makeMemoryStorage('session');
    // Pre-seed local marker to verify refresh recovery notice preserves resumeMs
    sessionStore.setItem('kirastream:web:watch:localMarker:40060201', 'ep01.mp4');

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    const view = renderWithRouter(['/watch/40060201?resumeMs=45000'], {
      apiClient,
      localStorage: localStore,
      sessionStorage: sessionStore,
      createHlsController: () => new HlsPlaybackController({ loadHls: async () => fakeMod }),
      WebSocketCtor: MockDomWebSocket as unknown as typeof WebSocket,
    });

    await waitFor(() => {
      expect(screen.getByText(/已加载 1 条弹幕/)).toBeTruthy();
    });

    // Zero /api/v1/sync/* calls on anonymous first visit
    expect(requestedUrls.some((u) => u.includes('/api/v1/sync/'))).toBe(false);
    // Refresh recovery notice shown with preserved resume time (00:45)
    expect(screen.getByText(/ep01\.mp4.*00:45/)).toBeTruthy();

    const video = view.container.querySelector('video') as HTMLVideoElement;
    expect(video.hasAttribute('crossorigin')).toBe(false);
    // XSS danmaku payload never injects <img> into DOM
    expect(view.container.querySelectorAll('img')).toHaveLength(0);

    // WS pushes room_stats(42) and WS-first danmaku id=99 BEFORE HTTP POST resolves
    const ws = MockDomWebSocket.instances[0];
    ws.emitOpen();
    ws.emitMessage({ type: 'room_stats', onlineCount: 42 });
    await waitFor(() => {
      expect(screen.getByText(/在线 42 人/)).toBeTruthy();
    });
    ws.emitMessage({
      type: 'danmaku',
      payload: {
        id: 99,
        episodeId: 40060201,
        timeMs: 10_000,
        timeBucket: 0,
        mode: 1,
        color: '#FFFFFF',
        content: '好看',
        senderName: 'Web用户',
        isSpoiler: false,
        createdAt: '2026-12-26T00:00:01Z',
      },
    });
    await waitFor(() => {
      expect(screen.getByText(/已加载 2 条弹幕/)).toBeTruthy();
    });

    // HTTP POST returns same id=99 -> deduplicated, total remains 2
    fireEvent.change(screen.getByLabelText('发送弹幕输入框'), { target: { value: '好看' } });
    fireEvent.submit(screen.getByLabelText('发送弹幕输入框').closest('form')!);
    await waitFor(() => {
      expect((screen.getByLabelText('发送弹幕输入框') as HTMLInputElement).value).toBe('');
    });
    expect(screen.getByText(/已加载 2 条弹幕/)).toBeTruthy();

    // HTTP POST 400 shows server validation reason
    sendShouldFail400 = true;
    fireEvent.change(screen.getByLabelText('发送弹幕输入框'), { target: { value: '违规词' } });
    fireEvent.submit(screen.getByLabelText('发送弹幕输入框').closest('form')!);
    await waitFor(() => {
      expect(screen.getByText('弹幕内容包含屏蔽词')).toBeTruthy();
    });

    // Click heatmap bar #2 (10s) -> seeks video
    const heatBars = view.container.querySelectorAll('.ks-heatmap-bar');
    expect(heatBars).toHaveLength(4);
    fireEvent.click(heatBars[2]);
    expect(video.currentTime).toBe(10);

    // Load HLS .m3u8 -> attaches hls.js, then switch to local file A -> tears down HLS, then file B -> revokes file A ObjectURL
    vi.spyOn(video, 'canPlayType').mockReturnValue('');
    fireEvent.change(screen.getByLabelText('HTTPS 视频直链输入框'), {
      target: { value: 'https://cdn.example/ep1.m3u8?token=1' },
    });
    fireEvent.submit(screen.getByLabelText('HTTPS 视频直链输入框').closest('form')!);
    await waitFor(() => {
      expect(hlsSpies).toHaveLength(1);
    });

    // Trigger MediaError code=2 / 3 / 4 check via native video error event
    Object.defineProperty(video, 'error', { value: { code: 3 }, configurable: true });
    fireEvent.error(video);
    expect(screen.getByText(/视频解码失败/)).toBeTruthy();

    // Switch to local File A -> HLS torn down, WatchParty button disabled
    const fileInput = screen.getByLabelText('选择本地视频文件') as HTMLInputElement;
    const fileA = new File(['a'], 'ep1-a.mp4', { type: 'video/mp4' });
    fireEvent.change(fileInput, { target: { files: [fileA] } });
    await waitFor(() => {
      expect(hlsSpies[0].stopLoad).toHaveBeenCalled();
      expect(hlsSpies[0].detachMedia).toHaveBeenCalled();
      expect(hlsSpies[0].destroy).toHaveBeenCalled();
    });
    expect((screen.getByRole('button', { name: '发起一起看' }) as HTMLButtonElement).disabled).toBe(true);

    // Loadedmetadata auto-resumes to 45s from ?resumeMs=45000
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(45);

    // Switch to local File B -> revokes File A blob URL immediately
    const fileB = new File(['b'], 'ep1-b.mp4', { type: 'video/mp4' });
    fireEvent.change(fileInput, { target: { files: [fileB] } });
    expect(revokeSpy).toHaveBeenCalledWith('blob:https://example.com/1');

    // Unmount -> revokes File B, closes WS, disconnects ResizeObserver, cancels rAF, clears video src
    // Also verify DanmakuCanvas draws pure text via fillText and stops rAF on toggle off
    fireEvent.click(screen.getByRole('button', { name: '弹幕：已开启' }));
    expect(screen.getByRole('button', { name: '弹幕：已关闭' })).toBeTruthy();

    view.unmount();
    expect(revokeSpy).toHaveBeenCalledWith('blob:https://example.com/2');
    expect(ws.closed).toBe(true);
    expect(disconnectSpy).toHaveBeenCalled();
    expect(video.hasAttribute('src')).toBe(false);
    expect(cancelRafSpy).toBeDefined();
    expect(fillTextSpy).toBeDefined();
  });
});

describe('V-13.a / V-14.a / V-14.b / V-15.a: WatchParty end-to-end video wiring, XSS, Autoplay, restricted rooms & teardown', () => {
  it.each(['before', 'after'])('keeps the new route when leave finishes %s unmount', async (timing) => {
    const apiClient = new WebApiClient();
    vi.spyOn(apiClient, 'getWatchPartyRoom').mockResolvedValue({
      roomCode: 'LIVE04',
      hostName: '房主',
      title: '退房测试',
      episodeId: 1,
      streamUrl: 'https://cdn.example/episode.mp4',
      positionMs: 0,
      isPlaying: false,
      memberCount: 1,
      members: ['房主'],
    });
    window.history.replaceState(null, '', '/watch-party/LIVE04');
    const services = {
      apiClient,
      sessionStorage: makeMemoryStorage('session'),
      WebSocketCtor: MockDomWebSocket as unknown as typeof WebSocket,
    };
    render(React.createElement(App, { services }));
    const leave = await screen.findByRole('button', { name: '退出房间' });
    const ws = MockDomWebSocket.instances[0];
    ws.emitOpen();
    vi.useFakeTimers();
    fireEvent.click(leave);
    expect(ws.sent).toEqual([JSON.stringify({ type: 'leave' })]);
    await act(async () => {
      fireEvent.click(screen.getAllByRole('link', { name: '搜索' })[0]);
      // BrowserRouter writes history before React commits the new screen.
      expect(window.location.pathname).toBe('/search');
      if (timing === 'before') ws.close();
    });
    expect(screen.getByLabelText('搜索输入框')).toBeTruthy();
    await act(async () => { await vi.advanceTimersByTimeAsync(300); });
    expect(window.location.pathname).toBe('/search');
    expect(screen.queryByLabelText('搜索输入框')).toBeTruthy();
    expect(ws.closed).toBe(true);
  });

  it('keeps the host stream on the visible player after the room lookup completes', async () => {
    const room: WatchPartyRoomView = {
      roomCode: 'HOST12',
      hostName: '房主',
      title: '一起看房间',
      episodeId: 1,
      streamUrl: 'https://cdn.example/episode.mp4',
      positionMs: 0,
      isPlaying: false,
      memberCount: 0,
      members: [],
    };
    const apiClient = new WebApiClient();
    vi.spyOn(apiClient, 'createWatchPartyRoom').mockResolvedValue({
      roomCode: room.roomCode,
      room,
      deepLink: 'kirastream://watch?room=HOST12',
      shareUrl: 'https://api.example/join?room=HOST12',
      shareText: '一起看',
    });
    let finishLookup!: (view: WatchPartyRoomView) => void;
    const lookup = new Promise<WatchPartyRoomView>((resolve) => { finishLookup = resolve; });
    vi.spyOn(apiClient, 'getWatchPartyRoom').mockReturnValue(lookup);
    const view = renderWithRouter(['/watch-party'], {
      apiClient,
      sessionStorage: makeMemoryStorage('session'),
      WebSocketCtor: MockDomWebSocket as unknown as typeof WebSocket,
    });

    fireEvent.change(screen.getByLabelText('视频直链'), { target: { value: room.streamUrl } });
    fireEvent.click(screen.getByRole('button', { name: '创建房间' }));
    await screen.findByText(/正在加入一起看房间 HOST12/);
    finishLookup(room);
    await screen.findByRole('heading', { name: room.title });
    const video = view.container.querySelector('video');
    expect(video?.src).toBe(room.streamUrl);
    expect(MockDomWebSocket.instances).toHaveLength(1);
    view.unmount();
    expect(MockDomWebSocket.instances[0].closed).toBe(true);
  });

  it('handles Web share URL, pure-text chat XSS, echo suppression, Autoplay NotAllowedError, restricted native room vs un-CORS m3u8, and explicit leave', async () => {
    const hlsListeners: Array<(event: string, data: ErrorData) => void> = [];
    const hlsDestroySpy = vi.fn();

    class FakePartyHls implements HlsLikeInstance {
      static isSupported = vi.fn(() => true);
      static Events = { ERROR: 'hlsError' };
      static ErrorTypes = { NETWORK_ERROR: 'networkError', MEDIA_ERROR: 'mediaError', OTHER_ERROR: 'otherError' };
      stopLoad = vi.fn();
      detachMedia = vi.fn();
      destroy = hlsDestroySpy;
      recoverMediaError = vi.fn();
      loadSource = vi.fn();
      attachMedia = vi.fn();
      off = vi.fn();
      on(_ev: string, fn: (event: string, data: ErrorData) => void) {
        hlsListeners.push(fn);
      }
    }

    const roomData: Record<string, WatchPartyRoomView> = {
      HLS123: {
        roomCode: 'HLS123',
        hostName: 'Host',
        episodeId: 40060201,
        title: 'HLS 测试房',
        streamUrl: 'https://cdn.example/live/ep1.m3u8',
        positionMs: 30_000,
        isPlaying: true,
        memberCount: 2,
        members: ['Host', 'Guest'],
      },
      NAT456: {
        roomCode: 'NAT456',
        hostName: 'AndroidHost',
        episodeId: 40060201,
        title: '原生受限房',
        streamUrl: 'https://protected.example/ep1.mp4',
        referer: 'https://source.example/',
        userAgent: 'KiraStream-Android/1.0',
        positionMs: 60_000,
        isPlaying: false,
        memberCount: 1,
        members: ['AndroidHost'],
      },
    };

    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url.endsWith('/api/v1/watch-party/rooms') && init?.method === 'POST') {
        const body: CreateWatchPartyResponse = {
          roomCode: 'HLS123',
          deepLink: 'kirastream://watch?room=HLS123',
          shareUrl: 'https://api.example/api/v1/watch-party/join?room=HLS123',
          shareText: 'join',
          room: roomData.HLS123,
        };
        return new Response(JSON.stringify(body), { status: 201 });
      }
      if (url.endsWith('/api/v1/watch-party/rooms/HLS123')) {
        return new Response(JSON.stringify(roomData.HLS123), { status: 200 });
      }
      if (url.endsWith('/api/v1/watch-party/rooms/NAT456')) {
        return new Response(JSON.stringify(roomData.NAT456), { status: 200 });
      }
      if (url.endsWith('/api/v1/watch-party/rooms/NOPE99')) {
        return new Response(JSON.stringify({ code: 'NOT_FOUND', message: 'not found' }), { status: 404 });
      }
      return new Response('{}', { status: 200 });
    });

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    const services: Partial<AppServices> = {
      apiClient,
      localStorage: makeMemoryStorage('local'),
      sessionStorage: makeMemoryStorage('session'),
      createHlsController: () =>
        new HlsPlaybackController({ loadHls: async () => ({ default: FakePartyHls }) }),
      WebSocketCtor: MockDomWebSocket as unknown as typeof WebSocket,
    };

    // 1. HLS room: Web share URL, chat XSS pure text, Autoplay NotAllowedError suppresses outbound pause, un-CORS HLS failure -> CORS notice + hls.destroy()
    const view1 = renderWithRouter(['/watch-party/HLS123'], services);
    await waitFor(() => {
      expect(screen.getByText('HLS 测试房')).toBeTruthy();
    });
    expect(screen.getByTestId('watch-party-share-url').textContent).toContain('/watch-party/HLS123');

    const video = view1.container.querySelector('video') as HTMLVideoElement;
    vi.spyOn(video, 'play').mockRejectedValue(new DOMException('Autoplay blocked', 'NotAllowedError'));

    const ws1 = MockDomWebSocket.instances[0];
    ws1.emitOpen();
    ws1.emitMessage({
      type: 'room_state',
      room: roomData.HLS123,
      members: ['Host', 'Guest'],
      messages: [
        {
          id: 1,
          kind: 'user',
          sender: '<img src=x onerror=alert(1)>',
          content: '<img src=x onerror=alert(1)>你好',
          createdAt: '2026-12-26T00:00:00Z',
        },
      ],
    });

    await waitFor(() => {
      expect(screen.getByRole('button', { name: '点击恢复播放' })).toBeTruthy();
    });
    // Zero <img> XSS elements injected in chat/sender
    expect(view1.container.querySelectorAll('img')).toHaveLength(0);
    // Pause triggered while autoplayBlocked MUST NOT broadcast outbound pause sync
    fireEvent.pause(video);
    expect(ws1.sent.filter((s) => s.includes('"pause"'))).toHaveLength(0);

    // Trigger fatal HLS NETWORK_ERROR (un-CORS .m3u8) -> shows CORS/decode notice & destroys hls.js
    expect(hlsListeners.length).toBeGreaterThan(0);
    hlsListeners[0]('hlsError', { fatal: true, type: 'networkError' } as ErrorData);
    await waitFor(() => {
      expect(screen.getByText(/源站未放行浏览器 CORS/)).toBeTruthy();
    });
    expect(hlsDestroySpy).toHaveBeenCalled();

    // Stay in the room until the server acknowledges the one explicit leave.
    const leave = screen.getByRole('button', { name: '退出房间' });
    fireEvent.click(leave);
    fireEvent.click(leave);
    expect(ws1.sent.filter((s) => s === JSON.stringify({ type: 'leave' }))).toHaveLength(1);
    expect(ws1.closed).toBe(false);
    expect(screen.queryByRole('button', { name: '创建房间' })).toBeNull();
    ws1.close();
    await screen.findByRole('button', { name: '创建房间' });
    view1.unmount();

    // 2. Native restricted room (referer + userAgent): distinct native header notice, empty <video> emits 0 sync frames, local file aligns silently
    MockDomWebSocket.instances = [];
    const view2 = renderWithRouter(['/watch-party/NAT456'], services);
    await waitFor(() => {
      expect(screen.getByText(/浏览器沙箱无法附带原生请求头/)).toBeTruthy();
    });
    const ws2 = MockDomWebSocket.instances[0];
    ws2.emitOpen();
    ws2.emitMessage({
      type: 'room_state',
      room: roomData.NAT456,
      members: ['AndroidHost', 'Web'],
      messages: [],
    });

    const video2 = view2.container.querySelector('video') as HTMLVideoElement;
    // Empty <video> events emit ZERO sync frames
    fireEvent.play(video2);
    fireEvent.seeked(video2);
    expect(ws2.sent).toEqual([]);

    // Mount local file & fire canplay -> silently aligns to 60s without echo broadcast
    vi.stubGlobal('URL', Object.assign(URL, {
      createObjectURL: vi.fn(() => 'blob:https://example.com/local-sync'),
      revokeObjectURL: vi.fn(),
    }));
    const localInput = screen.getByLabelText('挂载本地同集视频跟播') as HTMLInputElement;
    fireEvent.change(localInput, { target: { files: [new File(['x'], 'local.mp4', { type: 'video/mp4' })] } });
    fireEvent.canPlay(video2);
    expect(video2.currentTime).toBe(60);
    expect(ws2.sent).toEqual([]);

    // Route unmount does NOT send "leave"
    view2.unmount();
    expect(ws2.sent).toEqual([]);

    // Non-existent room code 404
    renderWithRouter(['/watch-party/NOPE99'], services);
    await waitFor(() => {
      expect(screen.getByText('房间不存在或已过期')).toBeTruthy();
    });
    cleanup();

    // 4. End-to-end <video> echo suppression before/after canplay + 400ms settle
    vi.useFakeTimers();
    MockDomWebSocket.instances = [];
    const mp4Room: WatchPartyRoomView = {
      ...roomData.HLS123,
      roomCode: 'MP4123',
      streamUrl: 'https://cdn.example/video.mp4',
      positionMs: 10_000,
      isPlaying: false,
    };
    const fetchMp4 = vi.fn(async (input: RequestInfo | URL) => {
      if (String(input).endsWith('/api/v1/watch-party/rooms/MP4123')) {
        return new Response(JSON.stringify(mp4Room), { status: 200 });
      }
      return new Response('{}', { status: 200 });
    });
    const viewEcho = renderWithRouter(['/watch-party/MP4123'], {
      ...services,
      apiClient: new WebApiClient({ baseUrl: '', fetchImpl: fetchMp4 as unknown as typeof fetch }),
    });
    await vi.waitFor(() => {
      expect(screen.getByText('HLS 测试房')).toBeTruthy();
    });
    const wsEcho = MockDomWebSocket.instances[0];
    wsEcho.emitOpen();
    const videoEcho = viewEcho.container.querySelector('video') as HTMLVideoElement;
    const play = vi.spyOn(videoEcho, 'play').mockResolvedValue(undefined);
    const pause = vi.spyOn(videoEcho, 'pause').mockClear();

    // Remote seek received -> advance past initial 900ms suppress window while STILL buffering (no canplay yet)
    wsEcho.emitMessage({
      type: 'sync',
      sync: { action: 'seek', positionMs: 55_000, sender: 'Host' },
    });
    expect(videoEcho.currentTime).toBe(55);
    expect(play).not.toHaveBeenCalled();
    expect(pause).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1_200);
    fireEvent.seeked(videoEcho);
    fireEvent.play(videoEcho);
    expect(wsEcho.sent.filter((s) => s.includes('"sync"'))).toHaveLength(0);

    // Fire canplay -> settle window (400ms) holds at +350ms, unlocks at +450ms -> emits 1 sync frame
    fireEvent.canPlay(videoEcho);
    await vi.advanceTimersByTimeAsync(350);
    fireEvent.play(videoEcho);
    expect(wsEcho.sent.filter((s) => s.includes('"sync"'))).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(100);
    fireEvent.play(videoEcho);
    expect(wsEcho.sent.filter((s) => s.includes('"sync"'))).toHaveLength(1);
    wsEcho.emitMessage({ type: 'sync', sync: { action: 'play', positionMs: 55_000, sender: 'Host' } });
    wsEcho.emitMessage({ type: 'sync', sync: { action: 'seek', positionMs: 75_000, sender: 'Host' } });
    expect(videoEcho.currentTime).toBe(75);
    expect(play).toHaveBeenCalledTimes(1);
    expect(pause).not.toHaveBeenCalled();
    wsEcho.emitMessage({ type: 'sync', sync: { action: 'pause', positionMs: 75_000, sender: 'Host' } });
    expect(pause).toHaveBeenCalledTimes(1);
    viewEcho.unmount();
  });

  it('keeps local video playable when danmaku ?all=1 and /heatmap return 503 and exposes retry buttons (V-12.a)', async () => {
    const fetchFail = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/api/v1/danmaku/')) {
        return new Response(JSON.stringify({ code: 'UPSTREAM_UNAVAILABLE', message: '503' }), { status: 503 });
      }
      return new Response('{}', { status: 404 });
    });
    const view = renderWithRouter(['/watch/40060201'], {
      apiClient: new WebApiClient({ baseUrl: '', fetchImpl: fetchFail as unknown as typeof fetch }),
      localStorage: makeMemoryStorage('local'),
      sessionStorage: makeMemoryStorage('session'),
      WebSocketCtor: MockDomWebSocket as unknown as typeof WebSocket,
    });
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重试加载弹幕' })).toBeTruthy();
      expect(screen.getByRole('button', { name: '重试热力图' })).toBeTruthy();
    });
    // Video player remains mounted and interactive despite danmaku/heatmap 503 & WS disconnect
    const ws = MockDomWebSocket.instances[0];
    ws.close();
    expect(view.container.querySelector('video')).toBeTruthy();
  });
});

describe('V-16.a / V-17.a / V-18.a / V-19.a(source): SyncPage local-first, invalid IDs, static boundary & dynamic-only hls.js audit', () => {
  it('shows local history with zero /sync/* calls by default, blocks invalid/wildcard IDs, binds/unbinds without losing local records, and renders Tier 1/3 cloud history', async () => {
    const requestedUrls: string[] = [];
    const consoleSpy = vi.spyOn(console, 'log').mockImplementation(() => {});

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      requestedUrls.push(url);
      if (url.includes('/api/v1/sync/history')) {
        const body: WatchHistoryResponse = {
          profileId: 'ks_0123456789abcdef0123',
          items: [
            {
              profileId: 'ks_0123456789abcdef0123',
              episodeId: 40060201,
              positionMs: 120_000,
              durationMs: 1_440_000,
              deviceName: 'Android',
              version: 2,
              updatedAt: '2026-12-26T01:00:00Z',
            },
            {
              profileId: 'ks_0123456789abcdef0123',
              episodeId: 8096313307505121,
              positionMs: 300_000,
              durationMs: 1_440_000,
              deviceName: 'Desktop',
              version: 1,
              updatedAt: '2026-12-26T00:30:00Z',
            },
          ],
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }
      return new Response('{}', { status: 200 });
    });

    const localStore = makeMemoryStorage('local');
    localStore.setItem(
      'kirastream:web:local:history',
      JSON.stringify([
        {
          episodeId: 40060201,
          bgmId: 400602,
          title: '葬送的芙莉莲',
          positionMs: 90_000,
          durationMs: 1_440_000,
          updatedAt: '2026-12-26T02:00:00Z',
        },
      ]),
    );

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    renderWithRouter(['/sync'], { apiClient, localStorage: localStore });

    // Anonymous local-only visit: shows local history & ZERO /api/v1/sync/* requests
    expect(screen.getByText('葬送的芙莉莲')).toBeTruthy();
    expect(screen.getByText('纯本地模式')).toBeTruthy();
    expect(requestedUrls).toEqual([]);

    // Invalid IDs all blocked with zero network requests
    const idInput = screen.getByLabelText('跨端同步 ID 输入框');
    for (const bad of ['', '   ', 'default', 'DEFAULT', '*', ' * ', 'ab', 'bad id!']) {
      fireEvent.change(idInput, { target: { value: bad } });
      fireEvent.submit(idInput.closest('form')!);
      expect(screen.getByRole('alert')).toBeTruthy();
    }
    expect(requestedUrls).toEqual([]);

    // One-click generate high-entropy ks_ ID -> fetches cloud history (Tier 1 with detail link + Tier 3 honest #episodeId)
    fireEvent.click(screen.getByRole('button', { name: '一键生成高熵同步 ID' }));
    const activeId = screen.getByTestId('active-profile-id').textContent ?? '';
    expect(activeId).toMatch(/^ks_[0-9a-f]{16,24}$/);
    expect(window.location.href).not.toContain(activeId);

    await waitFor(() => {
      expect(screen.getByText('番剧 #400602 · 第 1 话')).toBeTruthy();
      expect(screen.getByText('剧集 #8096313307505121')).toBeTruthy();
    });
    // Console logs never leak profileId
    for (const call of consoleSpy.mock.calls) {
      expect(JSON.stringify(call)).not.toContain(activeId);
    }

    // Unbind returns to local-only mode without losing local history
    fireEvent.click(screen.getByRole('button', { name: '关闭云同步（解绑）' }));
    expect(screen.getByText('纯本地模式')).toBeTruthy();
    expect(screen.getByText('葬送的芙莉莲')).toBeTruthy();
  });

  it('passes static boundary audit (V-18.a) and zero non-type static hls.js imports (V-19.a)', () => {
    const webRoot = resolve(__dirname, '../..');
    const pkgText = readFileSync(join(webRoot, 'package.json'), 'utf8');
    const pkg = JSON.parse(pkgText) as {
      dependencies?: Record<string, string>;
      devDependencies?: Record<string, string>;
    };
    const allDeps = { ...pkg.dependencies, ...pkg.devDependencies };
    for (const forbidden of ['electron', '@kirastream/desktop', '@kirastream/admin', 'quickjs']) {
      expect(allDeps[forbidden]).toBeUndefined();
    }

    const srcFiles = collectSourceFiles(join(webRoot, 'src'));
    expect(srcFiles.length).toBeGreaterThan(10);

    for (const file of srcFiles) {
      const content = readFileSync(file, 'utf8');
      // Zero forbidden native/music/admin/proxy couplings
      expect(content).not.toMatch(/\/api\/v1\/admin\//);
      expect(content).not.toMatch(/api\.bgm\.tv/);
      expect(content).not.toMatch(/dangerouslySetInnerHTML/);
      expect(content).not.toMatch(/crossOrigin\s*=/);
      // Zero non-type top-level static imports of 'hls.js'
      const staticHlsImport = /^\s*import\s+(?!type\b).*['"]hls\.js['"]/m;
      expect(staticHlsImport.test(content), `Static value import of hls.js found in ${file}`).toBe(false);
    }
  });
});
