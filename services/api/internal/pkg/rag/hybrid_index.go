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
	_ = idx.Reindex(context.Background(), DefaultSeedCorpus())
	return idx
}

func (idx *HybridIndex) Reindex(ctx context.Context, corpus []IndexedAnime) error {
	built := make([]IndexedAnime, 0, len(corpus))
	for _, doc := range corpus {
		text := fmt.Sprintf("%s %s %s %s", doc.Anime.TitleCn, doc.Anime.Title, strings.Join(doc.Tags, " "), doc.Summary)
		vec, err := idx.embedder.Embed(ctx, text)
		if err != nil {
			return err
		}
		doc.Vector = vec
		built = append(built, doc)
	}

	idx.mu.Lock()
	idx.docs = built
	idx.lastReindexed = time.Now().UTC()
	idx.mu.Unlock()
	return nil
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

// DefaultSeedCorpus provides curated high-rating Bangumi classics so AI search works out-of-the-box.
func DefaultSeedCorpus() []IndexedAnime {
	return []IndexedAnime{
		{
			Anime:   domain.AnimeSummary{BgmID: 400602, Title: "Sousou no Frieren", TitleCn: "葬送的芙莉莲", CoverURL: "https://lain.bgm.tv/pic/cover/l/13/c5/400602_ZI8Y9.jpg", Rating: 8.6, RatingCount: 42000},
			Tags:    []string{"奇幻", "治愈", "公路", "旅行", "冒险", "精灵", "慢热", "感人"},
			Summary: "打倒魔王的勇者一行人之后的故事。长寿精灵魔法使芙莉莲踏上了解人类情感与回忆的慢热治愈公路冒险旅程。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 328609, Title: "Bocchi the Rock!", TitleCn: "孤独摇滚！", CoverURL: "https://lain.bgm.tv/pic/cover/l/e2/e7/328609_2E222.jpg", Rating: 8.4, RatingCount: 51000},
			Tags:    []string{"音乐", "乐队", "搞笑", "日常", "社恐", "轻音", "校园", "治愈"},
			Summary: "极度社恐的吉他少女后藤一里加入结束乐队，在Livehouse演奏与搞笑日常中逐渐成长的青春摇滚喜剧。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 10380, Title: "Steins;Gate", TitleCn: "命运石之门", CoverURL: "https://lain.bgm.tv/pic/cover/l/a9/79/10380_YwP4R.jpg", Rating: 8.8, RatingCount: 68000},
			Tags:    []string{"科幻", "悬疑", "时间", "轮回", "烧脑", "智斗", "反转", "神作"},
			Summary: "中二大学生冈部伦太郎偶然发明了能向过去发送邮件的装置，卷入跨越世界线的时间轮回与硬核悬疑反转。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 285666, Title: "Cyberpunk: Edgerunners", TitleCn: "赛博朋克：边缘行者", CoverURL: "https://lain.bgm.tv/pic/cover/l/03/51/285666_0b323.jpg", Rating: 8.3, RatingCount: 39000},
			Tags:    []string{"科幻", "赛博朋克", "动作", "战斗", "热血", "经费", "作画"},
			Summary: "夜之城街头少年大卫义体改装成为雇佣兵边缘行者，在霓虹与暴力交织的赛博都市上演极致视觉动作悲歌。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 253, Title: "Cowboy Bebop", TitleCn: "星际牛仔", CoverURL: "https://lain.bgm.tv/pic/cover/l/c2/4c/253_t3XWb.jpg", Rating: 9.1, RatingCount: 31000},
			Tags:    []string{"科幻", "爵士", "音乐", "公路", "动作", "经典", "太空"},
			Summary: "赏金猎人斯派克驾驶飞船穿梭太阳系，在慵懒爵士乐与硬派打斗中交织浪漫与孤独的太空公路经典。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 364450, Title: "Lycoris Recoil", TitleCn: "莉可丽丝", CoverURL: "https://lain.bgm.tv/pic/cover/l/65/19/364450_xx258.jpg", Rating: 7.4, RatingCount: 35000},
			Tags:    []string{"动作", "日常", "搞笑", "战斗", "枪战", "轻百合"},
			Summary: "表面是温馨咖啡厅、实则维护东京治安的少女特工搭档，结合轻松日常互动与流畅枪战动作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 248175, Title: "Kaguya-sama: Love is War", TitleCn: "辉夜大小姐想让我告白", CoverURL: "https://lain.bgm.tv/pic/cover/l/2a/f7/248175_22211.jpg", Rating: 8.0, RatingCount: 44000},
			Tags:    []string{"恋爱", "搞笑", "校园", "智斗", "青春", "甜"},
			Summary: "天才学生会会长与副会长彼此暗恋却死要面子，围绕如何让对方先告白展开爆笑高能头脑恋爱战。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 389772, Title: "Dungeon Meshi", TitleCn: "迷宫饭", CoverURL: "https://lain.bgm.tv/pic/cover/l/1a/4b/389772_88332.jpg", Rating: 8.2, RatingCount: 28000},
			Tags:    []string{"奇幻", "冒险", "美食", "搞笑", "轻松", "不刀", "日常"},
			Summary: "深入地下城营救妹妹的冒险小队决定就地取材烹饪魔物料理，轻松搞笑又设定严谨的奇幻美食冒险。",
		},
	}
}
