package api

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/keep"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// GET /v1/items/{id}/details: everything the "More details" page shows for a series or
// movie: the item, what the library holds (files, codecs, languages), TMDB extras (cast,
// keywords, original title, dates, networks, companies, countries) and links to the
// provider pages. TMDB's part of a library title is kept in the database (keptFacts).

type castMember struct {
	TMDBID    int    `json:"tmdbId,omitempty"`
	Name      string `json:"name"`
	Character string `json:"character,omitempty"`
	Photo     string `json:"photo,omitempty"`
}

type tmdbExtras struct {
	OriginalTitle string       `json:"originalTitle,omitempty"`
	FirstAired    string       `json:"firstAired,omitempty"`
	LastAired     string       `json:"lastAired,omitempty"`
	Status        string       `json:"status,omitempty"`
	Episodes      int          `json:"episodes,omitempty"`
	Seasons       int          `json:"seasons,omitempty"`
	RuntimeM      int          `json:"runtimeMinutes,omitempty"`
	Networks      []string     `json:"networks,omitempty"`
	Companies     []string     `json:"companies,omitempty"`
	Countries     []string     `json:"countries,omitempty"`
	Languages     []string     `json:"languages,omitempty"` // spoken languages, English names
	Keywords      []string     `json:"keywords,omitempty"`
	Cast          []castMember `json:"cast,omitempty"`
	Homepage      string       `json:"homepage,omitempty"`
	Tagline       string       `json:"tagline,omitempty"`

	// A film's directors and writers (TMDB's crew). Sent as the answer's own (crewOf).
	directors, writers []string

	// The whole credits list by folded actor name and by folded character name, for
	// matching another site's cast to TMDB people (voicecast.go). Not sent.
	byName, byRole map[string]int
}

type detailsResponse struct {
	Item model.Item `json:"item"`
	// Backdrop: an absolute image URL for titles not in the library (Discover).
	Backdrop string            `json:"backdrop,omitempty"`
	Facts    *store.MediaFacts `json:"facts,omitempty"`
	TMDB     *tmdbExtras       `json:"tmdb,omitempty"`
	Links    map[string]string `json:"links,omitempty"` // tmdb, imdb, anilist, mal, tvdb -> URL
	// Casts: an anime's cast per language, when there is more than the original's
	// (voicecast.go). CastLanguage is the one to show first.
	Casts        []castGroup `json:"casts,omitempty"`
	CastLanguage string      `json:"castLanguage,omitempty"`
	// Cast: the people the title's .nfo names, when TMDB gives it no cast (a title no
	// provider knows: a home video, a fan edit). A client shows tmdb.cast, else this: one
	// cast either way.
	Cast []castMember `json:"cast,omitempty"`
	// Directors and Writers: the ones the title's .nfo names, else TMDB's (a film's).
	Directors []string `json:"directors,omitempty"`
	Writers   []string `json:"writers,omitempty"`
}

// localPeople lays the people a title's .nfo names over resp: its actors as the cast
// where TMDB gives none, its directors and writers over TMDB's (the .nfo wins, as its
// other fields do).
func localPeople(resp *detailsResponse, people []store.ItemPerson) {
	var cast []castMember
	var directors, writers []string
	for _, p := range people {
		switch p.Kind {
		case "actor":
			cast = append(cast, castMember{Name: p.Name, Character: p.Role})
		case "director":
			directors = append(directors, p.Name)
		case "writer":
			writers = append(writers, p.Name)
		}
	}
	if resp.TMDB == nil || len(resp.TMDB.Cast) == 0 {
		resp.Cast = cast
	}
	if len(directors) > 0 {
		resp.Directors = directors
	}
	if len(writers) > 0 {
		resp.Writers = writers
	}
}

// crewOf is TMDB's crew of a title, as the answer's own.
func crewOf(resp *detailsResponse) {
	if resp.TMDB != nil {
		resp.Directors, resp.Writers = resp.TMDB.directors, resp.TMDB.writers
	}
}

var (
	detailsMu    sync.Mutex
	detailsCache = map[string]struct {
		at time.Time
		v  *tmdbExtras
	}{}
)

func (s *Server) itemDetails(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	it, err := s.store.GetItemOrMoved(ctx, chi.URLParam(r, "id"))
	if err != nil || it == nil {
		writeError(w, 404, "item not found")
		return
	}
	// Episodes and seasons resolve to their series.
	for it.Type != model.TypeSeries && it.Type != model.TypeMovie && it.ParentID != nil {
		parent, err := s.store.GetItem(ctx, *it.ParentID)
		if err != nil || parent == nil {
			break
		}
		it = parent
	}
	// (Whether it is anime is not in its row, and only an anime has casts by language.)
	one := []model.Item{*it}
	s.fillAudioLanguages(ctx, one)
	resp, _ := s.detailsOf(ctx, &one[0], r.URL.Query().Get("audio"), true)
	writeJSON(w, 200, resp)
}

// detailsOf is all that is known about a library title. With wait it waits for what TMDB
// and AniList were not asked yet; without, false says that something is not at hand.
func (s *Server) detailsOf(ctx context.Context, it *model.Item, audio string, wait bool) (*detailsResponse, bool) {
	one := []model.Item{*it}
	s.attachUserData(ctx, one)
	resp := &detailsResponse{Item: one[0], Links: map[string]string{}}
	if f, err := s.store.ItemMediaFacts(ctx, it.ID); err == nil {
		resp.Facts = f
	}
	for prov, id := range it.ProviderIDs {
		switch prov {
		case "tmdb":
			kind := "tv"
			if it.Type == model.TypeMovie {
				kind = "movie"
			}
			resp.Links["tmdb"] = "https://www.themoviedb.org/" + kind + "/" + id
		case "imdb":
			resp.Links["imdb"] = "https://www.imdb.com/title/" + id + "/"
		case "anilist":
			resp.Links["anilist"] = "https://anilist.co/anime/" + id
		case "mal":
			resp.Links["mal"] = "https://myanimelist.net/anime/" + id
		case "tvdb":
			resp.Links["tvdb"] = "https://thetvdb.com/dereferrer/series/" + id
		}
	}
	whole := true
	if tmdbID, err := strconv.Atoi(it.ProviderIDs["tmdb"]); err == nil && s.meta != nil && s.meta.TMDB() != nil {
		resp.TMDB, whole = s.titleExtras(ctx, it.Type == model.TypeMovie, tmdbID, wait)
		if ask, ok := itemCastAsk(it, tmdbID, resp.Facts, resp.TMDB, audio); ok && whole {
			if wait {
				resp.Casts, resp.CastLanguage = s.casts(ctx, ask)
			} else {
				resp.Casts, resp.CastLanguage, whole = s.castsAtHand(ctx, ask)
			}
		}
	}
	crewOf(resp)
	if people, err := s.store.ItemPeople(ctx, it.ID); err != nil {
		slog.Warn("details: the .nfo's people", "item", it.ID, "err", err)
	} else {
		localPeople(resp, people)
	}
	return resp, whole
}

// titleExtrasLife is how old TMDB's facts of a library title may be before they are read
// again behind the answer.
const titleExtrasLife = 7 * 24 * time.Hour

// keptExtras is tmdbExtras as it is kept: with the fields no answer carries.
type keptExtras struct {
	Extras    *tmdbExtras    `json:"extras"`
	Directors []string       `json:"directors,omitempty"`
	Writers   []string       `json:"writers,omitempty"`
	ByName    map[string]int `json:"byName,omitempty"`
	ByRole    map[string]int `json:"byRole,omitempty"`
}

func (k keptExtras) whole() *tmdbExtras {
	if k.Extras == nil {
		return nil
	}
	x := *k.Extras
	x.directors, x.writers, x.byName, x.byRole = k.Directors, k.Writers, k.ByName, k.ByRole
	return &x
}

// keptFacts is what TMDB says about the library's titles, kept in the database.
func (s *Server) keptFacts() *keep.Answers[keptExtras] {
	s.factsOnce.Do(func() {
		s.facts = keep.New(s.store, "kept:facts:", titleExtrasLife, func(ctx context.Context, key string) (keptExtras, error) {
			kind, id, _ := strings.Cut(key, ":")
			n, _ := strconv.Atoi(id)
			x := readTMDBExtras(ctx, s.meta.TMDB(), kind == "movie", n)
			if x == nil {
				return keptExtras{}, errTMDBAway
			}
			return keptExtras{x, x.directors, x.writers, x.byName, x.byRole}, nil
		})
	})
	return s.facts
}

var errTMDBAway = errors.New("TMDB did not answer")

func factsKey(movie bool, tmdbID int) string {
	if movie {
		return fmt.Sprintf("movie:%d", tmdbID)
	}
	return fmt.Sprintf("tv:%d", tmdbID)
}

// titleExtras is tmdbExtras for a library title: from the database once it was read. The
// bool is false when it was not and wait does not ask for it.
func (s *Server) titleExtras(ctx context.Context, movie bool, tmdbID int, wait bool) (*tmdbExtras, bool) {
	if !wait {
		k, ok := s.keptFacts().AtHand(ctx, factsKey(movie, tmdbID))
		return k.whole(), ok
	}
	k, err := s.keptFacts().Get(ctx, factsKey(movie, tmdbID))
	if err != nil {
		return nil, true
	}
	return k.whole(), true
}

func (s *Server) tmdbExtras(ctx context.Context, movie bool, tmdbID int) *tmdbExtras {
	kind := "tv"
	if movie {
		kind = "movie"
	}
	key := fmt.Sprintf("%s:%d", kind, tmdbID)
	detailsMu.Lock()
	if c, ok := detailsCache[key]; ok && time.Since(c.at) < 10*time.Minute {
		detailsMu.Unlock()
		return c.v
	}
	detailsMu.Unlock()
	x := readTMDBExtras(ctx, s.meta.TMDB(), movie, tmdbID)
	if x == nil {
		return nil
	}
	detailsMu.Lock()
	detailsCache[key] = struct {
		at time.Time
		v  *tmdbExtras
	}{time.Now(), x}
	if len(detailsCache) > 300 {
		for k, c := range detailsCache {
			if time.Since(c.at) > 10*time.Minute {
				delete(detailsCache, k)
			}
		}
	}
	detailsMu.Unlock()
	return x
}

// readTMDBExtras asks TMDB about a title for its details page (nil when it does not answer).
func readTMDBExtras(ctx context.Context, t *metadata.TMDB, movie bool, tmdbID int) *tmdbExtras {
	kind, extra := "tv", "credits,aggregate_credits,keywords"
	if movie {
		kind, extra = "movie", "credits,keywords"
	}
	var d struct {
		Title         string `json:"title"`
		Name          string `json:"name"`
		OriginalTitle string `json:"original_title"`
		OriginalName  string `json:"original_name"`
		Tagline       string `json:"tagline"`
		Status        string `json:"status"`
		Homepage      string `json:"homepage"`
		FirstAirDate  string `json:"first_air_date"`
		LastAirDate   string `json:"last_air_date"`
		ReleaseDate   string `json:"release_date"`
		Runtime       int    `json:"runtime"`
		EpisodeRun    []int  `json:"episode_run_time"`
		NumEpisodes   int    `json:"number_of_episodes"`
		NumSeasons    int    `json:"number_of_seasons"`
		Networks      []struct {
			Name string `json:"name"`
		} `json:"networks"`
		Companies []struct {
			Name string `json:"name"`
		} `json:"production_companies"`
		Countries []struct {
			Name string `json:"name"`
		} `json:"production_countries"`
		OriginCountry []string `json:"origin_country"`
		Spoken        []struct {
			EnglishName string `json:"english_name"`
		} `json:"spoken_languages"`
		Credits struct {
			Cast []tmdbPerson `json:"cast"`
			Crew []struct {
				Name       string `json:"name"`
				Job        string `json:"job"`
				Department string `json:"department"`
			} `json:"crew"`
		} `json:"credits"`
		AggregateCredits tmdbAggregate `json:"aggregate_credits"`
		Keywords         struct {
			Keywords []struct {
				Name string `json:"name"`
			} `json:"keywords"`
			Results []struct {
				Name string `json:"name"`
			} `json:"results"`
		} `json:"keywords"`
	}
	// TMDB's CDN resets a fair share of connections from some networks; a page that
	// shows no cast because of one reset is worse than a short wait.
	var err error
	for attempt := 0; attempt < 4; attempt++ {
		if attempt > 0 {
			select {
			case <-ctx.Done():
				return nil
			case <-time.After(time.Duration(attempt) * 300 * time.Millisecond):
			}
		}
		if err = t.Get(ctx, fmt.Sprintf("/%s/%d", kind, tmdbID), url.Values{"append_to_response": {extra}}, &d); err == nil {
			break
		}
	}
	if err != nil {
		slog.Warn("details: tmdb", "id", tmdbID, "err", err)
		return nil
	}
	x := &tmdbExtras{Tagline: d.Tagline, Status: d.Status, Homepage: d.Homepage, Episodes: d.NumEpisodes, Seasons: d.NumSeasons, RuntimeM: d.Runtime}
	x.OriginalTitle = d.OriginalName
	title := d.Name
	if movie {
		x.OriginalTitle = d.OriginalTitle
		title = d.Title
		x.FirstAired = d.ReleaseDate
	} else {
		x.FirstAired, x.LastAired = d.FirstAirDate, d.LastAirDate
		if x.RuntimeM == 0 && len(d.EpisodeRun) > 0 {
			x.RuntimeM = d.EpisodeRun[0]
		}
	}
	if x.OriginalTitle == title {
		x.OriginalTitle = "" // nothing to add
	}
	for _, n := range d.Networks {
		x.Networks = append(x.Networks, n.Name)
	}
	for _, c := range d.Companies {
		x.Companies = append(x.Companies, c.Name)
	}
	for _, c := range d.Countries {
		x.Countries = append(x.Countries, c.Name)
	}
	if len(x.Countries) == 0 {
		x.Countries = d.OriginCountry
	}
	for _, l := range d.Spoken {
		x.Languages = append(x.Languages, l.EnglishName)
	}
	for _, k := range append(d.Keywords.Keywords, d.Keywords.Results...) {
		x.Keywords = append(x.Keywords, k.Name)
	}
	if len(x.Keywords) > 20 {
		x.Keywords = x.Keywords[:20]
	}
	if movie {
		// A film's directors and its writing credits (screenplay, story, the novel), each
		// once, the first few, in TMDB's order. A series' crew is by episode: none.
		seen := map[string]bool{}
		for _, c := range d.Credits.Crew {
			var list *[]string
			most := 0
			switch {
			case c.Job == "Director":
				list, most = &x.directors, 4
			case c.Department == "Writing":
				list, most = &x.writers, 6
			default:
				continue
			}
			k := c.Job + "\x00" + c.Name
			if c.Department == "Writing" {
				k = "writing\x00" + c.Name
			}
			if c.Name == "" || seen[k] || len(*list) >= most {
				continue
			}
			seen[k] = true
			*list = append(*list, c.Name)
		}
	}
	cast := d.Credits.Cast
	if !movie {
		cast = seriesCast(d.AggregateCredits, cast)
	}
	x.byName, x.byRole = map[string]int{}, map[string]int{}
	for i, c := range cast {
		if k := foldName(c.Name); k != "" && x.byName[k] == 0 {
			x.byName[k] = c.ID
		}
		for _, role := range append([]string{c.Character}, c.roles...) {
			if k := foldName(role); k != "" && x.byRole[k] == 0 {
				x.byRole[k] = c.ID
			}
		}
		if i >= 15 {
			continue
		}
		x.Cast = append(x.Cast, castMember{TMDBID: c.ID, Name: c.Name, Character: c.Character, Photo: t.ImageURL("w185", c.ProfilePath)})
	}
	return x
}
