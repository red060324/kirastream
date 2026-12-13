package rag

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"hash/fnv"
	"math"
	"net/http"
	"strings"
	"time"
	"unicode"
)

// Embedder converts natural-language text into L2-normalized dense vectors.
type Embedder interface {
	Mode() string
	ModelName() string
	Embed(ctx context.Context, text string) ([]float32, error)
}

const localEmbeddingDim = 256

var synonymClusters = [][]string{
	{"治愈", "温馨", "轻松", "日常", "不刀", "慢热", "感人", "暖心"},
	{"奇幻", "魔法", "精灵", "异世界", "冒险", "公路", "旅行", "剑与魔法"},
	{"音乐", "乐队", "吉他", "摇滚", "演奏", "轻音", "live"},
	{"热血", "战斗", "打斗", "作画", "经费", "燃", "少年", "动作"},
	{"悬疑", "推理", "智斗", "烧脑", "反转", "科幻", "时间", "轮回"},
	{"搞笑", "沙雕", "喜剧", "颜艺", "整活", "社恐", "校园"},
	{"恋爱", "青春", "纯爱", "甜", "狗粮", "校园恋爱"},
}

// LocalHashedEmbedder produces zero-cost L2-normalized dense embeddings via
// Chinese/Latin Bi-gram hashing + anime synonym cluster projection.
type LocalHashedEmbedder struct{}

func NewLocalHashedEmbedder() *LocalHashedEmbedder { return &LocalHashedEmbedder{} }

func (e *LocalHashedEmbedder) Mode() string      { return "local-hybrid" }
func (e *LocalHashedEmbedder) ModelName() string { return "local-bigram-synonym-256d" }

func (e *LocalHashedEmbedder) Embed(_ context.Context, text string) ([]float32, error) {
	vec := make([]float32, localEmbeddingDim)
	lower := strings.ToLower(strings.TrimSpace(text))
	if lower == "" {
		return vec, nil
	}

	// 1. Project synonym clusters with stronger semantic weight.
	for idx, cluster := range synonymClusters {
		for _, kw := range cluster {
			if strings.Contains(lower, kw) {
				vec[idx%localEmbeddingDim] += 2.5
				break
			}
		}
	}

	// 2. Character bi-grams & unigrams for CJK + alphanumeric tokens.
	runes := make([]rune, 0, len(lower))
	for _, r := range lower {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			runes = append(runes, r)
		}
	}
	for i := range runes {
		addFeature(vec, string(runes[i]), 0.6)
		if i+1 < len(runes) {
			addFeature(vec, string(runes[i:i+2]), 1.2)
		}
	}

	normalizeL2(vec)
	return vec, nil
}

func addFeature(vec []float32, token string, weight float32) {
	h := fnv.New32a()
	_, _ = h.Write([]byte(token))
	bucket := int(h.Sum32()) % len(vec)
	vec[bucket] += weight
}

func normalizeL2(vec []float32) {
	var sum float64
	for _, v := range vec {
		sum += float64(v) * float64(v)
	}
	if sum == 0 {
		return
	}
	inv := float32(1.0 / math.Sqrt(sum))
	for i := range vec {
		vec[i] *= inv
	}
}

func CosineSimilarity(a, b []float32) float64 {
	if len(a) == 0 || len(a) != len(b) {
		return 0
	}
	var dot float64
	for i := range a {
		dot += float64(a[i]) * float64(b[i])
	}
	return dot
}

// OpenAICompatibleEmbedder connects to any /v1/embeddings API (OpenAI, DeepSeek, SiliconFlow, Ollama bge-m3).
type OpenAICompatibleEmbedder struct {
	endpoint   string
	apiKey     string
	model      string
	httpClient *http.Client
}

func NewOpenAICompatibleEmbedder(endpoint, apiKey, model string) *OpenAICompatibleEmbedder {
	if model == "" {
		model = "bge-m3"
	}
	return &OpenAICompatibleEmbedder{
		endpoint:   strings.TrimRight(endpoint, "/"),
		apiKey:     apiKey,
		model:      model,
		httpClient: &http.Client{Timeout: 12 * time.Second},
	}
}

func (e *OpenAICompatibleEmbedder) Mode() string      { return "openai-compatible" }
func (e *OpenAICompatibleEmbedder) ModelName() string { return e.model }

func (e *OpenAICompatibleEmbedder) Embed(ctx context.Context, text string) ([]float32, error) {
	payload, _ := json.Marshal(map[string]any{
		"model": e.model,
		"input": text,
	})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, e.endpoint+"/v1/embeddings", bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	if e.apiKey != "" {
		req.Header.Set("Authorization", "Bearer "+e.apiKey)
	}

	resp, err := e.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("embedding upstream returned status %d", resp.StatusCode)
	}

	var out struct {
		Data []struct {
			Embedding []float32 `json:"embedding"`
		} `json:"data"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return nil, err
	}
	if len(out.Data) == 0 {
		return nil, fmt.Errorf("empty embedding vector returned")
	}
	vec := out.Data[0].Embedding
	normalizeL2(vec)
	return vec, nil
}
