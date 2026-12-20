package transport

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"html"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/gorilla/websocket"
)

const (
	roomCodeAlphabet    = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	roomCodeLen         = 6
	maxRoomChatHistory  = 50
	maxChatMessageRunes = 300
	roomIdleTTL         = 12 * time.Hour
	emptyRoomGraceTTL   = 5 * time.Minute
)

// WatchPartyRoomSnapshot is the Redis-serializable representation of a Watch Party room.
type WatchPartyRoomSnapshot struct {
	Code       string                  `json:"code"`
	HostName   string                  `json:"hostName"`
	EpisodeID  int64                   `json:"episodeId"`
	Title      string                  `json:"title"`
	StreamURL  string                  `json:"streamUrl"`
	Referer    string                  `json:"referer,omitempty"`
	UserAgent  string                  `json:"userAgent,omitempty"`
	PositionMs int64                   `json:"positionMs"`
	IsPlaying  bool                    `json:"isPlaying"`
	UpdatedAt  time.Time               `json:"updatedAt"`
	LastActive time.Time               `json:"lastActive"`
	EmptySince *time.Time              `json:"emptySince,omitempty"`
	Messages   []WatchPartyChatMessage `json:"messages"`
}

// WatchPartyStore persists serialized room snapshots across container restarts and mobile disconnects.
type WatchPartyStore interface {
	SaveRoomJSON(ctx context.Context, code string, raw []byte, ttl time.Duration) error
	LoadRoomJSON(ctx context.Context, code string) ([]byte, error)
	DeleteRoom(ctx context.Context, code string) error
}

type WatchPartyChatMessage struct {
	ID        int64  `json:"id"`
	Kind      string `json:"kind"` // "user" | "system"
	Sender    string `json:"sender"`
	Content   string `json:"content"`
	CreatedAt string `json:"createdAt"`
}

type WatchPartyRoomView struct {
	RoomCode    string   `json:"roomCode"`
	HostName    string   `json:"hostName"`
	EpisodeID   int64    `json:"episodeId"`
	Title       string   `json:"title"`
	StreamURL   string   `json:"streamUrl"`
	Referer     string   `json:"referer,omitempty"`
	UserAgent   string   `json:"userAgent,omitempty"`
	PositionMs  int64    `json:"positionMs"`
	IsPlaying   bool     `json:"isPlaying"`
	MemberCount int      `json:"memberCount"`
	Members     []string `json:"members"`
}

type CreateWatchPartyRequest struct {
	HostName   string `json:"hostName"`
	EpisodeID  int64  `json:"episodeId"`
	Title      string `json:"title"`
	StreamURL  string `json:"streamUrl"`
	Referer    string `json:"referer"`
	UserAgent  string `json:"userAgent"`
	PositionMs int64  `json:"positionMs"`
	IsPlaying  bool   `json:"isPlaying"`
}

type CreateWatchPartyResponse struct {
	RoomCode  string             `json:"roomCode"`
	DeepLink  string             `json:"deepLink"`
	ShareURL  string             `json:"shareUrl"`
	ShareText string             `json:"shareText"`
	Room      WatchPartyRoomView `json:"room"`
}

type watchPartyInbound struct {
	Type       string `json:"type"`   // "chat" | "sync"
	Content    string `json:"content"` // for chat
	Action     string `json:"action"`  // "play" | "pause" | "seek"
	PositionMs int64  `json:"positionMs"`
}

type watchPartyOutbound struct {
	Type        string                  `json:"type"` // "room_state" | "chat" | "sync" | "presence"
	Room        *WatchPartyRoomView     `json:"room,omitempty"`
	Messages    []WatchPartyChatMessage `json:"messages,omitempty"`
	Chat        *WatchPartyChatMessage  `json:"chat,omitempty"`
	Sync        *SyncControlPayload     `json:"sync,omitempty"`
	OnlineCount *int                    `json:"onlineCount,omitempty"`
	Members     []string                `json:"members,omitempty"`
}

type watchPartyClient struct {
	roomCode      string
	clientID      string
	nickname      string
	conn          *websocket.Conn
	send          chan []byte
	closeOnce     sync.Once
	explicitLeave atomic.Bool
	replaced      atomic.Bool
}

func (c *watchPartyClient) closeSend() {
	c.closeOnce.Do(func() {
		close(c.send)
	})
}

type watchPartyRoom struct {
	code       string
	hostName   string
	episodeID  int64
	title      string
	streamURL  string
	referer    string
	userAgent  string
	positionMs int64
	isPlaying  bool
	updatedAt  time.Time
	lastActive time.Time
	emptySince time.Time
	messages   []WatchPartyChatMessage
	clients    map[*watchPartyClient]struct{}
}

func (r *watchPartyRoom) snapshot() WatchPartyRoomSnapshot {
	msgs := make([]WatchPartyChatMessage, len(r.messages))
	copy(msgs, r.messages)
	var emptyPtr *time.Time
	if !r.emptySince.IsZero() {
		t := r.emptySince
		emptyPtr = &t
	}
	return WatchPartyRoomSnapshot{
		Code:       r.code,
		HostName:   r.hostName,
		EpisodeID:  r.episodeID,
		Title:      r.title,
		StreamURL:  r.streamURL,
		Referer:    r.referer,
		UserAgent:  r.userAgent,
		PositionMs: r.positionMs,
		IsPlaying:  r.isPlaying,
		UpdatedAt:  r.updatedAt,
		LastActive: r.lastActive,
		EmptySince: emptyPtr,
		Messages:   msgs,
	}
}

func roomFromSnapshot(s *WatchPartyRoomSnapshot) *watchPartyRoom {
	msgs := make([]WatchPartyChatMessage, len(s.Messages))
	copy(msgs, s.Messages)
	var emptySince time.Time
	if s.EmptySince != nil {
		emptySince = *s.EmptySince
	}
	return &watchPartyRoom{
		code:       s.Code,
		hostName:   s.HostName,
		episodeID:  s.EpisodeID,
		title:      s.Title,
		streamURL:  s.StreamURL,
		referer:    s.Referer,
		userAgent:  s.UserAgent,
		positionMs: s.PositionMs,
		isPlaying:  s.IsPlaying,
		updatedAt:  s.UpdatedAt,
		lastActive: s.LastActive,
		emptySince: emptySince,
		messages:   msgs,
		clients:    make(map[*watchPartyClient]struct{}),
	}
}

func (r *watchPartyRoom) livePositionMs(now time.Time) int64 {
	pos := r.positionMs
	if r.isPlaying && !r.updatedAt.IsZero() {
		delta := now.Sub(r.updatedAt).Milliseconds()
		if delta > 0 && delta < 4*3600*1000 {
			pos += delta
		}
	}
	if pos < 0 {
		return 0
	}
	return pos
}

func (r *watchPartyRoom) view(now time.Time) WatchPartyRoomView {
	members := make([]string, 0, len(r.clients))
	for c := range r.clients {
		members = append(members, c.nickname)
	}
	return WatchPartyRoomView{
		RoomCode:    r.code,
		HostName:    r.hostName,
		EpisodeID:   r.episodeID,
		Title:       r.title,
		StreamURL:   r.streamURL,
		Referer:     r.referer,
		UserAgent:   r.userAgent,
		PositionMs:  r.livePositionMs(now),
		IsPlaying:   r.isPlaying,
		MemberCount: len(r.clients),
		Members:     members,
	}
}

func (r *watchPartyRoom) appendMessage(msg WatchPartyChatMessage) {
	r.messages = append(r.messages, msg)
	if len(r.messages) > maxRoomChatHistory {
		r.messages = append([]WatchPartyChatMessage(nil), r.messages[len(r.messages)-maxRoomChatHistory:]...)
	}
}

// WatchPartyHub manages private shareable watch-together rooms with synchronized playback and real-time chat.
type WatchPartyHub struct {
	mu       sync.RWMutex
	rooms    map[string]*watchPartyRoom
	store    WatchPartyStore
	closed   bool
	stopCh   chan struct{}
	msgSeq   atomic.Int64
	upgrader websocket.Upgrader
	graceTTL time.Duration
}

func NewWatchPartyHub(store ...WatchPartyStore) *WatchPartyHub {
	var s WatchPartyStore
	if len(store) > 0 {
		s = store[0]
	}
	h := &WatchPartyHub{
		rooms:    make(map[string]*watchPartyRoom),
		store:    s,
		stopCh:   make(chan struct{}),
		graceTTL: emptyRoomGraceTTL,
		upgrader: websocket.Upgrader{
			ReadBufferSize:  1024,
			WriteBufferSize: 1024,
			CheckOrigin:     func(_ *http.Request) bool { return true },
		},
	}
	go h.cleanupLoop()
	return h
}

func (h *WatchPartyHub) cleanupLoop() {
	ticker := time.NewTicker(30 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			h.mu.Lock()
			expired := h.pruneExpiredLocked(time.Now().UTC())
			h.mu.Unlock()
			for _, code := range expired {
				h.deleteFromStore(code)
			}
		case <-h.stopCh:
			return
		}
	}
}

func (h *WatchPartyHub) saveRoomToStore(snap WatchPartyRoomSnapshot, ttl time.Duration) {
	if h.store == nil {
		return
	}
	if raw, err := json.Marshal(snap); err == nil {
		_ = h.store.SaveRoomJSON(context.Background(), snap.Code, raw, ttl)
	}
}

func (h *WatchPartyHub) deleteFromStore(code string) {
	if h.store == nil {
		return
	}
	_ = h.store.DeleteRoom(context.Background(), code)
}

func (h *WatchPartyHub) getOrLoadRoomLocked(code string, now time.Time) (*watchPartyRoom, bool) {
	if room, ok := h.rooms[code]; ok {
		if len(room.clients) == 0 && !room.emptySince.IsZero() && now.Sub(room.emptySince) > h.graceTTL {
			delete(h.rooms, code)
			go h.deleteFromStore(code)
			return nil, false
		}
		return room, true
	}
	if h.store == nil {
		return nil, false
	}
	raw, err := h.store.LoadRoomJSON(context.Background(), code)
	if err != nil || len(raw) == 0 {
		return nil, false
	}
	var snap WatchPartyRoomSnapshot
	if json.Unmarshal(raw, &snap) != nil || snap.Code == "" {
		return nil, false
	}
	if snap.EmptySince != nil && now.Sub(*snap.EmptySince) > h.graceTTL {
		go h.deleteFromStore(code)
		return nil, false
	}
	room := roomFromSnapshot(&snap)
	h.rooms[code] = room
	return room, true
}

func (h *WatchPartyHub) Close() {
	h.mu.Lock()
	if h.closed {
		h.mu.Unlock()
		return
	}
	h.closed = true
	close(h.stopCh)
	for code, room := range h.rooms {
		for c := range room.clients {
			c.closeSend()
			if c.conn != nil {
				_ = c.conn.Close()
			}
		}
		delete(h.rooms, code)
	}
	h.mu.Unlock()
}

func (h *WatchPartyHub) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("POST /api/v1/watch-party/rooms", h.handleCreateRoom)
	mux.HandleFunc("GET /api/v1/watch-party/rooms/{code}", h.handleGetRoom)
	mux.HandleFunc("POST /api/v1/watch-party/rooms/{code}/leave", h.handleExplicitLeaveHTTP)
	mux.HandleFunc("GET /api/v1/watch-party/join", h.handleJoinLandingPage)
	mux.HandleFunc("GET /api/v1/watch-party/ws", h.handleWebSocket)
}

func (h *WatchPartyHub) handleExplicitLeaveHTTP(w http.ResponseWriter, r *http.Request) {
	code := strings.ToUpper(strings.TrimSpace(r.PathValue("code")))
	h.mu.Lock()
	room, ok := h.rooms[code]
	destroyed := false
	if ok && len(room.clients) == 0 {
		delete(h.rooms, code)
		destroyed = true
	}
	h.mu.Unlock()
	if destroyed || !ok {
		// If room only existed in Redis (0 online clients), delete it too.
		h.deleteFromStore(code)
	}
	writeJSON(w, http.StatusOK, map[string]any{"roomCode": code, "destroyed": destroyed})
}

func (h *WatchPartyHub) handleCreateRoom(w http.ResponseWriter, r *http.Request) {
	var req CreateWatchPartyRequest
	// MaxBytesReader checks net/http's private requestTooLarge method directly.
	// Give only the limiter the original writer so oversized requests still close.
	limitWriter := w
	if carrier, ok := w.(accessCarrier); ok {
		limitWriter = carrier.access().Unwrap()
	}
	if err := json.NewDecoder(http.MaxBytesReader(limitWriter, r.Body, 16384)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "invalid JSON body"})
		return
	}
	streamURL := strings.TrimSpace(req.StreamURL)
	if streamURL == "" || (!strings.HasPrefix(streamURL, "http://") && !strings.HasPrefix(streamURL, "https://")) {
		writeJSON(w, http.StatusBadRequest, ErrorResponse{Code: "INVALID_PARAM", Message: "valid http/https streamUrl is required"})
		return
	}
	title := strings.TrimSpace(req.Title)
	if title == "" {
		title = "一起看房间"
	}
	hostName := sanitizeNickname(req.HostName)
	now := time.Now().UTC()

	h.mu.Lock()
	h.pruneExpiredLocked(now)
	code := h.generateUniqueCodeLocked()
	room := &watchPartyRoom{
		code:       code,
		hostName:   hostName,
		episodeID:  req.EpisodeID,
		title:      title,
		streamURL:  streamURL,
		referer:    strings.TrimSpace(req.Referer),
		userAgent:  strings.TrimSpace(req.UserAgent),
		positionMs: maxInt64(req.PositionMs, 0),
		isPlaying:  req.IsPlaying,
		updatedAt:  now,
		lastActive: now,
		messages: []WatchPartyChatMessage{
			{
				ID:        h.msgSeq.Add(1),
				Kind:      "system",
				Sender:    "系统",
				Content:   fmt.Sprintf("%s 创建了房间，正在观看《%s》", hostName, title),
				CreatedAt: now.Format(time.RFC3339),
			},
		},
		clients: make(map[*watchPartyClient]struct{}),
	}
	h.rooms[code] = room
	view := room.view(now)
	snap := room.snapshot()
	h.mu.Unlock()

	h.saveRoomToStore(snap, roomIdleTTL)

	deepLink := fmt.Sprintf("kirastream://watch?room=%s", code)
	scheme := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		scheme = "https"
	}
	host := r.Host
	if host == "" {
		host = "127.0.0.1:8080"
	}
	shareURL := fmt.Sprintf("%s://%s/api/v1/watch-party/join?room=%s", scheme, host, code)
	shareText := fmt.Sprintf("来 KiraStream 和我一起看《%s》！\n点击链接直达：%s\n（或打开 App 输入房间号：%s）", title, shareURL, code)

	writeJSON(w, http.StatusCreated, CreateWatchPartyResponse{
		RoomCode:  code,
		DeepLink:  deepLink,
		ShareURL:  shareURL,
		ShareText: shareText,
		Room:      view,
	})
}

func (h *WatchPartyHub) handleGetRoom(w http.ResponseWriter, r *http.Request) {
	code := strings.ToUpper(strings.TrimSpace(r.PathValue("code")))
	now := time.Now().UTC()

	h.mu.Lock()
	room, ok := h.getOrLoadRoomLocked(code, now)
	var view WatchPartyRoomView
	if ok {
		view = room.view(now)
	}
	h.mu.Unlock()

	if !ok {
		writeJSON(w, http.StatusNotFound, ErrorResponse{Code: "NOT_FOUND", Message: "房间不存在或已过期"})
		return
	}
	writeJSON(w, http.StatusOK, view)
}

func (h *WatchPartyHub) handleJoinLandingPage(w http.ResponseWriter, r *http.Request) {
	code := strings.ToUpper(strings.TrimSpace(r.URL.Query().Get("room")))

	title := "KiraStream 一起看房间"
	hostName := "好友"
	h.mu.Lock()
	if room, ok := h.getOrLoadRoomLocked(code, time.Now().UTC()); ok {
		title = room.title
		hostName = room.hostName
	}
	h.mu.Unlock()

	safeCode := html.EscapeString(code)
	safeTitle := html.EscapeString(title)
	safeHost := html.EscapeString(hostName)
	deepLink := "kirastream://watch?room=" + safeCode

	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_, _ = fmt.Fprintf(w, `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>%s - KiraStream 一起看</title>
<style>
  body { background:#090B10; color:#F3F4F6; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; display:flex; align-items:center; justify-content:center; min-height:100vh; margin:0; padding:20px; box-sizing:border-box; }
  .card { background:#131722; border-radius:18px; padding:28px 24px; max-width:380px; width:100%%; text-align:center; box-shadow:0 12px 32px rgba(0,0,0,.45); }
  .badge { display:inline-block; background:#1E2638; color:#818CF8; font-size:12px; padding:4px 10px; border-radius:999px; margin-bottom:12px; }
  h1 { font-size:18px; margin:0 0 8px; line-height:1.4; }
  p { color:#9CA3AF; font-size:13px; margin:0 0 20px; }
  .code { font-size:28px; font-weight:800; letter-spacing:4px; color:#FBBF24; background:#0D1017; padding:12px; border-radius:12px; margin-bottom:20px; }
  a.btn { display:block; background:#6366F1; color:#fff; text-decoration:none; font-weight:600; padding:13px 16px; border-radius:12px; margin-bottom:10px; }
  button.sub { width:100%%; background:transparent; border:1px solid #2E364F; color:#D1D5DB; padding:11px; border-radius:12px; font-size:14px; cursor:pointer; }
</style>
</head>
<body>
  <div class="card">
    <div class="badge">%s 邀请你一起看</div>
    <h1>%s</h1>
    <p>房间号（若未自动跳转，请打开 App 输入此房间号）</p>
    <div class="code" id="rc">%s</div>
    <a class="btn" href="%s">打开 KiraStream 加入房间</a>
    <button class="sub" onclick="navigator.clipboard&&navigator.clipboard.writeText('%s');this.innerText='已复制房间号 %s'">复制房间号</button>
  </div>
  <script>setTimeout(function(){ window.location.href = "%s"; }, 250);</script>
</body>
</html>`, safeTitle, safeHost, safeTitle, safeCode, deepLink, safeCode, safeCode, deepLink)
}

func (h *WatchPartyHub) handleWebSocket(w http.ResponseWriter, r *http.Request) {
	code := strings.ToUpper(strings.TrimSpace(r.URL.Query().Get("room")))
	nickname := sanitizeNickname(r.URL.Query().Get("user"))
	clientID := strings.TrimSpace(r.URL.Query().Get("clientId"))

	now := time.Now().UTC()
	h.mu.Lock()
	closed := h.closed
	_, exists := h.getOrLoadRoomLocked(code, now)
	h.mu.Unlock()
	if closed || !exists {
		writeJSON(w, http.StatusNotFound, ErrorResponse{Code: "NOT_FOUND", Message: "房间不存在或已关闭"})
		return
	}

	conn, err := h.upgrader.Upgrade(w, r, nil)
	logUpgrade(w, err)
	if err != nil {
		return
	}
	client := &watchPartyClient{
		roomCode: code,
		clientID: clientID,
		nickname: nickname,
		conn:     conn,
		send:     make(chan []byte, wsClientSendBuf),
	}

	if !h.registerClient(client) {
		_ = conn.Close()
		return
	}

	go h.writePump(client)
	h.readPump(client)
}

func (h *WatchPartyHub) registerClient(client *watchPartyClient) bool {
	now := time.Now().UTC()
	h.mu.Lock()
	if h.closed {
		h.mu.Unlock()
		return false
	}
	room, ok := h.getOrLoadRoomLocked(client.roomCode, now)
	if !ok {
		h.mu.Unlock()
		return false
	}
	// Silently replace any stale/half-open connection belonging to the same clientId (or same nickname fallback)
	// so background/foreground reconnects never duplicate members or spam "加入了房间".
	var replacedClients []*watchPartyClient
	for existing := range room.clients {
		sameClient := (client.clientID != "" && existing.clientID == client.clientID) ||
			(client.clientID == "" && existing.nickname == client.nickname)
		if sameClient {
			existing.replaced.Store(true)
			delete(room.clients, existing)
			replacedClients = append(replacedClients, existing)
		}
	}

	wasGraceReconnect := !room.emptySince.IsZero() && len(room.messages) > 0
	isSilentTakeover := len(replacedClients) > 0 || wasGraceReconnect

	room.clients[client] = struct{}{}
	room.emptySince = time.Time{}
	room.lastActive = now
	var joinMsg *WatchPartyChatMessage
	if !isSilentTakeover {
		msg := WatchPartyChatMessage{
			ID:        h.msgSeq.Add(1),
			Kind:      "system",
			Sender:    "系统",
			Content:   fmt.Sprintf("%s 加入了房间", client.nickname),
			CreatedAt: now.Format(time.RFC3339),
		}
		room.appendMessage(msg)
		joinMsg = &msg
	}

	view := room.view(now)
	snap := room.snapshot()
	history := make([]WatchPartyChatMessage, len(room.messages))
	copy(history, room.messages)
	count := len(room.clients)
	members := view.Members
	peers := make([]*watchPartyClient, 0, len(room.clients))
	for c := range room.clients {
		if c != client {
			peers = append(peers, c)
		}
	}
	h.mu.Unlock()

	for _, stale := range replacedClients {
		stale.closeSend()
		if stale.conn != nil {
			_ = stale.conn.Close()
		}
	}

	h.saveRoomToStore(snap, roomIdleTTL)

	// Send initial room_state to joining client
	if initBytes, err := json.Marshal(watchPartyOutbound{
		Type:        "room_state",
		Room:        &view,
		Messages:    history,
		OnlineCount: &count,
		Members:     members,
	}); err == nil {
		select {
		case client.send <- initBytes:
		default:
		}
	}

	// Notify peers of presence + system join chat (only on genuine new joins)
	h.sendToClients(peers, watchPartyOutbound{
		Type:        "presence",
		OnlineCount: &count,
		Members:     members,
	})
	if joinMsg != nil {
		h.sendToClients(peers, watchPartyOutbound{
			Type: "chat",
			Chat: joinMsg,
		})
	}
	return true
}

func (h *WatchPartyHub) unregisterClient(client *watchPartyClient) {
	now := time.Now().UTC()
	h.mu.Lock()
	room, ok := h.rooms[client.roomCode]
	if !ok {
		h.mu.Unlock()
		client.closeSend()
		return
	}
	if _, member := room.clients[client]; !member {
		h.mu.Unlock()
		client.closeSend()
		return
	}
	delete(room.clients, client)
	room.lastActive = now
	client.closeSend()

	count := len(room.clients)
	if count == 0 {
		if client.explicitLeave.Load() {
			// Last member explicitly left: destroy room immediately.
			delete(h.rooms, client.roomCode)
			h.mu.Unlock()
			h.deleteFromStore(client.roomCode)
			return
		}
		// Unintentional disconnect (e.g., switched to QQ / network drop):
		// Freeze playback clock at the exact disconnect position and enter 5-minute grace window.
		room.positionMs = room.livePositionMs(now)
		room.isPlaying = false
		room.updatedAt = now
		room.emptySince = now
		snap := room.snapshot()
		grace := h.graceTTL
		h.mu.Unlock()
		h.saveRoomToStore(snap, grace)
		return
	}

	leaveMsg := WatchPartyChatMessage{
		ID:        h.msgSeq.Add(1),
		Kind:      "system",
		Sender:    "系统",
		Content:   fmt.Sprintf("%s 离开了房间", client.nickname),
		CreatedAt: now.Format(time.RFC3339),
	}
	room.appendMessage(leaveMsg)
	view := room.view(now)
	snap := room.snapshot()
	peers := make([]*watchPartyClient, 0, count)
	for c := range room.clients {
		peers = append(peers, c)
	}
	h.mu.Unlock()

	h.saveRoomToStore(snap, roomIdleTTL)

	if len(peers) > 0 {
		h.sendToClients(peers, watchPartyOutbound{
			Type:        "presence",
			OnlineCount: &count,
			Members:     view.Members,
		})
		h.sendToClients(peers, watchPartyOutbound{
			Type: "chat",
			Chat: &leaveMsg,
		})
	}
}

func (h *WatchPartyHub) readPump(client *watchPartyClient) {
	defer func() {
		h.unregisterClient(client)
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
			return
		}
		var frame watchPartyInbound
		if err := json.Unmarshal(data, &frame); err != nil {
			continue
		}
		switch frame.Type {
		case "chat":
			h.handleChatFrame(client, frame.Content)
		case "sync":
			h.handleSyncFrame(client, frame.Action, frame.PositionMs)
		case "leave":
			client.explicitLeave.Store(true)
			return
		}
	}
}

func (h *WatchPartyHub) handleChatFrame(client *watchPartyClient, rawContent string) {
	text := strings.TrimSpace(rawContent)
	if text == "" {
		return
	}
	if utf8.RuneCountInString(text) > maxChatMessageRunes {
		runes := []rune(text)
		text = string(runes[:maxChatMessageRunes])
	}
	now := time.Now().UTC()

	h.mu.Lock()
	room, ok := h.rooms[client.roomCode]
	if !ok {
		h.mu.Unlock()
		return
	}
	msg := WatchPartyChatMessage{
		ID:        h.msgSeq.Add(1),
		Kind:      "user",
		Sender:    client.nickname,
		Content:   text,
		CreatedAt: now.Format(time.RFC3339),
	}
	room.appendMessage(msg)
	room.lastActive = now
	snap := room.snapshot()
	targets := make([]*watchPartyClient, 0, len(room.clients))
	for c := range room.clients {
		targets = append(targets, c)
	}
	h.mu.Unlock()

	h.saveRoomToStore(snap, roomIdleTTL)

	h.sendToClients(targets, watchPartyOutbound{
		Type: "chat",
		Chat: &msg,
	})
}

func (h *WatchPartyHub) handleSyncFrame(client *watchPartyClient, action string, positionMs int64) {
	switch action {
	case "play", "pause", "seek":
	default:
		return
	}
	if positionMs < 0 {
		positionMs = 0
	}
	now := time.Now().UTC()

	h.mu.Lock()
	room, ok := h.rooms[client.roomCode]
	if !ok {
		h.mu.Unlock()
		return
	}
	room.positionMs = positionMs
	if action == "play" {
		room.isPlaying = true
	} else if action == "pause" {
		room.isPlaying = false
	}
	room.updatedAt = now
	room.lastActive = now

	peers := make([]*watchPartyClient, 0, len(room.clients))
	all := make([]*watchPartyClient, 0, len(room.clients))
	for c := range room.clients {
		all = append(all, c)
		if c != client {
			peers = append(peers, c)
		}
	}

	var sysMsg *WatchPartyChatMessage
	if action == "seek" {
		sec := positionMs / 1000
		m := WatchPartyChatMessage{
			ID:        h.msgSeq.Add(1),
			Kind:      "system",
			Sender:    "系统",
			Content:   fmt.Sprintf("%s 将进度同步至 %02d:%02d", client.nickname, sec/60, sec%60),
			CreatedAt: now.Format(time.RFC3339),
		}
		room.appendMessage(m)
		sysMsg = &m
	}
	snap := room.snapshot()
	h.mu.Unlock()

	h.saveRoomToStore(snap, roomIdleTTL)

	h.sendToClients(peers, watchPartyOutbound{
		Type: "sync",
		Sync: &SyncControlPayload{
			Action:     action,
			PositionMs: positionMs,
			Sender:     client.nickname,
		},
	})
	if sysMsg != nil {
		h.sendToClients(all, watchPartyOutbound{
			Type: "chat",
			Chat: sysMsg,
		})
	}
}

func (h *WatchPartyHub) sendToClients(clients []*watchPartyClient, frame watchPartyOutbound) {
	if len(clients) == 0 {
		return
	}
	payload, err := json.Marshal(frame)
	if err != nil {
		return
	}
	for _, c := range clients {
		select {
		case c.send <- payload:
		default:
		}
	}
}

func (h *WatchPartyHub) writePump(client *watchPartyClient) {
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

func (h *WatchPartyHub) pruneExpiredLocked(now time.Time) []string {
	var expired []string
	for code, room := range h.rooms {
		if len(room.clients) == 0 {
			if (!room.emptySince.IsZero() && now.Sub(room.emptySince) > h.graceTTL) ||
				now.Sub(room.lastActive) > roomIdleTTL {
				delete(h.rooms, code)
				expired = append(expired, code)
			}
		}
	}
	return expired
}

func (h *WatchPartyHub) generateUniqueCodeLocked() string {
	maxIdx := big.NewInt(int64(len(roomCodeAlphabet)))
	for attempt := 0; attempt < 20; attempt++ {
		var sb strings.Builder
		sb.Grow(roomCodeLen)
		for i := 0; i < roomCodeLen; i++ {
			n, err := rand.Int(rand.Reader, maxIdx)
			if err != nil {
				sb.WriteByte(roomCodeAlphabet[(time.Now().UnixNano()+int64(i))%int64(len(roomCodeAlphabet))])
			} else {
				sb.WriteByte(roomCodeAlphabet[n.Int64()])
			}
		}
		code := sb.String()
		if _, exists := h.rooms[code]; !exists {
			return code
		}
	}
	return fmt.Sprintf("KR%04d", time.Now().Unix()%10000)
}

func sanitizeNickname(raw string) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return "番友"
	}
	runes := []rune(trimmed)
	if len(runes) > 16 {
		return string(runes[:16])
	}
	return trimmed
}

func maxInt64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}
