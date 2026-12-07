package youtube

import (
	"encoding/json"
	"math"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"bitchord/internal/music"
)

var lyricsClient = &http.Client{Timeout: 8 * time.Second}

// lrclibAgent is who the app says it is to LRCLIB, which asks clients to.
const lrclibAgent = "BitChord (https://github.com/kushagrasinghx/BitChord)"

// titleNoise is what YouTube adds to titles that lyrics sites don't have.
var titleNoise = regexp.MustCompile(`(?i)\s*[(\[](official|lyrics?|audio|video|music video|visualizer|hd|hq|4k|remaster(ed)?[^)\]]*)[^)\]]*[)\]]`)

// lrclib finds a track's synced lyrics on lrclib.net, by its title, artist
// and length.
func lrclib(t music.Track) (string, error) {
	title := strings.TrimSpace(titleNoise.ReplaceAllString(t.Name, ""))
	artist := ""
	if len(t.Artists) > 0 {
		artist = t.Artists[0].Name
	}
	if title == "" || artist == "" {
		return "", nil
	}
	secs := int(math.Round(float64(t.Duration) / 1000))
	q := url.Values{"track_name": {title}, "artist_name": {artist}}
	if secs > 0 {
		q.Set("duration", strconv.Itoa(secs))
		var one struct {
			SyncedLyrics string `json:"syncedLyrics"`
		}
		if ok, _ := getJSON("https://lrclib.net/api/get?"+q.Encode(), &one); ok && one.SyncedLyrics != "" {
			return one.SyncedLyrics, nil
		}
		q.Del("duration")
	}
	var many []struct {
		Duration     float64 `json:"duration"`
		SyncedLyrics string  `json:"syncedLyrics"`
	}
	if ok, err := getJSON("https://lrclib.net/api/search?"+q.Encode(), &many); !ok {
		return "", err
	}
	best, bestOff := "", math.Inf(1)
	for _, m := range many {
		if m.SyncedLyrics == "" {
			continue
		}
		off := math.Abs(m.Duration - float64(secs))
		if secs == 0 {
			off = 0
		}
		if off < bestOff {
			best, bestOff = m.SyncedLyrics, off
		}
		if secs == 0 {
			break
		}
	}
	if secs > 0 && bestOff > 10 {
		return "", nil // another recording's timing would be wrong
	}
	return best, nil
}

func getJSON(u string, v any) (bool, error) {
	req, _ := http.NewRequest("GET", u, nil)
	req.Header.Set("User-Agent", lrclibAgent)
	req.Header.Set("Accept", "application/json")
	res, err := lyricsClient.Do(req)
	if err != nil {
		return false, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return false, nil
	}
	return json.NewDecoder(res.Body).Decode(v) == nil, nil
}

// ytLyrics reads YouTube Music's own lyrics of a video: timed, line by line,
// where it has them, which only its Android app is answered.
func (c *Client) ytLyrics(videoID string) ([]music.LyricLine, error) {
	next, err := c.post(request{endpoint: "next", body: map[string]any{"videoId": videoID, "isAudioOnly": true}})
	if err != nil {
		return nil, err
	}
	var browseID, params string
	for _, tab := range next.collect("tabRenderer") {
		ep := tab.get("endpoint", "browseEndpoint")
		if id := ep.get("browseId").str(); strings.HasPrefix(id, "MPLYt") {
			browseID, params = id, ep.get("params").str()
			break
		}
	}
	if browseID == "" {
		return nil, nil
	}
	body := map[string]any{"browseId": browseID}
	if params != "" {
		body["params"] = params
	}
	page, err := c.post(request{endpoint: "browse", body: body, mobile: true})
	if err != nil {
		return nil, err
	}
	var lines []music.LyricLine
	for _, data := range page.collect("timedLyricsData") {
		for _, l := range data.list() {
			start, _ := strconv.ParseInt(l.get("cueRange", "startTimeMilliseconds").str(), 10, 64)
			end, _ := strconv.ParseInt(l.get("cueRange", "endTimeMilliseconds").str(), 10, 64)
			lines = append(lines, music.LyricLine{Start: start, End: end, Text: l.get("lyricLine").str()})
		}
		if len(lines) > 0 {
			break
		}
	}
	return lines, nil
}
