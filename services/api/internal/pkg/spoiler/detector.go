package spoiler

import "strings"

var spoilerSignals = []string{
	"剧透",
	"漫画党",
	"原作党",
	"原著里",
	"小说后面",
	"后面会刀",
	"后面死了",
	"最后死了",
	"真凶是",
	"幕后黑手",
	"其实是反派",
	"spoiler",
}

// IsSpoiler runs L1 microsecond-level spoiler detection on danmaku text.
func IsSpoiler(text string) bool {
	lower := strings.ToLower(strings.TrimSpace(text))
	if lower == "" {
		return false
	}
	for _, sig := range spoilerSignals {
		if strings.Contains(lower, sig) {
			return true
		}
	}
	return false
}
