package repository

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

type roundTripFunc func(req *http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(req *http.Request) (*http.Response, error) {
	return f(req)
}

type stubCatalogProvider struct {
	cal    []domain.CalendarDay
	calErr error
	search []domain.AnimeSummary
	sErr   error
	detail *domain.AnimeDetail
	dErr   error
}

func (s *stubCatalogProvider) FetchCalendar(_ context.Context) ([]domain.CalendarDay, error) {
	return s.cal, s.calErr
}

func (s *stubCatalogProvider) FetchAnimeDetail(_ context.Context, _ int64) (*domain.AnimeDetail, error) {
	return s.detail, s.dErr
}

func (s *stubCatalogProvider) SearchAnimes(_ context.Context, _ string, _ int) ([]domain.AnimeSummary, error) {
	return s.search, s.sErr
}

func TestMultiCatalogProviderFallback(t *testing.T) {
	primary := &stubCatalogProvider{
		calErr: errors.New("primary timeout"),
		sErr:   errors.New("primary timeout"),
	}
	secondary := &stubCatalogProvider{
		cal: []domain.CalendarDay{
			{Weekday: 1, WeekdayCn: "星期一", Items: []domain.AnimeSummary{{BgmID: 101, Title: "Frieren"}}},
		},
		search: []domain.AnimeSummary{{BgmID: 101, Title: "Frieren"}},
	}

	chain := NewMultiCatalogProvider(primary, secondary)

	days, err := chain.FetchCalendar(context.Background())
	if err != nil {
		t.Fatalf("expected fallback calendar, got err=%v", err)
	}
	if len(days) != 1 || days[0].Items[0].BgmID != 101 {
		t.Fatalf("unexpected fallback calendar: %+v", days)
	}

	items, err := chain.SearchAnimes(context.Background(), "Frieren", 10)
	if err != nil {
		t.Fatalf("expected fallback search, got err=%v", err)
	}
	if len(items) != 1 || items[0].Title != "Frieren" {
		t.Fatalf("unexpected fallback search: %+v", items)
	}
}

func TestBangumiDatasetProvider_CalendarSearchAndAliases(t *testing.T) {
	datasetJSON := `{
		"items": [
			{
				"title": "葬送のフリーレン 第2期",
				"titleTranslate": {"zh-Hans": ["葬送的芙莉莲 第二季", "芙莉莲2"]},
				"type": "tv",
				"lang": "ja",
				"begin": "2026-11-06T14:00:00.000Z",
				"broadcast": "R/2026-11-06T14:00:00.000Z/P7D",
				"end": "",
				"sites": [
					{"site": "bangumi", "id": "400602"},
					{"site": "aniList", "id": "154587"}
				]
			}
		]
	}`
	anilistJSON := `{
		"data": {
			"Page": {
				"media": [
					{
						"id": 154587,
						"coverImage": {"large": "https://s4.anilist.co/frieren.jpg"},
						"averageScore": 92,
						"popularity": 310000,
						"description": "精灵魔法使的旅途",
						"genres": ["Fantasy", "Adventure"],
						"episodes": 28
					}
				]
			}
		}
	}`

	httpClient := &http.Client{
		Transport: roundTripFunc(func(req *http.Request) (*http.Response, error) {
			body := datasetJSON
			if strings.Contains(req.URL.Host, "anilist") {
				body = anilistJSON
			}
			return &http.Response{
				StatusCode: http.StatusOK,
				Body:       io.NopCloser(strings.NewReader(body)),
				Header:     make(http.Header),
			}, nil
		}),
	}

	enricher := NewAniListProvider("https://anilist.test/graphql", httpClient)
	provider := NewBangumiDatasetProvider("https://npmmirror.test/bangumi-data", httpClient, enricher)

	days, err := provider.FetchCalendar(context.Background())
	if err != nil {
		t.Fatalf("FetchCalendar failed: %v", err)
	}
	if len(days) != 7 {
		t.Fatalf("expected 7 weekdays, got %d", len(days))
	}
	// 2026-11-06T14:00:00Z is Friday 22:00 CST (weekday 5 -> index 4)
	if len(days[4].Items) != 1 || days[4].Items[0].BgmID != 400602 || days[4].Items[0].Rating != 9.2 {
		t.Fatalf("unexpected Friday items: %+v", days[4].Items)
	}

	// Search by derived clean alias "葬送的芙莉莲"
	hits, err := provider.SearchAnimes(context.Background(), "葬送的芙莉莲", 10)
	if err != nil || len(hits) != 1 || hits[0].BgmID != 400602 {
		t.Fatalf("expected Chinese alias search hit, got %+v err=%v", hits, err)
	}

	detail, err := provider.FetchAnimeDetail(context.Background(), 400602)
	if err != nil {
		t.Fatalf("FetchAnimeDetail failed: %v", err)
	}
	if detail.Anime.TitleCn != "葬送的芙莉莲 第二季" || len(detail.Episodes) != 28 {
		t.Fatalf("unexpected detail: %+v", detail)
	}
	foundCleanAlias := false
	for _, a := range detail.Aliases {
		if a == "葬送的芙莉莲" {
			foundCleanAlias = true
			break
		}
	}
	if !foundCleanAlias {
		t.Fatalf("expected stripped base title '葬送的芙莉莲' in aliases, got %+v", detail.Aliases)
	}
}

func TestAniListProviderSearch(t *testing.T) {
	sampleJSON := `{
		"data": {
			"Page": {
				"media": [
					{
						"id": 154587,
						"title": {"native": "葬送のフリーレン", "romaji": "Sousou no Frieren", "english": "Frieren"},
						"coverImage": {"large": "https://s4.anilist.co/frieren.jpg"},
						"averageScore": 91,
						"popularity": 300000,
						"startDate": {"year": 2023, "month": 9, "day": 29}
					}
				]
			}
		}
	}`

	client := &http.Client{
		Transport: roundTripFunc(func(_ *http.Request) (*http.Response, error) {
			return &http.Response{
				StatusCode: http.StatusOK,
				Body:       io.NopCloser(strings.NewReader(sampleJSON)),
				Header:     make(http.Header),
			}, nil
		}),
	}

	provider := NewAniListProvider("https://example.test/graphql", client)
	items, err := provider.SearchAnimes(context.Background(), "Frieren", 5)
	if err != nil {
		t.Fatalf("SearchAnimes failed: %v", err)
	}
	if len(items) != 1 || items[0].BgmID != 154587 || items[0].Rating != 9.1 {
		t.Fatalf("unexpected AniList search items: %+v", items)
	}
}
