package api

import (
	"cmp"
	"context"
	"log/slog"
	"math"
	"net/http"
	"slices"
	"strconv"
	"time"

	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/search"
	"github.com/roxy-media/roxy/server/internal/store"
)

// One search for everything there is to watch, and the one behind the music's: words in
// any order, a letter wrong, half typed, a title's other names, who is in it, what it is
// about. The finding is internal/search; what it looks through is searchindex.go.

// titleIndex and musicIndex are the library made ready to be searched.
type titleIndex struct {
	titles, episodes *search.Index
	shows            map[string][]store.SearchEpisode // a series' episodes, in order
}

type musicIndex struct{ songs, albums, artists *search.Index }

// searches is what the server keeps for searching.
type searches struct {
	titles kept[titleIndex]
	music  kept[musicIndex]
}

func (s *Server) titleIndex(ctx context.Context) (*titleIndex, error) {
	version, err := s.store.SearchVersion(ctx)
	if err != nil {
		return nil, err
	}
	return s.searches.titles.get(ctx, "titles", version, func(ctx context.Context) (*titleIndex, error) {
		titles, err := s.store.SearchTitles(ctx)
		if err != nil {
			return nil, err
		}
		episodes, err := s.store.SearchEpisodes(ctx)
		if err != nil {
			return nil, err
		}
		ix := &titleIndex{titles: search.New(titleDocs(titles)), episodes: search.New(episodeDocs(episodes, titles)), shows: map[string][]store.SearchEpisode{}}
		for _, e := range episodes {
			ix.shows[e.SeriesID] = append(ix.shows[e.SeriesID], e)
		}
		return ix, nil
	})
}

func (s *Server) musicIndex(ctx context.Context) (*musicIndex, error) {
	shape, err := s.store.MusicShape(ctx)
	if err != nil {
		return nil, err
	}
	return s.searches.music.get(ctx, "music", strconv.FormatInt(shape, 10), func(ctx context.Context) (*musicIndex, error) {
		songs, albums, artists, err := s.store.SearchMusic(ctx)
		if err != nil {
			return nil, err
		}
		return &musicIndex{songs: search.New(songDocs(songs)), albums: search.New(albumDocs(albums)), artists: search.New(artistDocs(artists))}, nil
	})
}

const (
	searchTitles      = 60
	searchEpisodes    = 12
	searchSeason      = 60 // of one season that was asked for by its number
	searchMusicSongs  = 50
	searchMusicOthers = 12
	// Songs are read for this many of the best, and then put in order with how often the
	// profile plays them.
	searchMusicRead = 120
)

// foundBy says why something was found where its name does not (GET /v1/search).
type foundBy struct {
	By   string `json:"by"` // otherName | character | person
	Text string `json:"text"`
}

var whyNames = map[search.Why]string{search.ByOtherName: "otherName", search.ByCharacter: "character", search.ByPerson: "person"}

// GET /v1/search?q= -> {titles, episodes, why, corrected}: the series and films that fit
// the words, best first, and the episodes; a season or an episode named by its number
// ("frieren s2", "frieren season 1 episode 4") is that one. corrected is what was looked
// for instead, when the best answer was found by reading a word otherwise than it was typed.
func (s *Server) searchAll(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	ctx := r.Context()
	titles, episodes, found := []model.Item{}, []model.Item{}, foundTitles{why: map[string]foundBy{}}
	if q := music.Fold(r.URL.Query().Get("q")); q != "" {
		ix, err := s.titleIndex(ctx)
		if err != nil {
			serverError(w, r, err)
			return
		}
		found = ix.find(q)
		if titles, err = s.itemsFound(ctx, found.titles); err == nil {
			episodes, err = s.itemsFound(ctx, found.episodes)
		}
		if err != nil {
			serverError(w, r, err)
			return
		}
	}
	writeJSON(w, 200, map[string]any{"titles": titles, "episodes": episodes, "why": found.why, "corrected": found.corrected})
}

// foundTitles is what a query found: ids, why each title was found where its name does not
// say it, and the query as it was read ("" when as typed).
type foundTitles struct {
	titles, episodes []string
	why              map[string]foundBy
	corrected        string
}

// find answers the ids of the titles and of the episodes a folded query fits.
func (ix *titleIndex) find(q string) foundTitles {
	out := foundTitles{why: map[string]foundBy{}}
	asked := search.Ask(q)
	words := asked.Words
	hits := ix.titles.Search(words, searchTitles, nil)
	if len(hits) == 0 && words != q {
		words, asked = q, search.Asked{} // (it was no season after all)
		hits = ix.titles.Search(words, searchTitles, nil)
	}
	for _, h := range hits {
		id := ix.titles.ID(h)
		out.titles = append(out.titles, id)
		if by := whyNames[h.Why]; by != "" && ix.titles.Found(h) != "" {
			out.why[id] = foundBy{By: by, Text: ix.titles.Found(h)}
		}
	}
	if len(hits) > 0 && (asked.Season > 0 || asked.Episode > 0) {
		for _, id := range out.titles {
			for _, e := range ix.shows[id] {
				if (asked.Season == 0 || e.Season == asked.Season) && (asked.Episode == 0 || e.Episode == asked.Episode) && len(out.episodes) < searchSeason {
					out.episodes = append(out.episodes, e.ID)
				}
			}
			if len(out.episodes) > 0 {
				break // of the best title that has it
			}
		}
		// (No episode, when it is not here: another one is no answer.)
		out.corrected = ix.titles.Corrected(q, hits[0])
		return out
	}
	eps := ix.episodes.Search(words, searchEpisodes, nil)
	for _, h := range eps {
		// Only by its own name: a show's name finds the show, not each of its episodes.
		if h.Why == search.ByName {
			out.episodes = append(out.episodes, ix.episodes.ID(h))
		}
	}
	switch {
	case len(hits) > 0 && (len(out.episodes) == 0 || hits[0].Score >= eps[0].Score):
		out.corrected = ix.titles.Corrected(q, hits[0])
	case len(out.episodes) > 0:
		out.corrected = ix.episodes.Corrected(q, eps[0])
	}
	return out
}

// itemsFound reads the items as a list sends them (GET /v1/items), in the order of the ids.
func (s *Server) itemsFound(ctx context.Context, ids []string) ([]model.Item, error) {
	items, err := s.store.ItemsNamed(ctx, ids)
	if err != nil {
		return nil, err
	}
	if len(items) == 0 {
		return []model.Item{}, nil
	}
	sortTitles(items)
	s.fillSeriesRefs(ctx, items)
	s.fillWatchOrder(ctx, items)
	fillAvailability(items)
	s.attachUserData(ctx, items)
	s.fillAudioLanguages(ctx, items)
	return items, nil
}

// musicFound is what a query found of the music, best first, and the query as it was read
// ("" when as typed).
type musicFound struct {
	artists   []model.MusicArtist
	albums    []model.MusicAlbum
	songs     []model.MusicTrack
	corrected string
}

// findMusic looks for a folded query in the music, for a profile: the songs it plays most
// come before others that fit as well.
func (s *Server) findMusic(ctx context.Context, scope, q string) (*musicFound, error) {
	ix, err := s.musicIndex(ctx)
	if err != nil {
		return nil, err
	}
	out := &musicFound{}
	top := 0.0
	look := func(x *search.Index, limit int) ([]search.Hit, []string) {
		hits := x.Search(q, limit, nil)
		ids := make([]string, len(hits))
		for i, h := range hits {
			ids[i] = x.ID(h)
		}
		if len(hits) > 0 && hits[0].Score > top {
			top, out.corrected = hits[0].Score, x.Corrected(q, hits[0])
		}
		return hits, ids
	}
	hits, songs := look(ix.songs, searchMusicRead)
	_, albums := look(ix.albums, searchMusicOthers)
	_, artists := look(ix.artists, searchMusicOthers)
	if out.artists, err = s.store.MusicArtistsNamed(ctx, scope, artists); err != nil {
		return nil, err
	}
	if out.albums, err = s.store.MusicAlbumsNamed(ctx, scope, albums); err != nil {
		return nil, err
	}
	if out.songs, err = s.store.MusicTracksNamed(ctx, scope, songs); err != nil {
		return nil, err
	}
	score := make(map[string]float64, len(hits))
	for i, h := range hits {
		score[songs[i]] = h.Score
	}
	for _, t := range out.songs {
		score[t.ID] += min(0.12, 0.02*math.Log2(1+float64(t.PlayCount)))
	}
	slices.SortStableFunc(out.songs, func(a, b model.MusicTrack) int { return cmp.Compare(score[b.ID], score[a.ID]) })
	out.songs = upTo(out.songs, searchMusicSongs)
	return out, nil
}

// ---- the other names ----

// A title's other names are asked of TMDB once, a few titles at a time, and again after
// some months (a new season brings new ones).
const (
	otherNamesBatch  = 40
	otherNamesGap    = 300 * time.Millisecond
	otherNamesIdle   = 10 * time.Minute
	otherNamesStart  = 40 * time.Second
	otherNamesStand  = 120 * 24 * time.Hour
	otherNamesFailed = 24 * time.Hour
)

func (s *Server) startOtherNames(ctx context.Context) {
	safe.Work("search: other names", func() {
		wait := otherNamesStart // let the server finish starting
		for {
			select {
			case <-ctx.Done():
				return
			case <-time.After(wait):
			}
			n := 0
			_ = safe.Do("search: a batch of other names", nil, func() { n = s.askOtherNames(ctx) })
			wait = otherNamesIdle
			if n == otherNamesBatch {
				wait = time.Second
			}
		}
	})
}

// askOtherNames asks for one batch and says how many titles it asked about.
func (s *Server) askOtherNames(ctx context.Context) int {
	t := s.meta.TMDB()
	if t == nil || !t.HasKey() {
		return 0
	}
	return s.otherNamesFrom(ctx, t, otherNamesGap)
}

func (s *Server) otherNamesFrom(ctx context.Context, t *metadata.TMDB, gap time.Duration) int {
	now := time.Now()
	list, err := s.store.TitlesWithoutOtherNames(ctx, otherNamesBatch, now.Add(-otherNamesStand), now.Add(-otherNamesFailed))
	if err != nil {
		slog.Warn("search: list titles without other names", "err", err)
		return 0
	}
	ctx = metadata.Background(ctx)
	failed := 0
	for i, title := range list {
		if i > 0 {
			select {
			case <-ctx.Done():
				return i
			case <-time.After(gap):
			}
		}
		names, err := t.OtherNames(ctx, title.TMDB, title.Movie)
		if ctx.Err() != nil {
			return i
		}
		if err != nil {
			failed++
			slog.Debug("search: other names", "item", title.ID, "err", err)
		}
		if err := s.store.SaveOtherNames(ctx, title.ID, names, err != nil); err != nil {
			slog.Warn("search: save other names", "item", title.ID, "err", err)
			return i // (the database: the next batch tries again)
		}
	}
	if len(list) > 0 {
		slog.Info("search: other names asked for", "titles", len(list), "failed", failed)
	}
	return len(list)
}
