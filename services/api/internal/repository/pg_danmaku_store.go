package repository

import (
	"context"
	"log"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/red060324/kirastream/services/api/internal/domain"
)

// PgDanmakuStore persists sharded danmakus in PostgreSQL (table: danmakus).
type PgDanmakuStore struct {
	pool *pgxpool.Pool
}

func NewPgDanmakuStore(pool *pgxpool.Pool) *PgDanmakuStore {
	return &PgDanmakuStore{pool: pool}
}

func (s *PgDanmakuStore) Insert(item domain.DanmakuItem) domain.DanmakuItem {
	item.TimeBucket = domain.TimeBucketForMs(item.TimeMs)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var id int64
	var createdAt time.Time
	err := s.pool.QueryRow(ctx, `
		INSERT INTO danmakus (episode_id, time_ms, time_bucket, mode, color, content, sender_name, is_spoiler)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
		RETURNING id, created_at
	`, item.EpisodeID, item.TimeMs, item.TimeBucket, int(item.Mode), item.Color, item.Content, item.SenderName, item.IsSpoiler).
		Scan(&id, &createdAt)
	if err != nil {
		log.Printf("[pg-danmaku] insert error: %v", err)
		item.CreatedAt = time.Now().UTC()
		return item
	}
	item.ID = id
	item.CreatedAt = createdAt.UTC()
	return item
}

func (s *PgDanmakuStore) ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	rows, err := s.pool.Query(ctx, `
		SELECT id, episode_id, time_ms, time_bucket, mode, color, content, sender_name, is_spoiler, created_at
		FROM danmakus
		WHERE episode_id = $1 AND time_bucket = $2
		ORDER BY time_ms ASC, id ASC
		LIMIT 2000
	`, episodeID, bucket)
	if err != nil {
		log.Printf("[pg-danmaku] list bucket error: %v", err)
		return []domain.DanmakuItem{}
	}
	defer rows.Close()

	out := make([]domain.DanmakuItem, 0)
	for rows.Next() {
		var d domain.DanmakuItem
		var modeInt int
		if err := rows.Scan(&d.ID, &d.EpisodeID, &d.TimeMs, &d.TimeBucket, &modeInt, &d.Color, &d.Content, &d.SenderName, &d.IsSpoiler, &d.CreatedAt); err == nil {
			d.Mode = domain.DanmakuMode(modeInt)
			d.CreatedAt = d.CreatedAt.UTC()
			out = append(out, d)
		}
	}
	return out
}

func (s *PgDanmakuStore) ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap {
	if durationSec <= 0 {
		durationSec = 1440
	}
	window := domain.DanmakuHeatmapWindowSec
	numBuckets := (durationSec + window - 1) / window
	if numBuckets > 1440 {
		numBuckets = 1440
	}
	counts := make([]int, numBuckets)

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	rows, err := s.pool.Query(ctx, `
		SELECT (time_ms / 1000) / $2 AS idx, COUNT(*)::int
		FROM danmakus
		WHERE episode_id = $1
		GROUP BY idx
	`, episodeID, window)
	if err != nil {
		log.Printf("[pg-danmaku] heatmap error: %v", err)
		return domain.DanmakuHeatmap{
			EpisodeID: episodeID,
			WindowSec: window,
			MaxCount:  0,
			Buckets:   counts,
		}
	}
	defer rows.Close()

	maxCount := 0
	for rows.Next() {
		var idx, cnt int
		if err := rows.Scan(&idx, &cnt); err == nil && idx >= 0 && idx < numBuckets {
			counts[idx] = cnt
			if cnt > maxCount {
				maxCount = cnt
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

func (s *PgDanmakuStore) TotalCount() int {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var total int
	if err := s.pool.QueryRow(ctx, `SELECT COUNT(*)::int FROM danmakus`).Scan(&total); err != nil {
		log.Printf("[pg-danmaku] count error: %v", err)
		return 0
	}
	return total
}
