package api

import (
	"cmp"
	"context"
	"net/http"
	"slices"
	"strconv"
	"strings"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

func (s *Server) listLibraries(w http.ResponseWriter, r *http.Request) {
	libs, err := s.store.ListLibraries(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	if libs == nil {
		libs = []model.Library{}
	}
	writeJSON(w, 200, map[string]any{"libraries": libs})
}

// POST /v1/libraries/scan?force=1 re-probes unchanged files too.
func (s *Server) scanAll(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	f := r.URL.Query().Get("force")
	force := f == "1" || f == "true"
	// Not the request's context: the scan must outlive this 202 response (the server's).
	safe.Work("library scan", func() { _ = s.lib.ScanAll(s.life(), force) })
	w.WriteHeader(http.StatusAccepted)
}

// GET /v1/items?type=episode,movie&parent=<id>&recursive=1&library=<id>&sort=date_created|title|index&desc=1&limit=&offset=
func (s *Server) listItems(w http.ResponseWriter, r *http.Request) {
	q := store.ItemQuery{
		ParentID:  r.URL.Query().Get("parent"),
		Recursive: r.URL.Query().Get("recursive") == "1" || r.URL.Query().Get("recursive") == "true",
		SortBy:    r.URL.Query().Get("sort"),
		Desc:      r.URL.Query().Get("desc") == "1" || r.URL.Query().Get("desc") == "true",
	}
	// A parent id the client still holds from before its file moved names the item that
	// replaced it (as GET /v1/items/{id} does): the list used to come back empty.
	if q.ParentID != "" {
		if parent, err := s.store.GetItemOrMoved(r.Context(), q.ParentID); err == nil && parent != nil {
			q.ParentID = parent.ID
		}
	}
	if t := r.URL.Query().Get("type"); t != "" {
		for _, p := range strings.Split(t, ",") {
			q.Types = append(q.Types, model.ItemType(strings.TrimSpace(p)))
		}
	}
	if l := r.URL.Query().Get("library"); l != "" {
		q.LibraryID, _ = strconv.ParseInt(l, 10, 64)
	}
	// hasMedia=1 hides missing/unaired placeholders; hasMedia=0 lists only those.
	if hm := r.URL.Query().Get("hasMedia"); hm != "" {
		v := hm == "1" || hm == "true"
		q.HasMedia = &v
	}
	// favorites=1: only the caller's favourites (the client's Watchlist).
	if f := r.URL.Query().Get("favorites"); f == "1" || f == "true" {
		p := auth.PrincipalFrom(r.Context())
		if p == nil || p.User == nil {
			writeError(w, 401, "a user login is required")
			return
		}
		q.FavoriteOf = p.ScopeID
	}
	q.Limit, _ = strconv.Atoi(r.URL.Query().Get("limit"))
	if r.URL.Query().Get("include") == "sources" && q.Limit > store.MaxItemsWithSources {
		q.Limit = store.MaxItemsWithSources // with files and tracks a page is ~4x the JSON
	}
	q.Offset, _ = strconv.Atoi(r.URL.Query().Get("offset"))
	if q.SortBy == "" || q.SortBy == "date_created" {
		q.SortBy = "date_created"
		if r.URL.Query().Get("desc") == "" {
			q.Desc = true
		}
	}
	// Read before the list: a change made while this page is read moves it by the next
	// page, and the client reads again (never the other way round).
	version, err := s.store.ItemsVersion(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	items, total, err := s.itemList(r.Context(), q, r.URL.Query().Get("include") == "sources")
	if err != nil {
		serverError(w, r, err)
		return
	}
	// version: items' change counter (store.ItemsVersion); a client reading pages starts
	// over when it differs between them. It covers the list itself (which items, in which
	// order: items rows), not what each item carries besides (sources, availability, the
	// caller's user data, audio languages): no snapshot of the whole response.
	writeJSON(w, 200, map[string]any{"items": items, "total": total, "version": version})
}

// itemList is the items q asks for as every list of them is sent: with what the caller
// watched, what can play, the languages, and with sources the files. total: how many there
// are in all.
func (s *Server) itemList(ctx context.Context, q store.ItemQuery, sources bool) (items []model.Item, total int, err error) {
	if items, total, err = s.store.ListItems(ctx, q); err != nil {
		return nil, 0, err
	}
	if items == nil {
		items = []model.Item{}
	}
	if sources {
		if err := s.attachSources(ctx, items); err != nil {
			return nil, 0, err
		}
	}
	sortTitles(items)
	if q.SortBy == "title" && q.Offset == 0 && len(items) == total {
		// The whole list, in the order of those keys (the database's own knows nothing of
		// articles, numbers or accents). Pages past the first keep the database's order.
		slices.SortStableFunc(items, func(a, b model.Item) int {
			if q.Desc {
				return strings.Compare(b.SortTitle, a.SortTitle)
			}
			return strings.Compare(a.SortTitle, b.SortTitle)
		})
	}
	s.fillSeriesRefs(ctx, items)
	s.fillWatchOrder(ctx, items)
	fillAvailability(items)
	s.attachUserData(ctx, items)
	s.fillAudioLanguages(ctx, items)
	return items, total, nil
}

// sortTitles gives each item of a list the key titles are ordered by as its sortTitle:
// music.SortName of its .nfo's sort title, or of its title (no leading article where a
// space follows it, accents off, numbers by their size). The web, the phone and the TV
// order Browse by sortTitle, else by the title lowercased: "The Apothecary Diaries" was
// under T, "Part 10" before "Part 2", and on the phone and the TV (which compare letters
// by their number) "Ōkami" after Z and an .nfo's "Monogatari 01" before every title
// written in lower case.
func sortTitles(items []model.Item) {
	for i := range items {
		items[i].SortTitle = music.SortName(cmp.Or(items[i].SortTitle, items[i].Title))
	}
}

// attachSources fills Sources for every item of a page in one batched lookup. A failed
// lookup is returned, never left as items without sources: those used to be sent with
// HTTP 200, and an episode with no sources reads to a client as one with nothing to play.
func (s *Server) attachSources(ctx context.Context, items []model.Item) error {
	ids := make([]string, len(items))
	for i := range items {
		ids[i] = items[i].ID
	}
	byItem, err := s.store.SourcesForItems(ctx, ids)
	if err != nil {
		return err
	}
	for i := range items {
		items[i].Sources = byItem[items[i].ID]
	}
	return nil
}

// fillSeriesRefs resolves episode -> season -> series with one query so list views can
// label episodes (seriesId, seriesTitle) without a round trip per row.
func (s *Server) fillSeriesRefs(ctx context.Context, items []model.Item) {
	var seasonIDs []string
	seen := map[string]bool{}
	for i := range items {
		if items[i].Type != model.TypeEpisode || items[i].ParentID == nil || items[i].SeriesID != "" {
			continue
		}
		if id := *items[i].ParentID; !seen[id] {
			seen[id] = true
			seasonIDs = append(seasonIDs, id)
		}
	}
	if len(seasonIDs) == 0 {
		return
	}
	refs, err := s.store.SeriesForSeasons(ctx, seasonIDs)
	if err != nil {
		return
	}
	for i := range items {
		if items[i].Type != model.TypeEpisode || items[i].ParentID == nil || items[i].SeriesID != "" {
			continue
		}
		if ref, ok := refs[*items[i].ParentID]; ok {
			items[i].SeriesID, items[i].SeriesTitle = ref.ID, ref.Title
		}
	}
}

func (s *Server) getItem(w http.ResponseWriter, r *http.Request) {
	it, err := s.wholeItem(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	writeJSON(w, 200, it)
}

// wholeItem is an item as its page and a player get it, nil when there is none.
func (s *Server) wholeItem(ctx context.Context, id string) (*model.Item, error) {
	it, err := s.store.GetItemOrMoved(ctx, id)
	if err != nil || it == nil {
		return nil, err
	}
	if it.Sources, err = s.store.SourcesForItem(ctx, it.ID); err != nil {
		return nil, err
	}
	// One item is what a player opens: its files' chapters come with it (never in lists).
	if err := s.store.AddChapters(ctx, it.Sources); err != nil {
		return nil, err
	}
	one := []model.Item{*it}
	s.fillSeriesRefs(ctx, one)
	s.fillWatchOrder(ctx, one)
	fillAvailability(one)
	s.attachUserData(ctx, one)
	s.fillAudioLanguages(ctx, one)
	return &one[0], nil
}

// watchOrderSeries: a list with episodes of more shows than this is not one show's
// episodes (a search, a row of recent ones), and nobody sorts it into a show's order.
const watchOrderSeries = 4

// fillWatchOrder gives the episodes of a list their place in the order their show is
// watched in (model.Item.WatchOrder), after fillSeriesRefs. A player sorts a show's
// episodes by it to know what comes next: the season list read from the top, where the
// OVAs that came out between two seasons sit between them. One read per show.
func (s *Server) fillWatchOrder(ctx context.Context, items []model.Item) {
	var series []string
	seen := map[string]bool{}
	for i := range items {
		if id := items[i].SeriesID; items[i].Type == model.TypeEpisode && id != "" && !seen[id] {
			seen[id] = true
			series = append(series, id)
		}
	}
	if len(series) == 0 || len(series) > watchOrderSeries {
		return
	}
	for _, id := range series {
		keys, err := s.store.WatchKeys(ctx, id)
		if err != nil {
			continue
		}
		for i := range items {
			if items[i].Type != model.TypeEpisode || items[i].SeriesID != id {
				continue
			}
			if k, ok := keys[items[i].ID]; ok {
				order := k.Order
				items[i].WatchOrder = &order
			}
		}
	}
}

// GET /v1/items/{id}/extras -> {items}: a film's or show's trailers, featurettes and the
// like, trailers first, each with its file (play one like any item).
func (s *Server) itemExtras(w http.ResponseWriter, r *http.Request) {
	it, err := s.store.GetItemOrMoved(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	extras, err := s.extrasOf(r.Context(), it.ID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": extras})
}

func (s *Server) extrasOf(ctx context.Context, id string) ([]model.Item, error) {
	extras, err := s.store.Extras(ctx, id)
	if err != nil {
		return nil, err
	}
	if extras == nil {
		extras = []model.Item{}
	}
	fillAvailability(extras)
	s.attachUserData(ctx, extras)
	return extras, nil
}

func (s *Server) getSource(w http.ResponseWriter, r *http.Request) {
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if src == nil {
		writeErrorCode(w, 404, codeFileGone, "This video is no longer in the library.")
		return
	}
	one := []model.MediaSource{*src}
	if err := s.store.AddChapters(r.Context(), one); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, one[0])
}
