/**
 * Validates external URLs before delegating to Electron shell.openExternal.
 * Strictly permits https:// URLs only to prevent file:// or custom scheme injection.
 */
export function isSafeExternalUrl(rawUrl: string): boolean {
  try {
    const parsed = new URL(rawUrl);
    return parsed.protocol === 'https:' && parsed.hostname.length > 0;
  } catch {
    return false;
  }
}
