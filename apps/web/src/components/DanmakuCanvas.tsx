import { useEffect, useRef, type RefObject } from 'react';
import type { DanmakuTrackScheduler } from '../domain/danmakuScheduler';

interface DanmakuCanvasProps {
  videoRef: RefObject<HTMLVideoElement | null>;
  schedulerRef: RefObject<DanmakuTrackScheduler>;
  enabled: boolean;
  dataVersion: number;
}

/**
 * Pure Canvas 2D danmaku overlay:
 * - Renders exclusively via ctx.fillText (zero innerHTML / DOM injection -> zero XSS).
 * - Syncs backing resolution via ResizeObserver (disconnected cleanly on unmount).
 * - Stops requestAnimationFrame immediately when paused, toggled off, or document.hidden.
 */
export function DanmakuCanvas({
  videoRef,
  schedulerRef,
  enabled,
  dataVersion,
}: DanmakuCanvasProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    const video = videoRef.current;
    if (!canvas || !video) return;

    let rafId: number | null = null;
    let disposed = false;

    const syncCanvasSize = () => {
      const dpr = typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1;
      const rect = canvas.getBoundingClientRect();
      const cssW = Math.max(1, Math.round(rect.width || 640));
      const cssH = Math.max(1, Math.round(rect.height || 360));
      const targetW = Math.round(cssW * dpr);
      const targetH = Math.round(cssH * dpr);
      if (canvas.width !== targetW || canvas.height !== targetH) {
        canvas.width = targetW;
        canvas.height = targetH;
      }
    };

    const clearCanvas = () => {
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      ctx.clearRect(0, 0, canvas.width, canvas.height);
    };

    const drawFrame = () => {
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      const dpr = typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1;
      const width = canvas.width / dpr;
      const height = canvas.height / dpr;

      ctx.save();
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);

      if (enabled) {
        const positionMs = Math.max(0, Math.round((video.currentTime || 0) * 1000));
        const active = schedulerRef.current.activeAt(positionMs);
        ctx.font = '600 18px sans-serif';
        ctx.textBaseline = 'top';
        ctx.lineWidth = 3;
        ctx.strokeStyle = 'rgba(0, 0, 0, 0.72)';

        const trackHeight = 28;
        for (const entry of active) {
          const elapsed = positionMs - entry.item.timeMs;
          const progress = Math.min(1, Math.max(0, elapsed / entry.durationMs));
          const text = entry.item.content;
          const color = /^#[0-9a-fA-F]{3,8}$/.test(entry.item.color) ? entry.item.color : '#FFFFFF';
          ctx.fillStyle = color;

          if (entry.item.mode === 2) {
            const y = 12 + entry.trackIndex * trackHeight;
            const metrics = ctx.measureText(text);
            const x = Math.max(8, (width - metrics.width) / 2);
            ctx.strokeText(text, x, y);
            ctx.fillText(text, x, y);
          } else if (entry.item.mode === 3) {
            const y = Math.max(12, height - 36 - entry.trackIndex * trackHeight);
            const metrics = ctx.measureText(text);
            const x = Math.max(8, (width - metrics.width) / 2);
            ctx.strokeText(text, x, y);
            ctx.fillText(text, x, y);
          } else {
            const y = 12 + entry.trackIndex * trackHeight;
            const textWidth = ctx.measureText(text).width;
            const x = width - progress * (width + textWidth);
            ctx.strokeText(text, x, y);
            ctx.fillText(text, x, y);
          }
        }
      }
      ctx.restore();
    };

    const stopLoop = () => {
      if (rafId !== null) {
        cancelAnimationFrame(rafId);
        rafId = null;
      }
    };

    const shouldRun = (): boolean =>
      !disposed &&
      enabled &&
      !video.paused &&
      !video.ended &&
      (typeof document === 'undefined' || !document.hidden);

    const tick = () => {
      rafId = null;
      if (!shouldRun()) return;
      drawFrame();
      rafId = requestAnimationFrame(tick);
    };

    const startOrStop = () => {
      if (shouldRun()) {
        if (rafId === null) {
          rafId = requestAnimationFrame(tick);
        }
      } else {
        stopLoop();
        if (!enabled) {
          clearCanvas();
        } else {
          drawFrame();
        }
      }
    };

    syncCanvasSize();
    drawFrame();
    startOrStop();

    const handleSeeked = () => {
      drawFrame();
    };

    video.addEventListener('play', startOrStop);
    video.addEventListener('pause', startOrStop);
    video.addEventListener('ended', startOrStop);
    video.addEventListener('seeked', handleSeeked);
    document.addEventListener('visibilitychange', startOrStop);

    let observer: ResizeObserver | null = null;
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(() => {
        syncCanvasSize();
        drawFrame();
      });
      observer.observe(canvas);
    }

    return () => {
      disposed = true;
      stopLoop();
      video.removeEventListener('play', startOrStop);
      video.removeEventListener('pause', startOrStop);
      video.removeEventListener('ended', startOrStop);
      video.removeEventListener('seeked', handleSeeked);
      document.removeEventListener('visibilitychange', startOrStop);
      observer?.disconnect();
    };
  }, [videoRef, schedulerRef, enabled, dataVersion]);

  return <canvas ref={canvasRef} className="ks-danmaku-canvas" aria-hidden="true" />;
}
