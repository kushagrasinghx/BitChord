package presence

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"strings"
	"sync"
)

// AnthemTrack or NowPlayingTrack represents a track shared on a user's profile.
type SharedTrack struct {
	VideoId    string  `json:"videoId"`
	Title      string  `json:"title"`
	Artist     string  `json:"artist"`
	ArtworkUrl *string `json:"artworkUrl,omitempty"`
}

// FriendProfile holds a user's social listening profile and live status.
type FriendProfile struct {
	UserId         string       `json:"userId"`
	FriendCode     string       `json:"friendCode"`
	Token          string       `json:"-"`
	DisplayName    string       `json:"displayName"`
	AvatarUrl      *string      `json:"avatarUrl,omitempty"`
	Bio            string       `json:"bio,omitempty"`
	Anthem         *SharedTrack `json:"anthem,omitempty"`
	TopArtists     []string     `json:"topArtists,omitempty"`
	MoodTag        string       `json:"moodTag,omitempty"`
	ShareActivity  bool         `json:"shareActivity"`
	PrivateSession bool         `json:"privateSession"`
	PartyCode      *string      `json:"partyCode,omitempty"`
	NowPlaying     *SharedTrack `json:"nowPlaying,omitempty"`
	IsPlaying      bool         `json:"isPlaying"`
	UpdatedAtMs    int64        `json:"updatedAtMs"`
	LastSeenMs     int64        `json:"lastSeenMs"`
}

// ToFriendWire returns a privacy-safe snapshot for another friend to view.
func (p *FriendProfile) ToFriendWire() map[string]interface{} {
	visible := p.ShareActivity && !p.PrivateSession
	var nowPlaying interface{}
	var partyCode interface{}
	isPlaying := false
	if visible {
		nowPlaying = p.NowPlaying
		partyCode = p.PartyCode
		isPlaying = p.IsPlaying
	}
	return map[string]interface{}{
		"userId":      p.UserId,
		"friendCode":  p.FriendCode,
		"displayName": p.DisplayName,
		"avatarUrl":   p.AvatarUrl,
		"bio":         p.Bio,
		"anthem":      p.Anthem,
		"topArtists":  p.TopArtists,
		"moodTag":     p.MoodTag,
		"nowPlaying":  nowPlaying,
		"isPlaying":   isPlaying,
		"partyCode":   partyCode,
		"updatedAtMs": p.UpdatedAtMs,
		"lastSeenMs":  p.LastSeenMs,
		"source":      "bitchord",
	}
}

// ToSelfWire returns the full profile including privacy toggles for the owner.
func (p *FriendProfile) ToSelfWire() map[string]interface{} {
	return map[string]interface{}{
		"userId":         p.UserId,
		"friendCode":     p.FriendCode,
		"displayName":    p.DisplayName,
		"avatarUrl":      p.AvatarUrl,
		"bio":            p.Bio,
		"anthem":         p.Anthem,
		"topArtists":     p.TopArtists,
		"moodTag":        p.MoodTag,
		"shareActivity":  p.ShareActivity,
		"privateSession": p.PrivateSession,
		"partyCode":      p.PartyCode,
		"nowPlaying":     p.NowPlaying,
		"isPlaying":      p.IsPlaying,
		"updatedAtMs":    p.UpdatedAtMs,
		"lastSeenMs":     p.LastSeenMs,
	}
}

// FriendStore manages user profiles, friend codes, mutual edges, and live listening presence.
type FriendStore struct {
	mu       sync.RWMutex
	byCode   map[string]*FriendProfile
	byToken  map[string]*FriendProfile
	friends  map[string]map[string]bool // code -> set of accepted friend codes
	requests map[string]map[string]bool // target code -> set of requester codes
}

func NewFriendStore() *FriendStore {
	return &FriendStore{
		byCode:   make(map[string]*FriendProfile),
		byToken:  make(map[string]*FriendProfile),
		friends:  make(map[string]map[string]bool),
		requests: make(map[string]map[string]bool),
	}
}

func NormaliseFriendCode(code string) string {
	cleaned := strings.ToUpper(strings.TrimSpace(code))
	cleaned = strings.TrimPrefix(cleaned, "BC-")
	cleaned = strings.ReplaceAll(cleaned, "-", "")
	cleaned = strings.ReplaceAll(cleaned, " ", "")
	if len(cleaned) != 8 {
		return ""
	}
	for i := 0; i < len(cleaned); i++ {
		c := cleaned[i]
		if !((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
			return ""
		}
	}
	return "BC-" + cleaned[:4] + "-" + cleaned[4:]
}

func generateFriendCode() string {
	const alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	out := make([]byte, 8)
	for i := 0; i < 8; i++ {
		out[i] = alphabet[int(b[i])%len(alphabet)]
	}
	return "BC-" + string(out[:4]) + "-" + string(out[4:])
}

func generateFriendToken() string {
	b := make([]byte, 24)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func clampStr(s string, max int) string {
	s = strings.TrimSpace(s)
	if len(s) > max {
		return s[:max]
	}
	return s
}

// Register creates a new profile or authenticates an existing one with a matching token.
func (s *FriendStore) Register(displayName string, avatarUrl *string, token string, nowMs int64) *FriendProfile {
	s.mu.Lock()
	defer s.mu.Unlock()

	if token != "" {
		if existing, ok := s.byToken[token]; ok {
			if displayName != "" {
				existing.DisplayName = clampStr(displayName, 60)
			}
			if avatarUrl != nil {
				existing.AvatarUrl = avatarUrl
			}
			existing.LastSeenMs = nowMs
			return existing
		}
	}

	var code string
	for i := 0; i < 16; i++ {
		candidate := generateFriendCode()
		if _, exists := s.byCode[candidate]; !exists {
			code = candidate
			break
		}
	}
	if code == "" {
		code = generateFriendCode()
	}

	name := clampStr(displayName, 60)
	if name == "" {
		name = "BitChord Listener"
	}

	tok := generateFriendToken()
	profile := &FriendProfile{
		UserId:        code,
		FriendCode:    code,
		Token:         tok,
		DisplayName:   name,
		AvatarUrl:     avatarUrl,
		ShareActivity: true,
		UpdatedAtMs:   nowMs,
		LastSeenMs:    nowMs,
	}
	s.byCode[code] = profile
	s.byToken[tok] = profile
	return profile
}

func (s *FriendStore) Authenticate(token string) *FriendProfile {
	if token == "" {
		return nil
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	p, ok := s.byToken[token]
	if !ok || subtle.ConstantTimeCompare([]byte(p.Token), []byte(token)) != 1 {
		return nil
	}
	return p
}

type ProfileUpdate struct {
	DisplayName    *string
	AvatarUrl      *string
	Bio            *string
	Anthem         *SharedTrack
	ClearAnthem    bool
	TopArtists     []string
	MoodTag        *string
	ShareActivity  *bool
	PrivateSession *bool
	PartyCode      *string
	ClearParty     bool
}

func (s *FriendStore) UpdateProfile(token string, u ProfileUpdate, nowMs int64) *FriendProfile {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.byToken[token]
	if p == nil {
		return nil
	}
	if u.DisplayName != nil {
		if name := clampStr(*u.DisplayName, 60); name != "" {
			p.DisplayName = name
		}
	}
	if u.AvatarUrl != nil {
		p.AvatarUrl = u.AvatarUrl
	}
	if u.Bio != nil {
		p.Bio = clampStr(*u.Bio, 160)
	}
	if u.ClearAnthem {
		p.Anthem = nil
	} else if u.Anthem != nil && u.Anthem.VideoId != "" {
		p.Anthem = &SharedTrack{
			VideoId:    clampStr(u.Anthem.VideoId, 128),
			Title:      clampStr(u.Anthem.Title, 200),
			Artist:     clampStr(u.Anthem.Artist, 200),
			ArtworkUrl: u.Anthem.ArtworkUrl,
		}
	}
	if u.TopArtists != nil {
		clean := make([]string, 0, len(u.TopArtists))
		for _, a := range u.TopArtists {
			if c := clampStr(a, 80); c != "" {
				clean = append(clean, c)
			}
			if len(clean) >= 8 {
				break
			}
		}
		p.TopArtists = clean
	}
	if u.MoodTag != nil {
		p.MoodTag = clampStr(*u.MoodTag, 40)
	}
	if u.ShareActivity != nil {
		p.ShareActivity = *u.ShareActivity
	}
	if u.PrivateSession != nil {
		p.PrivateSession = *u.PrivateSession
	}
	if u.ClearParty {
		p.PartyCode = nil
	} else if u.PartyCode != nil {
		pc := clampStr(*u.PartyCode, 16)
		if pc == "" {
			p.PartyCode = nil
		} else {
			p.PartyCode = &pc
		}
	}
	p.LastSeenMs = nowMs
	return p
}

func (s *FriendStore) Heartbeat(token string, track *SharedTrack, isPlaying bool, partyCode *string, nowMs int64) *FriendProfile {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.byToken[token]
	if p == nil {
		return nil
	}
	if track != nil && track.VideoId != "" {
		p.NowPlaying = &SharedTrack{
			VideoId:    clampStr(track.VideoId, 128),
			Title:      clampStr(track.Title, 200),
			Artist:     clampStr(track.Artist, 200),
			ArtworkUrl: track.ArtworkUrl,
		}
	}
	p.IsPlaying = isPlaying && p.NowPlaying != nil
	if partyCode != nil {
		pc := clampStr(*partyCode, 16)
		if pc == "" {
			p.PartyCode = nil
		} else {
			p.PartyCode = &pc
		}
	}
	p.UpdatedAtMs = nowMs
	p.LastSeenMs = nowMs
	return p
}

// AddFriend sends a friend request to targetCode, or completes a mutual link if targetCode already requested us.
func (s *FriendStore) AddFriend(token string, rawTargetCode string) (status string, target *FriendProfile) {
	s.mu.Lock()
	defer s.mu.Unlock()
	me := s.byToken[token]
	if me == nil {
		return "unauthorized", nil
	}
	targetCode := NormaliseFriendCode(rawTargetCode)
	if targetCode == "" || targetCode == me.FriendCode {
		return "invalid_code", nil
	}
	other := s.byCode[targetCode]
	if other == nil {
		return "not_found", nil
	}

	if s.friends[me.FriendCode] != nil && s.friends[me.FriendCode][targetCode] {
		return "already_friends", other
	}

	// If target already sent us a request, accept mutually right away.
	if s.requests[me.FriendCode] != nil && s.requests[me.FriendCode][targetCode] {
		delete(s.requests[me.FriendCode], targetCode)
		s.linkMutualLocked(me.FriendCode, targetCode)
		return "accepted", other
	}

	if s.requests[targetCode] == nil {
		s.requests[targetCode] = make(map[string]bool)
	}
	s.requests[targetCode][me.FriendCode] = true
	return "requested", other
}

func (s *FriendStore) AcceptFriend(token string, rawRequesterCode string) (bool, *FriendProfile) {
	s.mu.Lock()
	defer s.mu.Unlock()
	me := s.byToken[token]
	if me == nil {
		return false, nil
	}
	reqCode := NormaliseFriendCode(rawRequesterCode)
	if reqCode == "" || s.requests[me.FriendCode] == nil || !s.requests[me.FriendCode][reqCode] {
		return false, nil
	}
	delete(s.requests[me.FriendCode], reqCode)
	s.linkMutualLocked(me.FriendCode, reqCode)
	return true, s.byCode[reqCode]
}

func (s *FriendStore) RemoveFriend(token string, rawOtherCode string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	me := s.byToken[token]
	if me == nil {
		return false
	}
	otherCode := NormaliseFriendCode(rawOtherCode)
	if otherCode == "" {
		return false
	}
	removed := false
	if s.friends[me.FriendCode] != nil && s.friends[me.FriendCode][otherCode] {
		delete(s.friends[me.FriendCode], otherCode)
		removed = true
	}
	if s.friends[otherCode] != nil && s.friends[otherCode][me.FriendCode] {
		delete(s.friends[otherCode], me.FriendCode)
		removed = true
	}
	if s.requests[me.FriendCode] != nil && s.requests[me.FriendCode][otherCode] {
		delete(s.requests[me.FriendCode], otherCode)
		removed = true
	}
	return removed
}

func (s *FriendStore) linkMutualLocked(a, b string) {
	if s.friends[a] == nil {
		s.friends[a] = make(map[string]bool)
	}
	if s.friends[b] == nil {
		s.friends[b] = make(map[string]bool)
	}
	s.friends[a][b] = true
	s.friends[b][a] = true
}

func (s *FriendStore) Snapshot(token string) (self *FriendProfile, friends []*FriendProfile, incoming []*FriendProfile) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	me := s.byToken[token]
	if me == nil {
		return nil, nil, nil
	}
	for code := range s.friends[me.FriendCode] {
		if f := s.byCode[code]; f != nil {
			friends = append(friends, f)
		}
	}
	for code := range s.requests[me.FriendCode] {
		if f := s.byCode[code]; f != nil {
			incoming = append(incoming, f)
		}
	}
	return me, friends, incoming
}
