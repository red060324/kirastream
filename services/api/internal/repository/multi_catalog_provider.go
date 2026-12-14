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
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	defaultBilibiliTimelineURL = "https://api.bilibili.com/pgc/web/timeline?types=1&before=6&after=6"
	defaultAniListGraphQLURL   = "https://graphql.anilist.co"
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

func (m *MultiCatalogProvider) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	var lastErr error
	for _, p := range m.providers {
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

// BilibiliCalendarProvider fetches the public official Bilibili seasonal anime broadcast
// schedule (fast and directly reachable from Mainland China datacenters).
type BilibiliCalendarProvider struct {
	timelineURL string
	httpClient  *http.Client
}

func NewBilibiliCalendarProvider(timelineURL string, client *http.Client) *BilibiliCalendarProvider {
	if timelineURL == "" {
		timelineURL = defaultBilibiliTimelineURL
	}
	if client == nil {
		client = &http.Client{Timeout: 6 * time.Second}
	}
	return &BilibiliCalendarProvider{
		timelineURL: timelineURL,
		httpClient:  client,
	}
}

type biliTimelineResp struct {
	Code   int `json:"code"`
	Result []struct {
		Date      string `json:"date"`
		DayOfWeek int    `json:"day_of_week"`
		Episodes  []struct {
			SeasonID int64  `json:"season_id"`
			Title    string `json:"title"`
			Cover    string `json:"cover"`
			PubIndex string `json:"pub_index"`
		} `json:"episodes"`
	} `json:"result"`
}

func (b *BilibiliCalendarProvider) FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, b.timelineURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (compatible; KiraStream/1.1)")

	resp, err := b.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("%w: bilibili timeline failed: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%w: bilibili timeline status %d", domain.ErrUpstreamUnavailable, resp.StatusCode)
	}

	var parsed biliTimelineResp
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&parsed); err != nil {
		return nil, fmt.Errorf("%w: bilibili timeline decode failed: %v", domain.ErrUpstreamUnavailable, err)
	}

	byWeekday := make(map[int][]domain.AnimeSummary)
	seenByDay := make(map[int]map[int64]struct{})
	for _, day := range parsed.Result {
		wd := day.DayOfWeek
		if wd < 1 || wd > 7 {
			continue
		}
		if seenByDay[wd] == nil {
			seenByDay[wd] = make(map[int64]struct{})
		}
		for _, ep := range day.Episodes {
			if ep.SeasonID <= 0 || ep.Title == "" {
				continue
			}
			if _, dup := seenByDay[wd][ep.SeasonID]; dup {
				continue
			}
			seenByDay[wd][ep.SeasonID] = struct{}{}
			byWeekday[wd] = append(byWeekday[wd], domain.AnimeSummary{
				BgmID:      ep.SeasonID,
				Title:      ep.Title,
				TitleCn:    ep.Title,
				CoverURL:   strings.Replace(ep.Cover, "http://", "https://", 1),
				AirWeekday: wd,
				AirDate:    day.Date,
			})
		}
	}

	days := make([]domain.CalendarDay, 0, 7)
	for wd := 1; wd <= 7; wd++ {
		items := byWeekday[wd]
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

func (b *BilibiliCalendarProvider) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	days, err := b.FetchCalendar(ctx)
	if err != nil {
		return nil, err
	}
	for _, day := range days {
		for _, item := range day.Items {
			if item.BgmID == bgmID {
				return &domain.AnimeDetail{
					Anime:   item,
					Summary: fmt.Sprintf("《%s》当季连载新番（元数据来自公开新番放送表，正版观看可点击下方官方入口，或使用本地/WebDAV 私有片库叠加自研弹幕播放）。", item.TitleCn),
					Tags:    []string{"当季新番", day.WeekdayCn},
					Episodes: []domain.EpisodeItem{
						{
							BgmEpID:  bgmID*100 + 1,
							EpNumber: 1,
							Title:    item.Title,
							TitleCn:  "第 1 集",
							AirDate:  item.AirDate,
						},
					},
					OfficialSites: []domain.OfficialSiteLink{
						{
							Site: "哔哩哔哩正版番剧",
							URL:  fmt.Sprintf("https://www.bilibili.com/bangumi/play/ss%d", bgmID),
						},
					},
				}, nil
			}
		}
	}
	return nil, domain.ErrNotFound
}

func (b *BilibiliCalendarProvider) SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error) {
	days, err := b.FetchCalendar(ctx)
	if err != nil {
		return nil, err
	}
	q := strings.ToLower(strings.TrimSpace(keyword))
	out := make([]domain.AnimeSummary, 0)
	seen := make(map[int64]struct{})
	for _, day := range days {
		for _, item := range day.Items {
			if _, dup := seen[item.BgmID]; dup {
				continue
			}
			if strings.Contains(strings.ToLower(item.Title), q) || strings.Contains(strings.ToLower(item.TitleCn), q) {
				seen[item.BgmID] = struct{}{}
				out = append(out, item)
				if len(out) >= limit {
					return out, nil
				}
			}
		}
	}
	if len(out) == 0 {
		return nil, errors.New("no match in seasonal timeline")
	}
	return out, nil
}

// AniListProvider queries the public AniList GraphQL API for global anime search and details.
type AniListProvider struct {
	endpoint   string
	httpClient *http.Client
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
	req.Header.Set("User-Agent", "KiraStream/1.1")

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
			CoverURL:    m.CoverImage.Large,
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
			CoverURL:    m.CoverImage.Large,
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
			CoverURL:    m.CoverImage.Large,
			AirDate:     fmt.Sprintf("%04d-%02d-%02d", m.StartDate.Year, m.StartDate.Month, m.StartDate.Day),
			Rating:      float64(m.AverageScore) / 10.0,
			RatingCount: m.Popularity,
		},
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
