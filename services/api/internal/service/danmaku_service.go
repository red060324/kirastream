package service

import (
	"fmt"
	"regexp"
	"strings"
	"unicode/utf8"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
)

var hexColorPattern = regexp.MustCompile(`^#[0-9A-Fa-f]{6}$`)

// DanmakuStore defines the narrow persistence contract for danmakus.
type DanmakuStore interface {
	Insert(item domain.DanmakuItem) domain.DanmakuItem
	ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem
	ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap
}

// DanmakuBroadcaster publishes newly accepted danmakus to real-time episode rooms.
type DanmakuBroadcaster interface {
	BroadcastDanmaku(item domain.DanmakuItem)
}

type DanmakuService struct {
	store       DanmakuStore
	filter      *acfilter.Matcher
	broadcaster DanmakuBroadcaster
}

func NewDanmakuService(store DanmakuStore, filter *acfilter.Matcher, broadcaster DanmakuBroadcaster) *DanmakuService {
	return &DanmakuService{
		store:       store,
		filter:      filter,
		broadcaster: broadcaster,
	}
}

func (s *DanmakuService) Send(input domain.SendDanmakuInput) (domain.DanmakuItem, error) {
	if input.EpisodeID <= 0 {
		return domain.DanmakuItem{}, fmt.Errorf("%w: episodeId must be positive", domain.ErrInvalidParam)
	}
	if input.TimeMs < 0 {
		return domain.DanmakuItem{}, fmt.Errorf("%w: timeMs must be non-negative", domain.ErrInvalidParam)
	}

	content := strings.TrimSpace(input.Content)
	length := utf8.RuneCountInString(content)
	if length == 0 || length > domain.MaxDanmakuContentRunes {
		return domain.DanmakuItem{}, fmt.Errorf("%w: content length must be 1..%d runes", domain.ErrInvalidParam, domain.MaxDanmakuContentRunes)
	}

	mode := input.Mode
	if mode == 0 {
		mode = domain.DanmakuModeScroll
	}
	if !mode.Valid() {
		return domain.DanmakuItem{}, fmt.Errorf("%w: invalid danmaku mode", domain.ErrInvalidParam)
	}

	color := strings.TrimSpace(input.Color)
	if color == "" {
		color = "#FFFFFF"
	} else if !hexColorPattern.MatchString(color) {
		return domain.DanmakuItem{}, fmt.Errorf("%w: color must be #RRGGBB", domain.ErrInvalidParam)
	}

	sender := strings.TrimSpace(input.SenderName)
	if sender == "" {
		sender = "匿名漫迷"
	}

	if s.filter != nil {
		content = s.filter.Mask(content)
	}

	saved := s.store.Insert(domain.DanmakuItem{
		EpisodeID:  input.EpisodeID,
		TimeMs:     input.TimeMs,
		Mode:       mode,
		Color:      strings.ToUpper(color),
		Content:    content,
		SenderName: sender,
	})

	if s.broadcaster != nil {
		s.broadcaster.BroadcastDanmaku(saved)
	}
	return saved, nil
}

func (s *DanmakuService) ListBucket(episodeID int64, bucket int) ([]domain.DanmakuItem, error) {
	if episodeID <= 0 || bucket < 0 {
		return nil, fmt.Errorf("%w: invalid episodeId or bucket", domain.ErrInvalidParam)
	}
	return s.store.ListByBucket(episodeID, bucket), nil
}

func (s *DanmakuService) GetHeatmap(episodeID int64, durationSec int) (domain.DanmakuHeatmap, error) {
	if episodeID <= 0 {
		return domain.DanmakuHeatmap{}, fmt.Errorf("%w: episodeId must be positive", domain.ErrInvalidParam)
	}
	return s.store.ComputeHeatmap(episodeID, durationSec), nil
}
