package transport

import (
	"context"
	"encoding/json"
	"log"
	"net/http"
	"os"
	"strings"

	"github.com/red060324/kirastream/services/api/internal/service"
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
		changelog = "上线二次元简约正式桌面图标、杭州 ECS 零缓存 Bangumi 原图封面透传、一起看同设备重连静默接管去重、单文件 MP4 三路并发 Range 预读与 2.5s 快速续播，并净化播放缓冲界面。"
	}
	return NewLiveAppVersionHandler(func(context.Context) (service.AppVersion, error) {
		return service.AppVersion{
			LatestVersion: latestVersion, MinSupportedVersion: "0.1.0",
			DownloadURL: downloadURL, Changelog: changelog,
		}, nil
	})
}

func NewLiveAppVersionHandler(current func(context.Context) (service.AppVersion, error)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		version, err := current(r.Context())
		if err != nil {
			log.Print("[ota] trusted version unavailable, check host records")
			writeJSON(w, http.StatusServiceUnavailable, ErrorResponse{Code: "UPSTREAM_UNAVAILABLE", Message: "version unavailable"})
			return
		}
		writeJSON(w, http.StatusOK, AppVersionResponse{
			LatestVersion:       version.LatestVersion,
			MinSupportedVersion: version.MinSupportedVersion,
			DownloadURL:         version.DownloadURL,
			Changelog:           version.Changelog,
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
