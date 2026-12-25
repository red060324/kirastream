package transport

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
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

// V-1.a & V-1.b: Disk cache hit on repeat fetch + 304 Not Modified on matching If-None-Match.
func TestImageProxyHandler_DiskCacheHitAndConditional304(t *testing.T) {
	var upstreamCalls atomic.Int32
	payload := []byte("fake-jpeg-payload-v1")
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			upstreamCalls.Add(1)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header: http.Header{
					"Content-Type":  []string{"image/jpeg"},
					"Etag":          []string{`"v1"`},
					"Cache-Control": []string{"public, max-age=2592000"},
				},
				Body: io.NopCloser(bytes.NewReader(payload)),
			}, nil
		}),
	}

	cacheDir := t.TempDir()
	cache := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	const target = "/api/v1/img/pic/cover/l/f6/0f/604826_2XWRN.jpg"

	// First request: MISS, fetches upstream and writes to disk.
	rec1 := httptest.NewRecorder()
	mux.ServeHTTP(rec1, httptest.NewRequest(http.MethodGet, target, nil))
	if rec1.Code != http.StatusOK {
		t.Fatalf("first request expected 200, got %d", rec1.Code)
	}
	if !bytes.Equal(rec1.Body.Bytes(), payload) {
		t.Fatalf("first request body mismatch: got %q", rec1.Body.String())
	}
	if rec1.Header().Get("ETag") != `"v1"` {
		t.Fatalf("expected ETag \"v1\", got %q", rec1.Header().Get("ETag"))
	}
	if rec1.Header().Get("X-Kira-Image-Cache") != "MISS" {
		t.Fatalf("expected X-Kira-Image-Cache=MISS, got %q", rec1.Header().Get("X-Kira-Image-Cache"))
	}

	// Second request: HIT from local disk cache, upstream count stays 1.
	rec2 := httptest.NewRecorder()
	mux.ServeHTTP(rec2, httptest.NewRequest(http.MethodGet, target, nil))
	if rec2.Code != http.StatusOK {
		t.Fatalf("second request expected 200, got %d", rec2.Code)
	}
	if !bytes.Equal(rec2.Body.Bytes(), payload) {
		t.Fatalf("second request body mismatch: got %q", rec2.Body.String())
	}
	if rec2.Header().Get("Content-Type") != "image/jpeg" || rec2.Header().Get("ETag") != `"v1"` {
		t.Fatalf("second request headers mismatch: ct=%q etag=%q", rec2.Header().Get("Content-Type"), rec2.Header().Get("ETag"))
	}
	if rec2.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected X-Kira-Image-Cache=HIT, got %q", rec2.Header().Get("X-Kira-Image-Cache"))
	}
	if got := upstreamCalls.Load(); got != 1 {
		t.Fatalf("expected upstream calls == 1 after second request, got %d", got)
	}

	// Third request (V-1.b): matching If-None-Match returns 304 Not Modified with empty body.
	rec3 := httptest.NewRecorder()
	req3 := httptest.NewRequest(http.MethodGet, target, nil)
	req3.Header.Set("If-None-Match", `"v1"`)
	mux.ServeHTTP(rec3, req3)
	if rec3.Code != http.StatusNotModified {
		t.Fatalf("third request expected 304, got %d", rec3.Code)
	}
	if rec3.Body.Len() != 0 {
		t.Fatalf("expected empty 304 body, got %d bytes", rec3.Body.Len())
	}
	if got := upstreamCalls.Load(); got != 1 {
		t.Fatalf("expected upstream calls == 1 after 304, got %d", got)
	}

	// Verify cold restart reloads in-memory index from disk without re-fetching upstream.
	reloadedCache := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	mux2 := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(reloadedCache).RegisterRoutes(mux2)
	rec4 := httptest.NewRecorder()
	mux2.ServeHTTP(rec4, httptest.NewRequest(http.MethodGet, target, nil))
	if rec4.Code != http.StatusOK || rec4.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected HIT after cache reload, got code=%d status=%q", rec4.Code, rec4.Header().Get("X-Kira-Image-Cache"))
	}
	if got := upstreamCalls.Load(); got != 1 {
		t.Fatalf("expected upstream calls == 1 after reload HIT, got %d", got)
	}
}

// V-2.a: 10 concurrent requests deduplicated by singleflight with atomic write and zero leftover .tmp files.
func TestImageProxyHandler_SingleflightConcurrentDedup(t *testing.T) {
	var upstreamCalls atomic.Int32
	payload := bytes.Repeat([]byte("A"), 4096)
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			upstreamCalls.Add(1)
			time.Sleep(50 * time.Millisecond)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header: http.Header{
					"Content-Type": []string{"image/webp"},
					"Etag":         []string{`"sf-1"`},
				},
				Body: io.NopCloser(bytes.NewReader(payload)),
			}, nil
		}),
	}

	cacheDir := t.TempDir()
	cache := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	const workers = 10
	start := make(chan struct{})
	var wg sync.WaitGroup
	errs := make(chan string, workers)

	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			rec := httptest.NewRecorder()
			req := httptest.NewRequest(http.MethodGet, "/api/v1/img/pic/cover/l/13/c5/400602_ZI8Y9.jpg", nil)
			mux.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				errs <- "unexpected status"
				return
			}
			if !bytes.Equal(rec.Body.Bytes(), payload) {
				errs <- "body mismatch"
			}
		}()
	}

	close(start)
	wg.Wait()
	close(errs)

	for e := range errs {
		t.Fatalf("concurrent request failed: %s", e)
	}
	if got := upstreamCalls.Load(); got != 1 {
		t.Fatalf("expected singleflight to coalesce into 1 upstream call, got %d", got)
	}

	// Verify no leftover .tmp files remain on disk.
	entries, err := os.ReadDir(cacheDir)
	if err != nil {
		t.Fatalf("read cache dir: %v", err)
	}
	for _, de := range entries {
		if strings.Contains(de.Name(), ".tmp.") {
			t.Fatalf("found leftover temp file: %s", de.Name())
		}
	}
}

// V-2.b: Cancelling one caller in a concurrent singleflight group must not abort sibling callers.
func TestImageProxyHandler_SingleflightCallerCancelIsolation(t *testing.T) {
	var upstreamCalls atomic.Int32
	upstreamStarted := make(chan struct{}, 1)
	releaseUpstream := make(chan struct{})
	payload := []byte("shared-cover-bytes")

	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			upstreamCalls.Add(1)
			select {
			case upstreamStarted <- struct{}{}:
			default:
			}
			<-releaseUpstream
			if r.Context().Err() != nil {
				return nil, r.Context().Err()
			}
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader(payload)),
			}, nil
		}),
	}

	cache := NewImageDiskCache(t.TempDir(), 1024*1024, time.Hour)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	const target = "/api/v1/img/pic/cover/l/cancel/test.jpg"

	// Caller 0 initiates upstream fetch, then cancels its context mid-flight.
	ctx0, cancel0 := context.WithCancel(context.Background())
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodGet, target, nil).WithContext(ctx0)
		mux.ServeHTTP(rec, req)
	}()

	<-upstreamStarted

	// Launch 4 sibling callers joining the same singleflight group.
	const siblings = 4
	siblingErrs := make(chan string, siblings)
	var siblingJoined sync.WaitGroup
	for i := 0; i < siblings; i++ {
		siblingJoined.Add(1)
		wg.Add(1)
		go func() {
			defer wg.Done()
			siblingJoined.Done()
			rec := httptest.NewRecorder()
			req := httptest.NewRequest(http.MethodGet, target, nil)
			mux.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK || !bytes.Equal(rec.Body.Bytes(), payload) {
				siblingErrs <- "sibling failed"
			}
		}()
	}

	siblingJoined.Wait()
	time.Sleep(20 * time.Millisecond)
	cancel0()
	time.Sleep(20 * time.Millisecond)
	close(releaseUpstream)
	wg.Wait()
	close(siblingErrs)

	for e := range siblingErrs {
		t.Fatalf("sibling request failed after caller 0 cancel: %s", e)
	}
	if got := upstreamCalls.Load(); got != 1 {
		t.Fatalf("expected 1 upstream call total, got %d", got)
	}
}

// V-3.a: LRU eviction respects maxBytes and keeps recently accessed hot entries.
func TestImageProxyHandler_LRUEvictionRespectsHotEntryAndMaxBytes(t *testing.T) {
	var mu sync.Mutex
	callsByPath := make(map[string]int)

	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			mu.Lock()
			callsByPath[r.URL.Path]++
			mu.Unlock()
			body := bytes.Repeat([]byte(r.URL.Path[len(r.URL.Path)-5:len(r.URL.Path)-4]), 100)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader(body)),
			}, nil
		}),
	}

	cache := NewImageDiskCache(t.TempDir(), 250, time.Hour)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	fetch := func(path string) *httptest.ResponseRecorder {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/img/"+path, nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("request %s expected 200, got %d", path, rec.Code)
		}
		return rec
	}

	// Write A (100B), write B (100B), hit A (refreshes A), write C (100B -> total 300B > 250B -> evicts B).
	fetch("pic/cover/l/a.jpg")
	fetch("pic/cover/l/b.jpg")
	recAHit := fetch("pic/cover/l/a.jpg")
	if recAHit.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected A to HIT before C write")
	}
	fetch("pic/cover/l/c.jpg")

	if got := cache.TotalBytes(); got > 250 {
		t.Fatalf("expected cache TotalBytes <= 250, got %d", got)
	}

	// A and C should still be cached (HIT), while B must miss and re-fetch upstream.
	if rec := fetch("pic/cover/l/a.jpg"); rec.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected hot entry A to remain cached, got %q", rec.Header().Get("X-Kira-Image-Cache"))
	}
	if rec := fetch("pic/cover/l/c.jpg"); rec.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected newly written C to remain cached, got %q", rec.Header().Get("X-Kira-Image-Cache"))
	}
	if rec := fetch("pic/cover/l/b.jpg"); rec.Header().Get("X-Kira-Image-Cache") != "MISS" {
		t.Fatalf("expected cold entry B to be evicted and MISS, got %q", rec.Header().Get("X-Kira-Image-Cache"))
	}

	mu.Lock()
	defer mu.Unlock()
	if callsByPath["/img/pic/cover/l/a.jpg"] != 1 {
		t.Fatalf("expected A upstream calls == 1, got %d", callsByPath["/img/pic/cover/l/a.jpg"])
	}
	if callsByPath["/img/pic/cover/l/c.jpg"] != 1 {
		t.Fatalf("expected C upstream calls == 1, got %d", callsByPath["/img/pic/cover/l/c.jpg"])
	}
	if callsByPath["/img/pic/cover/l/b.jpg"] != 2 {
		t.Fatalf("expected B upstream calls == 2 after eviction, got %d", callsByPath["/img/pic/cover/l/b.jpg"])
	}
}

// V-3.b: Expired entry re-fetches upstream and updates cached content.
func TestImageProxyHandler_TTLExpirationRefreshesEntry(t *testing.T) {
	var upstreamCalls atomic.Int32
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			n := upstreamCalls.Add(1)
			body := []byte("v1-image")
			if n >= 2 {
				body = []byte("v2-image")
			}
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader(body)),
			}, nil
		}),
	}

	cache := NewImageDiskCache(t.TempDir(), 1024*1024, 60*time.Millisecond)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	const target = "/api/v1/img/pic/cover/l/ttl/item.jpg"
	rec1 := httptest.NewRecorder()
	mux.ServeHTTP(rec1, httptest.NewRequest(http.MethodGet, target, nil))
	if rec1.Code != http.StatusOK || rec1.Body.String() != "v1-image" {
		t.Fatalf("unexpected first response: code=%d body=%q", rec1.Code, rec1.Body.String())
	}

	time.Sleep(90 * time.Millisecond)

	rec2 := httptest.NewRecorder()
	mux.ServeHTTP(rec2, httptest.NewRequest(http.MethodGet, target, nil))
	if rec2.Code != http.StatusOK || rec2.Body.String() != "v2-image" {
		t.Fatalf("expected refreshed v2-image after TTL, got code=%d body=%q", rec2.Code, rec2.Body.String())
	}
	if got := upstreamCalls.Load(); got != 2 {
		t.Fatalf("expected 2 upstream calls after TTL expiry, got %d", got)
	}

	// Third immediate fetch should HIT the refreshed v2 cache.
	rec3 := httptest.NewRecorder()
	mux.ServeHTTP(rec3, httptest.NewRequest(http.MethodGet, target, nil))
	if rec3.Code != http.StatusOK || rec3.Body.String() != "v2-image" || rec3.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected HIT for refreshed v2-image, got code=%d status=%q body=%q", rec3.Code, rec3.Header().Get("X-Kira-Image-Cache"), rec3.Body.String())
	}
	if got := upstreamCalls.Load(); got != 2 {
		t.Fatalf("expected upstream calls to stay 2, got %d", got)
	}
}

// V-4.a: Upstream 404/502, non-image Content-Type, and oversized responses are never cached.
func TestImageProxyHandler_RejectsAndNeverCachesErrorsNonImagesOrOversized(t *testing.T) {
	cases := []struct {
		name        string
		path        string
		status      int
		contentType string
		body        []byte
	}{
		{name: "404", path: "pic/cover/l/err404.jpg", status: http.StatusNotFound, contentType: "text/plain", body: []byte("not found")},
		{name: "502", path: "pic/cover/l/err502.jpg", status: http.StatusBadGateway, contentType: "text/html", body: []byte("bad gateway")},
		{name: "200-html", path: "pic/cover/l/html.jpg", status: http.StatusOK, contentType: "text/html; charset=utf-8", body: []byte("<html>blocked</html>")},
		{name: "oversized", path: "pic/cover/l/huge.jpg", status: http.StatusOK, contentType: "image/jpeg", body: bytes.Repeat([]byte("X"), 65)},
	}

	cacheDir := t.TempDir()
	cache := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	cache.maxEntryBytes = 64

	for _, tc := range cases {
		tc := tc
		t.Run(tc.name, func(t *testing.T) {
			client := &http.Client{
				Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
					return &http.Response{
						StatusCode: tc.status,
						Header:     http.Header{"Content-Type": []string{tc.contentType}},
						Body:       io.NopCloser(bytes.NewReader(tc.body)),
					}, nil
				}),
			}
			handler := NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache)
			handler.maxEntryBytes = 64
			mux := http.NewServeMux()
			handler.RegisterRoutes(mux)

			rec := httptest.NewRecorder()
			mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/img/"+tc.path, nil))
			if rec.Code != http.StatusBadGateway {
				t.Fatalf("case %s expected 502, got %d", tc.name, rec.Code)
			}
		})
	}

	entries, err := os.ReadDir(cacheDir)
	if err != nil {
		t.Fatalf("read cache dir: %v", err)
	}
	if len(entries) != 0 {
		t.Fatalf("expected 0 cached files after error/invalid/oversized responses, got %d", len(entries))
	}
}

// V-4.b: Unwritable cache directory degrades gracefully and corrupted metadata self-heals.
func TestImageProxyHandler_GracefulDegradationAndCorruptionSelfHeal(t *testing.T) {
	// Subcase 1: Unwritable cache path (regular file blocking directory creation).
	parent := t.TempDir()
	blockerFile := filepath.Join(parent, "not-a-dir")
	if err := os.WriteFile(blockerFile, []byte("file"), 0o644); err != nil {
		t.Fatalf("create blocker file: %v", err)
	}

	payload := []byte("healthy-image-bytes")
	client1 := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader(payload)),
			}, nil
		}),
	}
	unwritableCache := NewImageDiskCache(filepath.Join(blockerFile, "sub"), 1024*1024, time.Hour)
	mux1 := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client1).WithDiskCache(unwritableCache).RegisterRoutes(mux1)

	rec1 := httptest.NewRecorder()
	mux1.ServeHTTP(rec1, httptest.NewRequest(http.MethodGet, "/api/v1/img/pic/cover/l/unwritable.jpg", nil))
	if rec1.Code != http.StatusOK || !bytes.Equal(rec1.Body.Bytes(), payload) {
		t.Fatalf("expected graceful 200 on unwritable cache dir, got code=%d body=%q", rec1.Code, rec1.Body.String())
	}

	// Subcase 2: Corrupted metadata JSON self-heals on next fetch.
	var calls atomic.Int32
	client2 := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			calls.Add(1)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader(payload)),
			}, nil
		}),
	}
	cacheDir := t.TempDir()
	cache2 := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	mux2 := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client2).WithDiskCache(cache2).RegisterRoutes(mux2)

	const imgPath = "pic/cover/l/heal.jpg"
	recInit := httptest.NewRecorder()
	mux2.ServeHTTP(recInit, httptest.NewRequest(http.MethodGet, "/api/v1/img/"+imgPath, nil))
	if recInit.Code != http.StatusOK {
		t.Fatalf("init fetch failed: %d", recInit.Code)
	}

	// Corrupt the metadata JSON file on disk.
	_, metaPath := cache2.entryPaths(cache2.keyHash(imgPath))
	if err := os.WriteFile(metaPath, []byte("{corrupted-json"), 0o644); err != nil {
		t.Fatalf("corrupt meta: %v", err)
	}

	// Next request should detect corruption, re-fetch upstream, return 200, and heal the cache.
	recHealed := httptest.NewRecorder()
	mux2.ServeHTTP(recHealed, httptest.NewRequest(http.MethodGet, "/api/v1/img/"+imgPath, nil))
	if recHealed.Code != http.StatusOK || !bytes.Equal(recHealed.Body.Bytes(), payload) {
		t.Fatalf("expected self-healed 200, got code=%d body=%q", recHealed.Code, recHealed.Body.String())
	}
	if got := calls.Load(); got != 2 {
		t.Fatalf("expected 2 upstream calls after corruption self-heal, got %d", got)
	}

	// Subsequent request should HIT the healed cache entry without re-fetching.
	recPostHeal := httptest.NewRecorder()
	mux2.ServeHTTP(recPostHeal, httptest.NewRequest(http.MethodGet, "/api/v1/img/"+imgPath, nil))
	if recPostHeal.Code != http.StatusOK || recPostHeal.Header().Get("X-Kira-Image-Cache") != "HIT" {
		t.Fatalf("expected HIT after self-heal, got code=%d status=%q", recPostHeal.Code, recPostHeal.Header().Get("X-Kira-Image-Cache"))
	}
	if got := calls.Load(); got != 2 {
		t.Fatalf("expected upstream calls to stay 2 after heal HIT, got %d", got)
	}
}

// V-5.a: Security allowlist still rejects unsafe paths with 400 and writes nothing when cache is enabled.
func TestImageProxyHandler_SecurityAllowlistWithCacheEnabled(t *testing.T) {
	var upstreamCalls atomic.Int32
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			upstreamCalls.Add(1)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader([]byte("x"))),
			}, nil
		}),
	}
	cacheDir := t.TempDir()
	cache := NewImageDiskCache(cacheDir, 1024*1024, time.Hour)
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(cache).RegisterRoutes(mux)

	for _, badPath := range []string{
		"/api/v1/img/video.mp4",
		"/api/v1/img/pic/..%2F..%2Fetc/passwd",
		"/api/v1/img/r/900/pic/a",
	} {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, badPath, nil))
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("path %s expected 400, got %d", badPath, rec.Code)
		}
	}
	if got := upstreamCalls.Load(); got != 0 {
		t.Fatalf("expected 0 upstream calls for unsafe paths, got %d", got)
	}
	entries, err := os.ReadDir(cacheDir)
	if err != nil {
		t.Fatalf("read cache dir: %v", err)
	}
	if len(entries) != 0 {
		t.Fatalf("expected 0 cache files for unsafe paths, got %d", len(entries))
	}
}

// V-5.b: Empty cache dir or maxBytes=0 disables disk cache cleanly (stateless pass-through).
func TestImageProxyHandler_DisabledCachePassesThroughStatelessly(t *testing.T) {
	if c := NewImageDiskCache("", 1024, time.Hour); c != nil {
		t.Fatalf("expected nil cache for empty dir")
	}
	if c := NewImageDiskCache(t.TempDir(), 0, time.Hour); c != nil {
		t.Fatalf("expected nil cache for maxBytes=0")
	}

	var upstreamCalls atomic.Int32
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			upstreamCalls.Add(1)
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"image/jpeg"}},
				Body:       io.NopCloser(bytes.NewReader([]byte("stateless-img"))),
			}, nil
		}),
	}
	mux := http.NewServeMux()
	NewImageProxyHandler("https://proxy.redverse.top/img/", client).WithDiskCache(nil).RegisterRoutes(mux)

	const target = "/api/v1/img/pic/cover/l/stateless.jpg"
	for i := 0; i < 2; i++ {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, target, nil))
		if rec.Code != http.StatusOK || rec.Header().Get("X-Kira-Image-Cache") != "BYPASS" {
			t.Fatalf("iter %d expected 200 BYPASS, got code=%d status=%q", i, rec.Code, rec.Header().Get("X-Kira-Image-Cache"))
		}
	}
	if got := upstreamCalls.Load(); got != 2 {
		t.Fatalf("expected 2 upstream calls in stateless mode, got %d", got)
	}
}
