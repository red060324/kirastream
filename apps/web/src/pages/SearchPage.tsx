import { useEffect, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useAppServices } from '../context/AppServicesContext';
import { AnimeCard } from '../components/AnimeCard';
import { parseAnimeSearchQuery } from '../domain/searchQuery';

type SearchMode = 'catalog' | 'ai';

export function SearchPage() {
  const { apiClient } = useAppServices();
  const [searchParams, setSearchParams] = useSearchParams();

  const initialQ = searchParams.get('q') ?? '';
  const initialMode: SearchMode = searchParams.get('mode') === 'ai' ? 'ai' : 'catalog';

  const [mode, setMode] = useState<SearchMode>(initialMode);
  const [inputText, setInputText] = useState(initialQ);
  const [submittedText, setSubmittedText] = useState(initialQ);

  useEffect(() => {
    const paramQ = searchParams.get('q') ?? '';
    const paramMode: SearchMode = searchParams.get('mode') === 'ai' ? 'ai' : 'catalog';
    setMode(paramMode);
    setInputText(paramQ);
    setSubmittedText(paramQ);
  }, [searchParams]);

  const parsedCatalog = parseAnimeSearchQuery(submittedText);
  const trimmedAiQuery = submittedText.trim();

  const catalogQuery = useQuery({
    queryKey: ['search-catalog', parsedCatalog.tag, parsedCatalog.keyword],
    enabled: mode === 'catalog' && !parsedCatalog.isEmpty,
    queryFn: ({ signal }) =>
      apiClient.searchCatalog(
        {
          q: parsedCatalog.keyword || undefined,
          tag: parsedCatalog.tag || undefined,
          limit: 24,
        },
        signal,
      ),
  });

  const aiQuery = useQuery({
    queryKey: ['search-ai', trimmedAiQuery],
    enabled: mode === 'ai' && trimmedAiQuery.length > 0,
    queryFn: ({ signal }) =>
      apiClient.recommendAnimes({ query: trimmedAiQuery, topK: 8 }, signal),
  });

  const handleSubmit = (event: FormEvent) => {
    event.preventDefault();
    const next = inputText.trim();
    if (!next) {
      setSubmittedText('');
      setSearchParams(mode === 'ai' ? { mode: 'ai' } : {});
      return;
    }
    setSubmittedText(next);
    setSearchParams(mode === 'ai' ? { q: next, mode: 'ai' } : { q: next });
  };

  const switchMode = (nextMode: SearchMode) => {
    setMode(nextMode);
    const nextParams: Record<string, string> = {};
    if (submittedText.trim()) nextParams.q = submittedText.trim();
    if (nextMode === 'ai') nextParams.mode = 'ai';
    setSearchParams(nextParams);
  };

  return (
    <section>
      <header className="ks-page-header">
        <h1 className="ks-page-title">搜索与 AI 导视</h1>
        <div className="ks-seg-tabs" role="tablist" aria-label="搜索模式">
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'catalog'}
            className={`ks-seg-tab${mode === 'catalog' ? ' active' : ''}`}
            onClick={() => switchMode('catalog')}
          >
            精确 / Tag 检索
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'ai'}
            className={`ks-seg-tab${mode === 'ai' ? ' active' : ''}`}
            onClick={() => switchMode('ai')}
          >
            AI 导视
          </button>
        </div>
      </header>

      <form onSubmit={handleSubmit} className="ks-toolbar" style={{ marginBottom: 20 }}>
        <input
          type="search"
          aria-label="搜索输入框"
          className="ks-input"
          style={{ flex: 1, minWidth: 220 }}
          placeholder={
            mode === 'catalog'
              ? '输入番名关键词，或输入 tag:科幻 青春 按标签检索'
              : '用自然语言描述想看的番，如：治愈慢节奏奇幻旅行番'
          }
          value={inputText}
          onChange={(e) => setInputText(e.target.value)}
        />
        <button type="submit" className="ks-btn ks-btn-primary">
          {mode === 'catalog' ? '搜索' : 'AI 推荐'}
        </button>
      </form>

      {mode === 'catalog' ? (
        parsedCatalog.isEmpty ? (
          <div className="ks-empty">输入番剧关键词或 `tag:标签名` 开始检索。</div>
        ) : catalogQuery.isLoading ? (
          <div className="ks-empty">正在检索番剧…</div>
        ) : catalogQuery.isError ? (
          <div className="ks-panel" role="alert">
            <p style={{ marginTop: 0 }}>
              搜索失败：{catalogQuery.error instanceof Error ? catalogQuery.error.message : '服务暂不可用'}
            </p>
            <button
              type="button"
              className="ks-btn ks-btn-primary"
              onClick={() => void catalogQuery.refetch()}
            >
              重试
            </button>
          </div>
        ) : (catalogQuery.data?.items ?? []).length === 0 ? (
          <div className="ks-empty">未找到匹配的番剧</div>
        ) : (
          <div className="ks-grid">
            {(catalogQuery.data?.items ?? []).map((anime) => (
              <AnimeCard key={anime.bgmId} anime={anime} />
            ))}
          </div>
        )
      ) : trimmedAiQuery.length === 0 ? (
        <div className="ks-empty">输入你的观影偏好，由 AI 语义导视推荐相关番剧。</div>
      ) : aiQuery.isLoading ? (
        <div className="ks-empty">AI 正在匹配推荐番剧…</div>
      ) : aiQuery.isError ? (
        <div className="ks-panel" role="alert">
          <p style={{ marginTop: 0 }}>
            AI 导视暂时不可用：{aiQuery.error instanceof Error ? aiQuery.error.message : '请稍后重试'}
          </p>
          <button
            type="button"
            className="ks-btn ks-btn-primary"
            onClick={() => void aiQuery.refetch()}
          >
            重试
          </button>
        </div>
      ) : (aiQuery.data?.items ?? []).length === 0 ? (
        <div className="ks-empty">暂未匹配到推荐番剧，可尝试换个描述关键词。</div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div style={{ fontSize: 12, color: 'var(--ks-text-secondary)' }}>
            推荐引擎模式：{aiQuery.data?.mode}
          </div>
          {(aiQuery.data?.items ?? []).map((hit) => (
            <Link
              key={hit.anime.bgmId}
              to={`/anime/${hit.anime.bgmId}`}
              className="ks-panel"
              style={{ display: 'block' }}
            >
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12 }}>
                <strong style={{ fontSize: 16 }}>
                  {hit.anime.titleCn || hit.anime.title}
                </strong>
                <span style={{ fontSize: 13, color: 'var(--ks-primary)' }}>
                  ★ {hit.anime.rating.toFixed(1)}
                </span>
              </div>
              {hit.matchedReasons.length > 0 ? (
                <p style={{ margin: '6px 0', fontSize: 13, color: 'var(--ks-text-secondary)' }}>
                  推荐理由：{hit.matchedReasons.join(' · ')}
                </p>
              ) : null}
              {hit.summary ? (
                <p style={{ margin: '6px 0 0', fontSize: 13, color: 'var(--ks-text-secondary)' }}>
                  {hit.summary}
                </p>
              ) : null}
            </Link>
          ))}
        </div>
      )}
    </section>
  );
}
