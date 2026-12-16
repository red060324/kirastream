package rag

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"time"
)

// VectorSearchHit represents a single dense-vector similarity hit returned by a VectorStore.
type VectorSearchHit struct {
	Doc        IndexedAnime
	Similarity float64
}

// VectorStore persists anime embeddings in an external vector database (e.g., PostgreSQL pgvector)
// so kirastream-api remains stateless and never recomputes unchanged embeddings on restart.
type VectorStore interface {
	EnsureSchema(ctx context.Context) error
	ExistingHashes(ctx context.Context, embedModel string) (map[int64]string, error)
	UpsertBatch(ctx context.Context, embedModel string, docs []IndexedAnime, hashes map[int64]string) error
	SearchDense(ctx context.Context, embedModel string, queryVec []float32, limit int) ([]VectorSearchHit, error)
	SearchLexical(ctx context.Context, embedModel string, query string, limit int) ([]IndexedAnime, error)
	Count(ctx context.Context, embedModel string) (int, time.Time, error)
}

// RecommendCache stores structured AI recommendation results in an external cache (e.g., Redis)
// with bounded TTL eviction instead of unbounded Go process memory.
type RecommendCache interface {
	Get(ctx context.Context, key string) ([]RecommendHit, bool)
	Set(ctx context.Context, key string, hits []RecommendHit, ttl time.Duration)
}

func contentHash(text string) string {
	sum := sha256.Sum256([]byte(text))
	return hex.EncodeToString(sum[:16])
}
