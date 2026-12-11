package transport_test

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

func TestSyncHandler_OptimisticLockCASAndFingerprints(t *testing.T) {
	store := repository.NewMemorySyncStore()
	mux := http.NewServeMux()
	transport.NewSyncHandler(store).RegisterRoutes(mux)

	// 1. Initial write with expectedVersion=0 succeeds -> version=1
	rec1 := httptest.NewRecorder()
	mux.ServeHTTP(rec1, httptest.NewRequest(
		http.MethodPut,
		"/api/v1/sync/progress/101",
		bytes.NewBufferString(`{"profileId":"red","positionMs":45000,"durationMs":1440000,"deviceName":"Pixel 9","expectedVersion":0}`),
	))
	if rec1.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d: %s", rec1.Code, rec1.Body.String())
	}
	var p1 domain.WatchProgress
	_ = json.NewDecoder(rec1.Body).Decode(&p1)
	if p1.Version != 1 || p1.PositionMs != 45000 {
		t.Fatalf("unexpected progress: %+v", p1)
	}

	// 2. Stale write with expectedVersion=0 returns 409 Conflict with latest snapshot
	recConflict := httptest.NewRecorder()
	mux.ServeHTTP(recConflict, httptest.NewRequest(
		http.MethodPut,
		"/api/v1/sync/progress/101",
		bytes.NewBufferString(`{"profileId":"red","positionMs":12000,"deviceName":"MacBook","expectedVersion":0}`),
	))
	if recConflict.Code != http.StatusConflict {
		t.Fatalf("expected 409 Conflict, got %d", recConflict.Code)
	}
	var conflict transport.ProgressConflictResponse
	_ = json.NewDecoder(recConflict.Body).Decode(&conflict)
	if conflict.Latest.Version != 1 || conflict.Latest.PositionMs != 45000 {
		t.Fatalf("expected latest snapshot in 409 body, got %+v", conflict)
	}

	// 3. Valid 32-hex MD5 fingerprint round-trip + invalid hash rejected
	badHash := httptest.NewRecorder()
	mux.ServeHTTP(badHash, httptest.NewRequest(http.MethodGet, "/api/v1/media/fingerprints/not-md5", nil))
	if badHash.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for invalid md5, got %d", badHash.Code)
	}

	goodHash := "d41d8cd98f00b204e9800998ecf8427e"
	putFP := httptest.NewRecorder()
	mux.ServeHTTP(putFP, httptest.NewRequest(
		http.MethodPut,
		"/api/v1/media/fingerprints/"+goodHash,
		bytes.NewBufferString(`{"episodeId":101,"fileSize":524288000,"titleHint":"Ep01.mkv"}`),
	))
	if putFP.Code != http.StatusOK {
		t.Fatalf("expected 200 for fingerprint put, got %d", putFP.Code)
	}
}

func TestAdminHandler_LockFreeACFilterHotReloadUnderConcurrency(t *testing.T) {
	danmakuStore := repository.NewMemoryDanmakuStore()
	hub := transport.NewDanmakuHub()
	defer hub.Close()
	danmakuSvc := service.NewDanmakuServiceWithWords(danmakuStore, []string{"旧违禁词"}, hub)
	syncStore := repository.NewMemorySyncStore()

	mux := http.NewServeMux()
	transport.NewAdminHandler("0.3.0", "", hub, danmakuSvc, syncStore).RegisterRoutes(mux)

	// Concurrently send danmakus while hot-reloading AC filter dictionary via Admin API.
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		for i := range 50 {
			_, _ = danmakuSvc.Send(domain.SendDanmakuInput{
				EpisodeID: 1,
				TimeMs:    i * 100,
				Content:   "测试新热更词是否安全",
			})
		}
	}()
	go func() {
		defer wg.Done()
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(
			http.MethodPost,
			"/api/v1/admin/filter/words",
			bytes.NewBufferString(`{"word":"新热更词"}`),
		))
		if rec.Code != http.StatusOK {
			t.Errorf("expected 200 adding filter word, got %d", rec.Code)
		}
	}()
	wg.Wait()

	// Subsequent danmaku must be masked by the newly hot-reloaded AC matcher.
	saved, err := danmakuSvc.Send(domain.SendDanmakuInput{
		EpisodeID: 1,
		TimeMs:    9999,
		Content:   "包含新热更词的弹幕",
	})
	if err != nil || saved.Content != "包含****的弹幕" {
		t.Fatalf("expected hot-reloaded AC filter to mask word, got %+v err=%v", saved, err)
	}

	overviewRec := httptest.NewRecorder()
	mux.ServeHTTP(overviewRec, httptest.NewRequest(http.MethodGet, "/api/v1/admin/overview", nil))
	if overviewRec.Code != http.StatusOK {
		t.Fatalf("expected 200 overview, got %d", overviewRec.Code)
	}
}
