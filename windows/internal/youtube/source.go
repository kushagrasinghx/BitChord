package youtube

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"bitchord/internal/music"
)

// maxPages is how many continuations a whole list (a playlist, the liked
// songs) follows: YouTube gives about 100 rows a page.
const maxPages = 10

// WebSignInFunc shows a sign-in page in a window and answers the cookies of
// cookiesOf once all those named in until are there.
type WebSignInFunc func(url, cookiesOf string, until []string) (string, error)

// Source is YouTube Music, as a source of the app: its catalog anonymously,
// and the listener's library once they sign in with Google.
type Source struct {
	client   *Client
	streamer *Streamer
	dir      string
	signIn   WebSignInFunc

	mu      sync.Mutex
	tracks  map[string]music.Track // what was shown, for lyrics to search by
	pagers  map[string]*pager
	radios  map[string]*radio
	recent  []music.Track
	liked   map[string]bool
	likedAt time.Time
}

// pager remembers where each page of a list starts, for sources' offsets.
type pager struct {
	tokens map[int]string // the continuation of the page at an offset
}

// radio is a song radio playing: what it gave already, and where it goes on.
type radio struct {
	seen  map[string]bool
	token string
}

// New returns the source, keeping its session in dir. signIn shows Google's
// sign-in page.
func New(dir string, signIn WebSignInFunc) (*Source, error) {
	c := NewClient()
	st, err := NewStreamer(c)
	if err != nil {
		return nil, err
	}
	s := &Source{
		client: c, streamer: st, dir: dir, signIn: signIn,
		tracks: map[string]music.Track{}, pagers: map[string]*pager{}, radios: map[string]*radio{},
	}
	s.load()
	return s, nil
}

// saved is what the source keeps between runs.
type saved struct {
	Cookie string        `json:"cookie,omitempty"`
	Recent []music.Track `json:"recent,omitempty"`
}

func (s *Source) statePath() string { return filepath.Join(s.dir, "session.json") }

func (s *Source) load() {
	data, err := os.ReadFile(s.statePath())
	if err != nil {
		return
	}
	var st saved
	if json.Unmarshal(data, &st) == nil {
		s.client.SetCookie(st.Cookie)
		s.recent = st.Recent
	}
}

func (s *Source) save() {
	s.mu.Lock()
	st := saved{Cookie: s.client.Cookie(), Recent: append([]music.Track(nil), s.recent...)}
	s.mu.Unlock()
	data, _ := json.MarshalIndent(st, "", "  ")
	os.MkdirAll(s.dir, 0o700)
	tmp := s.statePath() + ".tmp"
	if os.WriteFile(tmp, data, 0o600) == nil {
		os.Rename(tmp, s.statePath())
	}
}

func (s *Source) Info() music.Info {
	return music.Info{
		ID:       SourceID,
		Name:     "YouTube Music",
		Playback: music.PlaybackStream,
		Navigation: []music.NavItem{
			{Builtin: "home"},
			{Title: "Explore", Page: "explore", Icon: "star"},
			{Title: "Charts", Page: "charts", Icon: "chart"},
			{Title: "Moods & Genres", Page: "moods", Icon: "note"},
			{Builtin: "stations"},
			{Builtin: "liked"},
		},
	}
}

var can = map[string]bool{
	"signIn": true, "signOut": true, "account": true,
	"search": true, "suggest": true,
	"home": true, "browse": true, "album": true, "artist": true, "playlist": true,
	"playlists": true, "liked": true, "recent": true, "isLiked": true, "like": true,
	"stations": true, "stationNext": true,
	"lyrics": true, "stream": true,
}

func (s *Source) Can(what string) bool { return can[what] }

func (s *Source) Setting(key string) string          { return "" }
func (s *Source) SetSetting(key, value string) error { return nil }

// remember keeps tracks for Lyrics, which gets only an ID, and fills in
// their source.
func (s *Source) remember(tracks []music.Track) []music.Track {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range tracks {
		tracks[i].Source = SourceID
		if len(s.tracks) > 20000 {
			clear(s.tracks)
		}
		s.tracks[tracks[i].ID] = tracks[i]
	}
	return tracks
}

func (s *Source) rememberSections(secs []music.Section) []music.Section {
	for i := range secs {
		secs[i].Tracks = s.remember(secs[i].Tracks)
	}
	return secs
}

// Accounts

const signInURL = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"

func (s *Source) SignIn() (*music.Account, error) {
	if s.signIn == nil {
		return nil, music.ErrUnsupported
	}
	cookie, err := s.signIn(signInURL, musicOrigin, []string{"SAPISID", "__Secure-3PAPISID"})
	if err != nil {
		return nil, err
	}
	s.client.SetCookie(cookie)
	acc, err := s.Account()
	if err != nil || acc == nil {
		s.client.SetCookie("")
		if err == nil {
			err = music.Fail(music.ErrSignIn, "YouTube didn't take the sign-in")
		}
		return nil, err
	}
	s.mu.Lock()
	s.liked, s.likedAt = nil, time.Time{}
	s.mu.Unlock()
	s.save()
	return acc, nil
}

func (s *Source) SignOut() error {
	s.client.SetCookie("")
	s.mu.Lock()
	s.liked, s.likedAt = nil, time.Time{}
	s.mu.Unlock()
	s.save()
	return nil
}

func (s *Source) Account() (*music.Account, error) {
	if !s.client.SignedIn() {
		return nil, nil
	}
	ok, err := s.client.LoggedIn()
	if err != nil {
		return nil, err
	}
	if !ok {
		return nil, nil
	}
	root, err := s.client.post(request{endpoint: "account/account_menu", body: map[string]any{}})
	if err != nil {
		return nil, err
	}
	h := root.collect("activeAccountHeaderRenderer")
	if len(h) == 0 {
		return nil, nil
	}
	acc := &music.Account{
		Name:     h[0].get("accountName").runs(),
		ImageURL: sized(h[0].get("accountPhoto", "thumbnails").bestThumb()),
	}
	acc.ID = h[0].get("channelHandle").runs()
	if acc.ID == "" {
		acc.ID = acc.Name
	}
	return acc, nil
}

func (s *Source) needSignIn() error {
	if !s.client.SignedIn() {
		return music.ErrSignIn
	}
	return nil
}

// Search

func (s *Source) Search(query string, kind music.SearchKind, offset int) (*music.SearchResult, error) {
	params, ok := searchParams[kind]
	if !ok {
		return nil, music.ErrUnsupported
	}
	key := "search\x00" + string(kind) + "\x00" + query
	var root node
	var err error
	if offset == 0 {
		root, err = s.client.post(request{endpoint: "search", body: map[string]any{"query": query, "params": params}, anonymous: true})
	} else {
		token := s.token(key, offset)
		if token == "" {
			return &music.SearchResult{}, nil
		}
		root, err = s.client.post(request{endpoint: "search", body: map[string]any{"continuation": token},
			query: map[string][]string{"ctoken": {token}, "continuation": {token}, "type": {"next"}}, anonymous: true})
	}
	if err != nil {
		return nil, err
	}
	res := searchResults(root, kind)
	res.Tracks = s.remember(res.Tracks)
	if next := continuation(root); next != "" && res.Len() > 0 {
		s.setToken(key, offset+res.Len(), next)
		res.More = true
	}
	return res, nil
}

func (s *Source) token(key string, offset int) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.pagers[key]; p != nil {
		return p.tokens[offset]
	}
	return ""
}

func (s *Source) setToken(key string, offset int, token string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.pagers[key]
	if p == nil {
		if len(s.pagers) > 200 {
			clear(s.pagers)
		}
		p = &pager{tokens: map[int]string{}}
		s.pagers[key] = p
	}
	p.tokens[offset] = token
}

func (s *Source) Suggest(query string) ([]string, error) {
	root, err := s.client.post(request{endpoint: "music/get_search_suggestions", body: map[string]any{"input": query}})
	if err != nil {
		return nil, err
	}
	return suggestions(root), nil
}

// Pages

func (s *Source) browse(browseID, params string) (node, error) {
	body := map[string]any{"browseId": browseID}
	if params != "" {
		body["params"] = params
	}
	return s.client.post(request{endpoint: "browse", body: body})
}

func (s *Source) browseMore(token string) (node, error) {
	return s.client.post(request{endpoint: "browse", body: map[string]any{"continuation": token},
		query: map[string][]string{"ctoken": {token}, "continuation": {token}, "type": {"next"}}})
}

func (s *Source) Home() (*music.Browse, error) {
	root, err := s.browse("FEmusic_home", "")
	if err != nil {
		return nil, err
	}
	secs := shelves(root)
	// Home's first page is a few shelves; the next brings it to a screenful.
	if token := continuation(root); token != "" {
		if more, err := s.browseMore(token); err == nil {
			secs = append(secs, shelves(more)...)
		}
	}
	return &music.Browse{Sections: s.rememberSections(secs)}, nil
}

// pages are the browse pages the sidebar opens.
var pages = map[string]struct{ id, title string }{
	"explore": {"FEmusic_explore", "Explore"},
	"charts":  {"FEmusic_charts", "Charts"},
	"new":     {"FEmusic_new_releases", "New Releases"},
	"moods":   {"FEmusic_moods_and_genres", "Moods & Genres"},
}

// Browse opens a page of the sidebar, or a link of one: "browse:<id>" or
// "browse:<id>:<params>".
func (s *Source) Browse(page string) (*music.Browse, error) {
	var id, params, title string
	if p, ok := pages[page]; ok {
		id, title = p.id, p.title
	} else if rest, ok := strings.CutPrefix(page, "browse:"); ok {
		id, params, _ = strings.Cut(rest, ":")
	} else {
		return nil, music.ErrUnsupported
	}
	root, err := s.browse(id, params)
	if err != nil {
		return nil, err
	}
	b := &music.Browse{Title: title}
	if title == "" {
		b.Title = header(root).get("title").runs()
	}
	b.Sections = s.rememberSections(shelves(root))
	b.Sections = append(b.Sections, moodLinks(root)...)
	return b, nil
}

// moodLinks reads the grids of buttons of Moods & Genres and of Explore,
// which link to pages of their own.
func moodLinks(root node) []music.Section {
	var out []music.Section
	for _, g := range root.collect("gridRenderer") {
		sec := music.Section{Title: g.get("header", "gridHeaderRenderer", "title").runs()}
		for _, it := range g.get("items").list() {
			b := it.get("musicNavigationButtonRenderer")
			ep := b.first([]string{"clickCommand", "browseEndpoint"}, []string{"navigationEndpoint", "browseEndpoint"})
			id := ep.get("browseId").str()
			if id == "" {
				continue
			}
			page := "browse:" + id
			if p := ep.get("params").str(); p != "" {
				page += ":" + p
			}
			sec.Links = append(sec.Links, music.Link{Title: b.get("buttonText").runs(), Page: page})
		}
		if len(sec.Links) > 0 {
			out = append(out, sec)
		}
	}
	return out
}

func (s *Source) Album(id string) (*music.AlbumPage, error) {
	root, err := s.browse(id, "")
	if err != nil {
		return nil, err
	}
	p := albumPage(id, root)
	p.Tracks = s.remember(p.Tracks)
	return p, nil
}

func (s *Source) Artist(id string) (*music.ArtistPage, error) {
	root, err := s.browse(id, "")
	if err != nil {
		return nil, err
	}
	p, _ := artistPage(id, root)
	p.Tracks = s.remember(p.Tracks)
	return p, nil
}

func (s *Source) Playlist(id string) (*music.Playlist, error) {
	browseID := id
	if !strings.HasPrefix(browseID, "VL") {
		browseID = "VL" + id
	}
	root, err := s.browse(browseID, "")
	if err != nil {
		return nil, err
	}
	p, token := playlistPage(id, root)
	for page := 1; token != "" && page < maxPages; page++ {
		more, err := s.browseMore(token)
		if err != nil {
			break
		}
		var got []music.Track
		got, token = rows(more)
		if len(got) == 0 {
			break
		}
		p.Tracks = append(p.Tracks, got...)
	}
	p.Tracks = s.remember(p.Tracks)
	p.TrackCount = len(p.Tracks)
	return p, nil
}

// Library

func (s *Source) Playlists() ([]music.Playlist, error) {
	if err := s.needSignIn(); err != nil {
		return nil, err
	}
	root, err := s.browse("FEmusic_liked_playlists", "")
	if err != nil {
		return nil, err
	}
	var out []music.Playlist
	seen := map[string]bool{}
	for _, r := range root.collect("musicTwoRowItemRenderer") {
		if it, ok := twoRowItem(r); ok && it.playlist != nil && !seen[it.playlist.ID] {
			seen[it.playlist.ID] = true
			p := *it.playlist
			// Liked Music and the like are YouTube's, not to rename or delete.
			id := strings.TrimPrefix(p.ID, "VL")
			p.Fixed = id == "LM" || id == "SE" || strings.HasPrefix(id, "RD")
			out = append(out, p)
		}
	}
	return out, nil
}

func (s *Source) Liked(offset int) (*music.Page, error) {
	if err := s.needSignIn(); err != nil {
		return nil, err
	}
	const key = "liked"
	var root node
	var err error
	var tracks []music.Track
	var token string
	if offset == 0 {
		root, err = s.browse("VLLM", "")
		if err != nil {
			return nil, err
		}
		var p *music.Playlist
		p, token = playlistPage("LM", root)
		tracks = p.Tracks
	} else {
		t := s.token(key, offset)
		if t == "" {
			return &music.Page{}, nil
		}
		root, err = s.browseMore(t)
		if err != nil {
			return nil, err
		}
		tracks, token = rows(root)
	}
	page := &music.Page{Tracks: s.remember(tracks)}
	if token != "" && len(tracks) > 0 {
		s.setToken(key, offset+len(tracks), token)
		page.More = true
	}
	s.mu.Lock()
	if offset == 0 {
		s.liked, s.likedAt = map[string]bool{}, time.Now()
	}
	if s.liked != nil {
		for _, t := range tracks {
			s.liked[t.ID] = true
		}
	}
	s.mu.Unlock()
	return page, nil
}

// Recent is what the listener played here: YouTube's history when signed
// in, what played in the app when not.
func (s *Source) Recent() ([]music.Track, error) {
	if s.client.SignedIn() {
		if root, err := s.browse("FEmusic_history", ""); err == nil {
			if tracks, _ := rows(root); len(tracks) > 0 {
				return s.remember(tracks), nil
			}
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]music.Track(nil), s.recent...), nil
}

// Played keeps what played, for Recent and the stations.
func (s *Source) Played(t music.Track) {
	s.mu.Lock()
	out := []music.Track{t}
	for _, r := range s.recent {
		if r.ID != t.ID && len(out) < 50 {
			out = append(out, r)
		}
	}
	s.recent = out
	s.mu.Unlock()
	s.save()
}

func (s *Source) IsLiked(ids []string) (map[string]bool, error) {
	if !s.client.SignedIn() {
		return map[string]bool{}, nil
	}
	s.mu.Lock()
	stale := s.liked == nil || time.Since(s.likedAt) > 10*time.Minute
	s.mu.Unlock()
	if stale {
		// The first pages of Liked Music: enough for what's on screen.
		offset := 0
		for range 3 {
			p, err := s.Liked(offset)
			if err != nil {
				return nil, err
			}
			offset += len(p.Tracks)
			if !p.More {
				break
			}
		}
	}
	out := map[string]bool{}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, id := range ids {
		out[id] = s.liked[id]
	}
	return out, nil
}

func (s *Source) Like(id string, on bool) error {
	if err := s.needSignIn(); err != nil {
		return err
	}
	endpoint := "like/like"
	if !on {
		endpoint = "like/removelike"
	}
	root, err := s.client.post(request{endpoint: endpoint, body: map[string]any{"target": map[string]any{"videoId": id}}})
	if err != nil {
		return err
	}
	if root.get("error").ok() {
		return errors.New("YouTube refused the like")
	}
	s.mu.Lock()
	if s.liked != nil {
		s.liked[id] = on
	}
	s.mu.Unlock()
	return nil
}

// Stations are radios of the songs played last: YouTube's own radio of each,
// which plays on with what's like it.

const radioPrefix = "RDAMVM"

func (s *Source) Stations() ([]music.Station, error) {
	s.mu.Lock()
	recent := append([]music.Track(nil), s.recent...)
	s.mu.Unlock()
	var out []music.Station
	for _, t := range recent {
		if len(out) == 12 {
			break
		}
		desc := ""
		if len(t.Artists) > 0 {
			desc = t.Artists[0].Name
		}
		out = append(out, music.Station{ID: radioPrefix + t.ID, Name: t.Name + " Radio", Description: desc, ImageURL: t.Album.ImageURL})
	}
	return out, nil
}

func (s *Source) StationNext(id string) ([]music.Track, error) {
	if !strings.HasPrefix(id, "RD") {
		return nil, music.ErrUnavailable
	}
	s.mu.Lock()
	r := s.radios[id]
	if r == nil {
		r = &radio{seen: map[string]bool{}}
		s.radios[id] = r
	}
	token := r.token
	s.mu.Unlock()

	body := map[string]any{"playlistId": id, "isAudioOnly": true}
	if vid, ok := strings.CutPrefix(id, radioPrefix); ok {
		body["videoId"] = vid
	}
	if token != "" {
		body = map[string]any{"continuation": token, "isAudioOnly": true}
	}
	root, err := s.client.post(request{endpoint: "next", body: body})
	if err != nil {
		return nil, err
	}
	all := queueRows(root)
	s.mu.Lock()
	var fresh []music.Track
	for _, t := range all {
		if !r.seen[t.ID] {
			r.seen[t.ID] = true
			fresh = append(fresh, t)
		}
	}
	r.token = continuation(root)
	if r.token == "" {
		for _, c := range root.collect("nextRadioContinuationData") {
			r.token = c.get("continuation").str()
		}
	}
	s.mu.Unlock()
	return s.remember(fresh), nil
}

// Playing

func (s *Source) Stream(id, quality string) (*music.Stream, error) {
	return s.streamer.Stream(id)
}

func (s *Source) Lyrics(id string) (*music.Lyrics, error) {
	s.mu.Lock()
	t, known := s.tracks[id]
	s.mu.Unlock()
	if known {
		if lrc, err := lrclib(t); err == nil && lrc != "" {
			return &music.Lyrics{LRC: lrc}, nil
		}
	}
	lines, err := s.client.ytLyrics(id)
	if err != nil {
		return nil, err
	}
	return &music.Lyrics{Lines: lines}, nil
}

// What YouTube Music doesn't do here.

func (s *Source) LikeEpisode(string, bool) error                   { return music.ErrUnsupported }
func (s *Source) CreatePlaylist(string) (*music.Playlist, error)   { return nil, music.ErrUnsupported }
func (s *Source) RenamePlaylist(string, string) error              { return music.ErrUnsupported }
func (s *Source) DeletePlaylist(string) error                      { return music.ErrUnsupported }
func (s *Source) AddToPlaylist(string, []string) error             { return music.ErrUnsupported }
func (s *Source) RemoveFromPlaylist(string, []string) error        { return music.ErrUnsupported }
func (s *Source) MovePlaylistTrack(string, int, int) error         { return music.ErrUnsupported }
func (s *Source) SavePlaylist(string, bool) error                  { return music.ErrUnsupported }
func (s *Source) FollowArtist(string, bool) error                  { return music.ErrUnsupported }
func (s *Source) SaveAlbum(string, bool) error                     { return music.ErrUnsupported }
func (s *Source) SavedAlbums(int) (*music.AlbumList, error)        { return nil, music.ErrUnsupported }
func (s *Source) Shows() ([]music.Show, error)                     { return nil, music.ErrUnsupported }
func (s *Source) Show(string, int) (*music.ShowPage, error)        { return nil, music.ErrUnsupported }
func (s *Source) SubscribeShow(string, bool) error                 { return music.ErrUnsupported }
func (s *Source) Comments(string, int) (*music.CommentPage, error) { return nil, music.ErrUnsupported }
func (s *Source) LikeComment(string, string, bool) error           { return music.ErrUnsupported }
func (s *Source) PostComment(string, string) (*music.Comment, error) {
	return nil, music.ErrUnsupported
}
func (s *Source) RemotePlay([]string, int, int64) error    { return music.ErrUnsupported }
func (s *Source) RemotePause() error                       { return music.ErrUnsupported }
func (s *Source) RemoteResume() error                      { return music.ErrUnsupported }
func (s *Source) RemoteSeek(int64) error                   { return music.ErrUnsupported }
func (s *Source) RemoteVolume(int) error                   { return music.ErrUnsupported }
func (s *Source) RemoteState() (*music.RemoteState, error) { return nil, music.ErrUnsupported }
func (s *Source) RemoteDevices() ([]music.Device, error)   { return nil, music.ErrUnsupported }
func (s *Source) RemoteUse(string) error                   { return music.ErrUnsupported }

var (
	_ music.Source   = (*Source)(nil)
	_ music.Recorder = (*Source)(nil)
)
