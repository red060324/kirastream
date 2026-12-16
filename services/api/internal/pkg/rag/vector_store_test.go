package rag

import (
	"context"
	"sort"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

type countingEmbedder struct {
	inner Embedder
	calls atomic.Int32
}

func (e *countingEmbedder) Mode() string      { return e.inner.Mode() }
func (e *countingEmbedder) ModelName() string { return e.inner.ModelName() }
func (e *countingEmbedder) Embed(ctx context.Context, text string) ([]float32, error) {
	e.calls.Add(1)
	return e.inner.Embed(ctx, text)
}

type fakeVectorStore struct {
	schemaCalled bool
	docs         map[int64]IndexedAnime
	hashes       map[int64]string
	models       map[int64]string
	updatedAt    time.Time
}

func newFakeVectorStore() *fakeVectorStore {
	return &fakeVectorStore{
		docs:   make(map[int64]IndexedAnime),
		hashes: make(map[int64]string),
		models: make(map[int64]string),
	}
}

func (f *fakeVectorStore) EnsureSchema(context.Context) error {
	f.schemaCalled = true
	return nil
}

func (f *fakeVectorStore) ExistingHashes(_ context.Context, embedModel string) (map[int64]string, error) {
	out := make(map[int64]string)
	for id, m := range f.models {
		if m == embedModel {
			out[id] = f.hashes[id]
		}
	}
	return out, nil
}

func (f *fakeVectorStore) UpsertBatch(_ context.Context, embedModel string, docs []IndexedAnime, hashes map[int64]string) error {
	for _, d := range docs {
		f.docs[d.Anime.BgmID] = d
		f.hashes[d.Anime.BgmID] = hashes[d.Anime.BgmID]
		f.models[d.Anime.BgmID] = embedModel
	}
	f.updatedAt = time.Now().UTC()
	return nil
}

func (f *fakeVectorStore) SearchDense(_ context.Context, embedModel string, queryVec []float32, limit int) ([]VectorSearchHit, error) {
	hits := make([]VectorSearchHit, 0, len(f.docs))
	for id, d := range f.docs {
		if f.models[id] != embedModel {
			continue
		}
		hits = append(hits, VectorSearchHit{
			Doc:        d,
			Similarity: CosineSimilarity(queryVec, d.Vector),
		})
	}
	sort.Slice(hits, func(a, b int) bool { return hits[a].Similarity > hits[b].Similarity })
	if len(hits) > limit {
		hits = hits[:limit]
	}
	return hits, nil
}

func (f *fakeVectorStore) SearchLexical(_ context.Context, embedModel string, query string, limit int) ([]IndexedAnime, error) {
	q := strings.ToLower(strings.TrimSpace(query))
	out := make([]IndexedAnime, 0)
	for id, d := range f.docs {
		if f.models[id] != embedModel {
			continue
		}
		if strings.Contains(strings.ToLower(d.Anime.TitleCn), q) || strings.Contains(strings.ToLower(d.Summary), q) {
			out = append(out, d)
		}
	}
	if len(out) > limit {
		out = out[:limit]
	}
	return out, nil
}

func (f *fakeVectorStore) Count(_ context.Context, embedModel string) (int, time.Time, error) {
	n := 0
	for _, m := range f.models {
		if m == embedModel {
			n++
		}
	}
	return n, f.updatedAt, nil
}

type fakeRecommendCache struct {
	data map[string][]RecommendHit
}

func (c *fakeRecommendCache) Get(_ context.Context, key string) ([]RecommendHit, bool) {
	v, ok := c.data[key]
	return v, ok
}

func (c *fakeRecommendCache) Set(_ context.Context, key string, hits []RecommendHit, _ time.Duration) {
	c.data[key] = hits
}

func TestHybridIndexWithVectorStore_SkipsReembedOnRestartAndKeepsMemoryEmpty(t *testing.T) {
	store := newFakeVectorStore()
	emb1 := &countingEmbedder{inner: NewLocalHashedEmbedder()}

	idx1 := NewHybridIndexWithStore(emb1, store)
	if !store.schemaCalled {
		t.Fatalf("expected EnsureSchema to be called")
	}
	if len(idx1.docs) != 0 {
		t.Fatalf("expected zero in-memory docs when backed by VectorStore, got %d", len(idx1.docs))
	}
	firstBootCalls := emb1.calls.Load()
	if firstBootCalls == 0 {
		t.Fatalf("expected initial boot to embed seed corpus")
	}

	mode, _, count, _ := idx1.Status()
	if !strings.HasSuffix(mode, "+pgvector") {
		t.Fatalf("expected +pgvector mode suffix, got %q", mode)
	}
	if count != len(DefaultSeedCorpus()) {
		t.Fatalf("expected %d stored vectors, got %d", len(DefaultSeedCorpus()), count)
	}

	// Simulate container restart against the same persistent VectorStore: 0 embed calls should occur!
	emb2 := &countingEmbedder{inner: NewLocalHashedEmbedder()}
	idx2 := NewHybridIndexWithStore(emb2, store)
	if emb2.calls.Load() != 0 {
		t.Fatalf("expected 0 embedding calls on restart with cached hashes, got %d", emb2.calls.Load())
	}

	hits, err := idx2.Search(context.Background(), "治愈 精灵 旅行", 3)
	if err != nil {
		t.Fatalf("search failed: %v", err)
	}
	if len(hits) != 3 {
		t.Fatalf("expected 3 hits, got %d", len(hits))
	}
}

func TestBailianRecommender_ExternalCacheSkipsLLMAndGoMap(t *testing.T) {
	cache := &fakeRecommendCache{
		data: map[string][]RecommendHit{
			"治愈日常:3": {
				{
					Anime: domain.AnimeSummary{BgmID: 400602, TitleCn: "葬送的芙莉莲"},
					Score: 0.99,
				},
			},
		},
	}
	rec := NewBailianRecommender("http://127.0.0.1:1", "test-key", "qwen-plus", nil, nil, nil)
	rec.SetCache(cache)

	hits, err := rec.Recommend(context.Background(), "治愈日常", 3)
	if err != nil {
		t.Fatalf("expected external cache hit, got err: %v", err)
	}
	if len(hits) != 1 || hits[0].Anime.BgmID != 400602 {
		t.Fatalf("unexpected cached hits: %+v", hits)
	}
	if len(rec.cache) != 0 {
		t.Fatalf("expected Go in-memory map to remain empty when external cache is set")
	}
}
