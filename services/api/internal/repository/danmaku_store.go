package repository

import (
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

// MemoryDanmakuStore provides thread-safe time-bucketed storage for episode danmakus.
type MemoryDanmakuStore struct {
	mu     sync.RWMutex
	nextID atomic.Int64
	// episodes[episodeID][bucket] -> items sorted ascending by TimeMs
	episodes map[int64]map[int][]domain.DanmakuItem
}

func NewMemoryDanmakuStore() *MemoryDanmakuStore {
	return &MemoryDanmakuStore{
		episodes: make(map[int64]map[int][]domain.DanmakuItem),
	}
}

func (s *MemoryDanmakuStore) Insert(item domain.DanmakuItem) domain.DanmakuItem {
	item.ID = s.nextID.Add(1)
	item.TimeBucket = domain.TimeBucketForMs(item.TimeMs)
	if item.CreatedAt.IsZero() {
		item.CreatedAt = time.Now().UTC()
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	epBuckets, ok := s.episodes[item.EpisodeID]
	if !ok {
		epBuckets = make(map[int][]domain.DanmakuItem)
		s.episodes[item.EpisodeID] = epBuckets
	}

	slice := epBuckets[item.TimeBucket]
	idx := sort.Search(len(slice), func(i int) bool {
		return slice[i].TimeMs > item.TimeMs
	})
	slice = append(slice, domain.DanmakuItem{})
	copy(slice[idx+1:], slice[idx:])
	slice[idx] = item
	epBuckets[item.TimeBucket] = slice
	return item
}

func (s *MemoryDanmakuStore) ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem {
	s.mu.RLock()
	defer s.mu.RUnlock()

	epBuckets, ok := s.episodes[episodeID]
	if !ok {
		return []domain.DanmakuItem{}
	}
	src := epBuckets[bucket]
	if len(src) == 0 {
		return []domain.DanmakuItem{}
	}
	out := make([]domain.DanmakuItem, len(src))
	copy(out, src)
	return out
}

func (s *MemoryDanmakuStore) ListEpisode(episodeID int64) []domain.DanmakuItem {
	s.mu.RLock()
	defer s.mu.RUnlock()

	epBuckets, ok := s.episodes[episodeID]
	if !ok {
		return []domain.DanmakuItem{}
	}
	out := make([]domain.DanmakuItem, 0, 64)
	for _, items := range epBuckets {
		out = append(out, items...)
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].TimeMs == out[j].TimeMs {
			return out[i].ID < out[j].ID
		}
		return out[i].TimeMs < out[j].TimeMs
	})
	return out
}

func (s *MemoryDanmakuStore) ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap {
	if durationSec <= 0 {
		durationSec = 1440 // Default 24-minute anime episode.
	}
	windowCount := (durationSec + domain.DanmakuHeatmapWindowSec - 1) / domain.DanmakuHeatmapWindowSec
	buckets := make([]int, windowCount)
	maxCount := 0

	s.mu.RLock()
	epBuckets := s.episodes[episodeID]
	for _, items := range epBuckets {
		for _, item := range items {
			idx := (item.TimeMs / 1000) / domain.DanmakuHeatmapWindowSec
			if idx >= 0 && idx < windowCount {
				buckets[idx]++
				if buckets[idx] > maxCount {
					maxCount = buckets[idx]
				}
			}
		}
	}
	s.mu.RUnlock()

	return domain.DanmakuHeatmap{
		EpisodeID: episodeID,
		WindowSec: domain.DanmakuHeatmapWindowSec,
		MaxCount:  maxCount,
		Buckets:   buckets,
	}
}

func (s *MemoryDanmakuStore) TotalCount() int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	total := 0
	for _, buckets := range s.episodes {
		for _, items := range buckets {
			total += len(items)
		}
	}
	return total
}
