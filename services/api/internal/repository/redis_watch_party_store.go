package repository

import (
	"context"
	"strings"
	"time"

	"github.com/redis/go-redis/v9"
)

// RedisWatchPartyStore persists serialized Watch Party room snapshots in Redis
// so rooms survive container restarts and mobile background disconnects during the grace window.
type RedisWatchPartyStore struct {
	rdb *redis.Client
}

func NewRedisWatchPartyStore(rdb *redis.Client) *RedisWatchPartyStore {
	return &RedisWatchPartyStore{rdb: rdb}
}

func wpRedisKey(code string) string {
	return "ks:wp:room:" + strings.ToUpper(strings.TrimSpace(code))
}

func (s *RedisWatchPartyStore) SaveRoomJSON(ctx context.Context, code string, raw []byte, ttl time.Duration) error {
	if s == nil || s.rdb == nil || ttl <= 0 || len(raw) == 0 {
		return nil
	}
	saveCtx, cancel := context.WithTimeout(ctx, 500*time.Millisecond)
	defer cancel()
	return s.rdb.Set(saveCtx, wpRedisKey(code), raw, ttl).Err()
}

func (s *RedisWatchPartyStore) LoadRoomJSON(ctx context.Context, code string) ([]byte, error) {
	if s == nil || s.rdb == nil {
		return nil, nil
	}
	loadCtx, cancel := context.WithTimeout(ctx, 500*time.Millisecond)
	defer cancel()
	raw, err := s.rdb.Get(loadCtx, wpRedisKey(code)).Bytes()
	if err != nil || len(raw) == 0 {
		return nil, nil
	}
	return raw, nil
}

func (s *RedisWatchPartyStore) DeleteRoom(ctx context.Context, code string) error {
	if s == nil || s.rdb == nil {
		return nil
	}
	delCtx, cancel := context.WithTimeout(ctx, 500*time.Millisecond)
	defer cancel()
	return s.rdb.Del(delCtx, wpRedisKey(code)).Err()
}
