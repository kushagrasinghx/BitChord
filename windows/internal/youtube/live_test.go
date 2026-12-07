package youtube

import (
	"bytes"
	"io"
	"net/http"
	"os"
	"testing"

	"github.com/egoist/mygo/audio"
	_ "github.com/egoist/mygo/audio/aac"

	"bitchord/internal/music"
)

// The live tests ask YouTube itself, to catch it changing what it answers:
// they run only with BITCHORD_LIVE=1.
func live(t *testing.T) *Source {
	t.Helper()
	if os.Getenv("BITCHORD_LIVE") == "" {
		t.Skip("set BITCHORD_LIVE=1 to ask YouTube")
	}
	s, err := New(t.TempDir(), nil)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

// Searching finds songs, albums, artists and playlists, with a next page.
func TestLiveSearch(t *testing.T) {
	s := live(t)
	for _, kind := range []music.SearchKind{music.SearchTracks, music.SearchAlbums, music.SearchArtists, music.SearchPlaylists} {
		res, err := s.Search("daft punk", kind, 0)
		if err != nil {
			t.Fatal(kind, err)
		}
		if res.Len() == 0 {
			t.Fatalf("%s: nothing found", kind)
		}
		t.Logf("%s: %d, more=%v; first %+v", kind, res.Len(), res.More, first(res))
		if kind == music.SearchTracks {
			tr := res.Tracks[0]
			if tr.ID == "" || tr.Name == "" || len(tr.Artists) == 0 || tr.Duration == 0 || tr.Album.ImageURL == "" {
				t.Errorf("song missing fields: %+v", tr)
			}
			if res.More {
				more, err := s.Search("daft punk", kind, res.Len())
				if err != nil || more.Len() == 0 {
					t.Errorf("next page: %v, %d", err, more.Len())
				}
			}
		}
	}
}

func first(r *music.SearchResult) any {
	switch {
	case len(r.Tracks) > 0:
		return r.Tracks[0]
	case len(r.Albums) > 0:
		return r.Albums[0]
	case len(r.Artists) > 0:
		return r.Artists[0]
	case len(r.Playlists) > 0:
		return r.Playlists[0]
	}
	return nil
}

// Home, an album, an artist and a playlist open with their contents.
func TestLivePages(t *testing.T) {
	s := live(t)
	home, err := s.Home()
	if err != nil || len(home.Sections) == 0 {
		t.Fatalf("home: %v, %d sections", err, len(home.Sections))
	}
	for _, sec := range home.Sections {
		t.Logf("home: %q tracks=%d albums=%d artists=%d playlists=%d", sec.Title, len(sec.Tracks), len(sec.Albums), len(sec.Artists), len(sec.Playlists))
	}

	albums, err := s.Search("random access memories", music.SearchAlbums, 0)
	if err != nil || len(albums.Albums) == 0 {
		t.Fatalf("album search: %v", err)
	}
	ap, err := s.Album(albums.Albums[0].ID)
	if err != nil || len(ap.Tracks) == 0 {
		t.Fatalf("album: %v, %+v", err, ap)
	}
	t.Logf("album %q by %v, %s: %d tracks, first %+v", ap.Album.Name, ap.Album.Artists, ap.Album.Released, len(ap.Tracks), ap.Tracks[0])

	artists, err := s.Search("daft punk", music.SearchArtists, 0)
	if err != nil || len(artists.Artists) == 0 {
		t.Fatalf("artist search: %v", err)
	}
	art, err := s.Artist(artists.Artists[0].ID)
	if err != nil || art.Artist.Name == "" || len(art.Tracks) == 0 {
		t.Fatalf("artist: %v, %+v", err, art)
	}
	t.Logf("artist %q: %d tracks, %d albums", art.Artist.Name, len(art.Tracks), len(art.Albums))

	lists, err := s.Search("daft punk", music.SearchPlaylists, 0)
	if err != nil || len(lists.Playlists) == 0 {
		t.Fatalf("playlist search: %v", err)
	}
	pl, err := s.Playlist(lists.Playlists[0].ID)
	if err != nil || len(pl.Tracks) == 0 {
		t.Fatalf("playlist %s: %v", lists.Playlists[0].ID, err)
	}
	t.Logf("playlist %q: %d tracks", pl.Name, len(pl.Tracks))

	for _, p := range []string{"explore", "charts", "moods"} {
		b, err := s.Browse(p)
		if err != nil || len(b.Sections) == 0 {
			t.Errorf("browse %s: %v", p, err)
			continue
		}
		t.Logf("browse %s: %d sections, first %q", p, len(b.Sections), b.Sections[0].Title)
	}
}

// A song's radio goes on with new songs; its lyrics are found.
func TestLiveRadioLyrics(t *testing.T) {
	s := live(t)
	res, err := s.Search("get lucky daft punk", music.SearchTracks, 0)
	if err != nil || len(res.Tracks) == 0 {
		t.Fatal(err)
	}
	id := res.Tracks[0].ID
	a, err := s.StationNext(radioPrefix + id)
	if err != nil || len(a) == 0 {
		t.Fatalf("radio: %v", err)
	}
	b, err := s.StationNext(radioPrefix + id)
	if err != nil {
		t.Fatalf("radio again: %v", err)
	}
	t.Logf("radio: %d then %d", len(a), len(b))
	ly, err := s.Lyrics(id)
	if err != nil || (ly.LRC == "" && len(ly.Lines) == 0) {
		t.Errorf("lyrics: %v %+v", err, ly)
	}
}

// A song streams whole through the proxy, and decodes as AAC.
func TestLiveStream(t *testing.T) {
	s := live(t)
	st, err := s.Stream("dQw4w9WgXcQ", "high")
	if err != nil {
		t.Fatal(err)
	}
	res, err := http.Get(st.URL)
	if err != nil {
		t.Fatal(err)
	}
	data, err := io.ReadAll(res.Body)
	res.Body.Close()
	if err != nil || res.StatusCode != 200 {
		t.Fatalf("status %d, %v", res.StatusCode, err)
	}
	if int64(len(data)) != st.Size {
		t.Fatalf("got %d bytes of %d", len(data), st.Size)
	}
	d, _, err := audio.NewDecoder(bytes.NewReader(data))
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("%d bytes, %d Hz, %d ch, %d frames", len(data), d.SampleRate(), d.Channels(), d.Len())

	// A seek past the first megabyte asks for the rest from there.
	req, _ := http.NewRequest("GET", st.URL, nil)
	req.Header.Set("Range", "bytes=2000000-")
	res, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	tail, err := io.ReadAll(res.Body)
	res.Body.Close()
	if err != nil || res.StatusCode != http.StatusPartialContent || !bytes.Equal(tail, data[2000000:]) {
		t.Fatalf("seek: status %d, %d bytes, %v", res.StatusCode, len(tail), err)
	}
}

// Songs of other kinds stream whole too: a long one, an old one, a new one.
func TestLiveStreamMany(t *testing.T) {
	s := live(t)
	for _, q := range []string{"bohemian rhapsody queen", "taylor swift fortnight", "lose yourself eminem", "arijit singh tum hi ho"} {
		res, err := s.Search(q, music.SearchTracks, 0)
		if err != nil || len(res.Tracks) == 0 {
			t.Fatalf("%s: %v", q, err)
		}
		tr := res.Tracks[0]
		st, err := s.Stream(tr.ID, "high")
		if err != nil {
			t.Errorf("%s (%s): %v", q, tr.ID, err)
			continue
		}
		r, err := http.Get(st.URL)
		if err != nil {
			t.Fatal(err)
		}
		n, err := io.Copy(io.Discard, r.Body)
		r.Body.Close()
		if err != nil || n != st.Size {
			t.Errorf("%s (%s): %d of %d bytes, %v", q, tr.ID, n, st.Size, err)
			continue
		}
		t.Logf("%s: %q, %d bytes", q, tr.Name, n)
	}
}
