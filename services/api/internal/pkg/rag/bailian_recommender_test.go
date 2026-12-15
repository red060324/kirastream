package rag_test

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

type stubCatalogResolver struct{}

func (stubCatalogResolver) SearchAnimes(_ context.Context, keyword string, _ int) ([]domain.AnimeSummary, error) {
	if strings.Contains(keyword, "银之匙") {
		return []domain.AnimeSummary{
			{
				BgmID:       59664,
				Title:       "銀の匙 Silver Spoon",
				TitleCn:     "银之匙 Silver Spoon",
				CoverURL:    "https://proxy.redverse.top/img/pic/cover/l/59664.jpg",
				AirDate:     "2013-07-11",
				Rating:      8.4,
				RatingCount: 22000,
			},
		}, nil
	}
	return nil, nil
}

func TestBailianRecommender_GroundsOutsideSeedCorpusToRealBangumi(t *testing.T) {
	idx := rag.NewHybridIndex(rag.NewLocalHashedEmbedder())
	client := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			if !strings.HasSuffix(r.URL.Path, "/chat/completions") {
				t.Fatalf("unexpected Bailian URL path: %s", r.URL.Path)
			}
			body := `{"choices":[{"message":{"content":"{\"recommendations\":[{\"titleCn\":\"银之匙 Silver Spoon\",\"titleOrig\":\"銀の匙 Silver Spoon\",\"tags\":[\"日常\",\"农业\",\"治愈\",\"青春\"],\"summary\":\"北海道农业高中的汗水与美食成长物语。\",\"reason\":\"牛姨操刀的北海道农校青春日常，轻松治愈无胃痛，美食细节拉满。\",\"score\":0.96},{\"titleCn\":\"迷宫饭\",\"titleOrig\":\"ダンジョン飯\",\"tags\":[\"奇幻\",\"美食\",\"不刀\"],\"summary\":\"地下城烹饪魔物料理冒险。\",\"reason\":\"硬核魔物美食冒险，全程欢乐下饭。\",\"score\":0.93}]}"}}]}`
			return &http.Response{
				StatusCode: http.StatusOK,
				Header:     http.Header{"Content-Type": []string{"application/json"}},
				Body:       io.NopCloser(strings.NewReader(body)),
			}, nil
		}),
	}

	rec := rag.NewBailianRecommender(
		"https://dashscope.aliyuncs.com/compatible-mode/v1",
		"sk-test-key",
		"qwen-plus",
		idx,
		stubCatalogResolver{},
		client,
	)

	hits, err := rec.Recommend(context.Background(), "适合吃饭看的美食治愈成长番，不要刀子", 4)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if len(hits) != 2 {
		t.Fatalf("expected 2 grounded hits, got %d: %+v", len(hits), hits)
	}
	if hits[0].Anime.BgmID != 59664 || !strings.HasPrefix(hits[0].MatchedReasons[0], "✨ ") {
		t.Fatalf("expected grounded Silver Spoon (59664) with AI reason, got %+v", hits[0])
	}
	if hits[1].Anime.BgmID != 389772 {
		t.Fatalf("expected Dungeon Meshi (389772) from HybridIndex fast match, got %+v", hits[1])
	}
}
