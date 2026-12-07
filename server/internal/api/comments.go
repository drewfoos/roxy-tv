package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/trakt"
)

// Comments on an episode, read from Trakt (docs/api/comments.md). Off until the server's
// owner enters a Trakt API key of their own: with one, opening an episode's comments
// tells Trakt which episode it is. Read only; nobody signs in to Trakt here.

// TraktSettings is the Trakt configuration (settings key "trakt").
type TraktSettings struct {
	ClientID string `json:"clientId"`
}

const (
	// commentsPerPage is how many comments one page holds.
	commentsPerPage = 20
	// commentsKept is how long a page read from Trakt is served again before it is asked for anew.
	commentsKept = 10 * time.Minute
	// commentsFailedKept is how long a failed ask is not repeated.
	commentsFailedKept = time.Minute
	// showKept / showMissingKept: how long a show's Trakt id, or the fact that Trakt does
	// not have the show, is kept before it is looked up again.
	showKept        = 30 * 24 * time.Hour
	showMissingKept = 24 * time.Hour
	// commentsCacheMax bounds the pages kept in memory.
	commentsCacheMax = 400
)

// commentSorts are the orders a client may ask for (Trakt has more; these are the ones
// that mean something to a reader). The first is the default.
var commentSorts = []string{"likes", "newest", "oldest", "replies"}

// commentBoard keeps what was read from Trakt for a while, so that a page of comments
// opened by several people, or again, is one ask.
type commentBoard struct {
	mu    sync.Mutex
	base  string // "" = Trakt itself; tests aim it at a stand-in
	pages map[string]commentPage
	// quiet: Trakt answered 429; nothing is asked of it until then.
	quiet time.Time
}

type commentPage struct {
	at       time.Time
	comments []trakt.Comment
	page     trakt.Page
	problem  string
}

func (b *commentBoard) get(key string, now time.Time) (commentPage, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	p, ok := b.pages[key]
	if !ok {
		return commentPage{}, false
	}
	kept := commentsKept
	if p.problem != "" {
		kept = commentsFailedKept
	}
	if now.Sub(p.at) > kept {
		delete(b.pages, key)
		return commentPage{}, false
	}
	return p, true
}

func (b *commentBoard) put(key string, p commentPage) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.pages == nil || len(b.pages) >= commentsCacheMax {
		b.pages = map[string]commentPage{}
	}
	b.pages[key] = p
}

// comments is the server's board, made at first use (a Server built for a test has none).
func (s *Server) commentBoardOf() *commentBoard {
	s.commentsOnce.Do(func() {
		if s.comments == nil {
			s.comments = &commentBoard{}
		}
	})
	return s.comments
}

// traktClient is the client for the key in settings, or nil without one.
func (s *Server) traktClient(ctx context.Context) *trakt.Client {
	var cfg TraktSettings
	if ok, err := s.store.GetSetting(ctx, "trakt", &cfg); err != nil || !ok || strings.TrimSpace(cfg.ClientID) == "" {
		return nil
	}
	c := trakt.New(cfg.ClientID, "Roxy")
	if b := s.commentBoardOf(); b.base != "" {
		c = c.At(b.base)
	}
	return c
}

// GET /v1/settings/trakt -> {clientId (masked), enabled}
func (s *Server) traktSettingsGet(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var cfg TraktSettings
	_, _ = s.store.GetSetting(r.Context(), "trakt", &cfg)
	writeJSON(w, 200, map[string]any{"clientId": maskIf(cfg.ClientID), "enabled": cfg.ClientID != ""})
}

// PUT /v1/settings/trakt {clientId} -> same as GET. An empty key turns comments off. A
// new key is tried once before it is kept: one Trakt refuses is not saved.
func (s *Server) traktSettingsPut(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var body TraktSettings
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body: "+err.Error())
		return
	}
	var cur TraktSettings
	_, _ = s.store.GetSetting(r.Context(), "trakt", &cur)
	if body.ClientID == maskedKey {
		body.ClientID = cur.ClientID
	}
	body.ClientID = strings.TrimSpace(body.ClientID)
	if len(body.ClientID) > 200 {
		writeError(w, 400, "that is not a Trakt client id")
		return
	}
	if body.ClientID != "" && body.ClientID != cur.ClientID {
		c := trakt.New(body.ClientID, "Roxy")
		if b := s.commentBoardOf(); b.base != "" {
			c = c.At(b.base)
		}
		// Any show will do: the question is whether Trakt takes the key.
		if _, err := c.FindShow(r.Context(), map[string]string{"tmdb": "1396"}); errors.Is(err, trakt.ErrKey) {
			writeJSON(w, 400, map[string]any{"error": "Trakt refused this key. It is the Client ID of an app under your Trakt settings.", "code": "trakt_key"})
			return
		} else if err != nil && !errors.Is(err, trakt.ErrNotFound) {
			slog.Warn("comments: the Trakt key could not be tried", "err", err)
		}
	}
	if err := s.store.SetSetting(r.Context(), "trakt", body); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"clientId": maskIf(body.ClientID), "enabled": body.ClientID != ""})
}

// commentJSON is one comment as the apps get it. Parts is its text cut at Trakt's
// [spoiler] tags; Spoiler marks the whole of it. Rating is what its writer gave the
// episode (1 to 10), when they rated it.
type commentJSON struct {
	ID        int64        `json:"id"`
	Parts     []trakt.Part `json:"parts"`
	Spoiler   bool         `json:"spoiler"`
	Review    bool         `json:"review,omitempty"`
	Likes     int          `json:"likes"`
	Replies   int          `json:"replies"`
	CreatedAt time.Time    `json:"createdAt"`
	User      string       `json:"user"`
	Rating    *int         `json:"rating,omitempty"`
}

// commentsJSON is a page of comments. Enabled false: the server has no Trakt key, and
// nothing else is set. Problem, when set, is why there are none to show: "key" (Trakt
// refuses the server's key), "busy" (Trakt asked for a pause), "down" (no answer).
// Known false: Trakt does not have this episode (or the show).
type commentsJSON struct {
	Enabled  bool          `json:"enabled"`
	Source   string        `json:"source,omitempty"`
	URL      string        `json:"url,omitempty"`
	Known    bool          `json:"known"`
	Problem  string        `json:"problem,omitempty"`
	Sort     string        `json:"sort,omitempty"`
	Sorts    []string      `json:"sorts,omitempty"`
	Page     int           `json:"page"`
	Pages    int           `json:"pages"`
	Total    int           `json:"total"`
	Comments []commentJSON `json:"comments"`
}

func commentsOut(in []trakt.Comment) []commentJSON {
	out := make([]commentJSON, 0, len(in))
	for _, c := range in {
		name := strings.TrimSpace(c.User.Name)
		if name == "" {
			name = c.User.Username
		}
		if c.User.Deleted || name == "" {
			name = "A Trakt user"
		}
		parts := trakt.Parts(c.Comment)
		if parts == nil {
			parts = []trakt.Part{}
		}
		out = append(out, commentJSON{ID: c.ID, Parts: parts, Spoiler: c.Spoiler, Review: c.Review, Likes: c.Likes, Replies: c.Replies,
			CreatedAt: c.CreatedAt, User: name, Rating: c.UserRating})
	}
	return out
}

// traktShow is a show's place at Trakt as it is kept in settings ("trakt:show:<kind>:<id>").
type traktShow struct {
	ID   int64     `json:"id"` // 0: Trakt does not have the show
	Slug string    `json:"slug,omitempty"`
	At   time.Time `json:"at"`
}

// showAtTrakt finds a series at Trakt by the ids it carries, remembering the answer (and
// a "not there") so that it is asked once, not for every episode opened.
func (s *Server) showAtTrakt(ctx context.Context, c *trakt.Client, ids map[string]string, now time.Time) (traktShow, error) {
	key := ""
	for _, kind := range []string{"tmdb", "tvdb", "imdb"} {
		if v := strings.TrimSpace(ids[kind]); v != "" {
			key = "trakt:show:" + kind + ":" + v
			break
		}
	}
	if key == "" {
		return traktShow{}, nil
	}
	var kept traktShow
	if ok, err := s.store.GetSetting(ctx, key, &kept); err == nil && ok {
		if age := now.Sub(kept.At); (kept.ID != 0 && age < showKept) || (kept.ID == 0 && age < showMissingKept) {
			return kept, nil
		}
	}
	show, err := c.FindShow(ctx, ids)
	if err != nil && !errors.Is(err, trakt.ErrNotFound) {
		return traktShow{}, err
	}
	kept = traktShow{ID: show.ID, Slug: show.Slug, At: now}
	if err := s.store.SetSetting(ctx, key, kept); err != nil {
		slog.Warn("comments: a show's place at Trakt was not kept", "err", err)
	}
	return kept, nil
}

// problemOf says in one word why Trakt gave nothing, for the apps; "" for ErrNotFound,
// which is an answer.
func (b *commentBoard) problemOf(err error, now time.Time) string {
	var limited *trakt.RateLimited
	switch {
	case err == nil, errors.Is(err, trakt.ErrNotFound):
		return ""
	case errors.Is(err, trakt.ErrKey):
		return "key"
	case errors.As(err, &limited):
		wait := limited.RetryAfter
		if wait <= 0 || wait > 10*time.Minute {
			wait = time.Minute
		}
		b.mu.Lock()
		b.quiet = now.Add(wait)
		b.mu.Unlock()
		return "busy"
	default:
		return "down"
	}
}

func (b *commentBoard) askedToWait(now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return now.Before(b.quiet)
}

// GET /v1/items/{id}/comments?sort=likes|newest|oldest|replies&page=N
func (s *Server) itemComments(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	it, err := s.store.GetItemOrMoved(ctx, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	sort := r.URL.Query().Get("sort")
	if sort == "" {
		sort = commentSorts[0]
	}
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	if page < 1 {
		page = 1
	}
	okSort := false
	for _, v := range commentSorts {
		okSort = okSort || v == sort
	}
	if !okSort || page > 500 {
		writeError(w, 400, "no such order or page")
		return
	}
	c := s.traktClient(ctx)
	if c == nil {
		writeJSON(w, 200, commentsJSON{Enabled: false, Comments: []commentJSON{}})
		return
	}
	out := commentsJSON{Enabled: true, Source: "trakt", Sort: sort, Sorts: commentSorts, Page: page, Comments: []commentJSON{}}
	series := s.seriesOfEpisode(ctx, it)
	if series == nil || it.SeasonAired == nil || it.IndexAired == nil {
		// Not an episode with a number in a show: Trakt has no place to ask about.
		writeJSON(w, 200, out)
		return
	}
	b := s.commentBoardOf()
	now := time.Now()
	if b.askedToWait(now) {
		out.Problem = "busy"
		writeJSON(w, 200, out)
		return
	}
	show, err := s.showAtTrakt(ctx, c, series.ProviderIDs, now)
	if err != nil {
		out.Problem = b.problemOf(err, now)
		slog.Warn("comments: Trakt was asked for a show", "series", series.Title, "err", err)
		writeJSON(w, 200, out)
		return
	}
	if show.ID == 0 {
		writeJSON(w, 200, out)
		return
	}
	if show.Slug != "" {
		out.URL = fmt.Sprintf("https://trakt.tv/shows/%s/seasons/%d/episodes/%d", show.Slug, *it.SeasonAired, *it.IndexAired)
	}
	key := fmt.Sprintf("e/%d/%d/%d/%s/%d", show.ID, *it.SeasonAired, *it.IndexAired, sort, page)
	got, kept := b.get(key, now)
	if !kept {
		comments, pg, err := c.EpisodeComments(ctx, show.ID, *it.SeasonAired, *it.IndexAired, sort, page, commentsPerPage)
		got = commentPage{at: now, comments: comments, page: pg, problem: b.problemOf(err, now)}
		if err != nil && !errors.Is(err, trakt.ErrNotFound) {
			slog.Warn("comments: Trakt was asked for an episode's comments", "series", series.Title, "err", err)
		}
		// "Known" is kept with the page: an episode Trakt does not have has no page headers.
		if errors.Is(err, trakt.ErrNotFound) {
			got.page = trakt.Page{Pages: -1}
		}
		b.put(key, got)
	}
	out.Problem = got.problem
	out.Known = got.problem == "" && got.page.Pages >= 0
	if out.Known {
		out.Pages, out.Total = got.page.Pages, got.page.Items
		if out.Pages == 0 && len(got.comments) > 0 {
			out.Pages = page
		}
		if out.Total < len(got.comments) {
			out.Total = len(got.comments)
		}
		out.Comments = commentsOut(got.comments)
	}
	writeJSON(w, 200, out)
}

// GET /v1/comments/{id}/replies?page=N -> {comments, page, pages, total}
func (s *Server) commentReplies(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id, err := strconv.ParseInt(chi.URLParam(r, "id"), 10, 64)
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	if page < 1 {
		page = 1
	}
	if err != nil || id <= 0 || page > 500 {
		writeError(w, 400, "no such comment or page")
		return
	}
	c := s.traktClient(ctx)
	if c == nil {
		writeJSON(w, 200, commentsJSON{Enabled: false, Comments: []commentJSON{}})
		return
	}
	out := commentsJSON{Enabled: true, Source: "trakt", Known: true, Page: page, Comments: []commentJSON{}}
	b := s.commentBoardOf()
	now := time.Now()
	if b.askedToWait(now) {
		out.Problem = "busy"
		writeJSON(w, 200, out)
		return
	}
	key := fmt.Sprintf("r/%d/%d", id, page)
	got, kept := b.get(key, now)
	if !kept {
		comments, pg, err := c.Replies(ctx, id, page, 50)
		got = commentPage{at: now, comments: comments, page: pg, problem: b.problemOf(err, now)}
		if err != nil && !errors.Is(err, trakt.ErrNotFound) {
			slog.Warn("comments: Trakt was asked for replies", "err", err)
		}
		b.put(key, got)
	}
	out.Problem = got.problem
	out.Pages, out.Total = got.page.Pages, got.page.Items
	if out.Total < len(got.comments) {
		out.Total = len(got.comments)
	}
	out.Comments = commentsOut(got.comments)
	writeJSON(w, 200, out)
}

// seriesOfEpisode is the series an episode belongs to (its season's parent), or nil for
// anything that is not an episode in a show.
func (s *Server) seriesOfEpisode(ctx context.Context, it *model.Item) *model.Item {
	if it.Type != model.TypeEpisode || it.ParentID == nil {
		return nil
	}
	season, err := s.store.GetItem(ctx, *it.ParentID)
	if err != nil || season == nil || season.ParentID == nil {
		return nil
	}
	series, err := s.store.GetItem(ctx, *season.ParentID)
	if err != nil || series == nil || series.Type != model.TypeSeries {
		return nil
	}
	return series
}
