import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Calendar,
  Search,
  PlayCircle,
  Star,
  ExternalLink,
  ArrowLeft,
  Sparkles,
} from 'lucide-react';
import type { AnimeSummary } from '@kirastream/shared-types';
import { catalogApi } from './api/client';
import { useAppStore } from './store/useAppStore';
import { formatRating, pickDayItems } from './utils/calendar';
import { VideoPlayer } from './components/VideoPlayer';

const DEMO_FALLBACK_URL =
  'https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4';

const WEEKDAYS = [
  { id: 1, label: '周一' },
  { id: 2, label: '周二' },
  { id: 3, label: '周三' },
  { id: 4, label: '周四' },
  { id: 5, label: '周五' },
  { id: 6, label: '周六' },
  { id: 7, label: '周日' },
];

export function App() {
  const {
    activeTab,
    selectedWeekday,
    selectedBgmId,
    activeStreamUrl,
    activeStreamTitle,
    setActiveTab,
    setSelectedWeekday,
    openAnimeDetail,
    closeAnimeDetail,
    playStream,
  } = useAppStore();

  const [searchInput, setSearchInput] = useState('');
  const [submittedQuery, setSubmittedQuery] = useState('');

  const calendarQuery = useQuery({
    queryKey: ['catalog', 'calendar'],
    queryFn: catalogApi.getCalendar,
    staleTime: 5 * 60 * 1000,
  });

  const detailQuery = useQuery({
    queryKey: ['catalog', 'detail', selectedBgmId],
    queryFn: () => catalogApi.getAnimeDetail(selectedBgmId as number),
    enabled: selectedBgmId !== null,
  });

  const searchQuery = useQuery({
    queryKey: ['catalog', 'search', submittedQuery],
    queryFn: () => catalogApi.searchAnimes(submittedQuery),
    enabled: submittedQuery.trim().length > 0,
  });

  const handleOpenExternal = (url: string) => {
    if (window.kirastream) {
      void window.kirastream.openExternal(url);
    } else {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  };

  const renderCard = (anime: AnimeSummary) => (
    <button
      key={anime.bgmId}
      type="button"
      className="anime-card"
      onClick={() => openAnimeDetail(anime.bgmId)}
    >
      <div className="anime-cover-wrap">
        {anime.coverUrl ? (
          <img className="anime-cover" src={anime.coverUrl} alt={anime.titleCn} loading="lazy" />
        ) : (
          <div className="anime-cover-placeholder">No Cover</div>
        )}
        <span className="rating-pill">
          <Star size={12} /> {formatRating(anime.rating)}
        </span>
      </div>
      <div className="anime-meta">
        <div className="anime-title">{anime.titleCn || anime.title}</div>
        <div className="anime-sub">{anime.title}</div>
      </div>
    </button>
  );

  return (
    <div className="app-layout">
      <aside className="sidebar">
        <div className="brand">
          <Sparkles size={20} className="brand-icon" />
          <span>KiraStream</span>
        </div>

        <nav className="nav-list">
          <button
            type="button"
            className={`nav-item ${activeTab === 'calendar' && !selectedBgmId ? 'active' : ''}`}
            onClick={() => setActiveTab('calendar')}
          >
            <Calendar size={18} /> 每日放送
          </button>
          <button
            type="button"
            className={`nav-item ${activeTab === 'search' && !selectedBgmId ? 'active' : ''}`}
            onClick={() => setActiveTab('search')}
          >
            <Search size={18} /> 搜索发现
          </button>
          <button
            type="button"
            className={`nav-item ${activeTab === 'theater' && !selectedBgmId ? 'active' : ''}`}
            onClick={() =>
              playStream(
                activeStreamUrl || DEMO_FALLBACK_URL,
                activeStreamTitle || 'Big Buck Bunny (CC 开源 1080P 演示流)',
              )
            }
          >
            <PlayCircle size={18} /> 演示放映室
          </button>
        </nav>

        <div className="sidebar-footer">
          <span className="status-dot" /> Phase 1 · Go + Electron
        </div>
      </aside>

      <main className="main-content">
        {selectedBgmId !== null ? (
          <section className="detail-view">
            <button type="button" className="back-btn" onClick={closeAnimeDetail}>
              <ArrowLeft size={16} /> 返回列表
            </button>

            {detailQuery.isLoading && <div className="state-box">正在加载番剧详情...</div>}
            {detailQuery.isError && (
              <div className="state-box error">
                加载失败：{(detailQuery.error as Error).message}
              </div>
            )}

            {detailQuery.data && (
              <div className="detail-card">
                <div className="detail-hero">
                  {detailQuery.data.anime.coverUrl && (
                    <img
                      className="detail-poster"
                      src={detailQuery.data.anime.coverUrl}
                      alt={detailQuery.data.anime.titleCn}
                    />
                  )}
                  <div className="detail-info">
                    <h1>{detailQuery.data.anime.titleCn}</h1>
                    <p className="detail-orig">{detailQuery.data.anime.title}</p>
                    <div className="tag-row">
                      <span className="badge badge-accent">
                        <Star size={12} /> {formatRating(detailQuery.data.anime.rating)}
                      </span>
                      {detailQuery.data.tags.map((tag) => (
                        <span key={tag} className="badge">
                          {tag}
                        </span>
                      ))}
                    </div>
                    <p className="detail-summary">
                      {detailQuery.data.summary || '暂无简介'}
                    </p>
                    <div className="action-row">
                      <button
                        type="button"
                        className="btn-primary"
                        onClick={() =>
                          playStream(
                            detailQuery.data.demoStreamUrl,
                            `${detailQuery.data.anime.titleCn} · 演示播放`,
                          )
                        }
                      >
                        <PlayCircle size={16} /> 立即播放演示源
                      </button>
                      {detailQuery.data.officialSites.map((s) => (
                        <button
                          key={s.url}
                          type="button"
                          className="btn-secondary"
                          onClick={() => handleOpenExternal(s.url)}
                        >
                          <ExternalLink size={14} /> {s.site}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>

                {detailQuery.data.episodes.length > 0 && (
                  <div className="episodes-section">
                    <h3>分集列表 ({detailQuery.data.episodes.length})</h3>
                    <div className="episodes-grid">
                      {detailQuery.data.episodes.map((ep) => (
                        <button
                          key={ep.bgmEpId}
                          type="button"
                          className="episode-pill"
                          onClick={() =>
                            playStream(
                              detailQuery.data.demoStreamUrl,
                              `${detailQuery.data.anime.titleCn} 第 ${ep.epNumber} 话`,
                            )
                          }
                        >
                          第 {ep.epNumber} 话
                        </button>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            )}
          </section>
        ) : activeTab === 'calendar' ? (
          <section>
            <header className="page-header">
              <div>
                <h1>每日新番放送</h1>
                <p className="page-sub">数据实时同步自 Bangumi Open API（Go Singleflight 缓存加速）</p>
              </div>
              <div className="weekday-tabs">
                {WEEKDAYS.map((w) => (
                  <button
                    key={w.id}
                    type="button"
                    className={`weekday-tab ${selectedWeekday === w.id ? 'active' : ''}`}
                    onClick={() => setSelectedWeekday(w.id)}
                  >
                    {w.label}
                  </button>
                ))}
              </div>
            </header>

            {calendarQuery.isLoading && <div className="state-box">正在从 Go 后端获取当季新番...</div>}
            {calendarQuery.isError && (
              <div className="state-box error">
                无法连接后端 API（请确认 Go 服务运行在 127.0.0.1:8080）：
                {(calendarQuery.error as Error).message}
              </div>
            )}
            {calendarQuery.data && (
              <div className="anime-grid">
                {pickDayItems(calendarQuery.data.days, selectedWeekday).map(renderCard)}
              </div>
            )}
          </section>
        ) : activeTab === 'search' ? (
          <section>
            <header className="page-header">
              <h1>搜索番剧</h1>
            </header>
            <form
              className="search-bar"
              onSubmit={(e) => {
                e.preventDefault();
                setSubmittedQuery(searchInput.trim());
              }}
            >
              <input
                type="text"
                value={searchInput}
                onChange={(e) => setSearchInput(e.target.value)}
                placeholder="输入番剧中文或日文关键词，例如：芙莉莲、孤独摇滚..."
              />
              <button type="submit" className="btn-primary">
                搜索
              </button>
            </form>

            {searchQuery.isLoading && <div className="state-box">搜索中...</div>}
            {searchQuery.isError && (
              <div className="state-box error">{(searchQuery.error as Error).message}</div>
            )}
            {searchQuery.data && (
              <div className="anime-grid">{searchQuery.data.items.map(renderCard)}</div>
            )}
          </section>
        ) : (
          <VideoPlayer
            src={activeStreamUrl || DEMO_FALLBACK_URL}
            title={activeStreamTitle || 'Big Buck Bunny (CC 开源 1080P 演示流)'}
          />
        )}
      </main>
    </div>
  );
}
