package main

import (
	"context"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

func main() {
	addr := os.Getenv("KIRASTREAM_API_ADDR")
	if addr == "" {
		addr = ":8080"
	}

	// Catalog domain
	bgmClient := repository.NewBangumiClient(
		os.Getenv("KIRASTREAM_BANGUMI_BASE_URL"),
		os.Getenv("KIRASTREAM_BANGUMI_UA"),
		nil,
	)
	catalogStore := repository.NewMemoryCatalogStore()
	catalogSvc := service.NewCatalogService(bgmClient, catalogStore)
	catalogHandler := transport.NewCatalogHandler(catalogSvc)

	// Self-hosted Danmaku domain (AC-automaton filter + sharded store + WebSocket Hub)
	danmakuStore := repository.NewMemoryDanmakuStore()
	danmakuHub := transport.NewDanmakuHub()
	bannedWords := []string{"剧透狗", "菠菜网站", "代练广告", "微商加群", "诈骗链接"}
	danmakuSvc := service.NewDanmakuService(danmakuStore, acfilter.New(bannedWords), danmakuHub)
	danmakuHandler := transport.NewDanmakuHandler(danmakuSvc, danmakuHub)

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", transport.NewHealthHandler("0.2.0"))
	catalogHandler.RegisterRoutes(mux)
	danmakuHandler.RegisterRoutes(mux)

	srv := &http.Server{
		Addr:              addr,
		Handler:           transport.WithCORS(mux),
		ReadHeaderTimeout: 5 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	go func() {
		log.Printf("[kirastream-api] listening on %s (Catalog + Self-hosted Danmaku WS)", addr)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("[kirastream-api] server failed: %v", err)
		}
	}()

	<-ctx.Done()
	log.Printf("[kirastream-api] shutting down gracefully...")
	danmakuHub.Close()
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("[kirastream-api] shutdown error: %v", err)
	}
}
