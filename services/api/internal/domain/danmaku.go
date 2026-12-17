package domain

import "time"

const (
	// DanmakuBucketSizeMs shards episode danmakus into 3-minute buckets (180,000 ms).
	DanmakuBucketSizeMs = 180_000
	// DanmakuHeatmapWindowSec aggregates danmaku density per 5-second window.
	DanmakuHeatmapWindowSec = 5
	// MaxDanmakuContentRunes caps single danmaku length.
	MaxDanmakuContentRunes = 120
)

type DanmakuMode int

const (
	DanmakuModeScroll DanmakuMode = 1
	DanmakuModeTop    DanmakuMode = 2
	DanmakuModeBottom DanmakuMode = 3
)

func (m DanmakuMode) Valid() bool {
	return m == DanmakuModeScroll || m == DanmakuModeTop || m == DanmakuModeBottom
}

func TimeBucketForMs(timeMs int) int {
	if timeMs <= 0 {
		return 0
	}
	return timeMs / DanmakuBucketSizeMs
}

type DanmakuItem struct {
	ID         int64       `json:"id"`
	EpisodeID  int64       `json:"episodeId"`
	TimeMs     int         `json:"timeMs"`
	TimeBucket int         `json:"timeBucket"`
	Mode       DanmakuMode `json:"mode"`
	Color      string      `json:"color"`
	Content    string      `json:"content"`
	SenderName string      `json:"senderName"`
	Source     string      `json:"source,omitempty"`
	IsSpoiler  bool        `json:"isSpoiler"`
	CreatedAt  time.Time   `json:"createdAt"`
}

type ExternalDanmakuEpisode struct {
	EpisodeID    int64  `json:"episodeId"`
	EpisodeTitle string `json:"episodeTitle"`
}

type ExternalDanmakuAnime struct {
	AnimeID    int64                    `json:"animeId"`
	AnimeTitle string                   `json:"animeTitle"`
	TypeDesc   string                   `json:"typeDescription,omitempty"`
	Episodes   []ExternalDanmakuEpisode `json:"episodes"`
}

type SendDanmakuInput struct {
	EpisodeID  int64       `json:"-"`
	TimeMs     int         `json:"timeMs"`
	Mode       DanmakuMode `json:"mode"`
	Color      string      `json:"color"`
	Content    string      `json:"content"`
	SenderName string      `json:"senderName"`
}

type DanmakuHeatmap struct {
	EpisodeID int64 `json:"episodeId"`
	WindowSec int   `json:"windowSec"`
	MaxCount  int   `json:"maxCount"`
	Buckets   []int `json:"buckets"`
}
