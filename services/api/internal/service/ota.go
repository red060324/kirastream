package service

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"regexp"
	"strings"
	"sync"
	"unicode"
	"unicode/utf8"
)

// AppVersion is copied as a unit between the resolver and the HTTP layer.
type AppVersion struct {
	LatestVersion, MinSupportedVersion, DownloadURL, Changelog string
}

type OTAReader interface {
	State(context.Context) ([]byte, error)
	Pointer(context.Context) ([]byte, error)
	Snapshot(ctx context.Context, generation int64, recovery bool) ([]byte, error)
}

// Fields follow the host's canonical JSON order. The protected record is
// authoritative. The pointer is a consistency check, never a source of trust.
type otaIdentity struct {
	Digest     string `json:"digest"`
	Generation int64  `json:"generation"`
	SHA        string `json:"sha"`
	Tag        string `json:"tag"`
	Version    string `json:"version"`
}

type otaState struct {
	Confirmed otaIdentity  `json:"confirmed"`
	Format    int          `json:"format"`
	Pending   *otaIdentity `json:"pending"`
}

type otaSnapshot struct {
	Changelog           string `json:"changelog"`
	DownloadURL         string `json:"downloadUrl"`
	Format              int    `json:"format"`
	Generation          int64  `json:"generation"`
	LatestVersion       string `json:"latestVersion"`
	MinSupportedVersion string `json:"minSupportedVersion"`
	SHA                 string `json:"sha"`
	Tag                 string `json:"tag"`
}

var (
	ErrOTAUnavailable = errors.New("OTA metadata unavailable")
	otaVersion        = regexp.MustCompile(`^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$`)
	otaCommit         = regexp.MustCompile(`^[a-f0-9]{40}$`)
	otaDigest         = regexp.MustCompile(`^[a-f0-9]{64}$`)
)

func canonicalOTA(raw []byte, dst any) bool {
	if !utf8.Valid(raw) || json.Unmarshal(raw, dst) != nil {
		return false
	}
	// Re-encoding rejects duplicate, missing, mis-cased and unknown keys,
	// trailing content and invalid Unicode escapes (including lone surrogates).
	var b bytes.Buffer
	enc := json.NewEncoder(&b)
	enc.SetEscapeHTML(false)
	return enc.Encode(dst) == nil && bytes.Equal(raw, bytes.TrimSuffix(b.Bytes(), []byte{'\n'}))
}

func (id otaIdentity) valid() bool {
	return id.Generation > 0 && otaDigest.MatchString(id.Digest) &&
		otaCommit.MatchString(id.SHA) && otaVersion.MatchString(id.Version) &&
		(id.Tag == "v"+id.Version || id.Tag == "android-v"+id.Version)
}

// Both inputs are canonical decimal triples. Compare by digit count first
// to avoid machine integer overflow and lexical ordering of 1.8.9/1.8.10.
func newerOTA(a, b string) bool {
	parts := strings.Split(b, ".")
	for i, n := range strings.Split(a, ".") {
		if len(n) != len(parts[i]) {
			return len(n) > len(parts[i])
		}
		if n != parts[i] {
			return n > parts[i]
		}
	}
	return false
}

func (id otaIdentity) downloadURL() string {
	const base = "https://github.com/red060324/kirastream/releases/"
	if id.Tag == "v"+id.Version {
		return base + "tag/" + id.Tag
	}
	return base + "download/" + id.Tag + "/KiraStream-" + id.Tag + ".apk"
}

func (id otaIdentity) verify(raw []byte) (AppVersion, bool) {
	sum := sha256.Sum256(raw)
	var s otaSnapshot
	if hex.EncodeToString(sum[:]) != id.Digest || !canonicalOTA(raw, &s) ||
		s.Format != 1 || s.Generation != id.Generation || s.SHA != id.SHA || s.Tag != id.Tag ||
		s.LatestVersion != id.Version || s.MinSupportedVersion != "0.1.0" || s.DownloadURL != id.downloadURL() ||
		strings.TrimSpace(s.Changelog) == "" || utf8.RuneCountInString(s.Changelog) > 1200 ||
		strings.ContainsAny(s.Changelog, "'\"`$\\#") ||
		strings.IndexFunc(s.Changelog, func(r rune) bool { return !unicode.IsPrint(r) }) != -1 {
		return AppVersion{}, false
	}
	return AppVersion{s.LatestVersion, s.MinSupportedVersion, s.DownloadURL, s.Changelog}, true
}

type OTAService struct {
	files OTAReader
	mu    sync.Mutex
	// seen advances on observation, even when both copies of that generation
	// are broken. A late reader cannot subsequently restore an older cache.
	seen, cached otaIdentity
	value        AppVersion
}

func NewOTAService(files OTAReader) *OTAService {
	return &OTAService{files: files}
}

func (s *OTAService) readState(ctx context.Context) (otaIdentity, bool) {
	raw, err := s.files.State(ctx)
	var state otaState
	if err != nil || !canonicalOTA(raw, &state) || state.Format != 1 || !state.Confirmed.valid() {
		return otaIdentity{}, false
	}
	id := state.Confirmed
	if p := state.Pending; p != nil {
		if !p.valid() || p.Generation != id.Generation+1 || !newerOTA(p.Version, id.Version) {
			return otaIdentity{}, false
		}
		id = *p
	}
	return id, true
}

func (s *OTAService) acceptLocked(id otaIdentity) bool {
	if s.seen.Generation > 0 && s.seen != id &&
		(id.Generation <= s.seen.Generation || !newerOTA(id.Version, s.seen.Version)) {
		return false
	}
	s.seen = id
	return true
}

func (s *OTAService) resolve(ctx context.Context, id otaIdentity) (AppVersion, bool) {
	raw, err := s.files.Pointer(ctx)
	var pointer otaIdentity
	if err != nil || !canonicalOTA(raw, &pointer) || !pointer.valid() || pointer != id {
		// A pointer can lag the cutover, even after a restart. A pointer
		// ahead of a stable record, or different at the same generation,
		// cannot prove that either value is still safe.
		if pointer.valid() && (pointer.Generation >= id.Generation || !newerOTA(id.Version, pointer.Version)) {
			return AppVersion{}, false
		}
		log.Print("[ota] pointer unavailable or behind, checking protected generation")
	}
	for _, recovery := range []bool{false, true} {
		raw, err = s.files.Snapshot(ctx, id.Generation, recovery)
		if err == nil {
			if val, ok := id.verify(raw); ok {
				if recovery {
					log.Print("[ota] using verified recovery copy")
				}
				return val, true
			}
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cached == id {
		log.Print("[ota] using verified in-memory copy")
		return s.value, true
	}
	return AppVersion{}, false
}

// Current checks the protected identity twice, even on a cache hit. A
// cutover during I/O discards the late value and resolves the newer record.
func (s *OTAService) Current(ctx context.Context) (AppVersion, error) {
	id, ok := s.readState(ctx)
	var val AppVersion
	var valid bool
	if ok {
		s.mu.Lock()
		fresh := s.acceptLocked(id)
		s.mu.Unlock()
		if fresh {
			val, valid = s.resolve(ctx, id)
		}
	}
	// Serialize the final small state read with cache publication. Otherwise
	// another goroutine may observe the next generation between these steps.
	s.mu.Lock()
	last, ok := s.readState(ctx)
	if !ok || !s.acceptLocked(last) {
		s.mu.Unlock()
		return AppVersion{}, ErrOTAUnavailable
	}
	if last != id {
		s.mu.Unlock()
		val, valid = s.resolve(ctx, last)
		s.mu.Lock()
	}
	defer s.mu.Unlock()
	if s.seen != last && s.cached == s.seen && ctx.Err() == nil {
		return s.value, nil
	}
	if !valid || ctx.Err() != nil || s.seen != last {
		return AppVersion{}, ErrOTAUnavailable
	}
	s.cached, s.value = last, val
	return val, nil
}
