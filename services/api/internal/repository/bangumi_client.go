package repository

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"sort"
	"strings"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	DefaultBangumiBaseURL    = "https://api.bgm.tv"
	DefaultBangumiImageProxy = "https://proxy.redverse.top/img"
	DefaultBangumiUserAgent  = "red060324/kirastream/1.4.0 (https://github.com/red060324/kirastream)"
	defaultHTTPTimeout       = 10 * time.Second
)

// BangumiClient fetches public anime metadata from api.bgm.tv with compliant UA headers.
type BangumiClient struct {
	baseURL    string
	userAgent  string
	httpClient *http.Client
}

func NewBangumiClient(baseURL, userAgent string, httpClient *http.Client) *BangumiClient {
	if baseURL == "" {
		baseURL = DefaultBangumiBaseURL
	}
	if userAgent == "" {
		userAgent = DefaultBangumiUserAgent
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: defaultHTTPTimeout}
	}
	return &BangumiClient{
		baseURL:    strings.TrimRight(baseURL, "/"),
		userAgent:  userAgent,
		httpClient: httpClient,
	}
}

type bgmImages struct {
	Large  string `json:"large"`
	Common string `json:"common"`
	Medium string `json:"medium"`
}

type bgmRating struct {
	Score float64 `json:"score"`
	Total int     `json:"total"`
}

type bgmCalendarSubject struct {
	ID         int64      `json:"id"`
	Name       string     `json:"name"`
	NameCn     string     `json:"name_cn"`
	AirDate    string     `json:"air_date"`
	AirWeekday int        `json:"air_weekday"`
	Rating     *bgmRating `json:"rating"`
	Images     *bgmImages `json:"images"`
}

type bgmCalendarDay struct {
	Weekday struct {
		ID int    `json:"id"`
		Cn string `json:"cn"`
	} `json:"weekday"`
	Items []bgmCalendarSubject `json:"items"`
}

type bgmSubjectDetail struct {
	ID      int64      `json:"id"`
	Name    string     `json:"name"`
	NameCn  string     `json:"name_cn"`
	Summary string     `json:"summary"`
	Date    string     `json:"date"`
	Images  *bgmImages `json:"images"`
	Rating  *bgmRating `json:"rating"`
	Tags    []struct {
		Name  string `json:"name"`
		Count int    `json:"count"`
	} `json:"tags"`
	Infobox []struct {
		Key   string          `json:"key"`
		Value json.RawMessage `json:"value"`
	} `json:"infobox"`
}

type bgmEpisodesResponse struct {
	Data []struct {
		ID       int64   `json:"id"`
		Sort     float64 `json:"sort"`
		Ep       float64 `json:"ep"`
		Name     string  `json:"name"`
		NameCn   string  `json:"name_cn"`
		AirDate  string  `json:"airdate"`
		Duration string  `json:"duration"`
	} `json:"data"`
}

type bgmSearchResponse struct {
	Results int                  `json:"results"`
	List    []bgmCalendarSubject `json:"list"`
}

func (c *BangumiClient) FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error) {
	var raw []bgmCalendarDay
	if err := c.getJSON(ctx, "/calendar", &raw); err != nil {
		return nil, err
	}

	days := make([]domain.CalendarDay, 0, len(raw))
	for _, d := range raw {
		items := make([]domain.AnimeSummary, 0, len(d.Items))
		for _, item := range d.Items {
			items = append(items, toAnimeSummary(item, d.Weekday.ID))
		}
		sort.Slice(items, func(i, j int) bool {
			return items[i].Rating > items[j].Rating
		})
		days = append(days, domain.CalendarDay{
			Weekday:   d.Weekday.ID,
			WeekdayCn: d.Weekday.Cn,
			Items:     items,
		})
	}
	sort.Slice(days, func(i, j int) bool {
		return days[i].Weekday < days[j].Weekday
	})
	return days, nil
}

func (c *BangumiClient) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	var subj bgmSubjectDetail
	if err := c.getJSON(ctx, fmt.Sprintf("/v0/subjects/%d", bgmID), &subj); err != nil {
		return nil, err
	}

	var epResp bgmEpisodesResponse
	// Episodes fetch degrades gracefully to an empty list if upstream has no episodes yet.
	_ = c.getJSON(ctx, fmt.Sprintf("/v0/episodes?subject_id=%d&type=0&limit=100", bgmID), &epResp)

	episodes := make([]domain.EpisodeItem, 0, len(epResp.Data))
	for _, ep := range epResp.Data {
		epNum := ep.Ep
		if epNum == 0 {
			epNum = ep.Sort
		}
		episodes = append(episodes, domain.EpisodeItem{
			BgmEpID:  ep.ID,
			EpNumber: epNum,
			Title:    ep.Name,
			TitleCn:  ep.NameCn,
			AirDate:  ep.AirDate,
			Duration: ep.Duration,
		})
	}

	tags := make([]string, 0, min(len(subj.Tags), 8))
	for i, t := range subj.Tags {
		if i >= 8 {
			break
		}
		if t.Name != "" {
			tags = append(tags, t.Name)
		}
	}

	var score float64
	var total int
	if subj.Rating != nil {
		score = subj.Rating.Score
		total = subj.Rating.Total
	}

	aliases := extractInfoboxAliases(subj.Infobox, subj.NameCn, subj.Name)

	return &domain.AnimeDetail{
		Anime: domain.AnimeSummary{
			BgmID:       subj.ID,
			Title:       subj.Name,
			TitleCn:     pickDisplayTitle(subj.NameCn, subj.Name),
			CoverURL:    pickCoverURL(subj.Images),
			AirDate:     subj.Date,
			Rating:      score,
			RatingCount: total,
		},
		Aliases:  aliases,
		Summary:  strings.TrimSpace(subj.Summary),
		Tags:     tags,
		Episodes: episodes,
		OfficialSites: []domain.OfficialSiteLink{
			{Site: "Bangumi", URL: fmt.Sprintf("https://bgm.tv/subject/%d", subj.ID)},
		},
	}, nil
}

func extractInfoboxAliases(infobox []struct {
	Key   string          `json:"key"`
	Value json.RawMessage `json:"value"`
}, titleCn, titleOrig string) []string {
	rawTitles := make([]string, 0, 8)
	if strings.TrimSpace(titleCn) != "" {
		rawTitles = append(rawTitles, strings.TrimSpace(titleCn))
	}
	if strings.TrimSpace(titleOrig) != "" {
		rawTitles = append(rawTitles, strings.TrimSpace(titleOrig))
	}
	for _, item := range infobox {
		if item.Key != "别名" && item.Key != "中文名" {
			continue
		}
		var strVal string
		if err := json.Unmarshal(item.Value, &strVal); err == nil && strings.TrimSpace(strVal) != "" {
			rawTitles = append(rawTitles, strings.TrimSpace(strVal))
			continue
		}
		var arrVal []struct {
			V string `json:"v"`
		}
		if err := json.Unmarshal(item.Value, &arrVal); err == nil {
			for _, entry := range arrVal {
				if v := strings.TrimSpace(entry.V); v != "" {
					rawTitles = append(rawTitles, v)
				}
			}
		}
	}
	return DeriveRuleSearchAliases(rawTitles...)
}

func (c *BangumiClient) SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error) {
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	escaped := url.PathEscape(keyword)
	path := fmt.Sprintf("/search/subject/%s?type=2&responseGroup=large&max_results=%d", escaped, limit)

	var resp bgmSearchResponse
	if err := c.getJSON(ctx, path, &resp); err != nil {
		return nil, err
	}

	items := make([]domain.AnimeSummary, 0, len(resp.List))
	for _, item := range resp.List {
		items = append(items, toAnimeSummary(item, item.AirWeekday))
	}
	return items, nil
}

func (c *BangumiClient) getJSON(ctx context.Context, path string, out any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+path, nil)
	if err != nil {
		return fmt.Errorf("%w: build request: %v", domain.ErrUpstreamUnavailable, err)
	}
	req.Header.Set("User-Agent", c.userAgent)
	req.Header.Set("Accept", "application/json")

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return fmt.Errorf("%w: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer resp.Body.Close()

	switch {
	case resp.StatusCode == http.StatusNotFound:
		return domain.ErrNotFound
	case resp.StatusCode >= 500 || resp.StatusCode == http.StatusTooManyRequests:
		return fmt.Errorf("%w: upstream status %d", domain.ErrUpstreamUnavailable, resp.StatusCode)
	case resp.StatusCode < 200 || resp.StatusCode >= 300:
		return fmt.Errorf("%w: unexpected status %d", domain.ErrUpstreamUnavailable, resp.StatusCode)
	}

	if err := json.NewDecoder(resp.Body).Decode(out); err != nil {
		return fmt.Errorf("%w: decode response: %v", domain.ErrUpstreamUnavailable, err)
	}
	return nil
}

func toAnimeSummary(item bgmCalendarSubject, weekday int) domain.AnimeSummary {
	var score float64
	var total int
	if item.Rating != nil {
		score = item.Rating.Score
		total = item.Rating.Total
	}
	return domain.AnimeSummary{
		BgmID:       item.ID,
		Title:       item.Name,
		TitleCn:     pickDisplayTitle(item.NameCn, item.Name),
		CoverURL:    pickCoverURL(item.Images),
		AirWeekday:  weekday,
		AirDate:     item.AirDate,
		Rating:      score,
		RatingCount: total,
	}
}

func pickDisplayTitle(cn, orig string) string {
	if strings.TrimSpace(cn) != "" {
		return cn
	}
	return orig
}

func pickCoverURL(img *bgmImages) string {
	if img == nil {
		return ""
	}
	raw := img.Large
	if raw == "" {
		raw = img.Common
	}
	if raw == "" {
		raw = img.Medium
	}
	return NormalizeCoverURL(raw)
}

// NormalizeCoverURL upgrades http:// covers to https:// and rewrites lain.bgm.tv
// covers through our dedicated Cloudflare Worker /img accelerator (proxy.redverse.top/img)
// so Mainland China clients load posters instantaneously without broken images.
func NormalizeCoverURL(raw string) string {
	u := strings.TrimSpace(raw)
	if u == "" {
		return ""
	}
	if strings.HasPrefix(u, "//") {
		u = "https:" + u
	} else if strings.HasPrefix(u, "http://") {
		u = "https://" + strings.TrimPrefix(u, "http://")
	}
	if strings.HasPrefix(u, "https://wsrv.nl/?url=") {
		if decoded, err := url.QueryUnescape(strings.TrimPrefix(u, "https://wsrv.nl/?url=")); err == nil && decoded != "" {
			u = decoded
		}
	}
	const bgmImgPrefix = "https://lain.bgm.tv/"
	if strings.HasPrefix(u, bgmImgPrefix) {
		proxyBase := strings.TrimRight(strings.TrimSpace(os.Getenv("KIRASTREAM_IMAGE_PROXY_URL")), "/")
		if proxyBase == "" {
			proxyBase = DefaultBangumiImageProxy
		}
		return proxyBase + "/" + strings.TrimPrefix(u, bgmImgPrefix)
	}
	return u
}
