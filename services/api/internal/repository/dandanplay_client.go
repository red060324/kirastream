package repository

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/singleflight"
	"github.com/redis/go-redis/v9"
)

const (
	DefaultDanDanPlayBaseURL = "https://api.dandanplay.net"
	dandanCommentsCacheTTL   = 6 * time.Hour
	dandanBgmMapCacheTTL     = 24 * time.Hour
	dandanSearchCacheTTL     = 30 * time.Minute
	dandanMaxCommentsPerEp   = 3000
)

// DanDanPlayClient integrates with the official DanDanPlay OpenAPI v2 (withRelated=true)
// to aggregate BiliBili, Bahamut (Gamer), and DanDanPlay community danmakus with Redis caching.
type DanDanPlayClient struct {
	LookupDetail func(context.Context, int64) (*domain.AnimeDetail, error)
	baseURL      string
	appID        string
	appSecret    string
	httpClient   *http.Client
	rdb          *redis.Client

	sfComments singleflight.Group[[]domain.DanmakuItem]
	sfBgmMap   singleflight.Group[*domain.ExternalDanmakuAnime]
}

func NewDanDanPlayClient(baseURL, appID, appSecret string, rdb *redis.Client, httpClient *http.Client) *DanDanPlayClient {
	cleanBase := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if cleanBase == "" {
		cleanBase = DefaultDanDanPlayBaseURL
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 8 * time.Second}
	}
	return &DanDanPlayClient{
		baseURL:    cleanBase,
		appID:      strings.TrimSpace(appID),
		appSecret:  strings.TrimSpace(appSecret),
		httpClient: httpClient,
		rdb:        rdb,
	}
}

func (c *DanDanPlayClient) Enabled() bool {
	return c != nil && c.appID != "" && c.appSecret != ""
}

// ComputeDanDanSignature computes the official DanDanPlay OpenAPI v2 request signature:
// Base64(SHA256(AppId + Timestamp + Path + AppSecret))
func ComputeDanDanSignature(appID, timestamp, uriPath, appSecret string) string {
	raw := appID + timestamp + uriPath + appSecret
	sum := sha256.Sum256([]byte(raw))
	return base64.StdEncoding.EncodeToString(sum[:])
}

func (c *DanDanPlayClient) doGet(ctx context.Context, pathWithQuery string, out any) error {
	if !c.Enabled() {
		return fmt.Errorf("dandanplay client not configured")
	}
	fullURL := c.baseURL + pathWithQuery
	parsed, err := url.Parse(fullURL)
	if err != nil {
		return err
	}
	// DanDanPlay signs the API path (e.g., /api/v2/comment/123450001).
	// Strip any reverse-proxy prefix before /api/ if routed through a proxy.
	signPath := parsed.Path
	if idx := strings.Index(signPath, "/api/"); idx > 0 {
		signPath = signPath[idx:]
	}
	ts := strconv.FormatInt(time.Now().Unix(), 10)
	sig := ComputeDanDanSignature(c.appID, ts, signPath, c.appSecret)

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, fullURL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "KiraStream/1.5.5")
	req.Header.Set("X-Auth", "1")
	req.Header.Set("X-AppId", c.appID)
	req.Header.Set("X-Timestamp", ts)
	req.Header.Set("X-Signature", sig)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("dandanplay status %d for %s", resp.StatusCode, signPath)
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

type dandanBangumiDetailResp struct {
	Bangumi *struct {
		AnimeID         int64  `json:"animeId"`
		AnimeTitle      string `json:"animeTitle"`
		TypeDescription string `json:"typeDescription"`
		Episodes        []struct {
			EpisodeID    int64  `json:"episodeId"`
			EpisodeTitle string `json:"episodeTitle"`
		} `json:"episodes"`
	} `json:"bangumi"`
}

func (c *DanDanPlayClient) ResolveAnimeByBgmID(ctx context.Context, bgmID int64) (*domain.ExternalDanmakuAnime, error) {
	if !c.Enabled() || bgmID <= 0 {
		return nil, fmt.Errorf("dandanplay unavailable or invalid bgmId")
	}
	cacheKey := fmt.Sprintf("ks:dandan:bgm:%d", bgmID)
	if c.rdb != nil {
		if raw, err := c.rdb.Get(ctx, cacheKey).Bytes(); err == nil && len(raw) > 0 {
			var cached domain.ExternalDanmakuAnime
			if json.Unmarshal(raw, &cached) == nil && cached.AnimeID > 0 {
				return &cached, nil
			}
		}
	}

	res, err, _ := c.sfBgmMap.Do(cacheKey, func() (*domain.ExternalDanmakuAnime, error) {
		var resp dandanBangumiDetailResp
		if err := c.doGet(ctx, fmt.Sprintf("/api/v2/bangumi/bgmtv/%d", bgmID), &resp); err != nil {
			return nil, err
		}
		if resp.Bangumi == nil || resp.Bangumi.AnimeID <= 0 {
			return nil, fmt.Errorf("dandanplay bgmId %d not mapped", bgmID)
		}
		mapped := &domain.ExternalDanmakuAnime{
			AnimeID:    resp.Bangumi.AnimeID,
			AnimeTitle: resp.Bangumi.AnimeTitle,
			TypeDesc:   resp.Bangumi.TypeDescription,
			Episodes:   make([]domain.ExternalDanmakuEpisode, 0, len(resp.Bangumi.Episodes)),
		}
		for _, ep := range resp.Bangumi.Episodes {
			mapped.Episodes = append(mapped.Episodes, domain.ExternalDanmakuEpisode{
				EpisodeID:    ep.EpisodeID,
				EpisodeTitle: ep.EpisodeTitle,
			})
		}
		if c.rdb != nil {
			if raw, mErr := json.Marshal(mapped); mErr == nil {
				_ = c.rdb.Set(ctx, cacheKey, raw, dandanBgmMapCacheTTL).Err()
			}
		}
		return mapped, nil
	})
	return res, err
}

func (c *DanDanPlayClient) FetchEpisodeCommentsByBgm(ctx context.Context, bgmID int64, episodeNum int, targetEpisodeID int64) ([]domain.DanmakuItem, error) {
	if !c.Enabled() || bgmID <= 0 || episodeNum <= 0 {
		return nil, nil
	}
	anime, err := c.ResolveAnimeByBgmID(ctx, bgmID)
	if err != nil || anime == nil || anime.AnimeID <= 0 {
		return nil, err
	}
	target := domain.EpisodeItem{EpNumber: float64(episodeNum)}
	if targetEpisodeID >= 1_000_000_000_000_000 {
		if c.LookupDetail == nil {
			return nil, nil
		}
		detail, e := c.LookupDetail(ctx, bgmID)
		if e != nil || detail == nil {
			return nil, e
		}
		found := false
		for _, ep := range detail.Episodes {
			if ep.BgmEpID == int64(episodeNum) {
				target = ep
				found = true
				break
			}
		}
		if !found {
			return nil, nil
		}
	}
	dandanEpID := matchExternalEpisode(target, anime.Episodes)
	if dandanEpID <= 0 {
		return nil, nil
	}
	return c.FetchCommentsByDanDanEpisode(ctx, dandanEpID, targetEpisodeID)
}

type dandanCommentsResp struct {
	Count    int `json:"count"`
	Comments []struct {
		CID int64  `json:"cid"`
		P   string `json:"p"`
		M   string `json:"m"`
	} `json:"comments"`
}

func (c *DanDanPlayClient) FetchCommentsByDanDanEpisode(ctx context.Context, dandanEpisodeID int64, targetEpisodeID int64) ([]domain.DanmakuItem, error) {
	if !c.Enabled() || dandanEpisodeID <= 0 {
		return nil, nil
	}
	cacheKey := fmt.Sprintf("ks:dandan:ep:%d", dandanEpisodeID)
	if c.rdb != nil {
		if raw, err := c.rdb.Get(ctx, cacheKey).Bytes(); err == nil && len(raw) > 0 {
			var cached []domain.DanmakuItem
			if json.Unmarshal(raw, &cached) == nil {
				for i := range cached {
					cached[i].EpisodeID = targetEpisodeID
				}
				return cached, nil
			}
		}
	}

	items, err, _ := c.sfComments.Do(cacheKey, func() ([]domain.DanmakuItem, error) {
		var resp dandanCommentsResp
		path := fmt.Sprintf("/api/v2/comment/%d?withRelated=true&chConvert=1", dandanEpisodeID)
		if err := c.doGet(ctx, path, &resp); err != nil {
			return nil, err
		}
		parsed := make([]domain.DanmakuItem, 0, len(resp.Comments))
		for _, cm := range resp.Comments {
			item, ok := parseDanDanComment(cm.CID, cm.P, cm.M, targetEpisodeID)
			if ok {
				parsed = append(parsed, item)
			}
		}
		if len(parsed) > dandanMaxCommentsPerEp {
			parsed = sampleDanmakusEvenly(parsed, dandanMaxCommentsPerEp)
		}
		if c.rdb != nil {
			if raw, mErr := json.Marshal(parsed); mErr == nil {
				_ = c.rdb.Set(ctx, cacheKey, raw, dandanCommentsCacheTTL).Err()
			}
		}
		return parsed, nil
	})
	if err != nil {
		return nil, err
	}
	out := make([]domain.DanmakuItem, len(items))
	copy(out, items)
	for i := range out {
		out[i].EpisodeID = targetEpisodeID
	}
	return out, nil
}

func (c *DanDanPlayClient) SearchAnimes(ctx context.Context, keyword string) ([]domain.ExternalDanmakuAnime, error) {
	q := strings.TrimSpace(keyword)
	if !c.Enabled() || q == "" {
		return []domain.ExternalDanmakuAnime{}, nil
	}
	cacheKey := "ks:dandan:search:" + strings.ToLower(q)
	if c.rdb != nil {
		if raw, err := c.rdb.Get(ctx, cacheKey).Bytes(); err == nil && len(raw) > 0 {
			var cached []domain.ExternalDanmakuAnime
			if json.Unmarshal(raw, &cached) == nil {
				return cached, nil
			}
		}
	}

	var resp struct {
		Animes []struct {
			AnimeID         int64  `json:"animeId"`
			AnimeTitle      string `json:"animeTitle"`
			TypeDescription string `json:"typeDescription"`
			Episodes        []struct {
				EpisodeID    int64  `json:"episodeId"`
				EpisodeTitle string `json:"episodeTitle"`
			} `json:"episodes"`
		} `json:"animes"`
	}
	path := "/api/v2/search/episodes?anime=" + url.QueryEscape(q)
	if err := c.doGet(ctx, path, &resp); err != nil {
		return nil, err
	}
	out := make([]domain.ExternalDanmakuAnime, 0, len(resp.Animes))
	for _, a := range resp.Animes {
		item := domain.ExternalDanmakuAnime{
			AnimeID:    a.AnimeID,
			AnimeTitle: a.AnimeTitle,
			TypeDesc:   a.TypeDescription,
			Episodes:   make([]domain.ExternalDanmakuEpisode, 0, len(a.Episodes)),
		}
		for _, ep := range a.Episodes {
			item.Episodes = append(item.Episodes, domain.ExternalDanmakuEpisode{
				EpisodeID:    ep.EpisodeID,
				EpisodeTitle: ep.EpisodeTitle,
			})
		}
		out = append(out, item)
	}
	if c.rdb != nil {
		if raw, mErr := json.Marshal(out); mErr == nil {
			_ = c.rdb.Set(ctx, cacheKey, raw, dandanSearchCacheTTL).Err()
		}
	}
	return out, nil
}

func (c *DanDanPlayClient) FetchAnimeEpisodes(ctx context.Context, animeID int64) (*domain.ExternalDanmakuAnime, error) {
	if !c.Enabled() || animeID <= 0 {
		return nil, fmt.Errorf("dandanplay unavailable or invalid animeId")
	}
	var resp dandanBangumiDetailResp
	if err := c.doGet(ctx, fmt.Sprintf("/api/v2/bangumi/%d", animeID), &resp); err != nil {
		return nil, err
	}
	if resp.Bangumi == nil {
		return nil, fmt.Errorf("dandanplay anime %d not found", animeID)
	}
	out := &domain.ExternalDanmakuAnime{
		AnimeID:    resp.Bangumi.AnimeID,
		AnimeTitle: resp.Bangumi.AnimeTitle,
		TypeDesc:   resp.Bangumi.TypeDescription,
		Episodes:   make([]domain.ExternalDanmakuEpisode, 0, len(resp.Bangumi.Episodes)),
	}
	for _, ep := range resp.Bangumi.Episodes {
		out.Episodes = append(out.Episodes, domain.ExternalDanmakuEpisode{
			EpisodeID:    ep.EpisodeID,
			EpisodeTitle: ep.EpisodeTitle,
		})
	}
	return out, nil
}

func parseDanDanComment(cid int64, p, content string, episodeID int64) (domain.DanmakuItem, bool) {
	msg := strings.TrimSpace(content)
	if msg == "" {
		return domain.DanmakuItem{}, false
	}
	parts := strings.Split(p, ",")
	if len(parts) < 3 {
		return domain.DanmakuItem{}, false
	}
	sec, err := strconv.ParseFloat(strings.TrimSpace(parts[0]), 64)
	if err != nil || sec < 0 {
		return domain.DanmakuItem{}, false
	}
	timeMs := int(sec * 1000.0)

	rawMode, _ := strconv.Atoi(strings.TrimSpace(parts[1]))
	mode := domain.DanmakuModeScroll
	switch rawMode {
	case 4:
		mode = domain.DanmakuModeBottom
	case 5:
		mode = domain.DanmakuModeTop
	}

	colorInt, err := strconv.ParseInt(strings.TrimSpace(parts[2]), 10, 64)
	color := "#FFFFFF"
	if err == nil && colorInt >= 0 {
		color = fmt.Sprintf("#%06X", colorInt&0xFFFFFF)
	}

	rawSource := ""
	if len(parts) >= 4 {
		rawSource = parts[3]
	}
	source := NormalizeDanmakuSource(rawSource)

	return domain.DanmakuItem{
		ID:         -cid, // Negative ID distinguishes external aggregated danmaku from local PG sequence IDs.
		EpisodeID:  episodeID,
		TimeMs:     timeMs,
		TimeBucket: domain.TimeBucketForMs(timeMs),
		Mode:       mode,
		Color:      color,
		Content:    msg,
		SenderName: sourceDisplayName(source),
		Source:     source,
		CreatedAt:  time.Now().UTC(),
	}, true
}

func NormalizeDanmakuSource(raw string) string {
	lower := strings.ToLower(strings.TrimSpace(raw))
	switch {
	case strings.Contains(lower, "bili"):
		return "bilibili"
	case strings.Contains(lower, "gamer") || strings.Contains(lower, "bahamut"):
		return "gamer"
	case strings.Contains(lower, "kirastream"):
		return "kirastream"
	default:
		return "dandanplay"
	}
}

func sourceDisplayName(source string) string {
	switch source {
	case "bilibili":
		return "BiliBili"
	case "gamer":
		return "巴哈姆特"
	case "kirastream":
		return "KiraStream"
	default:
		return "弹弹play"
	}
}

func sampleDanmakusEvenly(items []domain.DanmakuItem, limit int) []domain.DanmakuItem {
	if len(items) <= limit || limit <= 0 {
		return items
	}
	step := float64(len(items)) / float64(limit)
	out := make([]domain.DanmakuItem, 0, limit)
	for i := 0; i < limit; i++ {
		idx := int(float64(i) * step)
		if idx >= len(items) {
			idx = len(items) - 1
		}
		out = append(out, items[idx])
	}
	return out
}
