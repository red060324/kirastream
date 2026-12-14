package transport

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

// SyncStore abstracts watch-progress and 16MB fingerprint persistence (Memory or PostgreSQL).
type SyncStore interface {
	GetProgress(profileID string, episodeID int64) (domain.WatchProgress, error)
	UpsertProgress(in domain.UpsertProgressInput) (domain.WatchProgress, error)
	ListHistory(profileID string, limit int) []domain.WatchProgress
	PutFingerprint(fp domain.FileFingerprint) (domain.FileFingerprint, error)
	GetFingerprint(rawHash string) (domain.FileFingerprint, error)
	Counts() (progressCount, fingerprintCount int)
}

type WatchHistoryResponse struct {
	ProfileID string                 `json:"profileId"`
	Items     []domain.WatchProgress `json:"items"`
}

type ProgressConflictResponse struct {
	Code    string               `json:"code"`
	Message string               `json:"message"`
	Latest  domain.WatchProgress `json:"latest"`
}

type SyncHandler struct {
	store SyncStore
}

func NewSyncHandler(store SyncStore) *SyncHandler {
	return &SyncHandler{store: store}
}

func (h *SyncHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/sync/progress/{episodeId}", h.handleGetProgress)
	mux.HandleFunc("PUT /api/v1/sync/progress/{episodeId}", h.handleUpsertProgress)
	mux.HandleFunc("GET /api/v1/sync/history", h.handleHistory)
	mux.HandleFunc("GET /api/v1/media/fingerprints/{hash}", h.handleGetFingerprint)
	mux.HandleFunc("PUT /api/v1/media/fingerprints/{hash}", h.handlePutFingerprint)
}

func (h *SyncHandler) handleGetProgress(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	profileID := r.URL.Query().Get("profileId")
	item, err := h.store.GetProgress(profileID, epID)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, item)
}

func (h *SyncHandler) handleUpsertProgress(w http.ResponseWriter, r *http.Request) {
	epID, ok := parsePositiveID(w, r.PathValue("episodeId"), "episodeId")
	if !ok {
		return
	}
	var in domain.UpsertProgressInput
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	in.EpisodeID = epID

	saved, err := h.store.UpsertProgress(in)
	if errors.Is(err, domain.ErrVersionConflict) {
		writeJSON(w, http.StatusConflict, ProgressConflictResponse{
			Code:    "VERSION_CONFLICT",
			Message: "optimistic lock conflict; refresh with latest server version",
			Latest:  saved,
		})
		return
	}
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, saved)
}

func (h *SyncHandler) handleHistory(w http.ResponseWriter, r *http.Request) {
	profileID := r.URL.Query().Get("profileId")
	if profileID == "" {
		profileID = "default"
	}
	limit := 30
	if raw := r.URL.Query().Get("limit"); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil {
			limit = parsed
		}
	}
	items := h.store.ListHistory(profileID, limit)
	writeJSON(w, http.StatusOK, WatchHistoryResponse{
		ProfileID: profileID,
		Items:     items,
	})
}

func (h *SyncHandler) handleGetFingerprint(w http.ResponseWriter, r *http.Request) {
	hash := r.PathValue("hash")
	fp, err := h.store.GetFingerprint(hash)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, fp)
}

func (h *SyncHandler) handlePutFingerprint(w http.ResponseWriter, r *http.Request) {
	hash := r.PathValue("hash")
	var fp domain.FileFingerprint
	if err := json.NewDecoder(r.Body).Decode(&fp); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	fp.FileHash16m = hash
	saved, err := h.store.PutFingerprint(fp)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, saved)
}
