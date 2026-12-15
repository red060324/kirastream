package rag

import (
	"context"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

type IndexedAnime struct {
	Anime   domain.AnimeSummary
	Tags    []string
	Summary string
	Vector  []float32
}

type RecommendHit struct {
	Anime          domain.AnimeSummary `json:"anime"`
	Tags           []string            `json:"tags"`
	Summary        string              `json:"summary"`
	Score          float64             `json:"score"`
	MatchedReasons []string            `json:"matchedReasons"`
}

// HybridIndex performs RRF (Reciprocal Rank Fusion) over dense vector similarity
// and lexical/tag matching with graceful thread-safe reindexing.
type HybridIndex struct {
	mu            sync.RWMutex
	embedder      Embedder
	docs          []IndexedAnime
	lastReindexed time.Time
}

func NewHybridIndex(embedder Embedder) *HybridIndex {
	if embedder == nil {
		embedder = NewLocalHashedEmbedder()
	}
	idx := &HybridIndex{embedder: embedder}
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	if err := idx.Reindex(ctx, DefaultSeedCorpus()); err != nil {
		// Graceful fallback to local embedder if remote embedding API is temporarily unreachable at boot.
		idx.embedder = NewLocalHashedEmbedder()
		_ = idx.Reindex(context.Background(), DefaultSeedCorpus())
	}
	return idx
}

func docEmbedText(doc IndexedAnime) string {
	return fmt.Sprintf("%s %s %s %s", doc.Anime.TitleCn, doc.Anime.Title, strings.Join(doc.Tags, " "), doc.Summary)
}

func (idx *HybridIndex) Reindex(ctx context.Context, corpus []IndexedAnime) error {
	built := make([]IndexedAnime, len(corpus))
	copy(built, corpus)

	if batchEmb, ok := idx.embedder.(BatchEmbedder); ok && len(built) > 0 {
		texts := make([]string, len(built))
		for i, doc := range built {
			texts[i] = docEmbedText(doc)
		}
		vecs, err := batchEmb.EmbedBatch(ctx, texts)
		if err != nil {
			return err
		}
		for i := range built {
			built[i].Vector = vecs[i]
		}
	} else {
		for i, doc := range built {
			vec, err := idx.embedder.Embed(ctx, docEmbedText(doc))
			if err != nil {
				return err
			}
			built[i].Vector = vec
		}
	}

	idx.mu.Lock()
	idx.docs = built
	idx.lastReindexed = time.Now().UTC()
	idx.mu.Unlock()
	return nil
}

// FindByTitle looks up an indexed anime by normalized Chinese or original title.
func (idx *HybridIndex) FindByTitle(title string) (IndexedAnime, bool) {
	norm := normalizeLookupTitle(title)
	if norm == "" {
		return IndexedAnime{}, false
	}
	idx.mu.RLock()
	defer idx.mu.RUnlock()
	for _, d := range idx.docs {
		if normalizeLookupTitle(d.Anime.TitleCn) == norm || normalizeLookupTitle(d.Anime.Title) == norm {
			return d, true
		}
	}
	for _, d := range idx.docs {
		cn := normalizeLookupTitle(d.Anime.TitleCn)
		if cn != "" && (strings.Contains(cn, norm) || strings.Contains(norm, cn)) {
			return d, true
		}
	}
	return IndexedAnime{}, false
}

// Upsert dynamically enriches the in-memory vector index with newly discovered Bangumi anime.
func (idx *HybridIndex) Upsert(ctx context.Context, doc IndexedAnime) {
	if doc.Anime.BgmID <= 0 {
		return
	}
	idx.mu.RLock()
	for _, existing := range idx.docs {
		if existing.Anime.BgmID == doc.Anime.BgmID {
			idx.mu.RUnlock()
			return
		}
	}
	emb := idx.embedder
	idx.mu.RUnlock()

	vec, err := emb.Embed(ctx, docEmbedText(doc))
	if err != nil {
		return
	}
	doc.Vector = vec

	idx.mu.Lock()
	defer idx.mu.Unlock()
	for _, existing := range idx.docs {
		if existing.Anime.BgmID == doc.Anime.BgmID {
			return
		}
	}
	idx.docs = append(idx.docs, doc)
}

func normalizeLookupTitle(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	replacer := strings.NewReplacer(" ", "", "！", "", "!", "", "：", "", ":", "", "·", "", "、", "", "《", "", "》", "", "-", "")
	return replacer.Replace(s)
}

func (idx *HybridIndex) Status() (mode, model string, count int, lastReindexed time.Time) {
	idx.mu.RLock()
	defer idx.mu.RUnlock()
	return idx.embedder.Mode(), idx.embedder.ModelName(), len(idx.docs), idx.lastReindexed
}

func (idx *HybridIndex) Search(ctx context.Context, query string, topK int) ([]RecommendHit, error) {
	if topK <= 0 || topK > 20 {
		topK = 5
	}
	qVec, err := idx.embedder.Embed(ctx, query)
	if err != nil {
		return nil, err
	}

	idx.mu.RLock()
	docs := make([]IndexedAnime, len(idx.docs))
	copy(docs, idx.docs)
	idx.mu.RUnlock()

	if len(docs) == 0 {
		return []RecommendHit{}, nil
	}

	type scored struct {
		i     int
		score float64
	}
	vecScores := make([]scored, len(docs))
	lexScores := make([]scored, len(docs))
	reasonsByDoc := make([][]string, len(docs))
	qLower := strings.ToLower(query)

	for i, d := range docs {
		vecScores[i] = scored{i: i, score: CosineSimilarity(qVec, d.Vector)}
		lex, reasons := lexicalTagScore(qLower, d)
		lexScores[i] = scored{i: i, score: lex}
		reasonsByDoc[i] = reasons
	}

	sort.Slice(vecScores, func(a, b int) bool { return vecScores[a].score > vecScores[b].score })
	sort.Slice(lexScores, func(a, b int) bool { return lexScores[a].score > lexScores[b].score })

	rrf := make([]float64, len(docs))
	const k = 60.0
	for rank, item := range vecScores {
		rrf[item.i] += 1.0 / (k + float64(rank+1))
	}
	for rank, item := range lexScores {
		if item.score > 0 {
			rrf[item.i] += 1.0 / (k + float64(rank+1))
		}
	}

	finalOrder := make([]scored, len(docs))
	for i, d := range docs {
		finalOrder[i] = scored{i: i, score: rrf[i] + 0.0005*d.Anime.Rating}
	}
	sort.Slice(finalOrder, func(a, b int) bool { return finalOrder[a].score > finalOrder[b].score })

	if topK > len(finalOrder) {
		topK = len(finalOrder)
	}
	maxRRF := finalOrder[0].score
	if maxRRF <= 0 {
		maxRRF = 1
	}

	hits := make([]RecommendHit, 0, topK)
	for _, entry := range finalOrder[:topK] {
		d := docs[entry.i]
		reasons := reasonsByDoc[entry.i]
		if len(reasons) == 0 {
			reasons = []string{"语义向量高度相似"}
		}
		hits = append(hits, RecommendHit{
			Anime:          d.Anime,
			Tags:           d.Tags,
			Summary:        d.Summary,
			Score:          entry.score / maxRRF,
			MatchedReasons: reasons,
		})
	}
	return hits, nil
}

func lexicalTagScore(qLower string, doc IndexedAnime) (float64, []string) {
	score := 0.0
	reasons := make([]string, 0, 4)

	for _, tag := range doc.Tags {
		if strings.Contains(qLower, strings.ToLower(tag)) {
			score += 3.0
			reasons = append(reasons, "命中标签: "+tag)
		}
	}
	if doc.Anime.TitleCn != "" && strings.Contains(qLower, strings.ToLower(doc.Anime.TitleCn)) {
		score += 5.0
		reasons = append(reasons, "标题匹配")
	}
	for _, cluster := range synonymClusters {
		queryHas := false
		docHas := false
		matchedLabel := ""
		for _, kw := range cluster {
			if strings.Contains(qLower, kw) {
				queryHas = true
				matchedLabel = kw
			}
			for _, tag := range doc.Tags {
				if strings.Contains(strings.ToLower(tag), kw) {
					docHas = true
				}
			}
		}
		if queryHas && docHas {
			score += 2.0
			if len(reasons) < 4 {
				reasons = append(reasons, "氛围契合: "+matchedLabel)
			}
		}
	}
	return score, reasons
}

// DefaultSeedCorpus provides a rich multi-genre curated Chinese anime index with accelerated covers.
func DefaultSeedCorpus() []IndexedAnime {
	return defaultCuratedCorpus()
}
