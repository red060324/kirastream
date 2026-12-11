package repository

import (
	"fmt"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

var md5HexPattern = regexp.MustCompile(`^[0-9a-fA-F]{32}$`)

type progressKey struct {
	profileID string
	episodeID int64
}

// MemorySyncStore provides thread-safe optimistic-lock watch progress and 16MB fingerprint storage.
type MemorySyncStore struct {
	mu           sync.RWMutex
	progress     map[progressKey]domain.WatchProgress
	fingerprints map[string]domain.FileFingerprint
}

func NewMemorySyncStore() *MemorySyncStore {
	return &MemorySyncStore{
		progress:     make(map[progressKey]domain.WatchProgress),
		fingerprints: make(map[string]domain.FileFingerprint),
	}
}

func normalizeProfile(p string) string {
	trimmed := strings.TrimSpace(p)
	if trimmed == "" {
		return "default"
	}
	return trimmed
}

func (s *MemorySyncStore) GetProgress(profileID string, episodeID int64) (domain.WatchProgress, error) {
	if episodeID <= 0 {
		return domain.WatchProgress{}, fmt.Errorf("%w: episodeId must be positive", domain.ErrInvalidParam)
	}
	key := progressKey{profileID: normalizeProfile(profileID), episodeID: episodeID}

	s.mu.RLock()
	defer s.mu.RUnlock()
	item, ok := s.progress[key]
	if !ok {
		return domain.WatchProgress{}, domain.ErrNotFound
	}
	return item, nil
}

// UpsertProgress performs an optimistic-lock CAS update. On mismatch it returns
// the latest stored WatchProgress alongside domain.ErrVersionConflict.
func (s *MemorySyncStore) UpsertProgress(in domain.UpsertProgressInput) (domain.WatchProgress, error) {
	if in.EpisodeID <= 0 || in.PositionMs < 0 || in.DurationMs < 0 || in.ExpectedVersion < 0 {
		return domain.WatchProgress{}, fmt.Errorf("%w: invalid progress payload", domain.ErrInvalidParam)
	}
	profile := normalizeProfile(in.ProfileID)
	device := strings.TrimSpace(in.DeviceName)
	if device == "" {
		device = "unknown"
	}
	key := progressKey{profileID: profile, episodeID: in.EpisodeID}

	s.mu.Lock()
	defer s.mu.Unlock()

	curr, exists := s.progress[key]
	if exists && curr.Version != in.ExpectedVersion {
		return curr, domain.ErrVersionConflict
	}
	if !exists && in.ExpectedVersion != 0 {
		return domain.WatchProgress{}, domain.ErrVersionConflict
	}

	next := domain.WatchProgress{
		ProfileID:  profile,
		EpisodeID:  in.EpisodeID,
		PositionMs: in.PositionMs,
		DurationMs: in.DurationMs,
		DeviceName: device,
		Version:    curr.Version + 1,
		UpdatedAt:  time.Now().UTC(),
	}
	s.progress[key] = next
	return next, nil
}

func (s *MemorySyncStore) ListHistory(profileID string, limit int) []domain.WatchProgress {
	profile := normalizeProfile(profileID)
	if limit <= 0 || limit > 100 {
		limit = 30
	}

	s.mu.RLock()
	items := make([]domain.WatchProgress, 0)
	for k, v := range s.progress {
		if profile == "*" || k.profileID == profile {
			items = append(items, v)
		}
	}
	s.mu.RUnlock()

	sort.Slice(items, func(i, j int) bool {
		return items[i].UpdatedAt.After(items[j].UpdatedAt)
	})
	if len(items) > limit {
		items = items[:limit]
	}
	return items
}

func (s *MemorySyncStore) PutFingerprint(fp domain.FileFingerprint) (domain.FileFingerprint, error) {
	hash := strings.ToLower(strings.TrimSpace(fp.FileHash16m))
	if !md5HexPattern.MatchString(hash) || fp.EpisodeID <= 0 {
		return domain.FileFingerprint{}, fmt.Errorf("%w: invalid 32-hex MD5 hash or episodeId", domain.ErrInvalidParam)
	}
	fp.FileHash16m = hash
	fp.CreatedAt = time.Now().UTC()

	s.mu.Lock()
	s.fingerprints[hash] = fp
	s.mu.Unlock()
	return fp, nil
}

func (s *MemorySyncStore) GetFingerprint(rawHash string) (domain.FileFingerprint, error) {
	hash := strings.ToLower(strings.TrimSpace(rawHash))
	if !md5HexPattern.MatchString(hash) {
		return domain.FileFingerprint{}, fmt.Errorf("%w: invalid 32-hex MD5 hash", domain.ErrInvalidParam)
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	fp, ok := s.fingerprints[hash]
	if !ok {
		return domain.FileFingerprint{}, domain.ErrNotFound
	}
	return fp, nil
}

func (s *MemorySyncStore) Counts() (progressCount, fingerprintCount int) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return len(s.progress), len(s.fingerprints)
}
