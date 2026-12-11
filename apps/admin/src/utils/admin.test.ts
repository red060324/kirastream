import { describe, expect, it } from 'vitest';
import { formatPlaybackTime, normalizeFilterWord } from './admin';

describe('admin helpers', () => {
  it('validates and normalizes filter words', () => {
    expect(normalizeFilterWord('  SpAm词  ')).toBe('spam词');
    expect(normalizeFilterWord('   ')).toBeNull();
    expect(normalizeFilterWord('a'.repeat(33))).toBeNull();
  });

  it('formats milliseconds into mm:ss', () => {
    expect(formatPlaybackTime(0)).toBe('00:00');
    expect(formatPlaybackTime(865_000)).toBe('14:25');
    expect(formatPlaybackTime(-500)).toBe('00:00');
  });
});
