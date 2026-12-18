package repository

import (
	"regexp"
	"strconv"
	"strings"
	"unicode"

	"github.com/red060324/kirastream/services/api/internal/domain"
)

var numberPrefix = regexp.MustCompile(`(?i)^\s*(?:第\s*|ep\.?\s*|#)?([0-9]+(?:\.[0-9]+)?)(?:\s*[话話集]|[ :：_-]+|$)`)
var extraPrefix = regexp.MustCompile(`(?i)^(?:SP|OVA|OAD|特别篇|特別篇|番外)`)

func plainTitle(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			return unicode.ToLower(r)
		}
		return -1
	}, s)
}

// Prefer a unique title across merged seasons. Conflicting numbers are ambiguous.
func matchExternalEpisode(t domain.EpisodeItem, list []domain.ExternalDanmakuEpisode) int64 {
	var byName, byNumber []int64
	for _, e := range list {
		label := strings.TrimSpace(e.EpisodeTitle)
		extra := extraPrefix.MatchString(label)
		if extra != (t.EpisodeType != 0) {
			continue
		}
		label = extraPrefix.ReplaceAllString(label, "")
		m := numberPrefix.FindStringSubmatch(label)
		title := plainTitle(numberPrefix.ReplaceAllString(label, ""))
		if title != "" && (title == plainTitle(t.Title) || title == plainTitle(t.TitleCn)) {
			byName = append(byName, e.EpisodeID)
		}
		if m == nil || extra {
			continue
		}
		num, err := strconv.ParseFloat(m[1], 64)
		if err == nil && num > 0 && (num == t.EpNumber || num == t.SortNumber) {
			byNumber = append(byNumber, e.EpisodeID)
		}
	}
	if len(byName) == 1 {
		return byName[0]
	}
	if len(byName) == 0 && len(byNumber) == 1 {
		return byNumber[0]
	}
	return 0
}
