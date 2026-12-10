package service_test

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
)

type stubUpstream struct {
	calendarCalls atomic.Int32
	failCalendar  atomic.Bool
	delay         time.Duration
}

func (s *stubUpstream) FetchCalendar(_ context.Context) ([]domain.CalendarDay, error) {
	s.calendarCalls.Add(1)
	if s.delay > 0 {
		time.Sleep(s.delay)
	}
	if s.failCalendar.Load() {
		return nil, domain.ErrUpstreamUnavailable
	}
	return []domain.CalendarDay{
		{
			Weekday:   1,
			WeekdayCn: "星期一",
			Items:     []domain.AnimeSummary{{BgmID: 101, Title: "Demo", TitleCn: "演示新番", Rating: 8.8}},
		},
	}, nil
}

func (s *stubUpstream) FetchAnimeDetail(_ context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	if bgmID == 9999 {
		return nil, domain.ErrNotFound
	}
	return &domain.AnimeDetail{
		Anime:   domain.AnimeSummary{BgmID: bgmID, Title: "Demo", TitleCn: "演示新番"},
		Summary: "A demo summary",
	}, nil
}

func (s *stubUpstream) SearchAnimes(_ context.Context, keyword string, _ int) ([]domain.AnimeSummary, error) {
	return []domain.AnimeSummary{{BgmID: 101, Title: keyword, TitleCn: keyword}}, nil
}

func TestCatalogService_SingleflightDeduplicationAndCaching(t *testing.T) {
	upstream := &stubUpstream{delay: 25 * time.Millisecond}
	store := repository.NewMemoryCatalogStore()
	svc := service.NewCatalogService(upstream, store)

	const workers = 16
	var wg sync.WaitGroup
	wg.Add(workers)
	errs := make(chan error, workers)

	for range workers {
		go func() {
			defer wg.Done()
			days, _, err := svc.GetCalendar(context.Background())
			if err != nil {
				errs <- err
				return
			}
			if len(days) != 1 || days[0].Items[0].BgmID != 101 {
				errs <- errors.New("unexpected calendar response")
			}
		}()
	}
	wg.Wait()
	close(errs)

	for err := range errs {
		t.Fatalf("concurrent worker failed: %v", err)
	}
	if got := upstream.calendarCalls.Load(); got != 1 {
		t.Fatalf("expected singleflight to collapse 16 calls into 1 upstream call, got %d", got)
	}

	// Second call must hit warm cache without calling upstream again.
	_, cached, err := svc.GetCalendar(context.Background())
	if err != nil || !cached {
		t.Fatalf("expected cache hit on second call, cached=%v err=%v", cached, err)
	}
	if got := upstream.calendarCalls.Load(); got != 1 {
		t.Fatalf("expected upstream calls to stay 1 after cache hit, got %d", got)
	}
}

func TestCatalogService_ValidationAndDemoStreamInjection(t *testing.T) {
	svc := service.NewCatalogService(&stubUpstream{}, repository.NewMemoryCatalogStore())

	if _, err := svc.SearchAnimes(context.Background(), "   ", 10); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on empty query, got %v", err)
	}
	if _, err := svc.GetAnimeDetail(context.Background(), 0); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on bgmId=0, got %v", err)
	}
	detail, err := svc.GetAnimeDetail(context.Background(), 101)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if detail.DemoStreamURL != service.DefaultDemoStreamURL {
		t.Fatalf("expected default CC demo stream URL, got %q", detail.DemoStreamURL)
	}
}
