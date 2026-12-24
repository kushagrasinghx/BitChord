package youtube

import (
	"net/url"
	"regexp"
	"strconv"
	"strings"

	"bitchord/internal/music"
)

// SourceID is the ID the YouTube Music source's tracks carry.
const SourceID = "youtube-music"

// item is one thing a shelf or a result list holds; one of its fields is set.
type item struct {
	track    *music.Track
	album    *music.Album
	artist   *music.Artist
	playlist *music.Playlist
	video    bool // the track is a music video, not a song
}

func pageType(n node) string {
	return n.get("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType").str()
}

// thumbSizes are where a Google image URL says its size.
var (
	thumbWH = regexp.MustCompile(`w\d+-h\d+`)
	thumbS  = regexp.MustCompile(`=s\d+`)
)

// sized makes a cover's URL one the app can ask any size of, with {size}
// where the size goes (music.SizedImage).
func sized(u string) string {
	if u == "" {
		return ""
	}
	if strings.HasPrefix(u, "//") {
		u = "https:" + u
	}
	p, err := url.Parse(u)
	if err != nil {
		return u
	}
	host := p.Hostname()
	if strings.HasSuffix(host, "googleusercontent.com") || strings.HasSuffix(host, "ggpht.com") {
		if thumbWH.MatchString(u) {
			return thumbWH.ReplaceAllString(u, "w{size}-h{size}")
		}
		if thumbS.MatchString(u) {
			return thumbS.ReplaceAllString(u, "=s{size}")
		}
	}
	return u
}

var durationText = regexp.MustCompile(`^\d+(:\d{2}){1,2}$`)

// parseDuration turns "3:41" or "1:02:03" into milliseconds.
func parseDuration(s string) int64 {
	s = strings.TrimSpace(s)
	if !durationText.MatchString(s) {
		return 0
	}
	var total int64
	for _, part := range strings.Split(s, ":") {
		n, _ := strconv.ParseInt(part, 10, 64)
		total = total*60 + n
	}
	return total * 1000
}

// typeWords are the kinds a row's subtitle starts with, which aren't credits.
var typeWords = map[string]bool{
	"song": true, "video": true, "album": true, "single": true, "ep": true,
	"artist": true, "playlist": true, "podcast": true, "episode": true, "profile": true,
}

var tally = regexp.MustCompile(`(?i)^[\d.,]+\s*[KMB]?\s+(plays|views|subscribers|monthly audience|songs|tracks)`)

// credits reads the artists and the album a set of runs links to.
func credits(runs []node) (artists []music.Artist, album music.Album) {
	for _, r := range runs {
		ep := r.get("navigationEndpoint", "browseEndpoint")
		id := ep.get("browseId").str()
		if id == "" {
			continue
		}
		name := r.get("text").str()
		switch t := pageType(ep); {
		case strings.Contains(t, "ARTIST"), strings.Contains(t, "USER_CHANNEL"):
			artists = append(artists, music.Artist{ID: id, Name: name})
		case strings.Contains(t, "ALBUM"):
			if album.ID == "" {
				album = music.Album{ID: id, Name: name}
			}
		}
	}
	return
}

// subtitleParts splits a subtitle's runs into its " • " separated parts.
func subtitleParts(runs []node) []string {
	var b strings.Builder
	for _, r := range runs {
		b.WriteString(r.get("text").str())
	}
	var out []string
	for _, p := range strings.Split(b.String(), " • ") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// artistsOfText splits an unlinked credit such as "A, B & C".
var artistJoiners = regexp.MustCompile(`\s*,\s*|\s+&\s+|\s*·\s*`)

func artistsOfText(s string) []music.Artist {
	var out []music.Artist
	for _, name := range artistJoiners.Split(s, -1) {
		if name = strings.TrimSpace(name); name != "" {
			out = append(out, music.Artist{Name: name})
		}
	}
	return out
}

// creditFromParts finds the artist in a subtitle with no links: the first
// part that's not a type, a count or a duration.
func creditFromParts(parts []string) []music.Artist {
	for _, p := range parts {
		if typeWords[strings.ToLower(p)] || tally.MatchString(p) || durationText.MatchString(p) {
			continue
		}
		return artistsOfText(p)
	}
	return nil
}

func flexRuns(r node, i int) []node {
	return r.get("flexColumns", strconv.Itoa(i), "musicResponsiveListItemFlexColumnRenderer", "text", "runs").list()
}

// listItem reads a musicResponsiveListItemRenderer: a song, or a link to an
// album, artist or playlist.
func listItem(r node) (item, bool) {
	title := strings.TrimSpace(joinRuns(flexRuns(r, 0)))
	sub := flexRuns(r, 1)
	parts := subtitleParts(sub)
	thumbs := r.get("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails")
	image := sized(thumbs.bestThumb())

	// Rows of albums carry a play button's videoId too, so links come first.
	ep := r.get("navigationEndpoint", "browseEndpoint")
	if id := ep.get("browseId").str(); id != "" {
		t := pageType(ep)
		switch {
		case strings.Contains(t, "ALBUM"):
			artists, _ := credits(sub)
			if len(artists) == 0 {
				artists = creditFromParts(parts)
			}
			a := music.Album{ID: id, Name: title, ImageURL: image, Artists: artists}
			for _, p := range parts {
				if len(p) == 4 && p[0] >= '1' && p[0] <= '2' {
					a.Released = p
				}
			}
			return item{album: &a}, true
		case strings.Contains(t, "ARTIST"), strings.Contains(t, "USER_CHANNEL"):
			return item{artist: &music.Artist{ID: id, Name: title, ImageURL: image}}, true
		case strings.Contains(t, "PLAYLIST"):
			p := music.Playlist{ID: id, Name: title, ImageURL: image}
			if ps := creditFromParts(parts); len(ps) > 0 {
				p.Owner = ps[0].Name
			}
			return item{playlist: &p}, true
		}
		return item{}, false
	}

	videoID := r.first(
		[]string{"playlistItemData", "videoId"},
		[]string{"overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId"},
	).str()
	if videoID == "" || title == "" {
		return item{}, false
	}
	var allRuns []node
	for i := range r.get("flexColumns").list() {
		allRuns = append(allRuns, flexRuns(r, i)...)
	}
	artists, album := credits(allRuns)
	if len(artists) == 0 {
		artists = creditFromParts(parts)
	}
	t := music.Track{ID: videoID, Source: SourceID, Name: title, Artists: artists, Album: album}
	t.Album.ImageURL = image
	if len(parts) > 0 {
		t.Duration = parseDuration(parts[len(parts)-1])
	}
	if t.Duration == 0 {
		for _, c := range r.get("fixedColumns").list() {
			if d := parseDuration(c.get("musicResponsiveListItemFixedColumnRenderer", "text").runs()); d > 0 {
				t.Duration = d
			}
		}
	}
	video := len(parts) > 0 && strings.EqualFold(parts[0], "video") || thumbs.thumbIsWide()
	if r.get("musicItemRendererDisplayPolicy").str() == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" {
		t.Unavailable = true
	}
	return item{track: &t, video: video}, true
}

// joined is the text of runs.
func joinRuns(runs []node) string {
	var b strings.Builder
	for _, r := range runs {
		b.WriteString(r.get("text").str())
	}
	return b.String()
}

// twoRowItem reads a musicTwoRowItemRenderer, the cards of carousels.
func twoRowItem(r node) (item, bool) {
	title := r.get("title").runs()
	sub := r.get("subtitle", "runs").list()
	parts := subtitleParts(sub)
	thumbs := r.get("thumbnailRenderer", "musicThumbnailRenderer", "thumbnail", "thumbnails")
	image := sized(thumbs.bestThumb())
	ep := r.get("navigationEndpoint", "browseEndpoint")
	id := ep.get("browseId").str()
	videoID := r.get("navigationEndpoint", "watchEndpoint", "videoId").str()
	if strings.HasPrefix(id, "MPED") {
		videoID, id = strings.TrimPrefix(id, "MPED"), ""
	}
	if id != "" {
		t := pageType(ep)
		artists, _ := credits(sub)
		switch {
		case strings.Contains(t, "ALBUM"):
			if len(artists) == 0 {
				artists = creditFromParts(parts)
			}
			a := music.Album{ID: id, Name: title, ImageURL: image, Artists: artists}
			for _, p := range parts {
				if len(p) == 4 && p[0] >= '1' && p[0] <= '2' {
					a.Released = p
				}
			}
			return item{album: &a}, true
		case strings.Contains(t, "ARTIST"), strings.Contains(t, "USER_CHANNEL"):
			return item{artist: &music.Artist{ID: id, Name: title, ImageURL: image}}, true
		case strings.Contains(t, "PLAYLIST"), strings.HasPrefix(id, "VL"):
			p := music.Playlist{ID: id, Name: title, ImageURL: image, Description: strings.Join(parts, " • ")}
			return item{playlist: &p}, true
		}
		return item{}, false
	}
	if videoID == "" {
		return item{}, false
	}
	artists, album := credits(sub)
	if len(artists) == 0 {
		artists = creditFromParts(parts)
	}
	t := music.Track{ID: videoID, Source: SourceID, Name: title, Artists: artists, Album: album}
	t.Album.ImageURL = image
	video := thumbs.thumbIsWide() || strings.Contains(r.get("aspectRatio").str(), "16_9")
	return item{track: &t, video: video}, true
}

// addTo puts it in the section of its kind.
func (it item) addTo(s *music.Section) {
	switch {
	case it.track != nil:
		s.Tracks = append(s.Tracks, *it.track)
	case it.album != nil:
		s.Albums = append(s.Albums, *it.album)
	case it.artist != nil:
		s.Artists = append(s.Artists, *it.artist)
	case it.playlist != nil:
		s.Playlists = append(s.Playlists, *it.playlist)
	}
}

func sectionEmpty(s music.Section) bool {
	return len(s.Tracks)+len(s.Albums)+len(s.Artists)+len(s.Playlists)+len(s.Links) == 0
}

// shelves reads the carousels and shelves of a browse page, such as Home.
func shelves(root node) []music.Section {
	var out []music.Section
	contents := root.get("contents", "singleColumnBrowseResultsRenderer", "tabs", "0", "tabRenderer", "content", "sectionListRenderer", "contents")
	list := contents.list()
	if len(list) == 0 {
		// Continuations have no tabs around them.
		list = root.get("continuationContents", "sectionListContinuation", "contents").list()
	}
	for _, c := range list {
		if car := c.get("musicCarouselShelfRenderer"); car.ok() {
			h := car.get("header", "musicCarouselShelfBasicHeaderRenderer")
			s := music.Section{Title: h.get("title").runs(), Subtitle: h.get("strapline").runs()}
			for _, cell := range car.get("contents").list() {
				var it item
				var ok bool
				if r := cell.get("musicTwoRowItemRenderer"); r.ok() {
					it, ok = twoRowItem(r)
				} else if r := cell.get("musicResponsiveListItemRenderer"); r.ok() {
					it, ok = listItem(r)
				}
				if ok {
					it.addTo(&s)
				}
			}
			if !sectionEmpty(s) {
				out = append(out, s)
			}
			continue
		}
		if sh := c.get("musicShelfRenderer"); sh.ok() {
			s := music.Section{Title: sh.get("title").runs()}
			for _, cell := range sh.get("contents").list() {
				if it, ok := listItem(cell.get("musicResponsiveListItemRenderer")); ok {
					it.addTo(&s)
				}
			}
			if !sectionEmpty(s) {
				out = append(out, s)
			}
		}
	}
	return out
}

// continuation is the token that fetches what follows a list, if any.
func continuation(root node) string {
	for _, c := range root.collect("continuationItemRenderer") {
		ep := c.get("continuationEndpoint")
		if t := ep.get("continuationCommand", "token").str(); t != "" {
			return t
		}
		for _, cmd := range ep.get("commandExecutorCommand", "commands").list() {
			if t := cmd.get("continuationCommand", "token").str(); t != "" {
				return t
			}
		}
	}
	for _, c := range root.collect("nextContinuationData") {
		if t := c.get("continuation").str(); t != "" {
			return t
		}
	}
	return ""
}

// searchResults reads a search page's results of kind, top result first.
func searchResults(root node, kind music.SearchKind) *music.SearchResult {
	res := &music.SearchResult{}
	seen := map[string]bool{}
	add := func(it item) {
		switch {
		case it.track != nil && kind == music.SearchTracks && !it.video:
			if !seen["v"+it.track.ID] {
				seen["v"+it.track.ID] = true
				res.Tracks = append(res.Tracks, *it.track)
			}
		case it.album != nil && kind == music.SearchAlbums:
			if !seen["b"+it.album.ID] {
				seen["b"+it.album.ID] = true
				res.Albums = append(res.Albums, *it.album)
			}
		case it.artist != nil && kind == music.SearchArtists:
			if !seen["b"+it.artist.ID] {
				seen["b"+it.artist.ID] = true
				res.Artists = append(res.Artists, *it.artist)
			}
		case it.playlist != nil && kind == music.SearchPlaylists:
			if !seen["b"+it.playlist.ID] {
				seen["b"+it.playlist.ID] = true
				res.Playlists = append(res.Playlists, *it.playlist)
			}
		}
	}
	for _, r := range root.collect("musicResponsiveListItemRenderer") {
		if it, ok := listItem(r); ok {
			add(it)
		}
	}
	return res
}

// searchParams are the filters of YouTube Music's search, by kind.
var searchParams = map[music.SearchKind]string{
	music.SearchTracks:    "EgWKAQIIAWoKEAkQChAFEAMQBA==",
	music.SearchAlbums:    "EgWKAQIYAWoKEAkQChAFEAMQBA==",
	music.SearchArtists:   "EgWKAQIgAWoKEAkQChAFEAMQBA==",
	music.SearchPlaylists: "EgWKAQIoAWoKEAkQChAFEAMQBA==",
}

// header finds a page's header, whichever of YouTube's it uses.
func header(root node) node {
	for _, name := range []string{"musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer", "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer"} {
		if h := root.collect(name); len(h) > 0 {
			return h[0]
		}
	}
	return node{}
}

func headerImage(h node) string {
	// The header's own picture first: it also holds the artist's avatar
	// beside the strapline, which a walk would find before it.
	for _, path := range [][]string{
		{"thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails"},
		{"foregroundThumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails"},
		{"thumbnail", "croppedSquareThumbnailRenderer", "thumbnail", "thumbnails"},
	} {
		if u := h.get(path...).bestThumb(); u != "" {
			return sized(u)
		}
	}
	for _, t := range h.collect("musicThumbnailRenderer") {
		if u := t.get("thumbnail", "thumbnails").bestThumb(); u != "" {
			return sized(u)
		}
	}
	for _, t := range h.collect("croppedSquareThumbnailRenderer") {
		if u := t.get("thumbnail", "thumbnails").bestThumb(); u != "" {
			return sized(u)
		}
	}
	return ""
}

// rows reads the songs of an album or playlist page, and the token for more.
func rows(root node) ([]music.Track, string) {
	var tracks []music.Track
	for _, r := range root.collect("musicResponsiveListItemRenderer") {
		if it, ok := listItem(r); ok && it.track != nil {
			tracks = append(tracks, *it.track)
		}
	}
	return tracks, continuation(root)
}

// albumPage reads an album's page.
func albumPage(id string, root node) *music.AlbumPage {
	h := header(root)
	a := music.Album{ID: id, Name: h.get("title").runs(), ImageURL: headerImage(h)}
	strap := h.get("straplineTextOne", "runs").list()
	a.Artists, _ = credits(strap)
	if len(a.Artists) == 0 {
		if s := h.get("straplineTextOne").runs(); s != "" {
			a.Artists = artistsOfText(s)
		}
	}
	sub := h.get("subtitle", "runs").list()
	if len(a.Artists) == 0 {
		a.Artists, _ = credits(sub)
	}
	for _, p := range subtitleParts(sub) {
		if len(p) == 4 && p[0] >= '1' && p[0] <= '2' {
			a.Released = p
		}
	}
	tracks, _ := rows(root)
	for i := range tracks {
		t := &tracks[i]
		t.Album = music.Album{ID: id, Name: a.Name, ImageURL: a.ImageURL, Artists: a.Artists}
		if len(t.Artists) == 0 {
			t.Artists = a.Artists
		}
	}
	return &music.AlbumPage{Album: a, Tracks: tracks}
}

// playlistPage reads the first page of a playlist.
func playlistPage(id string, root node) (*music.Playlist, string) {
	h := header(root)
	p := &music.Playlist{ID: id, Name: h.get("title").runs(), ImageURL: headerImage(h)}
	p.Description = h.first(
		[]string{"description", "musicDescriptionShelfRenderer", "description"},
		[]string{"description"},
	).runs()
	if s := h.get("straplineTextOne").runs(); s != "" {
		p.Owner = s
	}
	p.Mine = len(root.collect("musicEditablePlaylistDetailHeaderRenderer")) > 0
	shelf := root.collect("musicPlaylistShelfRenderer")
	var tracks []music.Track
	var token string
	if len(shelf) > 0 {
		for _, c := range shelf[0].get("contents").list() {
			if it, ok := listItem(c.get("musicResponsiveListItemRenderer")); ok && it.track != nil {
				tracks = append(tracks, *it.track)
			}
		}
		token = continuation(shelf[0])
	} else {
		tracks, token = rows(root)
	}
	p.Tracks = tracks
	p.TrackCount = len(tracks)
	return p, token
}

// artistPage reads an artist's page.
func artistPage(id string, root node) (*music.ArtistPage, string) {
	h := header(root)
	a := music.Artist{ID: id, Name: h.get("title").runs(), ImageURL: headerImage(h)}
	if b := h.collect("subscribeButtonRenderer"); len(b) > 0 {
		a.Following = b[0].get("subscribed").str() == "true"
	}
	page := &music.ArtistPage{Artist: a}
	var songsList string
	for _, s := range root.get("contents", "singleColumnBrowseResultsRenderer", "tabs", "0", "tabRenderer", "content", "sectionListRenderer", "contents").list() {
		if sh := s.get("musicShelfRenderer"); sh.ok() {
			for _, c := range sh.get("contents").list() {
				if it, ok := listItem(c.get("musicResponsiveListItemRenderer")); ok && it.track != nil {
					if len(it.track.Artists) == 0 {
						it.track.Artists = []music.Artist{{ID: id, Name: a.Name}}
					}
					page.Tracks = append(page.Tracks, *it.track)
				}
			}
			songsList = sh.get("title", "runs", "0", "navigationEndpoint", "browseEndpoint", "browseId").str()
			continue
		}
		if car := s.get("musicCarouselShelfRenderer"); car.ok() {
			for _, c := range car.get("contents").list() {
				if it, ok := twoRowItem(c.get("musicTwoRowItemRenderer")); ok && it.album != nil {
					if len(it.album.Artists) == 0 {
						it.album.Artists = []music.Artist{{ID: id, Name: a.Name}}
					}
					page.Albums = append(page.Albums, *it.album)
				}
			}
		}
	}
	return page, songsList
}

// queueRows reads the tracks of a `next` answer: the up-next of a radio.
func queueRows(root node) []music.Track {
	var out []music.Track
	seen := map[string]bool{}
	for _, r := range root.collect("playlistPanelVideoRenderer") {
		id := r.get("videoId").str()
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		byline := r.get("longBylineText", "runs").list()
		artists, album := credits(byline)
		if len(artists) == 0 {
			var b strings.Builder
			for _, run := range byline {
				t := run.get("text").str()
				if strings.Contains(t, "•") {
					break
				}
				b.WriteString(t)
			}
			artists = artistsOfText(b.String())
		}
		t := music.Track{
			ID: id, Source: SourceID, Name: r.get("title").runs(), Artists: artists, Album: album,
			Duration: parseDuration(r.get("lengthText").runs()),
		}
		t.Album.ImageURL = sized(r.get("thumbnail", "thumbnails").bestThumb())
		out = append(out, t)
	}
	return out
}

// suggestions reads the queries a typeahead suggests.
func suggestions(root node) []string {
	var out []string
	for _, s := range root.collect("searchSuggestionRenderer") {
		q := s.get("navigationEndpoint", "searchEndpoint", "query").str()
		if q == "" {
			q = s.get("suggestion").runs()
		}
		if q != "" {
			out = append(out, q)
		}
	}
	return out
}
