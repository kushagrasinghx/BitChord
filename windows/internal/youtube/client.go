package youtube

import (
	"bytes"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	musicBase   = "https://music.youtube.com/youtubei/v1/"
	musicOrigin = "https://music.youtube.com"

	// webRemixVersion is used until the signed-in shell tells the live one.
	webRemixVersion  = "1.20260707.12.00"
	webRemixClientID = "67"

	// androidMusic is the client YouTube Music's timed lyrics answer to.
	androidMusicVersion  = "7.21.50"
	androidMusicClientID = "21"

	webUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
)

// ErrHTTP is a response of a status other than 2xx.
type ErrHTTP struct {
	Status int
	Body   string
}

func (e *ErrHTTP) Error() string { return fmt.Sprintf("youtube: HTTP %d", e.Status) }

// Client talks to YouTube Music's InnerTube API as its web client does.
// It is safe for concurrent use.
type Client struct {
	HTTP *http.Client
	// HL is the language answers come in, GL the region; GL empty lets
	// YouTube take the region from the address.
	HL, GL string

	mu      sync.Mutex
	visitor string // visitorData: who an anonymous client is, to YouTube
	// The session, when signed in.
	cookie     string
	authUser   string
	pageID     string // a brand channel's, sent as X-Goog-PageId
	dataSyncID string // sent as onBehalfOfUser
	loggedIn   bool
	version    string // WEB_REMIX's, from the signed-in shell
	scoped     bool   // the shell has been read for this cookie
	// sessionVisitor marks visitorData that came with the session, which an
	// anonymous one mustn't replace.
	sessionVisitor bool
}

// NewClient returns a client with sensible defaults.
func NewClient() *Client {
	return &Client{HTTP: &http.Client{Timeout: 30 * time.Second}, HL: "en"}
}

// SetCookie signs requests in as the session the cookie holds; empty signs
// out. The session's scope is read again before the next signed request.
func (c *Client) SetCookie(cookie string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.cookie = strings.TrimSpace(cookie)
	c.scoped = false
	c.authUser, c.pageID, c.dataSyncID, c.version = "", "", "", ""
	c.loggedIn = false
	if c.sessionVisitor {
		c.visitor, c.sessionVisitor = "", false
	}
}

// Cookie is the session's cookie, empty when signed out.
func (c *Client) Cookie() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.cookie
}

// SignedIn reports whether there's a session to sign requests with.
func (c *Client) SignedIn() bool { return sapisid(c.Cookie()) != "" }

// VisitorData returns who an anonymous client is to YouTube, minting it the
// first time. YouTube asks clients that bring none to sign in to prove
// they're not a bot, and the player answers them nothing.
func (c *Client) VisitorData() (string, error) {
	c.mu.Lock()
	vd := c.visitor
	c.mu.Unlock()
	if vd != "" {
		return vd, nil
	}
	vd, err := c.mintVisitor()
	if err != nil {
		return "", err
	}
	c.mu.Lock()
	if c.visitor == "" {
		c.visitor = vd
	}
	vd = c.visitor
	c.mu.Unlock()
	return vd, nil
}

var visitorPattern = regexp.MustCompile(`"(Cg[A-Za-z0-9_%\-]{20,})"`)

// mintVisitor reads a fresh visitorData from www.youtube.com/sw.js_data,
// the service worker's bootstrap data, which carries one for whoever asks.
func (c *Client) mintVisitor() (string, error) {
	req, _ := http.NewRequest("GET", "https://www.youtube.com/sw.js_data", nil)
	req.Header.Set("User-Agent", webUserAgent)
	req.Header.Set("Accept-Language", c.acceptLanguage())
	res, err := c.HTTP.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if err != nil {
		return "", err
	}
	if res.StatusCode/100 != 2 {
		return "", &ErrHTTP{Status: res.StatusCode}
	}
	m := visitorPattern.FindSubmatch(body)
	if m == nil {
		return "", errors.New("youtube: no visitorData in sw.js_data")
	}
	vd, err := url.QueryUnescape(string(m[1]))
	if err != nil {
		vd = string(m[1])
	}
	return vd, nil
}

func (c *Client) acceptLanguage() string {
	hl := c.HL
	if hl == "" || hl == "en" {
		return "en-US,en;q=0.9"
	}
	return hl + ",en;q=0.8"
}

// request is one InnerTube call.
type request struct {
	endpoint string
	body     map[string]any
	query    url.Values
	// anonymous leaves the session out even when signed in.
	anonymous bool
	// mobile asks as the Android YouTube Music app, anonymously.
	mobile bool
}

// post makes an InnerTube call and decodes its answer.
func (c *Client) post(r request) (node, error) {
	signed := !r.anonymous && !r.mobile && c.SignedIn()
	if signed {
		if err := c.scope(); err != nil {
			return node{}, err
		}
	}
	vd, err := c.VisitorData()
	if err != nil && !signed {
		return node{}, err
	}

	c.mu.Lock()
	version := c.version
	cookie, authUser, pageID, dataSyncID, loggedIn := c.cookie, c.authUser, c.pageID, c.dataSyncID, c.loggedIn
	c.mu.Unlock()
	if version == "" {
		version = webRemixVersion
	}
	clientName, clientID := "WEB_REMIX", webRemixClientID
	if r.mobile {
		clientName, version, clientID = "ANDROID_MUSIC", androidMusicVersion, androidMusicClientID
	}

	client := map[string]any{"clientName": clientName, "clientVersion": version, "hl": c.HL}
	if c.GL != "" {
		client["gl"] = c.GL
	}
	if vd != "" {
		client["visitorData"] = vd
	}
	user := map[string]any{"lockedSafetyMode": false}
	if signed && loggedIn && dataSyncID != "" {
		user["onBehalfOfUser"] = dataSyncID
	}
	body := map[string]any{
		"context": map[string]any{
			"client":  client,
			"user":    user,
			"request": map[string]any{"useSsl": true},
		},
	}
	for k, v := range r.body {
		body[k] = v
	}
	data, _ := json.Marshal(body)

	q := url.Values{"prettyPrint": {"false"}}
	if c.HL != "" {
		q.Set("hl", c.HL)
	}
	for k, v := range r.query {
		q[k] = v
	}
	req, _ := http.NewRequest("POST", musicBase+r.endpoint+"?"+q.Encode(), bytes.NewReader(data))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept-Language", c.acceptLanguage())
	req.Header.Set("X-YouTube-Client-Name", clientID)
	req.Header.Set("X-YouTube-Client-Version", version)
	if vd != "" {
		req.Header.Set("X-Goog-Visitor-Id", vd)
	}
	if r.mobile {
		req.Header.Set("User-Agent", "com.google.android.apps.youtube.music/"+androidMusicVersion+" (Linux; U; Android 15; en_US) gzip")
	} else {
		req.Header.Set("User-Agent", webUserAgent)
		req.Header.Set("Origin", musicOrigin)
		req.Header.Set("X-Origin", musicOrigin)
		req.Header.Set("Referer", musicOrigin+"/")
	}
	if signed {
		req.Header.Set("Cookie", cookie)
		req.Header.Set("Authorization", sapisidHash(sapisid(cookie), musicOrigin, time.Now()))
		if authUser == "" {
			authUser = "0"
		}
		req.Header.Set("X-Goog-AuthUser", authUser)
		if pageID != "" {
			req.Header.Set("X-Goog-PageId", pageID)
		}
	}

	res, err := c.do(req, data)
	if err != nil {
		return node{}, err
	}
	n, err := parseNode(res)
	if err != nil {
		return node{}, err
	}
	// An anonymous client keeps the visitorData YouTube answers with.
	if got := n.get("responseContext", "visitorData").str(); got != "" {
		c.mu.Lock()
		if c.visitor == "" {
			c.visitor = got
		}
		c.mu.Unlock()
	}
	return n, nil
}

// do sends req, again after a short wait when the network failed, and gives
// the body of a 2xx answer.
func (c *Client) do(req *http.Request, body []byte) ([]byte, error) {
	var last error
	for attempt := range 3 {
		if attempt > 0 {
			time.Sleep(time.Duration(attempt) * 500 * time.Millisecond)
			if body != nil {
				req.Body = io.NopCloser(bytes.NewReader(body))
			}
		}
		res, err := c.HTTP.Do(req)
		if err != nil {
			last = err
			continue
		}
		data, err := io.ReadAll(io.LimitReader(res.Body, 32<<20))
		res.Body.Close()
		if err != nil {
			last = err
			continue
		}
		if res.StatusCode/100 != 2 {
			return nil, &ErrHTTP{Status: res.StatusCode, Body: string(data[:min(len(data), 512)])}
		}
		return data, nil
	}
	return nil, last
}

// sapisid is the cookie the Authorization header is computed from.
func sapisid(cookie string) string {
	vals := map[string]string{}
	for _, part := range strings.Split(cookie, ";") {
		k, v, ok := strings.Cut(strings.TrimSpace(part), "=")
		if ok {
			vals[k] = v
		}
	}
	for _, k := range []string{"SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"} {
		if v := vals[k]; v != "" {
			return v
		}
	}
	return ""
}

// sapisidHash is the Authorization header Google's web clients sign their
// requests with: a hash of the time, the SAPISID cookie and the origin.
func sapisidHash(sapisid, origin string, now time.Time) string {
	ts := strconv.FormatInt(now.Unix(), 10)
	sum := sha1.Sum([]byte(ts + " " + sapisid + " " + origin))
	return "SAPISIDHASH " + ts + "_" + hex.EncodeToString(sum[:])
}

var (
	ytcfgLoggedIn  = regexp.MustCompile(`"LOGGED_IN"\s*:\s*(true|false)`)
	ytcfgDataSync  = regexp.MustCompile(`"DATASYNC_ID"\s*:\s*"([^"]+)"`)
	ytcfgDelegated = regexp.MustCompile(`"DELEGATED_SESSION_ID"\s*:\s*"([^"]+)"`)
	ytcfgSession   = regexp.MustCompile(`"SESSION_INDEX"\s*:\s*"?(\d+)`)
	ytcfgVisitor   = regexp.MustCompile(`"VISITOR_DATA"\s*:\s*"([^"]+)"`)
	ytcfgVersion   = regexp.MustCompile(`"INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"`)
)

// scope reads, once per cookie, who the session is from music.youtube.com's
// own page: which Google account of the browser (X-Goog-AuthUser), which
// channel, the client version the site runs and the session's visitorData.
func (c *Client) scope() error {
	c.mu.Lock()
	if c.scoped {
		c.mu.Unlock()
		return nil
	}
	cookie := c.cookie
	c.mu.Unlock()

	req, _ := http.NewRequest("GET", musicOrigin+"/", nil)
	req.Header.Set("User-Agent", webUserAgent)
	req.Header.Set("Accept-Language", c.acceptLanguage())
	req.Header.Set("Cookie", cookie)
	req.Header.Set("Authorization", sapisidHash(sapisid(cookie), musicOrigin, time.Now()))
	data, err := c.do(req, nil)
	if err != nil {
		return err
	}
	page := string(data)
	find := func(re *regexp.Regexp) string {
		if m := re.FindStringSubmatch(page); m != nil {
			return m[1]
		}
		return ""
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	if c.cookie != cookie {
		return nil // signed out or in again meanwhile
	}
	c.loggedIn = find(ytcfgLoggedIn) == "true"
	c.version = find(ytcfgVersion)
	if c.loggedIn {
		c.authUser = find(ytcfgSession)
		c.pageID = find(ytcfgDelegated)
		c.dataSyncID = c.pageID
		if c.dataSyncID == "" {
			c.dataSyncID = normalizeDataSyncID(find(ytcfgDataSync))
		}
		if vd := find(ytcfgVisitor); vd != "" {
			c.visitor, c.sessionVisitor = vd, true
		}
	}
	c.scoped = true
	return nil
}

// normalizeDataSyncID turns "a||b" into b, or a when b is empty.
func normalizeDataSyncID(id string) string {
	a, b, ok := strings.Cut(id, "||")
	if !ok {
		return id
	}
	if b != "" {
		return b
	}
	return a
}

// LoggedIn reports whether YouTube took the session as signed in.
func (c *Client) LoggedIn() (bool, error) {
	if !c.SignedIn() {
		return false, nil
	}
	if err := c.scope(); err != nil {
		return false, err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.loggedIn, nil
}
