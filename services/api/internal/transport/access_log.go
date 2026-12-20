package transport

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"log"
	"net/http"
	"strings"
	"time"
)

// Access records contain only a server-generated ID and controlled values.
// Never log the raw request, body, URL, response text or upstream error.
type accessRecord struct {
	Time       time.Time `json:"time"`
	RequestID  string    `json:"request_id"`
	Method     string    `json:"method"`
	Route      string    `json:"route"`
	Status     int       `json:"status,omitempty"`
	DurationMS float64   `json:"duration_ms"`
	Outcome    string    `json:"outcome"`
	Code       string    `json:"code,omitempty"`
}

type accessWriter struct {
	http.ResponseWriter
	record      accessRecord
	logger      *log.Logger
	finished    bool
	writeFailed bool
}

func requestRoute(mux *http.ServeMux, r *http.Request) string {
	if r.Method == http.MethodOptions {
		return "preflight"
	}
	_, pattern := mux.Handler(r)
	// ServeMux can synthesize a path in redirects. Only method-qualified
	// registrations and the two exact unqualified endpoints are safe.
	if method, path, ok := strings.Cut(pattern, " "); ok && allowedMethod(method) != "OTHER" && strings.HasPrefix(path, "/") {
		return path
	}
	switch pattern {
	case "/healthz", "/api/v1/app/version":
		return pattern
	default:
		return "unmatched"
	}
}

func allowedMethod(m string) string {
	switch m {
	case "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS":
		return m
	default:
		return "OTHER"
	}
}

// WithAccessLog wraps the entire chain, including preflight and throttling.
func WithAccessLog(mux *http.ServeMux, next http.Handler, logger *log.Logger) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var id [16]byte
		_, _ = rand.Read(id[:])
		a := &accessWriter{ResponseWriter: w, logger: logger, record: accessRecord{
			Time: time.Now(), RequestID: hex.EncodeToString(id[:]), Method: allowedMethod(r.Method), Route: requestRoute(mux, r),
		}}
		returned := false
		defer func() {
			if a.finished {
				return
			}
			switch {
			case !returned || a.writeFailed:
				a.finish("aborted")
			case r.Context().Err() != nil:
				a.finish("cancelled")
			default:
				if a.record.Status == 0 {
					a.record.Status = http.StatusOK
				}
				a.finish("completed")
			}
		}()
		next.ServeHTTP(a.wrap(), r)
		returned = true
	})
}

func (w *accessWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }
func (w *accessWriter) access() *accessWriter       { return w }

func (w *accessWriter) WriteHeader(status int) {
	if w.record.Status == 0 && (status >= 200 || status == http.StatusSwitchingProtocols) {
		w.record.Status = status
	}
	w.ResponseWriter.WriteHeader(status)
}

func (w *accessWriter) Write(p []byte) (int, error) {
	if w.record.Status == 0 {
		w.record.Status = http.StatusOK
	}
	n, err := w.ResponseWriter.Write(p)
	if err != nil {
		w.writeFailed = true
	}
	return n, err
}

type flushAccess struct{ *accessWriter }

func (w flushAccess) Flush() {
	if w.record.Status == 0 {
		w.record.Status = http.StatusOK
	}
	w.ResponseWriter.(http.Flusher).Flush()
}

// Preserve optional capabilities. A successful Hijack alone does not mean
// that the WebSocket handshake was written successfully.
func (w *accessWriter) wrap() http.ResponseWriter {
	hj, canHijack := w.ResponseWriter.(http.Hijacker)
	_, canFlush := w.ResponseWriter.(http.Flusher)
	switch {
	case canHijack && canFlush:
		return struct {
			flushAccess
			http.Hijacker
		}{flushAccess{w}, hj}
	case canHijack:
		return struct {
			*accessWriter
			http.Hijacker
		}{w, hj}
	case canFlush:
		return flushAccess{w}
	default:
		return w
	}
}

func (w *accessWriter) finish(result string) {
	if w.finished {
		return
	}
	w.finished = true
	w.record.DurationMS = float64(time.Since(w.record.Time).Microseconds()) / 1000
	w.record.Outcome = result
	data, err := json.Marshal(w.record)
	if err == nil {
		w.logger.Print(string(data))
	}
}

type accessCarrier interface{ access() *accessWriter }

func logUpgrade(w http.ResponseWriter, err error) {
	carrier, ok := w.(accessCarrier)
	if !ok {
		return
	}
	a := carrier.access()
	if err != nil {
		a.finish("upgrade_failed")
		return
	}
	a.record.Status = http.StatusSwitchingProtocols
	a.finish("upgraded")
}

func logErrorCode(w http.ResponseWriter, code string) {
	carrier, ok := w.(accessCarrier)
	if !ok || carrier.access().record.Status != 0 {
		return
	}
	switch code {
	case "INVALID_PARAM", "NOT_FOUND", "UPSTREAM_UNAVAILABLE", "INTERNAL_ERROR", "RATE_LIMITED",
		"INVALID_IMAGE_PATH", "UPSTREAM_ERROR", "UNAVAILABLE", "WS_UNAVAILABLE", "UNAUTHORIZED", "VERSION_CONFLICT":
		carrier.access().record.Code = code
	}
}
