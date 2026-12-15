package repository_test

import (
	"context"
	"math"
	"sort"
	"strconv"
	"sync"
	"testing"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
)

type fakeZSetCache struct {
	mu      sync.RWMutex
	markers map[string]bool
	zsets   map[string][]repository.ZSetMember
}

func newFakeZSetCache() *fakeZSetCache {
	return &fakeZSetCache{
		markers: make(map[string]bool),
		zsets:   make(map[string][]repository.ZSetMember),
	}
}

func (f *fakeZSetCache) Exists(_ context.Context, key string) (bool, error) {
	f.mu.RLock()
	defer f.mu.RUnlock()
	return f.markers[key], nil
}

func (f *fakeZSetCache) SetMarker(_ context.Context, key string, _ time.Duration) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.markers[key] = true
	return nil
}

func (f *fakeZSetCache) ZAddMembers(_ context.Context, key string, _ time.Duration, members ...repository.ZSetMember) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	cur := f.zsets[key]
	existing := make(map[string]int, len(cur))
	for i, m := range cur {
		existing[m.Member] = i
	}
	for _, m := range members {
		if idx, ok := existing[m.Member]; ok {
			cur[idx].Score = m.Score
		} else {
			existing[m.Member] = len(cur)
			cur = append(cur, m)
		}
	}
	sort.Slice(cur, func(i, j int) bool { return cur[i].Score < cur[j].Score })
	f.zsets[key] = cur
	return nil
}

func (f *fakeZSetCache) ZRangeByScore(_ context.Context, key string, minScore, maxScore string, _ time.Duration) ([]string, error) {
	f.mu.RLock()
	defer f.mu.RUnlock()
	minVal := -math.MaxFloat64
	if minScore != "-inf" {
		if v, err := strconv.ParseFloat(minScore, 64); err == nil {
			minVal = v
		}
	}
	maxVal := math.MaxFloat64
	if maxScore != "+inf" {
		if v, err := strconv.ParseFloat(maxScore, 64); err == nil {
			maxVal = v
		}
	}
	out := make([]string, 0)
	for _, m := range f.zsets[key] {
		if m.Score >= minVal && m.Score <= maxVal {
			out = append(out, m.Member)
		}
	}
	return out, nil
}

type fakeArchive struct {
	mu      sync.RWMutex
	batches int
	items   []domain.DanmakuItem
}

func (a *fakeArchive) InsertBatch(_ context.Context, items []domain.DanmakuItem) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.batches++
	a.items = append(a.items, items...)
	return nil
}

func (a *fakeArchive) ListAllByEpisode(_ context.Context, episodeID int64) ([]domain.DanmakuItem, error) {
	a.mu.RLock()
	defer a.mu.RUnlock()
	out := make([]domain.DanmakuItem, 0)
	for _, it := range a.items {
		if it.EpisodeID == episodeID {
			out = append(out, it)
		}
	}
	return out, nil
}

func (a *fakeArchive) ListByBucket(_ int64, _ int) []domain.DanmakuItem { return nil }

func (a *fakeArchive) ComputeHeatmap(epID int64, _ int) domain.DanmakuHeatmap {
	return domain.DanmakuHeatmap{EpisodeID: epID}
}

func (a *fakeArchive) TotalCount() int {
	a.mu.RLock()
	defer a.mu.RUnlock()
	return len(a.items)
}

func TestRedisZSetDanmakuStore_HotReadWriteAndAsyncBatchFlush(t *testing.T) {
	cache := newFakeZSetCache()
	archive := &fakeArchive{
		items: []domain.DanmakuItem{
			{ID: 1, EpisodeID: 40060201, TimeMs: 12000, TimeBucket: 0, Mode: domain.DanmakuModeScroll, Color: "#FFFFFF", Content: "历史归档弹幕"},
		},
	}

	store := repository.NewRedisZSetDanmakuStoreWithConfig(cache, archive, 5, 50*time.Millisecond)

	// Insert before cold hydration completes: should still appear alongside historical PG items immediately!
	store.Insert(domain.DanmakuItem{
		EpisodeID:  40060201,
		TimeMs:     45000,
		Mode:       domain.DanmakuModeScroll,
		Color:      "#00FFCC",
		Content:    "实时新发弹幕1",
		SenderName: "漫迷A",
	})

	bucket0 := store.ListByBucket(40060201, 0)
	if len(bucket0) != 2 {
		t.Fatalf("expected 2 danmakus (1 archived + 1 in-flight), got %d: %+v", len(bucket0), bucket0)
	}
	if bucket0[0].Content != "历史归档弹幕" || bucket0[1].Content != "实时新发弹幕1" {
		t.Fatalf("unexpected sorted order: %+v", bucket0)
	}

	// Second insert on already-warm episode hits Redis ZADD directly (< 1ms)
	store.Insert(domain.DanmakuItem{
		EpisodeID:  40060201,
		TimeMs:     195000, // Bucket 1 (3m15s)
		Mode:       domain.DanmakuModeTop,
		Color:      "#FFD700",
		Content:    "名场面打卡",
		SenderName: "漫迷B",
	})

	bucket1 := store.ListByBucket(40060201, 1)
	if len(bucket1) != 1 || bucket1[0].Content != "名场面打卡" {
		t.Fatalf("expected 1 danmaku in bucket 1 from Redis ZSET, got %+v", bucket1)
	}

	hm := store.ComputeHeatmap(40060201, 300)
	if hm.MaxCount != 1 {
		t.Fatalf("expected heatmap MaxCount=1, got %+v", hm)
	}

	// Close drains async write-behind buffer into PostgreSQL archive
	store.Close()

	archivedAll, _ := archive.ListAllByEpisode(context.Background(), 40060201)
	if len(archivedAll) != 3 {
		t.Fatalf("expected all 3 danmakus persisted to archive after Close, got %d", len(archivedAll))
	}
	if store.TotalCount() != 3 {
		t.Fatalf("expected TotalCount=3 without double-counting after flush, got %d", store.TotalCount())
	}
}
