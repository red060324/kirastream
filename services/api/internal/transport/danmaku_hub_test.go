package transport

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
)

func TestDanmakuHub_ConcurrentBroadcastAndSlowConsumerEviction(t *testing.T) {
	hub := NewDanmakuHub()
	defer hub.Close()

	fast := &wsClient{episodeID: 10, send: make(chan []byte, 128)}
	slow := &wsClient{episodeID: 10, send: make(chan []byte, 1)}

	hub.Register(fast)
	hub.Register(slow)

	if got := hub.RoomOnlineCount(10); got != 2 {
		t.Fatalf("expected 2 clients in room, got %d", got)
	}

	var wg sync.WaitGroup
	for i := range 20 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			hub.BroadcastDanmaku(domain.DanmakuItem{
				ID:        int64(idx + 1),
				EpisodeID: 10,
				TimeMs:    idx * 1000,
				Content:   "高能弹幕",
			})
		}(i)
	}
	wg.Wait()

	// Slow consumer with capacity 1 should have been evicted without deadlocking fast client.
	if got := hub.RoomOnlineCount(10); got != 1 {
		t.Fatalf("expected slow consumer evicted leaving 1 client, got %d", got)
	}
	if len(fast.send) < 20 {
		t.Fatalf("expected fast consumer to receive >=20 frames, got %d", len(fast.send))
	}
}

func TestDanmakuHandler_EndToEndREST(t *testing.T) {
	store := repository.NewMemoryDanmakuStore()
	hub := NewDanmakuHub()
	defer hub.Close()
	svc := service.NewDanmakuService(store, acfilter.New([]string{"广告"}), hub)

	mux := http.NewServeMux()
	NewDanmakuHandler(svc, hub).RegisterRoutes(mux)

	body := bytes.NewBufferString(`{"timeMs":15000,"mode":1,"color":"#FFFFFF","content":"绝了绝了，没有广告！"}`)
	postRec := httptest.NewRecorder()
	mux.ServeHTTP(postRec, httptest.NewRequest(http.MethodPost, "/api/v1/danmaku/77", body))
	if postRec.Code != http.StatusCreated {
		t.Fatalf("expected 201 Created, got %d: %s", postRec.Code, postRec.Body.String())
	}

	getRec := httptest.NewRecorder()
	mux.ServeHTTP(getRec, httptest.NewRequest(http.MethodGet, "/api/v1/danmaku/77?bucket=0", nil))
	if getRec.Code != http.StatusOK {
		t.Fatalf("expected 200 OK, got %d", getRec.Code)
	}
	var resp DanmakuBucketResponse
	if err := json.NewDecoder(getRec.Body).Decode(&resp); err != nil {
		t.Fatalf("decode failed: %v", err)
	}
	if len(resp.Items) != 1 || resp.Items[0].Content != "绝了绝了，没有**！" {
		t.Fatalf("unexpected danmaku items: %+v", resp.Items)
	}
}
