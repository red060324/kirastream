import type { AnimeSummary, CalendarDay } from '@kirastream/shared-types';

export function pickDayItems(days: CalendarDay[], weekday: number): AnimeSummary[] {
  const target = days.find((d) => d.weekday === weekday);
  if (!target) {
    return [];
  }
  return [...target.items].sort((a, b) => b.rating - a.rating);
}

export function formatRating(score: number): string {
  return score > 0 ? score.toFixed(1) : 'N/A';
}
