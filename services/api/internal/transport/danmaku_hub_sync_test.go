package transport

import (
	"encoding/json"
	"testing"
)

func TestDanmakuHubBroadcastSyncExcludesSender(t *testing.T) {
	hub := NewDanmakuHub()
	defer hub.Close()

	sender := &wsClient{episodeID: 1001, send: make(chan []byte, wsClientSendBuf)}
	peer := &wsClient{episodeID: 1001, send: make(chan []byte, wsClientSendBuf)}
	hub.Register(sender)
	hub.Register(peer)

	// Drain initial room_stats frames
	for len(sender.send) > 0 {
		<-sender.send
	}
	for len(peer.send) > 0 {
		<-peer.send
	}

	hub.BroadcastSync(1001, SyncControlPayload{
		Action:     "seek",
		PositionMs: 42_000,
		Sender:     "ks_host01",
	}, sender)

	if len(sender.send) != 0 {
		t.Fatalf("expected sender to be excluded from sync echo, got %d frames", len(sender.send))
	}

	select {
	case raw := <-peer.send:
		var frame wsOutboundFrame
		if err := json.Unmarshal(raw, &frame); err != nil {
			t.Fatalf("unmarshal sync frame failed: %v", err)
		}
		if frame.Type != "sync_state" || frame.Sync == nil || frame.Sync.Action != "seek" || frame.Sync.PositionMs != 42_000 {
			t.Fatalf("unexpected sync frame: %+v", frame)
		}
	default:
		t.Fatalf("expected peer to receive sync_state frame")
	}
}
