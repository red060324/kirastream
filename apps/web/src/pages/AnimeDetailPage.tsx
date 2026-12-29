import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ExternalLink } from 'lucide-react';
import { useAppServices } from '../context/AppServicesContext';
import { CoverImage } from '../components/CoverImage';
import { resolveCatalogEpisodeKey } from '../domain/episodeIdentity';
import { formatTagQuery } from '../domain/searchQuery';
import { sanitizeHttpUrl } from '../domain/urlSafety';

type DetailTab = 'overview' | 'episodes' | 'relations' | 'characters';

export function AnimeDetailPage() {
  const { bgmId: rawBgmId } = useParams<{ bgmId: string }>();
  const navigate = useNavigate();
  const { apiClient } = useAppServices();

  const parsedBgmId = rawBgmId && /^\d+$/.test(rawBgmId) ? Number.parseInt(rawBgmId, 10) : NaN;
  const isValidId = Number.isSafeInteger(parsedBgmId) && parsedBgmId > 0;

  const [activeTab, setActiveTab] = useState<DetailTab>('overview');
  const [charactersRequested, setCharactersRequested] = useState(false);

  useEffect(() => {
    setActiveTab('overview');
    setCharactersRequested(false);
  }, [parsedBgmId]);

  const detailQuery = useQuery({
    queryKey: ['anime-detail', parsedBgmId],
    enabled: isValidId,
    queryFn: ({ signal }) => apiClient.getAnimeDetail(parsedBgmId, signal),
  });

  const relationsQuery = useQuery({
    queryKey: ['anime-relations', parsedBgmId],
    enabled: isValidId && activeTab === 'relations',
    queryFn: ({ signal }) => apiClient.getAnimeRelations(parsedBgmId, signal),
  });

  const charactersQuery = useQuery({
    queryKey: ['anime-characters', parsedBgmId],
    enabled: isValidId && (activeTab === 'characters' || charactersRequested),
    queryFn: ({ signal }) => apiClient.getAnimeCharacters(parsedBgmId, signal),
  });

  if (!isValidId) {
    return (
      <section className="ks-panel" role="alert">
        <h1 className="ks-page-title">番剧编号无效</h1>
        <p style={{ color: 'var(--ks-text-secondary)' }}>
          路径参数「{rawBgmId ?? ''}」不是合法的 Bangumi 番剧 ID。
        </p>
        <Link to="/" className="ks-btn ks-btn-primary">
          返回首页
        </Link>
      </section>
    );
  }

  if (detailQuery.isLoading) {
    return <div className="ks-empty">正在加载番剧详情…</div>;
  }

  if (detailQuery.isError || !detailQuery.data) {
    return (
      <section className="ks-panel" role="alert">
        <h1 className="ks-page-title">无法加载番剧详情</h1>
        <p style={{ color: 'var(--ks-text-secondary)' }}>
          {detailQuery.error instanceof Error ? detailQuery.error.message : '番剧不存在或服务暂不可用'}
        </p>
        <div className="ks-toolbar">
          <button
            type="button"
            className="ks-btn ks-btn-primary"
            onClick={() => void detailQuery.refetch()}
          >
            重试
          </button>
          <Link to="/" className="ks-btn">
            返回首页
          </Link>
        </div>
      </section>
    );
  }

  const detail = detailQuery.data;
  const displayTitle = detail.anime.titleCn || detail.anime.title;
  const safeSites = detail.officialSites
    .map((s) => ({ site: s.site, safeUrl: sanitizeHttpUrl(s.url) }))
    .filter((s): s is { site: string; safeUrl: string } => s.safeUrl !== null);

  const animeRelations = (relationsQuery.data?.items ?? []).filter((r) => r.kind === 'anime');
  const musicRelations = (relationsQuery.data?.items ?? []).filter((r) => r.kind === 'music');

  return (
    <section>
      <div className="ks-detail-hero">
        <CoverImage rawUrl={detail.anime.coverUrl} alt={displayTitle} variant={800} />
        <div>
          <h1 className="ks-page-title" style={{ marginBottom: 6 }}>
            {displayTitle}
          </h1>
          {detail.anime.title && detail.anime.title !== displayTitle ? (
            <p style={{ margin: '0 0 8px', fontSize: 14, color: 'var(--ks-text-secondary)' }}>
              {detail.anime.title}
            </p>
          ) : null}
          {detail.aliases && detail.aliases.length > 0 ? (
            <p style={{ margin: '0 0 10px', fontSize: 13, color: 'var(--ks-text-secondary)' }}>
              别名：{detail.aliases.join(' / ')}
            </p>
          ) : null}
          <div className="ks-toolbar" style={{ marginBottom: 12 }}>
            {detail.anime.rating > 0 ? (
              <span className="ks-chip">
                ★ {detail.anime.rating.toFixed(1)}（{detail.anime.ratingCount} 人评分）
              </span>
            ) : null}
            {detail.anime.airDate ? <span className="ks-chip">开播：{detail.anime.airDate}</span> : null}
            <span className="ks-chip">共 {detail.episodes.length} 集</span>
          </div>
          {safeSites.length > 0 ? (
            <div className="ks-toolbar">
              {safeSites.map((s) => (
                <a
                  key={`${s.site}-${s.safeUrl}`}
                  href={s.safeUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="ks-btn"
                >
                  <ExternalLink size={14} aria-hidden="true" />
                  <span>{s.site}</span>
                </a>
              ))}
            </div>
          ) : null}
        </div>
      </div>

      <div className="ks-toolbar" role="tablist" aria-label="详情分区">
        {(
          [
            ['overview', '概览'],
            ['episodes', `选集（${detail.episodes.length}）`],
            ['relations', '关联'],
            ['characters', '角色'],
          ] as const
        ).map(([tabId, label]) => (
          <button
            key={tabId}
            type="button"
            role="tab"
            aria-selected={activeTab === tabId}
            className={`ks-chip${activeTab === tabId ? ' active' : ''}`}
            onClick={() => {
              setActiveTab(tabId);
              if (tabId === 'characters') {
                setCharactersRequested(true);
              }
            }}
          >
            {label}
          </button>
        ))}
      </div>

      {activeTab === 'overview' ? (
        <div className="ks-panel">
          <h2 style={{ marginTop: 0, fontSize: 16 }}>简介</h2>
          <p style={{ whiteSpace: 'pre-wrap', color: 'var(--ks-text-secondary)' }}>
            {detail.summary || '暂无简介'}
          </p>
          <h2 style={{ fontSize: 16 }}>标签</h2>
          {detail.tags.length > 0 ? (
            <div className="ks-toolbar">
              {detail.tags.map((tag) => (
                <button
                  key={tag}
                  type="button"
                  className="ks-chip"
                  onClick={() =>
                    navigate(`/search?q=${encodeURIComponent(formatTagQuery(tag))}`)
                  }
                >
                  #{tag}
                </button>
              ))}
            </div>
          ) : (
            <p style={{ fontSize: 13, color: 'var(--ks-text-secondary)' }}>暂无标签</p>
          )}
        </div>
      ) : null}

      {activeTab === 'episodes' ? (
        <div className="ks-panel">
          {detail.episodes.length === 0 ? (
            <div className="ks-empty">暂无分集信息</div>
          ) : (
            <div className="ks-episode-grid">
              {detail.episodes.map((ep, idx) => {
                const episodeId = resolveCatalogEpisodeKey(parsedBgmId, ep, idx, detail.episodes);
                const epTitle = ep.titleCn || ep.title || `第 ${ep.epNumber} 话`;
                return (
                  <button
                    key={`${ep.bgmEpId}-${idx}`}
                    type="button"
                    className="ks-episode-btn"
                    onClick={() =>
                      navigate(`/watch/${episodeId}?bgmId=${parsedBgmId}`, {
                        state: {
                          demoStreamUrl: detail.demoStreamUrl,
                          animeTitle: displayTitle,
                          episodeTitle: epTitle,
                        },
                      })
                    }
                  >
                    <strong style={{ fontSize: 14 }}>第 {ep.epNumber} 话</strong>
                    <span style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                      {epTitle}
                    </span>
                  </button>
                );
              })}
            </div>
          )}
        </div>
      ) : null}

      {activeTab === 'relations' ? (
        <div className="ks-panel">
          {relationsQuery.isLoading ? (
            <div className="ks-empty">正在加载关联条目…</div>
          ) : relationsQuery.isError ? (
            <div role="alert">
              <p>关联条目加载失败，请重试。</p>
              <button
                type="button"
                className="ks-btn ks-btn-primary"
                onClick={() => void relationsQuery.refetch()}
              >
                重试
              </button>
            </div>
          ) : animeRelations.length === 0 && musicRelations.length === 0 ? (
            <div className="ks-empty">暂无关联番剧或原声音乐</div>
          ) : (
            <>
              {animeRelations.length > 0 ? (
                <div style={{ marginBottom: 20 }}>
                  <h2 style={{ marginTop: 0, fontSize: 16 }}>关联番剧</h2>
                  <div className="ks-grid">
                    {animeRelations.map((rel) => (
                      <Link key={rel.bgmId} to={`/anime/${rel.bgmId}`} className="ks-card">
                        <CoverImage
                          rawUrl={rel.coverUrl}
                          alt={rel.titleCn || rel.title}
                          variant={400}
                        />
                        <strong className="ks-card-title">{rel.titleCn || rel.title}</strong>
                        <span className="ks-card-meta">{rel.relation}</span>
                      </Link>
                    ))}
                  </div>
                </div>
              ) : null}

              {musicRelations.length > 0 ? (
                <div>
                  <h2 style={{ fontSize: 16 }}>原声音乐（OP / ED / OST）</h2>
                  <div className="ks-notice" style={{ marginBottom: 12 }}>
                    浏览器暂不支持第三方音源直连，请使用 Android / 桌面 / iOS 原生端试听。
                  </div>
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                    {musicRelations.map((m) => (
                      <div
                        key={m.bgmId}
                        style={{
                          display: 'flex',
                          justifyContent: 'space-between',
                          gap: 12,
                          padding: '10px 12px',
                          border: '1px solid var(--ks-border)',
                          borderRadius: 'var(--ks-radius-sm)',
                        }}
                      >
                        <div>
                          <div style={{ fontWeight: 600, fontSize: 14 }}>
                            {m.titleCn || m.title}
                          </div>
                          <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                            {m.relation}
                          </div>
                        </div>
                        <span style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                          原生端可试听
                        </span>
                      </div>
                    ))}
                  </div>
                </div>
              ) : null}
            </>
          )}
        </div>
      ) : null}

      {activeTab === 'characters' ? (
        <div className="ks-panel">
          {charactersQuery.isLoading ? (
            <div className="ks-empty">正在加载角色与声优…</div>
          ) : charactersQuery.isError ? (
            <div role="alert">
              <p>角色信息加载失败，请重试。</p>
              <button
                type="button"
                className="ks-btn ks-btn-primary"
                onClick={() => void charactersQuery.refetch()}
              >
                重试
              </button>
            </div>
          ) : (charactersQuery.data?.items ?? []).length === 0 ? (
            <div className="ks-empty">暂无角色信息</div>
          ) : (
            <div className="ks-episode-grid">
              {(charactersQuery.data?.items ?? []).map((ch) => (
                <div
                  key={ch.id}
                  style={{
                    padding: 12,
                    border: '1px solid var(--ks-border)',
                    borderRadius: 'var(--ks-radius-sm)',
                  }}
                >
                  <div style={{ fontWeight: 600, fontSize: 14 }}>{ch.name}</div>
                  <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
                    {ch.relation}
                    {ch.cvName ? ` · CV: ${ch.cvName}` : ''}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      ) : null}
    </section>
  );
}
