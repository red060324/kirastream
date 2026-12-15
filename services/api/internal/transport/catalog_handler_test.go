package transport_test

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

type stubCatalogUC struct{}

func (stubCatalogUC) GetCalendar(_ context.Context) ([]domain.CalendarDay, bool, error) {
	return []domain.CalendarDay{
		{Weekday: 1, WeekdayCn: "星期一", Items: []domain.AnimeSummary{{BgmID: 1, TitleCn: "测试番"}}},
	}, true, nil
}

func (stubCatalogUC) GetSeasonCalendar(_ context.Context, year, season int) ([]domain.CalendarDay, bool, error) {
	if year < 1990 || season < 1 || season > 4 {
		return nil, false, domain.ErrInvalidParam
	}
	return []domain.CalendarDay{
		{Weekday: 6, WeekdayCn: "星期六", Items: []domain.AnimeSummary{{BgmID: 2, TitleCn: "往季热门番"}}},
	}, false, nil
}

func (stubCatalogUC) GetPopular(_ context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, error) {
	return []domain.AnimeSummary{{BgmID: 328609, TitleCn: "孤独摇滚！"}}, nil
}

func (stubCatalogUC) SyncCalendar(_ context.Context) (int, time.Time, error) {
	return 12, time.Date(2026, 12, 10, 9, 0, 0, 0, time.UTC), nil
}

func (stubCatalogUC) GetAnimeDetail(_ context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	if bgmID == 404 {
		return nil, domain.ErrNotFound
	}
	return &domain.AnimeDetail{
		Anime:         domain.AnimeSummary{BgmID: bgmID, TitleCn: "测试番"},
		DemoStreamURL: "https://example.com/demo.mp4",
	}, nil
}

func (stubCatalogUC) SearchAnimes(_ context.Context, rawQuery string, _ int) ([]domain.AnimeSummary, error) {
	if rawQuery == "" {
		return nil, domain.ErrInvalidParam
	}
	return []domain.AnimeSummary{{BgmID: 1, TitleCn: rawQuery}}, nil
}

func TestCatalogHandler_RoutesAndStatusCodes(t *testing.T) {
	mux := http.NewServeMux()
	transport.NewCatalogHandler(stubCatalogUC{}).RegisterRoutes(mux)

	t.Run("GET calendar returns 200", func(t *testing.T) {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/calendar", nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d", rec.Code)
		}
		var resp transport.CalendarResponse
		if err := json.NewDecoder(rec.Body).Decode(&resp); err != nil {
			t.Fatalf("decode failed: %v", err)
		}
		if !resp.Cached || len(resp.Days) != 1 {
			t.Fatalf("unexpected response: %+v", resp)
		}
	})

	t.Run("GET detail 404 and invalid param 400", func(t *testing.T) {
		rec404 := httptest.NewRecorder()
		mux.ServeHTTP(rec404, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/animes/404", nil))
		if rec404.Code != http.StatusNotFound {
			t.Fatalf("expected 404, got %d", rec404.Code)
		}

		rec400 := httptest.NewRecorder()
		mux.ServeHTTP(rec400, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/animes/abc", nil))
		if rec400.Code != http.StatusBadRequest {
			t.Fatalf("expected 400, got %d", rec400.Code)
		}
	})

	t.Run("GET search empty query returns 400", func(t *testing.T) {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/search", nil))
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("expected 400, got %d", rec.Code)
		}
	})

	t.Run("GET popular returns 200 with items", func(t *testing.T) {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/popular?sort=heat&tag=%E6%97%A5%E5%B8%B8&limit=24&offset=0", nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d", rec.Code)
		}
		var resp transport.PopularResponse
		if err := json.NewDecoder(rec.Body).Decode(&resp); err != nil {
			t.Fatalf("decode failed: %v", err)
		}
		if len(resp.Items) != 1 || resp.Items[0].BgmID != 328609 {
			t.Fatalf("unexpected popular response: %+v", resp)
		}
	})

	t.Run("GET calendar with historical year and season returns 200", func(t *testing.T) {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/calendar?year=2026&season=3", nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d", rec.Code)
		}
		var resp transport.CalendarResponse
		if err := json.NewDecoder(rec.Body).Decode(&resp); err != nil {
			t.Fatalf("decode failed: %v", err)
		}
		if resp.Source != "bangumi_season" || len(resp.Days) != 1 {
			t.Fatalf("unexpected season calendar response: %+v", resp)
		}
	})
}
