import { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useAppServices } from '../context/AppServicesContext';
import { AnimeCard } from '../components/AnimeCard';

const SEASONS = [
  { value: 1, label: '冬季（1 月）' },
  { value: 2, label: '春季（4 月）' },
  { value: 3, label: '夏季（7 月）' },
  { value: 4, label: '秋季（10 月）' },
] as const;

function currentYearAndSeason(): { year: number; season: number } {
  const now = new Date();
  const month = now.getMonth() + 1;
  const season = month <= 3 ? 1 : month <= 6 ? 2 : month <= 9 ? 3 : 4;
  return { year: now.getFullYear(), season };
}

function todayIsoWeekday(): number {
  const day = new Date().getDay();
  return day === 0 ? 7 : day;
}

export function CalendarPage() {
  const { apiClient } = useAppServices();
  const defaults = useMemo(currentYearAndSeason, []);

  const [useCustomSeason, setUseCustomSeason] = useState(false);
  const [year, setYear] = useState(defaults.year);
  const [season, setSeason] = useState(defaults.season);
  const [selectedWeekday, setSelectedWeekday] = useState<number>(todayIsoWeekday);

  const query = useQuery({
    queryKey: ['catalog-calendar', useCustomSeason ? year : 'current', useCustomSeason ? season : 'current'],
    queryFn: ({ signal }) =>
      apiClient.getCalendar(useCustomSeason ? { year, season } : undefined, signal),
  });

  const days = query.data?.days ?? [];
  const activeDay = days.find((d) => d.weekday === selectedWeekday) ?? days[0];

  const yearOptions = useMemo(() => {
    const list: number[] = [];
    for (let y = defaults.year + 1; y >= 2015; y -= 1) {
      list.push(y);
    }
    return list;
  }, [defaults.year]);

  return (
    <section>
      <header className="ks-page-header">
        <h1 className="ks-page-title">番剧</h1>
        <div className="ks-seg-tabs" role="tablist" aria-label="目录切换">
          <Link to="/" className="ks-seg-tab" role="tab" aria-selected="false">
            热门目录
          </Link>
          <Link to="/calendar" className="ks-seg-tab active" role="tab" aria-selected="true">
            每日放送
          </Link>
        </div>
      </header>

      <div className="ks-toolbar" aria-label="季度选择">
        <button
          type="button"
          className={`ks-chip${!useCustomSeason ? ' active' : ''}`}
          onClick={() => setUseCustomSeason(false)}
        >
          当前季度
        </button>
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
          <span>年份</span>
          <select
            aria-label="年份"
            className="ks-select"
            value={year}
            onChange={(e) => {
              setYear(Number(e.target.value));
              setUseCustomSeason(true);
            }}
          >
            {yearOptions.map((y) => (
              <option key={y} value={y}>
                {y} 年
              </option>
            ))}
          </select>
        </label>
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
          <span>季度</span>
          <select
            aria-label="季度"
            className="ks-select"
            value={season}
            onChange={(e) => {
              setSeason(Number(e.target.value));
              setUseCustomSeason(true);
            }}
          >
            {SEASONS.map((s) => (
              <option key={s.value} value={s.value}>
                {s.label}
              </option>
            ))}
          </select>
        </label>
      </div>

      {query.isLoading ? (
        <div className="ks-empty">正在加载每日放送…</div>
      ) : query.isError ? (
        <div className="ks-panel" role="alert">
          <p style={{ marginTop: 0 }}>
            每日放送加载失败：{query.error instanceof Error ? query.error.message : '服务暂不可用'}
          </p>
          <button type="button" className="ks-btn ks-btn-primary" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : days.length === 0 ? (
        <div className="ks-empty">该季度暂无放送排期</div>
      ) : (
        <>
          <div className="ks-toolbar" role="tablist" aria-label="星期切换">
            {days.map((day) => (
              <button
                key={day.weekday}
                type="button"
                role="tab"
                aria-selected={activeDay?.weekday === day.weekday}
                className={`ks-chip${activeDay?.weekday === day.weekday ? ' active' : ''}`}
                onClick={() => setSelectedWeekday(day.weekday)}
              >
                {day.weekdayCn}（{day.items.length}）
              </button>
            ))}
          </div>

          {activeDay && activeDay.items.length > 0 ? (
            <div className="ks-grid">
              {activeDay.items.map((anime) => (
                <AnimeCard key={anime.bgmId} anime={anime} />
              ))}
            </div>
          ) : (
            <div className="ks-empty">当天暂无放送番剧</div>
          )}
        </>
      )}
    </section>
  );
}
