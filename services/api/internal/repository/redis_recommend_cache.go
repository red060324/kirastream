package repository

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"time"

	"github.com/redis/go-redis/v9"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
)

// RedisRecommendCache stores AI semantic recommendation results in Redis with explicit TTL,
// keeping kirastream-api stateless and bounded in memory.
type RedisRecommendCache struct {
	rdb *redis.Client
}

func NewRedisRecommendCache(rdb *redis.Client) *RedisRecommendCache {
	return &RedisRecommendCache{rdb: rdb}
}

func redisRecKey(key string) string {
	sum := sha256.Sum256([]byte(key))
	return "ks:ai:rec:" + hex.EncodeToString(sum[:16])
}

func (c *RedisRecommendCache) Get(ctx context.Context, key string) ([]rag.RecommendHit, bool) {
	if c == nil || c.rdb == nil {
		return nil, false
	}
	getCtx, cancel := context.WithTimeout(ctx, 500*time.Millisecond)
	defer cancel()

	raw, err := c.rdb.Get(getCtx, redisRecKey(key)).Bytes()
	if err != nil || len(raw) == 0 {
		return nil, false
	}
	var hits []rag.RecommendHit
	if err := json.Unmarshal(raw, &hits); err != nil || len(hits) == 0 {
		return nil, false
	}
	return hits, true
}

func (c *RedisRecommendCache) Set(ctx context.Context, key string, hits []rag.RecommendHit, ttl time.Duration) {
	if c == nil || c.rdb == nil || len(hits) == 0 || ttl <= 0 {
		return
	}
	raw, err := json.Marshal(hits)
	if err != nil {
		return
	}
	setCtx, cancel := context.WithTimeout(ctx, 500*time.Millisecond)
	defer cancel()
	_ = c.rdb.Set(setCtx, redisRecKey(key), raw, ttl).Err()
}

var _ rag.RecommendCache = (*RedisRecommendCache)(nil)
