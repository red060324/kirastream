package service

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/singleflight"
	"github.com/red060324/kirastream/services/api/internal/repository"
)

const (
	// Open-source CC-licensed animation sample stream (Blender Foundation Big Buck Bunny)
	// for out-of-the-box player verification without any unauthorized video sources.
	DefaultDemoStreamURL = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
)

// UpstreamCatalogProvider defines the narrow consumer interface for upstream metadata.
type UpstreamCatalogProvider interface {
	FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error)
	FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error)
	SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error)
}

// CatalogCacheStore defines the narrow consumer interface for catalog caching.
type CatalogCacheStore interface {
	GetCalendar() (days []domain.CalendarDay, fresh bool, exists bool)
	SetCalendar(days []domain.CalendarDay, ttl time.Duration)
	GetAnimeDetail(bgmID int64) (detail *domain.AnimeDetail, fresh bool, exists bool)
	SetAnimeDetail(bgmID int64, detail *domain.AnimeDetail, ttl time.Duration)
	GetSearch(key string) (items []domain.AnimeSummary, fresh bool)
	SetSearch(key string, items []domain.AnimeSummary, ttl time.Duration)
}

type CatalogService struct {
	upstream   UpstreamCatalogProvider
	store      CatalogCacheStore
	sfCalendar singleflight.Group[[]domain.CalendarDay]
	sfDetail   singleflight.Group[*domain.AnimeDetail]
	sfSearch   singleflight.Group[[]domain.AnimeSummary]
}

func NewCatalogService(upstream UpstreamCatalogProvider, store CatalogCacheStore) *CatalogService {
	return &CatalogService{
		upstream: upstream,
		store:    store,
	}
}

func (s *CatalogService) GetCalendar(ctx context.Context) ([]domain.CalendarDay, bool, error) {
	if days, fresh, exists := s.store.GetCalendar(); exists && fresh {
		return days, true, nil
	}

	days, err, _ := s.sfCalendar.Do("calendar", func() ([]domain.CalendarDay, error) {
		fetched, err := s.upstream.FetchCalendar(ctx)
		if err != nil {
			// Graceful degradation: serve stale cache if upstream fails.
			if stale, _, exists := s.store.GetCalendar(); exists {
				return stale, nil
			}
			return nil, err
		}
		s.store.SetCalendar(fetched, repository.CalendarCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return nil, false, err
	}
	return days, false, nil
}

func (s *CatalogService) SyncCalendar(ctx context.Context) (int, time.Time, error) {
	days, err, _ := s.sfCalendar.Do("calendar-sync", func() ([]domain.CalendarDay, error) {
		fetched, err := s.upstream.FetchCalendar(ctx)
		if err != nil {
			return nil, err
		}
		s.store.SetCalendar(fetched, repository.CalendarCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return 0, time.Time{}, err
	}
	count := 0
	for _, d := range days {
		count += len(d.Items)
	}
	return count, time.Now().UTC(), nil
}

func (s *CatalogService) GetAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	if bgmID <= 0 {
		return nil, fmt.Errorf("%w: bgmId must be positive", domain.ErrInvalidParam)
	}

	if detail, fresh, exists := s.store.GetAnimeDetail(bgmID); exists && fresh {
		return detail, nil
	}

	key := fmt.Sprintf("detail:%d", bgmID)
	detail, err, _ := s.sfDetail.Do(key, func() (*domain.AnimeDetail, error) {
		fetched, err := s.upstream.FetchAnimeDetail(ctx, bgmID)
		if err != nil {
			if stale, _, exists := s.store.GetAnimeDetail(bgmID); exists {
				return stale, nil
			}
			return nil, err
		}
		if fetched.DemoStreamURL == "" {
			fetched.DemoStreamURL = DefaultDemoStreamURL
		}
		s.store.SetAnimeDetail(bgmID, fetched, repository.AnimeDetailCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return nil, err
	}
	return detail, nil
}

func (s *CatalogService) SearchAnimes(ctx context.Context, rawQuery string, limit int) ([]domain.AnimeSummary, error) {
	q := strings.TrimSpace(rawQuery)
	if q == "" {
		return nil, fmt.Errorf("%w: search query q is required", domain.ErrInvalidParam)
	}
	if limit <= 0 || limit > 50 {
		limit = 20
	}

	cacheKey := fmt.Sprintf("%s:%d", strings.ToLower(q), limit)
	if cached, ok := s.store.GetSearch(cacheKey); ok {
		return cached, nil
	}

	items, err, _ := s.sfSearch.Do(cacheKey, func() ([]domain.AnimeSummary, error) {
		fetched, err := s.upstream.SearchAnimes(ctx, q, limit)
		if err != nil {
			return nil, err
		}
		s.store.SetSearch(cacheKey, fetched, repository.SearchCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return nil, err
	}
	return items, nil
}
