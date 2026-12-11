package spoiler_test

import (
	"testing"

	"github.com/red060324/kirastream/services/api/internal/pkg/spoiler"
)

func TestIsSpoiler(t *testing.T) {
	if !spoiler.IsSpoiler("漫画党表示后面会刀，提前备好纸巾") {
		t.Fatal("expected Chinese spoiler pattern to be flagged")
	}
	if !spoiler.IsSpoiler("Huge SPOILER ahead!") {
		t.Fatal("expected case-insensitive English spoiler signal to be flagged")
	}
	if spoiler.IsSpoiler("这段作画经费燃烧，神回预定！") {
		t.Fatal("normal praise danmaku must not be flagged as spoiler")
	}
}
