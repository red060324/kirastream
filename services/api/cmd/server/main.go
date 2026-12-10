package main

import (
	"context"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
	"github.com/red060324/kirastream/services/api/internal/transport"
)

func main() {
	addr := os.Getenv("KIRASTREAM_API_ADDR")
	if addr == "" {
		addr = ":8080"
	}

	bgmClient := repository.NewBangumiClient(
		os.Getenv("KIRASTREAM_BANGUMI_BASE_URL"),
		os.Getenv("KIRASTREAM_BANGUMI_UA"),
		nil,
	)
	catalogStore := repository.NewMemoryCatalogStore()
	catalogSvc := service.NewCatalogService(bgmClient, catalogStore)
	catalogHandler := transport.NewCatalogHandler(catalogSvc)

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", transport.NewHealthHandler("0.1.0"))
	catalogHandler.RegisterRoutes(mux)

	srv := &http.Server{
		Addr:              addr,
		Handler:           transport.WithCORS(mux),
		ReadHeaderTimeout: 5 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	go func() {
		log.Printf("[kirastream-api] listening on %s", addr)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("[kirastream-api] server failed: %v", err)
		}
	}()

	<-ctx.Done()
	log.Printf("[kirastream-api] shutting down gracefully...")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("[kirastream-api] shutdown error: %v", err)
	}
}
