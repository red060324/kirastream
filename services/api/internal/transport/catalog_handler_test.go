package transport_test

import (
	"bytes"
	"context"
	"encoding/json"
	"log"
	"net/http"
	"net/http/httptest"
	"strings"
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

func (stubCatalogUC) GetAnimeRelations(_ context.Context, bgmID int64) ([]domain.RelatedSubject, error) {
	if bgmID == 503 {
		return nil, domain.ErrUpstreamUnavailable
	}
	return []domain.RelatedSubject{{BgmID: 99, Kind: "music", Relation: "原声集", TitleCn: "OST"}}, nil
}

func (stubCatalogUC) GetAnimeCharacters(_ context.Context, bgmID int64) ([]domain.AnimeCharacter, error) {
	if bgmID == 503 {
		return nil, domain.ErrUpstreamUnavailable
	}
	return []domain.AnimeCharacter{{ID: 1, Name: "主角", Relation: "主角", CvName: "CV"}}, nil
}

func (stubCatalogUC) SearchAnimesWithTag(_ context.Context, rawQuery, rawTag string, _ int) ([]domain.AnimeSummary, error) {
	if strings.TrimSpace(rawQuery) == "" && strings.TrimSpace(rawTag) == "" {
		return nil, domain.ErrInvalidParam
	}
	return []domain.AnimeSummary{{BgmID: 1, TitleCn: rawQuery + rawTag, Rank: 7}}, nil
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

	t.Run("GET relations characters tag search and WithAccessLog sanitization", func(t *testing.T) {
		var logBuf bytes.Buffer
		logged := transport.WithAccessLog(mux, mux, log.New(&logBuf, "", 0))

		recRel := httptest.NewRecorder()
		logged.ServeHTTP(recRel, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/animes/428735/relations", nil))
		if recRel.Code != http.StatusOK {
			t.Fatalf("expected 200 relations, got %d", recRel.Code)
		}
		var relResp transport.RelationsResponse
		if err := json.NewDecoder(recRel.Body).Decode(&relResp); err != nil || relResp.BgmID != 428735 || len(relResp.Items) != 1 {
			t.Fatalf("unexpected relations response: %+v err=%v", relResp, err)
		}

		recChar := httptest.NewRecorder()
		logged.ServeHTTP(recChar, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/animes/428735/characters", nil))
		if recChar.Code != http.StatusOK {
			t.Fatalf("expected 200 characters, got %d", recChar.Code)
		}
		var charResp transport.CharactersResponse
		if err := json.NewDecoder(recChar.Body).Decode(&charResp); err != nil || charResp.BgmID != 428735 || len(charResp.Items) != 1 {
			t.Fatalf("unexpected characters response: %+v err=%v", charResp, err)
		}

		recTag := httptest.NewRecorder()
		logged.ServeHTTP(recTag, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/search?tag=%E7%A7%91%E5%B9%BB&q=secret_query_token", nil))
		if recTag.Code != http.StatusOK {
			t.Fatalf("expected 200 tag search, got %d", recTag.Code)
		}
		var searchResp transport.SearchResponse
		if err := json.NewDecoder(recTag.Body).Decode(&searchResp); err != nil || searchResp.Tag != "科幻" || searchResp.Total != 1 {
			t.Fatalf("unexpected tag search response: %+v err=%v", searchResp, err)
		}

		for _, badPath := range []string{
			"/api/v1/catalog/animes/0/relations",
			"/api/v1/catalog/animes/-1/characters",
			"/api/v1/catalog/animes/abc/relations",
		} {
			recBad := httptest.NewRecorder()
			logged.ServeHTTP(recBad, httptest.NewRequest(http.MethodGet, badPath, nil))
			if recBad.Code != http.StatusBadRequest {
				t.Fatalf("expected 400 for %s, got %d", badPath, recBad.Code)
			}
		}

		rec503 := httptest.NewRecorder()
		logged.ServeHTTP(rec503, httptest.NewRequest(http.MethodGet, "/api/v1/catalog/animes/503/relations", nil))
		if rec503.Code != http.StatusServiceUnavailable {
			t.Fatalf("expected 503 for upstream error, got %d", rec503.Code)
		}

		logs := logBuf.String()
		if !strings.Contains(logs, "/api/v1/catalog/animes/{bgmId}/relations") ||
			!strings.Contains(logs, "/api/v1/catalog/animes/{bgmId}/characters") ||
			!strings.Contains(logs, "/api/v1/catalog/search") {
			t.Fatalf("expected templated routes in access logs, got: %s", logs)
		}
		if strings.Contains(logs, "428735") || strings.Contains(logs, "secret_query_token") {
			t.Fatalf("sensitive bgmId or query leaked into access logs: %s", logs)
		}
	})
}
