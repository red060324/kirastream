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

func TestBilibiliCalendarProviderParsesTimeline(t *testing.T) {
	sampleJSON := `{
		"code": 0,
		"result": [
			{
				"date": "2026-12-14",
				"day_of_week": 1,
				"episodes": [
					{"season_id": 48001, "title": "葬送的芙莉莲 第二季", "cover": "http://i0.hdslb.com/cover.jpg", "pub_index": "第1话"}
				]
			}
		]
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

	provider := NewBilibiliCalendarProvider("https://example.test/timeline", client)
	days, err := provider.FetchCalendar(context.Background())
	if err != nil {
		t.Fatalf("FetchCalendar failed: %v", err)
	}
	if len(days) != 7 {
		t.Fatalf("expected 7 weekdays, got %d", len(days))
	}
	if len(days[0].Items) != 1 || days[0].Items[0].BgmID != 48001 {
		t.Fatalf("unexpected Monday items: %+v", days[0].Items)
	}
	if !strings.HasPrefix(days[0].Items[0].CoverURL, "https://") {
		t.Fatalf("expected https cover upgrade, got %s", days[0].Items[0].CoverURL)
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
