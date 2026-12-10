import { describe, expect, it } from 'vitest';
import { formatRating, pickDayItems } from './calendar';

describe('calendar helpers', () => {
  it('returns items sorted descending by rating for target weekday', () => {
    const items = pickDayItems(
      [
        {
          weekday: 5,
          weekdayCn: '星期五',
          items: [
            { bgmId: 1, title: 'A', titleCn: 'A', coverUrl: '', airWeekday: 5, airDate: '', rating: 7.2, ratingCount: 10 },
            { bgmId: 2, title: 'B', titleCn: 'B', coverUrl: '', airWeekday: 5, airDate: '', rating: 9.1, ratingCount: 100 },
          ],
        },
      ],
      5,
    );
    expect(items.map((i) => i.bgmId)).toEqual([2, 1]);
    expect(pickDayItems([], 1)).toEqual([]);
  });

  it('formats zero rating as N/A', () => {
    expect(formatRating(8.75)).toBe('8.8');
    expect(formatRating(0)).toBe('N/A');
  });
});
