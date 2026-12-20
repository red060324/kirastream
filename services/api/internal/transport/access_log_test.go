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
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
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
		var entry accessRecord
		if strings.Contains(out.String(), "SENTINEL") || json.Unmarshal(out.Bytes(), &entry) != nil || entry.Route != "unmatched" {
			t.Fatal(out.String())
		}
		out.Reset()
	}
}

type accessHTTPResult struct {
	status int
	header http.Header
	body   string
	close  bool
}

func accessHTTP(t *testing.T, h http.Handler, method, path, body string) accessHTTPResult {
	t.Helper()
	srv := httptest.NewServer(h)
	defer srv.Close()
	req, err := http.NewRequest(method, srv.URL+path, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	res, err := srv.Client().Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(res.Body)
	if err != nil || res.Proto != "HTTP/1.1" {
		t.Fatal(err, res.Proto)
	}
	res.Header.Del("Date") // Set by net/http independently on each request.
	return accessHTTPResult{res.StatusCode, res.Header, string(data), res.Close}
}

func TestAccessLogOversizedRoomRequest(t *testing.T) {
	wp := NewWatchPartyHub()
	defer wp.Close()
	mux := http.NewServeMux()
	wp.RegisterRoutes(mux)
	const path = "/api/v1/watch-party/rooms"
	body := `{"title":"` + strings.Repeat("x", 17*1024-len(`{"title":""}`)) + `"}`
	var sink accessSink
	base := WithCORS(mux)
	before := accessHTTP(t, base, "POST", path, body)
	after := accessHTTP(t, WithAccessLog(mux, base, log.New(&sink, "", 0)), "POST", path, body)
	if before.status != 400 || !before.close || !strings.Contains(before.body, "invalid JSON body") || !reflect.DeepEqual(before, after) {
		t.Fatalf("before=%+v after=%+v", before, after)
	}
	if v := sink.get(t, 1); v["status"] != float64(400) || v["code"] != "INVALID_PARAM" {
		t.Fatal(v)
	}
}

func TestAccessLogProgressConflict(t *testing.T) {
	mux := http.NewServeMux()
	NewSyncHandler(repository.NewMemorySyncStore()).RegisterRoutes(mux)
	var out bytes.Buffer
	h := WithAccessLog(mux, mux, log.New(&out, "", 0))
	const path = "/api/v1/sync/progress/101"
	const body = `{"profileId":"SENTINELprofile","deviceName":"SENTINELdevice","positionMs":45000,"expectedVersion":0}`
	if res := accessHTTP(t, h, "PUT", path, body); res.status != 200 || strings.Contains(out.String(), "SENTINEL") {
		t.Fatal(res, out.String())
	}
	out.Reset()
	res := accessHTTP(t, h, "PUT", path, body)
	var conflict ProgressConflictResponse
	if res.status != 409 || json.Unmarshal([]byte(res.body), &conflict) != nil || conflict.Code != "VERSION_CONFLICT" ||
		conflict.Latest.Version != 1 || conflict.Latest.DeviceName != "SENTINELdevice" {
		t.Fatal(res)
	}
	var entry accessRecord
	if json.Unmarshal(out.Bytes(), &entry) != nil || entry.Status != 409 || entry.Code != conflict.Code ||
		strings.Contains(out.String(), "SENTINEL") || strings.Contains(out.String(), "latest") {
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

type failedResponseWrite struct{ http.ResponseWriter }

func (failedResponseWrite) Write([]byte) (int, error) { return 0, io.ErrClosedPipe }

func TestAccessLogResponseWriteFailure(t *testing.T) {
	var out bytes.Buffer
	h := WithAccessLog(http.NewServeMux(), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(201)
		if n, err := w.Write([]byte("created")); n != 0 || err != io.ErrClosedPipe {
			t.Fatal(n, err)
		}
	}), log.New(&out, "", 0))
	rec := httptest.NewRecorder()
	h.ServeHTTP(failedResponseWrite{rec}, httptest.NewRequest("POST", "/", nil))
	var entry accessRecord
	if rec.Code != 201 || json.Unmarshal(out.Bytes(), &entry) != nil || entry.Status != 201 ||
		entry.Outcome != "aborted" || strings.Contains(out.String(), io.ErrClosedPipe.Error()) {
		t.Fatal(rec.Code, out.String())
	}
}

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
	base := WithCORS(mux)
	logged := func() (http.Handler, *accessSink) {
		var sink accessSink
		return WithAccessLog(mux, base, log.New(&sink, "", 0)), &sink
	}
	for path, kind := range map[string]string{"/api/v1/watch-party/ws?room=" + room.RoomCode + "&user=demo": "room_state", "/api/v1/ws/danmaku/42": "room_stats"} {
		t.Run(kind+"/invalid", func(t *testing.T) {
			h, sink := logged()
			before := accessHTTP(t, base, "GET", path, "")
			after := accessHTTP(t, h, "GET", path, "")
			if before.status != 400 || before.body == "" || !reflect.DeepEqual(before, after) {
				t.Fatalf("before=%+v after=%+v", before, after)
			}
			if entry := sink.get(t, 1); entry["status"] != float64(after.status) || entry["outcome"] != "upgrade_failed" {
				t.Fatal(entry)
			}
		})
		t.Run(kind+"/write_failure", func(t *testing.T) {
			h, sink := logged()
			r := httptest.NewRequest("GET", path, nil)
			r.Header.Set("Upgrade", "websocket")
			r.Header.Set("Connection", "upgrade")
			r.Header.Set("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
			r.Header.Set("Sec-WebSocket-Version", "13")
			h.ServeHTTP(failedHijackWrite{httptest.NewRecorder()}, r)
			if v := sink.get(t, 1); v["outcome"] != "upgrade_failed" || v["status"] != nil {
				t.Fatal(v)
			}
		})
		t.Run(kind+"/exchange", func(t *testing.T) {
			h, sink := logged()
			done := make(chan struct{}, 2)
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				h.ServeHTTP(w, r)
				done <- struct{}{}
			}))
			t.Cleanup(srv.Close)
			count := 0
			dial := func() *websocket.Conn {
				t.Helper()
				c, resp, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+path, nil)
				if err != nil {
					t.Fatal(err, resp)
				}
				count++
				t.Cleanup(func() {
					c.Close()
					select {
					case <-done:
					case <-time.After(3 * time.Second):
						t.Fatal("socket handler did not return")
					}
					sink.get(t, count)
				})
				c.SetReadDeadline(time.Now().Add(3 * time.Second))
				var frame struct {
					Type string `json:"type"`
				}
				if err := c.ReadJSON(&frame); err != nil || frame.Type != kind {
					t.Fatal(err, frame)
				}
				if v := sink.get(t, count); v["status"] != float64(101) || v["outcome"] != "upgraded" {
					t.Fatal(v)
				}
				return c
			}
			sender := dial()
			if kind == "room_stats" {
				peer := dial()
				ctrl := SyncControlPayload{Action: "seek", PositionMs: 42000, Sender: "host"}
				if err := sender.WriteJSON(wsInboundFrame{Type: "sync_state", Sync: &ctrl}); err != nil {
					t.Fatal(err)
				}
				var frame wsOutboundFrame
				if err := peer.ReadJSON(&frame); err != nil || frame.Type != "sync_state" || frame.Sync == nil || *frame.Sync != ctrl {
					t.Fatal(err, frame)
				}
			} else {
				if err := sender.WriteJSON(watchPartyInbound{Type: "chat", Content: "hello"}); err != nil {
					t.Fatal(err)
				}
				var frame watchPartyOutbound
				if err := sender.ReadJSON(&frame); err != nil || frame.Type != "chat" || frame.Chat == nil ||
					frame.Chat.Sender != "demo" || frame.Chat.Content != "hello" {
					t.Fatal(err, frame)
				}
			}
		})
	}
}
