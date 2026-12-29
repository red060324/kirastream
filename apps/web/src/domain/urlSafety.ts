export type PlaybackEngine = 'native' | 'hls.js' | 'unsupported';

export interface MediaUrlValidationResult {
  ok: boolean;
  normalizedUrl?: string;
  kind?: 'empty' | 'invalid_protocol' | 'mixed_content';
  message?: string;
}

export interface NormalizedPlaybackError {
  kind: 'network' | 'decode' | 'src_not_supported' | 'hls_cors_network' | 'hls_decode' | 'hls_import' | 'hls_unsupported' | 'unknown';
  message: string;
}

/**
 * Strict http:/https: protocol whitelist preventing javascript:/data:/file: XSS links.
 */
export function sanitizeHttpUrl(raw: string): string | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return null;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return null;
  }
  return parsed.toString();
}

/**
 * Validates media or API URLs against protocol whitelist and HTTPS mixed-content constraints.
 */
export function validateMediaUrl(
  raw: string,
  pageProtocol: string = typeof window !== 'undefined' ? window.location.protocol : 'https:',
): MediaUrlValidationResult {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { ok: false, kind: 'empty', message: '请输入有效的视频直链地址' };
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return { ok: false, kind: 'invalid_protocol', message: '视频地址格式无效，仅支持 http:// 或 https:// 链接' };
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return { ok: false, kind: 'invalid_protocol', message: '出于安全限制，仅允许 http:// 或 https:// 视频直链' };
  }
  if (pageProtocol === 'https:' && parsed.protocol === 'http:') {
    return {
      ok: false,
      kind: 'mixed_content',
      message: '当前为 HTTPS 站点，浏览器会拦截 http:// 混合内容直链，请改用 HTTPS 直链或本地视频文件',
    };
  }
  return { ok: true, normalizedUrl: parsed.toString() };
}

/**
 * Detects HLS playlist URLs strictly via URL.pathname lowercase `.m3u8` suffix.
 * Rejects blob: URLs and query-spoofed URLs such as `video.mp4?ref=a.m3u8`.
 */
export function isHlsUrl(raw: string): boolean {
  const trimmed = raw.trim();
  if (!trimmed) return false;
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return false;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return false;
  }
  return parsed.pathname.toLowerCase().endsWith('.m3u8');
}

/**
 * Playback engine selector aligned with Spec AC-4:
 * 1. Non-HLS -> 'native'
 * 2. HLS & nativeHlsSupported -> 'native' (Safari/iOS WebKit ALWAYS prefers native HLS,
 *    even on macOS/iOS 17.1+ where MSE/ManagedMediaSource also makes hlsJsSupported true)
 * 3. HLS & hlsJsSupported -> 'hls.js' (Chrome/Edge/Firefox on-demand dynamic import)
 * 4. Otherwise -> 'unsupported'
 */
export function selectPlaybackEngine(
  url: string,
  capabilities: { nativeHlsSupported: boolean; hlsJsSupported: boolean },
): PlaybackEngine {
  if (!isHlsUrl(url)) {
    return 'native';
  }
  if (capabilities.nativeHlsSupported) {
    return 'native';
  }
  if (capabilities.hlsJsSupported) {
    return 'hls.js';
  }
  return 'unsupported';
}

export function classifyMediaError(code: number | null | undefined): NormalizedPlaybackError {
  switch (code) {
    case 2:
      return {
        kind: 'network',
        message: '视频网络加载失败（可能是源站超时、防盗链拦截或中国大陆网络不可达），请尝试更换直链或选择本地视频文件',
      };
    case 3:
      return {
        kind: 'decode',
        message: '视频解码失败（编码格式或封装不受当前浏览器支持），请尝试 H.264/MP4 或选择其他视频源',
      };
    case 4:
      return {
        kind: 'src_not_supported',
        message: '当前视频源不受浏览器支持或源站防盗链拒绝访问，请更换直链、使用本地视频文件或转原生客户端播放',
      };
    default:
      return {
        kind: 'unknown',
        message: '视频播放异常，请检查链接有效性或改用本地视频文件',
      };
  }
}

export function classifyHlsError(
  errorType: 'networkError' | 'mediaError' | 'importError' | 'unsupported' | 'otherError' | string,
): NormalizedPlaybackError {
  switch (errorType) {
    case 'networkError':
      return {
        kind: 'hls_cors_network',
        message: 'HLS（.m3u8）加载失败：源站未放行浏览器 CORS、存在防盗链或网络不可达，请更换允许 CORS 的直链或改用本地视频文件',
      };
    case 'mediaError':
      return {
        kind: 'hls_decode',
        message: 'HLS 流媒体解码失败且自动恢复无效，请更换视频源或改用本地视频文件',
      };
    case 'importError':
      return {
        kind: 'hls_import',
        message: 'HLS 播放模块加载失败（网络波动或站点已更新），请刷新页面或改用 MP4 直链 / 本地视频文件',
      };
    case 'unsupported':
      return {
        kind: 'hls_unsupported',
        message: '当前浏览器既不支持原生 HLS 也不支持 MSE，请改用 MP4/WebM 直链或本地视频文件',
      };
    default:
      return {
        kind: 'unknown',
        message: 'HLS 播放遇到致命错误，已安全停止加载，请切换视频源重试',
      };
  }
}
