import { describe, expect, it } from 'vitest';
import { isSafeExternalUrl } from './security';

describe('isSafeExternalUrl', () => {
  it('allows valid https URLs', () => {
    expect(isSafeExternalUrl('https://bgm.tv/subject/400602')).toBe(true);
    expect(isSafeExternalUrl('https://github.com/red060324/kirastream')).toBe(true);
  });

  it('blocks non-https schemes and malformed URLs', () => {
    expect(isSafeExternalUrl('http://bgm.tv/subject/1')).toBe(false);
    expect(isSafeExternalUrl('file:///etc/passwd')).toBe(false);
    expect(isSafeExternalUrl('javascript:alert(1)')).toBe(false);
    expect(isSafeExternalUrl('not-a-url')).toBe(false);
  });
});
