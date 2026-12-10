import { useEffect, useRef } from 'react';
import { Sparkles, MessageSquare } from 'lucide-react';

interface VideoPlayerProps {
  src: string;
  title: string;
}

export function VideoPlayer({ src, title }: VideoPlayerProps) {
  const videoRef = useRef<HTMLVideoElement | null>(null);

  useEffect(() => {
    const el = videoRef.current;
    return () => {
      // Deterministic media decoder teardown on unmount (AGENTS.md Section 3).
      if (el) {
        el.pause();
        el.removeAttribute('src');
        el.load();
      }
    };
  }, [src]);

  return (
    <div className="player-shell">
      <div className="player-header">
        <div>
          <h2 className="player-title">{title}</h2>
          <p className="player-subtitle">
            Phase 1 基础放映引擎 · 开源 CC 高清演示流（已为 Phase 2 弹幕层与 Phase 3 WebGL Anime4K 预留渲染槽）
          </p>
        </div>
        <div className="player-badges">
          <span className="badge badge-muted">
            <MessageSquare size={14} /> 弹幕引擎 (Phase 2)
          </span>
          <span className="badge badge-muted">
            <Sparkles size={14} /> Anime4K 超分 (Phase 3)
          </span>
        </div>
      </div>

      <div className="player-stage">
        <video
          ref={videoRef}
          className="player-video"
          src={src}
          crossOrigin="anonymous"
          controls
          playsInline
        />
      </div>
    </div>
  );
}
