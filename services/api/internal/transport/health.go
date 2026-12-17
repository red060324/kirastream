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
		changelog = "修复播放页与子页面顶部双重状态栏留白；重构推荐页为「热度总榜 / 近期热播 / 高分榜 + 题材筛选弹窗」并支持排序与题材自由叠加；修复推荐流分页截断问题，恢复无限下拉刷番。"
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
