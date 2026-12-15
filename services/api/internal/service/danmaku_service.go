package service

import (
	"fmt"
	"regexp"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"unicode/utf8"

	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
	"github.com/red060324/kirastream/services/api/internal/pkg/spoiler"
)

var hexColorPattern = regexp.MustCompile(`^#[0-9A-Fa-f]{6}$`)

// DanmakuStore defines the narrow persistence contract for danmakus.
type DanmakuStore interface {
	Insert(item domain.DanmakuItem) domain.DanmakuItem
	ListByBucket(episodeID int64, bucket int) []domain.DanmakuItem
	ComputeHeatmap(episodeID int64, durationSec int) domain.DanmakuHeatmap
	TotalCount() int
}

type episodeLister interface {
	ListEpisode(episodeID int64) []domain.DanmakuItem
}

// DanmakuBroadcaster publishes newly accepted danmakus to real-time episode rooms.
type DanmakuBroadcaster interface {
	BroadcastDanmaku(item domain.DanmakuItem)
}

type DanmakuService struct {
	store       DanmakuStore
	broadcaster DanmakuBroadcaster

	// Lock-free atomic pointer swap for hot-reloading AC-automaton banned word dictionaries.
	matcherPtr atomic.Pointer[acfilter.Matcher]
	wordsMu    sync.Mutex
	words      map[string]struct{}
}

func NewDanmakuService(store DanmakuStore, filter *acfilter.Matcher, broadcaster DanmakuBroadcaster) *DanmakuService {
	svc := &DanmakuService{
		store:       store,
		broadcaster: broadcaster,
		words:       make(map[string]struct{}),
	}
	if filter != nil {
		svc.matcherPtr.Store(filter)
	}
	return svc
}

// NewDanmakuServiceWithWords initializes DanmakuService with a managed hot-reloadable word list.
func NewDanmakuServiceWithWords(store DanmakuStore, initialWords []string, broadcaster DanmakuBroadcaster) *DanmakuService {
	svc := &DanmakuService{
		store:       store,
		broadcaster: broadcaster,
		words:       make(map[string]struct{}, len(initialWords)),
	}
	for _, w := range initialWords {
		if clean := strings.TrimSpace(strings.ToLower(w)); clean != "" {
			svc.words[clean] = struct{}{}
		}
	}
	svc.rebuildMatcherLocked()
	return svc
}

func (s *DanmakuService) rebuildMatcherLocked() {
	list := make([]string, 0, len(s.words))
	for w := range s.words {
		list = append(list, w)
	}
	s.matcherPtr.Store(acfilter.New(list))
}

func (s *DanmakuService) ListFilterWords() []string {
	s.wordsMu.Lock()
	defer s.wordsMu.Unlock()
	out := make([]string, 0, len(s.words))
	for w := range s.words {
		out = append(out, w)
	}
	sort.Strings(out)
	return out
}

func (s *DanmakuService) AddFilterWord(raw string) ([]string, error) {
	word := strings.TrimSpace(strings.ToLower(raw))
	if word == "" || utf8.RuneCountInString(word) > 32 {
		return nil, fmt.Errorf("%w: filter word must be 1..32 runes", domain.ErrInvalidParam)
	}
	s.wordsMu.Lock()
	defer s.wordsMu.Unlock()
	s.words[word] = struct{}{}
	s.rebuildMatcherLocked()
	out := make([]string, 0, len(s.words))
	for w := range s.words {
		out = append(out, w)
	}
	sort.Strings(out)
	return out, nil
}

func (s *DanmakuService) RemoveFilterWord(raw string) []string {
	word := strings.TrimSpace(strings.ToLower(raw))
	s.wordsMu.Lock()
	defer s.wordsMu.Unlock()
	delete(s.words, word)
	s.rebuildMatcherLocked()
	out := make([]string, 0, len(s.words))
	for w := range s.words {
		out = append(out, w)
	}
	sort.Strings(out)
	return out
}

func (s *DanmakuService) TotalCount() int {
	return s.store.TotalCount()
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

	isSpoiler := spoiler.IsSpoiler(content)

	if matcher := s.matcherPtr.Load(); matcher != nil {
		content = matcher.Mask(content)
	}

	saved := s.store.Insert(domain.DanmakuItem{
		EpisodeID:  input.EpisodeID,
		TimeMs:     input.TimeMs,
		Mode:       mode,
		Color:      strings.ToUpper(color),
		Content:    content,
		SenderName: sender,
		IsSpoiler:  isSpoiler,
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

func (s *DanmakuService) ListEpisode(episodeID int64) ([]domain.DanmakuItem, error) {
	if episodeID <= 0 {
		return nil, fmt.Errorf("%w: invalid episodeId", domain.ErrInvalidParam)
	}
	if el, ok := s.store.(episodeLister); ok {
		return el.ListEpisode(episodeID), nil
	}
	out := make([]domain.DanmakuItem, 0, 128)
	for b := 0; b < 16; b++ {
		out = append(out, s.store.ListByBucket(episodeID, b)...)
	}
	return out, nil
}

func (s *DanmakuService) GetHeatmap(episodeID int64, durationSec int) (domain.DanmakuHeatmap, error) {
	if episodeID <= 0 {
		return domain.DanmakuHeatmap{}, fmt.Errorf("%w: episodeId must be positive", domain.ErrInvalidParam)
	}
	return s.store.ComputeHeatmap(episodeID, durationSec), nil
}
