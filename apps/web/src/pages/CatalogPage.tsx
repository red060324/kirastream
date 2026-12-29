import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useAppServices } from '../context/AppServicesContext';
import { AnimeCard } from '../components/AnimeCard';

const SORT_OPTIONS = [
  { value: 'heat', label: '热门' },
  { value: 'rank', label: '评分' },
  { value: 'date', label: '最新' },
] as const;

const QUICK_TAGS = ['', '奇幻', '科幻', '校园', '日常', '悬疑', '动作'] as const;

export function CatalogPage() {
  const { apiClient } = useAppServices();
  const [sort, setSort] = useState<string>('heat');
  const [tag, setTag] = useState<string>('');

  const query = useInfiniteQuery({
    queryKey: ['catalog-popular', sort, tag],
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) =>
      apiClient.getPopular({ sort, tag: tag || undefined, limit: 20, offset: pageParam }, signal),
    getNextPageParam: (lastPage) =>
      lastPage.hasMore ? lastPage.offset + lastPage.limit : undefined,
  });

  const items = query.data?.pages.flatMap((page) => page.items) ?? [];

  return (
    <section>
      <header className="ks-page-header">
        <h1 className="ks-page-title">番剧</h1>
        <div className="ks-seg-tabs" role="tablist" aria-label="目录切换">
          <Link to="/" className="ks-seg-tab active" role="tab" aria-selected="true">
            热门目录
          </Link>
          <Link to="/calendar" className="ks-seg-tab" role="tab" aria-selected="false">
            每日放送
          </Link>
        </div>
      </header>

      <div className="ks-toolbar" aria-label="排序与分类">
        {SORT_OPTIONS.map((opt) => (
          <button
            key={opt.value}
            type="button"
            className={`ks-chip${sort === opt.value ? ' active' : ''}`}
            onClick={() => setSort(opt.value)}
          >
            {opt.label}
          </button>
        ))}
        <span style={{ width: 1, height: 18, background: 'var(--ks-border)', margin: '0 4px' }} />
        {QUICK_TAGS.map((t) => (
          <button
            key={t || 'all'}
            type="button"
            className={`ks-chip${tag === t ? ' active' : ''}`}
            onClick={() => setTag(t)}
          >
            {t || '全部标签'}
          </button>
        ))}
      </div>

      {query.isLoading ? (
        <div className="ks-empty">正在加载番剧目录…</div>
      ) : query.isError ? (
        <div className="ks-panel" role="alert">
          <p style={{ marginTop: 0 }}>
            目录加载失败：{query.error instanceof Error ? query.error.message : '服务暂不可用'}
          </p>
          <button type="button" className="ks-btn ks-btn-primary" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : items.length === 0 ? (
        <div className="ks-empty">当前筛选条件下暂无番剧</div>
      ) : (
        <>
          <div className="ks-grid">
            {items.map((anime) => (
              <AnimeCard key={anime.bgmId} anime={anime} />
            ))}
          </div>

          <div style={{ display: 'flex', justifyContent: 'center', marginTop: 24 }}>
            {query.hasNextPage ? (
              <button
                type="button"
                className="ks-btn"
                disabled={query.isFetchingNextPage}
                onClick={() => void query.fetchNextPage()}
              >
                {query.isFetchingNextPage ? '加载中…' : '加载更多'}
              </button>
            ) : (
              <span style={{ fontSize: 13, color: 'var(--ks-text-secondary)' }}>已显示全部结果</span>
            )}
          </div>
        </>
      )}
    </section>
  );
}
