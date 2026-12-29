import React from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import type {
  AiRecommendResponse,
  AnimeDetailResponse,
  AnimeSummary,
  CalendarResponse,
  CharactersResponse,
  PopularResponse,
  RelationsResponse,
  SearchResponse,
} from '@kirastream/shared-types';
import { AppRoutes, createWebQueryClient } from '../App';
import { AppServicesProvider, type AppServices } from '../context/AppServicesContext';
import { ApiError, WebApiClient } from '../api/webClient';
import { CoverFallbackLimiter } from '../domain/coverUrl';
import { createSafeStorage } from '../domain/safeStorage';

function makeAnime(id: number, titleCn = `测试番剧 ${id}`): AnimeSummary {
  return {
    bgmId: id,
    title: `Test Anime ${id}`,
    titleCn,
    coverUrl: `https://proxy.redverse.top/img/pic/cover/l/13/c5/${id}_cover.jpg`,
    airWeekday: (id % 7) + 1,
    airDate: '2026-01-01',
    rating: 8.5,
    ratingCount: 1200,
  };
}

function renderWebApp(initialEntries: string[], services: Partial<AppServices>) {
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

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

describe('V-4.a / V-6.a: Catalog pagination, Calendar season 1..4 deep link, 4-nav shell & 404 fallback', () => {
  it('fetches popular multi-page until hasMore=false, switches calendar season 1..4, uses r/400 + lazy covers, and never hits api.bgm.tv', async () => {
    const requestedUrls: string[] = [];
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      requestedUrls.push(url);

      if (url.includes('/api/v1/catalog/popular')) {
        const parsed = new URL(url, 'http://localhost');
        const offset = Number(parsed.searchParams.get('offset') ?? '0');
        const items =
          offset === 0
            ? Array.from({ length: 40 }, (_, i) => makeAnime(1000 + i))
            : [makeAnime(2001, '第二页番剧')];
        const body: PopularResponse = {
          sort: parsed.searchParams.get('sort') ?? 'heat',
          tag: parsed.searchParams.get('tag') ?? '',
          items,
          limit: 20,
          offset,
          hasMore: offset === 0,
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }

      if (url.includes('/api/v1/catalog/calendar')) {
        const body: CalendarResponse = {
          source: 'bangumi',
          cached: true,
          days: [
            { weekday: 1, weekdayCn: '周一', items: [makeAnime(3001, '周一新番')] },
            { weekday: 5, weekdayCn: '周五', items: [makeAnime(400602, '葬送的芙莉莲')] },
          ],
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }

      return new Response('{}', { status: 404 });
    });

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    const view = renderWebApp(['/'], { apiClient });

    // Wait for first page of 40 cards
    await waitFor(() => {
      expect(screen.getByText('测试番剧 1000')).toBeTruthy();
    });

    const imgs = view.container.querySelectorAll('img');
    expect(imgs).toHaveLength(40);
    for (const img of Array.from(imgs)) {
      expect(img.getAttribute('src')).toContain('https://proxy.redverse.top/img/r/400/pic/');
      expect(img.getAttribute('loading')).toBe('lazy');
      expect(img.getAttribute('src')).not.toContain('/api/v1/img/');
    }

    // Load page 2 -> hasMore: false hides button
    const loadMoreBtn = screen.getByRole('button', { name: '加载更多' });
    fireEvent.click(loadMoreBtn);
    await waitFor(() => {
      expect(screen.getByText('第二页番剧')).toBeTruthy();
    });
    expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull();
    expect(screen.getByText('已显示全部结果')).toBeTruthy();

    // Verify 4 real nav entries (no music tab, no admin entry)
    const navLinks = Array.from(view.container.querySelectorAll('.ks-sidebar .ks-nav-link'));
    expect(navLinks.map((el) => el.textContent?.trim())).toEqual(['番剧', '搜索', '一起看', '同步历史']);
    expect(view.container.textContent).not.toContain('音乐');
    expect(view.container.innerHTML).not.toContain('/api/v1/admin');

    // Deep-link /calendar & switch season to 2 (spring, 1..4 not month)
    view.unmount();
    renderWebApp(['/calendar'], { apiClient });
    await waitFor(() => {
      expect(screen.getByText('周一（1）')).toBeTruthy();
    });
    const seasonSelect = screen.getByLabelText('季度') as HTMLSelectElement;
    fireEvent.change(seasonSelect, { target: { value: '2' } });
    await waitFor(() => {
      expect(requestedUrls.some((u) => u.includes('/api/v1/catalog/calendar?') && u.includes('season=2'))).toBe(true);
    });
    expect(requestedUrls.every((u) => !u.includes('api.bgm.tv'))).toBe(true);

    // Unknown SPA path -> 404 fallback with Home link
    cleanup();
    renderWebApp(['/unknown-route'], { apiClient });
    expect(screen.getByText('页面不存在（404）')).toBeTruthy();
    expect(screen.getByRole('link', { name: '返回首页' }).getAttribute('href')).toBe('/');
  });
});

describe('V-5.a: Cover rate-limited fallback, second-error stop, non-Bangumi block, unmount cancel & 503 retry', () => {
  it('enforces <=8/1000ms fallback rate, stops on second error, blocks invalid paths, cancels on unmount, and recovers 503', async () => {
    vi.useFakeTimers();
    let failFirst = true;
    const limiter = new CoverFallbackLimiter({ maxPerWindow: 8, windowMs: 1000 });

    const items: AnimeSummary[] = [
      ...Array.from({ length: 28 }, (_, i) => makeAnime(5000 + i)),
      { ...makeAnime(5998), coverUrl: 'https://evil.example.com/pic/cover/bad.jpg' },
      { ...makeAnime(5999), coverUrl: 'https://proxy.redverse.top/img/pic/cover/../../secret.jpg' },
    ];

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/api/v1/catalog/popular')) {
        if (failFirst) {
          failFirst = false;
          return new Response(JSON.stringify({ code: 'UPSTREAM_UNAVAILABLE', message: 'upstream down' }), {
            status: 503,
          });
        }
        const body: PopularResponse = {
          sort: 'heat',
          tag: '',
          items,
          limit: 20,
          offset: 0,
          hasMore: false,
        };
        return new Response(JSON.stringify(body), { status: 200 });
      }
      return new Response('{}', { status: 404 });
    });

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    const view = renderWebApp(['/'], { apiClient, coverLimiter: limiter });

    // Initial 503 error -> retry succeeds
    await vi.waitFor(() => {
      expect(screen.getByRole('alert')).toBeTruthy();
    });
    fireEvent.click(screen.getByRole('button', { name: '重试' }));
    await vi.waitFor(() => {
      expect(screen.getByText('测试番剧 5000')).toBeTruthy();
    });

    // Only 28 valid Bangumi covers render <img>; the 2 invalid paths fall directly to placeholders (zero /api/v1/img/)
    const primaryImgs = Array.from(view.container.querySelectorAll('img'));
    expect(primaryImgs).toHaveLength(28);
    expect(view.container.innerHTML).not.toContain('evil.example.com');
    expect(view.container.innerHTML).not.toContain('secret.jpg');

    // Trigger simultaneous onError on all 28 primary covers
    await act(async () => {
      for (const img of primaryImgs) {
        fireEvent.error(img);
      }
      await Promise.resolve();
      await Promise.resolve();
    });

    // Immediately after burst: exactly 8 imgs switched to /api/v1/img/, 20 queued
    const fallbackImgsNow = Array.from(view.container.querySelectorAll('img')).filter((img) =>
      (img.getAttribute('src') ?? '').includes('/api/v1/img/'),
    );
    expect(fallbackImgsNow.length).toBe(8);

    // Second error on a fallback img -> immediately switches to placeholder (zero loop)
    const firstFallback = fallbackImgsNow[0];
    fireEvent.error(firstFallback);
    expect(firstFallback.isConnected).toBe(false);

    // Unmount while remaining covers are still queued -> cancels all queued permits
    expect(limiter.pendingCount()).toBeGreaterThan(0);
    view.unmount();
    expect(limiter.pendingCount()).toBe(0);
    await vi.advanceTimersByTimeAsync(5000);
    expect(limiter.pendingCount()).toBe(0);
  });
});

describe('V-7.a / V-8.a / V-9.a: Detail page tabs, XSS links, AbortController race, search tag:/AI & error recovery', () => {
  it('renders detail tabs, blocks malicious external URLs, lazily fetches characters once, aborts stale switch, and handles search + AI + errors', async () => {
    const requestedUrls: string[] = [];
    const abortedSignals: Record<string, boolean> = {};
    let resolveSlowChars!: (resp: Response) => void;
    let relationsFailOnce = true;

    const makeDetail = (id: number): AnimeDetailResponse => ({
      anime: makeAnime(id, id === 400602 ? '葬送的芙莉莲' : `番剧 ${id}`),
      aliases: ['Frieren'],
      summary: '一段关于回忆的旅程。',
      tags: ['奇幻', '治愈'],
      episodes: [
        {
          bgmEpId: 1234567,
          epNumber: 1,
          sortNumber: 1,
          episodeType: 0,
          title: 'The Journey Begins',
          titleCn: '冒险的终点',
          airDate: '2023-09-29',
          duration: '24:00',
        },
      ],
      officialSites: [
        { site: '官方网站', url: 'https://frieren-anime.jp/' },
        { site: 'XSS1', url: 'javascript:alert(1)' },
        { site: 'XSS2', url: 'data:text/html,<h1>x</h1>' },
        { site: 'XSS3', url: 'file:///etc/passwd' },
      ],
      demoStreamUrl: 'https://example.com/demo.mp4',
    });

    const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      requestedUrls.push(url);

      if (url.endsWith('/api/v1/catalog/animes/999999')) {
        return Promise.resolve(
          new Response(JSON.stringify({ code: 'NOT_FOUND', message: 'not found' }), { status: 404 }),
        );
      }

      if (url.endsWith('/api/v1/catalog/animes/400602')) {
        return Promise.resolve(new Response(JSON.stringify(makeDetail(400602)), { status: 200 }));
      }
      if (url.endsWith('/api/v1/catalog/animes/200')) {
        return Promise.resolve(new Response(JSON.stringify(makeDetail(200)), { status: 200 }));
      }
      if (url.endsWith('/api/v1/catalog/animes/100')) {
        return Promise.resolve(new Response(JSON.stringify(makeDetail(100)), { status: 200 }));
      }

      if (url.endsWith('/api/v1/catalog/animes/400602/relations')) {
        if (relationsFailOnce) {
          relationsFailOnce = false;
          return Promise.resolve(
            new Response(JSON.stringify({ code: 'UPSTREAM_UNAVAILABLE', message: '503' }), { status: 503 }),
          );
        }
        const body: RelationsResponse = {
          bgmId: 400602,
          items: [
            {
              bgmId: 200,
              kind: 'anime',
              relation: '续集',
              title: 'Season 2',
              titleCn: '第二季',
              coverUrl: 'https://proxy.redverse.top/img/pic/cover/l/00/00/200.jpg',
            },
            {
              bgmId: 9001,
              kind: 'music',
              relation: '片头曲',
              title: 'Yusha',
              titleCn: '勇者 OP',
              coverUrl: 'https://proxy.redverse.top/img/pic/cover/l/00/00/9001.jpg',
            },
          ],
        };
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }

      if (url.endsWith('/api/v1/catalog/animes/100/characters')) {
        init?.signal?.addEventListener('abort', () => {
          abortedSignals['100'] = true;
        });
        return new Promise<Response>((resolve) => {
          resolveSlowChars = resolve;
        });
      }

      if (url.endsWith('/api/v1/catalog/animes/200/characters')) {
        const body: CharactersResponse = {
          bgmId: 200,
          items: [{ id: 2, name: '角色200', relation: '主角', avatarUrl: '', cvName: '声优B' }],
        };
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }

      if (url.endsWith('/api/v1/catalog/animes/400602/characters')) {
        const body: CharactersResponse = {
          bgmId: 400602,
          items: [{ id: 1, name: '芙莉莲', relation: '主角', avatarUrl: '', cvName: '种崎敦美' }],
        };
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }

      if (url.includes('/api/v1/catalog/search')) {
        const body: SearchResponse = {
          query: '青春',
          tag: '科幻',
          items: [makeAnime(400602, '葬送的芙莉莲')],
          total: 1,
        };
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }

      if (url.includes('/api/v1/ai/recommend')) {
        const body: AiRecommendResponse = {
          query: '治愈旅行',
          mode: 'local-hybrid',
          items: [
            {
              anime: makeAnime(400602, '葬送的芙莉莲'),
              tags: ['奇幻', '治愈'],
              summary: '慢节奏治愈旅行',
              score: 0.95,
              matchedReasons: ['匹配标签：治愈'],
            },
          ],
        };
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }

      return Promise.resolve(new Response('{}', { status: 200 }));
    });

    const apiClient = new WebApiClient({ baseUrl: '', fetchImpl: fetchMock as unknown as typeof fetch });
    const services: Partial<AppServices> = {
      apiClient,
      localStorage: createSafeStorage('local'),
      sessionStorage: createSafeStorage('session'),
    };

    // 1. Detail /anime/400602: safe external link, XSS blocked, lazy characters, relations 503->retry & music guidance
    const view = renderWebApp(['/anime/400602'], services);
    await waitFor(() => {
      expect(screen.getByText('葬送的芙莉莲')).toBeTruthy();
    });

    const officialLink = screen.getByRole('link', { name: '官方网站' });
    expect(officialLink.getAttribute('href')).toBe('https://frieren-anime.jp/');
    expect(officialLink.getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.queryByRole('link', { name: 'XSS1' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'XSS2' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'XSS3' })).toBeNull();

    // Characters NOT fetched yet before tab click
    expect(requestedUrls.filter((u) => u.endsWith('/400602/characters'))).toHaveLength(0);
    fireEvent.click(screen.getByRole('tab', { name: '角色' }));
    await waitFor(() => {
      expect(screen.getByText('芙莉莲')).toBeTruthy();
    });
    // Switch away and back -> cached, still only 1 fetch
    fireEvent.click(screen.getByRole('tab', { name: '概览' }));
    fireEvent.click(screen.getByRole('tab', { name: '角色' }));
    expect(requestedUrls.filter((u) => u.endsWith('/400602/characters'))).toHaveLength(1);

    // Relations 503 -> retry succeeds -> music item shows honest native guidance & zero <audio>/<video>
    fireEvent.click(screen.getByRole('tab', { name: '关联' }));
    await waitFor(() => {
      expect(screen.getByText('关联条目加载失败，请重试。')).toBeTruthy();
    });
    fireEvent.click(screen.getByRole('button', { name: '重试' }));
    await waitFor(() => {
      expect(screen.getByText('勇者 OP')).toBeTruthy();
    });
    expect(screen.getByText(/浏览器暂不支持第三方音源直连/)).toBeTruthy();
    expect(view.container.querySelectorAll('audio, video')).toHaveLength(0);

    // Click episode -> /watch/40060201?bgmId=400602
    fireEvent.click(screen.getByRole('tab', { name: /选集/ }));
    fireEvent.click(screen.getByText('第 1 话'));
    await waitFor(() => {
      expect(screen.getByText(/剧集 ID：#40060201/)).toBeTruthy();
    });
    view.unmount();

    // 2. Rapid switch race: bgmId=100 characters slow -> switch to bgmId=200 -> 100 aborted & late response never overwrites 200
    const viewRace = renderWebApp(['/anime/100'], services);
    await waitFor(() => {
      expect(screen.getByText('番剧 100')).toBeTruthy();
    });
    fireEvent.click(screen.getByRole('tab', { name: '角色' }));
    await waitFor(() => {
      expect(requestedUrls.some((u) => u.endsWith('/100/characters'))).toBe(true);
    });
    viewRace.unmount();
    expect(abortedSignals['100']).toBe(true);
    // Resolve late response for 100 after unmount
    resolveSlowChars(
      new Response(
        JSON.stringify({
          bgmId: 100,
          items: [{ id: 100, name: '过时角色100', relation: '主角', avatarUrl: '', cvName: '' }],
        }),
        { status: 200 },
      ),
    );
    renderWebApp(['/anime/200'], services);
    await waitFor(() => {
      expect(screen.getByText('番剧 200')).toBeTruthy();
    });
    fireEvent.click(screen.getByRole('tab', { name: '角色' }));
    await waitFor(() => {
      expect(screen.getByText('角色200')).toBeTruthy();
    });
    expect(screen.queryByText('过时角色100')).toBeNull();
    cleanup();

    // 3. Invalid /anime/abc & 404 detail page
    renderWebApp(['/anime/abc'], services);
    expect(screen.getByText('番剧编号无效')).toBeTruthy();
    cleanup();

    renderWebApp(['/anime/999999'], services);
    await waitFor(() => {
      expect(screen.getByText('无法加载番剧详情')).toBeTruthy();
    });
    cleanup();

    // 4. Search: blank sends 0 requests; tag：科幻 青春 splits tag & q; AI mode recommends & links to detail
    const searchCallsBefore = requestedUrls.length;
    renderWebApp(['/search'], services);
    const searchInput = screen.getByLabelText('搜索输入框');
    fireEvent.change(searchInput, { target: { value: '   ' } });
    fireEvent.submit(searchInput.closest('form')!);
    expect(requestedUrls.length).toBe(searchCallsBefore);

    fireEvent.change(searchInput, { target: { value: 'tag：科幻 青春' } });
    fireEvent.submit(searchInput.closest('form')!);
    await waitFor(() => {
      expect(
        requestedUrls.some(
          (u) =>
            u.includes('/api/v1/catalog/search') &&
            u.includes('tag=%E7%A7%91%E5%B9%BB') &&
            u.includes('q=%E9%9D%92%E6%98%A5'),
        ),
      ).toBe(true);
    });

    fireEvent.click(screen.getByRole('tab', { name: 'AI 导视' }));
    fireEvent.change(screen.getByLabelText('搜索输入框'), { target: { value: '治愈旅行' } });
    fireEvent.submit(screen.getByLabelText('搜索输入框').closest('form')!);
    await waitFor(() => {
      expect(screen.getByText(/匹配标签：治愈/)).toBeTruthy();
    });
    expect(ApiError).toBeDefined();
  });
});
