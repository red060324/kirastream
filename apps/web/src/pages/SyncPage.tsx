import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useAppServices } from '../context/AppServicesContext';
import { decodeEpisodeContext } from '../domain/episodeIdentity';
import {
  clearCloudProfileId,
  generateHighEntropyProfileId,
  loadLocalWatchHistory,
  loadSavedCloudProfileId,
  saveCloudProfileId,
} from '../domain/progressSync';

function formatDuration(ms: number): string {
  const sec = Math.max(0, Math.floor(ms / 1000));
  const min = Math.floor(sec / 60);
  const rem = sec % 60;
  return `${String(min).padStart(2, '0')}:${String(rem).padStart(2, '0')}`;
}

export function SyncPage() {
  const { apiClient, localStorage: storage } = useAppServices();

  const [cloudProfileId, setCloudProfileId] = useState<string | null>(() =>
    loadSavedCloudProfileId(storage),
  );
  const [profileInput, setProfileInput] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);

  const localHistory = loadLocalWatchHistory(storage);

  const cloudHistoryQuery = useQuery({
    queryKey: ['sync-history', cloudProfileId],
    enabled: cloudProfileId !== null,
    queryFn: ({ signal }) => apiClient.listWatchHistory(cloudProfileId!, 30, signal),
  });

  const handleBindSubmit = (event: FormEvent) => {
    event.preventDefault();
    const res = saveCloudProfileId(storage, profileInput);
    if (!res.valid) {
      setValidationError(res.reason);
      setStatusMessage(null);
      return;
    }
    setValidationError(null);
    setCloudProfileId(res.profileId);
    setProfileInput('');
    setStatusMessage('已启用云端跨端进度同步，本地观看记录保持完整。');
  };

  const handleGenerate = () => {
    const generated = generateHighEntropyProfileId();
    const res = saveCloudProfileId(storage, generated);
    if (res.valid) {
      setValidationError(null);
      setCloudProfileId(res.profileId);
      setStatusMessage('已生成高熵独立同步 ID 并启用云同步（可在 Android / 桌面端输入同一 ID 互通进度）。');
    }
  };

  const handleUnbind = () => {
    clearCloudProfileId(storage);
    setCloudProfileId(null);
    setValidationError(null);
    setStatusMessage('已关闭云同步并切回纯本地模式，本地与云端已有进度均不会被删除。');
  };

  const handleCopyProfileId = async () => {
    if (!cloudProfileId) return;
    try {
      await navigator.clipboard?.writeText(cloudProfileId);
      setStatusMessage('已复制当前同步 ID。');
    } catch {
      setStatusMessage('当前浏览器不支持自动剪贴板，请手动选中上方同步 ID 复制。');
    }
  };

  return (
    <section>
      <header className="ks-page-header">
        <h1 className="ks-page-title">跨端同步与观看历史</h1>
        <span className="ks-chip">{cloudProfileId ? '云同步已开启' : '纯本地模式'}</span>
      </header>

      <div className="ks-panel" style={{ marginBottom: 18 }}>
        <h2 style={{ marginTop: 0, fontSize: 16 }}>同步 ID 设置</h2>
        <div className="ks-notice ks-notice-warn" style={{ marginBottom: 12 }}>
          安全提示：跨端同步接口无密码鉴权，同步 ID 即为共享标识，请勿使用易猜测短词；禁止使用空值、公共 &quot;default&quot; 或通配符 &quot;*&quot;。默认纯本地记录不上传云端。
        </div>

        {cloudProfileId ? (
          <div style={{ marginBottom: 14 }}>
            <div style={{ fontSize: 13, color: 'var(--ks-text-secondary)', marginBottom: 6 }}>
              当前云同步 ID（严禁泄漏至分享链接）：
            </div>
            <div className="ks-toolbar" style={{ marginBottom: 0 }}>
              <code
                data-testid="active-profile-id"
                style={{
                  padding: '6px 10px',
                  borderRadius: 'var(--ks-radius-sm)',
                  background: 'var(--ks-surface-subtle)',
                  border: '1px solid var(--ks-border)',
                  fontSize: 14,
                }}
              >
                {cloudProfileId}
              </code>
              <button type="button" className="ks-btn" onClick={() => void handleCopyProfileId()}>
                复制同步 ID
              </button>
              <button type="button" className="ks-btn ks-btn-danger" onClick={handleUnbind}>
                关闭云同步（解绑）
              </button>
            </div>
          </div>
        ) : null}

        <form onSubmit={handleBindSubmit} className="ks-toolbar" style={{ marginBottom: 8 }}>
          <input
            type="text"
            aria-label="跨端同步 ID 输入框"
            className="ks-input"
            style={{ flex: 1, minWidth: 220 }}
            placeholder="输入与 Android / 桌面端一致的同步 ID（3–64 位字母数字下划线短横线）"
            value={profileInput}
            onChange={(e) => setProfileInput(e.target.value)}
          />
          <button type="submit" className="ks-btn ks-btn-primary">
            {cloudProfileId ? '切换同步 ID' : '开启云同步'}
          </button>
          <button type="button" className="ks-btn" onClick={handleGenerate}>
            一键生成高熵同步 ID
          </button>
        </form>

        {validationError ? (
          <div className="ks-notice ks-notice-error" role="alert">
            {validationError}
          </div>
        ) : null}
        {statusMessage ? (
          <div className="ks-notice" role="status" style={{ marginTop: 8 }}>
            {statusMessage}
          </div>
        ) : null}
      </div>

      {/* Cloud History (ONLY rendered & fetched when cloudProfileId is explicitly active) */}
      {cloudProfileId ? (
        <div className="ks-panel" style={{ marginBottom: 18 }}>
          <h2 style={{ marginTop: 0, fontSize: 16 }}>云端同步历史</h2>
          {cloudHistoryQuery.isLoading ? (
            <div className="ks-empty">正在拉取云端观看历史…</div>
          ) : cloudHistoryQuery.isError ? (
            <div role="alert">
              <p>云端同步历史加载失败，请稍后重试。</p>
              <button
                type="button"
                className="ks-btn ks-btn-primary"
                onClick={() => void cloudHistoryQuery.refetch()}
              >
                重试
              </button>
            </div>
          ) : (cloudHistoryQuery.data?.items ?? []).length === 0 ? (
            <div className="ks-empty">当前同步 ID 下暂无云端观看记录。</div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {(cloudHistoryQuery.data?.items ?? []).map((item) => {
                const ctx = decodeEpisodeContext(item.episodeId);
                const watchHref =
                  ctx.bgmId !== null
                    ? `/watch/${item.episodeId}?bgmId=${ctx.bgmId}&resumeMs=${item.positionMs}`
                    : `/watch/${item.episodeId}?resumeMs=${item.positionMs}`;
                return (
                  <div
                    key={`${item.episodeId}-${item.version}`}
                    style={{
                      display: 'flex',
                      flexWrap: 'wrap',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      gap: 12,
                      padding: '10px 12px',
                      border: '1px solid var(--ks-border)',
                      borderRadius: 'var(--ks-radius-sm)',
                    }}
                  >
                    <div>
                      <div style={{ fontWeight: 600, fontSize: 14 }}>
                        {ctx.tier === 'regular'
                          ? `番剧 #${ctx.bgmId} · 第 ${ctx.epNumber} 话`
                          : ctx.tier === 'bgm_episode'
                            ? `番剧 #${ctx.bgmId} · 分集 #${ctx.bgmEpId}`
                            : `剧集 #${item.episodeId}`}
                      </div>
                      <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                        进度 {formatDuration(item.positionMs)}
                        {item.durationMs > 0 ? ` / ${formatDuration(item.durationMs)}` : ''} · 设备：
                        {item.deviceName || '未知设备'} · 更新于 {item.updatedAt}
                      </div>
                    </div>
                    <div className="ks-toolbar" style={{ marginBottom: 0 }}>
                      {ctx.bgmId !== null ? (
                        <Link to={`/anime/${ctx.bgmId}`} className="ks-btn">
                          查看详情
                        </Link>
                      ) : null}
                      <Link to={watchHref} className="ks-btn ks-btn-primary">
                        继续观看
                      </Link>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      ) : null}

      {/* Local Watch History (always visible, zero network calls) */}
      <div className="ks-panel">
        <h2 style={{ marginTop: 0, fontSize: 16 }}>本地观看历史</h2>
        {localHistory.length === 0 ? (
          <div className="ks-empty">暂无本地观看记录。在放映室播放视频后将自动保存进度。</div>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            {localHistory.map((item) => {
              const ctx = decodeEpisodeContext(item.episodeId);
              const resolvedBgmId = item.bgmId ?? ctx.bgmId;
              const watchHref =
                resolvedBgmId !== null
                  ? `/watch/${item.episodeId}?bgmId=${resolvedBgmId}&resumeMs=${item.positionMs}`
                  : `/watch/${item.episodeId}?resumeMs=${item.positionMs}`;
              return (
                <div
                  key={item.episodeId}
                  style={{
                    display: 'flex',
                    flexWrap: 'wrap',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    gap: 12,
                    padding: '10px 12px',
                    border: '1px solid var(--ks-border)',
                    borderRadius: 'var(--ks-radius-sm)',
                  }}
                >
                  <div>
                    <div style={{ fontWeight: 600, fontSize: 14 }}>
                      {item.title || (resolvedBgmId ? `番剧 #${resolvedBgmId}` : `剧集 #${item.episodeId}`)}
                    </div>
                    <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                      进度 {formatDuration(item.positionMs)}
                      {item.durationMs > 0 ? ` / ${formatDuration(item.durationMs)}` : ''} · 仅本地存储
                    </div>
                  </div>
                  <div className="ks-toolbar" style={{ marginBottom: 0 }}>
                    {resolvedBgmId !== null ? (
                      <Link to={`/anime/${resolvedBgmId}`} className="ks-btn">
                        查看详情
                      </Link>
                    ) : null}
                    <Link to={watchHref} className="ks-btn ks-btn-primary">
                      继续观看
                    </Link>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </section>
  );
}
