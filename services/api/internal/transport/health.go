package transport

import (
	"encoding/json"
	"net/http"
	"os"
	"strings"
)

// HealthResponse matches docs/api/openapi.yaml#/components/schemas/HealthResponse.
type HealthResponse struct {
	Status  string `json:"status"`
	Service string `json:"service"`
	Version string `json:"version"`
}

// AppVersionResponse advertises latest release metadata for Android/Desktop update checks.
type AppVersionResponse struct {
	LatestVersion       string `json:"latestVersion"`
	MinSupportedVersion string `json:"minSupportedVersion"`
	DownloadURL         string `json:"downloadUrl"`
	Changelog           string `json:"changelog"`
}

// NewAppVersionHandler returns the public client version check endpoint.
func NewAppVersionHandler(latestVersion, downloadURL string) http.HandlerFunc {
	if latestVersion == "" {
		latestVersion = "1.0.0"
	}
	if downloadURL == "" {
		downloadURL = "https://github.com/red060324/kirastream/releases/latest"
	}
	changelog := strings.TrimSpace(os.Getenv("KIRASTREAM_RELEASE_CHANGELOG"))
	if changelog == "" {
		changelog = "修复大文件 MP4（尾部 moov / Cloudflare 冷回源）播放失败问题：按格式分流（MP4 直连 Range 播放、HLS 走本地缓存 3 路并发预取）、主播放器超时放宽至 25s、首帧就绪后启动预取防抢网，并清理详情页调试入口。"
	}
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		writeJSON(w, http.StatusOK, AppVersionResponse{
			LatestVersion:       latestVersion,
			MinSupportedVersion: "0.1.0",
			DownloadURL:         downloadURL,
			Changelog:           changelog,
		})
	}
}

// NewHealthHandler returns a standard liveness HTTP handler.
func NewHealthHandler(version string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.WriteHeader(http.StatusOK)
		_ = json.NewEncoder(w).Encode(HealthResponse{
			Status:  "ok",
			Service: "kirastream-api",
			Version: version,
		})
	}
}
