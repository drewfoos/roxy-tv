// Package trakt reads what people wrote about an episode at Trakt (trakt.tv): its
// comments and their replies. Read only, with the server owner's own API key (a Trakt
// "client id"); nothing is asked of Trakt without one, and nobody signs in.
//
// The calls and their answers follow Trakt's published contract (github.com/trakt/trakt-api,
// projects/api): GET /search/{id_type}/{id}, GET /shows/{id}/seasons/{s}/episodes/{e}/comments/{sort},
// GET /comments/{id}/replies; the headers are those its guide calls required.
package trakt

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// DefaultBase is Trakt's API for standard apps.
const DefaultBase = "https://api.trakt.tv"

// maxBody bounds what is read of one answer: a page of comments is a few kilobytes.
const maxBody = 2 << 20

// ErrNotFound: Trakt does not know the show or the episode (or it takes no comments).
var ErrNotFound = errors.New("trakt: not found")

// ErrKey: Trakt refused the key (wrong, deleted after 30 days without use, or blocked).
var ErrKey = errors.New("trakt: the API key was refused")

// RateLimited: Trakt answered 429. RetryAfter is what it asked for (0: it did not say);
// Limit is its X-Ratelimit header (which limit, of how many, until when), for the log.
type RateLimited struct {
	RetryAfter time.Duration
	Limit      string
}

func (e *RateLimited) Error() string {
	return fmt.Sprintf("trakt: too many requests, try again in %s", e.RetryAfter.Round(time.Second))
}

// Client talks to Trakt with one API key. The key goes out in a header of each request
// to Trakt and nowhere else: it is in no address, no error and no log line.
type Client struct {
	key   string
	base  string
	agent string
	hc    *http.Client
	gate  func(context.Context) error
}

// ValidKey reports whether key has the form of a Trakt client id: letters, digits and
// "-", "_", "." only, 8 to 200 of them. Anything else is not sent anywhere.
func ValidKey(key string) bool {
	if len(key) < 8 || len(key) > 200 {
		return false
	}
	for _, r := range key {
		ok := r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' || r == '_' || r == '.'
		if !ok {
			return false
		}
	}
	return true
}

// New makes a client for key (a Trakt client id). agent names this program to Trakt
// ("Roxy/1.2"), as its guide asks.
func New(key, agent string) *Client {
	return &Client{key: strings.TrimSpace(key), base: DefaultBase, agent: agent, hc: &http.Client{
		Timeout: 15 * time.Second,
		// Trakt's API answers where it is asked: a redirect is not followed elsewhere with the key.
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
}

// At returns the client aimed at another base address (tests).
func (c *Client) At(base string) *Client {
	c2 := *c
	c2.base = strings.TrimRight(base, "/")
	return &c2
}

// Gated returns the client with a gate before every request: when gate returns an error,
// nothing is sent and that error is the call's. It is how a caller keeps count of what
// goes out to Trakt, and stops when that is enough.
func (c *Client) Gated(gate func(context.Context) error) *Client {
	c2 := *c
	c2.gate = gate
	return &c2
}

// Enabled: there is a key to ask with.
func (c *Client) Enabled() bool { return c != nil && c.key != "" }

// User is who wrote a comment.
type User struct {
	Username string `json:"username"`
	Private  bool   `json:"private"`
	Deleted  bool   `json:"deleted"`
	Name     string `json:"name"`
	VIP      bool   `json:"vip"`
}

// Comment is one comment or reply, as Trakt gives it. Comment is markdown and may hold
// [spoiler]...[/spoiler] parts beside the Spoiler mark of the whole.
type Comment struct {
	ID         int64     `json:"id"`
	ParentID   int64     `json:"parent_id"`
	CreatedAt  time.Time `json:"created_at"`
	UpdatedAt  time.Time `json:"updated_at"`
	Comment    string    `json:"comment"`
	Spoiler    bool      `json:"spoiler"`
	Review     bool      `json:"review"`
	Replies    int       `json:"replies"`
	Likes      int       `json:"likes"`
	Language   string    `json:"language"`
	UserRating *int      `json:"user_rating"`
	User       User      `json:"user"`
}

// Page is where a list stands, from Trakt's X-Pagination headers (zero where it sent none).
type Page struct {
	Page  int
	Limit int
	Pages int
	Items int
}

// Show is how Trakt knows a show.
type Show struct {
	ID   int64
	Slug string
}

// Sorts are the orders Trakt lists comments in.
var Sorts = []string{"newest", "oldest", "likes", "replies", "highest", "lowest", "plays"}

// ValidSort reports whether s is one of Sorts.
func ValidSort(s string) bool {
	for _, v := range Sorts {
		if v == s {
			return true
		}
	}
	return false
}

// FindShow asks Trakt which show this is, by the ids other providers know it by: TMDB's
// first (Trakt's shows are TMDB's), then TheTVDB's, then IMDb's. ErrNotFound when none
// of them is a show Trakt has.
func (c *Client) FindShow(ctx context.Context, ids map[string]string) (Show, error) {
	for _, kind := range []string{"tmdb", "tvdb", "imdb"} {
		id := strings.TrimSpace(ids[kind])
		if id == "" {
			continue
		}
		var found []struct {
			Type string `json:"type"`
			Show *struct {
				IDs struct {
					Trakt int64  `json:"trakt"`
					Slug  string `json:"slug"`
				} `json:"ids"`
			} `json:"show"`
		}
		_, err := c.get(ctx, "/search/"+kind+"/"+url.PathEscape(id), url.Values{"type": {"show"}}, &found)
		if errors.Is(err, ErrNotFound) {
			continue
		}
		if err != nil {
			return Show{}, err
		}
		for _, f := range found {
			if f.Type == "show" && f.Show != nil && f.Show.IDs.Trakt > 0 {
				return Show{ID: f.Show.IDs.Trakt, Slug: f.Show.IDs.Slug}, nil
			}
		}
	}
	return Show{}, ErrNotFound
}

// EpisodeComments is one page of an episode's top-level comments, in the given order.
func (c *Client) EpisodeComments(ctx context.Context, show int64, season, episode int, sort string, page, limit int) ([]Comment, Page, error) {
	if !ValidSort(sort) {
		return nil, Page{}, fmt.Errorf("trakt: no such order %q", sort)
	}
	var out []Comment
	p, err := c.get(ctx, fmt.Sprintf("/shows/%d/seasons/%d/episodes/%d/comments/%s", show, season, episode, sort), paging(page, limit), &out)
	return out, p, err
}

// Replies is one page of the replies to a comment, oldest first as Trakt gives them.
func (c *Client) Replies(ctx context.Context, comment int64, page, limit int) ([]Comment, Page, error) {
	var out []Comment
	p, err := c.get(ctx, fmt.Sprintf("/comments/%d/replies", comment), paging(page, limit), &out)
	return out, p, err
}

func paging(page, limit int) url.Values {
	if page < 1 {
		page = 1
	}
	if limit < 1 {
		limit = 10
	}
	return url.Values{"page": {strconv.Itoa(page)}, "limit": {strconv.Itoa(limit)}}
}

func (c *Client) get(ctx context.Context, path string, q url.Values, out any) (Page, error) {
	if !c.Enabled() || !ValidKey(c.key) {
		return Page{}, ErrKey
	}
	if c.gate != nil {
		if err := c.gate(ctx); err != nil {
			return Page{}, err
		}
	}
	u := c.base + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return Page{}, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", c.agent)
	req.Header.Set("trakt-api-key", c.key)
	req.Header.Set("trakt-api-version", "2")
	resp, err := c.hc.Do(req)
	if err != nil {
		return Page{}, fmt.Errorf("trakt: no answer: %w", err)
	}
	defer resp.Body.Close()
	switch {
	case resp.StatusCode == http.StatusNotFound:
		return Page{}, ErrNotFound
	case resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden:
		return Page{}, ErrKey
	case resp.StatusCode == http.StatusTooManyRequests:
		after, _ := strconv.Atoi(resp.Header.Get("Retry-After"))
		limit := resp.Header.Get("X-Ratelimit")
		if len(limit) > 300 {
			limit = limit[:300]
		}
		return Page{}, &RateLimited{RetryAfter: time.Duration(after) * time.Second, Limit: limit}
	case resp.StatusCode != http.StatusOK:
		return Page{}, fmt.Errorf("trakt: answered %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxBody+1))
	if err != nil {
		return Page{}, fmt.Errorf("trakt: reading the answer: %w", err)
	}
	if len(body) > maxBody {
		return Page{}, errors.New("trakt: the answer is too large")
	}
	if err := json.Unmarshal(body, out); err != nil {
		return Page{}, fmt.Errorf("trakt: an answer that is not what was asked for: %w", err)
	}
	n := func(h string) int { v, _ := strconv.Atoi(resp.Header.Get(h)); return v }
	return Page{Page: n("X-Pagination-Page"), Limit: n("X-Pagination-Limit"), Pages: n("X-Pagination-Page-Count"), Items: n("X-Pagination-Item-Count")}, nil
}

// Part is a stretch of a comment's text: Spoiler when it stood in [spoiler] tags.
type Part struct {
	Text    string `json:"text"`
	Spoiler bool   `json:"spoiler,omitempty"`
}

// Parts cuts a comment's text at its [spoiler]...[/spoiler] tags, so a client can keep
// those stretches covered without knowing the tags. A tag that is never closed covers
// the rest; the tags themselves are not text. Empty stretches are left out.
func Parts(text string) []Part {
	const open, shut = "[spoiler]", "[/spoiler]"
	var parts []Part
	add := func(s string, spoiler bool) {
		if s != "" {
			parts = append(parts, Part{Text: s, Spoiler: spoiler})
		}
	}
	lower := strings.ToLower(text)
	for {
		i := strings.Index(lower, open)
		if i < 0 {
			add(text, false)
			return parts
		}
		add(text[:i], false)
		text, lower = text[i+len(open):], lower[i+len(open):]
		j := strings.Index(lower, shut)
		if j < 0 {
			add(text, true)
			return parts
		}
		add(text[:j], true)
		text, lower = text[j+len(shut):], lower[j+len(shut):]
	}
}
