package transport

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

type CatalogUsecase interface {
	GetCalendar(ctx context.Context) ([]domain.CalendarDay, bool, error)
	GetSeasonCalendar(ctx context.Context, year, season int) ([]domain.CalendarDay, bool, error)
	GetPopular(ctx context.Context, sortMode, tag string, limit, offset int) ([]domain.AnimeSummary, error)
	SyncCalendar(ctx context.Context) (int, time.Time, error)
	GetAnimeDetail(ctx context.Context, bgmID int64) (*domain.AnimeDetail, error)
	GetAnimeRelations(ctx context.Context, bgmID int64) ([]domain.RelatedSubject, error)
	GetAnimeCharacters(ctx context.Context, bgmID int64) ([]domain.AnimeCharacter, error)
	SearchAnimesWithTag(ctx context.Context, rawQuery, rawTag string, limit int) ([]domain.AnimeSummary, error)
}

type PopularResponse struct {
	Sort    string                `json:"sort"`
	Tag     string                `json:"tag"`
	Items   []domain.AnimeSummary `json:"items"`
	Limit   int                   `json:"limit"`
	Offset  int                   `json:"offset"`
	HasMore bool                  `json:"hasMore"`
}

type ErrorResponse struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type CalendarResponse struct {
	Days   []domain.CalendarDay `json:"days"`
	Source string               `json:"source"`
	Cached bool                 `json:"cached"`
}

type SearchResponse struct {
	Query string                `json:"query"`
	Tag   string                `json:"tag,omitempty"`
	Items []domain.AnimeSummary `json:"items"`
	Total int                   `json:"total"`
}

type RelationsResponse struct {
	BgmID int64                   `json:"bgmId"`
	Items []domain.RelatedSubject `json:"items"`
}

type CharactersResponse struct {
	BgmID int64                   `json:"bgmId"`
	Items []domain.AnimeCharacter `json:"items"`
}

type SyncResponse struct {
	SyncedCount int    `json:"syncedCount"`
	SyncedAt    string `json:"syncedAt"`
}

type CatalogHandler struct {
	uc CatalogUsecase
}

func NewCatalogHandler(uc CatalogUsecase) *CatalogHandler {
	return &CatalogHandler{uc: uc}
}

func (h *CatalogHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/catalog/calendar", h.handleCalendar)
	mux.HandleFunc("GET /api/v1/catalog/popular", h.handlePopular)
	mux.HandleFunc("GET /api/v1/catalog/animes/{bgmId}", h.handleAnimeDetail)
	mux.HandleFunc("GET /api/v1/catalog/animes/{bgmId}/relations", h.handleAnimeRelations)
	mux.HandleFunc("GET /api/v1/catalog/animes/{bgmId}/characters", h.handleAnimeCharacters)
	mux.HandleFunc("GET /api/v1/catalog/search", h.handleSearch)
	mux.HandleFunc("POST /api/v1/catalog/sync", h.handleSync)
}

func (h *CatalogHandler) handleCalendar(w http.ResponseWriter, r *http.Request) {
	rawYear := r.URL.Query().Get("year")
	rawSeason := r.URL.Query().Get("season")
	if rawYear != "" && rawSeason != "" {
		year, errY := strconv.Atoi(rawYear)
		season, errS := strconv.Atoi(rawSeason)
		if errY != nil || errS != nil {
			writeJSON(w, http.StatusBadRequest, ErrorResponse{
				Code:    "INVALID_PARAM",
				Message: "year and season must be integers",
			})
			return
		}
		days, cached, err := h.uc.GetSeasonCalendar(r.Context(), year, season)
		if err != nil {
			writeDomainError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, CalendarResponse{
			Days:   days,
			Source: "bangumi_season",
			Cached: cached,
		})
		return
	}

	days, cached, err := h.uc.GetCalendar(r.Context())
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, CalendarResponse{
		Days:   days,
		Source: "bangumi",
		Cached: cached,
	})
}

func (h *CatalogHandler) handlePopular(w http.ResponseWriter, r *http.Request) {
	sortMode := r.URL.Query().Get("sort")
	if sortMode == "" {
		sortMode = "heat"
	}
	tag := r.URL.Query().Get("tag")
	limit := 20
	if rawLimit := r.URL.Query().Get("limit"); rawLimit != "" {
		if parsed, err := strconv.Atoi(rawLimit); err == nil && parsed > 0 {
			limit = parsed
		}
	}
	if limit > 20 {
		limit = 20
	}
	offset := 0
	if rawOffset := r.URL.Query().Get("offset"); rawOffset != "" {
		if parsed, err := strconv.Atoi(rawOffset); err == nil && parsed >= 0 {
			offset = parsed
		}
	}

	items, err := h.uc.GetPopular(r.Context(), sortMode, tag, limit, offset)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, PopularResponse{
		Sort:    sortMode,
		Tag:     tag,
		Items:   items,
		Limit:   limit,
		Offset:  offset,
		HasMore: len(items) >= limit,
	})
}

func (h *CatalogHandler) handleAnimeDetail(w http.ResponseWriter, r *http.Request) {
	rawID := r.PathValue("bgmId")
	bgmID, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || bgmID <= 0 {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{
			Code:    "INVALID_PARAM",
			Message: "bgmId must be a positive integer",
		})
		return
	}

	detail, err := h.uc.GetAnimeDetail(r.Context(), bgmID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

func (h *CatalogHandler) handleAnimeRelations(w http.ResponseWriter, r *http.Request) {
	rawID := r.PathValue("bgmId")
	bgmID, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || bgmID <= 0 {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{
			Code:    "INVALID_PARAM",
			Message: "bgmId must be a positive integer",
		})
		return
	}

	items, err := h.uc.GetAnimeRelations(r.Context(), bgmID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if items == nil {
		items = []domain.RelatedSubject{}
	}
	writeJSON(w, http.StatusOK, RelationsResponse{
		BgmID: bgmID,
		Items: items,
	})
}

func (h *CatalogHandler) handleAnimeCharacters(w http.ResponseWriter, r *http.Request) {
	rawID := r.PathValue("bgmId")
	bgmID, err := strconv.ParseInt(rawID, 10, 64)
	if err != nil || bgmID <= 0 {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{
			Code:    "INVALID_PARAM",
			Message: "bgmId must be a positive integer",
		})
		return
	}

	items, err := h.uc.GetAnimeCharacters(r.Context(), bgmID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if items == nil {
		items = []domain.AnimeCharacter{}
	}
	writeJSON(w, http.StatusOK, CharactersResponse{
		BgmID: bgmID,
		Items: items,
	})
}

func (h *CatalogHandler) handleSearch(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query().Get("q")
	tag := r.URL.Query().Get("tag")
	limit := 20
	if rawLimit := r.URL.Query().Get("limit"); rawLimit != "" {
		if parsed, err := strconv.Atoi(rawLimit); err == nil {
			limit = parsed
		}
	}

	items, err := h.uc.SearchAnimesWithTag(r.Context(), q, tag, limit)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	if items == nil {
		items = []domain.AnimeSummary{}
	}
	writeJSON(w, http.StatusOK, SearchResponse{
		Query: q,
		Tag:   tag,
		Items: items,
		Total: len(items),
	})
}

func (h *CatalogHandler) handleSync(w http.ResponseWriter, r *http.Request) {
	count, syncedAt, err := h.uc.SyncCalendar(r.Context())
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, SyncResponse{
		SyncedCount: count,
		SyncedAt:    syncedAt.Format(time.RFC3339),
	})
}

// WithCORS adds local desktop/admin/Vite-friendly CORS headers.
func WithCORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Admin-Token")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func writeDomainError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, domain.ErrInvalidParam):
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: err.Error()})
	case errors.Is(err, domain.ErrNotFound):
		writeJSON(w, http.StatusNotFound, ErrorResponse{Code: "NOT_FOUND", Message: err.Error()})
	case errors.Is(err, domain.ErrUpstreamUnavailable):
		writeJSON(w, http.StatusServiceUnavailable, ErrorResponse{Code: "UPSTREAM_UNAVAILABLE", Message: err.Error()})
	default:
		writeJSON(w, http.StatusInternalServerError, ErrorResponse{Code: "INTERNAL_ERROR", Message: "internal server error"})
	}
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	switch payloadErr := payload.(type) {
	case ErrorResponse:
		logErrorCode(w, payloadErr.Code)
	case ProgressConflictResponse:
		logErrorCode(w, payloadErr.Code)
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}
