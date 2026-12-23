package repository

import (
	"context"
	"encoding/json"
	"fmt"
	"time"

	"github.com/redis/go-redis/v9"
	"github.com/red060324/kirastream/services/api/internal/domain"
)

// RedisCatalogStore provides a two-tier cache: Redis (shared L2 with TTL) + MemoryCatalogStore
// (fast L1 & stale-while-error fallback when upstream providers are degraded).
type RedisCatalogStore struct {
	rdb   *redis.Client
	local *MemoryCatalogStore
}

func NewRedisCatalogStore(rdb *redis.Client) *RedisCatalogStore {
	return &RedisCatalogStore{
		rdb:   rdb,
		local: NewMemoryCatalogStore(),
	}
}

func (s *RedisCatalogStore) GetCalendar() ([]domain.CalendarDay, bool, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	if raw, err := s.rdb.Get(ctx, "ks:catalog:calendar").Bytes(); err == nil {
		var days []domain.CalendarDay
		if json.Unmarshal(raw, &days) == nil && len(days) > 0 {
			s.local.SetCalendar(days, CalendarCacheTTL)
			return days, true, true
		}
	}
	return s.local.GetCalendar()
}

func (s *RedisCatalogStore) SetCalendar(days []domain.CalendarDay, ttl time.Duration) {
	s.local.SetCalendar(days, ttl)
	if raw, err := json.Marshal(days); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		_ = s.rdb.Set(ctx, "ks:catalog:calendar", raw, ttl).Err()
	}
}

func (s *RedisCatalogStore) GetAnimeDetail(bgmID int64) (*domain.AnimeDetail, bool, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	key := fmt.Sprintf("ks:catalog:detail:v2:%d", bgmID)
	if raw, err := s.rdb.Get(ctx, key).Bytes(); err == nil {
		var detail domain.AnimeDetail
		if json.Unmarshal(raw, &detail) == nil {
			s.local.SetAnimeDetail(bgmID, &detail, AnimeDetailCacheTTL)
			return &detail, true, true
		}
	}
	return s.local.GetAnimeDetail(bgmID)
}

func (s *RedisCatalogStore) SetAnimeDetail(bgmID int64, detail *domain.AnimeDetail, ttl time.Duration) {
	if ttl <= 0 {
		ttl = AnimeDetailCacheTTL
	}
	s.local.SetAnimeDetail(bgmID, detail, ttl)
	if raw, err := json.Marshal(detail); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		_ = s.rdb.Set(ctx, fmt.Sprintf("ks:catalog:detail:v2:%d", bgmID), raw, ttl).Err()
	}
}

func (s *RedisCatalogStore) GetSearch(key string) ([]domain.AnimeSummary, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	if raw, err := s.rdb.Get(ctx, "ks:catalog:search:"+key).Bytes(); err == nil {
		var items []domain.AnimeSummary
		if json.Unmarshal(raw, &items) == nil {
			return items, true
		}
	}
	return s.local.GetSearch(key)
}

func (s *RedisCatalogStore) SetSearch(key string, items []domain.AnimeSummary, ttl time.Duration) {
	if ttl <= 0 {
		ttl = SearchCacheTTL
	}
	s.local.SetSearch(key, items, ttl)
	if raw, err := json.Marshal(items); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		_ = s.rdb.Set(ctx, "ks:catalog:search:"+key, raw, ttl).Err()
	}
}

func (s *RedisCatalogStore) GetRelations(bgmID int64) ([]domain.RelatedSubject, bool, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	key := fmt.Sprintf("ks:catalog:relations:%d", bgmID)
	if raw, err := s.rdb.Get(ctx, key).Bytes(); err == nil {
		var items []domain.RelatedSubject
		if json.Unmarshal(raw, &items) == nil {
			s.local.SetRelations(bgmID, items, RelationsCacheTTL)
			return items, true, true
		}
	}
	return s.local.GetRelations(bgmID)
}

func (s *RedisCatalogStore) SetRelations(bgmID int64, items []domain.RelatedSubject, ttl time.Duration) {
	if ttl <= 0 {
		ttl = RelationsCacheTTL
	}
	s.local.SetRelations(bgmID, items, ttl)
	if raw, err := json.Marshal(items); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		_ = s.rdb.Set(ctx, fmt.Sprintf("ks:catalog:relations:%d", bgmID), raw, ttl).Err()
	}
}

func (s *RedisCatalogStore) GetCharacters(bgmID int64) ([]domain.AnimeCharacter, bool, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
	defer cancel()

	key := fmt.Sprintf("ks:catalog:characters:%d", bgmID)
	if raw, err := s.rdb.Get(ctx, key).Bytes(); err == nil {
		var items []domain.AnimeCharacter
		if json.Unmarshal(raw, &items) == nil {
			s.local.SetCharacters(bgmID, items, CharactersCacheTTL)
			return items, true, true
		}
	}
	return s.local.GetCharacters(bgmID)
}

func (s *RedisCatalogStore) SetCharacters(bgmID int64, items []domain.AnimeCharacter, ttl time.Duration) {
	if ttl <= 0 {
		ttl = CharactersCacheTTL
	}
	s.local.SetCharacters(bgmID, items, ttl)
	if raw, err := json.Marshal(items); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
		defer cancel()
		_ = s.rdb.Set(ctx, fmt.Sprintf("ks:catalog:characters:%d", bgmID), raw, ttl).Err()
	}
}
