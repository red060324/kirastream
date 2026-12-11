package acfilter_test

import (
	"testing"

	"github.com/red060324/kirastream/services/api/internal/pkg/acfilter"
)

func TestMatcher_MaskUnicodeAndOverlapping(t *testing.T) {
	m := acfilter.New([]string{"剧透狗", "菠菜网站", "spam", "剧透"})

	cases := []struct {
		in   string
		want string
	}{
		{"前方高能名场面！", "前方高能名场面！"},
		{"别当剧透狗好吗", "别当***好吗"},
		{"这里有SpAm广告和菠菜网站链接", "这里有****广告和****链接"},
		{"", ""},
	}

	for _, tc := range cases {
		if got := m.Mask(tc.in); got != tc.want {
			t.Fatalf("Mask(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}
}

func BenchmarkACFilter(b *testing.B) {
	words := []string{
		"剧透狗", "菠菜网站", "代练广告", "微商加群", "引战钓鱼",
		"spam", "casino", "赌博", "外挂", "诈骗链接",
	}
	m := acfilter.New(words)
	sample := "这一段作画太神了，经费燃烧！前面别发剧透狗弹幕，也别发菠菜网站广告！"

	b.ResetTimer()
	for range b.N {
		_ = m.Mask(sample)
	}
}
