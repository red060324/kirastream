package repository

import (
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	// Explicit cache TTLs per docs/reference/engineering-standards.md (never undecided 0).
	CalendarCacheTTL    = 30 * time.Minute
	AnimeDetailCacheTTL = 1 * time.Hour
	SearchCacheTTL      = 10 * time.Minute
)

type cacheEntry[T any] struct {
	value     T
	expiresAt time.Time
}

// MemoryCatalogStore provides thread-safe TTL caching with stale-fallback support
// when local PostgreSQL/Redis containers are not running.
type MemoryCatalogStore struct {
	mu       sync.RWMutex
	nowFn    func() time.Time
	calendar *cacheEntry[[]domain.CalendarDay]
	details  map[int64]cacheEntry[*domain.AnimeDetail]
	searches map[string]cacheEntry[[]domain.AnimeSummary]
}

func NewMemoryCatalogStore() *MemoryCatalogStore {
	return &MemoryCatalogStore{
		nowFn:    time.Now,
		details:  make(map[int64]cacheEntry[*domain.AnimeDetail]),
		searches: make(map[string]cacheEntry[[]domain.AnimeSummary]),
	}
}

func (s *MemoryCatalogStore) GetCalendar() ([]domain.CalendarDay, bool, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if s.calendar == nil {
		return nil, false, false
	}
	fresh := s.nowFn().Before(s.calendar.expiresAt)
	return s.calendar.value, fresh, true
}

func (s *MemoryCatalogStore) SetCalendar(days []domain.CalendarDay, ttl time.Duration) {
	if ttl <= 0 {
		ttl = CalendarCacheTTL
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.calendar = &cacheEntry[[]domain.CalendarDay]{
		value:     days,
		expiresAt: s.nowFn().Add(ttl),
	}
}

func (s *MemoryCatalogStore) GetAnimeDetail(bgmID int64) (*domain.AnimeDetail, bool, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	entry, ok := s.details[bgmID]
	if !ok {
		return nil, false, false
	}
	fresh := s.nowFn().Before(entry.expiresAt)
	return entry.value, fresh, true
}

func (s *MemoryCatalogStore) SetAnimeDetail(bgmID int64, detail *domain.AnimeDetail, ttl time.Duration) {
	if ttl <= 0 {
		ttl = AnimeDetailCacheTTL
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.details[bgmID] = cacheEntry[*domain.AnimeDetail]{
		value:     detail,
		expiresAt: s.nowFn().Add(ttl),
	}
}

func (s *MemoryCatalogStore) GetSearch(key string) ([]domain.AnimeSummary, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	entry, ok := s.searches[key]
	if !ok || !s.nowFn().Before(entry.expiresAt) {
		return nil, false
	}
	return entry.value, true
}

func (s *MemoryCatalogStore) SetSearch(key string, items []domain.AnimeSummary, ttl time.Duration) {
	if ttl <= 0 {
		ttl = SearchCacheTTL
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.searches[key] = cacheEntry[[]domain.AnimeSummary]{
		value:     items,
		expiresAt: s.nowFn().Add(ttl),
	}
}
