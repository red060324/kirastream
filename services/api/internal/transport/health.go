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
		changelog = "全面重构一起看房间可靠性：房间状态持久化到 Redis（重启不丢）、切去 QQ 分享回来自动无感重连不退房、最后一人主动退房立即销毁/断连冻结进度保活 5 分钟，并补齐底部进度条拖动全房同步。"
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
