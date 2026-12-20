package transport

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
	"github.com/red060324/kirastream/services/api/internal/domain"
)

type accessSink struct {
	mu      sync.Mutex
	entries []map[string]any
}

func (s *accessSink) Write(data []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var item map[string]any
	if err := json.Unmarshal(data, &item); err != nil {
		return 0, err
	}
	s.entries = append(s.entries, item)
	return len(data), nil
}

func (s *accessSink) get(t *testing.T, n int) map[string]any {
	t.Helper()
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.entries) != n {
		t.Fatalf("expected %d logs, got %v", n, s.entries)
	}
	return s.entries[n-1]
}

func TestAccessLogRequests(t *testing.T) {
	var sink accessSink
	mux := http.NewServeMux()
	started, release := make(chan struct{}), make(chan struct{})
	mux.HandleFunc("GET /api/v1/example/{id}", func(w http.ResponseWriter, r *http.Request) {
		if r.PathValue("id") == "slow" {
			close(started)
			<-release
			w.WriteHeader(202)
			return
		}
		fmt.Fprint(w, "ok")
	})
	server := httptest.NewServer(WithAccessLog(mux, mux, log.New(&sink, "", 0)))
	defer server.Close()
	get := func(id string) {
		res, err := server.Client().Get(server.URL + "/api/v1/example/" + id)
		if err != nil {
			t.Error(err)
			return
		}
		res.Body.Close()
	}
	done := make(chan struct{})
	go func() { defer close(done); get("slow") }()
	select {
	case <-started:
	case <-time.After(3 * time.Second):
		close(release)
		t.Fatal("not started")
	}
	get("fast")
	close(release)
	<-done
	last := sink.get(t, 2)
	first := sink.entries[0]
	if first["request_id"] == nil || first["request_id"] == last["request_id"] || first["status"] != float64(200) || last["status"] != float64(202) {
		t.Fatal(sink.entries)
	}
	for _, v := range sink.entries {
		if v["route"] != "/api/v1/example/{id}" || v["method"] != "GET" || v["duration_ms"] == nil || v["time"] == nil {
			t.Fatal(v)
		}
	}
}

func TestAccessLogPrivacyAndShortCircuits(t *testing.T) {
	var out bytes.Buffer
	mux := http.NewServeMux()
	mux.HandleFunc("POST /secret/{name}", func(w http.ResponseWriter, r *http.Request) {
		writeDomainError(w, fmt.Errorf("SENTINELerr: %w", domain.ErrUpstreamUnavailable))
	})
	h := WithAccessLog(mux, WithCORS(NewIPRateLimiter(.00001, 1).Middleware(mux)), log.New(&out, "", 0))
	for i, tc := range []struct {
		verb   string
		status int
		code   string
	}{{"OPTIONS", 204, ""}, {"POST", 503, "UPSTREAM_UNAVAILABLE"}, {"POST", 429, "RATE_LIMITED"}} {
		r := httptest.NewRequest(tc.verb, "/secret/SENTINELpath?token=SENTINELquery", strings.NewReader("SENTINELbody"))
		r.Header.Set("Cookie", "SENTINELcookie")
		r.Header.Set("X-Request-ID", "SENTINELid")
		r.Header.Set("Authorization", "SENTINELheader")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != tc.status || (i == 2 && w.Header().Get("Retry-After") != "1") || w.Header().Get("Access-Control-Allow-Origin") != "*" {
			t.Fatal(w)
		}
		if strings.Contains(out.String(), "SENTINEL") || bytes.Count(out.Bytes(), []byte("\n")) != 1 || !strings.Contains(out.String(), tc.code) {
			t.Fatal(out.String())
		}
		var record map[string]any
		if json.Unmarshal(out.Bytes(), &record) != nil || record["status"] != float64(tc.status) {
			t.Fatal(record)
		}
		out.Reset()
	}
	h = WithAccessLog(mux, mux, log.New(&out, "", 0))
	for _, path := range []string{"/SENTINELmissing", "//SENTINELredirect", "/secret/SENTINELpath/../SENTINEL"} {
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", path, nil))
	}
	if strings.Contains(out.String(), "SENTINEL") || bytes.Count(out.Bytes(), []byte("\n")) != 3 {
		t.Fatal(out.String())
	}
}

func TestAccessLogDomainAndCancellation(t *testing.T) {
	for _, tc := range []struct {
		err    error
		status int
		code   string
	}{{domain.ErrInvalidParam, 400, "INVALID_PARAM"}, {domain.ErrNotFound, 404, "NOT_FOUND"}, {domain.ErrUpstreamUnavailable, 503, "UPSTREAM_UNAVAILABLE"}, {errors.New("private"), 500, "INTERNAL_ERROR"}} {
		var out bytes.Buffer
		h := WithAccessLog(http.NewServeMux(), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { writeDomainError(w, tc.err) }), log.New(&out, "", 0))
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("GET", "/", nil))
		if w.Code != tc.status || !strings.Contains(out.String(), tc.code) || strings.Contains(out.String(), "private") {
			t.Fatal(w.Code, out.String())
		}
	}
	for _, sent := range []bool{false, true} {
		ctx, cancel := context.WithCancel(context.Background())
		var out bytes.Buffer
		h := WithAccessLog(http.NewServeMux(), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if sent {
				w.WriteHeader(201)
			}
			cancel()
		}), log.New(&out, "", 0))
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", "/", nil).WithContext(ctx))
		if !strings.Contains(out.String(), "cancelled") || strings.Contains(out.String(), `"status":200`) || sent && !strings.Contains(out.String(), "201") {
			t.Fatal(out.String())
		}
	}
}

type logFailure struct{}

func (logFailure) Write([]byte) (int, error) { return 0, io.ErrClosedPipe }
func TestAccessLogWriterContract(t *testing.T) {
	for _, flush := range []bool{false, true} {
		rec := httptest.NewRecorder()
		var w http.ResponseWriter = rec
		if !flush {
			w = struct{ http.ResponseWriter }{rec}
		}
		WithAccessLog(http.NewServeMux(), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			f, ok := w.(http.Flusher)
			if ok != flush {
				t.Fatal("flush capability changed")
			}
			if _, ok := w.(http.Hijacker); ok {
				t.Fatal("unexpected hijacker")
			}
			if ok {
				f.Flush()
			}
			io.WriteString(w, "stream")
		}), log.New(logFailure{}, "", 0)).ServeHTTP(w, httptest.NewRequest("GET", "/", nil))
		if rec.Flushed != flush || rec.Body.String() != "stream" || rec.Code != 200 {
			t.Fatal(rec)
		}
	}
}

type failedHijackWrite struct{ *httptest.ResponseRecorder }

func (w failedHijackWrite) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	a, b := net.Pipe()
	b.Close()
	return a, bufio.NewReadWriter(bufio.NewReader(a), bufio.NewWriter(a)), nil
}

func TestAccessLogWebSockets(t *testing.T) {
	dm := NewDanmakuHub()
	defer dm.Close()
	wp := NewWatchPartyHub()
	defer wp.Close()
	mux := http.NewServeMux()
	NewDanmakuHandler(nil, dm).RegisterRoutes(mux)
	wp.RegisterRoutes(mux)
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest("POST", "/api/v1/watch-party/rooms", strings.NewReader(`{"hostName":"test","episodeId":42,"title":"demo","streamUrl":"https://example.invalid/sample"}`)))
	var room CreateWatchPartyResponse
	if json.Unmarshal(rec.Body.Bytes(), &room) != nil || room.RoomCode == "" {
		t.Fatal(rec.Body)
	}
	for path, kind := range map[string]string{"/api/v1/watch-party/ws?room=" + room.RoomCode + "&user=demo": "room_state", "/api/v1/ws/danmaku/42": "room_stats"} {
		var sink accessSink
		h := WithAccessLog(mux, WithCORS(mux), log.New(&sink, "", 0))
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("GET", path, nil))
		if entry := sink.get(t, 1); w.Code < 400 || entry["status"] != float64(w.Code) {
			t.Fatal(entry)
		}
		r := httptest.NewRequest("GET", path, nil)
		r.Header.Set("Upgrade", "websocket")
		r.Header.Set("Connection", "upgrade")
		r.Header.Set("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
		r.Header.Set("Sec-WebSocket-Version", "13")
		h.ServeHTTP(failedHijackWrite{httptest.NewRecorder()}, r)
		if v := sink.get(t, 2); v["outcome"] != "upgrade_failed" || v["status"] != nil {
			t.Fatal(v)
		}
		done := make(chan struct{})
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { defer close(done); h.ServeHTTP(w, r) }))
		c, resp, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+path, nil)
		if err != nil {
			srv.Close()
			t.Fatal(err, resp)
		}
		c.SetReadDeadline(time.Now().Add(3 * time.Second))
		var frame struct {
			Type string `json:"type"`
		}
		if err := c.ReadJSON(&frame); err != nil || frame.Type != kind {
			c.Close()
			t.Fatal(err, frame)
		}
		if v := sink.get(t, 3); v["status"] != float64(101) {
			t.Fatal(v)
		}
		c.Close()
		select {
		case <-done:
		case <-time.After(3 * time.Second):
			t.Fatal("socket handler did not return")
		}
		srv.Close()
		sink.get(t, 3)
	}
}
