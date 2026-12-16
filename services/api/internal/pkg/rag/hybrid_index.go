package rag

import (
	"context"
	"fmt"
	"log"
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
// and lexical/tag matching. When backed by a VectorStore (e.g., PostgreSQL pgvector),
// embeddings are persisted externally with zero in-memory corpus retention.
type HybridIndex struct {
	mu            sync.RWMutex
	embedder      Embedder
	store         VectorStore
	docs          []IndexedAnime
	lastReindexed time.Time
}

func NewHybridIndex(embedder Embedder) *HybridIndex {
	return NewHybridIndexWithStore(embedder, nil)
}

func NewHybridIndexWithStore(embedder Embedder, store VectorStore) *HybridIndex {
	if embedder == nil {
		embedder = NewLocalHashedEmbedder()
	}
	idx := &HybridIndex{
		embedder: embedder,
		store:    store,
	}
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()

	if store != nil {
		if err := store.EnsureSchema(ctx); err != nil {
			log.Printf("[rag] pgvector schema init failed (%v), falling back to memory index", err)
			idx.store = nil
		} else if err := idx.SyncCorpus(ctx, DefaultSeedCorpus()); err != nil {
			log.Printf("[rag] remote embedding sync failed (%v), falling back to local embedder on pgvector", err)
			idx.embedder = NewLocalHashedEmbedder()
			if syncErr := idx.SyncCorpus(context.Background(), DefaultSeedCorpus()); syncErr != nil {
				log.Printf("[rag] pgvector local sync failed (%v), falling back to memory index", syncErr)
				idx.store = nil
			}
		}
	}

	if idx.store == nil {
		if err := idx.Reindex(ctx, DefaultSeedCorpus()); err != nil {
			// Graceful fallback to local embedder if remote embedding API is temporarily unreachable at boot.
			idx.embedder = NewLocalHashedEmbedder()
			_ = idx.Reindex(context.Background(), DefaultSeedCorpus())
		}
	}
	return idx
}

func docEmbedText(doc IndexedAnime) string {
	return fmt.Sprintf("%s %s %s %s", doc.Anime.TitleCn, doc.Anime.Title, strings.Join(doc.Tags, " "), doc.Summary)
}

// SyncCorpus incrementally embeds only missing or modified entries when backed by a VectorStore,
// avoiding redundant Embedding API calls on container restarts.
func (idx *HybridIndex) SyncCorpus(ctx context.Context, corpus []IndexedAnime) error {
	if idx.store == nil {
		return idx.Reindex(ctx, corpus)
	}
	idx.mu.RLock()
	emb := idx.embedder
	idx.mu.RUnlock()

	model := emb.ModelName()
	existing, err := idx.store.ExistingHashes(ctx, model)
	if err != nil {
		return err
	}

	toEmbed := make([]IndexedAnime, 0)
	hashes := make(map[int64]string)
	for _, doc := range corpus {
		if doc.Anime.BgmID <= 0 {
			continue
		}
		h := contentHash(docEmbedText(doc))
		if existing[doc.Anime.BgmID] == h {
			continue
		}
		toEmbed = append(toEmbed, doc)
		hashes[doc.Anime.BgmID] = h
	}

	if len(toEmbed) > 0 {
		embedded, err := idx.embedDocs(ctx, emb, toEmbed)
		if err != nil {
			return err
		}
		if err := idx.store.UpsertBatch(ctx, model, embedded, hashes); err != nil {
			return err
		}
		log.Printf("[rag] pgvector synced %d new/updated embeddings (model=%s, skipped=%d cached)", len(embedded), model, len(corpus)-len(embedded))
	} else {
		log.Printf("[rag] pgvector already up-to-date (%d cached embeddings, model=%s, 0 API calls)", len(existing), model)
	}

	idx.mu.Lock()
	idx.lastReindexed = time.Now().UTC()
	idx.mu.Unlock()
	return nil
}

func (idx *HybridIndex) embedDocs(ctx context.Context, emb Embedder, corpus []IndexedAnime) ([]IndexedAnime, error) {
	built := make([]IndexedAnime, len(corpus))
	copy(built, corpus)

	if batchEmb, ok := emb.(BatchEmbedder); ok && len(built) > 0 {
		texts := make([]string, len(built))
		for i, doc := range built {
			texts[i] = docEmbedText(doc)
		}
		vecs, err := batchEmb.EmbedBatch(ctx, texts)
		if err != nil {
			return nil, err
		}
		for i := range built {
			built[i].Vector = vecs[i]
		}
		return built, nil
	}

	for i, doc := range built {
		vec, err := emb.Embed(ctx, docEmbedText(doc))
		if err != nil {
			return nil, err
		}
		built[i].Vector = vec
	}
	return built, nil
}

func (idx *HybridIndex) Reindex(ctx context.Context, corpus []IndexedAnime) error {
	idx.mu.RLock()
	emb := idx.embedder
	store := idx.store
	idx.mu.RUnlock()

	built, err := idx.embedDocs(ctx, emb, corpus)
	if err != nil {
		return err
	}

	if store != nil {
		hashes := make(map[int64]string, len(built))
		for _, doc := range built {
			hashes[doc.Anime.BgmID] = contentHash(docEmbedText(doc))
		}
		if err := store.UpsertBatch(ctx, emb.ModelName(), built, hashes); err != nil {
			return err
		}
		idx.mu.Lock()
		idx.lastReindexed = time.Now().UTC()
		idx.mu.Unlock()
		return nil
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
	store := idx.store
	model := idx.embedder.ModelName()
	idx.mu.RUnlock()

	if store != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		docs, err := store.SearchLexical(ctx, model, title, 6)
		if err != nil {
			return IndexedAnime{}, false
		}
		return matchTitleInSlice(docs, norm)
	}

	idx.mu.RLock()
	defer idx.mu.RUnlock()
	return matchTitleInSlice(idx.docs, norm)
}

func matchTitleInSlice(docs []IndexedAnime, norm string) (IndexedAnime, bool) {
	for _, d := range docs {
		if normalizeLookupTitle(d.Anime.TitleCn) == norm || normalizeLookupTitle(d.Anime.Title) == norm {
			return d, true
		}
	}
	for _, d := range docs {
		cn := normalizeLookupTitle(d.Anime.TitleCn)
		if cn != "" && (strings.Contains(cn, norm) || strings.Contains(norm, cn)) {
			return d, true
		}
	}
	return IndexedAnime{}, false
}

// Upsert dynamically enriches the vector index with newly discovered Bangumi anime.
func (idx *HybridIndex) Upsert(ctx context.Context, doc IndexedAnime) {
	if doc.Anime.BgmID <= 0 {
		return
	}
	idx.mu.RLock()
	store := idx.store
	emb := idx.embedder
	if store == nil {
		for _, existing := range idx.docs {
			if existing.Anime.BgmID == doc.Anime.BgmID {
				idx.mu.RUnlock()
				return
			}
		}
	}
	idx.mu.RUnlock()

	if store != nil {
		h := contentHash(docEmbedText(doc))
		if existing, err := store.ExistingHashes(ctx, emb.ModelName()); err == nil && existing[doc.Anime.BgmID] == h {
			return
		}
		vec, err := emb.Embed(ctx, docEmbedText(doc))
		if err != nil {
			return
		}
		doc.Vector = vec
		_ = store.UpsertBatch(ctx, emb.ModelName(), []IndexedAnime{doc}, map[int64]string{doc.Anime.BgmID: h})
		return
	}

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
	store := idx.store
	emb := idx.embedder
	memCount := len(idx.docs)
	lastTS := idx.lastReindexed
	idx.mu.RUnlock()

	if store != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		if pgCount, pgTS, err := store.Count(ctx, emb.ModelName()); err == nil {
			if !pgTS.IsZero() {
				lastTS = pgTS
			}
			return emb.Mode() + "+pgvector", emb.ModelName(), pgCount, lastTS
		}
	}
	return emb.Mode(), emb.ModelName(), memCount, lastTS
}

func (idx *HybridIndex) Search(ctx context.Context, query string, topK int) ([]RecommendHit, error) {
	if topK <= 0 || topK > 20 {
		topK = 5
	}
	idx.mu.RLock()
	store := idx.store
	emb := idx.embedder
	idx.mu.RUnlock()

	qVec, err := emb.Embed(ctx, query)
	if err != nil {
		return nil, err
	}

	if store != nil {
		return idx.searchVectorStore(ctx, store, emb.ModelName(), query, qVec, topK)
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

func (idx *HybridIndex) searchVectorStore(
	ctx context.Context,
	store VectorStore,
	embedModel string,
	query string,
	qVec []float32,
	topK int,
) ([]RecommendHit, error) {
	candidateLimit := topK * 4
	if candidateLimit < 20 {
		candidateLimit = 20
	}

	denseHits, err := store.SearchDense(ctx, embedModel, qVec, candidateLimit)
	if err != nil {
		return nil, err
	}
	lexDocs, _ := store.SearchLexical(ctx, embedModel, query, candidateLimit)

	type candidate struct {
		doc     IndexedAnime
		rrf     float64
		lex     float64
		reasons []string
	}
	byID := make(map[int64]*candidate, len(denseHits)+len(lexDocs))
	qLower := strings.ToLower(query)
	const k = 60.0

	for rank, hit := range denseHits {
		lex, reasons := lexicalTagScore(qLower, hit.Doc)
		byID[hit.Doc.Anime.BgmID] = &candidate{
			doc:     hit.Doc,
			rrf:     1.0 / (k + float64(rank+1)),
			lex:     lex,
			reasons: reasons,
		}
	}
	for _, doc := range lexDocs {
		if _, ok := byID[doc.Anime.BgmID]; !ok {
			lex, reasons := lexicalTagScore(qLower, doc)
			byID[doc.Anime.BgmID] = &candidate{
				doc:     doc,
				lex:     lex,
				reasons: reasons,
			}
		}
	}
	if len(byID) == 0 {
		return []RecommendHit{}, nil
	}

	all := make([]*candidate, 0, len(byID))
	for _, c := range byID {
		all = append(all, c)
	}
	sort.Slice(all, func(a, b int) bool { return all[a].lex > all[b].lex })
	for rank, c := range all {
		if c.lex > 0 {
			c.rrf += 1.0 / (k + float64(rank+1))
		}
	}

	sort.Slice(all, func(a, b int) bool {
		sa := all[a].rrf + 0.0005*all[a].doc.Anime.Rating
		sb := all[b].rrf + 0.0005*all[b].doc.Anime.Rating
		return sa > sb
	})

	if topK > len(all) {
		topK = len(all)
	}
	maxScore := all[0].rrf + 0.0005*all[0].doc.Anime.Rating
	if maxScore <= 0 {
		maxScore = 1
	}

	hits := make([]RecommendHit, 0, topK)
	for _, c := range all[:topK] {
		reasons := c.reasons
		if len(reasons) == 0 {
			reasons = []string{"语义向量高度相似"}
		}
		score := (c.rrf + 0.0005*c.doc.Anime.Rating) / maxScore
		hits = append(hits, RecommendHit{
			Anime:          c.doc.Anime,
			Tags:           c.doc.Tags,
			Summary:        c.doc.Summary,
			Score:          score,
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
