package transport_test

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

func TestAiHandler_RecommendAndReindex(t *testing.T) {
	aiSvc := service.NewAiService(rag.NewHybridIndex(rag.NewLocalHashedEmbedder()))
	mux := http.NewServeMux()
	transport.NewAiHandler(aiSvc, "").RegisterRoutes(mux)

	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest(
		http.MethodPost,
		"/api/v1/ai/recommend",
		bytes.NewBufferString(`{"query":"硬核科幻悬疑时间轮回烧脑反转","topK":3}`),
	))
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d: %s", rec.Code, rec.Body.String())
	}
	var resp transport.AiRecommendResponse
	if err := json.NewDecoder(rec.Body).Decode(&resp); err != nil {
		t.Fatalf("decode failed: %v", err)
	}
	if len(resp.Items) == 0 || resp.Items[0].Anime.BgmID != 10380 {
		t.Fatalf("expected Steins;Gate (10380) as top hit, got %+v", resp.Items)
	}

	reindexRec := httptest.NewRecorder()
	mux.ServeHTTP(reindexRec, httptest.NewRequest(http.MethodPost, "/api/v1/admin/ai/reindex", nil))
	if reindexRec.Code != http.StatusOK {
		t.Fatalf("expected 200 on reindex, got %d", reindexRec.Code)
	}
}
