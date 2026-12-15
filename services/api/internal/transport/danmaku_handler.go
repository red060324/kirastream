package transport

import (
	"encoding/json"
	"net/http"
	"strconv"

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
	mux.HandleFunc("GET /api/v1/danmaku/{episodeId}", h.handleListBucket)
	mux.HandleFunc("POST /api/v1/danmaku/{episodeId}", h.handleSend)
	mux.HandleFunc("GET /api/v1/danmaku/{episodeId}/heatmap", h.handleHeatmap)
	mux.HandleFunc("GET /api/v1/ws/danmaku/{episodeId}", h.handleWS)
}

func (h *DanmakuHandler) handleListBucket(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	if allParam := r.URL.Query().Get("all"); allParam == "1" || allParam == "true" {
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

	items, err := h.uc.ListBucket(epID, bucket)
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
