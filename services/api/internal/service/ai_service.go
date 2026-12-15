package service

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
)

type AiIndexStatus struct {
	Mode            string    `json:"mode"`
	Model           string    `json:"model"`
	LLMModel        string    `json:"llmModel,omitempty"`
	IndexedCount    int       `json:"indexedCount"`
	LastReindexedAt time.Time `json:"lastReindexedAt"`
}

type AiService struct {
	index   *rag.HybridIndex
	bailian *rag.BailianRecommender
}

func NewAiService(index *rag.HybridIndex, bailian ...*rag.BailianRecommender) *AiService {
	var b *rag.BailianRecommender
	if len(bailian) > 0 {
		b = bailian[0]
	}
	return &AiService{index: index, bailian: b}
}

func (s *AiService) Recommend(ctx context.Context, rawQuery string, topK int) ([]rag.RecommendHit, string, error) {
	q := strings.TrimSpace(rawQuery)
	if q == "" {
		return nil, "", fmt.Errorf("%w: query cannot be empty", domain.ErrInvalidParam)
	}
	if s.bailian != nil && s.bailian.Enabled() {
		if hits, err := s.bailian.Recommend(ctx, q, topK); err == nil && len(hits) > 0 {
			return hits, "bailian-" + s.bailian.ModelName(), nil
		}
	}
	hits, err := s.index.Search(ctx, q, topK)
	if err != nil {
		return nil, "", err
	}
	mode, _, _, _ := s.index.Status()
	return hits, mode, nil
}

func (s *AiService) IndexStatus() AiIndexStatus {
	mode, model, count, ts := s.index.Status()
	llmModel := ""
	if s.bailian != nil && s.bailian.Enabled() {
		llmModel = s.bailian.ModelName()
		mode = "bailian-" + llmModel
	}
	return AiIndexStatus{
		Mode:            mode,
		Model:           model,
		LLMModel:        llmModel,
		IndexedCount:    count,
		LastReindexedAt: ts,
	}
}

func (s *AiService) ReindexDefault(ctx context.Context) (AiIndexStatus, error) {
	if err := s.index.Reindex(ctx, rag.DefaultSeedCorpus()); err != nil {
		return AiIndexStatus{}, err
	}
	return s.IndexStatus(), nil
}
