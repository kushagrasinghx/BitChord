package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"html/template"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"github.com/KabirSinghBhatia/BitChord/backend/clock"
	"github.com/KabirSinghBhatia/BitChord/backend/codes"
	"github.com/KabirSinghBhatia/BitChord/backend/config"
	"github.com/KabirSinghBhatia/BitChord/backend/hub"
	"github.com/KabirSinghBhatia/BitChord/backend/party"
	"github.com/KabirSinghBhatia/BitChord/backend/presence"
	"github.com/KabirSinghBhatia/BitChord/backend/protocol"
)

var (
	store    = party.NewPartyStore()
	hubInst  = hub.NewHub()
	createLimiter = newIPRateLimiter(time.Minute, config.CreateRatePerMinute, config.RateLimitMaxEntries)
	presenceTracker = presence.NewTracker(
		time.Duration(config.PresenceIntervalSec+config.PresenceGraceSec)*time.Second,
		config.PresenceMaxEntries,
	)
	presenceLimiter = newIPRateLimiter(time.Minute, config.PresencePingsPerMinute, config.PresenceRateLimitMaxIPs)
	friendStore     = presence.NewFriendStore()
	upgrader = websocket.Upgrader{
		// Answered only to a browser that offered it with its token (see
		// parseSocketToken); a native client offers no subprotocol and gets none.
		Subprotocols: []string{socketProtocol},
		CheckOrigin: func(r *http.Request) bool {
			origin := r.Header.Get("Origin")
			return origin == "" || config.IsAllowedOrigin(origin)
		},
	}
)

func main() {
	go startHeartbeatTicker()
	go startPresenceSweeper()

	mux := http.NewServeMux()

	// REST endpoints
	mux.HandleFunc("GET /{$}", handleRoot)
	mux.HandleFunc("GET /healthz", handleHealthz)
	mux.HandleFunc("GET /api/time", handleTime)
	mux.HandleFunc("POST /api/parties", handleCreateParty)
	mux.HandleFunc("POST /api/parties/{code}/join", handleJoinParty)
	mux.HandleFunc("GET /api/parties/{code}", handleGetParty)
	mux.HandleFunc("GET /api/parties/{code}/preview", handlePreviewParty)
	mux.HandleFunc("POST /api/parties/{code}/leave", handleLeaveParty)

	// Open-app counter
	mux.HandleFunc("POST /api/presence", handlePresence)
	mux.HandleFunc("GET /api/stats/live", handleLiveStats)
	mux.HandleFunc("GET /api/stats/live/badge.svg", handleLiveBadge)

	// Remote provider config
	mux.HandleFunc("GET /api/config/providers", handleProviderConfig)

	// Friends & live listening profiles
	mux.HandleFunc("POST /api/friends/register", handleFriendsRegister)
	mux.HandleFunc("POST /api/friends/profile", handleFriendsProfile)
	mux.HandleFunc("POST /api/friends/heartbeat", handleFriendsHeartbeat)
	mux.HandleFunc("GET /api/friends", handleFriendsList)
	mux.HandleFunc("POST /api/friends/add", handleFriendsAdd)
	mux.HandleFunc("POST /api/friends/accept", handleFriendsAccept)
	mux.HandleFunc("POST /api/friends/remove", handleFriendsRemove)
	mux.HandleFunc("GET /ws/friends", handleFriendsWebSocket)

	// Web invite endpoint
	mux.HandleFunc("GET /invite/{code}", handleInviteLanding)

	// WebSocket endpoint
	mux.HandleFunc("GET /ws/parties/{code}", handleWebSocket)

	handler := corsMiddleware(mux)

	addr := fmt.Sprintf("0.0.0.0:%d", config.Port)
	log.Printf("BitChord Listen Together (Go) starting on %s...", addr)
	server := &http.Server{
		Addr:              addr,
		Handler:           handler,
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       20 * time.Second,
		WriteTimeout:      20 * time.Second,
		IdleTimeout:       60 * time.Second,
	}
	if err := server.ListenAndServe(); err != nil {
		log.Fatalf("Server stopped: %v", err)
	}
}

func corsMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		origin := r.Header.Get("Origin")
		if origin != "" && config.IsAllowedOrigin(origin) {
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Vary", "Origin")
			w.Header().Set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
			w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization")
		}
		if r.Method == "OPTIONS" {
			if origin != "" && !config.IsAllowedOrigin(origin) {
				http.Error(w, "origin not allowed", http.StatusForbidden)
				return
			}
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

type ipRateLimiter struct {
	mu      sync.Mutex
	window  time.Duration
	limit   int
	maxKeys int
	entries map[string]ipRateEntry
	swept   time.Time
}

type ipRateEntry struct {
	started time.Time
	count   int
}

func newIPRateLimiter(window time.Duration, limit, maxKeys int) *ipRateLimiter {
	return &ipRateLimiter{window: window, limit: limit, maxKeys: maxKeys, entries: make(map[string]ipRateEntry)}
}

func (l *ipRateLimiter) Allow(ip string) bool {
	if l.limit <= 0 {
		return true
	}
	now := time.Now()
	l.mu.Lock()
	defer l.mu.Unlock()
	// Expired entries are also reset on lookup below, so a full sweep only needs
	// to run about once a second, or when the table is full and needs the room.
	if now.Sub(l.swept) >= time.Second || (l.maxKeys > 0 && len(l.entries) >= l.maxKeys) {
		for key, entry := range l.entries {
			if now.Sub(entry.started) >= l.window {
				delete(l.entries, key)
			}
		}
		l.swept = now
	}
	entry := l.entries[ip]
	if entry.started.IsZero() || now.Sub(entry.started) >= l.window {
		if entry.started.IsZero() && l.maxKeys > 0 && len(l.entries) >= l.maxKeys {
			return false
		}
		l.entries[ip] = ipRateEntry{started: now, count: 1}
		return true
	}
	if entry.count >= l.limit {
		return false
	}
	entry.count++
	l.entries[ip] = entry
	return true
}

func clientIP(r *http.Request) string {
	if config.TrustProxy {
		if forwarded := forwardedClientIP(r.Header.Get("X-Forwarded-For")); forwarded != "" {
			return forwarded
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err == nil {
		return host
	}
	return r.RemoteAddr
}

// forwardedClientIP returns the address our own proxy says the request came
// from, or "" when the header cannot be trusted.
//
// The list is append-only as a request passes through proxies, so the *last*
// entry is the one written by the proxy directly in front of us, and every
// entry before it was supplied by the client and may be anything at all. The
// first entry is what an attacker writes to look like somebody else, and
// trusting it made the per-IP limits evadeable by setting a header.
//
// The nearest entry has to parse as an address. If it does not, the header is
// malformed and the caller falls back to the socket address rather than
// guessing which of several unverified values was meant.
func forwardedClientIP(header string) string {
	parts := strings.Split(header, ",")
	for i := len(parts) - 1; i >= 0; i-- {
		candidate := strings.TrimSpace(parts[i])
		if candidate == "" {
			continue
		}
		if host, _, err := net.SplitHostPort(candidate); err == nil {
			candidate = host
		}
		if net.ParseIP(candidate) != nil {
			return candidate
		}
		return ""
	}
	return ""
}

func decodeJSONBody(w http.ResponseWriter, r *http.Request, dst interface{}) bool {
	r.Body = http.MaxBytesReader(w, r.Body, config.RequestMaxBytes)
	defer r.Body.Close()
	decoder := json.NewDecoder(r.Body)
	if err := decoder.Decode(dst); err != nil {
		var maxErr *http.MaxBytesError
		if errors.As(err, &maxErr) {
			jsonError(w, http.StatusRequestEntityTooLarge, "request_too_large", "Request body is too large.")
		} else {
			jsonError(w, http.StatusUnprocessableEntity, "invalid_json", "Malformed JSON body.")
		}
		return false
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_json", "Request body must contain one JSON object.")
		return false
	}
	return true
}

func jsonResponse(w http.ResponseWriter, status int, data interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(data)
}

func jsonError(w http.ResponseWriter, status int, errCode, msg string) {
	jsonResponse(w, status, map[string]string{
		"error":   errCode,
		"message": msg,
	})
}

func parseBearerToken(r *http.Request) string {
	auth := r.Header.Get("Authorization")
	parts := strings.SplitN(auth, " ", 2)
	if len(parts) == 2 && strings.EqualFold(parts[0], "Bearer") {
		return strings.TrimSpace(parts[1])
	}
	return ""
}

// Browsers cannot set headers on a WebSocket handshake, so the web player
// offers its token as a subprotocol instead: "bitchord.v1, bitchord.token.<hex>".
// It still stays out of the URL, and so out of access logs, which is the reason
// the header was chosen; the server answers with "bitchord.v1" alone and never
// echoes the token.
const (
	socketProtocol    = "bitchord.v1"
	socketTokenPrefix = "bitchord.token."
)

// parseSocketToken reads the party token from the Authorization header (the
// apps) or from an offered subprotocol (browsers).
func parseSocketToken(r *http.Request) string {
	if token := parseBearerToken(r); token != "" {
		return token
	}
	for _, protocol := range websocket.Subprotocols(r) {
		if strings.HasPrefix(protocol, socketTokenPrefix) {
			return strings.TrimPrefix(protocol, socketTokenPrefix)
		}
	}
	return ""
}

// REST Handlers

func handleRoot(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"service":    "bitchord-listen-together",
		"members":    store.MemberCount(),
		"parties":    store.Len(),
		"serverMs":   clock.NowMs(),
	})
}

func handleHealthz(w http.ResponseWriter, r *http.Request) {
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"ok":       true,
		"serverMs": clock.NowMs(),
	})
}

func handleTime(w http.ResponseWriter, r *http.Request) {
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"serverMs": clock.NowMs(),
	})
}

// handlePresence takes the open apps' heartbeat:
// {"id": "<install uuid>", "platform": "android"|"pc"|"browser", "open": true|false}.
func handlePresence(w http.ResponseWriter, r *http.Request) {
	if !presenceLimiter.Allow(clientIP(r)) {
		jsonError(w, http.StatusTooManyRequests, "rate_limited", "Too many presence pings from this address.")
		return
	}
	var body struct {
		ID       string `json:"id"`
		Platform string `json:"platform"`
		Open     *bool  `json:"open"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	id, ok := presence.ParseID(body.ID)
	if !ok {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_id", "id must be a UUID.")
		return
	}
	platform, ok := presence.ParsePlatform(body.Platform)
	if !ok {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_platform", "platform must be android, pc or browser.")
		return
	}
	if body.Open == nil {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_open", "open must be true or false.")
		return
	}
	// The native apps send no Origin; only the web player does, and only from a
	// named origin. Refusing every other browser stops any web page from making
	// its visitors post made-up installs from their addresses.
	origin := r.Header.Get("Origin")
	if (platform == presence.Browser) != (origin != "") || (origin != "" && !config.IsAllowedOrigin(origin)) {
		jsonError(w, http.StatusForbidden, "origin_not_allowed", "Presence is only accepted from the apps and the web player.")
		return
	}
	if *body.Open {
		presenceTracker.Ping(id, platform, clock.NowMs())
	} else {
		presenceTracker.Close(id)
	}
	jsonResponse(w, http.StatusOK, map[string]int{"intervalSec": config.PresenceIntervalSec})
}

// handleLiveStats is public on purpose: anyone, including a README badge or
// another site's script, may read how many apps are open.
func handleLiveStats(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Cache-Control", "public, max-age=15")
	jsonResponse(w, http.StatusOK, presenceTracker.Counts())
}

// handleLiveBadge draws the README's "listening now" badge itself. Going
// through shields.io meant its 2-5 minute cache stacked on GitHub's camo
// proxy, so the README trailed the real count by minutes. no-cache here is
// what camo honours, so every README view gets the current number.
//
// The geometry copies shields' for-the-badge render byte for byte: a fixed
// 124.25px label, bold Verdana digits at 8.25px each, 12px padding a side.
func handleLiveBadge(w http.ResponseWriter, r *http.Request) {
	value := fmt.Sprint(presenceTracker.Counts().Online)
	valueWidth := 8.25*float64(len(value)) + 24
	width := 124.25 + valueWidth
	svg := fmt.Sprintf(`<svg xmlns="http://www.w3.org/2000/svg" width="%g" height="28" role="img" aria-label="LISTENING NOW: %s"><title>LISTENING NOW: %s</title><g shape-rendering="crispEdges"><rect width="124.25" height="28" fill="#0d1117"/><rect x="124.25" width="%g" height="28" fill="#fb4f67"/></g><g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" text-rendering="geometricPrecision" font-size="100"><text transform="scale(.1)" x="621.25" y="175" textLength="1002.5">LISTENING NOW</text><text transform="scale(.1)" x="%g" y="175" textLength="%g" font-weight="bold">%s</text></g></svg>`,
		width, value, value, valueWidth, (124.25+valueWidth/2)*10, 82.5*float64(len(value)), value)
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Content-Type", "image/svg+xml;charset=utf-8")
	w.Header().Set("Cache-Control", "no-cache, no-store, must-revalidate, max-age=0")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(svg))
}

// Remote Provider Config

func handleProviderConfig(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "public, max-age=300")
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"version": 1,
		"friends": map[string]interface{}{
			"pollIntervalMs":        25000,
			"offlinePollIntervalMs": 60000,
			"heartbeatIntervalMs":   60000,
			"wsEnabled":             true,
		},
		"providers": map[string]interface{}{
			"cooldownThreshold": 3,
			"cooldownMs":        30000,
			"matchCacheTtlDays": 30,
		},
		"serverMs": clock.NowMs(),
	})
}

// Friends & Live Listening Profiles

type friendConn struct {
	conn    *websocket.Conn
	writeMu sync.Mutex
}

func (fc *friendConn) writeJSON(v interface{}) error {
	fc.writeMu.Lock()
	defer fc.writeMu.Unlock()
	_ = fc.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	return fc.conn.WriteJSON(v)
}

var (
	friendSocketsMu sync.RWMutex
	friendSockets   = make(map[string]map[*friendConn]struct{})
)

func attachFriendSocket(friendCode string, fc *friendConn) {
	friendSocketsMu.Lock()
	defer friendSocketsMu.Unlock()
	if friendSockets[friendCode] == nil {
		friendSockets[friendCode] = make(map[*friendConn]struct{})
	}
	friendSockets[friendCode][fc] = struct{}{}
}

func detachFriendSocket(friendCode string, fc *friendConn) {
	friendSocketsMu.Lock()
	defer friendSocketsMu.Unlock()
	if conns := friendSockets[friendCode]; conns != nil {
		delete(conns, fc)
		if len(conns) == 0 {
			delete(friendSockets, friendCode)
		}
	}
}

func notifyFriendsDirty(codes ...string) {
	seen := make(map[string]bool, len(codes))
	targets := make([]*friendConn, 0, len(codes))
	friendSocketsMu.RLock()
	for _, code := range codes {
		if code == "" || seen[code] {
			continue
		}
		seen[code] = true
		for fc := range friendSockets[code] {
			targets = append(targets, fc)
		}
	}
	friendSocketsMu.RUnlock()

	if len(targets) == 0 {
		return
	}
	frame := map[string]interface{}{
		"type":     "friends_dirty",
		"serverMs": clock.NowMs(),
	}
	for _, fc := range targets {
		_ = fc.writeJSON(frame)
	}
}

func notifyFriendsForToken(token string, extraCodes ...string) {
	self, friends, _ := friendStore.Snapshot(token)
	codes := make([]string, 0, len(friends)+len(extraCodes)+1)
	if self != nil {
		codes = append(codes, self.FriendCode)
	}
	for _, f := range friends {
		codes = append(codes, f.FriendCode)
	}
	codes = append(codes, extraCodes...)
	if len(codes) > 0 {
		go notifyFriendsDirty(codes...)
	}
}

func handleFriendsWebSocket(w http.ResponseWriter, r *http.Request) {
	token := parseSocketToken(r)
	if token == "" {
		http.Error(w, "missing token", http.StatusUnauthorized)
		return
	}
	self := friendStore.Authenticate(token)
	if self == nil {
		http.Error(w, "unauthorized", http.StatusUnauthorized)
		return
	}
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		log.Printf("Friends WebSocket upgrade failed: %v", err)
		return
	}
	conn.SetReadLimit(config.WebSocketMaxBytes)
	_ = conn.SetReadDeadline(time.Now().Add(time.Duration(config.ConnectionIdleMs) * time.Millisecond))

	fc := &friendConn{conn: conn}
	attachFriendSocket(self.FriendCode, fc)
	defer func() {
		detachFriendSocket(self.FriendCode, fc)
		_ = conn.Close()
	}()

	_ = fc.writeJSON(map[string]interface{}{
		"type":       "friends_ready",
		"friendCode": self.FriendCode,
		"serverMs":   clock.NowMs(),
	})

	for {
		var raw map[string]interface{}
		if err := conn.ReadJSON(&raw); err != nil {
			break
		}
		_ = conn.SetReadDeadline(time.Now().Add(time.Duration(config.ConnectionIdleMs) * time.Millisecond))
		if kind, _ := raw["type"].(string); kind == protocol.FramePing {
			_ = fc.writeJSON(map[string]interface{}{
				"type":     protocol.FramePong,
				"clientMs": raw["clientMs"],
				"serverMs": clock.NowMs(),
			})
		}
	}
}

func handleFriendsRegister(w http.ResponseWriter, r *http.Request) {
	if !presenceLimiter.Allow(clientIP(r)) {
		jsonError(w, http.StatusTooManyRequests, "rate_limited", "Too many requests from this address.")
		return
	}
	var body struct {
		DisplayName string  `json:"displayName"`
		AvatarUrl   *string `json:"avatarUrl"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	p := friendStore.Register(body.DisplayName, body.AvatarUrl, parseBearerToken(r), clock.NowMs())
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"token":   p.Token,
		"profile": p.ToSelfWire(),
	})
}

func handleFriendsProfile(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	var body struct {
		DisplayName    *string               `json:"displayName"`
		AvatarUrl      *string               `json:"avatarUrl"`
		Bio            *string               `json:"bio"`
		Anthem         *presence.SharedTrack `json:"anthem"`
		ClearAnthem    bool                  `json:"clearAnthem"`
		TopArtists     []string              `json:"topArtists"`
		MoodTag        *string               `json:"moodTag"`
		ShareActivity  *bool                 `json:"shareActivity"`
		PrivateSession *bool                 `json:"privateSession"`
		PartyCode      *string               `json:"partyCode"`
		ClearParty     bool                  `json:"clearParty"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	p := friendStore.UpdateProfile(token, presence.ProfileUpdate{
		DisplayName:    body.DisplayName,
		AvatarUrl:      body.AvatarUrl,
		Bio:            body.Bio,
		Anthem:         body.Anthem,
		ClearAnthem:    body.ClearAnthem,
		TopArtists:     body.TopArtists,
		MoodTag:        body.MoodTag,
		ShareActivity:  body.ShareActivity,
		PrivateSession: body.PrivateSession,
		PartyCode:      body.PartyCode,
		ClearParty:     body.ClearParty,
	}, clock.NowMs())
	if p == nil {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	}
	notifyFriendsForToken(token)
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"profile": p.ToSelfWire(),
	})
}

func handleFriendsHeartbeat(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	var body struct {
		NowPlaying *presence.SharedTrack `json:"nowPlaying"`
		IsPlaying  bool                  `json:"isPlaying"`
		PartyCode  *string               `json:"partyCode"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	p := friendStore.Heartbeat(token, body.NowPlaying, body.IsPlaying, body.PartyCode, clock.NowMs())
	if p == nil {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	}
	notifyFriendsForToken(token)
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"ok":      true,
		"profile": p.ToSelfWire(),
	})
}

func handleFriendsList(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	self, friends, incoming := friendStore.Snapshot(token)
	if self == nil {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	}
	friendsWire := make([]map[string]interface{}, 0, len(friends))
	for _, f := range friends {
		friendsWire = append(friendsWire, f.ToFriendWire())
	}
	incomingWire := make([]map[string]interface{}, 0, len(incoming))
	for _, f := range incoming {
		incomingWire = append(incomingWire, f.ToFriendWire())
	}
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"self":     self.ToSelfWire(),
		"friends":  friendsWire,
		"incoming": incomingWire,
		"serverMs": clock.NowMs(),
	})
}

func handleFriendsAdd(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	var body struct {
		FriendCode string `json:"friendCode"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	status, target := friendStore.AddFriend(token, body.FriendCode)
	switch status {
	case "unauthorized":
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	case "invalid_code":
		jsonError(w, http.StatusUnprocessableEntity, "invalid_code", "Enter a valid BitChord friend code (e.g. BC-XXXX-XXXX).")
		return
	case "not_found":
		jsonError(w, http.StatusNotFound, "not_found", "No listener found with that friend code.")
		return
	}
	var friendWire interface{}
	if target != nil {
		friendWire = target.ToFriendWire()
		notifyFriendsForToken(token, target.FriendCode)
	}
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"status": status,
		"friend": friendWire,
	})
}

func handleFriendsAccept(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	var body struct {
		FriendCode string `json:"friendCode"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	if friendStore.Authenticate(token) == nil {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	}
	ok, target := friendStore.AcceptFriend(token, body.FriendCode)
	if !ok {
		jsonError(w, http.StatusNotFound, "request_not_found", "No pending friend request for that code.")
		return
	}
	var friendWire interface{}
	if target != nil {
		friendWire = target.ToFriendWire()
		notifyFriendsForToken(token, target.FriendCode)
	}
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"ok":     true,
		"friend": friendWire,
	})
}

func handleFriendsRemove(w http.ResponseWriter, r *http.Request) {
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}
	var body struct {
		FriendCode string `json:"friendCode"`
	}
	if !decodeJSONBody(w, r, &body) {
		return
	}
	if friendStore.Authenticate(token) == nil {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Unknown friend profile token.")
		return
	}
	removed := friendStore.RemoveFriend(token, body.FriendCode)
	if removed {
		notifyFriendsForToken(token, presence.NormaliseFriendCode(body.FriendCode))
	}
	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"ok": removed,
	})
}

func handleCreateParty(w http.ResponseWriter, r *http.Request) {
	if !createLimiter.Allow(clientIP(r)) {
		jsonError(w, http.StatusTooManyRequests, "create_rate_limited", "You can create up to two parties per minute. Please try again shortly.")
		return
	}
	var req protocol.JoinRequest
	if !decodeJSONBody(w, r, &req) {
		return
	}
	if err := req.Validate(); err != nil {
		jsonError(w, http.StatusUnprocessableEntity, "validation_error", err.Error())
		return
	}

	maxMembers := 5
	if req.MaxMembers != nil { maxMembers = *req.MaxMembers }
	p, err := store.CreateWithLimits(config.MaxParties, maxMembers)
	if err != nil {
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusInternalServerError, "server_error", "Failed to create party.")
		return
	}
	// This must be present in the creation response. Waiting for the first
	// WebSocket control can lose the setting before that socket is established.
	if req.AutoplayEnabled != nil {
		p.Playback.AutoplayEnabled = *req.AutoplayEnabled
	}

	p.Lock()
	// A brand-new party has no member for this device yet, so there is nothing
	// to authenticate against; the token is issued by this call.
	m, err := p.Join(req.UserId, req.DeviceId, req.DisplayName, req.AvatarUrl, "")
	if err != nil {
		p.Unlock()
		store.Drop(p.Code)
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusInternalServerError, "server_error", err.Error())
		return
	}
	partyWire := p.ToWire()
	youWire := m.ToWire()
	token := m.Token
	code := p.Code
	p.Unlock()

	jsonResponse(w, http.StatusCreated, map[string]interface{}{
		"code":  code,
		"token": token,
		"you":   youWire,
		"party": partyWire,
	})
}

func handleJoinParty(w http.ResponseWriter, r *http.Request) {
	code := r.PathValue("code")
	var req protocol.JoinRequest
	if !decodeJSONBody(w, r, &req) {
		return
	}
	if err := req.Validate(); err != nil {
		jsonError(w, http.StatusUnprocessableEntity, "validation_error", err.Error())
		return
	}

	p, err := store.Get(code)
	if err != nil {
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusNotFound, "no_such_party", "No party with that code.")
		return
	}

	p.Lock()
	// The credential travels in the Authorization header rather than the body: it
	// is the token this membership was issued, and a device id alone no longer
	// reclaims it.
	m, err := p.Join(req.UserId, req.DeviceId, req.DisplayName, req.AvatarUrl, parseBearerToken(r))
	if err != nil {
		p.Unlock()
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusInternalServerError, "server_error", err.Error())
		return
	}
	partyWire := p.ToWire()
	youWire := m.ToWire()
	token := m.Token
	pCode := p.Code
	p.Unlock()

	jsonResponse(w, http.StatusOK, map[string]interface{}{
		"code":  pCode,
		"token": token,
		"you":   youWire,
		"party": partyWire,
	})
}

// handlePreviewParty answers who is in a party, without a token and without
// joining it.
//
// Deliberately unauthenticated: the whole point is to let somebody who has been
// handed a code see who they would be joining before they commit a device slot
// to it. What it discloses — display names, avatars, how full the party is — is
// exactly what joining would disclose a second later, and anyone holding a code
// can join. What it does not disclose is what the party is playing, its queue,
// member or user ids, or anything that would let a caller act on the party.
//
// Not rate-limited beyond the service-wide limits: it takes no locks it does
// not release, allocates a short slice, and creates nothing.
func handlePreviewParty(w http.ResponseWriter, r *http.Request) {
	code := r.PathValue("code")
	p, err := store.Get(code)
	if err != nil {
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusNotFound, "no_such_party", "No party with that code.")
		return
	}

	p.Lock()
	// Joined order, as the snapshot uses: the caller draws the first few faces
	// and counts the rest, so which faces those are must not change between two
	// reads of an unchanged party.
	ordered := make([]*party.Member, 0, len(p.Members))
	for _, m := range p.Members {
		ordered = append(ordered, m)
	}
	sort.Slice(ordered, func(i, j int) bool {
		return ordered[i].JoinedAtMs < ordered[j].JoinedAtMs
	})
	members := make([]map[string]interface{}, 0, len(ordered))
	hostName := ""
	for _, m := range ordered {
		members = append(members, map[string]interface{}{
			"displayName": m.DisplayName,
			"avatarUrl":   m.AvatarUrl,
			"isHost":      m.IsHost,
		})
		if m.IsHost {
			hostName = m.DisplayName
		}
	}
	preview := map[string]interface{}{
		"code":        p.Code,
		"hostName":    hostName,
		"memberCount": len(p.Members),
		"maxMembers":  p.MaxMembers,
		"isFull":      len(p.Members) >= p.MaxMembers,
		"members":     members,
	}
	p.Unlock()

	jsonResponse(w, http.StatusOK, preview)
}

func handleGetParty(w http.ResponseWriter, r *http.Request) {
	code := r.PathValue("code")
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}

	p, err := store.Get(code)
	if err != nil {
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusNotFound, "no_such_party", "No party with that code.")
		return
	}

	p.Lock()
	_, err = p.Authenticate(token)
	if err != nil {
		p.Unlock()
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Bad token.")
		return
	}
	partyWire := p.ToWire()
	p.Unlock()

	jsonResponse(w, http.StatusOK, partyWire)
}

func handleLeaveParty(w http.ResponseWriter, r *http.Request) {
	code := r.PathValue("code")
	token := parseBearerToken(r)
	if token == "" {
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Missing bearer token.")
		return
	}

	p, err := store.Get(code)
	if err != nil {
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusNotFound, "no_such_party", "No party with that code.")
		return
	}

	p.Lock()
	member, err := p.Authenticate(token)
	if err != nil {
		p.Unlock()
		if pe, ok := err.(*party.PartyError); ok {
			jsonError(w, pe.Status, pe.Code, pe.Message)
			return
		}
		jsonError(w, http.StatusUnauthorized, "unauthorized", "Bad token.")
		return
	}

	memberId := member.MemberId
	p.Remove(memberId)
	membersFrame := membersFrame(p)
	p.Unlock()

	// Notify room and drop leaving member socket
	hubInst.Send(p.Code, memberId, map[string]interface{}{
		"type":   protocol.FrameBye,
		"reason": "left",
	})
	hubInst.CloseMember(p.Code, memberId)
	hubInst.Broadcast(p.Code, membersFrame, memberId)

	jsonResponse(w, http.StatusOK, map[string]bool{"ok": true})
}

// Web Invite Landing Handler

type invitePageData struct {
	Code              string
	DeepLink          string
	IntentURI         template.URL
	SafeDeepLink      template.URL
	ServerOrigin      string
	CurrentSongTitle  string
	CurrentSongArtist string
	MemberCount       int
	IsActive          bool
}

var inviteTemplate = template.Must(template.New("invite").Parse(`<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>BitChord Listen Together - Party {{.Code}}</title>
    <style>
        * { box-sizing: border-box; margin: 0; padding: 0; }
        body {
            background-color: #0b0b0e;
            color: #f3f3f7;
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
            min-height: 100vh;
            display: flex;
            align-items: center;
            justify-content: center;
            padding: 24px;
        }
        .container {
            background: rgba(22, 22, 30, 0.85);
            backdrop-filter: blur(24px);
            -webkit-backdrop-filter: blur(24px);
            border: 1px solid rgba(255, 255, 255, 0.08);
            border-radius: 28px;
            max-width: 440px;
            width: 100%;
            padding: 36px 28px;
            text-align: center;
            box-shadow: 0 20px 50px rgba(0, 0, 0, 0.5), 0 0 40px rgba(124, 77, 255, 0.1);
        }
        .badge {
            display: inline-flex;
            align-items: center;
            gap: 6px;
            background: rgba(124, 77, 255, 0.15);
            color: #b388ff;
            font-size: 13px;
            font-weight: 600;
            padding: 6px 14px;
            border-radius: 9999px;
            margin-bottom: 20px;
            letter-spacing: 0.5px;
        }
        .badge-dot {
            width: 8px;
            height: 8px;
            background: #00e676;
            border-radius: 50%;
            box-shadow: 0 0 8px #00e676;
        }
        .badge-dot.offline {
            background: #ff5252;
            box-shadow: 0 0 8px #ff5252;
        }
        h1 {
            font-size: 24px;
            font-weight: 700;
            margin-bottom: 8px;
            letter-spacing: -0.5px;
        }
        .subtitle {
            color: #9e9ea7;
            font-size: 15px;
            line-height: 1.5;
            margin-bottom: 28px;
        }
        .code-box {
            background: rgba(255, 255, 255, 0.04);
            border: 1px solid rgba(255, 255, 255, 0.1);
            border-radius: 18px;
            padding: 16px 20px;
            margin-bottom: 28px;
        }
        .code-label {
            font-size: 12px;
            color: #71717a;
            text-transform: uppercase;
            letter-spacing: 1.5px;
            margin-bottom: 6px;
        }
        .code-val {
            font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
            font-size: 32px;
            font-weight: 800;
            letter-spacing: 6px;
            color: #ffffff;
        }
        .now-playing {
            font-size: 14px;
            color: #d1d1d6;
            margin-top: 10px;
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
        }
        .btn {
            display: block;
            width: 100%;
            padding: 16px 24px;
            background: linear-gradient(135deg, #7c4dff 0%, #3d5afe 100%);
            color: #ffffff;
            font-size: 16px;
            font-weight: 600;
            text-decoration: none;
            border-radius: 16px;
            border: none;
            cursor: pointer;
            transition: transform 0.15s ease, opacity 0.15s ease;
            box-shadow: 0 8px 24px rgba(124, 77, 255, 0.35);
        }
        .btn:hover {
            transform: translateY(-1px);
            opacity: 0.95;
        }
        .btn:active {
            transform: scale(0.98);
        }
        .footer-note {
            margin-top: 24px;
            font-size: 13px;
            color: #71717a;
            line-height: 1.5;
        }
        .footer-note a {
            color: #b388ff;
            text-decoration: none;
        }
        .footer-note a:hover {
            text-decoration: underline;
        }
    </style>
</head>
<body>
    <div class="container">
        {{if .IsActive}}
            <div class="badge">
                <span class="badge-dot"></span>
                <span>Listen Together • {{.MemberCount}} in party</span>
            </div>
            <h1>Join the Music Party</h1>
            <p class="subtitle">Opening BitChord to sync playback in real time.</p>
            <div class="code-box">
                <div class="code-label">Party Code</div>
                <div class="code-val">{{.Code}}</div>
                {{if .CurrentSongTitle}}
                    <div class="now-playing">🎵 {{.CurrentSongTitle}} - {{.CurrentSongArtist}}</div>
                {{end}}
            </div>
            <a id="joinBtn" href="{{.IntentURI}}" class="btn">Join Party in BitChord</a>
            <p class="footer-note">
                Didn’t open automatically? Tap the button above.<br>
                Don't have BitChord yet? <a href="https://github.com/kushagrasinghx/BitChord/releases" target="_blank" rel="noopener">Download it here</a>.
            </p>
            <script>
                var intentUri = {{.IntentURI}};
                var deepLink = {{.SafeDeepLink}};
                function launch() {
                    if (/Android/i.test(navigator.userAgent)) {
                        window.location.href = intentUri;
                    } else {
                        window.location.href = deepLink;
                    }
                }
                setTimeout(launch, 100);
            </script>
        {{else}}
            <div class="badge">
                <span class="badge-dot offline"></span>
                <span>Party Inactive</span>
            </div>
            <h1>Party Not Found</h1>
            <p class="subtitle">This party code has expired or does not exist on this server.</p>
            <div class="code-box">
                <div class="code-label">Party Code</div>
                <div class="code-val" style="color: #a1a1aa;">{{.Code}}</div>
            </div>
            <p class="footer-note">
                Please ask the host for a new invite link or check your server configuration.
            </p>
        {{end}}
    </div>
</body>
</html>`))

func requestOrigin(r *http.Request) string {
	if config.PublicOrigin != "" {
		return config.PublicOrigin
	}
	proto := "http"
	if r.TLS != nil {
		proto = "https"
	}
	if config.TrustProxy {
		if forwardedProto := r.Header.Get("X-Forwarded-Proto"); forwardedProto != "" {
			proto = strings.TrimSpace(strings.Split(forwardedProto, ",")[0])
		}
	}
	host := r.Host
	if host == "" {
		host = "localhost"
	}
	return fmt.Sprintf("%s://%s", proto, host)
}

func handleInviteLanding(w http.ResponseWriter, r *http.Request) {
	code := codes.Normalise(r.PathValue("code"))
	origin := requestOrigin(r)
	w.Header().Set("Content-Type", "text/html; charset=utf-8")

	if len(code) != codes.CodeLength {
		w.WriteHeader(http.StatusBadRequest)
		_ = inviteTemplate.Execute(w, invitePageData{
			Code:     html.EscapeString(r.PathValue("code")),
			IsActive: false,
		})
		return
	}

	p := store.Find(code)
	if p == nil {
		w.WriteHeader(http.StatusNotFound)
		_ = inviteTemplate.Execute(w, invitePageData{
			Code:     code,
			IsActive: false,
		})
		return
	}

	deepLink := fmt.Sprintf("bitchord://party/%s?server=%s", url.PathEscape(code), url.QueryEscape(origin))
	intentURI := fmt.Sprintf("intent://party/%s?server=%s#Intent;scheme=bitchord;end", url.PathEscape(code), url.QueryEscape(origin))

	currentSongTitle := ""
	currentSongArtist := ""
	p.Lock()
	if p.Playback != nil && p.Playback.Track != nil {
		currentSongTitle = p.Playback.Track.Title
		currentSongArtist = p.Playback.Track.Artist
	}
	memberCount := len(p.Members)
	p.Unlock()

	w.WriteHeader(http.StatusOK)
	_ = inviteTemplate.Execute(w, invitePageData{
		Code:              code,
		DeepLink:          deepLink,
		IntentURI:         template.URL(intentURI),
		SafeDeepLink:      template.URL(deepLink),
		ServerOrigin:      origin,
		CurrentSongTitle:  currentSongTitle,
		CurrentSongArtist: currentSongArtist,
		MemberCount:       memberCount,
		IsActive:          true,
	})
}

// WebSocket Handler

func handleWebSocket(w http.ResponseWriter, r *http.Request) {
	code := r.PathValue("code")
	token := parseSocketToken(r)
	if token == "" {
		http.Error(w, "missing token", http.StatusUnauthorized)
		return
	}

	p, err := store.Get(code)
	if err != nil {
		http.Error(w, "no such party", http.StatusNotFound)
		return
	}

	p.Lock()
	member, err := p.Authenticate(token)
	if err != nil {
		p.Unlock()
		http.Error(w, "bad token", http.StatusUnauthorized)
		return
	}
	p.Unlock()

	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		log.Printf("WebSocket upgrade failed: %v", err)
		return
	}
	conn.SetReadLimit(config.WebSocketMaxBytes)
	_ = conn.SetReadDeadline(time.Now().Add(time.Duration(config.ConnectionIdleMs) * time.Millisecond))

	p.Lock()
	p.MarkConnected(member, true)
	p.Unlock()

	sc := hubInst.Attach(p.Code, member.MemberId, conn)

	// Send welcome frame
	p.Lock()
	welcome := map[string]interface{}{
		"type":     protocol.FrameWelcome,
		"you":      member.ToWire(),
		"party":    p.ToWire(),
		"serverMs": clock.NowMs(),
	}
	membersF := membersFrame(p)
	p.Unlock()

	_ = sc.WriteJSON(welcome)
	hubInst.Broadcast(p.Code, membersF, "")

	// Read loop
	defer func() {
		hubInst.Detach(p.Code, member.MemberId, sc)
		_ = sc.Close()

		p.Lock()
		p.MarkConnected(member, false)
		mFrame := membersFrame(p)
		p.Unlock()

		hubInst.Broadcast(p.Code, mFrame, "")
	}()

	for {
		var raw map[string]interface{}
		if err := conn.ReadJSON(&raw); err != nil {
			break
		}
		_ = conn.SetReadDeadline(time.Now().Add(time.Duration(config.ConnectionIdleMs) * time.Millisecond))
		handleSocketFrame(p, member, sc, raw)
	}
}

func handleSocketFrame(p *party.Party, member *party.Member, sc *hub.SafeConn, frame map[string]interface{}) {
	kind, _ := frame["type"].(string)
	if kind == "" {
		return
	}

	p.Lock()
	defer p.Unlock()
	// The socket was authenticated once, at the handshake. A member who has
	// since left or been removed no longer speaks for the party, and a removed
	// host would otherwise keep its host powers after a new host was chosen.
	if p.Members[member.MemberId] != member {
		return
	}
	if !p.SpendFrameBudget(member) {
		_ = sc.WriteJSON(map[string]interface{}{
			"type": protocol.FrameError, "error": "rate_limited", "message": "Too many messages at once.",
		})
		return
	}

	member.LastSeenMs = clock.NowMs()

	switch kind {
	case protocol.FramePing:
		_ = sc.WriteJSON(map[string]interface{}{
			"type":     protocol.FramePong,
			"clientMs": frame["clientMs"],
			"serverMs": clock.NowMs(),
		})

	case protocol.FrameSync:
		_ = sc.WriteJSON(stateFrame(p))

	case protocol.FrameSyncQueue:
		_ = sc.WriteJSON(queueFrame(p))

	case protocol.FrameReport:
		// Playhead position report from client for monitoring
		if posNum, ok := frame["positionMs"].(float64); ok && p.Playback.IsPlaying {
			drift := int64(posNum) - p.Playback.PositionAt(clock.NowMs())
			if drift > 1500 || drift < -1500 {
				log.Printf("party %s: %s drifted %dms", p.Code, member.DisplayName, drift)
			}
		}

	case protocol.FrameControl:
		if !p.SpendControlBudget(member) {
			_ = sc.WriteJSON(map[string]interface{}{
				"type":    protocol.FrameError,
				"error":   "rate_limited",
				"message": "Too many controls at once.",
			})
			return
		}

		queueBefore := p.Playback.QueueSeq
		action, _ := frame["action"].(string)
		success, errCode, errMsg := applyControl(p, member, action, frame)
		if success {
			p.Touch()
			// If queue changed, broadcast queue first
			if p.Playback.QueueSeq != queueBefore {
				hubInst.Broadcast(p.Code, queueFrame(p), "")
			}
			hubInst.Broadcast(p.Code, stateFrame(p), "")
			if action == protocol.ActionKick ||
				action == protocol.ActionSetMaxMembers ||
				action == protocol.ActionSetHostOnlyControl {
				hubInst.Broadcast(p.Code, membersFrame(p), "")
			}
			hubInst.Broadcast(p.Code, activityFrame(member, action, frame), "")
		} else if errCode != "" {
			_ = sc.WriteJSON(map[string]interface{}{
				"type":    protocol.FrameError,
				"error":   errCode,
				"message": errMsg,
			})
		}
	}
}

func applyControl(p *party.Party, member *party.Member, action string, frame map[string]interface{}) (bool, string, string) {
	// Enforced here rather than left to the clients. An app that hides its own
	// next button is a courtesy; this is what actually stops a listener's
	// device — a stale build, a backgrounded one still echoing an old intent,
	// or something else entirely — from moving the music for everybody.
	if protocol.ControlActions[action] && !p.MayControl(member) {
		return false, "host_only", "Only the host can control the music in this party."
	}

	var posPtr *int64
	if pos, ok := frame["positionMs"].(float64); ok {
		pVal := int64(pos)
		posPtr = &pVal
	}

	switch action {
	case protocol.ActionPlay:
		p.Playback.Play(&member.MemberId, posPtr)
		return true, "", ""

	case protocol.ActionPause:
		p.Playback.Pause(&member.MemberId, posPtr)
		return true, "", ""

	case protocol.ActionSeek:
		if posPtr == nil {
			return false, "missing_position", "seek requires positionMs"
		}
		p.Playback.Seek(&member.MemberId, *posPtr)
		return true, "", ""

	case protocol.ActionSetTrack:
		trackMap, _ := frame["track"].(map[string]interface{})
		t := party.TrackFromWire(trackMap)
		if t == nil {
			return false, "invalid_track", "Track must include videoId"
		}
		pos := int64(0)
		if posPtr != nil {
			pos = *posPtr
		}
		isPlaying := true
		if pVal, ok := frame["isPlaying"].(bool); ok {
			isPlaying = pVal
		}
		var qIndexPtr *int
		if qIndex, ok := frame["queueIndex"].(float64); ok {
			qi := int(qIndex)
			qIndexPtr = &qi
		}
		p.Playback.SetTrack(&member.MemberId, t, pos, isPlaying, qIndexPtr, &member.DisplayName)
		return true, "", ""

	case protocol.ActionSetQueue:
		itemsRaw, _ := frame["queue"].([]interface{})
		var tracks []*party.Track
		for _, item := range itemsRaw {
			if m, ok := item.(map[string]interface{}); ok {
				if tr := party.TrackFromWire(m); tr != nil {
					tracks = append(tracks, tr)
				}
			}
		}
		qIdx := -1
		if idxNum, ok := frame["queueIndex"].(float64); ok {
			qIdx = int(idxNum)
		}
		p.Playback.SetQueue(&member.MemberId, tracks, qIdx)
		return true, "", ""

	case protocol.ActionQueueAdd:
		var tracksToAdd []*party.Track
		if singleMap, ok := frame["track"].(map[string]interface{}); ok {
			if tr := party.TrackFromWire(singleMap); tr != nil {
				tracksToAdd = append(tracksToAdd, tr)
			}
		} else if itemsRaw, ok := frame["tracks"].([]interface{}); ok {
			for _, item := range itemsRaw {
				if m, ok := item.(map[string]interface{}); ok {
					if tr := party.TrackFromWire(m); tr != nil {
						tracksToAdd = append(tracksToAdd, tr)
					}
				}
			}
		}
		playNext, _ := frame["playNext"].(bool)
		ok, reason := p.Playback.AddUpcoming(&member.MemberId, tracksToAdd, playNext)
		if !ok {
			if reason == "queue_full" {
				return false, "queue_full", fmt.Sprintf("Queue is full (maximum %d upcoming songs).", config.MaxUpcomingQueue)
			}
			return false, reason, "Could not add track to queue."
		}
		return true, "", ""

	case protocol.ActionQueueRemove:
		vid, _ := frame["videoId"].(string)
		if vid == "" {
			if idxNum, ok := frame["index"].(float64); ok {
				idx := int(idxNum)
				if idx >= 0 && idx < len(p.Playback.Queue) {
					vid = p.Playback.Queue[idx].VideoId
				}
			}
		}
		if vid == "" {
			return false, "missing_track", "queueRemove requires videoId or index"
		}
		if !p.Playback.RemoveUpcoming(&member.MemberId, vid) {
			return false, "not_found", "Track is not in the upcoming queue"
		}
		return true, "", ""

	case protocol.ActionQueueClear:
		if !p.Playback.ClearUpcoming(&member.MemberId) {
			return false, "no_upcoming", "No upcoming tracks to clear"
		}
		return true, "", ""

	case protocol.ActionQueueMove:
		fromNum, okFrom := frame["fromIndex"].(float64)
		toNum, okTo := frame["toIndex"].(float64)
		if !okFrom || !okTo {
			return false, "missing_indices", "queueMove requires fromIndex and toIndex"
		}
		var videoId string
		if v, ok := frame["videoId"].(string); ok {
			videoId = v
		}
		if !p.Playback.MoveUpcoming(&member.MemberId, int(fromNum), int(toNum), videoId) {
			return false, "invalid_move", "Invalid queue move indices"
		}
		return true, "", ""

	case protocol.ActionQueueVote:
		vid, _ := frame["videoId"].(string)
		if vid == "" {
			return false, "missing_track", "queueVote requires videoId"
		}
		if !p.Playback.VoteUpcoming(&member.MemberId, vid) {
			return false, "not_found", "Track is not in the upcoming queue"
		}
		return true, "", ""

	case protocol.ActionNext:
		if !p.Playback.Step(&member.MemberId, 1, &member.DisplayName) {
			return false, "end_of_queue", "Already at the end of the queue."
		}
		return true, "", ""

	case protocol.ActionPrevious:
		if !p.Playback.Step(&member.MemberId, -1, &member.DisplayName) {
			return false, "start_of_queue", "Already at the beginning of the queue."
		}
		return true, "", ""

	case protocol.ActionSetMaxMembers:
		value, ok := frame["maxMembers"].(float64)
		if !ok { return false, "invalid_capacity", "Choose a party size between 2 and 10." }
		if err := p.SetMaxMembers(member, int(value)); err != nil {
			pe := err.(*party.PartyError)
			return false, pe.Code, pe.Message
		}
		return true, "", ""

	case protocol.ActionSetAutoplay:
		enabled, ok := frame["enabled"].(bool)
		if !ok {
			return false, "invalid_autoplay", "AutoPlay must be enabled or disabled."
		}
		p.Playback.SetAutoplay(&member.MemberId, enabled)
		return true, "", ""

	case protocol.ActionSetHostOnlyControl:
		enabled, ok := frame["enabled"].(bool)
		if !ok {
			return false, "invalid_control_policy", "Host-only control must be enabled or disabled."
		}
		if err := p.SetHostOnlyControl(member, enabled); err != nil {
			pe := err.(*party.PartyError)
			return false, pe.Code, pe.Message
		}
		return true, "", ""

	case protocol.ActionKick:
		targetID, _ := frame["memberId"].(string)
		if !member.IsHost { return false, "host_only", "Only the host can remove listeners." }
		if targetID == "" || targetID == member.MemberId { return false, "invalid_member", "Choose another listener to remove." }
		if p.Remove(targetID) == nil { return false, "not_found", "That listener is no longer in this party." }
		hubInst.Send(p.Code, targetID, map[string]interface{}{
			"type":    protocol.FrameBye,
			"reason":  "kicked",
			"message": "The host removed you from this party.",
		})
		hubInst.CloseMember(p.Code, targetID)
		return true, "", ""

	default:
		return false, "unknown_action", fmt.Sprintf("Unknown control action '%s'", action)
	}
}

// Frame builders

func stateFrame(p *party.Party) map[string]interface{} {
	return map[string]interface{}{
		"type":     protocol.FrameState,
		"playback": p.Playback.ToWire(clock.NowMs()),
		"serverMs": clock.NowMs(),
	}
}

func activityFrame(member *party.Member, action string, frame map[string]interface{}) map[string]interface{} {
	detail := action
	trackTitle := func(raw interface{}) string {
		track, _ := raw.(map[string]interface{})
		title, _ := track["title"].(string)
		return title
	}
	switch action {
	case protocol.ActionSetTrack:
		if title := trackTitle(frame["track"]); title != "" { detail = "Changed the song to \"" + title + "\"" }
	case protocol.ActionQueueAdd:
		if tracks, ok := frame["tracks"].([]interface{}); ok && len(tracks) > 0 {
			title := trackTitle(tracks[0])
			if title != "" {
				if len(tracks) == 1 { detail = "Added \"" + title + "\" to the queue" } else { detail = fmt.Sprintf("Added \"%s\" and %d more to the queue", title, len(tracks)-1) }
			}
		}
	case protocol.ActionSetQueue:
		if tracks, ok := frame["queue"].([]interface{}); ok { detail = fmt.Sprintf("Replaced the queue with %d tracks", len(tracks)) }
	case protocol.ActionQueueRemove: detail = "Removed a track from the queue"
	case protocol.ActionQueueClear: detail = "Cleared upcoming tracks"
	case protocol.ActionQueueMove: detail = "Reordered the upcoming queue"
	case protocol.ActionQueueVote: detail = "Voted on an upcoming song"
	case protocol.ActionNext: detail = "Skipped to the next song"
	case protocol.ActionPrevious: detail = "Went back to the previous song"
	case protocol.ActionPlay: detail = "Started playback"
	case protocol.ActionPause: detail = "Paused playback"
	case protocol.ActionSeek: detail = "Changed the playback position"
	case protocol.ActionKick: detail = "Removed a listener from the party"
	case protocol.ActionSetMaxMembers: detail = "Changed the party size"
	case protocol.ActionSetAutoplay: detail = "Changed AutoPlay"
	}
	return map[string]interface{}{"type": protocol.FrameActivity, "action": action, "by": member.DisplayName, "detail": detail, "atMs": clock.NowMs()}
}

func queueFrame(p *party.Party) map[string]interface{} {
	return map[string]interface{}{
		"type":     protocol.FrameQueue,
		"queue":    p.Playback.QueueToWire(),
		"serverMs": clock.NowMs(),
	}
}

func membersFrame(p *party.Party) map[string]interface{} {
	membersList := make([]map[string]interface{}, 0, len(p.Members))
	for _, m := range p.Members {
		membersList = append(membersList, m.ToWire())
	}
	return map[string]interface{}{
		"type":            protocol.FrameMembers,
		"members":         membersList,
		"maxMembers":      p.MaxMembers,
		"hostOnlyControl": p.HostOnlyControl,
		"serverMs":        clock.NowMs(),
	}
}

// Background Heartbeat Ticker

// startPresenceSweeper refreshes the live counts. A pass over 10k installs is
// well under a millisecond, and stats reads never wait on it.
func startPresenceSweeper() {
	ticker := time.NewTicker(15 * time.Second)
	defer ticker.Stop()
	for range ticker.C {
		presenceTracker.Sweep(clock.NowMs())
	}
}

func startHeartbeatTicker() {
	interval := time.Duration(config.StateHeartbeatMs) * time.Millisecond
	if interval < 1*time.Second {
		interval = 1 * time.Second
	}
	runHeartbeatPasses(interval, 0, heartbeatPass)
}

// runHeartbeatPasses drives [pass] from a ticker. Passes are strictly
// sequential: one that is waiting on a stalled socket still has to return before
// the next starts, so slow parties cannot make heartbeat passes pile up. A
// [limit] above zero runs that many passes and returns, which is how the
// scheduling is tested without waiting for the production interval.
func runHeartbeatPasses(interval time.Duration, limit int, pass func()) {
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		<-ticker.C
		pass()
		if limit > 0 {
			limit--
			if limit == 0 {
				return
			}
		}
	}
}

// heartbeatFanOut writes one party's heartbeat per goroutine, because a single
// broadcast waits for every target write and each of those is capped by the
// socket write deadline: sequentially, one client that stopped reading would hold
// the heartbeat of every party after it [SEC-13].
//
// A panic in one party's write is contained rather than fatal, since it now runs
// on a goroutine of its own.
func heartbeatFanOut(codes []string, beat func(code string)) {
	var wg sync.WaitGroup
	for _, code := range codes {
		wg.Add(1)
		go func(c string) {
			defer wg.Done()
			defer func() {
				if r := recover(); r != nil {
					log.Printf("heartbeat for party %s panicked: %v", c, r)
				}
			}()
			beat(c)
		}(code)
	}
	wg.Wait()
}

func heartbeatPass() {
	now := clock.NowMs()
	codes := make([]string, 0, 8)
	frames := make(map[string]interface{}, 8)
	for _, p := range store.All() {
		if len(hubInst.MembersOnline(p.Code)) == 0 {
			continue
		}
		p.Lock()
		frames[p.Code] = stateFrame(p)
		p.Unlock()
		codes = append(codes, p.Code)
	}
	heartbeatFanOut(codes, func(code string) {
		hubInst.Broadcast(code, frames[code], "")
	})

	changed := store.Sweep(now)
	for _, p := range changed {
		p.Lock()
		mf := membersFrame(p)
		p.Unlock()
		hubInst.Broadcast(p.Code, mf, "")
	}

	activeCodes := hubInst.ActiveCodes()
	liveParties := store.All()
	liveMap := make(map[string]bool)
	for _, lp := range liveParties {
		liveMap[lp.Code] = true
	}
	for _, code := range activeCodes {
		if !liveMap[code] {
			hubInst.DropParty(code)
		}
	}
}
