package transport_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

func TestAppVersionContract(t *testing.T) {
	t.Setenv("KIRASTREAM_RELEASE_CHANGELOG", " ")
	legacy := transport.NewAppVersionHandler("", "")
	check := func(h http.HandlerFunc, want map[string]string) {
		t.Helper()
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest("GET", "/api/v1/app/version", nil))
		if rec.Code != 200 || rec.Header().Get("Content-Type") != "application/json; charset=utf-8" || rec.Header().Get("Location") != "" {
			t.Fatal(rec.Result().Status, rec.Header())
		}
		var body map[string]string
		if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
			t.Fatal(err)
		}
		if _, found := want["changelog"]; !found {
			if body["changelog"] == "" {
				t.Fatal("missing default changelog")
			}
			want["changelog"] = body["changelog"]
		}
		if !reflect.DeepEqual(body, want) {
			t.Fatalf("got %+v, want %+v", body, want)
		}
	}
	check(legacy, map[string]string{"latestVersion": "1.0.0", "minSupportedVersion": "0.1.0", "downloadUrl": "https://github.com/red060324/kirastream/releases/latest"})
	t.Setenv("KIRASTREAM_RELEASE_CHANGELOG", " 原说明 ")
	check(transport.NewAppVersionHandler("1.8.0", "page"), map[string]string{"latestVersion": "1.8.0", "minSupportedVersion": "0.1.0", "downloadUrl": "page", "changelog": "原说明"})
	calls := 0
	value := service.AppVersion{LatestVersion: "1.8.0", MinSupportedVersion: "0.1.0", DownloadURL: "page", Changelog: "原说明"}
	h := transport.NewLiveAppVersionHandler(func(ctx context.Context) (service.AppVersion, error) {
		calls++
		if calls > 2 {
			return service.AppVersion{}, errors.New("private /etc/secret")
		}
		return value, nil
	})
	check(h, map[string]string{"latestVersion": "1.8.0", "minSupportedVersion": "0.1.0", "downloadUrl": "page", "changelog": "原说明"})
	value.LatestVersion, value.DownloadURL, value.Changelog = "1.8.1", "apk", "新说明"
	check(h, map[string]string{"latestVersion": "1.8.1", "minSupportedVersion": "0.1.0", "downloadUrl": "apk", "changelog": "新说明"})
	for _, method := range []string{"POST", "HEAD", "DELETE", "GET"} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest(method, "/api/v1/app/version", nil))
		want := http.StatusMethodNotAllowed
		if method == "GET" {
			want = http.StatusServiceUnavailable
		}
		if rec.Code != want || strings.Contains(rec.Body.String(), "secret") || strings.Contains(rec.Body.String(), "latestVersion") {
			t.Fatalf("unsafe failure: %d %s", rec.Code, rec.Body.String())
		}
	}
	if calls != 3 {
		t.Fatalf("expected one read per GET, got %d", calls)
	}
}

func TestHealthHandler(t *testing.T) {
	handler := transport.NewHealthHandler("0.1.0")

	t.Run("GET returns 200 and expected JSON contract", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodGet, "/healthz", nil)
		rec := httptest.NewRecorder()

		handler.ServeHTTP(rec, req)

		if rec.Code != http.StatusOK {
			t.Fatalf("expected status 200, got %d", rec.Code)
		}

		var body transport.HealthResponse
		if err := json.NewDecoder(rec.Body).Decode(&body); err != nil {
			t.Fatalf("failed to decode JSON: %v", err)
		}
		if body.Status != "ok" || body.Service != "kirastream-api" || body.Version != "0.1.0" {
			t.Fatalf("unexpected payload: %+v", body)
		}
	})

	t.Run("POST returns 405 Method Not Allowed", func(t *testing.T) {
		req := httptest.NewRequest(http.MethodPost, "/healthz", nil)
		rec := httptest.NewRecorder()

		handler.ServeHTTP(rec, req)

		if rec.Code != http.StatusMethodNotAllowed {
			t.Fatalf("expected status 405, got %d", rec.Code)
		}
	})
}
