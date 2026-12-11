package transport

import (
	"encoding/json"
	"net/http"

	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
	"github.com/red060324/kirastream/services/api/internal/service"
)

type AiRecommendRequest struct {
	Query string `json:"query"`
	TopK  int    `json:"topK"`
}

type AiRecommendResponse struct {
	Query string             `json:"query"`
	Mode  string             `json:"mode"`
	Items []rag.RecommendHit `json:"items"`
}

type AiHandler struct {
	aiSvc      *service.AiService
	adminToken string
}

func NewAiHandler(aiSvc *service.AiService, adminToken string) *AiHandler {
	return &AiHandler{aiSvc: aiSvc, adminToken: adminToken}
}

func (h *AiHandler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("POST /api/v1/ai/recommend", h.handleRecommend)
	mux.HandleFunc("GET /api/v1/admin/ai/index-status", h.withAdminAuth(h.handleIndexStatus))
	mux.HandleFunc("POST /api/v1/admin/ai/reindex", h.withAdminAuth(h.handleReindex))
}

func (h *AiHandler) withAdminAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if h.adminToken != "" && r.Header.Get("X-Admin-Token") != h.adminToken {
			writeJSON(w, http.StatusUnauthorized, ErrorResponse{Code: "UNAUTHORIZED", Message: "invalid admin token"})
			return
		}
		next(w, r)
	}
}

func (h *AiHandler) handleRecommend(w http.ResponseWriter, r *http.Request) {
	var req AiRecommendRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	items, mode, err := h.aiSvc.Recommend(r.Context(), req.Query, req.TopK)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, AiRecommendResponse{
		Query: req.Query,
		Mode:  mode,
		Items: items,
	})
}

func (h *AiHandler) handleIndexStatus(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, h.aiSvc.IndexStatus())
}

func (h *AiHandler) handleReindex(w http.ResponseWriter, r *http.Request) {
	status, err := h.aiSvc.ReindexDefault(r.Context())
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, status)
}
