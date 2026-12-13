import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Activity, ShieldAlert, RefreshCw, Trash2, Plus, Radio, History } from 'lucide-react';
import { adminApi } from './api/adminApi';
import { formatPlaybackTime, normalizeFilterWord } from './utils/admin';

export function App() {
  const qc = useQueryClient();
  const [newWord, setNewWord] = useState('');
  const [wordError, setWordError] = useState<string | null>(null);
  const [syncMessage, setSyncMessage] = useState<string | null>(null);

  const overviewQuery = useQuery({
    queryKey: ['admin', 'overview'],
    queryFn: adminApi.getOverview,
    refetchInterval: 5_000,
  });

  const wordsQuery = useQuery({
    queryKey: ['admin', 'filter-words'],
    queryFn: adminApi.getFilterWords,
  });

  const historyQuery = useQuery({
    queryKey: ['admin', 'watch-history'],
    queryFn: adminApi.getWatchHistory,
    refetchInterval: 10_000,
  });

  const aiIndexQuery = useQuery({
    queryKey: ['admin', 'ai-index'],
    queryFn: adminApi.getAiIndexStatus,
    refetchInterval: 15_000,
  });

  const reindexMut = useMutation({
    mutationFn: adminApi.triggerAiReindex,
    onSuccess: (res) => {
      setSyncMessage(`AI 向量索引重建完成：${res.indexedCount} 部番剧 (${res.mode} / ${res.model})`);
      void qc.invalidateQueries({ queryKey: ['admin', 'ai-index'] });
    },
    onError: (err: Error) => setSyncMessage(`索引重建失败：${err.message}`),
  });

  const addWordMut = useMutation({
    mutationFn: adminApi.addFilterWord,
    onSuccess: () => {
      setNewWord('');
      setWordError(null);
      void qc.invalidateQueries({ queryKey: ['admin'] });
    },
    onError: (err: Error) => setWordError(err.message),
  });

  const removeWordMut = useMutation({
    mutationFn: adminApi.removeFilterWord,
    onSuccess: () => void qc.invalidateQueries({ queryKey: ['admin'] }),
  });

  const syncMut = useMutation({
    mutationFn: adminApi.triggerBangumiSync,
    onSuccess: (res) => {
      setSyncMessage(`同步成功：${res.syncedCount} 部新番 (${res.syncedAt})`);
      void qc.invalidateQueries({ queryKey: ['admin', 'overview'] });
    },
    onError: (err: Error) => setSyncMessage(`同步失败：${err.message}`),
  });

  return (
    <div className="admin-container">
      <header className="admin-header">
        <div>
          <h1 className="admin-title">
            <Activity size={22} /> KiraStream 运营治理控制台
          </h1>
          <p className="admin-sub">
            Go 后端实时监控 · AC 自动机违禁词无锁热更新 · 多端播放同步审计
          </p>
        </div>
        <button
          type="button"
          className="btn-primary"
          disabled={syncMut.isPending}
          onClick={() => syncMut.mutate()}
        >
          <RefreshCw size={15} /> {syncMut.isPending ? '同步中...' : '手动同步 Bangumi 新番'}
        </button>
      </header>

      {syncMessage && <div className="banner">{syncMessage}</div>}

      <section className="kpi-grid">
        <div className="kpi-card">
          <div className="kpi-label"><Radio size={14} /> 活跃弹幕房间</div>
          <div className="kpi-value">{overviewQuery.data?.activeRooms ?? '-'}</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">WS 在线连接数</div>
          <div className="kpi-value">{overviewQuery.data?.onlineConnections ?? '-'}</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">自研弹幕总数</div>
          <div className="kpi-value">{overviewQuery.data?.totalDanmakus ?? '-'}</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label"><ShieldAlert size={14} /> AC 违禁词库</div>
          <div className="kpi-value">{overviewQuery.data?.filterWordCount ?? '-'}</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">AI 语义索引条目</div>
          <div className="kpi-value">{aiIndexQuery.data?.indexedCount ?? '-'}</div>
        </div>
      </section>

      <section className="panel">
        <div className="admin-header">
          <div>
            <h2>AI 语义检索索引 (Hybrid RAG / pgvector)</h2>
            <p className="panel-desc">
              当前模式：{aiIndexQuery.data?.mode ?? '-'} · 模型：{aiIndexQuery.data?.model ?? '-'}
            </p>
          </div>
          <button
            type="button"
            className="btn-primary"
            disabled={reindexMut.isPending}
            onClick={() => reindexMut.mutate()}
          >
            <RefreshCw size={15} /> {reindexMut.isPending ? '重建中...' : '一键重建向量索引'}
          </button>
        </div>
      </section>

      <section className="panel">
        <h2>AC 自动机敏感词库（原子无锁热更新）</h2>
        <p className="panel-desc">
          新增或移除词条后，Go 后端立即重建不可变 AC 自动机并通过 atomic.Pointer 零停机切换，正在观看的 Android 端下一条弹幕即刻生效。
        </p>

        <form
          className="word-form"
          onSubmit={(e) => {
            e.preventDefault();
            const normalized = normalizeFilterWord(newWord);
            if (!normalized) {
              setWordError('请输入 1~32 字的有效敏感词');
              return;
            }
            addWordMut.mutate(normalized);
          }}
        >
          <input
            type="text"
            value={newWord}
            onChange={(e) => {
              setNewWord(e.target.value);
              setWordError(null);
            }}
            placeholder="输入新增敏感词（如：剧透词 / 广告词）..."
          />
          <button type="submit" className="btn-primary" disabled={addWordMut.isPending}>
            <Plus size={15} /> 热添加
          </button>
        </form>

        {wordError && <div className="error-text">{wordError}</div>}

        <div className="word-chips">
          {(wordsQuery.data?.words ?? []).map((word) => (
            <span key={word} className="word-chip">
              {word}
              <button
                type="button"
                className="chip-del"
                aria-label={`删除 ${word}`}
                onClick={() => removeWordMut.mutate(word)}
              >
                <Trash2 size={12} />
              </button>
            </span>
          ))}
        </div>
      </section>

      <section className="panel">
        <h2><History size={18} /> 多端播放进度同步流水（CAS 乐观锁）</h2>
        <table className="history-table">
          <thead>
            <tr>
              <th>Profile</th>
              <th>剧集 ID</th>
              <th>同步进度</th>
              <th>设备来源</th>
              <th>CAS Version</th>
            </tr>
          </thead>
          <tbody>
            {(historyQuery.data?.items ?? []).length === 0 ? (
              <tr>
                <td colSpan={5} className="empty-row">
                  暂无多端同步记录（在 Android 端播放视频 10 秒后将自动上报）
                </td>
              </tr>
            ) : (
              (historyQuery.data?.items ?? []).map((row) => (
                <tr key={`${row.profileId}-${row.episodeId}`}>
                  <td>{row.profileId}</td>
                  <td>#{row.episodeId}</td>
                  <td>{formatPlaybackTime(row.positionMs)}</td>
                  <td>{row.deviceName}</td>
                  <td>v{row.version}</td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </section>
    </div>
  );
}
