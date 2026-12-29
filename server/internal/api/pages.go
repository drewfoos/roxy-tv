package api

import (
	"context"
	"net/http"
	"sort"
	"strconv"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/seasonlist"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A page in one answer that waits for nobody. The pages asked for their title and then
// for what stands beside it, a season's count each on the TV (34 questions for the longest
// season list here): trips to the server one after the other, which away from home are
// most of what an opening takes.
//
// A part is null when TMDB or AniList was not asked for it yet: the page asks for that one
// by its own address, which waits. A title no provider knows (its names and seasons from
// .nfo files) has nothing to ask for: its parts are there, and empty.

// filmPage is all a film's page shows.
type filmPage struct {
	Item    *model.Item      `json:"item"`
	PartOf  []model.Item     `json:"partOf"`
	Related []relatedEntry   `json:"related"`
	Similar []discover.Item  `json:"similar"`
	Extras  []model.Item     `json:"extras"`
	Details *detailsResponse `json:"details"`
}

// seriesPage is all a series' page shows, with the episodes of the one entry of its season
// list the page opens on.
type seriesPage struct {
	Item     *model.Item          `json:"item"`
	Seasons  []model.Item         `json:"seasons"`
	Sections []seasonlist.Section `json:"sections"`
	Counts   map[string]int       `json:"counts"` // episodes by season
	Next     *model.Item          `json:"next"`   // what Play plays; null: nothing can
	Episodes episodeList          `json:"episodes"`
	Related  []relatedEntry       `json:"related"`
	PartOf   []model.Item         `json:"partOf"`
	Extras   []model.Item         `json:"extras"`
	Similar  []discover.Item      `json:"similar"`
	Details  *detailsResponse     `json:"details"`
	// Discover: the title as Discover has it (the seasons the library lacks, the requests).
	Discover *discover.Detail `json:"discover"`
}

// episodeList is GET /v1/items?type=episode&parent={parent}&include=sources&sort=index
// (with recursive for a series without seasons), or the one film a film's entry shows.
type episodeList struct {
	Parent    string       `json:"parent"`
	Recursive bool         `json:"recursive,omitempty"`
	Items     []model.Item `json:"items"`
	Total     int          `json:"total"`
}

// GET /v1/items/{id}/page[?audio=][&episodes=<season>]: a film's or a series' page.
// episodes: the season on screen, for a page that is read again.
func (s *Server) itemPage(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	it, err := s.wholeItem(ctx, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if it == nil {
		writeError(w, 404, "item not found")
		return
	}
	var out any
	switch it.Type {
	case model.TypeMovie:
		out, err = s.filmPageOf(ctx, it, r.URL.Query().Get("audio"))
	case model.TypeSeries:
		out, err = s.seriesPageOf(ctx, it, r.URL.Query().Get("audio"), r.URL.Query().Get("episodes"))
	default:
		writeError(w, 404, "only a film or a series has this page")
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	s.asked.opened(it.ID)
	writeJSON(w, 200, out)
}

func (s *Server) filmPageOf(ctx context.Context, it *model.Item, audio string) (*filmPage, error) {
	out := &filmPage{Item: it, PartOf: s.partOf(ctx, it), Similar: s.similarAtHand(ctx, it), Details: s.detailsAtHand(ctx, it, audio)}
	var err error
	if out.Related, err = s.relatedOf(ctx, it); err != nil {
		return nil, err
	}
	out.Extras, err = s.extrasOf(ctx, it.ID)
	return out, err
}

func (s *Server) seriesPageOf(ctx context.Context, it *model.Item, audio, shown string) (*seriesPage, error) {
	out := &seriesPage{Item: it, Counts: map[string]int{}, PartOf: s.partOf(ctx, it), Similar: s.similarAtHand(ctx, it), Details: s.detailsAtHand(ctx, it, audio)}
	var err error
	if out.Seasons, _, err = s.itemList(ctx, store.ItemQuery{ParentID: it.ID, Types: []model.ItemType{model.TypeSeason}, SortBy: "index", Limit: store.MaxItems}, false); err != nil {
		return nil, err
	}
	eps, err := s.store.EpisodesOf(ctx, it.ID)
	if err != nil {
		return nil, err
	}
	for _, e := range eps {
		if e.ParentID != nil {
			out.Counts[*e.ParentID]++
		}
	}
	delete(out.Counts, it.ID)
	if out.Sections, err = s.sectionsOf(ctx, it, out.Seasons, eps); err != nil {
		return nil, err
	}
	out.Next = s.nextOf(ctx, it.ID, eps)
	if out.Episodes, err = s.openingEpisodes(ctx, it, out, shown); err != nil {
		return nil, err
	}
	if out.Related, err = s.relatedOf(ctx, it); err != nil {
		return nil, err
	}
	if out.Extras, err = s.extrasOf(ctx, it.ID); err != nil {
		return nil, err
	}
	if id := onTMDB(it); id != 0 && s.discover.Enabled() {
		if d, ok := s.discover.DetailAtHand(ctx, "tv", id); ok {
			out.Discover = forCaller(ctx, d)
		}
	}
	return out, nil
}

// openingEpisodes is the list of the season shown, or of the entry the page opens on.
func (s *Server) openingEpisodes(ctx context.Context, it *model.Item, p *seriesPage, shown string) (episodeList, error) {
	list := episodeList{Parent: shown}
	if shown == "" || p.Counts[shown] == 0 {
		var film bool
		if list.Parent, film = opensOn(p.Sections, p.Seasons, p.Next); film {
			one, err := s.wholeItem(ctx, list.Parent)
			if err != nil || one == nil {
				return episodeList{Parent: list.Parent, Items: []model.Item{}}, err
			}
			return episodeList{Parent: one.ID, Items: []model.Item{*one}, Total: 1}, nil
		}
	}
	if list.Parent == "" {
		list.Parent, list.Recursive = it.ID, true
	}
	var err error
	list.Items, list.Total, err = s.itemList(ctx, store.ItemQuery{ParentID: list.Parent, Recursive: list.Recursive, Types: []model.ItemType{model.TypeEpisode}, SortBy: "index", Limit: store.MaxItemsWithSources}, true)
	return list, err
}

// opensOn is what the entry of the season list the page opens on takes its rows from: a
// season, or a film (then true); "" for a series without either. It is the entry that
// holds the episode Play plays, else the first: the apps' openingSeason, whose tests have
// the same cases. A special stands in an entry of its own, not under its season's name.
func opensOn(sections []seasonlist.Section, seasons []model.Item, next *model.Item) (parent string, film bool) {
	if len(sections) == 0 { // (never while there are seasons: seasonlist.Build lists each)
		if len(seasons) == 0 {
			return "", false
		}
		plain := append([]model.Item(nil), seasons...)
		sort.SliceStable(plain, func(i, j int) bool { return seasonPlace(plain[i]) < seasonPlace(plain[j]) })
		for _, se := range plain {
			sections = append(sections, seasonlist.Section{Kind: "season", SeasonID: se.ID})
		}
	}
	of := func(sec seasonlist.Section) (string, bool) {
		if sec.Kind == "movie" && sec.Item != nil {
			return sec.Item.ID, true
		}
		return sec.SeasonID, false
	}
	if next != nil {
		for _, sec := range sections {
			switch sec.Kind {
			case "specials":
				for _, id := range sec.EpisodeIDs {
					if id == next.ID {
						return of(sec)
					}
				}
			case "movie":
				if sec.Item != nil && sec.Item.ID == next.ID {
					return of(sec)
				}
			}
		}
		for _, sec := range sections {
			if sec.Kind == "season" && next.ParentID != nil && sec.SeasonID == *next.ParentID {
				return of(sec)
			}
		}
	}
	return of(sections[0])
}

// seasonPlace orders seasons by number: the specials after them, one without a number last.
func seasonPlace(se model.Item) int {
	switch {
	case se.IndexAired == nil:
		return 1 << 30
	case *se.IndexAired == 0:
		return 1<<30 - 1
	}
	return *se.IndexAired
}

// onTMDB is a title's id there; 0 for one TMDB does not know.
func onTMDB(it *model.Item) int {
	id, _ := strconv.Atoi(it.ProviderIDs["tmdb"])
	return id
}

// similarAtHand is "More like this" without waiting for TMDB: nil when it was not asked.
func (s *Server) similarAtHand(ctx context.Context, it *model.Item) []discover.Item {
	id := onTMDB(it)
	if s.discover == nil || id == 0 {
		return []discover.Item{}
	}
	similar, _ := s.discover.SimilarAtHand(ctx, tmdbKind(it.Type == model.TypeMovie), id)
	return similar
}

// detailsAtHand is detailsOf without waiting: nil when something of it was not asked yet.
func (s *Server) detailsAtHand(ctx context.Context, it *model.Item, audio string) *detailsResponse {
	d, whole := s.detailsOf(ctx, it, audio, false)
	if !whole {
		return nil
	}
	d.Item.Sources = nil // (the title itself has them)
	return d
}

// discoverPageAnswer is all the page of a title on Discover shows.
type discoverPageAnswer struct {
	Title   *discover.Detail `json:"title"`
	Films   *discover.Films  `json:"films"`
	Details *detailsResponse `json:"details"`
}

// GET /v1/discover/{type}/{tmdbId}/page[?audio=]: the page of a title on Discover. Only
// one TMDB was never asked about is waited for; what else the page shows is then asked
// for beside it.
func (s *Server) discoverPage(w http.ResponseWriter, r *http.Request) {
	if !s.discoverGuard(w) {
		return
	}
	ctx := r.Context()
	kind := chi.URLParam(r, "type")
	id, err := strconv.Atoi(chi.URLParam(r, "tmdbId"))
	if err != nil || id <= 0 || (kind != "tv" && kind != "movie") {
		writeError(w, 400, "bad type or tmdb id")
		return
	}
	d, ok := s.discover.DetailAtHand(ctx, kind, id)
	if !ok {
		s.keptFacts().Ahead(ctx, factsKey(kind == "movie", id))
		if d, err = s.discover.Detail(ctx, kind, id); err != nil {
			upstreamError(w, r, "tmdb", "discover page", err)
			return
		}
	}
	out := discoverPageAnswer{Title: forCaller(ctx, d)}
	if films, ok := s.discover.FilmsAtHand(ctx, d); ok {
		out.Films = films
	}
	if more, ok := s.moreAbout(ctx, kind, id, d, r.URL.Query().Get("audio"), false); ok {
		out.Details = more
	}
	writeJSON(w, 200, out)
}

// forCaller is d with its request as the caller may see it. (A copy: d is shared.)
func forCaller(ctx context.Context, d *discover.Detail) *discover.Detail {
	if d.Request == nil {
		return d
	}
	dd := *d
	dd.Request = requestFor(auth.PrincipalFrom(ctx), d.Request)
	return &dd
}
