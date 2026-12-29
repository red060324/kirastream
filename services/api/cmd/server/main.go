package main

import (
	"context"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
	"github.com/redis/go-redis/v9"
)

const serverVersion = "1.5.11"

func buildCatalogProvider() (service.UpstreamCatalogProvider, *repository.BangumiDatasetProvider) {
	orderRaw := os.Getenv("KIRASTREAM_CATALOG_ORDER")
	if strings.TrimSpace(orderRaw) == "" {
		orderRaw = "bangumi_dataset,bangumi,anilist"
	}

	bgmClient := repository.NewBangumiClient(
		os.Getenv("KIRASTREAM_BANGUMI_BASE_URL"),
		os.Getenv("KIRASTREAM_BANGUMI_UA"),
		nil,
	)
	aniListProvider := repository.NewAniListProvider("", nil)
	datasetProvider := repository.NewBangumiDatasetProvider(
		os.Getenv("KIRASTREAM_BANGUMI_DATA_URL"),
		nil,
		aniListProvider,
	)

	providers := make([]repository.CatalogProvider, 0, 3)
	for _, token := range strings.Split(orderRaw, ",") {
		switch strings.ToLower(strings.TrimSpace(token)) {
		case "bangumi_dataset", "dataset":
			providers = append(providers, datasetProvider)
		case "bangumi":
			providers = append(providers, bgmClient)
		case "anilist":
			providers = append(providers, aniListProvider)
		}
	}
	if len(providers) == 0 {
		providers = append(providers, datasetProvider, bgmClient, aniListProvider)
	}
	return repository.NewMultiCatalogProvider(providers...), datasetProvider
}

func main() {
	addr := os.Getenv("KIRASTREAM_API_ADDR")
	if addr == "" {
		addr = ":8080"
	}
	dataDir := os.Getenv("KIRASTREAM_DATA_DIR")
	dbURL := strings.TrimSpace(os.Getenv("KIRASTREAM_DATABASE_URL"))
	redisURL := strings.TrimSpace(os.Getenv("KIRASTREAM_REDIS_URL"))

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	// Optional PostgreSQL pool
	var pgPool *pgxpool.Pool
	if dbURL != "" {
		poolCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
		pool, err := pgxpool.New(poolCtx, dbURL)
		if err == nil {
			if pingErr := pool.Ping(poolCtx); pingErr != nil {
				log.Printf("[kirastream-api] PostgreSQL ping failed (%v), falling back to memory store", pingErr)
				pool.Close()
			} else {
				pgPool = pool
				log.Printf("[kirastream-api] PostgreSQL connected cleanly")
			}
		} else {
			log.Printf("[kirastream-api] PostgreSQL init failed (%v), falling back to memory store", err)
		}
		cancel()
	}
	if pgPool != nil {
		defer pgPool.Close()
	}

	// Optional Redis client
	var rdb *redis.Client
	if redisURL != "" {
		if opt, err := redis.ParseURL(redisURL); err == nil {
			client := redis.NewClient(opt)
			pingCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
			if pingErr := client.Ping(pingCtx).Err(); pingErr != nil {
				log.Printf("[kirastream-api] Redis ping failed (%v), falling back to local cache", pingErr)
				_ = client.Close()
			} else {
				rdb = client
				log.Printf("[kirastream-api] Redis connected cleanly")
			}
			cancel()
		} else {
			log.Printf("[kirastream-api] invalid REDIS_URL (%v), falling back to local cache", err)
		}
	}
	if rdb != nil {
		defer func() { _ = rdb.Close() }()
	}

	// Catalog domain (Bangumi Dataset + Bangumi API + AniList fallback chain + Redis L2 / Memory L1 cache)
	catalogUpstream, datasetProvider := buildCatalogProvider()
	var catalogStore service.CatalogCacheStore = repository.NewMemoryCatalogStore()
	if rdb != nil {
		catalogStore = repository.NewRedisCatalogStore(rdb)
	}
	catalogSvc := service.NewCatalogService(catalogUpstream, catalogStore)
	catalogHandler := transport.NewCatalogHandler(catalogSvc)

	// Warm up bangumi-data dataset asynchronously so first calendar/search request is instant
	go func() {
		warmCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
		defer cancel()
		if _, err := datasetProvider.FetchCalendar(warmCtx); err != nil {
			log.Printf("[kirastream-api] bangumi-data warmup warning: %v", err)
		} else {
			log.Printf("[kirastream-api] bangumi-data Chinese catalog warmed up")
		}
	}()

	// Self-hosted Danmaku domain (Bilibili / DPlayer style Redis ZSET hot layer + async batch PostgreSQL archive)
	var danmakuStore service.DanmakuStore
	var memDanmakuStore *repository.MemoryDanmakuStore
	var redisDanmakuStore *repository.RedisZSetDanmakuStore
	if pgPool != nil && rdb != nil {
		pgStore := repository.NewPgDanmakuStore(pgPool)
		redisDanmakuStore = repository.NewRedisZSetDanmakuStore(
			repository.NewGoRedisZSetCache(rdb),
			pgStore,
		)
		danmakuStore = redisDanmakuStore
		log.Printf("[kirastream-api] Danmaku store active: Redis ZSET hot layer + async batch PostgreSQL archive")
	} else if pgPool != nil {
		danmakuStore = repository.NewPgDanmakuStore(pgPool)
	} else {
		memDanmakuStore = repository.NewMemoryDanmakuStore()
		if dataDir != "" {
			if err := memDanmakuStore.LoadFromFile(filepath.Join(dataDir, "danmakus.json")); err != nil {
				log.Printf("[kirastream-api] load danmaku snapshot warning: %v", err)
			}
		}
		danmakuStore = memDanmakuStore
	}
	danmakuHub := transport.NewDanmakuHub()
	bannedWords := []string{"剧透狗", "菠菜网站", "代练广告", "微商加群", "诈骗链接"}
	danmakuSvc := service.NewDanmakuServiceWithWords(danmakuStore, bannedWords, danmakuHub)
	dandanClient := repository.NewDanDanPlayClient(
		os.Getenv("KIRASTREAM_DANDAN_BASE_URL"),
		os.Getenv("KIRASTREAM_DANDAN_APP_ID"),
		os.Getenv("KIRASTREAM_DANDAN_APP_SECRET"),
		rdb,
		nil,
	)
	if dandanClient.Enabled() {
		dandanClient.LookupDetail = catalogSvc.GetAnimeDetail
		danmakuSvc.SetExternalProvider(dandanClient)
		log.Printf("[kirastream-api] DanDanPlay OpenAPI multi-source danmaku enabled (BiliBili + Gamer + DanDanPlay)")
	}
	danmakuHandler := transport.NewDanmakuHandler(danmakuSvc, danmakuHub)

	// Cross-device Sync & 16MB Fingerprint domain + Admin Governance
	adminToken := os.Getenv("KIRASTREAM_ADMIN_TOKEN")
	var syncStore transport.SyncStore
	var memSyncStore *repository.MemorySyncStore
	if pgPool != nil {
		syncStore = repository.NewPgSyncStore(pgPool)
	} else {
		memSyncStore = repository.NewMemorySyncStore()
		if dataDir != "" {
			if err := memSyncStore.LoadFromFile(filepath.Join(dataDir, "sync.json")); err != nil {
				log.Printf("[kirastream-api] load sync snapshot warning: %v", err)
			}
		}
		syncStore = memSyncStore
	}
	syncHandler := transport.NewSyncHandler(syncStore)
	adminHandler := transport.NewAdminHandler(
		serverVersion,
		adminToken,
		danmakuHub,
		danmakuSvc,
		syncStore,
	)

	// Hybrid RAG + Alibaba Cloud Bailian Semantic Search domain
	dashscopeKey := strings.TrimSpace(os.Getenv("KIRASTREAM_DASHSCOPE_API_KEY"))
	dashscopeEndpoint := strings.TrimSpace(os.Getenv("KIRASTREAM_DASHSCOPE_BASE_URL"))
	if dashscopeEndpoint == "" {
		dashscopeEndpoint = rag.DefaultDashScopeBaseURL
	}
	var embedder rag.Embedder = rag.NewLocalHashedEmbedder()
	if embURL := strings.TrimSpace(os.Getenv("KIRASTREAM_EMBEDDING_URL")); embURL != "" {
		embKey := strings.TrimSpace(os.Getenv("KIRASTREAM_EMBEDDING_KEY"))
		if embKey == "" {
			embKey = dashscopeKey
		}
		embedder = rag.NewOpenAICompatibleEmbedder(
			embURL,
			embKey,
			os.Getenv("KIRASTREAM_EMBEDDING_MODEL"),
		)
	} else if dashscopeKey != "" {
		embedder = rag.NewOpenAICompatibleEmbedder(
			dashscopeEndpoint,
			dashscopeKey,
			os.Getenv("KIRASTREAM_EMBEDDING_MODEL"),
		)
	}
	var vectorStore rag.VectorStore
	if pgPool != nil {
		vectorStore = repository.NewPgVectorStore(pgPool)
	}
	hybridIndex := rag.NewHybridIndexWithStore(embedder, vectorStore)
	idxMode, idxModel, idxCount, _ := hybridIndex.Status()
	log.Printf("[kirastream-api] Vector index ready (mode=%s model=%s count=%d)", idxMode, idxModel, idxCount)

	var bailianRec *rag.BailianRecommender
	if dashscopeKey != "" {
		bailianRec = rag.NewBailianRecommender(
			dashscopeEndpoint,
			dashscopeKey,
			os.Getenv("KIRASTREAM_LLM_MODEL"),
			hybridIndex,
			catalogSvc,
			nil,
		)
		if rdb != nil {
			bailianRec.SetCache(repository.NewRedisRecommendCache(rdb))
			log.Printf("[kirastream-api] Alibaba Cloud Bailian AI Recommender enabled (model=%s cache=redis)", bailianRec.ModelName())
		} else {
			log.Printf("[kirastream-api] Alibaba Cloud Bailian AI Recommender enabled (model=%s cache=memory)", bailianRec.ModelName())
		}
	}
	aiSvc := service.NewAiService(hybridIndex, bailianRec)
	aiHandler := transport.NewAiHandler(aiSvc, adminToken)

	var wpStore transport.WatchPartyStore
	if rdb != nil {
		wpStore = repository.NewRedisWatchPartyStore(rdb)
		log.Printf("[kirastream-api] WatchParty room persistence active (Redis + 5m empty grace window)")
	}
	watchPartyHub := transport.NewWatchPartyHub(wpStore)
	imageProxyHandler := transport.NewImageProxyHandler(os.Getenv("KIRASTREAM_IMAGE_PROXY_URL"), nil)
	if dataDir != "" {
		cacheMaxBytes := int64(transport.DefaultImageCacheMaxBytes)
		if rawMax := strings.TrimSpace(os.Getenv("KIRASTREAM_IMAGE_CACHE_MAX_BYTES")); rawMax != "" {
			if parsed, err := strconv.ParseInt(rawMax, 10, 64); err == nil && parsed >= 0 {
				cacheMaxBytes = parsed
			}
		}
		cacheTTL := transport.DefaultImageCacheTTL
		if rawTTL := strings.TrimSpace(os.Getenv("KIRASTREAM_IMAGE_CACHE_TTL")); rawTTL != "" {
			if d, err := time.ParseDuration(rawTTL); err == nil && d > 0 {
				cacheTTL = d
			} else if secs, err := strconv.ParseInt(rawTTL, 10, 64); err == nil && secs > 0 {
				cacheTTL = time.Duration(secs) * time.Second
			}
		}
		if imgCache := transport.NewImageDiskCache(filepath.Join(dataDir, "img-cache"), cacheMaxBytes, cacheTTL); imgCache != nil {
			imageProxyHandler.WithDiskCache(imgCache)
			log.Printf("[kirastream-api] Cover image disk cache enabled (dir=%s maxBytes=%d ttl=%s)", filepath.Join(dataDir, "img-cache"), cacheMaxBytes, cacheTTL)
		}
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", transport.NewHealthHandler(serverVersion))
	switch os.Getenv("KIRASTREAM_OTA_MODE") {
	case "", "env":
		mux.HandleFunc("/api/v1/app/version", transport.NewAppVersionHandler(
			os.Getenv("KIRASTREAM_LATEST_APP_VERSION"), os.Getenv("KIRASTREAM_RELEASE_URL")))
	case "live":
		version := service.NewOTAService(repository.OTAFiles{
			Records: "/run/kirastream-ota/state", Data: "/run/kirastream-ota/snapshots", Owner: 0,
		})
		mux.HandleFunc("/api/v1/app/version", transport.NewLiveAppVersionHandler(version.Current))
	default:
		log.Fatal("[ota] invalid metadata mode")
	}
	catalogHandler.RegisterRoutes(mux)
	danmakuHandler.RegisterRoutes(mux)
	syncHandler.RegisterRoutes(mux)
	adminHandler.RegisterRoutes(mux)
	aiHandler.RegisterRoutes(mux)
	watchPartyHub.RegisterRoutes(mux)
	imageProxyHandler.RegisterRoutes(mux)

	rateLimiter := transport.NewIPRateLimiter(15, 30)
	srv := &http.Server{
		Addr:              addr,
		Handler:           transport.WithAccessLog(mux, transport.WithCORS(rateLimiter.Middleware(mux)), log.New(os.Stderr, "", 0)),
		ReadHeaderTimeout: 5 * time.Second,
	}

	// Periodic snapshot flush when running in memory-only mode with KIRASTREAM_DATA_DIR
	if dataDir != "" && memDanmakuStore != nil && memSyncStore != nil {
		go func() {
			ticker := time.NewTicker(60 * time.Second)
			defer ticker.Stop()
			for {
				select {
				case <-ticker.C:
					_ = memDanmakuStore.SaveToFile(filepath.Join(dataDir, "danmakus.json"))
					_ = memSyncStore.SaveToFile(filepath.Join(dataDir, "sync.json"))
				case <-ctx.Done():
					return
				}
			}
		}()
	}

	go func() {
		log.Printf("[kirastream-api] v%s listening on %s (pg=%v redis=%v)", serverVersion, addr, pgPool != nil, rdb != nil)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("[kirastream-api] server failed: %v", err)
		}
	}()

	<-ctx.Done()
	log.Printf("[kirastream-api] shutting down gracefully...")
	danmakuHub.Close()
	watchPartyHub.Close()
	if redisDanmakuStore != nil {
		redisDanmakuStore.Close()
	}
	if dataDir != "" && memDanmakuStore != nil && memSyncStore != nil {
		_ = memDanmakuStore.SaveToFile(filepath.Join(dataDir, "danmakus.json"))
		_ = memSyncStore.SaveToFile(filepath.Join(dataDir, "sync.json"))
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("[kirastream-api] shutdown error: %v", err)
	}
}
