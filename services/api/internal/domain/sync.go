package domain

import (
	"errors"
	"time"
)

// ErrVersionConflict indicates an optimistic-lock CAS failure on watch_progress.
var ErrVersionConflict = errors.New("watch progress version conflict")

type WatchProgress struct {
	ProfileID  string    `json:"profileId"`
	EpisodeID  int64     `json:"episodeId"`
	PositionMs int64     `json:"positionMs"`
	DurationMs int64     `json:"durationMs"`
	DeviceName string    `json:"deviceName"`
	Version    int64     `json:"version"`
	UpdatedAt  time.Time `json:"updatedAt"`
}

type UpsertProgressInput struct {
	ProfileID       string `json:"profileId"`
	EpisodeID       int64  `json:"-"`
	PositionMs      int64  `json:"positionMs"`
	DurationMs      int64  `json:"durationMs"`
	DeviceName      string `json:"deviceName"`
	ExpectedVersion int64  `json:"expectedVersion"`
}

type FileFingerprint struct {
	FileHash16m string    `json:"fileHash16m"`
	FileSize    int64     `json:"fileSize"`
	EpisodeID   int64     `json:"episodeId"`
	TitleHint   string    `json:"titleHint"`
	CreatedAt   time.Time `json:"createdAt"`
}

type AdminOverview struct {
	ActiveRooms          int    `json:"activeRooms"`
	OnlineConnections    int    `json:"onlineConnections"`
	TotalDanmakus        int    `json:"totalDanmakus"`
	FilterWordCount      int    `json:"filterWordCount"`
	TrackedProgressCount int    `json:"trackedProgressCount"`
	FingerprintCount     int    `json:"fingerprintCount"`
	ServerVersion        string `json:"serverVersion"`
}
