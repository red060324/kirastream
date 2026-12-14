package repository

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	DefaultBangumiDataRegistryURL = "https://registry.npmmirror.com/bangumi-data/latest"
	bangumiDatasetRefreshInterval = 12 * time.Hour
)

var (
	cstZone                 = time.FixedZone("CST", 8*3600)
	seasonSuffixRegex       = regexp.MustCompile(`(?i)\s*(第[一二三四五六七八九十0-9]+[季期部章篇]|Season\s*\d+|Part\s*\d+|Cour\s*\d+|S\d+|II+|2nd\s*Season|3rd\s*Season).*$`)
	regionParenRegex        = regexp.MustCompile(`(?i)（[^）]*(?:仅限|港澳|台湾|中配|日配|粤配|版|字幕)[^）]*）|\([^)]*(?:仅限|Dub|Sub)[^)]*\)`)
	decorativeBracketsRegex = regexp.MustCompile(`[【】「」『』《》]`)
)

type bangumiDataArchive struct {
	Items []bangumiDataRawItem `json:"items"`
}

type bangumiDataRawItem struct {
	Title          string              `json:"title"`
	TitleTranslate map[string][]string `json:"titleTranslate"`
	Type           string              `json:"type"`
	Lang           string              `json:"lang"`
	OfficialSite   string              `json:"officialSite"`
	Begin          string              `json:"begin"`
	Broadcast      string              `json:"broadcast"`
	End            string              `json:"end"`
	Sites          []struct {
		Site      string `json:"site"`
		ID        string `json:"id"`
		Begin     string `json:"begin"`
		Broadcast string `json:"broadcast"`
	} `json:"sites"`
}

type bangumiDatasetEntry struct {
	BgmID        int64
	AniListID    int64
	Title        string
	TitleCn      string
	Aliases      []string
	SearchTokens []string
	Type         string
	OfficialSite string
	BeginTime    time.Time
	EndTime      time.Time
	AirDate      string
	AirWeekday   int
}

// BangumiDatasetProvider serves authentic Bangumi subject IDs, Simplified Chinese titles,
// aliases, and seasonal broadcast schedules from open-source bangumi-data (via npmmirror),
// enriched with cover images, ratings, summaries, and episode counts via AniList.
type BangumiDatasetProvider struct {
	registryURL string
	httpClient  *http.Client
	enricher    *AniListProvider

	mu         sync.RWMutex
	entries    []bangumiDatasetEntry
	byBgmID    map[int64]bangumiDatasetEntry
	loadedAt   time.Time
	refreshMu  sync.Mutex
}

func NewBangumiDatasetProvider(
	registryURL string,
	httpClient *http.Client,
	enricher *AniListProvider,
) *BangumiDatasetProvider {
	if strings.TrimSpace(registryURL) == "" {
		registryURL = DefaultBangumiDataRegistryURL
	}
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 20 * time.Second}
	}
	return &BangumiDatasetProvider{
		registryURL: registryURL,
		httpClient:  httpClient,
		enricher:    enricher,
		byBgmID:     make(map[int64]bangumiDatasetEntry),
	}
}

// DeriveRuleSearchAliases produces clean, high-hit-rate search keywords for third-party
// rule sites (stripping season suffixes, region brackets, and punctuation noise).
func DeriveRuleSearchAliases(titles ...string) []string {
	candidates := make([]string, 0, len(titles)*2)
	for _, raw := range titles {
		t := strings.TrimSpace(raw)
		if t == "" {
			continue
		}
		candidates = append(candidates, t)

		noBrackets := strings.Join(strings.Fields(decorativeBracketsRegex.ReplaceAllString(regionParenRegex.ReplaceAllString(t, " "), " ")), " ")
		if noBrackets != "" && noBrackets != t {
			candidates = append(candidates, noBrackets)
		}

		base := strings.TrimSpace(seasonSuffixRegex.ReplaceAllString(noBrackets, ""))
		if len([]rune(base)) >= 2 && base != t {
			candidates = append(candidates, base)
		}

		// First space-separated segment if long enough (e.g. "葬送的芙莉莲 第二季" -> "葬送的芙莉莲")
		if idx := strings.IndexAny(noBrackets, " 　:：-－～~"); idx > 0 {
			prefix := strings.TrimSpace(noBrackets[:idx])
			if len([]rune(prefix)) >= 2 {
				candidates = append(candidates, prefix)
			}
		}
	}
	return dedupeStrings(candidates)
}

func (p *BangumiDatasetProvider) ensureLoaded(ctx context.Context) error {
	p.mu.RLock()
	fresh := len(p.entries) > 0 && time.Since(p.loadedAt) < bangumiDatasetRefreshInterval
	hasAny := len(p.entries) > 0
	p.mu.RUnlock()
	if fresh {
		return nil
	}

	p.refreshMu.Lock()
	defer p.refreshMu.Unlock()

	p.mu.RLock()
	if len(p.entries) > 0 && time.Since(p.loadedAt) < bangumiDatasetRefreshInterval {
		p.mu.RUnlock()
		return nil
	}
	p.mu.RUnlock()

	rawJSON, err := p.downloadDataJSON(ctx)
	if err != nil {
		if hasAny {
			return nil
		}
		return err
	}
	if err := p.loadFromJSON(rawJSON); err != nil {
		if hasAny {
			return nil
		}
		return err
	}
	return nil
}

func (p *BangumiDatasetProvider) downloadDataJSON(ctx context.Context) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, p.registryURL, nil)
	if err != nil {
		return nil, fmt.Errorf("%w: build dataset request: %v", domain.ErrUpstreamUnavailable, err)
	}
	req.Header.Set("User-Agent", "KiraStream/1.3")
	resp, err := p.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("%w: fetch bangumi-data meta: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%w: bangumi-data meta status %d", domain.ErrUpstreamUnavailable, resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if err != nil {
		return nil, fmt.Errorf("%w: read bangumi-data meta: %v", domain.ErrUpstreamUnavailable, err)
	}

	// Support direct data.json payloads (for tests or direct JSON mirrors)
	var probe struct {
		Items []json.RawMessage `json:"items"`
		Dist  struct {
			Tarball string `json:"tarball"`
		} `json:"dist"`
	}
	if err := json.Unmarshal(body, &probe); err != nil {
		return nil, fmt.Errorf("%w: invalid bangumi-data payload: %v", domain.ErrUpstreamUnavailable, err)
	}
	if len(probe.Items) > 0 {
		return body, nil
	}
	if probe.Dist.Tarball == "" {
		return nil, fmt.Errorf("%w: missing tarball URL in npmmirror metadata", domain.ErrUpstreamUnavailable)
	}

	tarReq, err := http.NewRequestWithContext(ctx, http.MethodGet, probe.Dist.Tarball, nil)
	if err != nil {
		return nil, err
	}
	tarReq.Header.Set("User-Agent", "KiraStream/1.3")
	tarResp, err := p.httpClient.Do(tarReq)
	if err != nil {
		return nil, fmt.Errorf("%w: download bangumi-data tarball: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer tarResp.Body.Close()

	if tarResp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%w: bangumi-data tarball status %d", domain.ErrUpstreamUnavailable, tarResp.StatusCode)
	}
	gz, err := gzip.NewReader(io.LimitReader(tarResp.Body, 32<<20))
	if err != nil {
		return nil, fmt.Errorf("%w: gunzip bangumi-data: %v", domain.ErrUpstreamUnavailable, err)
	}
	defer gz.Close()

	tr := tar.NewReader(gz)
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, fmt.Errorf("%w: untar bangumi-data: %v", domain.ErrUpstreamUnavailable, err)
		}
		if strings.HasSuffix(hdr.Name, "dist/data.json") || hdr.Name == "data.json" {
			return io.ReadAll(io.LimitReader(tr, 48<<20))
		}
	}
	return nil, fmt.Errorf("%w: dist/data.json not found in bangumi-data tarball", domain.ErrUpstreamUnavailable)
}

func (p *BangumiDatasetProvider) loadFromJSON(raw []byte) error {
	var archive bangumiDataArchive
	if err := json.Unmarshal(raw, &archive); err != nil {
		return fmt.Errorf("%w: decode bangumi-data: %v", domain.ErrUpstreamUnavailable, err)
	}

	entries := make([]bangumiDatasetEntry, 0, len(archive.Items))
	byID := make(map[int64]bangumiDatasetEntry, len(archive.Items))

	for _, item := range archive.Items {
		var bgmID int64
		var aniID int64
		var siteBroadcast string
		for _, s := range item.Sites {
			switch s.Site {
			case "bangumi":
				if id, err := strconv.ParseInt(strings.TrimSpace(s.ID), 10, 64); err == nil && id > 0 {
					bgmID = id
				}
			case "aniList":
				if id, err := strconv.ParseInt(strings.TrimSpace(s.ID), 10, 64); err == nil && id > 0 {
					aniID = id
				}
			}
			if siteBroadcast == "" && s.Broadcast != "" {
				siteBroadcast = s.Broadcast
			}
		}
		if bgmID <= 0 || strings.TrimSpace(item.Title) == "" {
			continue
		}

		zhHans := item.TitleTranslate["zh-Hans"]
		zhHant := item.TitleTranslate["zh-Hant"]
		enList := item.TitleTranslate["en"]

		titleCn := strings.TrimSpace(item.Title)
		if len(zhHans) > 0 && strings.TrimSpace(zhHans[0]) != "" {
			titleCn = strings.TrimSpace(zhHans[0])
		} else if len(zhHant) > 0 && strings.TrimSpace(zhHant[0]) != "" {
			titleCn = strings.TrimSpace(zhHant[0])
		}

		rawTitles := make([]string, 0, 2+len(zhHans)+len(zhHant)+len(enList))
		rawTitles = append(rawTitles, titleCn)
		rawTitles = append(rawTitles, zhHans...)
		rawTitles = append(rawTitles, zhHant...)
		rawTitles = append(rawTitles, item.Title)
		rawTitles = append(rawTitles, enList...)
		aliases := DeriveRuleSearchAliases(rawTitles...)

		tokens := make([]string, 0, len(aliases))
		for _, a := range aliases {
			tokens = append(tokens, strings.ToLower(a))
		}

		beginTime, _ := time.Parse(time.RFC3339, strings.TrimSpace(item.Begin))
		endTime, _ := time.Parse(time.RFC3339, strings.TrimSpace(item.End))

		airDate := ""
		if !beginTime.IsZero() {
			airDate = beginTime.In(cstZone).Format("2006-01-02")
		}
		bcast := item.Broadcast
		if bcast == "" {
			bcast = siteBroadcast
		}
		wd := parseBroadcastWeekdayCST(bcast, beginTime)

		entry := bangumiDatasetEntry{
			BgmID:        bgmID,
			AniListID:    aniID,
			Title:        strings.TrimSpace(item.Title),
			TitleCn:      titleCn,
			Aliases:      aliases,
			SearchTokens: tokens,
			Type:         strings.ToLower(strings.TrimSpace(item.Type)),
			OfficialSite: strings.TrimSpace(item.OfficialSite),
			BeginTime:    beginTime,
			EndTime:      endTime,
			AirDate:      airDate,
			AirWeekday:   wd,
		}
		if _, dup := byID[bgmID]; !dup {
			entries = append(entries, entry)
			byID[bgmID] = entry
		}
	}

	if len(entries) == 0 {
		return fmt.Errorf("%w: parsed 0 bangumi-data entries", domain.ErrUpstreamUnavailable)
	}

	p.mu.Lock()
	p.entries = entries
	p.byBgmID = byID
	p.loadedAt = time.Now()
	p.mu.Unlock()
	return nil
}

func parseBroadcastWeekdayCST(broadcast string, beginTime time.Time) int {
	// Format: R/2026-11-05T12:00:00.000Z/P7D
	if strings.HasPrefix(broadcast, "R/") {
		parts := strings.Split(broadcast, "/")
		if len(parts) >= 2 {
			if ts, err := time.Parse(time.RFC3339, parts[1]); err == nil {
				return goWeekdayToISO(ts.In(cstZone).Weekday())
			}
		}
	}
	if !beginTime.IsZero() {
		return goWeekdayToISO(beginTime.In(cstZone).Weekday())
	}
	return 1
}

func goWeekdayToISO(wd time.Weekday) int {
	if wd == time.Sunday {
		return 7
	}
	return int(wd)
}

func (p *BangumiDatasetProvider) FetchCalendar(ctx context.Context) ([]domain.CalendarDay, error) {
	if err := p.ensureLoaded(ctx); err != nil {
		return nil, err
	}

	p.mu.RLock()
	snapshot := make([]bangumiDatasetEntry, len(p.entries))
	copy(snapshot, p.entries)
	p.mu.RUnlock()

	// Determine active reference date: use latest entry BeginTime if dataset is ahead/behind wall clock,
	// bounded around time.Now() so seasonal shows are always populated accurately.
	refNow := time.Now().In(cstZone)
	var maxBegin time.Time
	for _, e := range snapshot {
		if e.BeginTime.After(maxBegin) && e.BeginTime.Before(refNow.Add(30*24*time.Hour)) {
			maxBegin = e.BeginTime
		}
	}
	if !maxBegin.IsZero() && refNow.Sub(maxBegin) > 120*24*time.Hour {
		refNow = maxBegin
	}

	cutoffStart := refNow.Add(-200 * 24 * time.Hour)
	cutoffFuture := refNow.Add(10 * 24 * time.Hour)
	cutoffEnded := refNow.Add(-7 * 24 * time.Hour)

	active := make([]bangumiDatasetEntry, 0, 96)
	for _, e := range snapshot {
		if e.Type != "tv" && e.Type != "web" && e.Type != "" {
			continue
		}
		if e.BeginTime.IsZero() || e.BeginTime.Before(cutoffStart) || e.BeginTime.After(cutoffFuture) {
			continue
		}
		if !e.EndTime.IsZero() && e.EndTime.Before(cutoffEnded) {
			continue
		}
		active = append(active, e)
	}

	// Sort newest first and cap to 100 seasonal entries for fast batch enrichment
	sort.Slice(active, func(i, j int) bool {
		return active[i].BeginTime.After(active[j].BeginTime)
	})
	if len(active) > 100 {
		active = active[:100]
	}

	metaMap := p.batchEnrich(ctx, active)

	byDay := make(map[int][]domain.AnimeSummary, 7)
	for _, e := range active {
		wd := e.AirWeekday
		if wd < 1 || wd > 7 {
			wd = 1
		}
		summary := toEnrichedSummary(e, metaMap[e.AniListID])
		byDay[wd] = append(byDay[wd], summary)
	}

	days := make([]domain.CalendarDay, 0, 7)
	for wd := 1; wd <= 7; wd++ {
		items := byDay[wd]
		if items == nil {
			items = []domain.AnimeSummary{}
		}
		sort.Slice(items, func(i, j int) bool {
			if items[i].Rating != items[j].Rating {
				return items[i].Rating > items[j].Rating
			}
			return items[i].AirDate > items[j].AirDate
		})
		days = append(days, domain.CalendarDay{
			Weekday:   wd,
			WeekdayCn: weekdayNamesCn[wd],
			Items:     items,
		})
	}
	return days, nil
}

func (p *BangumiDatasetProvider) SearchAnimes(ctx context.Context, keyword string, limit int) ([]domain.AnimeSummary, error) {
	if err := p.ensureLoaded(ctx); err != nil {
		return nil, err
	}
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	q := strings.ToLower(strings.TrimSpace(keyword))
	if q == "" {
		return []domain.AnimeSummary{}, nil
	}

	p.mu.RLock()
	snapshot := p.entries
	type scoredHit struct {
		entry bangumiDatasetEntry
		score int
	}
	hits := make([]scoredHit, 0, 32)
	for _, e := range snapshot {
		best := 0
		for _, tok := range e.SearchTokens {
			switch {
			case tok == q:
				if best < 100 {
					best = 100
				}
			case strings.HasPrefix(tok, q):
				if best < 80 {
					best = 80
				}
			case strings.Contains(tok, q):
				if best < 60 {
					best = 60
				}
			}
			if best == 100 {
				break
			}
		}
		if best > 0 {
			hits = append(hits, scoredHit{entry: e, score: best})
		}
	}
	p.mu.RUnlock()

	if len(hits) == 0 {
		return nil, fmt.Errorf("%w: no match in bangumi dataset", domain.ErrNotFound)
	}

	sort.Slice(hits, func(i, j int) bool {
		if hits[i].score != hits[j].score {
			return hits[i].score > hits[j].score
		}
		return hits[i].entry.BeginTime.After(hits[j].entry.BeginTime)
	})
	if len(hits) > limit {
		hits = hits[:limit]
	}

	selected := make([]bangumiDatasetEntry, 0, len(hits))
	for _, h := range hits {
		selected = append(selected, h.entry)
	}
	metaMap := p.batchEnrich(ctx, selected)

	out := make([]domain.AnimeSummary, 0, len(selected))
	for _, e := range selected {
		out = append(out, toEnrichedSummary(e, metaMap[e.AniListID]))
	}
	return out, nil
}

func (p *BangumiDatasetProvider) FetchAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	if err := p.ensureLoaded(ctx); err != nil {
		return nil, err
	}

	p.mu.RLock()
	entry, ok := p.byBgmID[bgmID]
	p.mu.RUnlock()
	if !ok {
		return nil, domain.ErrNotFound
	}

	var meta AniListMeta
	if p.enricher != nil {
		enrichCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
		if entry.AniListID > 0 {
			m := p.enricher.FetchBatchByIDs(enrichCtx, []int64{entry.AniListID})
			meta = m[entry.AniListID]
		}
		if meta.ID == 0 {
			if lookedUp, found := p.enricher.LookupByTitle(enrichCtx, entry.Title); found {
				meta = lookedUp
			}
		}
		cancel()
	}

	epCount := meta.Episodes
	if epCount <= 0 {
		epCount = 12
	}
	if epCount > 48 {
		epCount = 48
	}
	episodes := make([]domain.EpisodeItem, 0, epCount)
	for i := 1; i <= epCount; i++ {
		episodes = append(episodes, domain.EpisodeItem{
			BgmEpID:  entry.BgmID*100 + int64(i),
			EpNumber: float64(i),
			Title:    fmt.Sprintf("Episode %d", i),
			TitleCn:  fmt.Sprintf("第 %d 话", i),
			AirDate:  entry.AirDate,
		})
	}

	tags := meta.Genres
	if len(tags) == 0 {
		tags = []string{strings.ToUpper(entry.Type), weekdayNamesCn[entry.AirWeekday]}
	}

	summaryText := strings.TrimSpace(meta.Description)
	if summaryText == "" {
		summaryText = fmt.Sprintf("《%s》（原名：%s），首播日期 %s。", entry.TitleCn, entry.Title, firstNonEmpty(entry.AirDate, "未知"))
	}

	return &domain.AnimeDetail{
		Anime:         toEnrichedSummary(entry, meta),
		Aliases:       entry.Aliases,
		Summary:       summaryText,
		Tags:          tags,
		Episodes:      episodes,
		OfficialSites: nil,
	}, nil
}

func (p *BangumiDatasetProvider) batchEnrich(ctx context.Context, entries []bangumiDatasetEntry) map[int64]AniListMeta {
	if p.enricher == nil || len(entries) == 0 {
		return nil
	}
	ids := make([]int64, 0, len(entries))
	for _, e := range entries {
		if e.AniListID > 0 {
			ids = append(ids, e.AniListID)
		}
	}
	if len(ids) == 0 {
		return nil
	}
	enrichCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	return p.enricher.FetchBatchByIDs(enrichCtx, ids)
}

func toEnrichedSummary(e bangumiDatasetEntry, meta AniListMeta) domain.AnimeSummary {
	return domain.AnimeSummary{
		BgmID:       e.BgmID,
		Title:       e.Title,
		TitleCn:     e.TitleCn,
		CoverURL:    meta.CoverURL,
		AirWeekday:  e.AirWeekday,
		AirDate:     e.AirDate,
		Rating:      meta.Rating,
		RatingCount: meta.RatingCount,
	}
}
