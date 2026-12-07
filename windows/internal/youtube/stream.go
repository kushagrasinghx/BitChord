package youtube

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"bitchord/internal/music"
)

// playerClient is an identity the player is asked as. They follow the
// Android app's (InnerTubeX v0.7.0, extraction/strategy/PlaybackClientCatalog.kt
// and models/YouTubeClient.kt): the clients it picks on its own for a direct
// stream, in its order, of those that need neither YouTube's player script
// run nor a proof of origin token minted.
type playerClient struct {
	name, version, id, userAgent string
	// context is what else the request's context says of the device.
	context map[string]any
	// music asks music.youtube.com's player rather than www.youtube.com's.
	music bool
	// chunk is the most googlevideo serves at once for a URL it minted.
	chunk int64
	// mediaAgent is the User-Agent the media is fetched with, or none.
	mediaAgent string
}

// playerClients are tried in order until one answers with an AAC stream.
//
// Android VR, which the app first asked, isn't among them: googlevideo
// refuses its URLs every range after the first megabyte (InnerTubeX keeps it
// for benchmarks only, for this).
var playerClients = []playerClient{{
	// visionOS 0.1: anonymous, plain URLs, the Android app's first choice.
	name: "VISIONOS", version: "0.1", id: "101",
	userAgent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
	context: map[string]any{
		"osName": "VISION_OS", "osVersion": "1.3",
		"deviceMake": "Apple", "deviceModel": "RealityDevice14,1", "platform": "MOBILE",
	},
	music: true,
	chunk: 1 << 20,
}}

// urlLifetime is how long a resolved stream URL is used before resolving it
// again; googlevideo's expire after six hours.
const urlLifetime = 5 * time.Hour

// audioFormat is an audio-only stream of a video.
type audioFormat struct {
	Itag          int     `json:"itag"`
	URL           string  `json:"url"`
	MimeType      string  `json:"mimeType"`
	Bitrate       int     `json:"bitrate"`
	ContentLength string  `json:"contentLength"`
	LoudnessDb    float64 `json:"loudnessDb"`
	AudioChannels int     `json:"audioChannels"`
}

type playerResponse struct {
	PlayabilityStatus struct {
		Status string `json:"status"`
		Reason string `json:"reason"`
	} `json:"playabilityStatus"`
	StreamingData struct {
		AdaptiveFormats []audioFormat `json:"adaptiveFormats"`
	} `json:"streamingData"`
	VideoDetails struct {
		VideoID       string `json:"videoId"`
		Title         string `json:"title"`
		Author        string `json:"author"`
		LengthSeconds string `json:"lengthSeconds"`
	} `json:"videoDetails"`
}

// resolved is a stream found for a video, and the client that found it,
// whose rules its fetches follow.
type resolved struct {
	format audioFormat
	client playerClient
	size   int64
	at     time.Time
}

// player asks for a video's streams as cl.
func (c *Client) player(cl playerClient, videoID string) (*playerResponse, error) {
	vd, err := c.VisitorData()
	if err != nil {
		return nil, err
	}
	ctx := map[string]any{
		"clientName": cl.name, "clientVersion": cl.version,
		"hl": c.HL, "gl": firstNonEmpty(c.GL, "US"),
		"visitorData": vd,
	}
	for k, v := range cl.context {
		ctx[k] = v
	}
	body, _ := json.Marshal(map[string]any{
		"videoId":        videoID,
		"context":        map[string]any{"client": ctx, "user": map[string]any{}},
		"contentCheckOk": true,
		"racyCheckOk":    true,
	})
	origin := "https://www.youtube.com"
	if cl.music {
		origin = "https://music.youtube.com"
	}
	req, _ := http.NewRequest("POST", origin+"/youtubei/v1/player?prettyPrint=false", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", cl.userAgent)
	req.Header.Set("X-Goog-Api-Format-Version", "1")
	req.Header.Set("X-YouTube-Client-Name", cl.id)
	req.Header.Set("X-YouTube-Client-Version", cl.version)
	req.Header.Set("Origin", origin)
	req.Header.Set("X-Origin", origin)
	req.Header.Set("Referer", origin+"/")
	req.Header.Set("Accept-Language", c.acceptLanguage())
	req.Header.Set("X-Goog-Visitor-Id", vd)
	data, err := c.do(req, body)
	if err != nil {
		return nil, err
	}
	var pr playerResponse
	if err := json.Unmarshal(data, &pr); err != nil {
		return nil, err
	}
	return &pr, nil
}

func firstNonEmpty(s ...string) string {
	for _, v := range s {
		if v != "" {
			return v
		}
	}
	return ""
}

// resolve finds the AAC stream of a video, asking each client in turn: itag
// 140, AAC-LC at 128 kb/s in MP4, which the app decodes. YouTube's Opus
// streams (WebM) it doesn't.
func (c *Client) resolve(videoID string) (*resolved, error) {
	var why error = music.Fail(music.ErrUnavailable, "no AAC stream")
	for _, cl := range playerClients {
		r, err := c.resolveAs(cl, videoID)
		if err == nil {
			return r, nil
		}
		why = err
	}
	return nil, why
}

func (c *Client) resolveAs(cl playerClient, videoID string) (*resolved, error) {
	pr, err := c.player(cl, videoID)
	if err != nil {
		return nil, err
	}
	if pr.PlayabilityStatus.Status != "OK" {
		// A refusal may be of this visitor alone: try once more as a new one.
		if pr.PlayabilityStatus.Status == "LOGIN_REQUIRED" {
			c.mu.Lock()
			if !c.sessionVisitor {
				c.visitor = ""
			}
			c.mu.Unlock()
			if again, err := c.player(cl, videoID); err == nil && again.PlayabilityStatus.Status == "OK" {
				pr = again
			}
		}
		if pr.PlayabilityStatus.Status != "OK" {
			reason := pr.PlayabilityStatus.Reason
			if reason == "" {
				reason = pr.PlayabilityStatus.Status
			}
			return nil, music.Fail(music.ErrUnavailable, reason)
		}
	}
	var best *audioFormat
	for i, f := range pr.StreamingData.AdaptiveFormats {
		if f.URL == "" || !strings.HasPrefix(f.MimeType, "audio/mp4") || !strings.Contains(f.MimeType, "mp4a.40.2") {
			continue
		}
		if best == nil || f.Bitrate > best.Bitrate {
			best = &pr.StreamingData.AdaptiveFormats[i]
		}
	}
	if best == nil {
		return nil, music.Fail(music.ErrUnavailable, "no AAC stream")
	}
	f := *best
	f.URL = withNonce(f.URL)
	size, _ := strconv.ParseInt(f.ContentLength, 10, 64)
	return &resolved{format: f, client: cl, size: size, at: time.Now()}, nil
}

// withNonce adds a client playback nonce to a media URL, as a player does:
// sixteen characters of the URL-safe base64 alphabet.
func withNonce(u string) string {
	if strings.Contains(u, "&cpn=") || strings.Contains(u, "?cpn=") {
		return u
	}
	const alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
	b := make([]byte, 16)
	rand.Read(b)
	for i := range b {
		b[i] = alphabet[int(b[i])%len(alphabet)]
	}
	sep := "&"
	if !strings.Contains(u, "?") {
		sep = "?"
	}
	return u + sep + "cpn=" + string(b)
}

// Streamer serves YouTube's audio to the player on 127.0.0.1, as one whole
// file per track, which it fetches from googlevideo range by range as the
// player reads.
type Streamer struct {
	client *Client
	secret string
	base   string

	mu    sync.Mutex
	known map[string]*resolved // by videoID
}

// NewStreamer starts serving on a free port of the loopback interface.
func NewStreamer(c *Client) (*Streamer, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	b := make([]byte, 16)
	rand.Read(b)
	s := &Streamer{client: c, secret: hex.EncodeToString(b), known: map[string]*resolved{}}
	s.base = "http://" + ln.Addr().String() + "/" + s.secret + "/"
	go http.Serve(ln, s)
	return s, nil
}

// lookup gives the stream of a video, resolving it when it isn't known or
// has expired, or when fresh is set.
func (s *Streamer) lookup(videoID string, fresh bool) (*resolved, error) {
	s.mu.Lock()
	r := s.known[videoID]
	s.mu.Unlock()
	if r != nil && !fresh && time.Since(r.at) < urlLifetime {
		return r, nil
	}
	r, err := s.client.resolve(videoID)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	s.known[videoID] = r
	s.mu.Unlock()
	return r, nil
}

// Stream answers what the player plays for a video.
func (s *Streamer) Stream(videoID string) (*music.Stream, error) {
	r, err := s.lookup(videoID, false)
	if err != nil {
		return nil, err
	}
	return &music.Stream{
		URL:     s.base + videoID + ".m4a",
		Type:    "m4a",
		Quality: "high",
		BitRate: r.format.Bitrate / 1000,
		Size:    r.size,
	}, nil
}

// ServeHTTP answers the player: the whole file, or the range it asks for.
// Only paths with the secret are served, as other programs of the machine
// can reach the port too.
func (s *Streamer) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	rest, ok := strings.CutPrefix(req.URL.Path, "/"+s.secret+"/")
	videoID, ok2 := strings.CutSuffix(rest, ".m4a")
	if !ok || !ok2 || videoID == "" || strings.Contains(videoID, "/") {
		http.NotFound(w, req)
		return
	}
	r, err := s.lookup(videoID, false)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	start, end := int64(0), r.size-1
	status := http.StatusOK
	if h := req.Header.Get("Range"); h != "" && r.size > 0 {
		if a, b, ok := parseRange(h, r.size); ok {
			start, end, status = a, b, http.StatusPartialContent
			w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", a, b, r.size))
		}
	}
	w.Header().Set("Content-Type", "audio/mp4")
	w.Header().Set("Accept-Ranges", "bytes")
	if r.size > 0 {
		w.Header().Set("Content-Length", strconv.FormatInt(end-start+1, 10))
	}
	w.WriteHeader(status)
	if req.Method == http.MethodHead {
		return
	}
	s.copyRange(req, w, videoID, r, start, end)
}

// copyRange writes bytes start to end of the video's stream, fetching them
// in ranges googlevideo serves. A URL refused midway (403, as one expires) is
// resolved again and the copy goes on where it was.
func (s *Streamer) copyRange(req *http.Request, w io.Writer, videoID string, r *resolved, start, end int64) {
	retried := false
	for pos := start; pos <= end; {
		if req.Context().Err() != nil {
			return
		}
		last := min(pos+r.client.chunk-1, end)
		n, err := s.fetch(req, w, r, pos, last)
		pos += n
		if err == nil {
			retried = false
			continue
		}
		var he *ErrHTTP
		if errors.As(err, &he) && (he.Status == http.StatusForbidden || he.Status == http.StatusGone) && !retried {
			fresh, rerr := s.lookup(videoID, true)
			if rerr != nil {
				return
			}
			r, retried = fresh, true
			continue
		}
		if n > 0 {
			continue // the connection dropped midway: ask for the rest
		}
		if retried {
			return
		}
		retried = true
		time.Sleep(300 * time.Millisecond)
	}
}

// fetch copies bytes a to b of r's stream into w, and tells how many it
// copied. It asks as the Android app does: a Range header, and the headers
// of the client that minted the URL.
func (s *Streamer) fetch(req *http.Request, w io.Writer, r *resolved, a, b int64) (int64, error) {
	up, _ := http.NewRequestWithContext(req.Context(), "GET", r.format.URL, nil)
	up.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", a, b))
	if r.client.mediaAgent != "" {
		up.Header.Set("User-Agent", r.client.mediaAgent)
	}
	res, err := streamClient.Do(up)
	if err != nil {
		return 0, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK && res.StatusCode != http.StatusPartialContent {
		return 0, &ErrHTTP{Status: res.StatusCode}
	}
	return io.Copy(w, res.Body)
}

// streamClient fetches audio: no overall timeout, as a range of a slow
// connection takes what it takes, but one for the answer to start.
var streamClient = &http.Client{Transport: &http.Transport{
	Proxy:                 http.ProxyFromEnvironment,
	ResponseHeaderTimeout: 20 * time.Second,
	IdleConnTimeout:       90 * time.Second,
	MaxIdleConnsPerHost:   4,
}}

// parseRange reads a single "bytes=a-b" range of a file of size bytes.
func parseRange(h string, size int64) (int64, int64, bool) {
	spec, ok := strings.CutPrefix(h, "bytes=")
	if !ok || strings.Contains(spec, ",") {
		return 0, 0, false
	}
	as, bs, ok := strings.Cut(spec, "-")
	if !ok {
		return 0, 0, false
	}
	if as == "" { // the last b bytes
		n, err := strconv.ParseInt(bs, 10, 64)
		if err != nil || n <= 0 {
			return 0, 0, false
		}
		return max(size-n, 0), size - 1, true
	}
	a, err := strconv.ParseInt(as, 10, 64)
	if err != nil || a >= size {
		return 0, 0, false
	}
	b := size - 1
	if bs != "" {
		if b, err = strconv.ParseInt(bs, 10, 64); err != nil || b < a {
			return 0, 0, false
		}
		b = min(b, size-1)
	}
	return a, b, true
}
