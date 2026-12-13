package repository

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

// SaveJSONAtomic writes payload to a sibling temp file and atomically renames it
// into place so crashes never leave half-written JSON snapshots.
func SaveJSONAtomic(path string, payload any) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	raw, err := json.MarshalIndent(payload, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// LoadJSON reads a JSON snapshot if present; missing files return nil without error.
func LoadJSON(path string, out any) error {
	raw, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return nil
		}
		return err
	}
	if len(raw) == 0 {
		return nil
	}
	return json.Unmarshal(raw, out)
}

type danmakuSnapshot struct {
	Items []domain.DanmakuItem `json:"items"`
}

func (s *MemoryDanmakuStore) SaveToFile(path string) error {
	s.mu.RLock()
	var all []domain.DanmakuItem
	for _, buckets := range s.episodes {
		for _, items := range buckets {
			all = append(all, items...)
		}
	}
	s.mu.RUnlock()
	return SaveJSONAtomic(path, danmakuSnapshot{Items: all})
}

func (s *MemoryDanmakuStore) LoadFromFile(path string) error {
	var snap danmakuSnapshot
	if err := LoadJSON(path, &snap); err != nil {
		return err
	}
	for _, item := range snap.Items {
		s.Insert(item)
	}
	return nil
}

type syncSnapshot struct {
	Progress     []domain.WatchProgress   `json:"progress"`
	Fingerprints []domain.FileFingerprint `json:"fingerprints"`
}

func (s *MemorySyncStore) SaveToFile(path string) error {
	s.mu.RLock()
	snap := syncSnapshot{
		Progress:     make([]domain.WatchProgress, 0, len(s.progress)),
		Fingerprints: make([]domain.FileFingerprint, 0, len(s.fingerprints)),
	}
	for _, v := range s.progress {
		snap.Progress = append(snap.Progress, v)
	}
	for _, v := range s.fingerprints {
		snap.Fingerprints = append(snap.Fingerprints, v)
	}
	s.mu.RUnlock()
	return SaveJSONAtomic(path, snap)
}

func (s *MemorySyncStore) LoadFromFile(path string) error {
	var snap syncSnapshot
	if err := LoadJSON(path, &snap); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, p := range snap.Progress {
		s.progress[progressKey{profileID: normalizeProfile(p.ProfileID), episodeID: p.EpisodeID}] = p
	}
	for _, fp := range snap.Fingerprints {
		s.fingerprints[fp.FileHash16m] = fp
	}
	return nil
}
