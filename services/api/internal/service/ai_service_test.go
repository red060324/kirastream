package service_test

import (
	"context"
	"errors"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
	"github.com/red060324/kirastream/services/api/internal/service"
)

func TestAiService_HybridSemanticRecommend(t *testing.T) {
	svc := service.NewAiService(rag.NewHybridIndex(rag.NewLocalHashedEmbedder()))

	if _, _, err := svc.Recommend(context.Background(), "   ", 5); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on blank query, got %v", err)
	}

	hitsFrieren, mode, err := svc.Recommend(context.Background(), "节奏慢热治愈的奇幻精灵公路旅行番", 3)
	if err != nil || mode != "local-hybrid" || len(hitsFrieren) == 0 {
		t.Fatalf("unexpected recommend response: mode=%s len=%d err=%v", mode, len(hitsFrieren), err)
	}
	if hitsFrieren[0].Anime.BgmID != 400602 {
		t.Fatalf("expected Frieren (400602) as top match, got %+v", hitsFrieren[0].Anime)
	}

	hitsBocchi, _, err := svc.Recommend(context.Background(), "社恐少女玩吉他轻音乐乐队搞笑日常", 3)
	if err != nil || len(hitsBocchi) == 0 {
		t.Fatalf("unexpected bocchi response: len=%d err=%v", len(hitsBocchi), err)
	}
	if hitsBocchi[0].Anime.BgmID != 328609 {
		t.Fatalf("expected Bocchi (328609) as top match, got %+v", hitsBocchi[0].Anime)
	}
}

func BenchmarkHybridSearch(b *testing.B) {
	svc := service.NewAiService(rag.NewHybridIndex(rag.NewLocalHashedEmbedder()))
	ctx := context.Background()

	b.ResetTimer()
	for range b.N {
		hits, _, err := svc.Recommend(ctx, "治愈慢热的奇幻冒险公路旅行番", 5)
		if err != nil || len(hits) == 0 {
			b.Fatalf("unexpected benchmark error: %v", err)
		}
	}
}
