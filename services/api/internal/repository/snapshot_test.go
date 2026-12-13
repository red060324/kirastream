package repository_test

import (
	"path/filepath"
	"testing"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/repository"
)

func TestSnapshots_RoundTripPersistence(t *testing.T) {
	dir := t.TempDir()
	danmakuPath := filepath.Join(dir, "danmakus.json")
	syncPath := filepath.Join(dir, "sync.json")

	d1 := repository.NewMemoryDanmakuStore()
	d1.Insert(domain.DanmakuItem{EpisodeID: 9, TimeMs: 12000, Mode: domain.DanmakuModeScroll, Color: "#FFFFFF", Content: "持久化弹幕"})
	if err := d1.SaveToFile(danmakuPath); err != nil {
		t.Fatalf("save danmaku failed: %v", err)
	}

	d2 := repository.NewMemoryDanmakuStore()
	if err := d2.LoadFromFile(danmakuPath); err != nil {
		t.Fatalf("load danmaku failed: %v", err)
	}
	items := d2.ListByBucket(9, 0)
	if len(items) != 1 || items[0].Content != "持久化弹幕" {
		t.Fatalf("expected restored danmaku, got %+v", items)
	}

	s1 := repository.NewMemorySyncStore()
	if _, err := s1.UpsertProgress(domain.UpsertProgressInput{
		ProfileID: "ks_test", EpisodeID: 9, PositionMs: 32000, ExpectedVersion: 0,
	}); err != nil {
		t.Fatalf("upsert failed: %v", err)
	}
	if err := s1.SaveToFile(syncPath); err != nil {
		t.Fatalf("save sync failed: %v", err)
	}

	s2 := repository.NewMemorySyncStore()
	if err := s2.LoadFromFile(syncPath); err != nil {
		t.Fatalf("load sync failed: %v", err)
	}
	restored, err := s2.GetProgress("ks_test", 9)
	if err != nil || restored.PositionMs != 32000 || restored.Version != 1 {
		t.Fatalf("expected restored progress, got %+v err=%v", restored, err)
	}
}
