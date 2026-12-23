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

type metadataStubUpstream struct {
	stubUpstream
	tagCalls       atomic.Int32
	relationsCalls atomic.Int32
	charCalls      atomic.Int32
}

func (m *metadataStubUpstream) SearchAnimesByTag(_ context.Context, keyword, tag string, _ int) ([]domain.AnimeSummary, error) {
	m.tagCalls.Add(1)
	if m.delay > 0 {
		time.Sleep(m.delay)
	}
	return []domain.AnimeSummary{{BgmID: 201, Title: keyword + "#" + tag, TitleCn: tag, Rank: 9}}, nil
}

func (m *metadataStubUpstream) FetchRelations(_ context.Context, bgmID int64) ([]domain.RelatedSubject, error) {
	m.relationsCalls.Add(1)
	if m.delay > 0 {
		time.Sleep(m.delay)
	}
	return []domain.RelatedSubject{{BgmID: bgmID + 1, Kind: "anime", Relation: "续集"}}, nil
}

func (m *metadataStubUpstream) FetchCharacters(_ context.Context, _ int64) ([]domain.AnimeCharacter, error) {
	m.charCalls.Add(1)
	if m.delay > 0 {
		time.Sleep(m.delay)
	}
	return []domain.AnimeCharacter{{ID: 1, Name: "主角", Relation: "主角"}}, nil
}

type recordingCacheStore struct {
	*repository.MemoryCatalogStore
	mu         sync.Mutex
	relTTLs    []time.Duration
	charTTLs   []time.Duration
	searchKeys []string
}

func (r *recordingCacheStore) SetSearch(key string, items []domain.AnimeSummary, ttl time.Duration) {
	r.mu.Lock()
	r.searchKeys = append(r.searchKeys, key)
	r.mu.Unlock()
	r.MemoryCatalogStore.SetSearch(key, items, ttl)
}

func (r *recordingCacheStore) SetRelations(bgmID int64, items []domain.RelatedSubject, ttl time.Duration) {
	r.mu.Lock()
	r.relTTLs = append(r.relTTLs, ttl)
	r.mu.Unlock()
	r.MemoryCatalogStore.SetRelations(bgmID, items, ttl)
}

func (r *recordingCacheStore) SetCharacters(bgmID int64, items []domain.AnimeCharacter, ttl time.Duration) {
	r.mu.Lock()
	r.charTTLs = append(r.charTTLs, ttl)
	r.mu.Unlock()
	r.MemoryCatalogStore.SetCharacters(bgmID, items, ttl)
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

	if _, err := svc.SearchAnimesWithTag(context.Background(), "   ", "   ", 10); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on empty query and tag, got %v", err)
	}
	if _, err := svc.GetAnimeDetail(context.Background(), 0); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on bgmId=0, got %v", err)
	}
	if _, err := svc.GetAnimeRelations(context.Background(), -1); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on negative bgmId relations, got %v", err)
	}
	if _, err := svc.GetAnimeCharacters(context.Background(), 0); !errors.Is(err, domain.ErrInvalidParam) {
		t.Fatalf("expected ErrInvalidParam on zero bgmId characters, got %v", err)
	}
	detail, err := svc.GetAnimeDetail(context.Background(), 101)
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if detail.DemoStreamURL != service.DefaultDemoStreamURL {
		t.Fatalf("expected default CC demo stream URL, got %q", detail.DemoStreamURL)
	}
}

func TestCatalogService_TagSearchRelationsCharactersSingleflightAndTTLs(t *testing.T) {
	upstream := &metadataStubUpstream{stubUpstream: stubUpstream{delay: 20 * time.Millisecond}}
	recStore := &recordingCacheStore{MemoryCatalogStore: repository.NewMemoryCatalogStore()}
	svc := service.NewCatalogService(upstream, recStore)

	// Distinct tags with same q must not collide in cache; case/space variants must share key
	a, err := svc.SearchAnimesWithTag(context.Background(), "机战", "科幻", 20)
	if err != nil || len(a) != 1 || a[0].TitleCn != "科幻" {
		t.Fatalf("unexpected sci-fi result: %+v err=%v", a, err)
	}
	b, err := svc.SearchAnimesWithTag(context.Background(), "机战", "日常", 20)
	if err != nil || len(b) != 1 || b[0].TitleCn != "日常" {
		t.Fatalf("unexpected slice-of-life result: %+v err=%v", b, err)
	}
	c, err := svc.SearchAnimesWithTag(context.Background(), " 机战 ", "  科幻 ", 20)
	if err != nil || len(c) != 1 || c[0].TitleCn != "科幻" {
		t.Fatalf("unexpected normalized cached result: %+v err=%v", c, err)
	}
	if got := upstream.tagCalls.Load(); got != 2 {
		t.Fatalf("expected 2 tag calls (normalized repeat cached), got %d", got)
	}

	// 16-goroutine singleflight dedup for pure tag search, relations, and characters
	const workers = 16
	var wg sync.WaitGroup
	wg.Add(workers * 3)
	for range workers {
		go func() {
			defer wg.Done()
			_, _ = svc.SearchAnimesWithTag(context.Background(), "", "校园", 20)
		}()
		go func() {
			defer wg.Done()
			_, _ = svc.GetAnimeRelations(context.Background(), 500)
		}()
		go func() {
			defer wg.Done()
			_, _ = svc.GetAnimeCharacters(context.Background(), 500)
		}()
	}
	wg.Wait()

	if got := upstream.tagCalls.Load(); got != 3 {
		t.Fatalf("expected singleflight to dedup 16 tag search calls into 1 (total 3), got %d", got)
	}
	if got := upstream.relationsCalls.Load(); got != 1 {
		t.Fatalf("expected singleflight to dedup 16 relations calls into 1, got %d", got)
	}
	if got := upstream.charCalls.Load(); got != 1 {
		t.Fatalf("expected singleflight to dedup 16 characters calls into 1, got %d", got)
	}
	if len(recStore.relTTLs) != 1 || recStore.relTTLs[0] != 24*time.Hour {
		t.Fatalf("expected explicit 24h relations TTL, got %v", recStore.relTTLs)
	}
	if len(recStore.charTTLs) != 1 || recStore.charTTLs[0] != 24*time.Hour {
		t.Fatalf("expected explicit 24h characters TTL, got %v", recStore.charTTLs)
	}
}
