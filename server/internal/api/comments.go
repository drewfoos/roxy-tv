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

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/fault"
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
	commentsKept = 30 * time.Minute
	// commentsMissingKept: the same for "Trakt has no such episode", which does not change by the hour.
	commentsMissingKept = 6 * time.Hour
	// commentsFailedKept is how long a failed ask is not repeated.
	commentsFailedKept = time.Minute
	// showKept / showMissingKept: how long a show's Trakt id, or the fact that Trakt does
	// not have the show, is kept before it is looked up again.
	showKept        = 30 * 24 * time.Hour
	showMissingKept = 24 * time.Hour
	// commentsCacheMax bounds the pages kept in memory.
	commentsCacheMax = 400

	// traktWindow, traktBudget, traktBudgetUser: at most so many requests go out to Trakt in
	// one window, in all and for one account, whatever the clients ask for. Trakt allows a
	// key 500 in five minutes from one address (its guide, "Rate Limits"); the server stays
	// far under that, so that no client of its, broken or unkind, can get the owner's key
	// limited or looked at.
	traktWindow     = 5 * time.Minute
	traktBudget     = 200
	traktBudgetUser = 80

	// How long Trakt is left alone after it did not answer, and after it refused the key
	// (until the owner enters one again): its guide asks that a refused request is not
	// simply sent again.
	traktDownHold = 30 * time.Second
	traktKeyHold  = 10 * time.Minute

	// traktAskTime bounds one ask. An ask does not end with the request that began it: the
	// answer is kept for the next reader, and somebody leaving a page is not Trakt failing.
	traktAskTime = 20 * time.Second
)

// errTraktBudget: the window's budget of requests to Trakt is used up; nothing was sent.
var errTraktBudget = errors.New("comments: enough was asked of Trakt for now")

// heldError: Trakt is being left alone (see commentBoard.hold); nothing was sent.
type heldError struct{ why string }

func (e *heldError) Error() string { return "comments: Trakt is left alone for now (" + e.why + ")" }

// commentSorts are the orders a client may ask for (Trakt has more; these are the ones
// that mean something to a reader). The first is the default.
var commentSorts = []string{"likes", "newest", "oldest", "replies"}

// commentBoard keeps what was read from Trakt for a while, so that a page of comments
// opened by several people, or again, is one ask.
type commentBoard struct {
	mu    sync.Mutex
	base  string // "" = Trakt itself; tests aim it at a stand-in
	pages map[string]commentPage
	// holdUntil, holdWhy: nothing is asked of Trakt until then, and why: "busy" (it asked
	// for a pause), "down" (it did not answer), "key" (it refused the key). What is kept
	// is still served meanwhile.
	holdUntil time.Time
	holdWhy   string
	// sent: the requests of the last window, oldest first, and whose they were.
	sent []sentAsk
	// budget, budgetUser: the window's limits (0: traktBudget, traktBudgetUser).
	budget, budgetUser int
	// flying: asks under way, by what they ask for: whoever wants the same waits for that one.
	flying map[string]chan struct{}
}

type sentAsk struct {
	at   time.Time
	user string
}

// spend counts one request to Trakt for user, or refuses it when the window has had its
// budget, the account's or everybody's.
func (b *commentBoard) spend(user string, now time.Time) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	all, one := b.budget, b.budgetUser
	if all <= 0 {
		all = traktBudget
	}
	if one <= 0 {
		one = traktBudgetUser
	}
	old := 0
	for old < len(b.sent) && now.Sub(b.sent[old].at) >= traktWindow {
		old++
	}
	b.sent = b.sent[old:]
	mine := 0
	for _, a := range b.sent {
		if a.user == user {
			mine++
		}
	}
	if len(b.sent) >= all || mine >= one {
		return false
	}
	b.sent = append(b.sent, sentAsk{at: now, user: user})
	return true
}

// hold leaves Trakt alone until then (the longer of this and a hold already standing).
func (b *commentBoard) hold(why string, until time.Time) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if until.After(b.holdUntil) {
		b.holdUntil, b.holdWhy = until, why
	}
}

// held is why Trakt is being left alone just now, or "".
func (b *commentBoard) held(now time.Time) string {
	b.mu.Lock()
	defer b.mu.Unlock()
	if now.Before(b.holdUntil) {
		return b.holdWhy
	}
	return ""
}

// forget drops what was read and any hold: the key changed, and what a key before it was
// told is not this one's. What was sent in the window still counts.
func (b *commentBoard) forget() {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.pages, b.holdUntil, b.holdWhy = nil, time.Time{}, ""
}

// alone runs ask unless an ask for the same thing is under way; then it waits for that
// one instead. Either way the answer is where asks leave it (the pages) afterwards.
func (b *commentBoard) alone(key string, ask func()) {
	b.mu.Lock()
	if under, ok := b.flying[key]; ok {
		b.mu.Unlock()
		<-under
		return
	}
	done := make(chan struct{})
	if b.flying == nil {
		b.flying = map[string]chan struct{}{}
	}
	b.flying[key] = done
	b.mu.Unlock()
	defer func() {
		b.mu.Lock()
		delete(b.flying, key)
		b.mu.Unlock()
		close(done)
	}()
	ask()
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
	switch {
	case p.problem != "":
		kept = commentsFailedKept
	case p.page.Pages < 0: // Trakt has no such episode
		kept = commentsMissingKept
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

// commentsOn: the server has a Trakt key, so episodes have comments.
func (s *Server) commentsOn(ctx context.Context) bool {
	var cfg TraktSettings
	ok, err := s.store.GetSetting(ctx, "trakt", &cfg)
	return err == nil && ok && strings.TrimSpace(cfg.ClientID) != ""
}

// traktClient is the client for the key in settings, or nil without one. Every request
// it sends is counted against the window's budget for the account asking (see spend),
// and is not sent when that is used up.
func (s *Server) traktClient(ctx context.Context) *trakt.Client {
	var cfg TraktSettings
	if ok, err := s.store.GetSetting(ctx, "trakt", &cfg); err != nil || !ok || strings.TrimSpace(cfg.ClientID) == "" {
		return nil
	}
	return s.traktWith(ctx, cfg.ClientID)
}

func (s *Server) traktWith(ctx context.Context, key string) *trakt.Client {
	b := s.commentBoardOf()
	c := trakt.New(key, "Roxy")
	if b.base != "" {
		c = c.At(b.base)
	}
	user := ""
	if p := auth.PrincipalFrom(ctx); p != nil {
		user = p.UserID
	}
	return c.Gated(func(context.Context) error {
		if !b.spend(user, time.Now()) {
			return errTraktBudget
		}
		return nil
	})
}

// askContext is the context of an ask to Trakt begun for ctx's request: it goes on when
// that request is given up, for at most traktAskTime.
func askContext(ctx context.Context) (context.Context, context.CancelFunc) {
	return context.WithTimeout(context.WithoutCancel(ctx), traktAskTime)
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
	// A client id is letters, digits and a few signs: anything else is not one, is not
	// kept and is sent nowhere.
	if body.ClientID != "" && !trakt.ValidKey(body.ClientID) {
		fault.Write(w, 400, map[string]any{"error": "That is not a Trakt Client ID: it is the long line of letters and digits on your app's page at Trakt.", "code": "trakt_key"})
		return
	}
	if body.ClientID != "" && body.ClientID != cur.ClientID {
		ask, cancel := askContext(r.Context())
		defer cancel()
		// Any show will do: the question is whether Trakt takes the key.
		if _, err := s.traktWith(r.Context(), body.ClientID).FindShow(ask, map[string]string{"tmdb": "1396"}); errors.Is(err, trakt.ErrKey) {
			fault.Write(w, 400, map[string]any{"error": "Trakt refused this key. It is the Client ID of an app under your Trakt settings.", "code": "trakt_key"})
			return
		} else if err != nil && !errors.Is(err, trakt.ErrNotFound) {
			slog.Warn("comments: the Trakt key could not be tried", "err", err)
		}
	}
	if err := s.store.SetSetting(r.Context(), "trakt", body); err != nil {
		serverError(w, r, err)
		return
	}
	// What the key before was told (its pages, a refusal) is not this one's.
	s.commentBoardOf().forget()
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
	if why := s.commentBoardOf().held(now); why != "" {
		return traktShow{}, &heldError{why}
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

// problemOf says in one word why Trakt gave nothing, for the apps ("" for ErrNotFound,
// which is an answer), and leaves Trakt alone for a while after a refusal of its own.
func (b *commentBoard) problemOf(err error, now time.Time) string {
	var limited *trakt.RateLimited
	var held *heldError
	switch {
	case err == nil, errors.Is(err, trakt.ErrNotFound):
		return ""
	case errors.As(err, &held):
		return held.why
	case errors.Is(err, errTraktBudget):
		return "busy"
	case errors.Is(err, trakt.ErrKey):
		b.hold("key", now.Add(traktKeyHold))
		return "key"
	case errors.As(err, &limited):
		wait := limited.RetryAfter
		if wait <= 0 || wait > 10*time.Minute {
			wait = time.Minute
		}
		b.hold("busy", now.Add(wait))
		slog.Warn("comments: Trakt asked for a pause", "for", wait, "limit", limited.Limit)
		return "busy"
	default:
		b.hold("down", now.Add(traktDownHold))
		return "down"
	}
}

// read is the page kept under key, or else what ask brings (kept from then on). One ask
// for a page is under way at a time, and none while Trakt is being left alone: then the
// answer is the reason, and is not kept.
func (b *commentBoard) read(key string, now time.Time, ask func() commentPage) commentPage {
	if got, ok := b.get(key, now); ok {
		return got
	}
	if why := b.held(now); why != "" {
		return commentPage{at: now, problem: why}
	}
	b.alone(key, func() {
		if _, ok := b.get(key, now); ok {
			return // it arrived between the look and the ask
		}
		fresh := ask()
		// What was not sent (the budget was used up: no hold stands) is not an answer of
		// Trakt's, and is not kept: with room again, the page is asked for.
		if fresh.problem == "busy" && b.held(now) == "" {
			return
		}
		b.put(key, fresh)
	})
	if got, ok := b.get(key, now); ok {
		return got
	}
	return commentPage{at: now, problem: "busy"}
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
	ask, cancel := askContext(ctx)
	defer cancel()
	show, err := s.showAtTrakt(ask, c, series.ProviderIDs, now)
	if err != nil {
		out.Problem = b.problemOf(err, now)
		var held *heldError
		if !errors.As(err, &held) && !errors.Is(err, errTraktBudget) {
			slog.Warn("comments: Trakt was asked for a show", "series", series.Title, "err", err)
		}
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
	season, episode := *it.SeasonAired, *it.IndexAired
	got := b.read(key, now, func() commentPage {
		comments, pg, err := c.EpisodeComments(ask, show.ID, season, episode, sort, page, commentsPerPage)
		fresh := commentPage{at: now, comments: comments, page: pg, problem: b.problemOf(err, now)}
		if err != nil && !errors.Is(err, trakt.ErrNotFound) && !errors.Is(err, errTraktBudget) {
			slog.Warn("comments: Trakt was asked for an episode's comments", "series", series.Title, "err", err)
		}
		// "Known" is kept with the page: an episode Trakt does not have has no page headers.
		if errors.Is(err, trakt.ErrNotFound) {
			fresh.page = trakt.Page{Pages: -1}
		}
		return fresh
	})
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
	ask, cancel := askContext(ctx)
	defer cancel()
	got := b.read(fmt.Sprintf("r/%d/%d", id, page), now, func() commentPage {
		comments, pg, err := c.Replies(ask, id, page, 50)
		if err != nil && !errors.Is(err, trakt.ErrNotFound) && !errors.Is(err, errTraktBudget) {
			slog.Warn("comments: Trakt was asked for replies", "err", err)
		}
		return commentPage{at: now, comments: comments, page: pg, problem: b.problemOf(err, now)}
	})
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
