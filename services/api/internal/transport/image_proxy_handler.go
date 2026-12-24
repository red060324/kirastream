package transport

import (
	"context"
	"errors"
	"io"
	"net/http"
	"os"
	"regexp"
	"strings"
	"time"

	"github.com/red060324/kirastream/services/api/internal/pkg/singleflight"
)

const (
	defaultUpstreamImageProxy = "https://proxy.redverse.top/img/"
	maxImageProxyBytes        = 10 * 1024 * 1024 // 10 MB safety cap per cover
	defaultImageFetchTimeout  = 15 * time.Second
)

var (
	errImageUpstreamUnavailable = errors.New("upstream cover image unavailable")
	errImageUpstreamBadStatus   = errors.New("upstream cover image returned non-2xx")
	errImageUpstreamInvalidType = errors.New("upstream cover response is not an image")
	errImageUpstreamTooLarge    = errors.New("upstream cover image exceeds size limit")
)

// ImageProxyHandler provides a strictly allowlisted proxy for public Bangumi
// cover images (`pic/...`). When configured with an ImageDiskCache, valid 200
// image/* covers are atomically cached on local disk with singleflight
// deduplication and bounded LRU eviction; without a cache (or on disk errors),
// it gracefully degrades to stateless pass-through.
type ImageProxyHandler struct {
	upstreamBase    string
	httpClient      *http.Client
	cache           *ImageDiskCache
	group           singleflight.Group[*cachedImageEntry]
	maxEntryBytes   int64
	upstreamTimeout time.Duration
}

func NewImageProxyHandler(upstreamBase string, httpClient *http.Client) *ImageProxyHandler {
	base := strings.TrimSpace(upstreamBase)
	if base == "" {
		base = strings.TrimSpace(os.Getenv("KIRASTREAM_IMAGE_PROXY_URL"))
	}
	if base == "" {
		base = defaultUpstreamImageProxy
	}
	base = strings.TrimRight(base, "/") + "/"
	if httpClient == nil {
		httpClient = &http.Client{
			Timeout: defaultImageFetchTimeout,
		}
	}
	return &ImageProxyHandler{
		upstreamBase:    base,
		httpClient:      httpClient,
		maxEntryBytes:   maxImageProxyBytes,
		upstreamTimeout: defaultImageFetchTimeout,
	}
}

// WithDiskCache attaches an optional bounded local disk cache to the handler.
func (h *ImageProxyHandler) WithDiskCache(cache *ImageDiskCache) *ImageProxyHandler {
	h.cache = cache
	return h
}

func (h *ImageProxyHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/img/{path...}", h.handleGetImage)
}

func (h *ImageProxyHandler) handleGetImage(w http.ResponseWriter, r *http.Request) {
	imgPath := strings.TrimPrefix(strings.TrimSpace(r.PathValue("path")), "/")
	if !isAllowedBangumiCoverPath(imgPath) {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{
			Code:    "INVALID_IMAGE_PATH",
			Message: "only public Bangumi pic/ cover paths are allowed",
		})
		return
	}

	if h.cache == nil {
		h.serveStateless(w, r, imgPath)
		return
	}

	if entry, ok := h.cache.Get(imgPath); ok {
		h.writeCachedEntry(w, r, entry, "HIT")
		return
	}

	// Deduplicate concurrent upstream fetches without coupling shared work to a single caller's cancellation.
	type fetchOutcome struct {
		entry *cachedImageEntry
		err   error
	}
	done := make(chan fetchOutcome, 1)
	go func() {
		entry, err, _ := h.group.Do(imgPath, func() (*cachedImageEntry, error) {
			// Double-check cache in case a prior singleflight just populated it.
			if cached, ok := h.cache.Get(imgPath); ok {
				return cached, nil
			}
			fetched, err := h.fetchUpstreamForCache(imgPath)
			if err != nil {
				return nil, err
			}
			// Best-effort atomic disk write: read-only/full disk degrades gracefully without failing response.
			_ = h.cache.Put(imgPath, fetched)
			return fetched, nil
		})
		done <- fetchOutcome{entry: entry, err: err}
	}()

	select {
	case <-r.Context().Done():
		return
	case res := <-done:
		if res.err != nil {
			h.writeUpstreamError(w, res.err)
			return
		}
		h.writeCachedEntry(w, r, res.entry, "MISS")
	}
}

func (h *ImageProxyHandler) fetchUpstreamForCache(imgPath string) (*cachedImageEntry, error) {
	ctx, cancel := context.WithTimeout(context.Background(), h.upstreamTimeout)
	defer cancel()

	targetURL := h.upstreamBase + imgPath
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return nil, errImageUpstreamUnavailable
	}
	req.Header.Set("User-Agent", "KiraStream/1.6.1 (+https://github.com/red060324/kirastream)")
	req.Header.Set("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")

	resp, err := h.httpClient.Do(req)
	if err != nil {
		return nil, errImageUpstreamUnavailable
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		return nil, errImageUpstreamBadStatus
	}

	ct := strings.TrimSpace(resp.Header.Get("Content-Type"))
	if ct == "" {
		ct = "image/jpeg"
	}
	if !isImageContentType(ct) {
		return nil, errImageUpstreamInvalidType
	}

	limit := h.maxEntryBytes
	if limit <= 0 {
		limit = maxImageProxyBytes
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil {
		return nil, errImageUpstreamUnavailable
	}
	if int64(len(data)) == 0 {
		return nil, errImageUpstreamUnavailable
	}
	if int64(len(data)) > limit {
		return nil, errImageUpstreamTooLarge
	}

	cc := strings.TrimSpace(resp.Header.Get("Cache-Control"))
	if cc == "" {
		cc = "public, max-age=2592000"
	}

	return &cachedImageEntry{
		Data:         data,
		ContentType:  ct,
		ETag:         strings.TrimSpace(resp.Header.Get("ETag")),
		CacheControl: cc,
	}, nil
}

func (h *ImageProxyHandler) writeCachedEntry(w http.ResponseWriter, r *http.Request, entry *cachedImageEntry, cacheStatus string) {
	w.Header().Set("X-Kira-Image-Cache", cacheStatus)
	if entry.ETag != "" {
		w.Header().Set("ETag", entry.ETag)
	}
	if entry.CacheControl != "" {
		w.Header().Set("Cache-Control", entry.CacheControl)
	} else {
		w.Header().Set("Cache-Control", "public, max-age=2592000")
	}

	if entry.ETag != "" && etagMatches(r.Header.Get("If-None-Match"), entry.ETag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}

	if entry.ContentType != "" {
		w.Header().Set("Content-Type", entry.ContentType)
	} else {
		w.Header().Set("Content-Type", "image/jpeg")
	}
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(entry.Data)
}

func (h *ImageProxyHandler) writeUpstreamError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, errImageUpstreamInvalidType):
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_INVALID_CONTENT",
			Message: "upstream cover response is not a valid image",
		})
	case errors.Is(err, errImageUpstreamTooLarge):
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_IMAGE_TOO_LARGE",
			Message: "upstream cover image exceeds maximum allowed size",
		})
	case errors.Is(err, errImageUpstreamBadStatus):
		w.WriteHeader(http.StatusBadGateway)
	default:
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_UNAVAILABLE",
			Message: "upstream cover image unavailable",
		})
	}
}

func (h *ImageProxyHandler) serveStateless(w http.ResponseWriter, r *http.Request, imgPath string) {
	targetURL := h.upstreamBase + imgPath
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, targetURL, nil)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_ERROR",
			Message: "failed to construct upstream image request",
		})
		return
	}
	req.Header.Set("User-Agent", "KiraStream/1.6.1 (+https://github.com/red060324/kirastream)")
	req.Header.Set("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
	if inm := r.Header.Get("If-None-Match"); inm != "" {
		req.Header.Set("If-None-Match", inm)
	}

	resp, err := h.httpClient.Do(req)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_UNAVAILABLE",
			Message: "upstream cover image unavailable",
		})
		return
	}
	defer resp.Body.Close()

	if resp.StatusCode == http.StatusNotModified {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		w.WriteHeader(http.StatusBadGateway)
		return
	}

	ct := strings.TrimSpace(resp.Header.Get("Content-Type"))
	if ct == "" {
		ct = "image/jpeg"
	}
	w.Header().Set("Content-Type", ct)
	if etag := resp.Header.Get("ETag"); etag != "" {
		w.Header().Set("ETag", etag)
	}
	if cc := resp.Header.Get("Cache-Control"); cc != "" {
		w.Header().Set("Cache-Control", cc)
	} else {
		w.Header().Set("Cache-Control", "public, max-age=2592000")
	}
	w.Header().Set("X-Kira-Image-Cache", "BYPASS")
	w.WriteHeader(http.StatusOK)
	limit := h.maxEntryBytes
	if limit <= 0 {
		limit = maxImageProxyBytes
	}
	_, _ = io.Copy(w, io.LimitReader(resp.Body, limit))
}

func etagMatches(ifNoneMatch, etag string) bool {
	inm := strings.TrimSpace(ifNoneMatch)
	if inm == "" || etag == "" {
		return false
	}
	if inm == "*" {
		return true
	}
	normTarget := strings.TrimPrefix(strings.TrimSpace(etag), "W/")
	for _, part := range strings.Split(inm, ",") {
		candidate := strings.TrimPrefix(strings.TrimSpace(part), "W/")
		if candidate == normTarget {
			return true
		}
	}
	return false
}

var coverPath = regexp.MustCompile(`^(r/(400|800)/)?pic/([a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+$`)

func isAllowedBangumiCoverPath(p string) bool {
	if p == "" || !coverPath.MatchString(p) {
		return false
	}
	if strings.Contains(p, "..") || strings.Contains(p, "\\") || strings.Contains(p, "://") {
		return false
	}
	return true
}
