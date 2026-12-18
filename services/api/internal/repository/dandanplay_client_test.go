package repository

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

func TestDanDanPlayClient_SignatureAndCommentParsing(t *testing.T) {
	var gotAppID, gotSig, gotAuth string
	httpClient := &http.Client{
		Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			gotAppID = r.Header.Get("X-AppId")
			gotSig = r.Header.Get("X-Signature")
			gotAuth = r.Header.Get("X-Auth")

			var body string
			status := http.StatusOK
			switch r.URL.Path {
			case "/api/v2/bangumi/bgmtv/10380":
				body = `{"bangumi":{"animeId":1234,"animeTitle":"命运石之门","episodes":[{"episodeId":12340001,"episodeTitle":"第1话"}]}}`
			case "/api/v2/comment/12340001":
				body = `{"count":3,"comments":[
					{"cid":101,"p":"12.50,1,16777215,[BiliBili]123","m":"El Psy Kongroo"},
					{"cid":102,"p":"25.00,5,16711680,[Gamer]456","m":"高能预警"},
					{"cid":103,"p":"40.00,4,65280,user789","m":"弹弹打卡"}
				]}`
			default:
				status = http.StatusNotFound
				body = `{}`
			}
			return &http.Response{
				StatusCode: status,
				Header:     make(http.Header),
				Body:       io.NopCloser(strings.NewReader(body)),
			}, nil
		}),
	}

	client := NewDanDanPlayClient("https://api.dandanplay.net", "test-app", "test-secret", nil, httpClient)
	items, err := client.FetchEpisodeCommentsByBgm(context.Background(), 10380, 1, 1038001)
	if err != nil {
		t.Fatalf("FetchEpisodeCommentsByBgm failed: %v", err)
	}
	if gotAuth != "1" || gotAppID != "test-app" || gotSig == "" {
		t.Fatalf("missing DanDanPlay auth headers: auth=%q appId=%q sig=%q", gotAuth, gotAppID, gotSig)
	}
	if len(items) != 3 {
		t.Fatalf("expected 3 items, got %d", len(items))
	}
	if items[0].Source != "bilibili" || items[0].Color != "#FFFFFF" || items[0].Mode != domain.DanmakuModeScroll {
		t.Fatalf("unexpected item[0]: %+v", items[0])
	}
	if items[1].Source != "gamer" || items[1].Color != "#FF0000" || items[1].Mode != domain.DanmakuModeTop {
		t.Fatalf("unexpected item[1]: %+v", items[1])
	}
	if items[2].Source != "dandanplay" || items[2].Color != "#00FF00" || items[2].Mode != domain.DanmakuModeBottom {
		t.Fatalf("unexpected item[2]: %+v", items[2])
	}
}

func TestMatchExternalEpisode(t *testing.T) {
	list := []domain.ExternalDanmakuEpisode{{EpisodeID: 70, EpisodeTitle: "SP 1"}, {EpisodeID: 44, EpisodeTitle: "第2话 前篇"}, {EpisodeID: 66, EpisodeTitle: "第14话 归途"}}
	for _, tc := range []struct {
		num, sort float64
		title     string
		want      int64
	}{
		{2, 14, "归途", 66}, {2, 14, "", 0}, {2, 2, "", 44}, {3, 3, "", 0}, {1, 1, "", 0},
	} {
		if got := matchExternalEpisode(domain.EpisodeItem{EpNumber: tc.num, SortNumber: tc.sort, TitleCn: tc.title}, list); got != tc.want {
			t.Errorf("%+v got %d", tc, got)
		}
	}
}
