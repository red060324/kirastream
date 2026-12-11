package acfilter

import "strings"

type node struct {
	children map[rune]*node
	fail     *node
	matchLen int
}

// Matcher implements a read-only concurrency-safe Aho-Corasick automaton
// over Unicode runes for O(n) multi-pattern keyword filtering.
type Matcher struct {
	root *node
}

// New constructs an immutable AC automaton from a list of banned words.
func New(words []string) *Matcher {
	root := &node{children: make(map[rune]*node)}

	for _, raw := range words {
		word := strings.TrimSpace(strings.ToLower(raw))
		if word == "" {
			continue
		}
		runes := []rune(word)
		curr := root
		for _, r := range runes {
			next, ok := curr.children[r]
			if !ok {
				next = &node{children: make(map[rune]*node)}
				curr.children[r] = next
			}
			curr = next
		}
		if len(runes) > curr.matchLen {
			curr.matchLen = len(runes)
		}
	}

	// Build BFS failure links.
	queue := make([]*node, 0, len(root.children))
	for _, child := range root.children {
		child.fail = root
		queue = append(queue, child)
	}

	for len(queue) > 0 {
		curr := queue[0]
		queue = queue[1:]

		for r, child := range curr.children {
			f := curr.fail
			for f != nil && f != root {
				if _, ok := f.children[r]; ok {
					break
				}
				f = f.fail
			}
			if f != nil {
				if target, ok := f.children[r]; ok {
					child.fail = target
				} else {
					child.fail = root
				}
			} else {
				child.fail = root
			}
			if child.fail.matchLen > child.matchLen {
				child.matchLen = child.fail.matchLen
			}
			queue = append(queue, child)
		}
	}

	return &Matcher{root: root}
}

// Mask replaces all matched sensitive spans (case-insensitive) with '*'.
func (m *Matcher) Mask(text string) string {
	if m == nil || m.root == nil || len(m.root.children) == 0 || text == "" {
		return text
	}

	orig := []rune(text)
	lower := []rune(strings.ToLower(text))
	masked := make([]bool, len(orig))
	hit := false

	curr := m.root
	for i, r := range lower {
		for curr != m.root {
			if _, ok := curr.children[r]; ok {
				break
			}
			curr = curr.fail
		}
		if next, ok := curr.children[r]; ok {
			curr = next
		}
		if curr.matchLen > 0 {
			hit = true
			start := i - curr.matchLen + 1
			if start < 0 {
				start = 0
			}
			for k := start; k <= i; k++ {
				masked[k] = true
			}
		}
	}

	if !hit {
		return text
	}

	out := make([]rune, len(orig))
	for i, r := range orig {
		if masked[i] {
			out[i] = '*'
		} else {
			out[i] = r
		}
	}
	return string(out)
}
