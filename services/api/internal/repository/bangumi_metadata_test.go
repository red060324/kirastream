package repository_test

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/redis/go-redis/v9"
	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
)

type fakeSetCommand struct {
	Key string
	TTL time.Duration
}

// minimalRESPServer captures real go-redis GET/SET/PX/EX commands over loopback TCP.
type minimalRESPServer struct {
	ln   net.Listener
	mu   sync.Mutex
	kv   map[string][]byte
	sets []fakeSetCommand
	down bool
}

func startMinimalRESPServer(t *testing.T) *minimalRESPServer {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen tcp: %v", err)
	}
	srv := &minimalRESPServer{
		ln: ln,
		kv: make(map[string][]byte),
	}
	go srv.serve()
	t.Cleanup(func() { _ = ln.Close() })
	return srv
}

func (s *minimalRESPServer) addr() string { return s.ln.Addr().String() }

func (s *minimalRESPServer) serve() {
	for {
		conn, err := s.ln.Accept()
		if err != nil {
			return
		}
		go s.handleConn(conn)
	}
}

func (s *minimalRESPServer) handleConn(conn net.Conn) {
	defer conn.Close()
	r := bufio.NewReader(conn)
	for {
		args, err := readRESPArray(r)
		if err != nil {
			return
		}
		if len(args) == 0 {
			continue
		}
		cmd := strings.ToUpper(args[0])
		s.mu.Lock()
		isDown := s.down
		s.mu.Unlock()
		if isDown && cmd != "HELLO" && cmd != "CLIENT" {
			_, _ = conn.Write([]byte("-ERR simulated redis outage\r\n"))
			continue
		}
		switch cmd {
		case "HELLO":
			_, _ = conn.Write([]byte("%1\r\n+proto\r\n:3\r\n"))
		case "CLIENT", "PING":
			_, _ = conn.Write([]byte("+OK\r\n"))
		case "GET":
			if len(args) < 2 {
				_, _ = conn.Write([]byte("$-1\r\n"))
				continue
			}
			s.mu.Lock()
			val, ok := s.kv[args[1]]
			s.mu.Unlock()
			if !ok {
				_, _ = conn.Write([]byte("$-1\r\n"))
			} else {
				_, _ = fmt.Fprintf(conn, "$%d\r\n%s\r\n", len(val), val)
			}
		case "SET":
			if len(args) < 3 {
				_, _ = conn.Write([]byte("-ERR wrong args\r\n"))
				continue
			}
			var ttl time.Duration
			for i := 3; i+1 < len(args); i++ {
				opt := strings.ToUpper(args[i])
				n, _ := strconv.ParseInt(args[i+1], 10, 64)
				switch opt {
				case "PX":
					ttl = time.Duration(n) * time.Millisecond
				case "EX":
					ttl = time.Duration(n) * time.Second
				}
			}
			s.mu.Lock()
			s.kv[args[1]] = []byte(args[2])
			s.sets = append(s.sets, fakeSetCommand{Key: args[1], TTL: ttl})
			s.mu.Unlock()
			_, _ = conn.Write([]byte("+OK\r\n"))
		default:
			_, _ = conn.Write([]byte("+OK\r\n"))
		}
	}
}

func readRESPArray(r *bufio.Reader) ([]string, error) {
	line, err := r.ReadString('\n')
	if err != nil {
		return nil, err
	}
	line = strings.TrimRight(line, "\r\n")
	if !strings.HasPrefix(line, "*") {
		return nil, io.EOF
	}
	count, err := strconv.Atoi(line[1:])
	if err != nil || count < 0 {
		return nil, io.EOF
	}
	out := make([]string, 0, count)
	for range count {
		lenLine, err := r.ReadString('\n')
		if err != nil {
			return nil, err
		}
		lenLine = strings.TrimRight(lenLine, "\r\n")
		if !strings.HasPrefix(lenLine, "$") {
			return nil, io.EOF
		}
		n, err := strconv.Atoi(lenLine[1:])
		if err != nil || n < 0 {
			return nil, io.EOF
		}
		buf := make([]byte, n+2)
		if _, err := io.ReadFull(r, buf); err != nil {
			return nil, err
		}
		out = append(out, string(buf[:n]))
	}
	return out, nil
}

func TestRedisCatalogStore_ExplicitTTLsKeysAndL1Fallback(t *testing.T) {
	srv := startMinimalRESPServer(t)
	rdb := redis.NewClient(&redis.Options{
		Addr:     srv.addr(),
		Protocol: 2,
	})
	t.Cleanup(func() { _ = rdb.Close() })

	store := repository.NewRedisCatalogStore(rdb)

	store.SetAnimeDetail(428735, &domain.AnimeDetail{
		Anime: domain.AnimeSummary{BgmID: 428735, TitleCn: "葬送的芙莉莲", Rank: 1},
	}, repository.AnimeDetailCacheTTL)
	store.SetSearch(":科幻:20", []domain.AnimeSummary{{BgmID: 1, Rank: 12}}, repository.SearchCacheTTL)
	store.SetRelations(428735, []domain.RelatedSubject{{BgmID: 99, Kind: "music", Relation: "原声集"}}, repository.RelationsCacheTTL)
	store.SetCharacters(428735, []domain.AnimeCharacter{{ID: 7, Name: "芙莉莲", Relation: "主角"}}, repository.CharactersCacheTTL)

	// Guard against accidental TTL=0 writes (must coerce to positive explicit TTL)
	store.SetRelations(428736, []domain.RelatedSubject{}, 0)
	store.SetCharacters(428736, []domain.AnimeCharacter{}, 0)

	srv.mu.Lock()
	sets := append([]fakeSetCommand(nil), srv.sets...)
	srv.mu.Unlock()

	expected := map[string]time.Duration{
		"ks:catalog:detail:v2:428735":   repository.AnimeDetailCacheTTL,
		"ks:catalog:search::科幻:20":      repository.SearchCacheTTL,
		"ks:catalog:relations:428735":   24 * time.Hour,
		"ks:catalog:characters:428735":  24 * time.Hour,
		"ks:catalog:relations:428736":   24 * time.Hour,
		"ks:catalog:characters:428736":  24 * time.Hour,
	}
	seen := make(map[string]time.Duration, len(sets))
	for _, cmd := range sets {
		if cmd.TTL <= 0 {
			t.Fatalf("Redis key %q written with non-positive TTL %v", cmd.Key, cmd.TTL)
		}
		if strings.Contains(cmd.Key, "search:search:") {
			t.Fatalf("double search prefix detected: %q", cmd.Key)
		}
		seen[cmd.Key] = cmd.TTL
	}
	for k, wantTTL := range expected {
		gotTTL, ok := seen[k]
		if !ok {
			t.Fatalf("expected Redis SET for key %q, got keys %v", k, seen)
		}
		if gotTTL != wantTTL {
			t.Fatalf("key %q TTL mismatch: want %v, got %v", k, wantTTL, gotTTL)
		}
	}

	// Simulate Redis outage -> must gracefully fall back to L1 memory store
	srv.mu.Lock()
	srv.down = true
	srv.mu.Unlock()

	if rels, fresh, exists := store.GetRelations(428735); !exists || !fresh || len(rels) != 1 || rels[0].Kind != "music" {
		t.Fatalf("expected L1 fallback for relations, got exists=%v fresh=%v items=%+v", exists, fresh, rels)
	}
	if chars, fresh, exists := store.GetCharacters(428735); !exists || !fresh || len(chars) != 1 || chars[0].Name != "芙莉莲" {
		t.Fatalf("expected L1 fallback for characters, got exists=%v fresh=%v items=%+v", exists, fresh, chars)
	}
}

type fakeDatasetProvider struct {
	detailCalls int
}

func (f *fakeDatasetProvider) FetchCalendar(_ context.Context) ([]domain.CalendarDay, error) {
	return nil, domain.ErrUpstreamUnavailable
}
func (f *fakeDatasetProvider) FetchAnimeDetail(_ context.Context, bgmID int64) (*domain.AnimeDetail, error) {
	f.detailCalls++
	return &domain.AnimeDetail{
		Anime:   domain.AnimeSummary{BgmID: bgmID, Title: "Fallback Dataset", TitleCn: "Fallback Dataset", Rank: 0},
		Summary: "dataset fallback",
	}, nil
}
func (f *fakeDatasetProvider) SearchAnimes(_ context.Context, _ string, _ int) ([]domain.AnimeSummary, error) {
	return []domain.AnimeSummary{{BgmID: 100, Title: "Dataset", TitleCn: "Dataset", Rank: 0}}, nil
}

func TestBangumiMetadataAndMultiProviderRouting(t *testing.T) {
	var mu sync.Mutex
	var capturedSearchPayload map[string]any
	var capturedUA string

	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		capturedUA = r.Header.Get("User-Agent")
		mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/1001":
			_, _ = w.Write([]byte(`{"id":1001,"name":"Ranked","name_cn":"有排名番","date":"2026-01-01","rating":{"score":8.9,"total":5000,"rank":12},"tags":[{"name":"科幻","count":99}]}`))
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/1002":
			_, _ = w.Write([]byte(`{"id":1002,"name":"Indie","name_cn":"冷门无排名番","date":"2026-02-01","rating":{"score":7.1,"total":15,"rank":0},"tags":[{"name":"独立","count":3}]}`))
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/404":
			w.WriteHeader(http.StatusNotFound)
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/503":
			w.WriteHeader(http.StatusServiceUnavailable)
		case r.Method == http.MethodGet && r.URL.Path == "/v0/episodes":
			_, _ = w.Write([]byte(`{"total":1,"data":[{"id":1,"type":0,"sort":1,"ep":1,"name":"EP1","name_cn":"第1话"}]}`))
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/1001/subjects":
			_, _ = w.Write([]byte(`[
				{"id":2001,"type":2,"name":"Sequel","name_cn":"续作","relation":"续集","images":{"large":"https://lain.bgm.tv/pic/a.jpg"}},
				{"id":3001,"type":3,"name":"OST 1","name_cn":"原声带","relation":"原声集","images":{"common":"https://lain.bgm.tv/pic/b.jpg"}},
				{"id":4001,"type":1,"name":"Manga","name_cn":"原作漫画","relation":"书籍"}
			]`))
		case r.Method == http.MethodGet && r.URL.Path == "/v0/subjects/1001/characters":
			chars := make([]map[string]any, 0, 35)
			for i := 1; i <= 20; i++ {
				chars = append(chars, map[string]any{"id": i, "name": fmt.Sprintf("路人%d", i), "relation": "客串"})
			}
			for i := 21; i <= 32; i++ {
				chars = append(chars, map[string]any{"id": i, "name": fmt.Sprintf("配角%d", i), "relation": "配角"})
			}
			chars = append(chars, map[string]any{
				"id": 99, "name": "核心主角", "relation": "主角",
				"actors": []map[string]any{{"id": 1, "name": "种崎敦美"}},
			})
			_ = json.NewEncoder(w).Encode(chars)
		case r.Method == http.MethodPost && r.URL.Path == "/v0/search/subjects":
			var payload map[string]any
			_ = json.NewDecoder(r.Body).Decode(&payload)
			mu.Lock()
			capturedSearchPayload = payload
			mu.Unlock()
			_, _ = w.Write([]byte(`{"total":1,"data":[{"id":555,"name":"SciFi","name_cn":"科幻名作","rank":28,"rating":{"score":8.6,"total":4200}}]}`))
		case r.Method == http.MethodGet && r.URL.Path == "/calendar":
			_, _ = w.Write([]byte(`[{"weekday":{"id":1,"cn":"星期一"},"items":[{"id":777,"name":"Cal","name_cn":"日历番","rank":45,"rating":{"score":8.0,"total":100}}]}]`))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(ts.Close)

	bgm := repository.NewBangumiClient(ts.URL, "", ts.Client())
	dataset := &fakeDatasetProvider{}
	// Production default order: dataset BEFORE bangumi
	multi := repository.NewMultiCatalogProvider(dataset, bgm)

	// 1. Detail with rank prioritizes BangumiClient over dataset
	d1, err := multi.FetchAnimeDetail(context.Background(), 1001)
	if err != nil || d1.Anime.Rank != 12 || d1.Anime.TitleCn != "有排名番" || dataset.detailCalls != 0 {
		t.Fatalf("expected Bangumi detail rank=12 with 0 dataset calls, got d=%+v err=%v calls=%d", d1, err, dataset.detailCalls)
	}

	// 2. Indie anime with rank==0 must NOT fall back to dataset
	d2, err := multi.FetchAnimeDetail(context.Background(), 1002)
	if err != nil || d2.Anime.Rank != 0 || d2.Anime.TitleCn != "冷门无排名番" || dataset.detailCalls != 0 {
		t.Fatalf("rank==0 indie anime must stay on BangumiClient, got d=%+v err=%v calls=%d", d2, err, dataset.detailCalls)
	}

	// 3. 404 must NOT fall back to dataset
	if _, err := multi.FetchAnimeDetail(context.Background(), 404); !errors.Is(err, domain.ErrNotFound) || dataset.detailCalls != 0 {
		t.Fatalf("404 must propagate ErrNotFound without dataset fallback, got err=%v calls=%d", err, dataset.detailCalls)
	}

	// 4. 503 upstream failure falls back to dataset
	d503, err := multi.FetchAnimeDetail(context.Background(), 503)
	if err != nil || d503.Summary != "dataset fallback" || dataset.detailCalls != 1 {
		t.Fatalf("503 should fall back to dataset, got d=%+v err=%v calls=%d", d503, err, dataset.detailCalls)
	}

	// 5. Tag search POST body must NOT inject "日本" or rank filter and must pass compliant UA
	tagItems, err := multi.SearchAnimesByTag(context.Background(), "", "科幻", 20)
	if err != nil || len(tagItems) != 1 || tagItems[0].Rank != 28 {
		t.Fatalf("expected top-level rank=28 from tag search, got items=%+v err=%v", tagItems, err)
	}
	mu.Lock()
	gotUA := capturedUA
	gotPayload := capturedSearchPayload
	mu.Unlock()
	if !strings.Contains(strings.ToLower(gotUA), "kirastream") {
		t.Fatalf("expected compliant kirastream User-Agent, got %q", gotUA)
	}
	filter, _ := gotPayload["filter"].(map[string]any)
	if _, hasRank := filter["rank"]; hasRank {
		t.Fatalf("tag search must NOT inject rank filter: %+v", filter)
	}
	rawTags, _ := json.Marshal(filter["tag"])
	if string(rawTags) != `["科幻"]` {
		t.Fatalf("tag search filter.tag must be exactly [\"科幻\"] without \"日本\", got %s", rawTags)
	}

	// 6. Relations filters strictly to anime (type=2) and music (type=3)
	rels, err := multi.FetchRelations(context.Background(), 1001)
	if err != nil || len(rels) != 2 || rels[0].Kind != "anime" || rels[1].Kind != "music" {
		t.Fatalf("expected 2 relations (anime, music), got rels=%+v err=%v", rels, err)
	}

	// 7. Characters prioritizes 主角 > 配角 > 客串, caps at 30, and keeps serialized JSON bounded
	chars, err := multi.FetchCharacters(context.Background(), 1001)
	if err != nil || len(chars) != 30 || chars[0].Name != "核心主角" || chars[0].CvName != "种崎敦美" || chars[1].Relation != "配角" {
		t.Fatalf("expected 30 prioritized characters with 主角 first, got len=%d first=%+v err=%v", len(chars), chars[0], err)
	}
	rawChars, _ := json.Marshal(chars)
	if len(rawChars) > 32*1024 {
		t.Fatalf("characters payload unexpectedly large: %d bytes", len(rawChars))
	}

	// 8. Calendar parses rank on bgmCalendarSubject
	cal, err := bgm.FetchCalendar(context.Background())
	if err != nil || len(cal) != 1 || cal[0].Items[0].Rank != 45 {
		t.Fatalf("expected calendar rank=45, got cal=%+v err=%v", cal, err)
	}
}

func TestBangumiClient_FetchAnimeDetailFetchesSubjectAndEpisodesConcurrently(t *testing.T) {
	// Barrier proves /v0/subjects/{id} and /v0/episodes page 0 are in-flight simultaneously.
	arrived := make(chan string, 2)
	release := make(chan struct{})
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v0/subjects/2001":
			arrived <- "subject"
			<-release
			_, _ = w.Write([]byte(`{"id":2001,"name":"Parallel","name_cn":"并行详情番","date":"2026-01-01","rating":{"score":8.8,"total":500,"rank":15}}`))
		case "/v0/episodes":
			arrived <- "episodes"
			<-release
			_, _ = w.Write([]byte(`{"total":2,"data":[{"id":1,"type":0,"sort":1,"ep":1,"name":"EP1","name_cn":"第1话"},{"id":2,"type":0,"sort":2,"ep":2,"name":"EP2","name_cn":"第2话"}]}`))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(ts.Close)

	go func() {
		<-arrived
		<-arrived
		close(release)
	}()

	bgm := repository.NewBangumiClient(ts.URL, "", ts.Client())
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	detail, err := bgm.FetchAnimeDetail(ctx, 2001)
	if err != nil {
		t.Fatalf("concurrent FetchAnimeDetail failed: %v", err)
	}
	if detail.Anime.Rank != 15 || len(detail.Episodes) != 2 {
		t.Fatalf("unexpected detail: rank=%d episodes=%d", detail.Anime.Rank, len(detail.Episodes))
	}
}

func TestBangumiClient_DefaultTransportUsesShortLivedHTTP1Pool(t *testing.T) {
	tr := repository.NewDefaultBangumiTransport()
	if tr.ForceAttemptHTTP2 {
		t.Fatalf("expected ForceAttemptHTTP2=false to prevent cross-border HTTP/2 head-of-line stalls")
	}
	if tr.TLSNextProto == nil || len(tr.TLSNextProto) != 0 {
		t.Fatalf("expected non-nil empty TLSNextProto to strictly disable HTTP/2 ALPN")
	}
	if tr.DisableKeepAlives {
		t.Fatalf("expected short-lived HTTP/1.1 keep-alive pool instead of DisableKeepAlives=true")
	}
	if tr.IdleConnTimeout != 15*time.Second {
		t.Fatalf("expected IdleConnTimeout=15s (shorter than Cloudflare edge), got %v", tr.IdleConnTimeout)
	}
	if tr.ResponseHeaderTimeout != 4500*time.Millisecond {
		t.Fatalf("expected ResponseHeaderTimeout=4.5s, got %v", tr.ResponseHeaderTimeout)
	}
}

func TestBangumiClient_MultiUpstreamFailoverAndConcurrencyLimit(t *testing.T) {
	primary := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusBadGateway)
	}))
	t.Cleanup(primary.Close)

	var mu sync.Mutex
	inFlight := 0
	maxInFlight := 0
	secondary := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		inFlight++
		if inFlight > maxInFlight {
			maxInFlight = inFlight
		}
		mu.Unlock()
		time.Sleep(40 * time.Millisecond)
		mu.Lock()
		inFlight--
		mu.Unlock()
		_, _ = w.Write([]byte(`[{"id":77,"type":2,"name":"Backup","name_cn":"备用线路番","relation":"续集"}]`))
	}))
	t.Cleanup(secondary.Close)

	// 1. Primary 502 fails over to comma-separated secondary upstream
	bgm := repository.NewBangumiClient(primary.URL+" , "+secondary.URL, "", secondary.Client())
	rels, err := bgm.FetchRelations(context.Background(), 999)
	if err != nil || len(rels) != 1 || rels[0].TitleCn != "备用线路番" {
		t.Fatalf("expected failover to secondary upstream, got rels=%+v err=%v", rels, err)
	}

	// 2. Burst of 4 concurrent requests is throttled to max 2 in-flight upstream calls
	single := repository.NewBangumiClient(secondary.URL, "", secondary.Client())
	var wg sync.WaitGroup
	errs := make(chan error, 4)
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func(id int64) {
			defer wg.Done()
			_, e := single.FetchRelations(context.Background(), id)
			errs <- e
		}(int64(100 + i))
	}
	wg.Wait()
	close(errs)
	for e := range errs {
		if e != nil {
			t.Fatalf("unexpected concurrent fetch error: %v", e)
		}
	}
	mu.Lock()
	peak := maxInFlight
	mu.Unlock()
	if peak > 2 {
		t.Fatalf("expected max concurrency <= 2, observed %d", peak)
	}
}

func TestBangumiClient_RetriesTransientTimeoutAnd502WithoutRetrying404(t *testing.T) {
	var mu sync.Mutex
	counts := map[string]int{}
	var lastSearchBody string

	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		counts[r.URL.Path]++
		n := counts[r.URL.Path]
		mu.Unlock()

		switch r.URL.Path {
		case "/v0/subjects/3001/subjects":
			if n == 1 {
				// Simulate stalled proxy headers exceeding short client timeout
				time.Sleep(250 * time.Millisecond)
				return
			}
			_, _ = w.Write([]byte(`[{"id":9001,"type":2,"name":"Seq","name_cn":"续作","relation":"续集"}]`))
		case "/v0/subjects/3001/characters":
			if n == 1 {
				w.WriteHeader(http.StatusBadGateway)
				return
			}
			_, _ = w.Write([]byte(`[{"id":1,"name":"主角A","relation":"主角"}]`))
		case "/v0/search/subjects":
			raw, _ := io.ReadAll(r.Body)
			if n == 1 {
				w.WriteHeader(522) // Cloudflare connection timed out
				return
			}
			mu.Lock()
			lastSearchBody = string(raw)
			mu.Unlock()
			_, _ = w.Write([]byte(`{"total":1,"data":[{"id":701,"name":"Orig","name_cn":"原创番","rank":10}]}`))
		case "/v0/subjects/404/subjects":
			w.WriteHeader(http.StatusNotFound)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(ts.Close)

	shortClient := &http.Client{Timeout: 100 * time.Millisecond}
	bgm := repository.NewBangumiClient(ts.URL, "", shortClient)

	rels, err := bgm.FetchRelations(context.Background(), 3001)
	if err != nil || len(rels) != 1 || rels[0].BgmID != 9001 {
		t.Fatalf("expected FetchRelations retry after timeout to succeed, got rels=%+v err=%v", rels, err)
	}
	chars, err := bgm.FetchCharacters(context.Background(), 3001)
	if err != nil || len(chars) != 1 || chars[0].Name != "主角A" {
		t.Fatalf("expected FetchCharacters retry after 502 to succeed, got chars=%+v err=%v", chars, err)
	}
	items, err := bgm.SearchAnimesByTag(context.Background(), "", "原创", 5)
	if err != nil || len(items) != 1 || items[0].BgmID != 701 {
		t.Fatalf("expected SearchAnimesByTag POST retry after 522 to succeed, got items=%+v err=%v", items, err)
	}
	mu.Lock()
	bodySeen := lastSearchBody
	notFoundCount := counts["/v0/subjects/404/subjects"]
	mu.Unlock()
	if !strings.Contains(bodySeen, "原创") {
		t.Fatalf("expected POST JSON body preserved on retry, got %q", bodySeen)
	}

	if _, err := bgm.FetchRelations(context.Background(), 404); !errors.Is(err, domain.ErrNotFound) {
		t.Fatalf("expected ErrNotFound on 404, got %v", err)
	}
	mu.Lock()
	notFoundCount = counts["/v0/subjects/404/subjects"]
	mu.Unlock()
	if notFoundCount != 1 {
		t.Fatalf("expected 404 NOT to be retried, got %d calls", notFoundCount)
	}
}
