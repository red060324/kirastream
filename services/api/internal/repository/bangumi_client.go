package repository

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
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
	defaultHTTPTimeout       = 5000 * time.Millisecond
	bangumiDialTimeout       = 2500 * time.Millisecond
	bangumiTLSHandshakeLimit = 2500 * time.Millisecond
	bangumiHeaderTimeout     = 4500 * time.Millisecond
	bangumiIdleConnTimeout   = 15 * time.Second
	bangumiMaxAttempts       = 2
	bangumiRetryBackoff      = 200 * time.Millisecond
	bangumiMaxConcurrent     = 2
)

// NewDefaultBangumiTransport builds an HTTP/1.1 short-lived keep-alive transport tuned for
// cross-border Mainland China -> Cloudflare proxy requests:
//   - Disables HTTP/2 multiplexing so one stalled socket cannot block concurrent requests.
//   - Keeps a small HTTP/1.1 connection pool with IdleConnTimeout (15s) shorter than
//     Cloudflare edge idle closure to avoid ~500ms per-request TCP+TLS handshake overhead.
//   - Enforces bounded dial/TLS/header timeouts and resets idle connections on retry.
func NewDefaultBangumiTransport() *http.Transport {
	return &http.Transport{
		Proxy: http.ProxyFromEnvironment,
		DialContext: (&net.Dialer{
			Timeout:   bangumiDialTimeout,
			KeepAlive: 15 * time.Second,
		}).DialContext,
		ForceAttemptHTTP2:     false,
		TLSNextProto:          make(map[string]func(string, *tls.Conn) http.RoundTripper),
		DisableKeepAlives:     false,
		MaxIdleConns:          16,
		MaxIdleConnsPerHost:   4,
		IdleConnTimeout:       bangumiIdleConnTimeout,
		TLSHandshakeTimeout:   bangumiTLSHandshakeLimit,
		ResponseHeaderTimeout: bangumiHeaderTimeout,
		ExpectContinueTimeout: 1 * time.Second,
	}
}

func parseBangumiBaseURLs(raw string) []string {
	var out []string
	seen := make(map[string]struct{})
	for _, part := range strings.Split(raw, ",") {
		trimmed := strings.TrimRight(strings.TrimSpace(part), "/")
		if trimmed == "" {
			continue
		}
		if _, exists := seen[trimmed]; exists {
			continue
		}
		seen[trimmed] = struct{}{}
		out = append(out, trimmed)
	}
	if len(out) == 0 {
		out = []string{DefaultBangumiBaseURL}
	}
	return out
}

// BangumiClient fetches public anime metadata from api.bgm.tv (or comma-separated proxy mirrors)
// with compliant UA headers, bounded concurrency, and retry/failover across configured upstreams.
type BangumiClient struct {
	baseURLs   []string
	userAgent  string
	httpClient *http.Client
	sem        chan struct{}
}

func NewBangumiClient(baseURL, userAgent string, httpClient *http.Client) *BangumiClient {
	if userAgent == "" {
		userAgent = DefaultBangumiUserAgent
	}
	if httpClient == nil {
		httpClient = &http.Client{
			Timeout:   defaultHTTPTimeout,
			Transport: NewDefaultBangumiTransport(),
		}
	}
	return &BangumiClient{
		baseURLs:   parseBangumiBaseURLs(baseURL),
		userAgent:  userAgent,
		httpClient: httpClient,
		sem:        make(chan struct{}, bangumiMaxConcurrent),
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
	Rank  int     `json:"rank"`
}

type bgmCalendarSubject struct {
	ID         int64      `json:"id"`
	Name       string     `json:"name"`
	NameCn     string     `json:"name_cn"`
	AirDate    string     `json:"air_date"`
	AirWeekday int        `json:"air_weekday"`
	Rank       int        `json:"rank"`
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
	Rank    int        `json:"rank"`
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
	Total int `json:"total"`
	Data  []struct {
		Type     int     `json:"type"`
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

type bgmV0SearchSubject struct {
	ID     int64      `json:"id"`
	Name   string     `json:"name"`
	NameCn string     `json:"name_cn"`
	Date   string     `json:"date"`
	Image  string     `json:"image"`
	Images *bgmImages `json:"images"`
	Rank   int        `json:"rank"`
	Rating *bgmRating `json:"rating"`
	Score  float64    `json:"score"`
}

type bgmRelatedSubject struct {
	ID       int64      `json:"id"`
	Type     int        `json:"type"`
	Name     string     `json:"name"`
	NameCn   string     `json:"name_cn"`
	Relation string     `json:"relation"`
	Images   *bgmImages `json:"images"`
}

type bgmCharacterItem struct {
	ID       int64      `json:"id"`
	Name     string     `json:"name"`
	Relation string     `json:"relation"`
	Images   *bgmImages `json:"images"`
	Actors   []struct {
		ID   int64  `json:"id"`
		Name string `json:"name"`
	} `json:"actors"`
}

const maxAnimeCharacters = 30

func pickPositiveRank(topLevel int, rating *bgmRating) int {
	if topLevel > 0 {
		return topLevel
	}
	if rating != nil && rating.Rank > 0 {
		return rating.Rank
	}
	return 0
}

func (c *BangumiClient) IsDetailPrimaryProvider() bool {
	return true
}

type bgmV0SearchResponse struct {
	Total int                  `json:"total"`
	Data  []bgmV0SearchSubject `json:"data"`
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
			if items[i].RatingCount != items[j].RatingCount {
				return items[i].RatingCount > items[j].RatingCount
			}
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

// FetchPopular queries Bangumi v0 search subjects for trending/top-rated/tag-filtered anime feeds.
func (c *BangumiClient) FetchPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, int, error) {
	if limit <= 0 || limit > 20 {
		limit = 20
	}
	if offset < 0 {
		offset = 0
	}

	bgmSort := "heat"
	rankFilter := []string{">=0", "<=99999"}
	tags := make([]string, 0, 2)
	cleanTag := strings.TrimSpace(tag)
	if cleanTag != "" {
		tags = append(tags, cleanTag)
	} else {
		tags = append(tags, "日本")
	}

	filter := map[string]any{
		"type": []int{2},
		"tag":  tags,
		"nsfw": false,
	}

	switch strings.ToLower(strings.TrimSpace(sortMode)) {
	case "rank":
		bgmSort = "rank"
		rankFilter = []string{">0", "<=99999"}
	case "recent":
		bgmSort = "heat"
		cutoff := time.Now().AddDate(-1, 0, 0).Format("2006-01-02")
		filter["air_date"] = []string{">=" + cutoff}
	default:
		bgmSort = "heat"
	}
	filter["rank"] = rankFilter

	payload := map[string]any{
		"keyword": "",
		"sort":    bgmSort,
		"filter":  filter,
	}
	var resp bgmV0SearchResponse
	path := fmt.Sprintf("/v0/search/subjects?limit=%d&offset=%d", limit, offset)
	if err := c.postJSON(ctx, path, payload, &resp); err != nil {
		return nil, 0, err
	}

	items := make([]domain.AnimeSummary, 0, len(resp.Data))
	for _, s := range resp.Data {
		items = append(items, toV0AnimeSummary(s))
	}
	return items, resp.Total, nil
}

// FetchSeasonCalendar queries Bangumi v0 search subjects for a specific historical year & season (1=Winter..4=Autumn).
func (c *BangumiClient) FetchSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, error) {
	startDate, endDate, err := seasonDateRange(year, season)
	if err != nil {
		return nil, err
	}

	payload := map[string]any{
		"keyword": "",
		"sort":    "heat",
		"filter": map[string]any{
			"type":     []int{2},
			"tag":      []string{"日本"},
			"air_date": []string{">=" + startDate, "<" + endDate},
			"nsfw":     false,
		},
	}

	var resp bgmV0SearchResponse
	if err := c.postJSON(ctx, "/v0/search/subjects?limit=80&offset=0", payload, &resp); err != nil {
		return nil, err
	}

	byDay := make(map[int][]domain.AnimeSummary, 7)
	for _, s := range resp.Data {
		summary := toV0AnimeSummary(s)
		wd := summary.AirWeekday
		if wd < 1 || wd > 7 {
			wd = 1
		}
		byDay[wd] = append(byDay[wd], summary)
	}

	days := make([]domain.CalendarDay, 0, 7)
	for wd := 1; wd <= 7; wd++ {
		items := byDay[wd]
		if items == nil {
			items = []domain.AnimeSummary{}
		}
		sort.Slice(items, func(i, j int) bool {
			if items[i].RatingCount != items[j].RatingCount {
				return items[i].RatingCount > items[j].RatingCount
			}
			return items[i].Rating > items[j].Rating
		})
		days = append(days, domain.CalendarDay{
			Weekday:   wd,
			WeekdayCn: weekdayNamesCn[wd],
			Items:     items,
		})
	}
	return days, nil
}

func seasonDateRange(year, season int) (string, string, error) {
	if year < 1990 || year > 2100 {
		return "", "", fmt.Errorf("%w: year out of range", domain.ErrInvalidParam)
	}
	switch season {
	case 1:
		return fmt.Sprintf("%04d-01-01", year), fmt.Sprintf("%04d-04-01", year), nil
	case 2:
		return fmt.Sprintf("%04d-04-01", year), fmt.Sprintf("%04d-07-01", year), nil
	case 3:
		return fmt.Sprintf("%04d-07-01", year), fmt.Sprintf("%04d-10-01", year), nil
	case 4:
		return fmt.Sprintf("%04d-10-01", year), fmt.Sprintf("%04d-01-01", year+1), nil
	default:
		return "", "", fmt.Errorf("%w: season must be 1..4", domain.ErrInvalidParam)
	}
}

func toV0AnimeSummary(s bgmV0SearchSubject) domain.AnimeSummary {
	var score float64
	var total int
	if s.Rating != nil {
		score = s.Rating.Score
		total = s.Rating.Total
	}
	if score == 0 && s.Score > 0 {
		score = s.Score
	}
	cover := pickCoverURL(s.Images)
	if cover == "" && strings.TrimSpace(s.Image) != "" {
		cover = NormalizeCoverURL(s.Image)
	}
	wd := 1
	if t, err := time.Parse("2006-01-02", strings.TrimSpace(s.Date)); err == nil {
		wd = goWeekdayToISO(t.Weekday())
	}
	return domain.AnimeSummary{
		BgmID:       s.ID,
		Title:       s.Name,
		TitleCn:     pickDisplayTitle(s.NameCn, s.Name),
		CoverURL:    cover,
		AirWeekday:  wd,
		AirDate:     strings.TrimSpace(s.Date),
		Rating:      score,
		RatingCount: total,
		Rank:        pickPositiveRank(s.Rank, s.Rating),
	}
}

func (c *BangumiClient) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	// Fetch subject detail and the first page of episodes concurrently to halve upstream latency
	// (most anime have <= 100 episodes and finish in a single round-trip).
	pageCtx, cancelPage := context.WithTimeout(ctx, 5*time.Second)
	defer cancelPage()

	type firstEpResult struct {
		page bgmEpisodesResponse
		err  error
	}
	epCh := make(chan firstEpResult, 1)
	go func() {
		var p bgmEpisodesResponse
		err := c.getJSON(pageCtx, fmt.Sprintf("/v0/episodes?subject_id=%d&limit=100&offset=0", bgmID), &p)
		epCh <- firstEpResult{page: p, err: err}
	}()

	var subj bgmSubjectDetail
	if err := c.getJSON(ctx, fmt.Sprintf("/v0/subjects/%d", bgmID), &subj); err != nil {
		cancelPage()
		return nil, err
	}

	// A partial episode catalog is usable when the upstream stops paging.
	episodes := make([]domain.EpisodeItem, 0)
	seen := make(map[int64]bool)
	appendPage := func(page bgmEpisodesResponse) int {
		added := 0
		for _, ep := range page.Data {
			if ep.ID <= 0 || seen[ep.ID] {
				continue
			}
			seen[ep.ID] = true
			number := ep.Ep
			if number == 0 {
				number = ep.Sort
			}
			episodes = append(episodes, domain.EpisodeItem{
				BgmEpID: ep.ID, EpNumber: number, SortNumber: ep.Sort, EpisodeType: ep.Type,
				Title: ep.Name, TitleCn: ep.NameCn, AirDate: ep.AirDate, Duration: ep.Duration,
			})
			added++
		}
		return added
	}

	firstRes := <-epCh
	if firstRes.err == nil {
		appendPage(firstRes.page)
		offset := len(firstRes.page.Data)
		if offset > 0 && (firstRes.page.Total == 0 && len(firstRes.page.Data) >= 100 || offset < firstRes.page.Total) {
			for offset < 10000 {
				var page bgmEpisodesResponse
				if err := c.getJSON(pageCtx, fmt.Sprintf("/v0/episodes?subject_id=%d&limit=100&offset=%d", bgmID, offset), &page); err != nil {
					break
				}
				added := appendPage(page)
				offset += len(page.Data)
				if added == 0 || (page.Total > 0 && offset >= page.Total) || (page.Total == 0 && len(page.Data) < 100) {
					break
				}
			}
		}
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
			Rank:        pickPositiveRank(subj.Rank, subj.Rating),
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

func isRetryableBangumiStatus(code int) bool {
	switch code {
	case http.StatusBadGateway, http.StatusServiceUnavailable, http.StatusGatewayTimeout,
		520, 522, 524:
		return true
	default:
		return false
	}
}

func (c *BangumiClient) getJSON(ctx context.Context, path string, out any) error {
	return c.doJSON(ctx, http.MethodGet, path, nil, out)
}

func (c *BangumiClient) postJSON(ctx context.Context, path string, body any, out any) error {
	rawBody, err := json.Marshal(body)
	if err != nil {
		return fmt.Errorf("%w: encode request: %v", domain.ErrUpstreamUnavailable, err)
	}
	return c.doJSON(ctx, http.MethodPost, path, rawBody, out)
}

func (c *BangumiClient) doJSON(ctx context.Context, method, path string, rawBody []byte, out any) error {
	attempts := bangumiMaxAttempts
	if len(c.baseURLs) > attempts {
		attempts = len(c.baseURLs)
	}
	var lastErr error
	for attempt := 1; attempt <= attempts; attempt++ {
		targetBase := c.baseURLs[(attempt-1)%len(c.baseURLs)]
		var bodyReader io.Reader
		if rawBody != nil {
			bodyReader = bytes.NewReader(rawBody)
		}
		req, err := http.NewRequestWithContext(ctx, method, targetBase+path, bodyReader)
		if err != nil {
			return fmt.Errorf("%w: build request: %v", domain.ErrUpstreamUnavailable, err)
		}
		req.Header.Set("User-Agent", c.userAgent)
		req.Header.Set("Accept", "application/json")
		if rawBody != nil {
			req.Header.Set("Content-Type", "application/json")
		}

		resp, err := c.doThrottled(ctx, req)
		if err != nil {
			lastErr = fmt.Errorf("%w: %v", domain.ErrUpstreamUnavailable, err)
			if ctx.Err() != nil || attempt == attempts {
				return lastErr
			}
			c.closeIdleConnections()
			if err := sleepWithContext(ctx, bangumiRetryBackoff); err != nil {
				return lastErr
			}
			continue
		}

		status := resp.StatusCode
		if status >= 200 && status < 300 {
			decodeErr := json.NewDecoder(resp.Body).Decode(out)
			resp.Body.Close()
			if decodeErr != nil {
				return fmt.Errorf("%w: decode response: %v", domain.ErrUpstreamUnavailable, decodeErr)
			}
			return nil
		}

		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
		resp.Body.Close()

		if status == http.StatusNotFound {
			return domain.ErrNotFound
		}
		if status >= 500 || status == http.StatusTooManyRequests {
			lastErr = fmt.Errorf("%w: upstream status %d", domain.ErrUpstreamUnavailable, status)
		} else {
			return fmt.Errorf("%w: unexpected status %d", domain.ErrUpstreamUnavailable, status)
		}

		if !isRetryableBangumiStatus(status) || ctx.Err() != nil || attempt == attempts {
			return lastErr
		}
		c.closeIdleConnections()
		if err := sleepWithContext(ctx, bangumiRetryBackoff); err != nil {
			return lastErr
		}
	}
	return lastErr
}

func (c *BangumiClient) doThrottled(ctx context.Context, req *http.Request) (*http.Response, error) {
	if c.sem == nil {
		return c.httpClient.Do(req)
	}
	select {
	case c.sem <- struct{}{}:
		defer func() { <-c.sem }()
		return c.httpClient.Do(req)
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (c *BangumiClient) closeIdleConnections() {
	if c.httpClient == nil {
		return
	}
	if closer, ok := c.httpClient.Transport.(interface{ CloseIdleConnections() }); ok {
		closer.CloseIdleConnections()
	}
}

func sleepWithContext(ctx context.Context, d time.Duration) error {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func (c *BangumiClient) SearchAnimesByTag(ctx context.Context, keyword, tag string, limit int) ([]domain.AnimeSummary, error) {
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	cleanKeyword := strings.TrimSpace(keyword)
	cleanTag := strings.TrimSpace(tag)
	sortMode := "heat"
	if cleanKeyword != "" {
		sortMode = "match"
	}
	filter := map[string]any{
		"type": []int{2},
		"nsfw": false,
	}
	if cleanTag != "" {
		filter["tag"] = []string{cleanTag}
	}
	payload := map[string]any{
		"keyword": cleanKeyword,
		"sort":    sortMode,
		"filter":  filter,
	}
	var resp bgmV0SearchResponse
	path := fmt.Sprintf("/v0/search/subjects?limit=%d&offset=0", limit)
	if err := c.postJSON(ctx, path, payload, &resp); err != nil {
		return nil, err
	}
	items := make([]domain.AnimeSummary, 0, len(resp.Data))
	for _, s := range resp.Data {
		items = append(items, toV0AnimeSummary(s))
	}
	return items, nil
}

func (c *BangumiClient) FetchRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error) {
	var raw []bgmRelatedSubject
	if err := c.getJSON(ctx, fmt.Sprintf("/v0/subjects/%d/subjects", bgmID), &raw); err != nil {
		return nil, err
	}
	items := make([]domain.RelatedSubject, 0, len(raw))
	for _, entry := range raw {
		var kind string
		switch entry.Type {
		case 2:
			kind = "anime"
		case 3:
			kind = "music"
		default:
			continue
		}
		items = append(items, domain.RelatedSubject{
			BgmID:    entry.ID,
			Kind:     kind,
			Relation: strings.TrimSpace(entry.Relation),
			Title:    entry.Name,
			TitleCn:  pickDisplayTitle(entry.NameCn, entry.Name),
			CoverURL: pickCoverURL(entry.Images),
		})
	}
	return items, nil
}

func (c *BangumiClient) FetchCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error) {
	var raw []bgmCharacterItem
	if err := c.getJSON(ctx, fmt.Sprintf("/v0/subjects/%d/characters", bgmID), &raw); err != nil {
		return nil, err
	}
	sort.SliceStable(raw, func(i, j int) bool {
		return characterRelationPriority(raw[i].Relation) < characterRelationPriority(raw[j].Relation)
	})
	limit := len(raw)
	if limit > maxAnimeCharacters {
		limit = maxAnimeCharacters
	}
	items := make([]domain.AnimeCharacter, 0, limit)
	for _, entry := range raw[:limit] {
		cvName := ""
		if len(entry.Actors) > 0 {
			cvName = strings.TrimSpace(entry.Actors[0].Name)
		}
		items = append(items, domain.AnimeCharacter{
			ID:        entry.ID,
			Name:      strings.TrimSpace(entry.Name),
			Relation:  strings.TrimSpace(entry.Relation),
			AvatarURL: pickCoverURL(entry.Images),
			CvName:    cvName,
		})
	}
	return items, nil
}

func characterRelationPriority(rel string) int {
	switch strings.TrimSpace(rel) {
	case "主角":
		return 0
	case "配角":
		return 1
	default:
		return 2
	}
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
		Rank:        pickPositiveRank(item.Rank, item.Rating),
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
