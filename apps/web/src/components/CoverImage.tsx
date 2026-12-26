import { useEffect, useState } from 'react';
import { useAppServices } from '../context/AppServicesContext';
import {
  buildFallbackCoverUrl,
  buildPrimaryCoverUrl,
  nextCoverStateOnError,
  type CoverLoadState,
  type CoverVariant,
} from '../domain/coverUrl';

interface CoverImageProps {
  rawUrl: string;
  alt: string;
  variant?: CoverVariant;
  className?: string;
}

export function CoverImage({ rawUrl, alt, variant = 400, className }: CoverImageProps) {
  const { apiClient, coverLimiter } = useAppServices();
  const primaryUrl = buildPrimaryCoverUrl(rawUrl, variant);
  const fallbackUrl = buildFallbackCoverUrl(rawUrl, variant, apiClient.baseUrl);

  const [state, setState] = useState<CoverLoadState>(() => (primaryUrl ? 'primary' : 'placeholder'));

  useEffect(() => {
    setState(primaryUrl ? 'primary' : 'placeholder');
  }, [primaryUrl]);

  useEffect(() => {
    if (state !== 'queued_fallback' || !fallbackUrl) {
      return;
    }
    const controller = new AbortController();
    const handle = coverLimiter.acquire(controller.signal);
    let active = true;

    void handle.promise.then((granted) => {
      if (!active || !granted) return;
      setState('fallback');
    });

    return () => {
      active = false;
      controller.abort();
      handle.cancel();
    };
  }, [state, fallbackUrl, coverLimiter]);

  const handleError = () => {
    setState((prev) => nextCoverStateOnError(prev, Boolean(fallbackUrl)));
  };

  const activeSrc =
    state === 'primary' ? primaryUrl : state === 'fallback' ? fallbackUrl : null;

  return (
    <div className={className ? `ks-cover-frame ${className}` : 'ks-cover-frame'}>
      {activeSrc ? (
        <img
          src={activeSrc}
          alt={alt}
          loading="lazy"
          decoding="async"
          referrerPolicy="no-referrer"
          className="ks-cover-img"
          onError={handleError}
        />
      ) : (
        <div className="ks-cover-placeholder" aria-label={alt}>
          {state === 'queued_fallback' ? '加载封面中…' : alt || '暂无封面'}
        </div>
      )}
    </div>
  );
}
