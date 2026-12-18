package service_test

import (
	"context"
	"errors"
	"strings"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
)

type spyBroadcaster struct {
	received []domain.DanmakuItem
}

func (s *spyBroadcaster) BroadcastDanmaku(item domain.DanmakuItem) {
	s.received = append(s.received, item)
}

func TestDanmakuService_SendFilterBucketAndHeatmap(t *testing.T) {
	store := repository.NewMemoryDanmakuStore()
	filter := acfilter.New([]string{"剧透狗", "广告"})
	spy := &spyBroadcaster{}
	svc := service.NewDanmakuService(store, filter, spy)

	// Invalid inputs must fail with ErrInvalidParam.
	if _, err := svc.Send(domain.SendDanmakuInput{EpisodeID: 1, TimeMs: 1000, Content: "   "}); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam for blank content, got %v", err)
	}
	if _, err := svc.Send(domain.SendDanmakuInput{EpisodeID: 1, TimeMs: 1000, Content: strings.Repeat("a", 121)}); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam for >120 runes, got %v", err)
	}
	if _, err := svc.Send(domain.SendDanmakuInput{EpisodeID: 1, TimeMs: 1000, Content: "ok", Color: "red"}); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam for bad hex color, got %v", err)
	}

	// Valid send with sensitive word gets masked, bucketed, and broadcast.
	saved, err := svc.Send(domain.SendDanmakuInput{
		EpisodeID: 42,
		TimeMs:    185_000, // Bucket 1 (180_000..359_999)
		Mode:      domain.DanmakuModeScroll,
		Color:     "#38bdf8",
		Content:   "不要当剧透狗！",
	})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if saved.TimeBucket != 1 || saved.Content != "不要当***！" || saved.Color != "#38BDF8" {
		t.Fatalf("unexpected saved item: %+v", saved)
	}
	if len(spy.received) != 1 || spy.received[0].ID != saved.ID {
		t.Fatalf("expected broadcast of saved item, got %+v", spy.received)
	}

	// Bucket query & heatmap check.
	bucketItems, err := svc.ListBucket(42, 1)
	if err != nil || len(bucketItems) != 1 {
		t.Fatalf("expected 1 item in bucket 1, got len=%d err=%v", len(bucketItems), err)
	}
	hm, err := svc.GetHeatmap(42, 300)
	if err != nil || hm.MaxCount != 1 || hm.Buckets[185/5] != 1 {
		t.Fatalf("unexpected heatmap: %+v err=%v", hm, err)
	}
}

func BenchmarkDanmakuBucketQuery(b *testing.B) {
	store := repository.NewMemoryDanmakuStore()
	svc := service.NewDanmakuService(store, nil, nil)

	// Seed 10,000 danmakus across a 24-minute episode (8 buckets).
	for i := range 10_000 {
		store.Insert(domain.DanmakuItem{
			EpisodeID: 1001,
			TimeMs:    (i * 144) % 1_440_000,
			Mode:      domain.DanmakuModeScroll,
			Color:     "#FFFFFF",
			Content:   "前方高能名场面！",
		})
	}

	b.ResetTimer()
	for range b.N {
		items, err := svc.ListBucket(1001, 2)
		if err != nil || len(items) == 0 {
			b.Fatalf("unexpected query result: len=%d err=%v", len(items), err)
		}
	}
}

type episodeProbe struct {
	service.ExternalDanmakuProvider
	calls    int
	bgm, key int64
	number   int
}

func (*episodeProbe) Enabled() bool { return true }
func (p *episodeProbe) FetchEpisodeCommentsByBgm(_ context.Context, bgm int64, number int, key int64) ([]domain.DanmakuItem, error) {
	p.calls++
	p.bgm, p.number, p.key = bgm, number, key
	return nil, nil
}

func TestOldAndNewEpisodeKeys(t *testing.T) {
	svc := service.NewDanmakuService(repository.NewMemoryDanmakuStore(), nil, nil)
	probe := &episodeProbe{}
	svc.SetExternalProvider(probe)
	for _, tc := range []struct {
		key  int64
		want int
	}{
		{4204, 4}, {1_000_004_200_000_100, 100}, {8_000_000_000_000_099, 0},
	} {
		probe.calls = 0
		if _, err := svc.ListEpisode(tc.key); err != nil {
			t.Fatal(err)
		}
		if tc.want == 0 {
			if probe.calls != 0 {
				t.Fatal("ambiguous key reached external provider")
			}
		} else if probe.calls != 1 || probe.bgm != 42 || probe.key != tc.key || probe.number != tc.want {
			t.Fatalf("unexpected identity for %d: %+v", tc.key, probe)
		}
	}
}
