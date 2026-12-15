package repository

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"sort"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/redis/go-redis/v9"
	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/singleflight"
)

const (
	DanmakuHotZSetTTL        = 24 * time.Hour
	defaultBatchFlushSize    = 200
	defaultBatchFlushTimeout = 2 * time.Second
	defaultWriteQueueSize    = 4096
)

// ZSetMember represents a scored member in a Redis Sorted Set.
type ZSetMember struct {
	Score  float64
	Member string
}

// DanmakuZSetCache abstracts Redis ZSET commands so unit tests can verify hot-layer
// caching and async write-behind behavior deterministically without TCP sockets.
type DanmakuZSetCache interface {
	Exists(ctx context.Context, key string) (bool, error)
	SetMarker(ctx context.Context, key string, ttl time.Duration) error
	ZAddMembers(ctx context.Context, key string, ttl time.Duration, members ...ZSetMember) error
	ZRangeByScore(ctx context.Context, key string, minScore, maxScore string, ttl time.Duration) ([]string, error)
}

// PersistentDanmakuArchive abstracts cold-storage persistence (PostgreSQL).
type PersistentDanmakuArchive interface {
	InsertBatch(ctx context.Context, items []domain.DanmakuItem) error
	ListAllByEpisode(ctx context.Context, episodeID int64) ([]domain.DanmakuItem, error)
	ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem
	ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap
	TotalCount() int
}

type goRedisZSetAdapter struct {
	rdb *redis.Client
}

// NewGoRedisZSetCache wraps a *redis.Client as a DanmakuZSetCache.
func NewGoRedisZSetCache(rdb *redis.Client) DanmakuZSetCache {
	return &goRedisZSetAdapter{rdb: rdb}
}

func (a *goRedisZSetAdapter) Exists(ctx context.Context, key string) (bool, error) {
	n, err := a.rdb.Exists(ctx, key).Result()
	return n > 0, err
}

func (a *goRedisZSetAdapter) SetMarker(ctx context.Context, key string, ttl time.Duration) error {
	return a.rdb.Set(ctx, key, "1", ttl).Err()
}

func (a *goRedisZSetAdapter) ZAddMembers(ctx context.Context, key string, ttl time.Duration, members ...ZSetMember) error {
	if len(members) == 0 {
		return nil
	}
	zs := make([]redis.Z, len(members))
	for i, m := range members {
		zs[i] = redis.Z{Score: m.Score, Member: m.Member}
	}
	pipe := a.rdb.Pipeline()
	pipe.ZAdd(ctx, key, zs...)
	pipe.Expire(ctx, key, ttl)
	_, err := pipe.Exec(ctx)
	return err
}

func (a *goRedisZSetAdapter) ZRangeByScore(ctx context.Context, key string, minScore, maxScore string, ttl time.Duration) ([]string, error) {
	res, err := a.rdb.ZRangeByScore(ctx, key, &redis.ZRangeBy{
		Min:   minScore,
		Max:   maxScore,
		Count: 5000,
	}).Result()
	if err == nil && ttl > 0 {
		_ = a.rdb.Expire(ctx, key, ttl).Err()
	}
	return res, err
}

// RedisZSetDanmakuStore implements the Bilibili / DPlayer production danmaku storage model:
//  1. Sub-millisecond writes: ZADD into Redis Sorted Set (Score = TimeMs) + enqueue into memory write-behind buffer.
//  2. Sub-millisecond reads & heatmaps: ZRANGEBYSCORE over Redis Sorted Set with 24h sliding TTL.
//  3. Peak-shaving async persistence: Background worker batches up to 200 items or every 2s into PostgreSQL.
//  4. Singleflight cold hydration: Cache misses hydrate Redis ZSET from PostgreSQL + pending buffer atomically.
type RedisZSetDanmakuStore struct {
	cache         DanmakuZSetCache
	archive       PersistentDanmakuArchive
	batchSize     int
	flushInterval time.Duration

	seq     atomic.Int64
	sfWarm  singleflight.Group[struct{}]
	writeCh chan domain.DanmakuItem

	pendingMu   sync.RWMutex
	pendingByEp map[int64][]domain.DanmakuItem
	pendingCnt  atomic.Int64

	closeOnce sync.Once
	stopCh    chan struct{}
	doneCh    chan struct{}
}

func NewRedisZSetDanmakuStore(
	cache DanmakuZSetCache,
	archive PersistentDanmakuArchive,
) *RedisZSetDanmakuStore {
	return NewRedisZSetDanmakuStoreWithConfig(cache, archive, defaultBatchFlushSize, defaultBatchFlushTimeout)
}

func NewRedisZSetDanmakuStoreWithConfig(
	cache DanmakuZSetCache,
	archive PersistentDanmakuArchive,
	batchSize int,
	flushInterval time.Duration,
) *RedisZSetDanmakuStore {
	if batchSize <= 0 {
		batchSize = defaultBatchFlushSize
	}
	if flushInterval <= 0 {
		flushInterval = defaultBatchFlushTimeout
	}
	s := &RedisZSetDanmakuStore{
		cache:         cache,
		archive:       archive,
		batchSize:     batchSize,
		flushInterval: flushInterval,
		writeCh:       make(chan domain.DanmakuItem, defaultWriteQueueSize),
		pendingByEp:   make(map[int64][]domain.DanmakuItem),
		stopCh:        make(chan struct{}),
		doneCh:        make(chan struct{}),
	}
	go s.runBatchFlusher()
	return s
}

func zsetKey(episodeID int64) string {
	return fmt.Sprintf("ks:dm:zset:%d", episodeID)
}

func warmKey(episodeID int64) string {
	return fmt.Sprintf("ks:dm:warm:%d", episodeID)
}

func (s *RedisZSetDanmakuStore) nextSnowflakeID() int64 {
	seq := s.seq.Add(1) & 0x3FF
	return (time.Now().UnixMilli() << 10) | seq
}

func (s *RedisZSetDanmakuStore) Insert(item domain.DanmakuItem) domain.DanmakuItem {
	if item.ID <= 0 {
		item.ID = s.nextSnowflakeID()
	}
	item.TimeBucket = domain.TimeBucketForMs(item.TimeMs)
	if item.CreatedAt.IsZero() {
		item.CreatedAt = time.Now().UTC()
	}

	// Track in pending overlay until confirmed flushed to PostgreSQL so cold hydrations never miss in-flight items.
	s.pendingMu.Lock()
	s.pendingByEp[item.EpisodeID] = append(s.pendingByEp[item.EpisodeID], item)
	s.pendingCnt.Add(1)
	s.pendingMu.Unlock()

	// Fast path: if episode is already warm in Redis, ZADD immediately (< 1ms).
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	if warm, err := s.cache.Exists(ctx, warmKey(item.EpisodeID)); err == nil && warm {
		if raw, mErr := json.Marshal(item); mErr == nil {
			_ = s.cache.ZAddMembers(ctx, zsetKey(item.EpisodeID), DanmakuHotZSetTTL, ZSetMember{
				Score:  float64(item.TimeMs),
				Member: string(raw),
			})
			_ = s.cache.SetMarker(ctx, warmKey(item.EpisodeID), DanmakuHotZSetTTL)
		}
	}
	cancel()

	// Enqueue for non-blocking async batch write-behind to PostgreSQL.
	select {
	case s.writeCh <- item:
	default:
		// Backpressure safety valve: flush synchronously if 4096-item queue is saturated.
		flushCtx, fCancel := context.WithTimeout(context.Background(), 3*time.Second)
		_ = s.flushBatch(flushCtx, []domain.DanmakuItem{item})
		fCancel()
	}
	return item
}

func (s *RedisZSetDanmakuStore) ensureWarm(episodeID int64) error {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	warm, err := s.cache.Exists(ctx, warmKey(episodeID))
	cancel()
	if err == nil && warm {
		return nil
	}

	_, sfErr, _ := s.sfWarm.Do(strconv.FormatInt(episodeID, 10), func() (struct{}, error) {
		checkCtx, checkCancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		alreadyWarm, cErr := s.cache.Exists(checkCtx, warmKey(episodeID))
		checkCancel()
		if cErr == nil && alreadyWarm {
			return struct{}{}, nil
		}

		loadCtx, loadCancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer loadCancel()

		archived, lErr := s.archive.ListAllByEpisode(loadCtx, episodeID)
		if lErr != nil {
			return struct{}{}, lErr
		}

		// Merge in-flight pending items (deduplicated by ID/content+time) so recently sent danmakus are included.
		s.pendingMu.RLock()
		pending := append([]domain.DanmakuItem(nil), s.pendingByEp[episodeID]...)
		s.pendingMu.RUnlock()

		seen := make(map[string]struct{}, len(archived)+len(pending))
		members := make([]ZSetMember, 0, len(archived)+len(pending))
		appendUnique := func(d domain.DanmakuItem) {
			dedupKey := fmt.Sprintf("%d:%d:%s", d.TimeMs, d.Mode, d.Content)
			if _, dup := seen[dedupKey]; dup {
				return
			}
			seen[dedupKey] = struct{}{}
			if raw, mErr := json.Marshal(d); mErr == nil {
				members = append(members, ZSetMember{
					Score:  float64(d.TimeMs),
					Member: string(raw),
				})
			}
		}
		for _, d := range archived {
			appendUnique(d)
		}
		for _, d := range pending {
			appendUnique(d)
		}

		if len(members) > 0 {
			if zErr := s.cache.ZAddMembers(loadCtx, zsetKey(episodeID), DanmakuHotZSetTTL, members...); zErr != nil {
				return struct{}{}, zErr
			}
		}
		if mErr := s.cache.SetMarker(loadCtx, warmKey(episodeID), DanmakuHotZSetTTL); mErr != nil {
			return struct{}{}, mErr
		}
		return struct{}{}, nil
	})
	return sfErr
}

func (s *RedisZSetDanmakuStore) ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem {
	startMs := bucket * domain.DanmakuBucketSizeMs
	endMs := startMs + domain.DanmakuBucketSizeMs - 1
	return s.ListRange(episodeID, startMs, endMs)
}

// ListEpisode returns all danmakus for an episode directly from Redis ZSET.
func (s *RedisZSetDanmakuStore) ListEpisode(episodeID int64) []domain.DanmakuItem {
	return s.ListRange(episodeID, 0, 24*3600*1000)
}

// ListRange queries Redis ZSET via ZRANGEBYSCORE [startMs, endMs] with automatic PG fallback if Redis is unreachable.
func (s *RedisZSetDanmakuStore) ListRange(episodeID int64, startMs, endMs int) []domain.DanmakuItem {
	if err := s.ensureWarm(episodeID); err != nil {
		log.Printf("[redis-danmaku] warm fallback to PG for ep=%d: %v", episodeID, err)
		bucket := domain.TimeBucketForMs(startMs)
		return s.archive.ListByBucket(episodeID, bucket)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	raws, err := s.cache.ZRangeByScore(
		ctx,
		zsetKey(episodeID),
		strconv.Itoa(startMs),
		strconv.Itoa(endMs),
		DanmakuHotZSetTTL,
	)
	if err != nil {
		bucket := domain.TimeBucketForMs(startMs)
		return s.archive.ListByBucket(episodeID, bucket)
	}
	_ = s.cache.SetMarker(ctx, warmKey(episodeID), DanmakuHotZSetTTL)

	items := make([]domain.DanmakuItem, 0, len(raws))
	for _, r := range raws {
		var d domain.DanmakuItem
		if json.Unmarshal([]byte(r), &d) == nil {
			items = append(items, d)
		}
	}
	sort.Slice(items, func(i, j int) bool {
		if items[i].TimeMs == items[j].TimeMs {
			return items[i].ID < items[j].ID
		}
		return items[i].TimeMs < items[j].TimeMs
	})
	return items
}

func (s *RedisZSetDanmakuStore) ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap {
	if durationSec <= 0 {
		durationSec = 1440
	}
	window := domain.DanmakuHeatmapWindowSec
	numBuckets := (durationSec + window - 1) / window
	if numBuckets > 1440 {
		numBuckets = 1440
	}

	if err := s.ensureWarm(episodeID); err != nil {
		return s.archive.ComputeHeatmap(episodeID, durationSec)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()
	raws, err := s.cache.ZRangeByScore(ctx, zsetKey(episodeID), "-inf", "+inf", DanmakuHotZSetTTL)
	if err != nil {
		return s.archive.ComputeHeatmap(episodeID, durationSec)
	}

	counts := make([]int, numBuckets)
	maxCount := 0
	for _, r := range raws {
		var d domain.DanmakuItem
		if json.Unmarshal([]byte(r), &d) == nil {
			idx := (d.TimeMs / 1000) / window
			if idx >= 0 && idx < numBuckets {
				counts[idx]++
				if counts[idx] > maxCount {
					maxCount = counts[idx]
				}
			}
		}
	}
	return domain.DanmakuHeatmap{
		EpisodeID: episodeID,
		WindowSec: window,
		MaxCount:  maxCount,
		Buckets:   counts,
	}
}

func (s *RedisZSetDanmakuStore) TotalCount() int {
	return s.archive.TotalCount() + int(s.pendingCnt.Load())
}

func (s *RedisZSetDanmakuStore) runBatchFlusher() {
	defer close(s.doneCh)
	ticker := time.NewTicker(s.flushInterval)
	defer ticker.Stop()

	batch := make([]domain.DanmakuItem, 0, s.batchSize)
	flush := func() {
		if len(batch) == 0 {
			return
		}
		toFlush := make([]domain.DanmakuItem, len(batch))
		copy(toFlush, batch)
		batch = batch[:0]

		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		_ = s.flushBatch(ctx, toFlush)
		cancel()
	}

	for {
		select {
		case item := <-s.writeCh:
			batch = append(batch, item)
			if len(batch) >= s.batchSize {
				flush()
			}
		case <-ticker.C:
			flush()
		case <-s.stopCh:
			for {
				select {
				case item := <-s.writeCh:
					batch = append(batch, item)
					if len(batch) >= s.batchSize {
						flush()
					}
				default:
					flush()
					return
				}
			}
		}
	}
}

func (s *RedisZSetDanmakuStore) flushBatch(ctx context.Context, items []domain.DanmakuItem) error {
	err := s.archive.InsertBatch(ctx, items)
	if err != nil {
		return err
	}

	flushedIDs := make(map[int64]struct{}, len(items))
	affectedEps := make(map[int64]struct{}, 8)
	for _, it := range items {
		flushedIDs[it.ID] = struct{}{}
		affectedEps[it.EpisodeID] = struct{}{}
	}

	s.pendingMu.Lock()
	var removed int64
	for epID := range affectedEps {
		cur := s.pendingByEp[epID]
		if len(cur) == 0 {
			continue
		}
		kept := cur[:0]
		for _, p := range cur {
			if _, done := flushedIDs[p.ID]; done {
				removed++
			} else {
				kept = append(kept, p)
			}
		}
		if len(kept) == 0 {
			delete(s.pendingByEp, epID)
		} else {
			s.pendingByEp[epID] = kept
		}
	}
	if removed > 0 {
		s.pendingCnt.Add(-removed)
	}
	s.pendingMu.Unlock()
	return nil
}

// Close flushes all queued write-behind danmakus to PostgreSQL before returning.
func (s *RedisZSetDanmakuStore) Close() {
	s.closeOnce.Do(func() {
		close(s.stopCh)
		<-s.doneCh
	})
}
