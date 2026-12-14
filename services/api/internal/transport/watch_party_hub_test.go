package transport

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestWatchPartyHub_CreateJoinSyncAndRealTimeChat(t *testing.T) {
	hub := NewWatchPartyHub()
	defer hub.Close()

	mux := http.NewServeMux()
	hub.RegisterRoutes(mux)

	// 1. User 1 creates a private Watch Party room via HTTP handler
	createBody := `{"hostName":"小光","episodeId":40060201,"title":"葬送的芙莉莲 · 第 1 话","streamUrl":"https://cdn.example.com/ep1.m3u8","positionMs":15000,"isPlaying":true}`
	rec := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/api/v1/watch-party/rooms", bytes.NewBufferString(createBody))
	req.Host = "121.41.28.41:8080"
	mux.ServeHTTP(rec, req)
	if rec.Code != http.StatusCreated {
		t.Fatalf("expected 201 Created, got %d: %s", rec.Code, rec.Body.String())
	}

	var created CreateWatchPartyResponse
	if err := json.NewDecoder(rec.Body).Decode(&created); err != nil {
		t.Fatalf("decode create response: %v", err)
	}
	if len(created.RoomCode) != 6 || !strings.HasPrefix(created.DeepLink, "kirastream://watch?room=") {
		t.Fatalf("unexpected created room payload: %+v", created)
	}

	// 2. Verify GET /api/v1/watch-party/rooms/{code} and shareable landing page
	getRec := httptest.NewRecorder()
	mux.ServeHTTP(getRec, httptest.NewRequest(http.MethodGet, "/api/v1/watch-party/rooms/"+created.RoomCode, nil))
	if getRec.Code != http.StatusOK {
		t.Fatalf("expected 200 getting room, got %d", getRec.Code)
	}

	joinRec := httptest.NewRecorder()
	mux.ServeHTTP(joinRec, httptest.NewRequest(http.MethodGet, "/api/v1/watch-party/join?room="+created.RoomCode, nil))
	if joinRec.Code != http.StatusOK || !strings.Contains(joinRec.Body.String(), created.DeepLink) {
		t.Fatalf("expected 200 landing page with deep link, got %d", joinRec.Code)
	}

	// 3. Register User 1 and User 2 clients into the private room
	c1 := &watchPartyClient{roomCode: created.RoomCode, nickname: "小光", send: make(chan []byte, wsClientSendBuf)}
	c2 := &watchPartyClient{roomCode: created.RoomCode, nickname: "阿明", send: make(chan []byte, wsClientSendBuf)}
	if !hub.registerClient(c1) || !hub.registerClient(c2) {
		t.Fatalf("expected both clients to register cleanly")
	}

	// Verify User 2 received initial room_state
	rawInit := <-c2.send
	var initFrame watchPartyOutbound
	if err := json.Unmarshal(rawInit, &initFrame); err != nil {
		t.Fatalf("decode user2 room_state: %v", err)
	}
	if initFrame.Type != "room_state" || initFrame.Room == nil || initFrame.Room.StreamURL != "https://cdn.example.com/ep1.m3u8" {
		t.Fatalf("unexpected room_state: %+v", initFrame)
	}

	// Drain initial join frames
	for len(c1.send) > 0 {
		<-c1.send
	}
	for len(c2.send) > 0 {
		<-c2.send
	}

	// 4. User 2 sends a real-time chat message -> User 1 receives it
	hub.handleChatFrame(c2, "来啦！画质好清晰")
	if len(c1.send) == 0 {
		t.Fatalf("expected user1 to receive user2 chat frame")
	}
	var chatFrame watchPartyOutbound
	if err := json.Unmarshal(<-c1.send, &chatFrame); err != nil {
		t.Fatalf("decode chat frame: %v", err)
	}
	if chatFrame.Type != "chat" || chatFrame.Chat == nil || chatFrame.Chat.Content != "来啦！画质好清晰" || chatFrame.Chat.Sender != "阿明" {
		t.Fatalf("unexpected chat frame: %+v", chatFrame)
	}

	// Drain user2 chat echo
	for len(c2.send) > 0 {
		<-c2.send
	}

	// 5. User 1 seeks to 90000ms -> User 2 receives sync frame + system seek notification
	hub.handleSyncFrame(c1, "seek", 90000)
	foundSync := false
	for len(c2.send) > 0 {
		var frame watchPartyOutbound
		if err := json.Unmarshal(<-c2.send, &frame); err != nil {
			t.Fatalf("decode sync frame: %v", err)
		}
		if frame.Type == "sync" && frame.Sync != nil && frame.Sync.Action == "seek" && frame.Sync.PositionMs == 90000 {
			foundSync = true
		}
	}
	if !foundSync {
		t.Fatalf("expected user2 to receive sync seek frame")
	}

	hub.unregisterClient(c2)
	hub.unregisterClient(c1)
}
