import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
} from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import type {
  SyncControlAction,
  WatchPartyChatMessage,
  WatchPartyOutboundFrame,
  WatchPartyRoomView,
} from '@kirastream/shared-types';
import { useAppServices } from '../context/AppServicesContext';
import { ApiError, buildWebWatchPartyShareUrl } from '../api/webClient';
import { WatchPartySocket, type WatchPartySocketStatus } from '../api/watchPartySocket';
import { WatchPartySyncController } from '../domain/watchPartySync';
import { classifyMediaError, validateMediaUrl } from '../domain/urlSafety';
import type { HlsPlaybackController } from '../media/hlsController';

const DEFAULT_DEMO_STREAM_URL =
  'https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4';

interface WatchPartyRouteState {
  nickname?: string;
}

type RestrictedReason = 'native_headers' | 'cors_or_decode' | null;

export function WatchPartyPage() {
  const { code: rawCode } = useParams<{ code?: string }>();
  const roomCode = rawCode?.trim().toUpperCase();
  if (roomCode) {
    return <WatchPartyRoomScreen key={roomCode} roomCode={roomCode} />;
  }
  return <WatchPartyLobbyScreen />;
}

function WatchPartyLobbyScreen() {
  const navigate = useNavigate();
  const { apiClient } = useAppServices();

  const [joinCode, setJoinCode] = useState('');
  const [joinNickname, setJoinNickname] = useState('');

  const [hostName, setHostName] = useState('');
  const [roomTitle, setRoomTitle] = useState('');
  const [streamUrl, setStreamUrl] = useState('');
  const [createError, setCreateError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);

  const handleJoin = (event: FormEvent) => {
    event.preventDefault();
    const cleaned = joinCode.trim().toUpperCase();
    if (!cleaned) return;
    navigate(`/watch-party/${encodeURIComponent(cleaned)}`, {
      state: { nickname: joinNickname.trim() || '游客' },
    });
  };

  const handleCreate = async (event: FormEvent) => {
    event.preventDefault();
    const check = validateMediaUrl(streamUrl);
    if (!check.ok || !check.normalizedUrl) {
      setCreateError(check.message ?? '请输入有效的 http(s):// 视频直链');
      return;
    }
    setCreating(true);
    setCreateError(null);
    try {
      const nick = hostName.trim() || '房主';
      const resp = await apiClient.createWatchPartyRoom({
        hostName: nick,
        episodeId: 1,
        title: roomTitle.trim() || '一起看房间',
        streamUrl: check.normalizedUrl,
        positionMs: 0,
        isPlaying: false,
      });
      navigate(`/watch-party/${encodeURIComponent(resp.roomCode)}`, {
        state: { nickname: nick },
      });
    } catch (err) {
      setCreateError(err instanceof Error ? err.message : '建房失败，请重试');
    } finally {
      setCreating(false);
    }
  };

  return (
    <section>
      <header className="ks-page-header">
        <h1 className="ks-page-title">一起看</h1>
      </header>

      <div className="ks-two-col">
        <div className="ks-panel">
          <h2 style={{ marginTop: 0, fontSize: 16 }}>创建一起看房间</h2>
          <p style={{ fontSize: 13, color: 'var(--ks-text-secondary)', marginTop: 0 }}>
            支持合法 `http(s)://` 视频直链（含允许 CORS 的 `.m3u8`）或演示流建房；本地视频文件仅支持加入已有房间跟播。
          </p>
          <form onSubmit={(e) => void handleCreate(e)} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              type="text"
              aria-label="房主昵称"
              className="ks-input"
              placeholder="你的昵称（选填，默认「房主」）"
              value={hostName}
              onChange={(e) => setHostName(e.target.value)}
            />
            <input
              type="text"
              aria-label="房间标题"
              className="ks-input"
              placeholder="房间标题（选填）"
              value={roomTitle}
              onChange={(e) => setRoomTitle(e.target.value)}
            />
            <input
              type="text"
              aria-label="视频直链"
              className="ks-input"
              placeholder="输入 HTTPS MP4 / WebM 或允许 CORS 的 .m3u8 直链"
              value={streamUrl}
              onChange={(e) => setStreamUrl(e.target.value)}
            />
            <div className="ks-toolbar" style={{ marginBottom: 0 }}>
              <button type="submit" className="ks-btn ks-btn-primary" disabled={creating}>
                {creating ? '创建中…' : '创建房间'}
              </button>
              <button
                type="button"
                className="ks-btn"
                onClick={() => setStreamUrl(DEFAULT_DEMO_STREAM_URL)}
              >
                填入演示流
              </button>
            </div>
            {createError ? (
              <div className="ks-notice ks-notice-error" role="alert">
                {createError}
              </div>
            ) : null}
          </form>
        </div>

        <div className="ks-panel">
          <h2 style={{ marginTop: 0, fontSize: 16 }}>凭房间码加入</h2>
          <form onSubmit={handleJoin} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              type="text"
              aria-label="6 位房间码"
              className="ks-input"
              placeholder="输入 6 位房间码（如 ABC123）"
              value={joinCode}
              onChange={(e) => setJoinCode(e.target.value)}
            />
            <input
              type="text"
              aria-label="加入昵称"
              className="ks-input"
              placeholder="你的昵称（选填，默认「游客」）"
              value={joinNickname}
              onChange={(e) => setJoinNickname(e.target.value)}
            />
            <button type="submit" className="ks-btn ks-btn-primary">
              加入房间
            </button>
          </form>
        </div>
      </div>
    </section>
  );
}

function WatchPartyRoomScreen({ roomCode }: { roomCode: string }) {
  const location = useLocation();
  const navigate = useNavigate();
  const { apiClient, sessionStorage: sessionStore, createHlsController, WebSocketCtor } =
    useAppServices();

  const routeState = (location.state as WatchPartyRouteState | null) ?? null;
  const nickname = routeState?.nickname || '游客';

  // Mount the player and socket together after the lookup, including for the host.
  const [room, setRoom] = useState<WatchPartyRoomView | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [socketStatus, setSocketStatus] = useState<WatchPartySocketStatus>('connecting');
  const [leaving, setLeaving] = useState(false);
  const [members, setMembers] = useState<string[]>([]);
  const [messages, setMessages] = useState<WatchPartyChatMessage[]>([]);
  const [chatInput, setChatInput] = useState('');
  const [copiedMsg, setCopiedMsg] = useState<string | null>(null);
  const [restrictedReason, setRestrictedReason] = useState<RestrictedReason>(null);
  const [localFileName, setLocalFileName] = useState<string | null>(null);
  const [autoplayBlocked, setAutoplayBlocked] = useState(false);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const socketRef = useRef<WatchPartySocket | null>(null);
  const hlsControllerRef = useRef<HlsPlaybackController | null>(null);
  const syncControllerRef = useRef<WatchPartySyncController>(new WatchPartySyncController());
  const activeBlobUrlRef = useRef<string | null>(null);
  const pendingLocalAlignRef = useRef<boolean>(false);

  const shareUrl = buildWebWatchPartyShareUrl(roomCode);

  const teardownMedia = useCallback(() => {
    hlsControllerRef.current?.teardown();
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    const video = videoRef.current;
    if (video) {
      video.pause();
      video.removeAttribute('src');
      video.load();
    }
    syncControllerRef.current.setMediaAttached(false);
  }, []);

  const applyRemoteSyncToVideo = useCallback(
    (action: SyncControlAction, positionMs: number, didSeek = action === 'seek') => {
      const ctrl = syncControllerRef.current;
      if (action === 'seek') {
        ctrl.onRemoteSeek(Date.now(), positionMs);
      } else {
        ctrl.onRemoteSyncApplied(Date.now(), action === 'play', positionMs, didSeek);
      }

      const video = videoRef.current;
      if (!video || !ctrl.isMediaAttached()) return;

      if (didSeek) {
        video.currentTime = Math.max(0, positionMs) / 1000;
      }
      if (action === 'play') {
        const playPromise = video.play();
        if (playPromise && typeof playPromise.catch === 'function') {
          void playPromise.catch((err: unknown) => {
            if (err && typeof err === 'object' && 'name' in err && (err as { name: string }).name === 'NotAllowedError') {
              ctrl.onAutoplayBlocked(Date.now());
              setAutoplayBlocked(true);
            }
          });
        }
      } else if (action === 'pause') {
        video.pause();
      }
    },
    [],
  );

  // Load room metadata via HTTP GET /rooms/{code}
  useEffect(() => {
    let active = true;
    const ac = new AbortController();
    setLoadError(null);

    void apiClient
      .getWatchPartyRoom(roomCode, ac.signal)
      .then((view) => {
        if (!active) return;
        setRoom(view);
        setMembers(view.members);
      })
      .catch((err) => {
        if (!active || ac.signal.aborted) return;
        if (err instanceof ApiError && err.status === 404) {
          setLoadError('房间不存在或已过期');
        } else {
          setLoadError(err instanceof Error ? err.message : '加载房间失败');
        }
      });

    return () => {
      active = false;
      ac.abort();
    };
  }, [apiClient, roomCode]);

  // Attach room streamUrl (unless restricted by native custom headers or local override active)
  const roomStreamUrl = room?.streamUrl ?? '';
  const roomReferer = room?.referer ?? '';
  const roomUserAgent = room?.userAgent ?? '';

  useEffect(() => {
    if (!roomStreamUrl || localFileName) return;
    const video = videoRef.current;
    if (!video) return;

    if (!hlsControllerRef.current) {
      hlsControllerRef.current = createHlsController();
    }
    const controller = hlsControllerRef.current;

    if (roomReferer || roomUserAgent) {
      controller.teardown();
      syncControllerRef.current.setMediaAttached(false);
      setRestrictedReason('native_headers');
      return;
    }

    const check = validateMediaUrl(roomStreamUrl);
    if (!check.ok || !check.normalizedUrl) {
      controller.teardown();
      syncControllerRef.current.setMediaAttached(false);
      setRestrictedReason('cors_or_decode');
      return;
    }

    setRestrictedReason(null);
    syncControllerRef.current.setMediaAttached(true);
    pendingLocalAlignRef.current = true;
    let active = true;

    void controller.attach(video, check.normalizedUrl, {
      onError: () => {
        if (!active) return;
        syncControllerRef.current.setMediaAttached(false);
        setRestrictedReason('cors_or_decode');
      },
    });

    return () => {
      active = false;
      controller.teardown();
    };
  }, [roomStreamUrl, roomReferer, roomUserAgent, localFileName, createHlsController]);

  // Connect WatchParty WebSocket (grace-safe unmount: NEVER sends "leave" on unmount/refresh!)
  useEffect(() => {
    if (!room) return;
    const ctrl = syncControllerRef.current;
    const sock = new WatchPartySocket({
      apiBaseUrl: apiClient.baseUrl,
      apiClient,
      roomCode,
      nickname,
      sessionStorageImpl: sessionStore,
      WebSocketCtor,
      callbacks: {
        onStatusChange: (status) => setSocketStatus(status),
        onFrame: (frame: WatchPartyOutboundFrame) => {
          if (frame.type === 'room_state' && frame.room) {
            setRoom(frame.room);
            setMembers(frame.members ?? frame.room.members);
            setMessages(frame.messages ?? []);
            applyRemoteSyncToVideo(frame.room.isPlaying ? 'play' : 'pause', frame.room.positionMs, true);
          } else if (frame.type === 'presence') {
            if (Array.isArray(frame.members)) {
              setMembers(frame.members);
            }
          } else if (frame.type === 'chat' && frame.chat) {
            const incoming = frame.chat;
            setMessages((prev) =>
              prev.some((m) => m.id === incoming.id) ? prev : [...prev, incoming],
            );
          } else if (frame.type === 'sync' && frame.sync) {
            applyRemoteSyncToVideo(frame.sync.action, frame.sync.positionMs);
          }
        },
      },
    });

    socketRef.current = sock;
    sock.connect();

    // 20s periodic drift calibration
    const driftTimer = setInterval(() => {
      const video = videoRef.current;
      if (!video || !ctrl.isMediaAttached()) return;
      const localPosMs = Math.round((video.currentTime || 0) * 1000);
      const targetPosMs = ctrl.evaluateDrift(
        Date.now(),
        localPosMs,
        !video.paused && !video.ended,
        video.readyState < 3,
      );
      if (targetPosMs !== null) {
        ctrl.onRemoteSyncApplied(Date.now(), true, targetPosMs, true);
        video.currentTime = targetPosMs / 1000;
      }
    }, 20_000);

    return () => {
      clearInterval(driftTimer);
      sock.disposeWithoutLeaving();
      if (socketRef.current === sock) {
        socketRef.current = null;
      }
      teardownMedia();
    };
  }, [
    room?.roomCode,
    apiClient,
    roomCode,
    nickname,
    sessionStore,
    WebSocketCtor,
    applyRemoteSyncToVideo,
    teardownMedia,
  ]);

  const handleMountLocalFile = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    const video = videoRef.current;
    if (!file || !video) return;

    hlsControllerRef.current?.teardown();
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    const blobUrl = URL.createObjectURL(file);
    activeBlobUrlRef.current = blobUrl;
    setLocalFileName(file.name);
    setRestrictedReason(null);
    pendingLocalAlignRef.current = true;
    syncControllerRef.current.setMediaAttached(true);
    video.src = blobUrl;
  };

  const handleCanPlay = () => {
    const ctrl = syncControllerRef.current;
    const video = videoRef.current;
    if (pendingLocalAlignRef.current && video) {
      pendingLocalAlignRef.current = false;
      const expectedMs = ctrl.expectedPositionMs(Date.now());
      if (expectedMs !== null && expectedMs > 0 && Math.abs((video.currentTime || 0) * 1000 - expectedMs) > 500) {
        ctrl.onRemoteSyncApplied(Date.now(), !video.paused, expectedMs, false);
        video.currentTime = expectedMs / 1000;
      }
    }
    ctrl.onPlaybackReady(Date.now());
  };

  const emitLocalSync = (action: SyncControlAction) => {
    const ctrl = syncControllerRef.current;
    const video = videoRef.current;
    if (!video || !ctrl.shouldBroadcastLocalEvent(Date.now(), action)) {
      return;
    }
    const posMs = Math.max(0, Math.round((video.currentTime || 0) * 1000));
    ctrl.onLocalUserEvent(Date.now(), action === 'play' || !video.paused, posMs);
    socketRef.current?.sendSync(action, posMs);
  };

  const handleResumeAutoplay = () => {
    const video = videoRef.current;
    syncControllerRef.current.clearAutoplayBlocked();
    setAutoplayBlocked(false);
    if (video) {
      void video.play()?.catch(() => {
        // User can use native play control
      });
    }
  };

  const handleExplicitLeave = async () => {
    const sock = socketRef.current;
    setLeaving(true);
    teardownMedia();
    if (sock) {
      const roomPath = window.location.pathname;
      await sock.leaveRoom();
      // A fast server close can beat React's cleanup after BrowserRouter changes the URL.
      if (socketRef.current !== sock || window.location.pathname !== roomPath) return;
    }
    navigate('/watch-party');
  };

  const handleSendChat = (event: FormEvent) => {
    event.preventDefault();
    const text = chatInput.trim();
    if (!text) return;
    if (socketRef.current?.sendChat(text)) {
      setChatInput('');
    }
  };

  const handleCopy = async (text: string, label: string) => {
    try {
      await navigator.clipboard?.writeText(text);
      setCopiedMsg(`已复制${label}`);
    } catch {
      setCopiedMsg(`${label}：${text}`);
    }
  };

  if (!room && !loadError) {
    return <div className="ks-empty">正在加入一起看房间 {roomCode}…</div>;
  }

  if (loadError || !room) {
    return (
      <section className="ks-panel" role="alert">
        <h1 className="ks-page-title">无法加入房间 {roomCode}</h1>
        <p style={{ color: 'var(--ks-text-secondary)' }}>{loadError || '房间不存在或已过期'}</p>
        <Link to="/watch-party" className="ks-btn ks-btn-primary">
          返回一起看大厅
        </Link>
      </section>
    );
  }

  return (
    <section>
      <header className="ks-page-header">
        <div>
          <h1 className="ks-page-title">{room.title}</h1>
          <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)', marginTop: 4 }}>
            房间码：<strong>{room.roomCode}</strong> · 在线 {members.length} 人 · 连接状态：{socketStatus}
          </div>
        </div>
        <div className="ks-toolbar" style={{ marginBottom: 0 }}>
          <button type="button" className="ks-btn" onClick={() => void handleCopy(shareUrl, '分享链接')}>
            复制分享链接
          </button>
          <button
            type="button"
            className="ks-btn"
            onClick={() => void handleCopy(room.roomCode, '房间号')}
          >
            复制房间号
          </button>
          <button
            type="button"
            className="ks-btn ks-btn-danger"
            disabled={leaving}
            onClick={() => void handleExplicitLeave()}
          >
            退出房间
          </button>
        </div>
      </header>

      <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)', marginBottom: 12 }}>
        分享直达链接：<code data-testid="watch-party-share-url">{shareUrl}</code>
        {copiedMsg ? ` · ${copiedMsg}` : ''}
      </div>

      {socketStatus === 'expired' ? (
        <div className="ks-notice ks-notice-error" role="alert" style={{ marginBottom: 12 }}>
          房间已过期并被销毁，已停止自动重连。
        </div>
      ) : null}

      {restrictedReason === 'native_headers' ? (
        <div className="ks-notice ks-notice-warn" role="status" style={{ marginBottom: 12 }}>
          该房间由原生客户端创建并携带自定义请求头（Referer / User-Agent），浏览器沙箱无法附带原生请求头。你可以留在房间继续聊天与同步进度、选择本地同集视频挂载跟播，或复制房间号转原生客户端观看。
        </div>
      ) : restrictedReason === 'cors_or_decode' ? (
        <div className="ks-notice ks-notice-warn" role="status" style={{ marginBottom: 12 }}>
          源站未放行浏览器 CORS / 防盗链或容器编解码受限，浏览器无法直接播放该直链。你可以留在房间继续聊天与同步进度、选择本地同集视频挂载跟播，或复制房间号转原生客户端观看。
        </div>
      ) : null}

      {autoplayBlocked ? (
        <div className="ks-notice ks-notice-warn" role="status" style={{ marginBottom: 12, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <span>浏览器自动播放策略拦截了远程起播，请点击恢复播放。</span>
          <button type="button" className="ks-btn ks-btn-primary" onClick={handleResumeAutoplay}>
            点击恢复播放
          </button>
        </div>
      ) : null}

      <div className="ks-two-col">
        <div>
          <div className="ks-player-stage" style={{ marginBottom: 12 }}>
            <video
              ref={videoRef}
              className="ks-player-video"
              playsInline
              controls
              onCanPlay={handleCanPlay}
              onPlay={() => emitLocalSync('play')}
              onPause={() => emitLocalSync('pause')}
              onSeeked={() => emitLocalSync('seek')}
              onError={(e) => {
                if (localFileName) {
                  const err = classifyMediaError(e.currentTarget.error?.code);
                  setCopiedMsg(err.message);
                  return;
                }
                syncControllerRef.current.setMediaAttached(false);
                setRestrictedReason('cors_or_decode');
              }}
            />
          </div>

          <div className="ks-panel">
            <div className="ks-toolbar" style={{ marginBottom: 0 }}>
              <label className="ks-btn" style={{ cursor: 'pointer' }}>
                挂载本地同集视频跟播
                <input
                  type="file"
                  accept="video/*"
                  aria-label="挂载本地同集视频跟播"
                  style={{ display: 'none' }}
                  onChange={handleMountLocalFile}
                />
              </label>
              {localFileName ? (
                <span style={{ fontSize: 13, color: 'var(--ks-text-secondary)' }}>
                  本地跟播中：{localFileName}
                </span>
              ) : null}
            </div>
          </div>
        </div>

        <aside className="ks-panel" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div>
            <h2 style={{ margin: '0 0 6px', fontSize: 15 }}>在线成员（{members.length}）</h2>
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
              {members.map((m, idx) => (
                <span key={`${m}-${idx}`} className="ks-chip">
                  {m}
                </span>
              ))}
            </div>
          </div>

          <div
            aria-label="房间聊天记录"
            style={{
              minHeight: 220,
              maxHeight: 360,
              overflowY: 'auto',
              display: 'flex',
              flexDirection: 'column',
              gap: 8,
              borderTop: '1px solid var(--ks-border)',
              borderBottom: '1px solid var(--ks-border)',
              padding: '10px 0',
            }}
          >
            {messages.length === 0 ? (
              <div style={{ fontSize: 13, color: 'var(--ks-text-secondary)' }}>暂无聊天消息</div>
            ) : (
              messages.map((msg) => (
                <div key={msg.id} style={{ fontSize: 13 }}>
                  <strong>{msg.sender}：</strong>
                  <span>{msg.content}</span>
                </div>
              ))
            )}
          </div>

          <form onSubmit={handleSendChat} style={{ display: 'flex', gap: 8 }}>
            <input
              type="text"
              aria-label="房间聊天输入框"
              className="ks-input"
              style={{ flex: 1, minWidth: 0 }}
              placeholder="发送纯文本消息…"
              value={chatInput}
              onChange={(e) => setChatInput(e.target.value)}
            />
            <button type="submit" className="ks-btn ks-btn-primary">
              发送
            </button>
          </form>
        </aside>
      </div>
    </section>
  );
}
