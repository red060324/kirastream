package transport

import (
	"context"
	"sync"
	"testing"
	"time"
)

type fakeWPStore struct {
	mu    sync.Mutex
	items map[string][]byte
	ttls  map[string]time.Duration
}

func newFakeWPStore() *fakeWPStore {
	return &fakeWPStore{
		items: make(map[string][]byte),
		ttls:  make(map[string]time.Duration),
	}
}

func (s *fakeWPStore) SaveRoomJSON(_ context.Context, code string, raw []byte, ttl time.Duration) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	cp := make([]byte, len(raw))
	copy(cp, raw)
	s.items[code] = cp
	s.ttls[code] = ttl
	return nil
}

func (s *fakeWPStore) LoadRoomJSON(_ context.Context, code string) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	raw, ok := s.items[code]
	if !ok {
		return nil, nil
	}
	return raw, nil
}

func (s *fakeWPStore) DeleteRoom(_ context.Context, code string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.items, code)
	delete(s.ttls, code)
	return nil
}

func TestWatchPartyLifecycle_DisconnectFreezesAndExplicitLeaveDestroys(t *testing.T) {
	store := newFakeWPStore()
	hub := NewWatchPartyHub(store)
	defer hub.Close()

	now := time.Now().UTC()
	hub.mu.Lock()
	hub.rooms["ABC123"] = &watchPartyRoom{
		code:       "ABC123",
		hostName:   "Alice",
		episodeID:  1038001,
		title:      "命运石之门",
		streamURL:  "https://example.com/01.m3u8",
		positionMs: 60_000,
		isPlaying:  true,
		updatedAt:  now.Add(-5 * time.Second),
		lastActive: now,
		clients:    make(map[*watchPartyClient]struct{}),
	}
	hub.mu.Unlock()

	alice := &watchPartyClient{roomCode: "ABC123", nickname: "Alice", send: make(chan []byte, 8)}
	if !hub.registerClient(alice) {
		t.Fatalf("expected Alice to register")
	}

	// 1. Alice switches to QQ (unintentional disconnect): room must stay alive, clock frozen, 5m grace TTL!
	hub.unregisterClient(alice)

	hub.mu.RLock()
	room, exists := hub.rooms["ABC123"]
	hub.mu.RUnlock()
	if !exists {
		t.Fatalf("expected room to survive unintentional disconnect during grace period")
	}
	if room.isPlaying {
		t.Fatalf("expected room clock to freeze (isPlaying=false) when last user disconnects")
	}
	if room.positionMs < 64_000 {
		t.Fatalf("expected frozen positionMs >= 64000, got %d", room.positionMs)
	}
	if store.ttls["ABC123"] != emptyRoomGraceTTL {
		t.Fatalf("expected Redis TTL to be %v, got %v", emptyRoomGraceTTL, store.ttls["ABC123"])
	}

	// 2. Simulate container restart: new hub loads the room cleanly from store!
	hub2 := NewWatchPartyHub(store)
	defer hub2.Close()

	alice2 := &watchPartyClient{roomCode: "ABC123", nickname: "Alice", send: make(chan []byte, 8)}
	bob := &watchPartyClient{roomCode: "ABC123", nickname: "Bob", send: make(chan []byte, 8)}
	if !hub2.registerClient(alice2) || !hub2.registerClient(bob) {
		t.Fatalf("expected Alice & Bob to join restored room")
	}

	// Resume playback, then Alice explicitly leaves while Bob stays -> room MUST keep playing undisturbed!
	hub2.handleSyncFrame(alice2, "play", 70_000)
	alice2.explicitLeave.Store(true)
	hub2.unregisterClient(alice2)

	hub2.mu.RLock()
	room2, stillThere := hub2.rooms["ABC123"]
	hub2.mu.RUnlock()
	if !stillThere {
		t.Fatalf("expected room to stay alive while Bob is still present")
	}
	if !room2.isPlaying {
		t.Fatalf("expected Alice leaving NOT to pause Bob's playback")
	}

	// 3. Last member (Bob) explicitly leaves -> room MUST be destroyed immediately from memory & store!
	bob.explicitLeave.Store(true)
	hub2.unregisterClient(bob)

	hub2.mu.RLock()
	_, afterLeave := hub2.rooms["ABC123"]
	hub2.mu.RUnlock()
	if afterLeave {
		t.Fatalf("expected room to be destroyed immediately when last member explicitly leaves")
	}
	if raw, _ := store.LoadRoomJSON(context.Background(), "ABC123"); len(raw) != 0 {
		t.Fatalf("expected room to be deleted from Redis store on explicit leave")
	}
}

func TestWatchPartyLifecycle_SameClientTakeoverDeduplicates(t *testing.T) {
	store := newFakeWPStore()
	hub := NewWatchPartyHub(store)
	defer hub.Close()

	now := time.Now().UTC()
	hub.mu.Lock()
	hub.rooms["DEDUP1"] = &watchPartyRoom{
		code:       "DEDUP1",
		hostName:   "番友_79B9",
		episodeID:  1,
		title:      "尼古喵喵",
		streamURL:  "https://example.com/1.m3u8",
		positionMs: 12_000,
		isPlaying:  true,
		updatedAt:  now,
		lastActive: now,
		clients:    make(map[*watchPartyClient]struct{}),
	}
	hub.mu.Unlock()

	c1 := &watchPartyClient{roomCode: "DEDUP1", clientID: "dev-79b9", nickname: "番友_79B9", send: make(chan []byte, 8)}
	if !hub.registerClient(c1) {
		t.Fatalf("expected c1 to register")
	}

	// Simulate app returning from QQ and opening a new WS before old TCP times out
	c2 := &watchPartyClient{roomCode: "DEDUP1", clientID: "dev-79b9", nickname: "番友_79B9", send: make(chan []byte, 8)}
	if !hub.registerClient(c2) {
		t.Fatalf("expected c2 to silently take over c1")
	}

	hub.mu.RLock()
	room := hub.rooms["DEDUP1"]
	clientCount := len(room.clients)
	msgCount := len(room.messages)
	members := room.view(time.Now().UTC()).Members
	hub.mu.RUnlock()

	if clientCount != 1 {
		t.Fatalf("expected deduplicated online count 1, got %d", clientCount)
	}
	if len(members) != 1 || members[0] != "番友_79B9" {
		t.Fatalf("expected single member 番友_79B9, got %v", members)
	}
	if msgCount != 1 {
		t.Fatalf("expected no duplicate join message spam on takeover, got %d messages", msgCount)
	}

	// Old zombie socket eventually fires unregister -> must NOT remove c2 or freeze room!
	hub.unregisterClient(c1)

	hub.mu.RLock()
	roomAfter := hub.rooms["DEDUP1"]
	afterCount := len(roomAfter.clients)
	emptySince := roomAfter.emptySince
	hub.mu.RUnlock()

	if afterCount != 1 || !emptySince.IsZero() {
		t.Fatalf("expected old replaced client unregister to leave c2 untouched (count=%d emptySince=%v)", afterCount, emptySince)
	}
}
