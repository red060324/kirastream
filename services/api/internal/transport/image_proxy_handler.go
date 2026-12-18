package transport

import (
	"io"
	"net/http"
	"os"
	"regexp"
	"strings"
	"time"
)

const (
	defaultUpstreamImageProxy = "https://proxy.redverse.top/img/"
	maxImageProxyBytes        = 10 * 1024 * 1024 // 10 MB safety cap per cover
)

// ImageProxyHandler provides a strictly allowlisted, stateless pass-through proxy
// for public Bangumi cover images (`pic/...`).
// Zero server-side disk or memory storage: upstream Cloudflare caches for 30 days
// and Android Coil caches locally on the device.
type ImageProxyHandler struct {
	upstreamBase string
	httpClient   *http.Client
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
			Timeout: 15 * time.Second,
		}
	}
	return &ImageProxyHandler{
		upstreamBase: base,
		httpClient:   httpClient,
	}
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

	targetURL := h.upstreamBase + imgPath
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, targetURL, nil)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, ErrorResponse{
			Code:    "UPSTREAM_ERROR",
			Message: "failed to construct upstream image request",
		})
		return
	}
	req.Header.Set("User-Agent", "KiraStream/1.5.9 (+https://github.com/red060324/kirastream)")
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

	if ct := resp.Header.Get("Content-Type"); ct != "" {
		w.Header().Set("Content-Type", ct)
	} else {
		w.Header().Set("Content-Type", "image/jpeg")
	}
	if etag := resp.Header.Get("ETag"); etag != "" {
		w.Header().Set("ETag", etag)
	}
	if cc := resp.Header.Get("Cache-Control"); cc != "" {
		w.Header().Set("Cache-Control", cc)
	} else {
		w.Header().Set("Cache-Control", "public, max-age=2592000")
	}
	w.WriteHeader(http.StatusOK)
	_, _ = io.Copy(w, io.LimitReader(resp.Body, maxImageProxyBytes))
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
