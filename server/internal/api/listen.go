package api

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/listen"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Podcasts and audiobooks: docs/api/listen.md.

// listenMade is told of the service as it is made: tests give it their own internet.
var listenMade = func(*listen.Service) {}

const (
	listenBegunMax = 20
	listenNewMax   = 100
	listenNewFor   = 30 * 24 * time.Hour
	listenPageMax  = 200
	// listenStale: a show that is opened is read again when its feed was last asked this long
	// ago; what is on the page is what was known, and its next reading has the rest.
	listenStale = 15 * time.Minute
)

// listenQueueMax is how long a profile's line may be. Tests make it short.
var listenQueueMax = 500

// GET /v1/listen -> {continue, next, new, shows, books}: the front page, for the profile.
func (s *Server) listenHome(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	begun, err1 := s.store.ListenBegun(ctx, p.ScopeID, listenBegunMax)
	ids, err2 := s.store.ListenQueue(ctx, p.ScopeID)
	next, err3 := s.store.ListenItems(ctx, p.ScopeID, ids)
	fresh, err4 := s.store.ListenNew(ctx, p.ScopeID, time.Now().Add(-listenNewFor), listenNewMax)
	shows, err5 := s.store.ListenShows(ctx, p.ScopeID)
	books, err6 := s.store.ListenBooks(ctx, p.ScopeID)
	if err := errors.Join(err1, err2, err3, err4, err5, err6); err != nil {
		serverError(w, r, err)
		return
	}
	for i := range shows {
		for _, e := range fresh {
			if e.ShowID == shows[i].ID {
				shows[i].New++
			}
		}
	}
	some := func(v []model.ListenItem) []model.ListenItem { return append([]model.ListenItem{}, v...) }
	writeTagged(w, r, map[string]any{"continue": some(begun), "next": some(next), "new": some(fresh), "shows": append([]model.ListenShow{}, shows...), "books": some(books)})
}

// listenRefused answers what a podcast's own server, or what was sent from it, let down.
// Each has a name (docs/api/errors.md, "Podcasts and audiobooks"). The address is never in it.
func listenRefused(w http.ResponseWriter, r *http.Request, err error) {
	var t *listen.Trouble
	switch {
	case r.Context().Err() != nil:
		return // (nobody waits for it)
	case errors.Is(err, listen.ErrNoAddress):
		writeErrorCode(w, http.StatusBadRequest, "listen_address", "That isn't an address. A podcast's looks like https://example.com/feed.xml.")
	case errors.Is(err, listen.ErrNoBook):
		writeErrorCode(w, http.StatusNotFound, "listen_book_gone", "That book isn't there any more.")
	case errors.Is(err, listen.ErrNotSound):
		slog.Info("podcasts: what was sent cannot be played", "err", err)
		writeErrorCode(w, http.StatusUnprocessableEntity, "listen_no_sound", "What its server sends can't be played.")
	case errors.As(err, &t):
		switch t.Kind {
		case "no_feed":
			writeErrorCode(w, http.StatusUnprocessableEntity, "listen_no_podcast", "There's no podcast at that address.")
		case "gone", "missing":
			writeErrorCode(w, http.StatusNotFound, "listen_gone", "Its server doesn't have this any more.")
		case "locked":
			writeErrorCode(w, http.StatusUnprocessableEntity, "listen_locked", "Its server doesn't let Roxy in. If it's a paid podcast, its address may have changed.")
		case "too_large":
			writeErrorCode(w, http.StatusUnprocessableEntity, "listen_too_large", "What's at that address is too large.")
		default:
			writeErrorCode(w, http.StatusBadGateway, "listen_away", "Its server isn't answering. Try again in a moment.")
		}
		slog.Info("podcasts: something was not had", "err", err)
	default:
		serverError(w, r, err)
	}
}

func listenBody(w http.ResponseWriter, r *http.Request, into any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10)).Decode(into); err != nil {
		writeError(w, 400, "invalid request body")
		return false
	}
	return true
}

// GET /v1/listen/find[?q=] -> {shows, books, showsError?, booksError?}: what there is to
// hear; without words, what is heard most.
func (s *Server) listenFind(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	found, err := s.listen.Find(r.Context(), r.URL.Query().Get("q"))
	if err != nil {
		listenRefused(w, r, err)
		return
	}
	writeTagged(w, r, found)
}

// POST /v1/listen/shows {url, follow?} -> {id}: makes sure of the podcast at an address.
func (s *Server) listenAddShow(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		URL    string `json:"url"`
		Follow bool   `json:"follow"`
	}
	if !listenBody(w, r, &b) {
		return
	}
	id, err := s.listen.Add(r.Context(), b.URL)
	if err == nil && b.Follow {
		err = s.store.FollowListenShow(r.Context(), p.ScopeID, id, time.Now())
	}
	if err != nil {
		listenRefused(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]string{"id": id})
}

func (s *Server) listenShowOf(w http.ResponseWriter, r *http.Request, p *model.Principal) *model.ListenShow {
	m, err := s.store.GetListenShow(r.Context(), p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return nil
	}
	if m == nil {
		writeError(w, 404, "podcast not found")
	}
	return m
}

// GET /v1/listen/shows/{id} -> {show, about, choices}
func (s *Server) listenShow(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	m := s.listenShowOf(w, r, p)
	if m == nil {
		return
	}
	choices, err := s.store.ListenChoicesOf(r.Context(), p.ScopeID, m.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"show": m, "about": append([]listen.Block{}, listen.Notes(m.Description, 0)...), "choices": choices})
}

// POST /v1/listen/shows/{id}/refresh -> {show}: reads its feed now, unless that was done
// within the quarter of an hour; the show then says what trouble there was.
func (s *Server) listenRefresh(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	f, err := s.store.ListenFeedOf(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f != nil && (time.Since(f.AskedAt) > listenStale || r.URL.Query().Get("now") == "1") {
		var t *listen.Trouble
		if err := s.listen.Refresh(r.Context(), f.ID); err != nil && !errors.As(err, &t) {
			if r.Context().Err() == nil {
				serverError(w, r, err)
			}
			return
		}
	}
	if m := s.listenShowOf(w, r, p); m != nil {
		writeJSON(w, 200, map[string]any{"show": m})
	}
}

// PUT, DELETE /v1/listen/shows/{id}/follow -> 204
func (s *Server) listenFollow(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	m := s.listenShowOf(w, r, p)
	if m == nil {
		return
	}
	var err error
	if r.Method == http.MethodDelete {
		err = s.store.UnfollowListenShow(r.Context(), p.ScopeID, m.ID)
	} else {
		err = s.store.FollowListenShow(r.Context(), p.ScopeID, m.ID, time.Now())
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// GET /v1/listen/shows/{id}/episodes?offset=&limit=&q=&order=oldest|newest&unfinished=1
// -> {episodes, total}
func (s *Server) listenEpisodes(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query()
	a := store.ListenEpisodesAsked{Words: strings.TrimSpace(q.Get("q")), OldestFirst: q.Get("order") == "oldest", Unfinished: q.Get("unfinished") == "1", Limit: 50}
	if n, err := strconv.Atoi(q.Get("offset")); err == nil && n > 0 {
		a.Offset = n
	}
	if n, err := strconv.Atoi(q.Get("limit")); err == nil && n > 0 {
		a.Limit = min(n, listenPageMax)
	}
	if len(a.Words) > 200 {
		a.Words = ""
	}
	out, total, err := s.store.ListenEpisodes(r.Context(), p.ScopeID, chi.URLParam(r, "id"), a)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"episodes": append([]model.ListenItem{}, out...), "total": total})
}

// POST /v1/listen/books {ref} -> {id}: takes a free book in.
func (s *Server) listenAddBook(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	var b struct {
		Ref string `json:"ref"`
	}
	if !listenBody(w, r, &b) {
		return
	}
	id, err := s.listen.AddBook(r.Context(), b.Ref)
	if err != nil {
		listenRefused(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]string{"id": id})
}

// DELETE /v1/listen/books/{id} -> 204: takes a free book out again. One of a folder's goes
// with its files.
func (s *Server) listenRemoveBook(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	gone, err := s.store.RemoveListenBook(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if !gone {
		writeError(w, 404, "no such book to take out")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// GET /v1/listen/items/{id} -> all there is to an episode or a book (listen.Page).
func (s *Server) listenItem(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	page, err := s.listen.PageOf(r.Context(), p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if page == nil {
		writeError(w, 404, "nothing to hear by that name")
		return
	}
	writeTagged(w, r, page)
}

// PUT /v1/listen/items/{id}/place {positionMs, ofMs?, finished?, agoMs?, state?} -> the place
// as it is known now: another one when something later was noted elsewhere. state is the
// player's: playing, paused or stopped.
func (s *Server) listenPlace(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		PositionMs int64  `json:"positionMs"`
		OfMs       int64  `json:"ofMs"`
		Finished   *bool  `json:"finished"`
		AgoMs      int64  `json:"agoMs"`
		State      string `json:"state"`
	}
	if !listenBody(w, r, &b) {
		return
	}
	id := chi.URLParam(r, "id")
	ago := time.Duration(min(max(b.AgoMs, 0), int64(365*24*time.Hour/time.Millisecond))) * time.Millisecond
	now, err := s.listen.Hear(r.Context(), p.ScopeID, id, listen.Heard{PositionMs: b.PositionMs, OfMs: b.OfMs, Finished: b.Finished, Ago: ago})
	if err != nil {
		serverError(w, r, err)
		return
	}
	if now == nil {
		writeError(w, 404, "nothing to hear by that name")
		return
	}
	switch b.State {
	case "playing", "paused":
		paused := b.State == "paused"
		s.board.Report(p.DeviceID, activity.Report{Music: true, UserID: p.UserID, ScopeID: p.ScopeID, ItemID: id, PositionMs: b.PositionMs, DurationMs: b.OfMs, Paused: &paused})
	case "stopped":
		s.board.Stop(p.DeviceID, id)
	}
	writeJSON(w, 200, now)
}

// DELETE /v1/listen/items/{id}/place -> 204: nothing of it was heard.
func (s *Server) listenForget(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if err := s.store.ForgetListenPlace(r.Context(), p.ScopeID, chi.URLParam(r, "id")); err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// PUT /v1/listen/next {ids}: what is heard next, as it is ordered now. POST {id, first?}: one
// more, at the end or the front. DELETE /v1/listen/next/{id}. Each -> {next: [item]}.
func (s *Server) listenNext(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		IDs   []string `json:"ids"`
		ID    string   `json:"id"`
		First bool     `json:"first"`
	}
	if r.Method == http.MethodDelete {
		b.ID = chi.URLParam(r, "id")
	} else if !listenBody(w, r, &b) {
		return
	}
	given := b.IDs
	if r.Method == http.MethodPost {
		given = []string{b.ID}
	}
	known, err := s.store.ListenItems(r.Context(), p.ScopeID, given[:min(len(given), listenQueueMax)])
	if err != nil {
		serverError(w, r, err)
		return
	}
	if r.Method == http.MethodPost && len(known) == 0 {
		writeError(w, 404, "nothing to hear by that name")
		return
	}
	ids := make([]string, len(known))
	for i, m := range known {
		ids[i] = m.ID
	}
	after, err := s.store.ChangeListenQueue(r.Context(), p.ScopeID, func(was []string) []string {
		switch r.Method {
		case http.MethodPut:
			return ids
		case http.MethodPost:
			was = slices.DeleteFunc(was, func(id string) bool { return id == b.ID })
			if b.First {
				return append(ids, was...)
			}
			if len(was) >= listenQueueMax {
				return was
			}
			return append(was, ids...)
		}
		return slices.DeleteFunc(was, func(id string) bool { return id == b.ID })
	})
	if err != nil {
		serverError(w, r, err)
		return
	}
	next, err := s.store.ListenItems(r.Context(), p.ScopeID, after)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"next": next})
}

// PATCH /v1/listen/choices/{id} {speed?, skipStartMs?, skipEndMs?, oldestFirst?} -> the
// choices as they are now: how the profile hears a show or a book. speed 0 is as the rest.
func (s *Server) listenChoices(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Speed       *float64 `json:"speed"`
		SkipStartMs *int64   `json:"skipStartMs"`
		SkipEndMs   *int64   `json:"skipEndMs"`
		OldestFirst *bool    `json:"oldestFirst"`
	}
	if !listenBody(w, r, &b) {
		return
	}
	ctx, id := r.Context(), chi.URLParam(r, "id")
	show, err := s.store.GetListenShow(ctx, p.ScopeID, id)
	var books []model.ListenItem
	if err == nil && show == nil && strings.HasPrefix(id, "b") {
		books, err = s.store.ListenItems(ctx, p.ScopeID, []string{id})
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	if show == nil && len(books) == 0 {
		writeError(w, 404, "no such podcast or book")
		return
	}
	c, err := s.store.ListenChoicesOf(ctx, p.ScopeID, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if b.Speed != nil {
		if *b.Speed != 0 && !(*b.Speed >= 0.5 && *b.Speed <= 3.5) {
			writeError(w, 400, "a speed is between 0.5 and 3.5")
			return
		}
		c.Speed = *b.Speed
	}
	for _, one := range []struct {
		to   *int64
		from *int64
	}{{&c.SkipStartMs, b.SkipStartMs}, {&c.SkipEndMs, b.SkipEndMs}} {
		if one.from == nil {
			continue
		}
		if *one.from < 0 || *one.from > 10*60*1000 {
			writeError(w, 400, "at most ten minutes are left out")
			return
		}
		*one.to = *one.from
	}
	if b.OldestFirst != nil {
		c.OldestFirst = b.OldestFirst
	}
	if err := s.store.SaveListenChoices(ctx, p.ScopeID, id, c); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, c)
}

// GET, HEAD /v1/listen/files/{id}[?download=1][&seek=frames]: the sound of an episode, or of
// one of a book's files. What is not here yet is fetched, and sent on as it comes in; a HEAD
// has it fetched and waits only for how long it is.
func (s *Server) listenFile(w http.ResponseWriter, r *http.Request) {
	f, err := s.store.GetListenFile(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f == nil {
		writeError(w, 404, "no such file")
		return
	}
	h := w.Header()
	var body io.ReadSeeker
	var whole io.ReaderAt // all of it is here
	var size int64
	var tag string
	var changed time.Time
	kind := f.Kind
	if f.Path != "" {
		file, ok := openMediaFile(w, r, f.Path)
		if !ok {
			return
		}
		defer file.Close()
		if notMedia(w, r, file) {
			return
		}
		fi, err := file.Stat()
		if err != nil {
			serverError(w, r, err)
			return
		}
		body, whole, size, changed = file, file, fi.Size(), fi.ModTime()
		tag = fmt.Sprintf("%x-%x", fi.ModTime().UnixNano(), fi.Size())
	} else {
		cut, err := s.listen.Open(r.Context(), f)
		if err != nil {
			listenRefused(w, r, err)
			return
		}
		defer cut.Close()
		body, size, kind, tag = cut, cut.Size, cut.Kind, cut.Tag
		if cut.Whole() {
			whole = cut
		}
	}
	if r.URL.Query().Get("seek") == "frames" && kind == "audio/mpeg" && whole != nil {
		if head := mp3SeekHeads.Of("listen|"+f.ID+"|"+tag, func() ([]byte, error) { return music.MP3SeekHead(whole, size) }); head != nil {
			body = music.NewPrefixed(head, io.NewSectionReader(whole, 0, size), size)
			tag += "-frames1"
		}
	}
	if kind == "" {
		kind = "application/octet-stream"
	}
	h.Set("Content-Type", kind)
	h.Set("Accept-Ranges", "bytes")
	h.Set("ETag", `"`+tag+`"`)
	h.Set("Cache-Control", "private, no-cache")
	if r.URL.Query().Get("download") == "1" {
		h.Set("Content-Disposition", contentDisposition("attachment", f.ID+extensionOf(kind)))
	} else if r.Method == http.MethodGet {
		of := f.BookID
		if of == "" {
			of = f.ID
		}
		defer s.board.Opened(playDevice(auth.PrincipalFrom(r.Context())), activity.Stream{Method: activity.Direct, ItemID: of})()
	}
	http.ServeContent(w, r, "", changed, body)
}

func extensionOf(kind string) string {
	switch kind {
	case "audio/mpeg":
		return ".mp3"
	case "audio/mp4":
		return ".m4a"
	case "audio/ogg":
		return ".ogg"
	case "audio/aac":
		return ".aac"
	case "audio/flac":
		return ".flac"
	case "audio/wav":
		return ".wav"
	case "audio/webm":
		return ".webm"
	}
	return ""
}

// GET /v1/listen/art/{key}[?w=<px>]: a cover. What a key stands for never changes here.
func (s *Server) listenArt(w http.ResponseWriter, r *http.Request) {
	path, err := s.listen.Picture(r.Context(), chi.URLParam(r, "key"))
	if err != nil {
		if r.Context().Err() == nil {
			writeError(w, 404, "no such picture")
		}
		return
	}
	if width, _ := strconv.Atoi(r.URL.Query().Get("w")); width > 0 {
		width = snapWidth(width)
		if small := coverCopy(path, width); variantFresh(small, path) || musicCovers.smaller(r.Context(), path, small, width) {
			path = small
		}
	}
	f, err := os.Open(path)
	if err != nil {
		writeError(w, 404, "no such picture")
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, max-age=2592000") // signed-in only: no shared cache
	http.ServeContent(w, r, "", fi.ModTime(), f)
}

// GET /v1/listen/export -> the shows the profile follows as an OPML file, for another app.
// The one answer with the feeds' addresses in it, those of paid ones too: it is asked for to
// take them away.
func (s *Server) listenExport(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	all, err := s.store.ListenAddresses(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	shows := make([]listen.Followed, len(all))
	for i, a := range all {
		shows[i] = listen.Followed{Title: a[0], Address: a[1], Link: a[2]}
	}
	var b bytes.Buffer
	if err := listen.WriteOPML(&b, shows); err != nil {
		serverError(w, r, err)
		return
	}
	w.Header().Set("Content-Type", "text/x-opml; charset=utf-8")
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("Content-Disposition", contentDisposition("attachment", "podcasts.opml"))
	_, _ = w.Write(b.Bytes())
}

// POST /v1/listen/import (an OPML file) -> {shows: [{title, url}]}: what is in another app's
// list. Nothing is added by it: the client adds them one by one, and says how far it is.
func (s *Server) listenImport(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	found, err := listen.ReadOPML(http.MaxBytesReader(w, r.Body, 8<<20))
	if err != nil {
		writeErrorCode(w, http.StatusUnprocessableEntity, "listen_no_list", "That isn't a list of podcasts. Another app calls it an OPML file.")
		return
	}
	type one struct {
		Title string `json:"title"`
		URL   string `json:"url"`
	}
	out := make([]one, len(found))
	for i, f := range found {
		out[i] = one{f.Title, f.Address}
	}
	writeJSON(w, 200, map[string]any{"shows": out})
}

// ---- folders of audiobooks (admin) ----

// GET /v1/listen/folders -> {folders: [{id, name, root, reachable, books}], scan}
func (s *Server) listenFolders(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	folders, err1 := s.store.ListenFolders(r.Context())
	counts, err2 := s.store.ListenFolderCounts(r.Context())
	if err := errors.Join(err1, err2); err != nil {
		serverError(w, r, err)
		return
	}
	list := make([]listenFolderRow, len(folders))
	for i, f := range folders {
		list[i] = listenFolderRow{f, filepath.Base(f.Root), isDir(f.Root), counts[f.ID]}
	}
	writeJSON(w, 200, map[string]any{"folders": list, "scan": s.listen.FoldersStatus()})
}

type listenFolderRow struct {
	model.ListenFolder
	Name      string `json:"name"`
	Reachable bool   `json:"reachable"`
	Books     int    `json:"books"`
}

// POST /v1/listen/folders {path} -> the folder, and it is read.
func (s *Server) listenAddFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var b struct {
		Path string `json:"path"`
	}
	if !listenBody(w, r, &b) {
		return
	}
	ctx := r.Context()
	folders, err := s.store.ListenFolders(ctx)
	if err != nil {
		serverError(w, r, err)
		return
	}
	have := map[string]string{}
	for _, f := range folders {
		have[f.Root] = filepath.Base(f.Root)
	}
	root, err := s.checkNewFolderOf(b.Path, "/data/media/audiobooks", "audiobook", have)
	if err != nil {
		refuse(w, r, 400, err)
		return
	}
	f := model.ListenFolder{Root: root}
	if err := s.store.CreateListenFolder(ctx, &f); err != nil {
		serverError(w, r, err)
		return
	}
	_ = s.store.SetRootRemoved(ctx, root, false)
	library.GuardMediaRoots(ctx, s.store, s.cfg.MediaRoots)
	slog.Info("audiobook folder added", "root", root)
	s.listenScanNow()
	writeJSON(w, 201, listenFolderRow{ListenFolder: f, Name: filepath.Base(root), Reachable: true})
}

// DELETE /v1/listen/folders/{id} -> 204. Its files stay, and so do the places in its books,
// for when it is added again.
func (s *Server) listenRemoveFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	ctx := r.Context()
	folders, err := s.store.ListenFolders(ctx)
	if err != nil {
		serverError(w, r, err)
		return
	}
	at := slices.IndexFunc(folders, func(f model.ListenFolder) bool { return strconv.FormatInt(f.ID, 10) == chi.URLParam(r, "id") })
	if at < 0 {
		writeError(w, 404, "folder not found")
		return
	}
	if err := s.store.DeleteListenFolder(ctx, folders[at].ID); err != nil {
		serverError(w, r, err)
		return
	}
	// Remembered, so that ROXY_AUDIOBOOK_ROOTS does not bring it back at the next start.
	_ = s.store.SetRootRemoved(ctx, folders[at].Root, true)
	library.GuardMediaRoots(ctx, s.store, s.cfg.MediaRoots)
	slog.Info("audiobook folder removed (files untouched)", "root", folders[at].Root)
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/listen/scan -> 202: reads the folders now. GET -> what that is doing.
func (s *Server) listenScan(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	if r.Method == http.MethodGet {
		writeJSON(w, 200, s.listen.FoldersStatus())
		return
	}
	s.listenScanNow()
	w.WriteHeader(http.StatusAccepted)
}

func (s *Server) listenScanNow() {
	startingUp.Add(1)
	safe.Work("audiobook folders", func() {
		defer startingUp.Done()
		if err := s.listen.ScanFolders(s.life()); err != nil {
			slog.Warn("audiobooks: a folder was not read", "err", err)
		}
	})
}
