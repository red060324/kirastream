package transport

import (
	"encoding/json"
	"net/http"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
	"github.com/red060324/kirastream/services/api/internal/service"
)

type FilterWordsResponse struct {
	Words []string `json:"words"`
	Count int      `json:"count"`
}

type filterWordRequest struct {
	Word string `json:"word"`
}

type AdminHandler struct {
	version    string
	adminToken string
	hub        *DanmakuHub
	danmakuSvc *service.DanmakuService
	syncStore  *repository.MemorySyncStore
}

func NewAdminHandler(
	version string,
	adminToken string,
	hub *DanmakuHub,
	danmakuSvc *service.DanmakuService,
	syncStore *repository.MemorySyncStore,
) *AdminHandler {
	return &AdminHandler{
		version:    version,
		adminToken: adminToken,
		hub:        hub,
		danmakuSvc: danmakuSvc,
		syncStore:  syncStore,
	}
}

func (h *AdminHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/admin/overview", h.withAuth(h.handleOverview))
	mux.HandleFunc("GET /api/v1/admin/filter/words", h.withAuth(h.handleListWords))
	mux.HandleFunc("POST /api/v1/admin/filter/words", h.withAuth(h.handleAddWord))
	mux.HandleFunc("DELETE /api/v1/admin/filter/words", h.withAuth(h.handleRemoveWord))
}

func (h *AdminHandler) withAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if h.adminToken != "" && r.Header.Get("X-Admin-Token") != h.adminToken {
			writeJSON(w, http.StatusUnauthorized, ErrorResponse{
				Code:    "UNAUTHORIZED",
				Message: "missing or invalid X-Admin-Token",
			})
			return
		}
		next(w, r)
	}
}

func (h *AdminHandler) handleOverview(w http.ResponseWriter, _ *http.Request) {
	rooms, conns := h.hub.Stats()
	progressCount, fpCount := h.syncStore.Counts()
	words := h.danmakuSvc.ListFilterWords()
	writeJSON(w, http.StatusOK, domain.AdminOverview{
		ActiveRooms:          rooms,
		OnlineConnections:    conns,
		TotalDanmakus:        h.danmakuSvc.TotalCount(),
		FilterWordCount:      len(words),
		TrackedProgressCount: progressCount,
		FingerprintCount:     fpCount,
		ServerVersion:        h.version,
	})
}

func (h *AdminHandler) handleListWords(w http.ResponseWriter, _ *http.Request) {
	words := h.danmakuSvc.ListFilterWords()
	writeJSON(w, http.StatusOK, FilterWordsResponse{
		Words: words,
		Count: len(words),
	})
}

func (h *AdminHandler) handleAddWord(w http.ResponseWriter, r *http.Request) {
	var req filterWordRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	words, err := h.danmakuSvc.AddFilterWord(req.Word)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, FilterWordsResponse{
		Words: words,
		Count: len(words),
	})
}

func (h *AdminHandler) handleRemoveWord(w http.ResponseWriter, r *http.Request) {
	word := r.URL.Query().Get("word")
	if word == "" {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "word query param required"})
		return
	}
	words := h.danmakuSvc.RemoveFilterWord(word)
	writeJSON(w, http.StatusOK, FilterWordsResponse{
		Words: words,
		Count: len(words),
	})
}
