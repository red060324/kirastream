package service

import (
	"context"
	"fmt"
	"strings"
	"sync"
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
	GetRelations(bgmID int64) (items []domain.RelatedSubject, fresh bool, exists bool)
	SetRelations(bgmID int64, items []domain.RelatedSubject, ttl time.Duration)
	GetCharacters(bgmID int64) (items []domain.AnimeCharacter, fresh bool, exists bool)
	SetCharacters(bgmID int64, items []domain.AnimeCharacter, ttl time.Duration)
}

type PopularUpstreamProvider interface {
	FetchPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, int, error)
}

type SeasonCalendarUpstreamProvider interface {
	FetchSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, error)
}

type TagSearchUpstreamProvider interface {
	SearchAnimesByTag(ctx context.Context, keyword, tag string, limit int) ([]domain.AnimeSummary, error)
}

type RelationsUpstreamProvider interface {
	FetchRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error)
}

type CharactersUpstreamProvider interface {
	FetchCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error)
}

type seasonCacheItem struct {
	days      []domain.CalendarDay
	expiresAt time.Time
}

type CatalogService struct {
	upstream     UpstreamCatalogProvider
	store        CatalogCacheStore
	sfCalendar   singleflight.Group[[]domain.CalendarDay]
	sfDetail     singleflight.Group[*domain.AnimeDetail]
	sfSearch     singleflight.Group[[]domain.AnimeSummary]
	sfRelations  singleflight.Group[[]domain.RelatedSubject]
	sfCharacters singleflight.Group[[]domain.AnimeCharacter]
	seasonMu     sync.RWMutex
	seasonCache  map[string]seasonCacheItem
}

func NewCatalogService(upstream UpstreamCatalogProvider, store CatalogCacheStore) *CatalogService {
	return &CatalogService{
		upstream:    upstream,
		store:       store,
		seasonCache: make(map[string]seasonCacheItem),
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
	return s.SearchAnimesWithTag(ctx, rawQuery, "", limit)
}

func (s *CatalogService) SearchAnimesWithTag(ctx context.Context, rawQuery, rawTag string, limit int) ([]domain.AnimeSummary, error) {
	q := strings.TrimSpace(rawQuery)
	tag := strings.TrimSpace(rawTag)
	if q == "" && tag == "" {
		return nil, fmt.Errorf("%w: search query q or tag is required", domain.ErrInvalidParam)
	}
	if limit <= 0 || limit > 50 {
		limit = 20
	}

	cacheKey := fmt.Sprintf("%s:%s:%d", strings.ToLower(q), strings.ToLower(tag), limit)
	if cached, ok := s.store.GetSearch(cacheKey); ok {
		return cached, nil
	}

	items, err, _ := s.sfSearch.Do(cacheKey, func() ([]domain.AnimeSummary, error) {
		var (
			fetched []domain.AnimeSummary
			err     error
		)
		if tag != "" {
			tp, ok := s.upstream.(TagSearchUpstreamProvider)
			if !ok {
				return nil, fmt.Errorf("%w: tag search not supported by upstream", domain.ErrUpstreamUnavailable)
			}
			fetched, err = tp.SearchAnimesByTag(ctx, q, tag, limit)
		} else {
			fetched, err = s.upstream.SearchAnimes(ctx, q, limit)
		}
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

func (s *CatalogService) GetAnimeRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error) {
	if bgmID <= 0 {
		return nil, fmt.Errorf("%w: bgmId must be positive", domain.ErrInvalidParam)
	}
	if items, fresh, exists := s.store.GetRelations(bgmID); exists && fresh {
		return items, nil
	}
	rp, ok := s.upstream.(RelationsUpstreamProvider)
	if !ok {
		return nil, fmt.Errorf("%w: relations not supported by upstream", domain.ErrUpstreamUnavailable)
	}
	key := fmt.Sprintf("relations:%d", bgmID)
	items, err, _ := s.sfRelations.Do(key, func() ([]domain.RelatedSubject, error) {
		fetched, err := rp.FetchRelations(ctx, bgmID)
		if err != nil {
			if stale, _, exists := s.store.GetRelations(bgmID); exists {
				return stale, nil
			}
			return nil, err
		}
		if fetched == nil {
			fetched = []domain.RelatedSubject{}
		}
		s.store.SetRelations(bgmID, fetched, repository.RelationsCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return nil, err
	}
	return items, nil
}

func (s *CatalogService) GetAnimeCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error) {
	if bgmID <= 0 {
		return nil, fmt.Errorf("%w: bgmId must be positive", domain.ErrInvalidParam)
	}
	if items, fresh, exists := s.store.GetCharacters(bgmID); exists && fresh {
		return items, nil
	}
	cp, ok := s.upstream.(CharactersUpstreamProvider)
	if !ok {
		return nil, fmt.Errorf("%w: characters not supported by upstream", domain.ErrUpstreamUnavailable)
	}
	key := fmt.Sprintf("characters:%d", bgmID)
	items, err, _ := s.sfCharacters.Do(key, func() ([]domain.AnimeCharacter, error) {
		fetched, err := cp.FetchCharacters(ctx, bgmID)
		if err != nil {
			if stale, _, exists := s.store.GetCharacters(bgmID); exists {
				return stale, nil
			}
			return nil, err
		}
		if fetched == nil {
			fetched = []domain.AnimeCharacter{}
		}
		s.store.SetCharacters(bgmID, fetched, repository.CharactersCacheTTL)
		return fetched, nil
	})
	if err != nil {
		return nil, err
	}
	return items, nil
}

func (s *CatalogService) GetPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, error) {
	if limit <= 0 || limit > 20 {
		limit = 20
	}
	if offset < 0 {
		offset = 0
	}
	cleanSort := strings.ToLower(strings.TrimSpace(sortMode))
	if cleanSort == "" {
		cleanSort = "heat"
	}
	cleanTag := strings.TrimSpace(tag)
	cacheKey := fmt.Sprintf("popular:%s:%s:%d:%d", cleanSort, strings.ToLower(cleanTag), limit, offset)
	if cached, ok := s.store.GetSearch(cacheKey); ok {
		return cached, nil
	}

	pp, ok := s.upstream.(PopularUpstreamProvider)
	if !ok {
		return nil, fmt.Errorf("%w: popular feed not supported by upstream", domain.ErrUpstreamUnavailable)
	}

	items, err, _ := s.sfSearch.Do(cacheKey, func() ([]domain.AnimeSummary, error) {
		fetched, _, err := pp.FetchPopular(ctx, cleanSort, cleanTag, limit, offset)
		if err != nil {
			return nil, err
		}
		s.store.SetSearch(cacheKey, fetched, 15*time.Minute)
		return fetched, nil
	})
	if err != nil {
		return nil, err
	}
	return items, nil
}

func (s *CatalogService) GetSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, bool, error) {
	if year < 1990 || year > 2100 || season < 1 || season > 4 {
		return nil, false, fmt.Errorf("%w: invalid year or season", domain.ErrInvalidParam)
	}
	key := fmt.Sprintf("season:%04d:%d", year, season)
	s.seasonMu.RLock()
	cached, exists := s.seasonCache[key]
	s.seasonMu.RUnlock()
	if exists && time.Now().Before(cached.expiresAt) {
		return cached.days, true, nil
	}

	sp, ok := s.upstream.(SeasonCalendarUpstreamProvider)
	if !ok {
		return nil, false, fmt.Errorf("%w: season calendar not supported by upstream", domain.ErrUpstreamUnavailable)
	}

	days, err, _ := s.sfCalendar.Do(key, func() ([]domain.CalendarDay, error) {
		fetched, err := sp.FetchSeasonCalendar(ctx, year, season)
		if err != nil {
			if exists {
				return cached.days, nil
			}
			return nil, err
		}
		s.seasonMu.Lock()
		s.seasonCache[key] = seasonCacheItem{
			days:      fetched,
			expiresAt: time.Now().Add(repository.CalendarCacheTTL),
		}
		s.seasonMu.Unlock()
		return fetched, nil
	})
	if err != nil {
		return nil, false, err
	}
	return days, false, nil
}
