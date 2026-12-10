package main

import (
	"log"
	"net/http"
	"os"
	"time"

	"github.com/red060324/kirastream/services/api/internal/transport"
)

func main() {
	addr := os.Getenv("KIRASTREAM_API_ADDR")
	if addr == "" {
		addr = ":8080"
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", transport.NewHealthHandler("0.1.0"))

	srv := &http.Server{
		Addr:              addr,
		Handler:           mux,
		ReadHeaderTimeout: 5 * time.Second,
	}

	log.Printf("[kirastream-api] listening on %s", addr)
	if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("[kirastream-api] server failed: %v", err)
	}
}
