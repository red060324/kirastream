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
		httpClient = &http.Client{Timeout: 14 * time.Second}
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
	if entry, ok := b.cache[cacheKey]; ok && time.Now().Before(entry.expiresAt) {
		hits := make([]RecommendHit, len(entry.hits))
		copy(hits, entry.hits)
		b.cacheMu.RUnlock()
		return hits, nil
	}
	b.cacheMu.RUnlock()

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

	b.cacheMu.Lock()
	b.cache[cacheKey] = cachedRecEntry{
		hits:      finalHits,
		expiresAt: time.Now().Add(15 * time.Minute),
	}
	b.cacheMu.Unlock()

	return finalHits, nil
}

func (b *BailianRecommender) callChatLLM(ctx context.Context, query string, topK int, seedHints []string) ([]bailianLLMRec, error) {
	sysPrompt := `你是资深二次元番剧导视专家。请深入理解用户的找番需求（包括情绪氛围、题材、节奏、年代、以及“不刀/不胃痛/男主智商在线”等排除条件），从整个日本与华语动画片库中精选最契合的真实动画番剧（不同系列，不要重复推荐同一部番的多季）。
严格只输出合法 JSON 对象，格式如下（不要包含 markdown 代码块）：
{"recommendations":[{"titleCn":"官方简体中文译名","titleOrig":"日文或原名","tags":["标签1","标签2","标签3","标签4"],"summary":"50字内精炼剧情简介","reason":"45字内一针见血解释为什么这部番完美契合用户的描述与排雷要求","score":0.95}]}`

	userContent := fmt.Sprintf("用户找番描述：%s\n需要推荐数量：%d", query, topK+2)
	if len(seedHints) > 0 {
		userContent += "\n可选参考高分库（仅作参考，若全网有更贴合的真实番剧请自由推荐全网番剧）：" + strings.Join(seedHints, "；")
	}

	payload, _ := json.Marshal(map[string]any{
		"model":       b.model,
		"temperature": 0.35,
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

	// 1) Try 0ms in-memory HybridIndex match first
	if b.index != nil {
		if indexed, ok := b.index.FindByTitle(titleCn); ok {
			anime = indexed.Anime
			baseTags = indexed.Tags
			baseSummary = indexed.Summary
		} else if titleOrig != "" {
			if indexed, ok := b.index.FindByTitle(titleOrig); ok {
				anime = indexed.Anime
				baseTags = indexed.Tags
				baseSummary = indexed.Summary
			}
		}
	}

	// 2) Otherwise ground against live Bangumi Catalog / 4,000+ bangumi-data Chinese dataset!
	if anime.BgmID <= 0 && b.resolver != nil {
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

	if anime.BgmID <= 0 {
		return nil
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
