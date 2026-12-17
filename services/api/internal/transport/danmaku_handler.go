package transport

import (
	"context"
	"encoding/json"
	"net/http"
	"strconv"
	"strings"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

type DanmakuUsecase interface {
	Send(input domain.SendDanmakuInput) (domain.DanmakuItem, error)
	ListBucket(episodeID int64, bucket int) ([]domain.DanmakuItem, error)
	GetHeatmap(episodeID int64, durationSec int) (domain.DanmakuHeatmap, error)
}

type fullEpisodeDanmakuUsecase interface {
	ListEpisode(episodeID int64) ([]domain.DanmakuItem, error)
}

type externalDanmakuUsecase interface {
	ListByExternalEpisode(ctx context.Context, episodeID int64, dandanEpisodeID int64, bucket int) ([]domain.DanmakuItem, error)
	SearchExternalAnimes(ctx context.Context, keyword string) ([]domain.ExternalDanmakuAnime, error)
	GetExternalAnimeEpisodes(ctx context.Context, animeID int64) (*domain.ExternalDanmakuAnime, error)
}

type DanmakuBucketResponse struct {
	EpisodeID    int64                `json:"episodeId"`
	Bucket       int                  `json:"bucket"`
	BucketSizeMs int                  `json:"bucketSizeMs"`
	Items        []domain.DanmakuItem `json:"items"`
}

type DanmakuHandler struct {
	uc  DanmakuUsecase
	hub *DanmakuHub
}

func NewDanmakuHandler(uc DanmakuUsecase, hub *DanmakuHub) *DanmakuHandler {
	return &DanmakuHandler{uc: uc, hub: hub}
}

func (h *DanmakuHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/danmaku-sources/search", h.handleExternalSearch)
	mux.HandleFunc("GET /api/v1/danmaku-sources/anime/{animeId}", h.handleExternalAnimeEpisodes)
	mux.HandleFunc("GET /api/v1/danmaku/{episodeId}", h.handleListBucket)
	mux.HandleFunc("POST /api/v1/danmaku/{episodeId}", h.handleSend)
	mux.HandleFunc("GET /api/v1/danmaku/{episodeId}/heatmap", h.handleHeatmap)
	mux.HandleFunc("GET /api/v1/ws/danmaku/{episodeId}", h.handleWS)
}

func (h *DanmakuHandler) handleExternalSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		writeJSON(w, http.StatusOK, map[string]any{"items": []domain.ExternalDanmakuAnime{}})
		return
	}
	extUC, ok := h.uc.(externalDanmakuUsecase)
	if !ok {
		writeJSON(w, http.StatusOK, map[string]any{"items": []domain.ExternalDanmakuAnime{}})
		return
	}
	items, err := extUC.SearchExternalAnimes(r.Context(), q)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"items": []domain.ExternalDanmakuAnime{}, "warning": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (h *DanmakuHandler) handleExternalAnimeEpisodes(w http.ResponseWriter, r *http.Request) {
	animeID, ok := parsePositiveID(w, r.PathValue("animeId"), "animeId")
	if !ok {
		return
	}
	extUC, ok := h.uc.(externalDanmakuUsecase)
	if !ok {
		writeJSON(w, http.StatusServiceUnavailable, ErrorResponse{Code: "UNAVAILABLE", Message: "external danmaku not enabled"})
		return
	}
	anime, err := extUC.GetExternalAnimeEpisodes(r.Context(), animeID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, anime)
}

func (h *DanmakuHandler) handleListBucket(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	var dandanEpID int64
	if rawExt := strings.TrimSpace(r.URL.Query().Get("dandanEpisodeId")); rawExt != "" {
		if parsed, err := strconv.ParseInt(rawExt, 10, 64); err == nil && parsed > 0 {
			dandanEpID = parsed
		}
	}
	if allParam := r.URL.Query().Get("all"); allParam == "1" || allParam == "true" {
		if dandanEpID > 0 {
			if extUC, ok := h.uc.(externalDanmakuUsecase); ok {
				items, err := extUC.ListByExternalEpisode(r.Context(), epID, dandanEpID, -1)
				if err != nil {
					writeDomainError(w, err)
					return
				}
				writeJSON(w, http.StatusOK, DanmakuBucketResponse{
					EpisodeID:    epID,
					Bucket:       -1,
					BucketSizeMs: domain.DanmakuBucketSizeMs,
					Items:        items,
				})
				return
			}
		}
		if fullUC, ok := h.uc.(fullEpisodeDanmakuUsecase); ok {
			items, err := fullUC.ListEpisode(epID)
			if err != nil {
				writeDomainError(w, err)
				return
			}
			writeJSON(w, http.StatusOK, DanmakuBucketResponse{
				EpisodeID:    epID,
				Bucket:       -1,
				BucketSizeMs: domain.DanmakuBucketSizeMs,
				Items:        items,
			})
			return
		}
	}
	bucket := 0
	if raw := r.URL.Query().Get("bucket"); raw != "" {
		parsed, err := strconv.Atoi(raw)
		if err != nil || parsed < 0 {
			writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "bucket must be a non-negative integer"})
			return
		}
		bucket = parsed
	}

	var (
		items []domain.DanmakuItem
		err   error
	)
	if dandanEpID > 0 {
		if extUC, ok := h.uc.(externalDanmakuUsecase); ok {
			items, err = extUC.ListByExternalEpisode(r.Context(), epID, dandanEpID, bucket)
		} else {
			items, err = h.uc.ListBucket(epID, bucket)
		}
	} else {
		items, err = h.uc.ListBucket(epID, bucket)
	}
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, DanmakuBucketResponse{
		EpisodeID:    epID,
		Bucket:       bucket,
		BucketSizeMs: domain.DanmakuBucketSizeMs,
		Items:        items,
	})
}

func (h *DanmakuHandler) handleSend(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	var input domain.SendDanmakuInput
	if err := json.NewDecoder(r.Body).Decode(&input); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	input.EpisodeID = epID

	saved, err := h.uc.Send(input)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, saved)
}

func (h *DanmakuHandler) handleHeatmap(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	durationSec := 1440
	if raw := r.URL.Query().Get("durationSec"); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil && parsed > 0 {
			durationSec = parsed
		}
	}
	hm, err := h.uc.GetHeatmap(epID, durationSec)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, hm)
}

func (h *DanmakuHandler) handleWS(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	if h.hub == nil {
		writeJSON(w, http.StatusServiceUnavailable, ErrorResponse{Code: "WS_UNAVAILABLE", Message: "danmaku hub unavailable"})
		return
	}
	h.hub.ServeWS(w, r, epID, func(input domain.SendDanmakuInput) {
		_, _ = h.uc.Send(input)
	})
}

func parsePositiveID(w http.ResponseWriter, raw, field string) (int64, bool) {
	id, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{
			Code:    "INVALID_PARAM",
			Message: field + " must be a positive integer",
		})
		return 0, false
	}
	return id, true
}
