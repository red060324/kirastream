package transport

import (
	"bytes"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) {
	return f(r)
}

func TestImageProxyHandler_AllowsBangumiPicAndRejectsUnsafePaths(t *testing.T) {
	var seenUpstreamURL string
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			seenUpstreamURL = r.URL.String()
			return &http.Response{
				StatusCode: http.StatusOK,
				Header: http.Header{
					"Content-Type":  []string{"image/jpeg"},
					"Cache-Control": []string{"public, max-age=2592000"},
				},
				Body: io.NopCloser(bytes.NewReader([]byte("jpeg-bytes"))),
			}, nil
		}),
	}

	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).RegisterRoutes(mux)

	// 1. Valid Bangumi cover path passes through cleanly
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/api/v1/img/pic/cover/l/f6/0f/604826_2XWRN.jpg", nil)
	mux.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", rec.Code)
	}
	if seenUpstreamURL != "https://proxy.redverse.top/img/pic/cover/l/f6/0f/604826_2XWRN.jpg" {
		t.Fatalf("unexpected upstream url: %s", seenUpstreamURL)
	}
	if rec.Header().Get("Content-Type") != "image/jpeg" {
		t.Fatalf("expected image/jpeg, got %s", rec.Header().Get("Content-Type"))
	}
	if rec.Body.String() != "jpeg-bytes" {
		t.Fatalf("unexpected body: %q", rec.Body.String())
	}

	// 2. Non-pic path rejected with 400
	recBad := httptest.NewRecorder()
	reqBad := httptest.NewRequest(http.MethodGet, "/api/v1/img/video.mp4", nil)
	mux.ServeHTTP(recBad, reqBad)
	if recBad.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for non-pic path, got %d", recBad.Code)
	}

	// 3. Path traversal rejected with 400
	recTrav := httptest.NewRecorder()
	reqTrav := httptest.NewRequest(http.MethodGet, "/api/v1/img/pic/..%2F..%2Fetc/passwd", nil)
	mux.ServeHTTP(recTrav, reqTrav)
	if recTrav.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for traversal path, got %d", recTrav.Code)
	}
}

func TestCoverSizes(t *testing.T) {
	for _, path := range []string{"pic/cover/l/x.jpg", "r/400/pic/cover/l/x.jpg", "r/800/pic/cover/l/x.jpg"} {
		if !isAllowedBangumiCoverPath(path) {
			t.Error(path)
		}
	}
	for _, path := range []string{"r/900/pic/a", "r/400/pic/../x", "pic/http://example.com", "r/400/pic/%2f", "pic/a?b"} {
		if isAllowedBangumiCoverPath(path) {
			t.Error(path)
		}
	}
}
