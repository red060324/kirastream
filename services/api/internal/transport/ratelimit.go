package transport

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

type ipBucket struct {
	tokens   float64
	lastSeen time.Time
}

// IPRateLimiter implements a lightweight per-IP token bucket middleware
// with bounded memory via lazy stale-entry eviction.
type IPRateLimiter struct {
	mu          sync.Mutex
	buckets     map[string]*ipBucket
	ratePerSec  float64
	burst       float64
	nowFn       func() time.Time
	lastCleanup time.Time
}

func NewIPRateLimiter(ratePerSec, burst float64) *IPRateLimiter {
	if ratePerSec <= 0 {
		ratePerSec = 5
	}
	if burst < 1 {
		burst = 10
	}
	now := time.Now()
	return &IPRateLimiter{
		buckets:     make(map[string]*ipBucket),
		ratePerSec:  ratePerSec,
		burst:       burst,
		nowFn:       time.Now,
		lastCleanup: now,
	}
}

func (l *IPRateLimiter) Allow(ip string) bool {
	now := l.nowFn()
	l.mu.Lock()
	defer l.mu.Unlock()

	// Evict stale IP entries every 5 minutes to keep memory strictly bounded.
	if now.Sub(l.lastCleanup) >= 5*time.Minute {
		for k, b := range l.buckets {
			if now.Sub(b.lastSeen) >= 10*time.Minute {
				delete(l.buckets, k)
			}
		}
		l.lastCleanup = now
	}

	b, ok := l.buckets[ip]
	if !ok {
		l.buckets[ip] = &ipBucket{
			tokens:   l.burst - 1,
			lastSeen: now,
		}
		return true
	}

	elapsed := now.Sub(b.lastSeen).Seconds()
	if elapsed > 0 {
		b.tokens += elapsed * l.ratePerSec
		if b.tokens > l.burst {
			b.tokens = l.burst
		}
		b.lastSeen = now
	}

	if b.tokens < 1.0 {
		return false
	}
	b.tokens -= 1.0
	return true
}

func (l *IPRateLimiter) Middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodOptions || r.URL.Path == "/healthz" {
			next.ServeHTTP(w, r)
			return
		}
		if !l.Allow(extractClientIP(r)) {
			w.Header().Set("Retry-After", "1")
			writeJSON(w, http.StatusTooManyRequests, ErrorResponse{
				Code:    "RATE_LIMITED",
				Message: "too many requests, please retry shortly",
			})
			return
		}
		next.ServeHTTP(w, r)
	})
}

func extractClientIP(r *http.Request) string {
	if xff := strings.TrimSpace(r.Header.Get("X-Forwarded-For")); xff != "" {
		if idx := strings.IndexByte(xff, ','); idx >= 0 {
			xff = xff[:idx]
		}
		if trimmed := strings.TrimSpace(xff); trimmed != "" {
			return trimmed
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err == nil && host != "" {
		return host
	}
	return r.RemoteAddr
}
