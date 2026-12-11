package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"math/rand/v2"
	"net/http"
	"time"
)

var samplePhrases = []string{
	"前方高能名场面！",
	"经费在燃烧！！",
	"这段作画太神了",
	"OP 响起鸡皮疙瘩起来了",
	"awsl 真的太可爱了",
	"神回预定",
	"字幕组辛苦了！",
	"这一帧可以当壁纸",
	"233333333",
	"泪目了家人们",
}

var sampleColors = []string{"#FFFFFF", "#FFFFFF", "#FFFFFF", "#38BDF8", "#FBBF24", "#F472B6", "#A78BFA"}

func main() {
	apiBase := flag.String("api", "http://127.0.0.1:8080", "KiraStream API base URL")
	episodeID := flag.Int64("episode", 1, "Target episode ID")
	count := flag.Int("count", 500, "Number of synthetic danmakus to seed")
	durationSec := flag.Int("duration", 1440, "Episode duration in seconds")
	flag.Parse()

	client := &http.Client{Timeout: 5 * time.Second}
	endpoint := fmt.Sprintf("%s/api/v1/danmaku/%d", *apiBase, *episodeID)

	// Concentrate 40% of danmakus around 3 climax timestamps for a realistic heatmap wave.
	climaxSec := []int{*durationSec / 6, *durationSec / 2, (*durationSec * 4) / 5}
	sent := 0

	for i := range *count {
		var tSec int
		if i%5 < 2 {
			anchor := climaxSec[i%len(climaxSec)]
			tSec = max(0, min(*durationSec-1, anchor+rand.IntN(30)-15))
		} else {
			tSec = rand.IntN(*durationSec)
		}

		payload := map[string]any{
			"timeMs":     tSec*1000 + rand.IntN(1000),
			"mode":       1,
			"color":      sampleColors[rand.IntN(len(sampleColors))],
			"content":    samplePhrases[rand.IntN(len(samplePhrases))],
			"senderName": fmt.Sprintf("漫迷%04d", rand.IntN(9999)),
		}
		raw, _ := json.Marshal(payload)
		resp, err := client.Post(endpoint, "application/json", bytes.NewReader(raw))
		if err != nil {
			log.Fatalf("seed failed at #%d: %v", i, err)
		}
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusCreated {
			sent++
		}
	}

	log.Printf("[seeder] seeded %d/%d danmakus into episode %d", sent, *count, *episodeID)
}
