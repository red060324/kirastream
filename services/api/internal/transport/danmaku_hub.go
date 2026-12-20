package transport

import (
	"encoding/json"
	"net/http"
	"sync"
	"time"

	"github.com/gorilla/websocket"
	"github.com/red060324/kirastream/services/api/internal/domain"
)

const (
	wsWriteWait      = 10 * time.Second
	wsPongWait       = 60 * time.Second
	wsPingPeriod     = 45 * time.Second
	wsMaxMessageSize = 4096
	wsClientSendBuf  = 64
)

type SyncControlPayload struct {
	Action     string `json:"action"`     // "play" | "pause" | "seek"
	PositionMs int64  `json:"positionMs"`
	Sender     string `json:"sender"`
}

type wsOutboundFrame struct {
	Type        string              `json:"type"`
	Payload     *domain.DanmakuItem `json:"payload,omitempty"`
	OnlineCount *int                `json:"onlineCount,omitempty"`
	Sync        *SyncControlPayload `json:"sync,omitempty"`
}

type wsInboundFrame struct {
	Type    string                   `json:"type"`
	Payload *domain.SendDanmakuInput `json:"payload,omitempty"`
	Sync    *SyncControlPayload      `json:"sync,omitempty"`
}

type wsClient struct {
	episodeID int64
	conn      *websocket.Conn
	send      chan []byte
	closeOnce sync.Once
}

func (c *wsClient) closeSend() {
	c.closeOnce.Do(func() {
		close(c.send)
	})
}

// DanmakuHub manages per-episode WebSocket rooms with backpressure eviction
// for slow consumers and zero concurrent writes.
type DanmakuHub struct {
	mu       sync.RWMutex
	rooms    map[int64]map[*wsClient]struct{}
	closed   bool
	upgrader websocket.Upgrader
}

func NewDanmakuHub() *DanmakuHub {
	return &DanmakuHub{
		rooms: make(map[int64]map[*wsClient]struct{}),
		upgrader: websocket.Upgrader{
			ReadBufferSize:  1024,
			WriteBufferSize: 1024,
			CheckOrigin: func(_ *http.Request) bool {
				return true
			},
		},
	}
}

func (h *DanmakuHub) Register(client *wsClient) int {
	h.mu.Lock()
	if h.closed {
		h.mu.Unlock()
		client.closeSend()
		return 0
	}
	room, ok := h.rooms[client.episodeID]
	if !ok {
		room = make(map[*wsClient]struct{})
		h.rooms[client.episodeID] = room
	}
	room[client] = struct{}{}
	count := len(room)
	h.mu.Unlock()

	h.broadcastRoomStats(client.episodeID, count)
	return count
}

func (h *DanmakuHub) Unregister(client *wsClient) int {
	h.mu.Lock()
	count := 0
	if room, ok := h.rooms[client.episodeID]; ok {
		if _, exists := room[client]; exists {
			delete(room, client)
			client.closeSend()
		}
		count = len(room)
		if count == 0 {
			delete(h.rooms, client.episodeID)
		}
	}
	h.mu.Unlock()

	if count > 0 {
		h.broadcastRoomStats(client.episodeID, count)
	}
	return count
}

func (h *DanmakuHub) BroadcastDanmaku(item domain.DanmakuItem) {
	raw, err := json.Marshal(wsOutboundFrame{
		Type:    "danmaku",
		Payload: &item,
	})
	if err != nil {
		return
	}
	h.broadcastRaw(item.EpisodeID, raw)
}

func (h *DanmakuHub) broadcastRoomStats(episodeID int64, onlineCount int) {
	raw, err := json.Marshal(wsOutboundFrame{
		Type:        "room_stats",
		OnlineCount: &onlineCount,
	})
	if err != nil {
		return
	}
	h.broadcastRaw(episodeID, raw)
}

func (h *DanmakuHub) BroadcastSync(episodeID int64, ctrl SyncControlPayload, exclude *wsClient) {
	if ctrl.Action != "play" && ctrl.Action != "pause" && ctrl.Action != "seek" {
		return
	}
	if ctrl.PositionMs < 0 {
		ctrl.PositionMs = 0
	}
	raw, err := json.Marshal(wsOutboundFrame{
		Type: "sync_state",
		Sync: &ctrl,
	})
	if err != nil {
		return
	}
	h.broadcastRawExcept(episodeID, raw, exclude)
}

func (h *DanmakuHub) broadcastRaw(episodeID int64, raw []byte) {
	h.broadcastRawExcept(episodeID, raw, nil)
}

func (h *DanmakuHub) broadcastRawExcept(episodeID int64, raw []byte, exclude *wsClient) {
	var slow []*wsClient

	// Non-blocking fan-out strictly under RLock guarantees mutual exclusion
	// with close(c.send) which only executes under Lock in Unregister/Close.
	h.mu.RLock()
	room := h.rooms[episodeID]
	for c := range room {
		if exclude != nil && c == exclude {
			continue
		}
		select {
		case c.send <- raw:
		default:
			// Backpressure guard: evict slow consumer instead of stalling the room.
			slow = append(slow, c)
		}
	}
	h.mu.RUnlock()

	for _, c := range slow {
		h.Unregister(c)
	}
}

func (h *DanmakuHub) RoomOnlineCount(episodeID int64) int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.rooms[episodeID])
}

func (h *DanmakuHub) Stats() (activeRooms, onlineConnections int) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	activeRooms = len(h.rooms)
	for _, room := range h.rooms {
		onlineConnections += len(room)
	}
	return activeRooms, onlineConnections
}

func (h *DanmakuHub) Close() {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.closed {
		return
	}
	h.closed = true
	for _, room := range h.rooms {
		for c := range room {
			c.closeSend()
		}
	}
	h.rooms = make(map[int64]map[*wsClient]struct{})
}

func (h *DanmakuHub) ServeWS(w http.ResponseWriter, r *http.Request, episodeID int64, onSend func(domain.SendDanmakuInput)) {
	conn, err := h.upgrader.Upgrade(w, r, nil)
	logUpgrade(w, err)
	if err != nil {
		return
	}

	client := &wsClient{
		episodeID: episodeID,
		conn:      conn,
		send:      make(chan []byte, wsClientSendBuf),
	}
	h.Register(client)

	go h.writePump(client)
	h.readPump(client, onSend)
}

func (h *DanmakuHub) readPump(client *wsClient, onSend func(domain.SendDanmakuInput)) {
	defer func() {
		h.Unregister(client)
		_ = client.conn.Close()
	}()

	client.conn.SetReadLimit(wsMaxMessageSize)
	_ = client.conn.SetReadDeadline(time.Now().Add(wsPongWait))
	client.conn.SetPongHandler(func(string) error {
		_ = client.conn.SetReadDeadline(time.Now().Add(wsPongWait))
		return nil
	})

	for {
		_, data, err := client.conn.ReadMessage()
		if err != nil {
			break
		}
		var frame wsInboundFrame
		if err := json.Unmarshal(data, &frame); err != nil {
			continue
		}
		switch frame.Type {
		case "send_danmaku":
			if frame.Payload != nil && onSend != nil {
				input := *frame.Payload
				input.EpisodeID = client.episodeID
				onSend(input)
			}
		case "sync_state":
			if frame.Sync != nil {
				h.BroadcastSync(client.episodeID, *frame.Sync, client)
			}
		}
	}
}

func (h *DanmakuHub) writePump(client *wsClient) {
	ticker := time.NewTicker(wsPingPeriod)
	defer func() {
		ticker.Stop()
		_ = client.conn.Close()
	}()

	for {
		select {
		case msg, ok := <-client.send:
			_ = client.conn.SetWriteDeadline(time.Now().Add(wsWriteWait))
			if !ok {
				_ = client.conn.WriteMessage(websocket.CloseMessage, []byte{})
				return
			}
			if err := client.conn.WriteMessage(websocket.TextMessage, msg); err != nil {
				return
			}
		case <-ticker.C:
			_ = client.conn.SetWriteDeadline(time.Now().Add(wsWriteWait))
			if err := client.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}
