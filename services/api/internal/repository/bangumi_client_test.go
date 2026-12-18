package repository_test

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) {
	return f(r)
}

func jsonResponse(status int, body string) *http.Response {
	return &http.Response{
		StatusCode: status,
		Header:     http.Header{"Content-Type": []string{"application/json"}},
		Body:       io.NopCloser(strings.NewReader(body)),
	}
}

func TestBangumiClient_FetchCalendarAndUserAgent(t *testing.T) {
	var capturedUA string
	httpClient := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			capturedUA = r.Header.Get("User-Agent")
			if r.URL.Path != "/calendar" {
				return jsonResponse(http.StatusNotFound, `{}`), nil
			}
			return jsonResponse(http.StatusOK, `[
				{
					"weekday": {"id": 5, "cn": "星期五"},
					"items": [
						{"id": 1001, "name": "Frieren", "name_cn": "葬送的芙莉莲", "rating": {"score": 9.1, "total": 50000}, "images": {"large": "https://img/1.jpg"}},
						{"id": 1002, "name": "Bocchi", "name_cn": "", "rating": {"score": 8.4, "total": 20000}, "images": {"common": "https://img/2.jpg"}}
					]
				}
			]`), nil
		}),
	}

	client := repository.NewBangumiClient("https://api.bgm.tv", "", httpClient)
	days, err := client.FetchCalendar(context.Background())
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if !strings.Contains(capturedUA, "kirastream") {
		t.Fatalf("expected compliant kirastream User-Agent, got %q", capturedUA)
	}
	if len(days) != 1 || len(days[0].Items) != 2 {
		t.Fatalf("unexpected days structure: %+v", days)
	}
	if days[0].Items[0].TitleCn != "葬送的芙莉莲" || days[0].Items[1].TitleCn != "Bocchi" {
		t.Fatalf("unexpected title fallback: %+v", days[0].Items)
	}
}

func TestBangumiClient_ErrorNormalization(t *testing.T) {
	httpClient := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			switch r.URL.Path {
			case "/v0/subjects/404":
				return jsonResponse(http.StatusNotFound, `{}`), nil
			case "/v0/subjects/500":
				return jsonResponse(http.StatusInternalServerError, `{}`), nil
			case "/v0/episodes":
				return jsonResponse(http.StatusOK, `{"data":[{"id":1,"sort":1,"ep":1,"name":"Ep 1","name_cn":"第一话"}]}`), nil
			default:
				return jsonResponse(http.StatusOK, `{"id": 42, "name": "Test", "name_cn": "测试番", "summary": "简介", "tags": [{"name": "奇幻", "count": 10}]}`), nil
			}
		}),
	}

	client := repository.NewBangumiClient("https://api.bgm.tv", "", httpClient)

	if _, err := client.FetchAnimeDetail(context.Background(), 404); !errors.Is(err, domain.ErrNotFound) {
		t.Fatalf("expected domain.ErrNotFound, got %v", err)
	}
	if _, err := client.FetchAnimeDetail(context.Background(), 500); !errors.Is(err, domain.ErrUpstreamUnavailable) {
		t.Fatalf("expected domain.ErrUpstreamUnavailable, got %v", err)
	}
	detail, err := client.FetchAnimeDetail(context.Background(), 42)
	if err != nil {
		t.Fatalf("expected detail success, got %v", err)
	}
	if detail.Anime.TitleCn != "测试番" || len(detail.Tags) != 1 || detail.Tags[0] != "奇幻" || len(detail.Episodes) != 1 {
		t.Fatalf("unexpected detail: %+v", detail)
	}
}

func TestNormalizeCoverURL_UsesRedverseImgProxy(t *testing.T) {
	got := repository.NormalizeCoverURL("http://lain.bgm.tv/pic/cover/l/13/c5/400602_ZI8Y9.jpg")
	want := "https://proxy.redverse.top/img/pic/cover/l/13/c5/400602_ZI8Y9.jpg"
	if got != want {
		t.Fatalf("NormalizeCoverURL got %q, want %q", got, want)
	}

	legacy := repository.NormalizeCoverURL("https://wsrv.nl/?url=https%3A%2F%2Flain.bgm.tv%2Fpic%2Fcover%2Fl%2Fe2%2Fe7%2F328609.jpg")
	wantLegacy := "https://proxy.redverse.top/img/pic/cover/l/e2/e7/328609.jpg"
	if legacy != wantLegacy {
		t.Fatalf("NormalizeCoverURL legacy got %q, want %q", legacy, wantLegacy)
	}
}

func TestDetailEpisodePaginationAndSpecials(t *testing.T) {
	pages := 0
	httpClient := &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		if r.URL.Path == "/v0/subjects/42" {
			return jsonResponse(200, `{"id":42}`), nil
		}
		pages++
		switch r.URL.Query().Get("offset") {
		case "0":
			return jsonResponse(200, `{"total":4,"data":[{"id":1,"ep":1,"sort":13},{"id":2,"type":1,"sort":1}]}`), nil
		case "2":
			return jsonResponse(200, `{"total":4,"data":[{"id":2,"type":1,"sort":1},{"id":3,"ep":2,"sort":14}]}`), nil
		default:
			t.Fatalf("unexpected page %s", r.URL)
			return nil, nil
		}
	})}
	detail, err := repository.NewBangumiClient("https://api.bgm.tv", "", httpClient).FetchAnimeDetail(context.Background(), 42)
	if err != nil {
		t.Fatal(err)
	}
	eps := detail.Episodes
	if pages != 2 || len(eps) != 3 || eps[1].EpisodeType != 1 || eps[2].SortNumber != 14 || eps[2].EpNumber != 2 {
		t.Fatalf("bad pagination: %+v", eps)
	}
}
