import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
} from 'react';
import { Link, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import type { DanmakuMode } from '@kirastream/shared-types';
import { useAppServices } from '../context/AppServicesContext';
import { DanmakuCanvas } from '../components/DanmakuCanvas';
import { DanmakuSocket, type DanmakuSocketStatus } from '../api/danmakuSocket';
import { ApiError } from '../api/webClient';
import { DanmakuTrackScheduler } from '../domain/danmakuScheduler';
import { decodeEpisodeContext } from '../domain/episodeIdentity';
import {
  getLocalWatchRecord,
  loadSavedCloudProfileId,
  ProgressSyncCoordinator,
  saveLocalWatchRecord,
} from '../domain/progressSync';
import { classifyMediaError, validateMediaUrl } from '../domain/urlSafety';
import type { HlsPlaybackController } from '../media/hlsController';

const DEFAULT_DEMO_STREAM_URL =
  'https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4';
const LOCAL_SOURCE_MARKER_PREFIX = 'kirastream:web:watch:localMarker:';

interface WatchRouteState {
  demoStreamUrl?: string;
  animeTitle?: string;
  episodeTitle?: string;
}

type ActiveMediaSource =
  | { kind: 'none' }
  | { kind: 'local'; url: string; fileName: string }
  | { kind: 'remote'; url: string; label: string };

function formatMs(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const min = Math.floor(totalSec / 60);
  const sec = totalSec % 60;
  return `${String(min).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
}

export function WatchPage() {
  const { episodeId: rawEpisodeId } = useParams<{ episodeId: string }>();
  const [searchParams] = useSearchParams();
  const location = useLocation();
  const navigate = useNavigate();
  const { apiClient, localStorage: storage, sessionStorage: sessionStore, createHlsController, WebSocketCtor } =
    useAppServices();

  const routeState = (location.state as WatchRouteState | null) ?? null;
  const parsedEpisodeId = rawEpisodeId && /^\d+$/.test(rawEpisodeId) ? Number.parseInt(rawEpisodeId, 10) : NaN;
  const isValidEpisodeId = Number.isSafeInteger(parsedEpisodeId) && parsedEpisodeId > 0;

  const decoded = useMemo(
    () => (isValidEpisodeId ? decodeEpisodeContext(parsedEpisodeId) : null),
    [isValidEpisodeId, parsedEpisodeId],
  );

  const queryBgmId = searchParams.get('bgmId');
  const bgmId = useMemo(() => {
    if (queryBgmId && /^\d+$/.test(queryBgmId)) {
      const id = Number.parseInt(queryBgmId, 10);
      if (Number.isSafeInteger(id) && id > 0) return id;
    }
    return decoded?.bgmId ?? null;
  }, [queryBgmId, decoded]);

  const queryResumeMs = useMemo(() => {
    const raw = searchParams.get('resumeMs');
    if (!raw || !/^\d+$/.test(raw)) return null;
    const val = Number.parseInt(raw, 10);
    return Number.isFinite(val) && val > 0 ? val : null;
  }, [searchParams]);

  const detailQuery = useQuery({
    queryKey: ['anime-detail-watch', bgmId],
    enabled: bgmId !== null,
    queryFn: ({ signal }) => apiClient.getAnimeDetail(bgmId!, signal),
  });

  const demoStreamUrl =
    routeState?.demoStreamUrl || detailQuery.data?.demoStreamUrl || DEFAULT_DEMO_STREAM_URL;
  const displayTitle =
    routeState?.animeTitle ||
    (detailQuery.data ? detailQuery.data.anime.titleCn || detailQuery.data.anime.title : `剧集 #${rawEpisodeId ?? ''}`);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const hlsControllerRef = useRef<HlsPlaybackController | null>(null);
  const activeBlobUrlRef = useRef<string | null>(null);
  const schedulerRef = useRef<DanmakuTrackScheduler>(new DanmakuTrackScheduler());
  const pendingResumeMsRef = useRef<number | null>(null);
  const resumeAppliedRef = useRef<boolean>(false);
  const currentPosMsRef = useRef<number>(0);
  const currentDurationMsRef = useRef<number>(0);

  const cloudProfileId = useMemo(() => loadSavedCloudProfileId(storage), [storage]);
  const syncCoordinatorRef = useRef<ProgressSyncCoordinator | null>(null);
  if (!syncCoordinatorRef.current) {
    syncCoordinatorRef.current = new ProgressSyncCoordinator({
      getProgress: (pid, epId) => apiClient.getWatchProgress(pid, epId),
      upsertProgress: (epId, payload) => apiClient.upsertWatchProgress(epId, payload),
    });
  }

  const [source, setSource] = useState<ActiveMediaSource>({ kind: 'none' });
  const [urlInput, setUrlInput] = useState('');
  const [mediaError, setMediaError] = useState<string | null>(null);
  const [localRefreshNotice, setLocalRefreshNotice] = useState<string | null>(null);
  const [pendingResumeDisplayMs, setPendingResumeDisplayMs] = useState<number | null>(null);

  const [danmakuEnabled, setDanmakuEnabled] = useState(true);
  const [danmakuVersion, setDanmakuVersion] = useState(0);
  const [danmakuCount, setDanmakuCount] = useState(0);
  const [onlineCount, setOnlineCount] = useState<number | null>(null);
  const [wsStatus, setWsStatus] = useState<DanmakuSocketStatus>('connecting');
  const [danmakuInput, setDanmakuInput] = useState('');
  const [danmakuMode, setDanmakuMode] = useState<DanmakuMode>(1);
  const [danmakuSendError, setDanmakuSendError] = useState<string | null>(null);
  const [sendingDanmaku, setSendingDanmaku] = useState(false);

  const [creatingRoom, setCreatingRoom] = useState(false);
  const [roomError, setRoomError] = useState<string | null>(null);

  // Danmaku full-episode fetch (?all=1) & 5s heatmap fetch
  const danmakuQuery = useQuery({
    queryKey: ['danmaku-all', parsedEpisodeId],
    enabled: isValidEpisodeId,
    queryFn: ({ signal }) => apiClient.getEpisodeDanmaku(parsedEpisodeId, signal),
  });

  const heatmapQuery = useQuery({
    queryKey: ['danmaku-heatmap', parsedEpisodeId],
    enabled: isValidEpisodeId,
    queryFn: ({ signal }) => apiClient.getDanmakuHeatmap(parsedEpisodeId, 1440, signal),
  });

  // Reset episode-scoped state & load saved progress (local-first; zero /sync/* calls when cloudProfileId is null)
  useEffect(() => {
    if (!isValidEpisodeId) return;
    schedulerRef.current.reset();
    setDanmakuCount(0);
    setDanmakuVersion((v) => v + 1);
    setOnlineCount(null);
    setMediaError(null);
    setRoomError(null);
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    setSource({ kind: 'none' });
    currentPosMsRef.current = 0;
    currentDurationMsRef.current = 0;

    const localRec = getLocalWatchRecord(storage, parsedEpisodeId);
    const initialResume = queryResumeMs ?? (localRec && localRec.positionMs > 0 ? localRec.positionMs : null);
    pendingResumeMsRef.current = initialResume;
    setPendingResumeDisplayMs(initialResume);
    resumeAppliedRef.current = false;

    // Detect refreshed local video session (ObjectURL lost after page reload)
    const markerKey = `${LOCAL_SOURCE_MARKER_PREFIX}${parsedEpisodeId}`;
    const hadLocalMarker = sessionStore.getItem(markerKey);
    if (hadLocalMarker) {
      setLocalRefreshNotice(
        `本地视频文件（${hadLocalMarker}）因页面刷新已失效，请重新选择本地视频文件${
          initialResume ? `（将自动续播至 ${formatMs(initialResume)}）` : ''
        }。`,
      );
    } else {
      setLocalRefreshNotice(null);
    }

    const coord = syncCoordinatorRef.current!;
    coord.setActiveScope(cloudProfileId, parsedEpisodeId);

    let cancelled = false;
    if (cloudProfileId) {
      void coord
        .loadRemoteProgress(cloudProfileId, parsedEpisodeId)
        .then((remote) => {
          if (cancelled || !remote) return;
          if (queryResumeMs === null && remote.positionMs > 0) {
            pendingResumeMsRef.current = remote.positionMs;
            setPendingResumeDisplayMs(remote.positionMs);
          }
        })
        .catch(() => {
          // Remote fetch failure never blocks local playback
        });
    }

    return () => {
      cancelled = true;
    };
  }, [isValidEpisodeId, parsedEpisodeId, queryResumeMs, cloudProfileId, storage, sessionStore]);

  // Seed danmaku scheduler whenever ?all=1 query resolves
  useEffect(() => {
    if (!danmakuQuery.data) return;
    const existing = schedulerRef.current.allItems();
    schedulerRef.current.scheduleBatch([...danmakuQuery.data.items, ...existing]);
    setDanmakuCount(schedulerRef.current.size());
    setDanmakuVersion((v) => v + 1);
  }, [danmakuQuery.data]);

  // Danmaku WebSocket connection (isolated per episodeId, torn down strictly on episode change/unmount)
  useEffect(() => {
    if (!isValidEpisodeId) return;
    const sock = new DanmakuSocket({
      apiBaseUrl: apiClient.baseUrl,
      episodeId: parsedEpisodeId,
      WebSocketCtor,
      callbacks: {
        onDanmaku: (item) => {
          const inserted = schedulerRef.current.upsertItem(item);
          if (inserted) {
            setDanmakuCount(schedulerRef.current.size());
            setDanmakuVersion((v) => v + 1);
          }
        },
        onOnlineCount: (count) => setOnlineCount(count),
        onStatusChange: (status) => setWsStatus(status),
      },
    });
    sock.connect();
    return () => {
      sock.close();
    };
  }, [isValidEpisodeId, parsedEpisodeId, apiClient.baseUrl, WebSocketCtor]);

  // Persist watch progress locally (always) + cloud CAS (ONLY when cloudProfileId is explicitly configured)
  const persistCurrentProgress = useCallback(() => {
    if (!isValidEpisodeId) return;
    const video = videoRef.current;
    const posMs = video && Number.isFinite(video.currentTime)
      ? Math.round(video.currentTime * 1000)
      : currentPosMsRef.current;
    const durMs = video && Number.isFinite(video.duration) && video.duration > 0
      ? Math.round(video.duration * 1000)
      : currentDurationMsRef.current;

    if (posMs <= 0) return;

    saveLocalWatchRecord(storage, {
      episodeId: parsedEpisodeId,
      bgmId: bgmId ?? undefined,
      title: displayTitle,
      positionMs: posMs,
      durationMs: durMs,
    });

    if (cloudProfileId && syncCoordinatorRef.current) {
      void syncCoordinatorRef.current
        .saveProgress({
          profileId: cloudProfileId,
          episodeId: parsedEpisodeId,
          positionMs: posMs,
          durationMs: durMs,
          deviceName: 'Web',
        })
        .catch(() => {
          // Local record already safely stored
        });
    }
  }, [isValidEpisodeId, parsedEpisodeId, bgmId, displayTitle, storage, cloudProfileId]);

  // Persist progress on episode switch / unmount
  useEffect(() => {
    return () => {
      persistCurrentProgress();
    };
  }, [persistCurrentProgress]);

  // Attach / detach active media source via HlsPlaybackController with deterministic teardown
  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;

    if (!hlsControllerRef.current) {
      hlsControllerRef.current = createHlsController();
    }
    const controller = hlsControllerRef.current;

    resumeAppliedRef.current = false;

    if (source.kind === 'none') {
      controller.teardown();
      video.pause();
      video.removeAttribute('src');
      video.load();
      return;
    }

    setMediaError(null);
    let active = true;

    void controller.attach(video, source.url, {
      onError: (err) => {
        if (!active) return;
        setMediaError(err.message);
      },
    });

    return () => {
      active = false;
      controller.teardown();
      video.pause();
      video.removeAttribute('src');
      video.load();
    };
  }, [source, createHlsController]);

  // Revoke any active local ObjectURL on unmount
  useEffect(() => {
    return () => {
      if (activeBlobUrlRef.current) {
        URL.revokeObjectURL(activeBlobUrlRef.current);
        activeBlobUrlRef.current = null;
      }
      hlsControllerRef.current?.teardown();
    };
  }, []);

  if (!isValidEpisodeId) {
    return (
      <section className="ks-panel" role="alert">
        <h1 className="ks-page-title">剧集编号无效</h1>
        <p style={{ color: 'var(--ks-text-secondary)' }}>请从番剧详情或历史记录进入放映室。</p>
        <Link to="/" className="ks-btn ks-btn-primary">
          返回首页
        </Link>
      </section>
    );
  }

  const handleSelectLocalFile = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    if (!file) return;
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    const blobUrl = URL.createObjectURL(file);
    activeBlobUrlRef.current = blobUrl;
    sessionStore.setItem(`${LOCAL_SOURCE_MARKER_PREFIX}${parsedEpisodeId}`, file.name);
    setLocalRefreshNotice(null);
    setMediaError(null);
    setSource({ kind: 'local', url: blobUrl, fileName: file.name });
  };

  const handleLoadDirectUrl = (event: FormEvent) => {
    event.preventDefault();
    const check = validateMediaUrl(urlInput);
    if (!check.ok || !check.normalizedUrl) {
      setMediaError(check.message ?? '视频链接无效');
      return;
    }
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    sessionStore.removeItem(`${LOCAL_SOURCE_MARKER_PREFIX}${parsedEpisodeId}`);
    setLocalRefreshNotice(null);
    setMediaError(null);
    setSource({ kind: 'remote', url: check.normalizedUrl, label: '自定义直链' });
  };

  const handleLoadDemoStream = () => {
    const check = validateMediaUrl(demoStreamUrl);
    if (!check.ok || !check.normalizedUrl) {
      setMediaError(check.message ?? '演示流链接无效');
      return;
    }
    if (activeBlobUrlRef.current) {
      URL.revokeObjectURL(activeBlobUrlRef.current);
      activeBlobUrlRef.current = null;
    }
    sessionStore.removeItem(`${LOCAL_SOURCE_MARKER_PREFIX}${parsedEpisodeId}`);
    setLocalRefreshNotice(null);
    setMediaError(null);
    setSource({ kind: 'remote', url: check.normalizedUrl, label: '后端演示流' });
  };

  const applyPendingResume = () => {
    const video = videoRef.current;
    if (!video || resumeAppliedRef.current) return;
    const targetMs = pendingResumeMsRef.current;
    if (targetMs !== null && targetMs > 0) {
      video.currentTime = targetMs / 1000;
      currentPosMsRef.current = targetMs;
    }
    resumeAppliedRef.current = true;
  };

  const handleVideoError = () => {
    const video = videoRef.current;
    const classified = classifyMediaError(video?.error?.code);
    setMediaError(classified.message);
  };

  const handleSendDanmaku = async (event: FormEvent) => {
    event.preventDefault();
    const text = danmakuInput.trim();
    if (!text) return;
    setSendingDanmaku(true);
    setDanmakuSendError(null);
    try {
      const timeMs = Math.max(0, Math.round((videoRef.current?.currentTime ?? 0) * 1000));
      const saved = await apiClient.sendDanmaku(parsedEpisodeId, {
        timeMs,
        mode: danmakuMode,
        color: '#FFFFFF',
        content: text,
        senderName: 'Web用户',
      });
      const inserted = schedulerRef.current.upsertItem(saved);
      if (inserted) {
        setDanmakuCount(schedulerRef.current.size());
        setDanmakuVersion((v) => v + 1);
      }
      setDanmakuInput('');
    } catch (err) {
      setDanmakuSendError(
        err instanceof ApiError ? err.message : '弹幕发送失败，请稍后重试',
      );
    } finally {
      setSendingDanmaku(false);
    }
  };

  const handleCreateWatchPartyFromPlayer = async () => {
    if (source.kind !== 'remote') return;
    setCreatingRoom(true);
    setRoomError(null);
    try {
      const resp = await apiClient.createWatchPartyRoom({
        hostName: 'Web房主',
        episodeId: parsedEpisodeId,
        title: displayTitle,
        streamUrl: source.url,
        positionMs: currentPosMsRef.current,
        isPlaying: Boolean(videoRef.current && !videoRef.current.paused),
      });
      navigate(`/watch-party/${resp.roomCode}`, {
        state: { nickname: 'Web房主', initialRoom: resp.room },
      });
    } catch (err) {
      setRoomError(err instanceof Error ? err.message : '创建一起看房间失败');
    } finally {
      setCreatingRoom(false);
    }
  };

  const heatmap = heatmapQuery.data;
  const maxHeat = Math.max(1, heatmap?.maxCount ?? 1);

  return (
    <section>
      <header className="ks-page-header">
        <div>
          <h1 className="ks-page-title">{displayTitle}</h1>
          <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)', marginTop: 4 }}>
            剧集 ID：#{parsedEpisodeId}
            {bgmId ? (
              <>
                {' · '}
                <Link to={`/anime/${bgmId}`} style={{ color: 'var(--ks-primary)' }}>
                  返回番剧详情
                </Link>
              </>
            ) : null}
            {' · '}
            {onlineCount !== null ? `在线 ${onlineCount} 人` : `弹幕连接：${wsStatus}`}
            {' · '}
            已加载 {danmakuCount} 条弹幕
          </div>
        </div>
        <div className="ks-toolbar" style={{ marginBottom: 0 }}>
          <button
            type="button"
            className={`ks-chip${danmakuEnabled ? ' active' : ''}`}
            onClick={() => setDanmakuEnabled((prev) => !prev)}
          >
            {danmakuEnabled ? '弹幕：已开启' : '弹幕：已关闭'}
          </button>
          <button
            type="button"
            className="ks-btn"
            disabled={source.kind !== 'remote' || creatingRoom}
            title={
              source.kind === 'local'
                ? '本地视频文件无法建房，仅支持加入已有房间同步跟播'
                : '使用当前 HTTPS 直链发起一起看房间'
            }
            onClick={() => void handleCreateWatchPartyFromPlayer()}
          >
            {creatingRoom ? '建房中…' : '发起一起看'}
          </button>
        </div>
      </header>

      {localRefreshNotice ? (
        <div className="ks-notice ks-notice-warn" role="status" style={{ marginBottom: 12 }}>
          {localRefreshNotice}
        </div>
      ) : null}

      {source.kind === 'none' && pendingResumeDisplayMs ? (
        <div className="ks-notice" role="status" style={{ marginBottom: 12 }}>
          待续播进度：{formatMs(pendingResumeDisplayMs)}。请选择本地视频文件、粘贴 HTTPS 直链（MP4/WebM/CORS `.m3u8`）或点击加载后端演示流，视频就绪后将自动跳转至上次进度。
        </div>
      ) : null}

      {source.kind === 'local' ? (
        <div className="ks-notice" style={{ marginBottom: 12 }}>
          当前正在播放本地视频（{source.fileName}）。本地文件无法用于创建一起看房间（仅可加入已有房间同步跟播）。
        </div>
      ) : null}

      {mediaError ? (
        <div className="ks-notice ks-notice-error" role="alert" style={{ marginBottom: 12 }}>
          {mediaError}
        </div>
      ) : null}

      {roomError ? (
        <div className="ks-notice ks-notice-error" role="alert" style={{ marginBottom: 12 }}>
          {roomError}
        </div>
      ) : null}

      <div className="ks-player-stage" style={{ marginBottom: 12 }}>
        <video
          ref={videoRef}
          className="ks-player-video"
          playsInline
          controls
          onLoadedMetadata={applyPendingResume}
          onCanPlay={applyPendingResume}
          onTimeUpdate={(e) => {
            const v = e.currentTarget;
            currentPosMsRef.current = Math.round((v.currentTime || 0) * 1000);
            if (Number.isFinite(v.duration) && v.duration > 0) {
              currentDurationMsRef.current = Math.round(v.duration * 1000);
            }
          }}
          onPause={persistCurrentProgress}
          onError={handleVideoError}
        />
        <DanmakuCanvas
          videoRef={videoRef}
          schedulerRef={schedulerRef}
          enabled={danmakuEnabled}
          dataVersion={danmakuVersion}
        />
      </div>

      {/* 5s High-Energy Danmaku Heatmap */}
      <div style={{ marginBottom: 14 }}>
        {heatmapQuery.isError ? (
          <div className="ks-notice" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span>高能热力图加载失败（不影响视频播放）</span>
            <button type="button" className="ks-btn" onClick={() => void heatmapQuery.refetch()}>
              重试热力图
            </button>
          </div>
        ) : heatmap && heatmap.buckets.length > 0 ? (
          <div className="ks-heatmap" aria-label="5 秒高能弹幕热力图">
            {heatmap.buckets.map((count, idx) => {
              const targetSec = idx * (heatmap.windowSec || 5);
              const pct = Math.max(8, Math.round((count / maxHeat) * 100));
              return (
                <button
                  key={idx}
                  type="button"
                  className="ks-heatmap-bar"
                  style={{ height: `${pct}%` }}
                  aria-label={`跳转到 ${formatMs(targetSec * 1000)}（${count} 条弹幕）`}
                  onClick={() => {
                    if (videoRef.current) {
                      videoRef.current.currentTime = targetSec;
                      currentPosMsRef.current = targetSec * 1000;
                    }
                  }}
                />
              );
            })}
          </div>
        ) : null}
      </div>

      {/* Media Source Controls */}
      <div className="ks-panel" style={{ marginBottom: 14 }}>
        <h2 style={{ marginTop: 0, fontSize: 15 }}>选择浏览器合规视频源</h2>
        <div className="ks-toolbar">
          <label className="ks-btn" style={{ cursor: 'pointer' }}>
            选择本地视频文件
            <input
              type="file"
              accept="video/*"
              aria-label="选择本地视频文件"
              style={{ display: 'none' }}
              onChange={handleSelectLocalFile}
            />
          </label>
          <button type="button" className="ks-btn" onClick={handleLoadDemoStream}>
            加载后端演示流
          </button>
        </div>

        <form onSubmit={handleLoadDirectUrl} className="ks-toolbar" style={{ marginBottom: 0 }}>
          <input
            type="text"
            aria-label="HTTPS 视频直链输入框"
            className="ks-input"
            style={{ flex: 1, minWidth: 220 }}
            placeholder="输入无防盗链 HTTPS MP4 / WebM 或允许 CORS 的 .m3u8 直链"
            value={urlInput}
            onChange={(e) => setUrlInput(e.target.value)}
          />
          <button type="submit" className="ks-btn ks-btn-primary">
            加载直链
          </button>
        </form>
      </div>

      {/* Danmaku Send & Status Panel */}
      <div className="ks-panel">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
          <h2 style={{ margin: 0, fontSize: 15 }}>实时弹幕</h2>
          {danmakuQuery.isError ? (
            <button type="button" className="ks-btn" onClick={() => void danmakuQuery.refetch()}>
              重试加载弹幕
            </button>
          ) : null}
        </div>

        {danmakuQuery.isError ? (
          <div className="ks-notice ks-notice-warn" role="status" style={{ marginBottom: 10 }}>
            历史弹幕拉取失败（不影响本地视频继续播放），可点击右上角重试。
          </div>
        ) : null}

        {wsStatus === 'disconnected' ? (
          <div className="ks-notice" role="status" style={{ marginBottom: 10 }}>
            实时弹幕连接已断开，本地视频可继续播放，系统正在尝试重连。
          </div>
        ) : null}

        <form onSubmit={(e) => void handleSendDanmaku(e)} className="ks-toolbar" style={{ marginBottom: 8 }}>
          <select
            aria-label="弹幕模式"
            className="ks-select"
            value={danmakuMode}
            onChange={(e) => setDanmakuMode(Number(e.target.value) as DanmakuMode)}
          >
            <option value={1}>滚动</option>
            <option value={2}>顶部</option>
            <option value={3}>底部</option>
          </select>
          <input
            type="text"
            aria-label="发送弹幕输入框"
            className="ks-input"
            style={{ flex: 1, minWidth: 180 }}
            placeholder="发一条友善的弹幕…"
            maxLength={120}
            value={danmakuInput}
            onChange={(e) => setDanmakuInput(e.target.value)}
          />
          <button type="submit" className="ks-btn ks-btn-primary" disabled={sendingDanmaku}>
            {sendingDanmaku ? '发送中…' : '发送弹幕'}
          </button>
        </form>

        {danmakuSendError ? (
          <div className="ks-notice ks-notice-error" role="alert">
            {danmakuSendError}
          </div>
        ) : null}
      </div>
    </section>
  );
}
