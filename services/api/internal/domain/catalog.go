package domain

import "errors"

var (
	// ErrNotFound indicates a requested catalog resource does not exist.
	ErrNotFound = errors.New("catalog resource not found")
	// ErrInvalidParam indicates caller-supplied parameters failed domain validation.
	ErrInvalidParam = errors.New("invalid parameter")
	// ErrUpstreamUnavailable indicates upstream metadata provider failed with no fallback.
	ErrUpstreamUnavailable = errors.New("upstream metadata provider unavailable")
)

type AnimeSummary struct {
	BgmID       int64   `json:"bgmId"`
	Title       string  `json:"title"`
	TitleCn     string  `json:"titleCn"`
	CoverURL    string  `json:"coverUrl"`
	AirWeekday  int     `json:"airWeekday"`
	AirDate     string  `json:"airDate"`
	Rating      float64 `json:"rating"`
	RatingCount int     `json:"ratingCount"`
	Rank        int     `json:"rank,omitempty"`
}

type RelatedSubject struct {
	BgmID    int64  `json:"bgmId"`
	Kind     string `json:"kind"` // "anime" | "music"
	Relation string `json:"relation"`
	Title    string `json:"title"`
	TitleCn  string `json:"titleCn"`
	CoverURL string `json:"coverUrl"`
}

type AnimeCharacter struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`
	Relation  string `json:"relation"`
	AvatarURL string `json:"avatarUrl"`
	CvName    string `json:"cvName"`
}

type CalendarDay struct {
	Weekday   int            `json:"weekday"`
	WeekdayCn string         `json:"weekdayCn"`
	Items     []AnimeSummary `json:"items"`
}

type EpisodeItem struct {
	SortNumber  float64 `json:"sortNumber,omitempty"`
	EpisodeType int     `json:"episodeType,omitempty"`
	BgmEpID     int64   `json:"bgmEpId"`
	EpNumber    float64 `json:"epNumber"`
	Title       string  `json:"title"`
	TitleCn     string  `json:"titleCn"`
	AirDate     string  `json:"airDate"`
	Duration    string  `json:"duration"`
}

type OfficialSiteLink struct {
	Site string `json:"site"`
	URL  string `json:"url"`
}

type AnimeDetail struct {
	Anime         AnimeSummary       `json:"anime"`
	Aliases       []string           `json:"aliases,omitempty"`
	Summary       string             `json:"summary"`
	Tags          []string           `json:"tags"`
	Episodes      []EpisodeItem      `json:"episodes"`
	OfficialSites []OfficialSiteLink `json:"officialSites"`
	DemoStreamURL string             `json:"demoStreamUrl"`
}
