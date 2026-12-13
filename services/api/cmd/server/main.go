package main

import (
	"context"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

const serverVersion = "1.0.0"

func main() {
	addr := os.Getenv("KIRASTREAM_API_ADDR")
	if addr == "" {
		addr = ":8080"
	}
	dataDir := os.Getenv("KIRASTREAM_DATA_DIR")

	// Catalog domain
	bgmClient := repository.NewBangumiClient(
		os.Getenv("KIRASTREAM_BANGUMI_BASE_URL"),
		os.Getenv("KIRASTREAM_BANGUMI_UA"),
		nil,
	)
	catalogStore := repository.NewMemoryCatalogStore()
	catalogSvc := service.NewCatalogService(bgmClient, catalogStore)
	catalogHandler := transport.NewCatalogHandler(catalogSvc)

	// Self-hosted Danmaku domain (Lock-free hot-reloadable AC filter + sharded store + WS Hub)
	danmakuStore := repository.NewMemoryDanmakuStore()
	if dataDir != "" {
		if err := danmakuStore.LoadFromFile(filepath.Join(dataDir, "danmakus.json")); err != nil {
			log.Printf("[kirastream-api] load danmaku snapshot warning: %v", err)
		}
	}
	danmakuHub := transport.NewDanmakuHub()
	bannedWords := []string{"剧透狗", "菠菜网站", "代练广告", "微商加群", "诈骗链接"}
	danmakuSvc := service.NewDanmakuServiceWithWords(danmakuStore, bannedWords, danmakuHub)
	danmakuHandler := transport.NewDanmakuHandler(danmakuSvc, danmakuHub)

	// Cross-device Sync & 16MB Fingerprint domain + Admin Governance
	adminToken := os.Getenv("KIRASTREAM_ADMIN_TOKEN")
	syncStore := repository.NewMemorySyncStore()
	if dataDir != "" {
		if err := syncStore.LoadFromFile(filepath.Join(dataDir, "sync.json")); err != nil {
			log.Printf("[kirastream-api] load sync snapshot warning: %v", err)
		}
	}
	syncHandler := transport.NewSyncHandler(syncStore)
	adminHandler := transport.NewAdminHandler(
		serverVersion,
		adminToken,
		danmakuHub,
		danmakuSvc,
		syncStore,
	)

	// Hybrid RAG Semantic Search domain
	var embedder rag.Embedder = rag.NewLocalHashedEmbedder()
	if embURL := os.Getenv("KIRASTREAM_EMBEDDING_URL"); embURL != "" {
		embedder = rag.NewOpenAICompatibleEmbedder(
			embURL,
			os.Getenv("KIRASTREAM_EMBEDDING_KEY"),
			os.Getenv("KIRASTREAM_EMBEDDING_MODEL"),
		)
	}
	aiSvc := service.NewAiService(rag.NewHybridIndex(embedder))
	aiHandler := transport.NewAiHandler(aiSvc, adminToken)

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", transport.NewHealthHandler(serverVersion))
	mux.HandleFunc("/api/v1/app/version", transport.NewAppVersionHandler(
		os.Getenv("KIRASTREAM_LATEST_APP_VERSION"),
		os.Getenv("KIRASTREAM_RELEASE_URL"),
	))
	catalogHandler.RegisterRoutes(mux)
	danmakuHandler.RegisterRoutes(mux)
	syncHandler.RegisterRoutes(mux)
	adminHandler.RegisterRoutes(mux)
	aiHandler.RegisterRoutes(mux)

	rateLimiter := transport.NewIPRateLimiter(15, 30)
	srv := &http.Server{
		Addr:              addr,
		Handler:           transport.WithCORS(rateLimiter.Middleware(mux)),
		ReadHeaderTimeout: 5 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	// Periodic snapshot flush every 60s when KIRASTREAM_DATA_DIR is enabled.
	if dataDir != "" {
		go func() {
			ticker := time.NewTicker(60 * time.Second)
			defer ticker.Stop()
			for {
				select {
				case <-ticker.C:
					_ = danmakuStore.SaveToFile(filepath.Join(dataDir, "danmakus.json"))
					_ = syncStore.SaveToFile(filepath.Join(dataDir, "sync.json"))
				case <-ctx.Done():
					return
				}
			}
		}()
	}

	go func() {
		log.Printf("[kirastream-api] v%s listening on %s (dataDir=%q)", serverVersion, addr, dataDir)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("[kirastream-api] server failed: %v", err)
		}
	}()

	<-ctx.Done()
	log.Printf("[kirastream-api] shutting down gracefully...")
	danmakuHub.Close()
	if dataDir != "" {
		_ = danmakuStore.SaveToFile(filepath.Join(dataDir, "danmakus.json"))
		_ = syncStore.SaveToFile(filepath.Join(dataDir, "sync.json"))
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("[kirastream-api] shutdown error: %v", err)
	}
}
