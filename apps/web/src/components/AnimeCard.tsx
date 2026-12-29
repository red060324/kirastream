import { Link } from 'react-router-dom';
import type { AnimeSummary } from '@kirastream/shared-types';
import { CoverImage } from './CoverImage';

export function AnimeCard({ anime }: { anime: AnimeSummary }) {
  const displayTitle = anime.titleCn || anime.title;
  return (
    <Link to={`/anime/${anime.bgmId}`} className="ks-card">
      <CoverImage rawUrl={anime.coverUrl} alt={displayTitle} variant={400} />
      <h3 className="ks-card-title">{displayTitle}</h3>
      <div className="ks-card-meta">
        <span>{anime.rating > 0 ? `★ ${anime.rating.toFixed(1)}` : '暂无评分'}</span>
        <span>{anime.airDate || ''}</span>
      </div>
    </Link>
  );
}
