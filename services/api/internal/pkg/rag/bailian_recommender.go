package rag

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

// CatalogResolver grounds LLM anime recommendations against authentic Bangumi subject IDs,
// accelerated cover posters, air dates, and real community ratings.
type CatalogResolver interface {
	SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error)
}

type bailianLLMOutput struct {
	Recommendations []bailianLLMRec `json:"recommendations"`
}

type bailianLLMRec struct {
	TitleCn   string   `json:"titleCn"`
	TitleOrig string   `json:"titleOrig"`
	Tags      []string `json:"tags"`
	Summary   string   `json:"summary"`
	Reason    string   `json:"reason"`
	Score     float64  `json:"score"`
}

type cachedRecEntry struct {
	hits      []RecommendHit
	expiresAt time.Time
}

// BailianRecommender combines Alibaba Cloud Bailian (qwen-plus) natural-language query understanding
// & personalized reasoning with real-time Bangumi catalog grounding and HybridIndex recall.
type BailianRecommender struct {
	endpoint   string
	apiKey     string
	model      string
	httpClient *http.Client
	index      *HybridIndex
	resolver   CatalogResolver
	extCache   RecommendCache

	cacheMu sync.RWMutex
	cache   map[string]cachedRecEntry
}

func NewBailianRecommender(
	endpoint string,
	apiKey string,
	model string,
	index *HybridIndex,
	resolver CatalogResolver,
	httpClient *http.Client,
) *BailianRecommender {
	if strings.TrimSpace(endpoint) == "" {
		endpoint = DefaultDashScopeBaseURL
	}
	if strings.TrimSpace(model) == "" {
		model = DefaultDashScopeChatModel
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 20 * time.Second}
	}
	return &BailianRecommender{
		endpoint:   strings.TrimRight(strings.TrimSpace(endpoint), "/"),
		apiKey:     strings.TrimSpace(apiKey),
		model:      strings.TrimSpace(model),
		httpClient: httpClient,
		index:      index,
		resolver:   resolver,
		cache:      make(map[string]cachedRecEntry),
	}
}

func (b *BailianRecommender) Enabled() bool {
	return b != nil && b.apiKey != ""
}

func (b *BailianRecommender) ModelName() string {
	if b == nil {
		return ""
	}
	return b.model
}

// SetCache attaches an external RecommendCache (e.g., Redis) so recommendation results
// are stored outside Go process memory with automatic TTL/LRU eviction.
func (b *BailianRecommender) SetCache(cache RecommendCache) {
	if b == nil {
		return
	}
	b.cacheMu.Lock()
	b.extCache = cache
	b.cacheMu.Unlock()
}

func (b *BailianRecommender) chatURL() string {
	if strings.HasSuffix(b.endpoint, "/chat/completions") {
		return b.endpoint
	}
	if strings.HasSuffix(b.endpoint, "/v1") {
		return b.endpoint + "/chat/completions"
	}
	return b.endpoint + "/v1/chat/completions"
}

func (b *BailianRecommender) Recommend(ctx context.Context, query string, topK int) ([]RecommendHit, error) {
	if !b.Enabled() {
		return nil, fmt.Errorf("bailian recommender not configured")
	}
	if topK <= 0 || topK > 12 {
		topK = 6
	}

	cacheKey := fmt.Sprintf("%s:%d", strings.ToLower(strings.TrimSpace(query)), topK)
	b.cacheMu.RLock()
	extCache := b.extCache
	if extCache == nil {
		if entry, ok := b.cache[cacheKey]; ok && time.Now().Before(entry.expiresAt) {
			hits := make([]RecommendHit, len(entry.hits))
			copy(hits, entry.hits)
			b.cacheMu.RUnlock()
			return hits, nil
		}
	}
	b.cacheMu.RUnlock()

	if extCache != nil {
		if hits, ok := extCache.Get(ctx, cacheKey); ok && len(hits) > 0 {
			return hits, nil
		}
	}

	// Step 1: Fast HybridIndex recall as contextual hints (never restricts LLM from recommending outside seed corpus).
	var seedHints []string
	if b.index != nil {
		if preHits, err := b.index.Search(ctx, query, 8); err == nil {
			for _, h := range preHits {
				seedHints = append(seedHints, fmt.Sprintf("%s (评分%.1f, 标签:%s)", h.Anime.TitleCn, h.Anime.Rating, strings.Join(h.Tags, "/")))
			}
		}
	}

	// Step 2: Ask Bailian qwen-plus to understand positive/negative constraints and output structured JSON recommendations.
	llmRecs, err := b.callChatLLM(ctx, query, topK, seedHints)
	if err != nil || len(llmRecs) == 0 {
		return nil, fmt.Errorf("bailian llm call failed: %w", err)
	}

	// Step 3: Concurrently ground every recommended anime to authentic Bangumi subject IDs + accelerated covers.
	type groundedSlot struct {
		idx int
		hit *RecommendHit
	}
	resCh := make(chan groundedSlot, len(llmRecs))
	var wg sync.WaitGroup
	for i, rec := range llmRecs {
		wg.Add(1)
		go func(idx int, r bailianLLMRec) {
			defer wg.Done()
			if hit := b.groundSingle(ctx, r); hit != nil {
				resCh <- groundedSlot{idx: idx, hit: hit}
			}
		}(i, rec)
	}
	wg.Wait()
	close(resCh)

	ordered := make([]*RecommendHit, len(llmRecs))
	for slot := range resCh {
		ordered[slot.idx] = slot.hit
	}

	seenBgm := make(map[int64]struct{}, len(llmRecs))
	finalHits := make([]RecommendHit, 0, topK)
	for _, h := range ordered {
		if h == nil || h.Anime.BgmID <= 0 {
			continue
		}
		if _, dup := seenBgm[h.Anime.BgmID]; dup {
			continue
		}
		seenBgm[h.Anime.BgmID] = struct{}{}
		finalHits = append(finalHits, *h)
		if len(finalHits) >= topK {
			break
		}
	}
	if len(finalHits) == 0 {
		return nil, fmt.Errorf("no grounded bangumi hits resolved")
	}

	if extCache != nil {
		extCache.Set(ctx, cacheKey, finalHits, 15*time.Minute)
	} else {
		b.cacheMu.Lock()
		b.cache[cacheKey] = cachedRecEntry{
			hits:      finalHits,
			expiresAt: time.Now().Add(15 * time.Minute),
		}
		b.cacheMu.Unlock()
	}

	return finalHits, nil
}

func (b *BailianRecommender) callChatLLM(ctx context.Context, query string, topK int, seedHints []string) ([]bailianLLMRec, error) {
	askCount := topK
	if askCount > 5 {
		askCount = 5
	}
	sysPrompt := `你是资深二次元番剧导视专家。请理解用户的找番需求（情绪氛围、题材、节奏及“不刀/不胃痛/智商在线”等排雷条件），从真实动画片库精选最契合的番剧（不同系列，勿推同系列多季）。
严格输出紧凑单行 JSON（不要换行缩进，不要代码块）：
{"recommendations":[{"titleCn":"官方简中名","titleOrig":"日文原名","tags":["标签1","标签2","标签3"],"summary":"35字内剧情简介","reason":"35字内一针见血解释为何契合用户描述","score":0.95}]}`

	userContent := fmt.Sprintf("用户找番描述：%s\n推荐数量：%d", query, askCount)
	if len(seedHints) > 0 {
		if len(seedHints) > 5 {
			seedHints = seedHints[:5]
		}
		userContent += "\n可选参考（若全网有更贴合的真实番剧请自由推荐）：" + strings.Join(seedHints, "；")
	}

	payload, _ := json.Marshal(map[string]any{
		"model":           b.model,
		"temperature":     0.3,
		"enable_thinking": false,
		"max_tokens":      650,
		"response_format": map[string]string{
			"type": "json_object",
		},
		"messages": []map[string]string{
			{"role": "system", "content": sysPrompt},
			{"role": "user", "content": userContent},
		},
	})

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, b.chatURL(), bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+b.apiKey)

	resp, err := b.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("bailian chat status %d", resp.StatusCode)
	}

	var chatResp struct {
		Choices []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		} `json:"choices"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&chatResp); err != nil {
		return nil, err
	}
	if len(chatResp.Choices) == 0 {
		return nil, fmt.Errorf("empty choices from bailian")
	}

	rawJSON := cleanJSONFence(chatResp.Choices[0].Message.Content)
	var parsed bailianLLMOutput
	if err := json.Unmarshal([]byte(rawJSON), &parsed); err != nil {
		return nil, err
	}
	return parsed.Recommendations, nil
}

func (b *BailianRecommender) groundSingle(ctx context.Context, rec bailianLLMRec) *RecommendHit {
	titleCn := strings.TrimSpace(rec.TitleCn)
	titleOrig := strings.TrimSpace(rec.TitleOrig)
	if titleCn == "" && titleOrig == "" {
		return nil
	}

	var anime domain.AnimeSummary
	var baseTags []string
	var baseSummary string

	// 1) Ground against live Bangumi Catalog / warmed-up 4,000+ bangumi-data Chinese dataset first for authentic TV subject ID & cover
	if b.resolver != nil {
		lookupCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		defer cancel()
		keyword := titleCn
		if keyword == "" {
			keyword = titleOrig
		}
		if results, err := b.resolver.SearchAnimes(lookupCtx, keyword, 4); err == nil && len(results) > 0 {
			anime = pickBestCatalogMatch(results, titleCn, titleOrig)
		} else if titleOrig != "" && titleOrig != keyword {
			if results2, err2 := b.resolver.SearchAnimes(lookupCtx, titleOrig, 4); err2 == nil && len(results2) > 0 {
				anime = pickBestCatalogMatch(results2, titleCn, titleOrig)
			}
		}
	}

	// 2) Enrich or fallback with 0ms in-memory HybridIndex metadata
	if b.index != nil {
		if indexed, ok := b.index.FindByTitle(titleCn); ok {
			if anime.BgmID <= 0 {
				anime = indexed.Anime
			}
			baseTags = indexed.Tags
			baseSummary = indexed.Summary
		} else if titleOrig != "" {
			if indexed, ok := b.index.FindByTitle(titleOrig); ok {
				if anime.BgmID <= 0 {
					anime = indexed.Anime
				}
				baseTags = indexed.Tags
				baseSummary = indexed.Summary
			}
		}
	}

	if anime.BgmID <= 0 {
		return nil
	}
	if strings.TrimSpace(anime.CoverURL) == "" {
		anime.CoverURL = bgmSubjectCover(anime.BgmID)
	}

	tags := rec.Tags
	if len(tags) == 0 {
		tags = baseTags
	}
	summary := strings.TrimSpace(rec.Summary)
	if summary == "" {
		summary = baseSummary
	}
	score := rec.Score
	if score <= 0 || score > 1 {
		score = 0.92
	}

	reasons := make([]string, 0, 4)
	if r := strings.TrimSpace(rec.Reason); r != "" {
		reasons = append(reasons, "✨ "+r)
	}
	for _, t := range tags {
		if len(reasons) >= 4 {
			break
		}
		if strings.TrimSpace(t) != "" {
			reasons = append(reasons, t)
		}
	}
	if len(reasons) == 0 {
		reasons = []string{"✨ 百炼大模型语义精选"}
	}

	// Dynamically enrich HybridIndex with newly grounded Bangumi entries in background.
	if b.index != nil {
		doc := IndexedAnime{
			Anime:   anime,
			Tags:    tags,
			Summary: summary,
		}
		go func() {
			bgCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			b.index.Upsert(bgCtx, doc)
		}()
	}

	return &RecommendHit{
		Anime:          anime,
		Tags:           tags,
		Summary:        summary,
		Score:          score,
		MatchedReasons: reasons,
	}
}

func pickBestCatalogMatch(candidates []domain.AnimeSummary, titleCn, titleOrig string) domain.AnimeSummary {
	normCn := normalizeLookupTitle(titleCn)
	normOrig := normalizeLookupTitle(titleOrig)
	for _, c := range candidates {
		cCn := normalizeLookupTitle(c.TitleCn)
		cOrig := normalizeLookupTitle(c.Title)
		if (normCn != "" && cCn == normCn) || (normOrig != "" && cOrig == normOrig) {
			return c
		}
	}
	for _, c := range candidates {
		cCn := normalizeLookupTitle(c.TitleCn)
		if normCn != "" && cCn != "" && (strings.Contains(cCn, normCn) || strings.Contains(normCn, cCn)) {
			return c
		}
	}
	return candidates[0]
}

func cleanJSONFence(raw string) string {
	s := strings.TrimSpace(raw)
	s = strings.TrimPrefix(s, "```json")
	s = strings.TrimPrefix(s, "```")
	s = strings.TrimSuffix(s, "```")
	return strings.TrimSpace(s)
}
