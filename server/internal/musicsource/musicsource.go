// Package musicsource talks to "a music source": a service the server's owner runs on
// their own network that suggests songs the library does not have and can fetch one of
// them into a music folder. Roxy knows nothing of where a source gets either from: it
// speaks the small protocol written down in docs/api/music-source.md (version 1) to an
// address and with a key the owner entered, as it speaks to Sonarr and Radarr.
//
// Everything a source answers is text from outside. An answer is read to a size, its
// lists to a length, its strings to a length, and the names a source gives its own
// things (refs, picture keys, fetch ids) are held to a few plain characters before they
// are kept or handed back to it: nothing a source says is ever a path, an address or a
// piece of a page.
package musicsource

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Protocol is the version of the protocol this client speaks.
const Protocol = 1

// What an answer may be.
const (
	// MaxAnswer bounds what is read of one JSON answer: an artist's page is tens of kilobytes.
	MaxAnswer = 2 << 20
	// MaxPicture bounds what is read of one picture.
	MaxPicture = 8 << 20
	// MaxList is how many items of a list are read.
	MaxList = 200
	// MaxText is how many bytes of a string are kept.
	MaxText = 300
	// MaxRef is how long a ref, a picture key or a fetch id may be.
	MaxRef = 200
	// MaxResolve is how many songs one resolve call names.
	MaxResolve = 25
	// PictureWidth is the width a picture is asked for at (the smaller copies are Roxy's own).
	PictureWidth = 640
)

// How long a call may take once it has gone out. (Variables for the tests.)
var (
	// CallTime bounds one call.
	CallTime = 15 * time.Second
	// ResolveTime bounds a resolve: up to MaxResolve songs, each of which a source may
	// have to look up at its own pace. Nobody waits for one (it is asked while rows are
	// made), and cut off at CallTime a source that needed a little longer to say "later"
	// was taken for one that is away.
	ResolveTime = 30 * time.Second
	// PictureTime bounds one picture.
	PictureTime = 20 * time.Second
)

// Config is what the owner saves for a source: its address and its key.
type Config struct {
	URL    string `json:"url"`    // http://192.168.1.10:8686, with any base path
	APIKey string `json:"apiKey"` // sent as X-Api-Key, to this address only
}

// Configured: there is an address and a key.
func (c Config) Configured() bool {
	return strings.TrimSpace(c.URL) != "" && strings.TrimSpace(c.APIKey) != ""
}

// ErrKey: the source refused the key.
var ErrKey = errors.New("music source: the key was refused")

// ErrNotFound: the source does not know what was asked for.
var ErrNotFound = errors.New("music source: not found")

// ErrUnsupported: the source cannot do that (its "about" does not name it, or it said so).
var ErrUnsupported = errors.New("music source: it cannot do that")

// Later: the source is holding back (it was refused where it gets things from, or it is
// pacing itself) and asks not to be asked again for a while.
type Later struct{ RetryAfter time.Duration }

func (e *Later) Error() string {
	return fmt.Sprintf("music source: holding back, try again in %s", e.RetryAfter.Round(time.Second))
}

// Failed is any other refusal: the status, and the source's own words for a person (cut
// and cleaned; never its raw answer).
type Failed struct {
	Status  int
	Message string
}

func (e *Failed) Error() string {
	if e.Message == "" {
		return fmt.Sprintf("music source: HTTP %d", e.Status)
	}
	return fmt.Sprintf("music source: HTTP %d: %s", e.Status, e.Message)
}

// Client talks to one source. The key goes out in a header of each request to the
// source's address and nowhere else: it is in no address, no error and no log line.
type Client struct {
	base string
	key  string
	hc   *http.Client
	lane *lane
}

// New makes a client for cfg, or nil when it names no address or no key, or an address
// that is not http or https.
func New(cfg Config) *Client {
	base := strings.TrimRight(strings.TrimSpace(cfg.URL), "/")
	key := strings.TrimSpace(cfg.APIKey)
	if base == "" || key == "" || !ValidURL(base) {
		return nil
	}
	return &Client{base: base, key: key, lane: &lane{gap: BackgroundGap}, hc: &http.Client{
		// A redirect is never followed: Go strips Authorization on a redirect to another
		// host but not X-Api-Key, so following one would hand the key to wherever it led.
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
}

// ValidURL: an http or https address with a host, and nothing in it that carries a
// secret or a question of its own.
func ValidURL(address string) bool {
	u, err := url.Parse(strings.TrimSpace(address))
	if err != nil {
		return false
	}
	return (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" && u.User == nil && u.RawQuery == "" && u.Fragment == ""
}

// ---- lanes ----

// BackgroundGap is the least time between the starts of two calls nobody waits for. (A
// variable for the tests.)
var BackgroundGap = time.Second

type backgroundKey struct{}

// Background marks work nobody is waiting for (rows made again behind the ones being
// answered): its calls go one at a time, BackgroundGap apart, and give way to the calls
// a page waits for (a search, an artist's page), which never queue behind them.
func Background(ctx context.Context) context.Context {
	return context.WithValue(ctx, backgroundKey{}, true)
}

// InBackground reports whether ctx was marked by Background.
func InBackground(ctx context.Context) bool {
	on, _ := ctx.Value(backgroundKey{}).(bool)
	return on
}

// lane paces the calls nobody waits for.
type lane struct {
	gap   time.Duration
	front atomic.Int64 // calls somebody waits for that are under way
	mu    sync.Mutex   // held by the one background call that may go
	last  time.Time    // when the last background call began
}

// enter is called before a call goes out, and its answer after it came back.
func (l *lane) enter(ctx context.Context) (leave func(), err error) {
	if !InBackground(ctx) {
		l.front.Add(1)
		return func() { l.front.Add(-1) }, nil
	}
	l.mu.Lock()
	for {
		wait := time.Until(l.last.Add(l.gap))
		if wait <= 0 && l.front.Load() == 0 {
			break
		}
		if wait < 20*time.Millisecond {
			wait = 20 * time.Millisecond // a page's call is under way: looked at again shortly
		}
		t := time.NewTimer(wait)
		select {
		case <-ctx.Done():
			t.Stop()
			l.mu.Unlock()
			return nil, ctx.Err()
		case <-t.C:
		}
	}
	l.last = time.Now()
	return l.mu.Unlock, nil
}

// ---- the calls ----

// About asks the source what it is and what it can do.
func (c *Client) About(ctx context.Context) (*About, error) {
	var out About
	if err := c.call(ctx, http.MethodGet, "/v1/about", nil, nil, &out); err != nil {
		return nil, err
	}
	out.clean()
	return &out, nil
}

// Similar asks for songs like the seeds (a song's radio), at most limit of them.
func (c *Client) Similar(ctx context.Context, seeds []Seed, limit int) ([]Song, error) {
	var out struct {
		Songs []Song `json:"songs"`
	}
	if err := c.call(ctx, http.MethodPost, "/v1/similar", nil, map[string]any{"seeds": cleanSeeds(seeds), "limit": limit}, &out); err != nil {
		return nil, err
	}
	return cleanSongs(out.Songs), nil
}

// Resolve asks what the source knows of songs named by title and artist: the answer has
// one entry a song asked, in their order, nil where the source does not know it. At most
// MaxResolve songs a call.
func (c *Client) Resolve(ctx context.Context, songs []Seed) ([]*Song, error) {
	if len(songs) > MaxResolve {
		songs = songs[:MaxResolve]
	}
	var out struct {
		Songs []*Song `json:"songs"`
	}
	data, err := c.send(ctx, http.MethodPost, "/v1/resolve", nil, map[string]any{"songs": cleanSeeds(songs)}, MaxAnswer, ResolveTime)
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(data, &out); err != nil {
		return nil, notTheProtocol()
	}
	res := make([]*Song, len(songs))
	for i := range res {
		if i < len(out.Songs) && out.Songs[i] != nil && out.Songs[i].clean() {
			res[i] = out.Songs[i]
		}
	}
	return res, nil
}

// Search asks for songs, albums and artists by words.
func (c *Client) Search(ctx context.Context, query string, limit int) (*Found, error) {
	var out Found
	q := url.Values{"q": {query}}
	if limit > 0 {
		q.Set("limit", strconv.Itoa(limit))
	}
	if err := c.call(ctx, http.MethodGet, "/v1/search", q, nil, &out); err != nil {
		return nil, err
	}
	out.clean()
	return &out, nil
}

// Artist asks for an artist's page.
func (c *Client) Artist(ctx context.Context, ref string) (*ArtistPage, error) {
	if !ValidRef(ref) {
		return nil, ErrNotFound
	}
	var out ArtistPage
	if err := c.call(ctx, http.MethodGet, "/v1/artists/"+url.PathEscape(ref), nil, nil, &out); err != nil {
		return nil, err
	}
	if !out.clean() {
		return nil, ErrNotFound
	}
	return &out, nil
}

// Album asks for an album's songs.
func (c *Client) Album(ctx context.Context, ref string) (*AlbumPage, error) {
	if !ValidRef(ref) {
		return nil, ErrNotFound
	}
	var out AlbumPage
	if err := c.call(ctx, http.MethodGet, "/v1/albums/"+url.PathEscape(ref), nil, nil, &out); err != nil {
		return nil, err
	}
	if !out.clean() {
		return nil, ErrNotFound
	}
	return &out, nil
}

// Picture reads a picture's bytes. They are whatever the source sent: the caller decodes
// and bounds them before it keeps them.
func (c *Client) Picture(ctx context.Context, key string) ([]byte, error) {
	if !ValidRef(key) {
		return nil, ErrNotFound
	}
	data, err := c.send(ctx, http.MethodGet, "/v1/art/"+url.PathEscape(key), url.Values{"w": {strconv.Itoa(PictureWidth)}}, nil, MaxPicture, PictureTime)
	if err != nil {
		return nil, err
	}
	if len(data) == 0 {
		return nil, ErrNotFound
	}
	return data, nil
}

// Fetch asks the source to get one song; by names who asked. The answer is the source's
// id of the fetch.
func (c *Client) Fetch(ctx context.Context, ref, by string) (string, error) {
	if !ValidRef(ref) {
		return "", ErrNotFound
	}
	var out struct {
		ID string `json:"id"`
	}
	if err := c.call(ctx, http.MethodPost, "/v1/fetches", nil, map[string]any{"ref": ref, "by": Text(by)}, &out); err != nil {
		return "", err
	}
	if !ValidRef(out.ID) {
		return "", &Failed{Status: http.StatusBadGateway, Message: "the source gave the fetch no usable id"}
	}
	return out.ID, nil
}

// Fetches asks how the fetches of these ids stand. One the source does not know is left
// out of the answer.
func (c *Client) Fetches(ctx context.Context, ids []string) ([]Fetch, error) {
	var asked []string
	for _, id := range ids {
		if ValidRef(id) {
			asked = append(asked, id)
		}
	}
	if len(asked) == 0 {
		return nil, nil
	}
	if len(asked) > MaxList {
		asked = asked[:MaxList]
	}
	var out struct {
		Fetches []Fetch `json:"fetches"`
	}
	if err := c.call(ctx, http.MethodGet, "/v1/fetches", url.Values{"ids": {strings.Join(asked, ",")}}, nil, &out); err != nil {
		return nil, err
	}
	return cleanFetches(out.Fetches), nil
}

// GiveUp tells the source that a fetch is not wanted any more.
func (c *Client) GiveUp(ctx context.Context, id string) error {
	if !ValidRef(id) {
		return ErrNotFound
	}
	return c.call(ctx, http.MethodDelete, "/v1/fetches/"+url.PathEscape(id), nil, nil, nil)
}

// call sends a request and reads its JSON answer into out (nil: the answer is not read).
func (c *Client) call(ctx context.Context, method, path string, q url.Values, body, out any) error {
	data, err := c.send(ctx, method, path, q, body, MaxAnswer, CallTime)
	if err != nil || out == nil {
		return err
	}
	if err := json.Unmarshal(data, out); err != nil {
		return notTheProtocol()
	}
	return nil
}

// notTheProtocol: the answer came, and is not what the protocol says such an answer is.
func notTheProtocol() error {
	return &Failed{Status: http.StatusBadGateway, Message: "its answer was not what the protocol says"}
}

// send is one request to the source: its answer's bytes (at most max of them), or what
// the refusal was. limit is how long the call may take once it goes out (its wait for
// its turn in the background lane is not counted: a row's tenth call would have used its
// time up before it was sent).
func (c *Client) send(ctx context.Context, method, path string, q url.Values, body any, max int64, limit time.Duration) ([]byte, error) {
	leave, err := c.lane.enter(ctx)
	if err != nil {
		return nil, err
	}
	defer leave()
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	address := c.base + path
	if len(q) > 0 {
		address += "?" + q.Encode()
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, address, rd)
	if err != nil {
		return nil, errors.New("music source: its address cannot be asked")
	}
	req.Header.Set("X-Api-Key", c.key)
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "Roxy")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := c.hc.Do(req)
	if err != nil {
		// The error of the HTTP client names the address asked (and with it nothing
		// secret: the key is a header); what went wrong is kept, the address is not.
		var uerr *url.Error
		if errors.As(err, &uerr) {
			err = uerr.Err
		}
		return nil, fmt.Errorf("music source: no answer: %w", err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, max+1))
	if err != nil {
		return nil, fmt.Errorf("music source: its answer broke off: %w", err)
	}
	if int64(len(data)) > max {
		return nil, &Failed{Status: http.StatusBadGateway, Message: "its answer was larger than an answer may be"}
	}
	if res.StatusCode >= 200 && res.StatusCode < 300 {
		return data, nil
	}
	var said struct {
		Error      string  `json:"error"`
		Code       string  `json:"code"`
		RetryAfter float64 `json:"retryAfter"`
	}
	_ = json.Unmarshal(data, &said) // not JSON: a status with no words
	switch {
	case res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusForbidden:
		return nil, ErrKey
	case said.Code == "later" || res.StatusCode == http.StatusTooManyRequests:
		wait := time.Duration(said.RetryAfter * float64(time.Second))
		if secs, err := strconv.Atoi(res.Header.Get("Retry-After")); err == nil && wait <= 0 {
			wait = time.Duration(secs) * time.Second
		}
		if wait <= 0 || wait > 24*time.Hour {
			wait = time.Minute
		}
		return nil, &Later{RetryAfter: wait}
	case res.StatusCode == http.StatusNotFound:
		return nil, ErrNotFound
	case res.StatusCode == http.StatusNotImplemented || said.Code == "unsupported":
		return nil, ErrUnsupported
	case res.StatusCode >= 300 && res.StatusCode < 400:
		return nil, &Failed{Status: res.StatusCode, Message: "it answered with a redirect, which is not followed"}
	}
	return nil, &Failed{Status: res.StatusCode, Message: Text(said.Error)}
}
