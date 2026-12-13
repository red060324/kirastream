package transport_test

import (
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/transport"
)

func TestIPRateLimiter_EnforcesBurstPerIPAndConcurrencySafe(t *testing.T) {
	limiter := transport.NewIPRateLimiter(0.01, 2)
	protected := limiter.Middleware(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))

	makeReq := func(ip string) int {
		req := httptest.NewRequest(http.MethodPost, "/api/v1/danmaku/1", nil)
		req.RemoteAddr = ip + ":12345"
		rec := httptest.NewRecorder()
		protected.ServeHTTP(rec, req)
		return rec.Code
	}

	if code := makeReq("10.0.0.1"); code != http.StatusOK {
		t.Fatalf("req 1 expected 200, got %d", code)
	}
	if code := makeReq("10.0.0.1"); code != http.StatusOK {
		t.Fatalf("req 2 expected 200, got %d", code)
	}
	if code := makeReq("10.0.0.1"); code != http.StatusTooManyRequests {
		t.Fatalf("req 3 expected 429, got %d", code)
	}
	// Separate IP must remain unaffected.
	if code := makeReq("10.0.0.2"); code != http.StatusOK {
		t.Fatalf("other IP expected 200, got %d", code)
	}

	var wg sync.WaitGroup
	for range 16 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			_ = makeReq("10.0.0.3")
		}()
	}
	wg.Wait()
}
