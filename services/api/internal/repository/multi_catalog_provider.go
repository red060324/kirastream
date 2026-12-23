package repository

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	defaultAniListGraphQLURL = "https://graphql.anilist.co"
)

var weekdayNamesCn = map[int]string{
	1: "星期一",
	2: "星期二",
	3: "星期三",
	4: "星期四",
	5: "星期五",
	6: "星期六",
	7: "星期日",
}

var htmlTagRegex = regexp.MustCompile(`<[^>]*>`)

// CatalogProvider mirrors service.UpstreamCatalogProvider so multiple upstream sources
// can be composed into an ordered fallback chain.
type CatalogProvider interface {
	FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error)
	FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error)
	SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error)
}

// MultiCatalogProvider queries ordered upstream providers and transparently falls back
// when an upstream times out or is unreachable in the current deployment region.
type MultiCatalogProvider struct {
	providers []CatalogProvider
}

func NewMultiCatalogProvider(providers ...CatalogProvider) *MultiCatalogProvider {
	valid := make([]CatalogProvider, 0, len(providers))
	for _, p := range providers {
		if p != nil {
			valid = append(valid, p)
		}
	}
	return &MultiCatalogProvider{providers: valid}
}

func (m *MultiCatalogProvider) FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error) {
	var lastErr error
	for _, p := range m.providers {
		days, err := p.FetchCalendar(ctx)
		if err == nil && len(days) > 0 {
			return days, nil
		}
		if err != nil {
			lastErr = err
		}
	}
	if lastErr == nil {
		lastErr = domain.ErrUpstreamUnavailable
	}
	return nil, lastErr
}

type detailPrimaryProvider interface {
	IsDetailPrimaryProvider() bool
}

type relationsProvider interface {
	FetchRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error)
}

type charactersProvider interface {
	FetchCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error)
}

type tagSearchProvider interface {
	SearchAnimesByTag(ctx context.Context, keyword, tag string, limit int) ([]domain.AnimeSummary, error)
}

func (m *MultiCatalogProvider) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	var lastErr error
	// Prioritize providers that deliver full localized Bangumi detail/episodes/rank.
	// Only fall back to secondary providers on non-ErrNotFound upstream errors.
	for _, p := range m.providers {
		dp, ok := p.(detailPrimaryProvider)
		if !ok || !dp.IsDetailPrimaryProvider() {
			continue
		}
		detail, err := p.FetchAnimeDetail(ctx, bgmID)
		if err == nil && detail != nil {
			return detail, nil
		}
		if errors.Is(err, domain.ErrNotFound) {
			return nil, err
		}
		if err != nil {
			lastErr = err
		}
	}
	for _, p := range m.providers {
		if dp, ok := p.(detailPrimaryProvider); ok && dp.IsDetailPrimaryProvider() {
			continue
		}
		detail, err := p.FetchAnimeDetail(ctx, bgmID)
		if err == nil && detail != nil {
			return detail, nil
		}
		if err != nil {
			lastErr = err
		}
	}
	if lastErr == nil {
		lastErr = domain.ErrNotFound
	}
	return nil, lastErr
}

func (m *MultiCatalogProvider) SearchAnimesByTag(ctx context.Context, keyword, tag string, limit int) ([]domain.AnimeSummary, error) {
	var lastErr error
	for _, p := range m.providers {
		tp, ok := p.(tagSearchProvider)
		if !ok {
			continue
		}
		items, err := tp.SearchAnimesByTag(ctx, keyword, tag, limit)
		if err == nil {
			return items, nil
		}
		lastErr = err
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return []domain.AnimeSummary{}, nil
}

func (m *MultiCatalogProvider) FetchRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error) {
	var lastErr error
	for _, p := range m.providers {
		rp, ok := p.(relationsProvider)
		if !ok {
			continue
		}
		items, err := rp.FetchRelations(ctx, bgmID)
		if err == nil {
			return items, nil
		}
		if errors.Is(err, domain.ErrNotFound) {
			return nil, err
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = domain.ErrUpstreamUnavailable
	}
	return nil, lastErr
}

func (m *MultiCatalogProvider) FetchCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error) {
	var lastErr error
	for _, p := range m.providers {
		cp, ok := p.(charactersProvider)
		if !ok {
			continue
		}
		items, err := cp.FetchCharacters(ctx, bgmID)
		if err == nil {
			return items, nil
		}
		if errors.Is(err, domain.ErrNotFound) {
			return nil, err
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = domain.ErrUpstreamUnavailable
	}
	return nil, lastErr
}

func (m *MultiCatalogProvider) SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error) {
	var lastErr error
	for _, p := range m.providers {
		items, err := p.SearchAnimes(ctx, keyword, limit)
		if err == nil && len(items) > 0 {
			return items, nil
		}
		if err != nil {
			lastErr = err
		}
	}
	if lastErr != nil {
		return nil, lastErr
	}
	return []domain.AnimeSummary{}, nil
}

type popularProvider interface {
	FetchPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, int, error)
}

type seasonCalendarProvider interface {
	FetchSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, error)
}

func (m *MultiCatalogProvider) FetchPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, int, error) {
	var lastErr error
	for _, p := range m.providers {
		pp, ok := p.(popularProvider)
		if !ok {
			continue
		}
		items, total, err := pp.FetchPopular(ctx, sortMode, tag, limit, offset)
		if err == nil && len(items) > 0 {
			return items, total, nil
		}
		if err != nil {
			lastErr = err
		}
	}
	if lastErr != nil {
		return nil, 0, lastErr
	}
	return []domain.AnimeSummary{}, 0, nil
}

func (m *MultiCatalogProvider) FetchSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, error) {
	var lastErr error
	for _, p := range m.providers {
		sp, ok := p.(seasonCalendarProvider)
		if !ok {
			continue
		}
		days, err := sp.FetchSeasonCalendar(ctx, year, season)
		if err == nil && len(days) > 0 {
			return days, nil
		}
		if err != nil {
			lastErr = err
		}
	}
	if lastErr == nil {
		lastErr = domain.ErrUpstreamUnavailable
	}
	return nil, lastErr
}

// AniListMeta holds cover, rating, description, genres, and episode counts cached from AniList.
type AniListMeta struct {
	ID          int64
	CoverURL    string
	Rating      float64
	RatingCount int
	Description string
	Genres      []string
	Episodes    int
}

// AniListProvider queries the public AniList GraphQL API for global anime metadata enrichment and fallback.
type AniListProvider struct {
	endpoint   string
	httpClient *http.Client
	mu         sync.RWMutex
	metaByID   map[int64]AniListMeta
	metaByName map[string]AniListMeta
}

func NewAniListProvider(endpoint string, client *http.Client) *AniListProvider {
	if endpoint == "" {
		endpoint = defaultAniListGraphQLURL
	}
	if client == nil {
		client = &http.Client{Timeout: 6 * time.Second}
	}
	return &AniListProvider{
		endpoint:   endpoint,
		httpClient: client,
		metaByID:   make(map[int64]AniListMeta),
		metaByName: make(map[string]AniListMeta),
	}
}

func (a *AniListProvider) postGraphQL(ctx context.Context, query string, variables map[string]any, dst any) error {
	payload, err := json.Marshal(map[string]any{
		"query":     query,
		"variables": variables,
	})
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.endpoint, bytes.NewReader(payload))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "KiraStream/1.3")

	resp, err := a.httpClient.Do(req)
	if err != nil {
		return fmt.Errorf("%w: anilist request failed: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("%w: anilist status %d", domain.ErrUpstreamUnavailable, resp.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(dst)
}

// FetchBatchByIDs batch-fetches AniList metadata (up to 50 IDs per chunk) with in-memory caching.
func (a *AniListProvider) FetchBatchByIDs(ctx context.Context, ids []int64) map[int64]AniListMeta {
	result := make(map[int64]AniListMeta, len(ids))
	missing := make([]int64, 0)

	a.mu.RLock()
	for _, id := range ids {
		if id <= 0 {
			continue
		}
		if cached, ok := a.metaByID[id]; ok {
			result[id] = cached
		} else {
			missing = append(missing, id)
		}
	}
	a.mu.RUnlock()

	if len(missing) == 0 {
		return result
	}

	// Deduplicate missing IDs
	seen := make(map[int64]struct{}, len(missing))
	unique := make([]int64, 0, len(missing))
	for _, id := range missing {
		if _, ok := seen[id]; !ok {
			seen[id] = struct{}{}
			unique = append(unique, id)
		}
	}

	const q = `query ($ids: [Int]) { Page(page: 1, perPage: 50) { media(id_in: $ids, type: ANIME) { id coverImage { large } averageScore popularity description(asHtml: false) genres episodes } } }`
	for start := 0; start < len(unique); start += 50 {
		end := start + 50
		if end > len(unique) {
			end = len(unique)
		}
		chunk := unique[start:end]
		var res struct {
			Data struct {
				Page struct {
					Media []struct {
						ID         int64    `json:"id"`
						CoverImage struct {
							Large string `json:"large"`
						} `json:"coverImage"`
						AverageScore int      `json:"averageScore"`
						Popularity   int      `json:"popularity"`
						Description  string   `json:"description"`
						Genres       []string `json:"genres"`
						Episodes     int      `json:"episodes"`
					} `json:"media"`
				} `json:"Page"`
			} `json:"data"`
		}
		if err := a.postGraphQL(ctx, q, map[string]any{"ids": chunk}, &res); err != nil {
			continue
		}
		a.mu.Lock()
		for _, m := range res.Data.Page.Media {
			meta := AniListMeta{
				ID:          m.ID,
				CoverURL:    NormalizeCoverURL(m.CoverImage.Large),
				Rating:      float64(m.AverageScore) / 10.0,
				RatingCount: m.Popularity,
				Description: strings.TrimSpace(htmlTagRegex.ReplaceAllString(m.Description, "")),
				Genres:      m.Genres,
				Episodes:    m.Episodes,
			}
			a.metaByID[m.ID] = meta
			result[m.ID] = meta
		}
		a.mu.Unlock()
	}
	return result
}

// LookupByTitle searches AniList for a single title when an explicit AniList ID mapping is absent.
func (a *AniListProvider) LookupByTitle(ctx context.Context, title string) (AniListMeta, bool) {
	key := strings.ToLower(strings.TrimSpace(title))
	if key == "" {
		return AniListMeta{}, false
	}
	a.mu.RLock()
	if cached, ok := a.metaByName[key]; ok {
		a.mu.RUnlock()
		return cached, true
	}
	a.mu.RUnlock()

	const q = `query ($search: String) { Media(search: $search, type: ANIME) { id coverImage { large } averageScore popularity description(asHtml: false) genres episodes } }`
	var res struct {
		Data struct {
			Media *struct {
				ID         int64 `json:"id"`
				CoverImage struct {
					Large string `json:"large"`
				} `json:"coverImage"`
				AverageScore int      `json:"averageScore"`
				Popularity   int      `json:"popularity"`
				Description  string   `json:"description"`
				Genres       []string `json:"genres"`
				Episodes     int      `json:"episodes"`
			} `json:"Media"`
		} `json:"data"`
	}
	if err := a.postGraphQL(ctx, q, map[string]any{"search": title}, &res); err != nil || res.Data.Media == nil {
		return AniListMeta{}, false
	}
	m := res.Data.Media
	meta := AniListMeta{
		ID:          m.ID,
		CoverURL:    NormalizeCoverURL(m.CoverImage.Large),
		Rating:      float64(m.AverageScore) / 10.0,
		RatingCount: m.Popularity,
		Description: strings.TrimSpace(htmlTagRegex.ReplaceAllString(m.Description, "")),
		Genres:      m.Genres,
		Episodes:    m.Episodes,
	}
	a.mu.Lock()
	a.metaByID[m.ID] = meta
	a.metaByName[key] = meta
	a.mu.Unlock()
	return meta, true
}

func (a *AniListProvider) FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error) {
	const q = `query { Page(page: 1, perPage: 28) { media(type: ANIME, status: RELEASING, sort: POPULARITY_DESC) { id title { native romaji english } coverImage { large } averageScore popularity startDate { year month day } } } }`
	var res struct {
		Data struct {
			Page struct {
				Media []struct {
					ID    int64 `json:"id"`
					Title struct {
						Native  string `json:"native"`
						Romaji  string `json:"romaji"`
						English string `json:"english"`
					} `json:"title"`
					CoverImage struct {
						Large string `json:"large"`
					} `json:"coverImage"`
					AverageScore int `json:"averageScore"`
					Popularity   int `json:"popularity"`
					StartDate    struct {
						Year  int `json:"year"`
						Month int `json:"month"`
						Day   int `json:"day"`
					} `json:"startDate"`
				} `json:"media"`
			} `json:"Page"`
		} `json:"data"`
	}
	if err := a.postGraphQL(ctx, q, nil, &res); err != nil {
		return nil, err
	}
	byDay := make(map[int][]domain.AnimeSummary)
	for i, m := range res.Data.Page.Media {
		wd := (i % 7) + 1
		title := firstNonEmpty(m.Title.Native, m.Title.Romaji, m.Title.English)
		byDay[wd] = append(byDay[wd], domain.AnimeSummary{
			BgmID:       m.ID,
			Title:       firstNonEmpty(m.Title.Romaji, title),
			TitleCn:     title,
			CoverURL:    NormalizeCoverURL(m.CoverImage.Large),
			AirWeekday:  wd,
			AirDate:     fmt.Sprintf("%04d-%02d-%02d", m.StartDate.Year, m.StartDate.Month, m.StartDate.Day),
			Rating:      float64(m.AverageScore) / 10.0,
			RatingCount: m.Popularity,
		})
	}
	days := make([]domain.CalendarDay, 0, 7)
	for wd := 1; wd <= 7; wd++ {
		items := byDay[wd]
		if items == nil {
			items = []domain.AnimeSummary{}
		}
		days = append(days, domain.CalendarDay{
			Weekday:   wd,
			WeekdayCn: weekdayNamesCn[wd],
			Items:     items,
		})
	}
	return days, nil
}

func (a *AniListProvider) SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error) {
	const q = `query ($search: String, $perPage: Int) { Page(page: 1, perPage: $perPage) { media(type: ANIME, search: $search, sort: SEARCH_MATCH) { id title { native romaji english } coverImage { large } averageScore popularity startDate { year month day } } } }`
	var res struct {
		Data struct {
			Page struct {
				Media []struct {
					ID    int64 `json:"id"`
					Title struct {
						Native  string `json:"native"`
						Romaji  string `json:"romaji"`
						English string `json:"english"`
					} `json:"title"`
					CoverImage struct {
						Large string `json:"large"`
					} `json:"coverImage"`
					AverageScore int `json:"averageScore"`
					Popularity   int `json:"popularity"`
					StartDate    struct {
						Year  int `json:"year"`
						Month int `json:"month"`
						Day   int `json:"day"`
					} `json:"startDate"`
				} `json:"media"`
			} `json:"Page"`
		} `json:"data"`
	}
	if err := a.postGraphQL(ctx, q, map[string]any{"search": keyword, "perPage": limit}, &res); err != nil {
		return nil, err
	}
	items := make([]domain.AnimeSummary, 0, len(res.Data.Page.Media))
	for _, m := range res.Data.Page.Media {
		title := firstNonEmpty(m.Title.Native, m.Title.English, m.Title.Romaji)
		items = append(items, domain.AnimeSummary{
			BgmID:       m.ID,
			Title:       firstNonEmpty(m.Title.Romaji, title),
			TitleCn:     title,
			CoverURL:    NormalizeCoverURL(m.CoverImage.Large),
			AirDate:     fmt.Sprintf("%04d-%02d-%02d", m.StartDate.Year, m.StartDate.Month, m.StartDate.Day),
			Rating:      float64(m.AverageScore) / 10.0,
			RatingCount: m.Popularity,
		})
	}
	return items, nil
}

func (a *AniListProvider) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	const q = `query ($id: Int) { Media(id: $id, type: ANIME) { id title { native romaji english } description(asHtml: false) genres episodes averageScore popularity coverImage { large } startDate { year month day } externalLinks { site url } } }`
	var res struct {
		Data struct {
			Media *struct {
				ID    int64 `json:"id"`
				Title struct {
					Native  string `json:"native"`
					Romaji  string `json:"romaji"`
					English string `json:"english"`
				} `json:"title"`
				Description  string   `json:"description"`
				Genres       []string `json:"genres"`
				Episodes     int      `json:"episodes"`
				AverageScore int      `json:"averageScore"`
				Popularity   int      `json:"popularity"`
				CoverImage   struct {
					Large string `json:"large"`
				} `json:"coverImage"`
				StartDate struct {
					Year  int `json:"year"`
					Month int `json:"month"`
					Day   int `json:"day"`
				} `json:"startDate"`
				ExternalLinks []struct {
					Site string `json:"site"`
					URL  string `json:"url"`
				} `json:"externalLinks"`
			} `json:"Media"`
		} `json:"data"`
	}
	if err := a.postGraphQL(ctx, q, map[string]any{"id": bgmID}, &res); err != nil {
		return nil, err
	}
	m := res.Data.Media
	if m == nil {
		return nil, domain.ErrNotFound
	}
	title := firstNonEmpty(m.Title.Native, m.Title.English, m.Title.Romaji)
	epCount := m.Episodes
	if epCount <= 0 {
		epCount = 12
	}
	if epCount > 24 {
		epCount = 24
	}
	episodes := make([]domain.EpisodeItem, 0, epCount)
	for i := 1; i <= epCount; i++ {
		episodes = append(episodes, domain.EpisodeItem{
			BgmEpID:  m.ID*1000 + int64(i),
			EpNumber: float64(i),
			Title:    fmt.Sprintf("Episode %d", i),
			TitleCn:  fmt.Sprintf("第 %d 集", i),
		})
	}
	sites := make([]domain.OfficialSiteLink, 0, len(m.ExternalLinks))
	for _, l := range m.ExternalLinks {
		if l.Site != "" && l.URL != "" {
			sites = append(sites, domain.OfficialSiteLink{Site: l.Site, URL: l.URL})
		}
	}
	sort.Slice(sites, func(i, j int) bool { return sites[i].Site < sites[j].Site })

	cleanDesc := strings.TrimSpace(htmlTagRegex.ReplaceAllString(m.Description, ""))
	return &domain.AnimeDetail{
		Anime: domain.AnimeSummary{
			BgmID:       m.ID,
			Title:       firstNonEmpty(m.Title.Romaji, title),
			TitleCn:     title,
			CoverURL:    NormalizeCoverURL(m.CoverImage.Large),
			AirDate:     fmt.Sprintf("%04d-%02d-%02d", m.StartDate.Year, m.StartDate.Month, m.StartDate.Day),
			Rating:      float64(m.AverageScore) / 10.0,
			RatingCount: m.Popularity,
		},
		Aliases:       dedupeStrings([]string{m.Title.Native, m.Title.Romaji, m.Title.English}),
		Summary:       cleanDesc,
		Tags:          m.Genres,
		Episodes:      episodes,
		OfficialSites: sites,
	}, nil
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if trimmed := strings.TrimSpace(v); trimmed != "" {
			return trimmed
		}
	}
	return ""
}

func dedupeStrings(values []string) []string {
	seen := make(map[string]struct{}, len(values))
	out := make([]string, 0, len(values))
	for _, raw := range values {
		t := strings.TrimSpace(raw)
		if t == "" {
			continue
		}
		key := strings.ToLower(t)
		if _, exists := seen[key]; !exists {
			seen[key] = struct{}{}
			out = append(out, t)
		}
	}
	return out
}
