package metadata

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/netguard"
)

// TMDB is the themoviedb.org v3 provider. Movies and series; TVDB ids from Sonarr are
// resolved through /find so TheTVDB itself is never called.
type TMDB struct {
	mu     sync.RWMutex
	key    string // read through apiKey(); SetKey swaps it while the server runs
	base   string
	images string
	client *http.Client
	lim    *limiter
}

const (
	tmdbBase      = "https://api.themoviedb.org/3"
	tmdbImageBase = "https://image.tmdb.org/t/p/"
)

// NewTMDB returns a provider for the given API key (a v3 key, or a v4 read token
// starting with "eyJ").
func NewTMDB(key string) *TMDB {
	return &TMDB{
		key:    strings.TrimSpace(key),
		base:   tmdbBase,
		images: tmdbImageBase,
		client: &http.Client{Timeout: 20 * time.Second},
		// TMDB allows "somewhere in the 40 requests per second range" (its rate-limiting
		// page; the old 40 per 10 s ended in 2019): half of that, Background work at most
		// 5 a second and never into the last 10.
		lim: newLimiter(20, time.Second).withBehind(5, time.Second, 10),
	}
}

// NewTMDBAt is NewTMDB talking to another address (a test server).
func NewTMDBAt(key, base string) *TMDB {
	t := NewTMDB(key)
	t.base = strings.TrimRight(base, "/")
	t.lim = newLimiter(1000, time.Second)
	return t
}

// NewTMDBThrough is NewTMDBAt with every request made through rt (a test that watches
// them: which lane each call went in is on its request's context).
func NewTMDBThrough(key, base string, rt http.RoundTripper) *TMDB {
	t := NewTMDBAt(key, base)
	t.client = &http.Client{Timeout: 20 * time.Second, Transport: rt}
	return t
}

func (t *TMDB) Name() string { return "tmdb" }

func (t *TMDB) apiKey() string {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.key
}

// HasKey reports whether a TMDB key is set (without one, TMDB lookups and Discover are off).
func (t *TMDB) HasKey() bool { return t != nil && t.apiKey() != "" }

// SetKey replaces the key (setup wizard / settings); "" turns TMDB off.
func (t *TMDB) SetKey(k string) {
	t.mu.Lock()
	t.key = strings.TrimSpace(k)
	t.mu.Unlock()
}

func (t *TMDB) get(ctx context.Context, path string, q url.Values, out any) error {
	if q == nil {
		q = url.Values{}
	}
	headers := map[string]string{}
	key := t.apiKey()
	if strings.HasPrefix(key, "eyJ") {
		headers["Authorization"] = "Bearer " + key
	} else {
		q.Set("api_key", key)
	}
	err := getJSON(ctx, t.client, t.lim, http.MethodGet, t.base+path+"?"+q.Encode(), headers, nil, out)
	if err != nil && key != "" {
		// Transport errors quote the URL; the key must never leave the server (logs or API).
		// An answer keeps its status: "there is no such season" is one, not a failure.
		if he, ok := err.(*httpError); ok {
			return &httpError{Status: he.Status, Body: strings.ReplaceAll(he.Body, key, "***")}
		}
		return errors.New(strings.ReplaceAll(err.Error(), key, "***"))
	}
	return err
}

// Get performs an authenticated TMDB v3 request (for callers outside matching, such as Discover).
func (t *TMDB) Get(ctx context.Context, path string, q url.Values, out any) error {
	return t.get(ctx, path, q, out)
}

// ImageURL builds a TMDB image URL ("w342", "w780", "original") or "" for no path.
func (t *TMDB) ImageURL(size, path string) string { return t.image(size, path) }

func (t *TMDB) image(size, path string) string {
	if path == "" {
		return ""
	}
	return t.images + size + path
}

// tmdbPicturePath is a picture's path as TMDB names them ("/kqjL17yufvn9OVLyXYpvtyrFfak.jpg"):
// one name, no folders, nothing that could make the address another.
var tmdbPicturePath = regexp.MustCompile(`^/[A-Za-z0-9_-]{1,64}\.(?:jpg|jpeg|png|webp)$`)

// ErrNotAPicturePath: a path that is not one of TMDB's pictures' was not asked for.
var ErrNotAPicturePath = errors.New("not a TMDB picture's path")

// Picture reads one of TMDB's pictures (path as TMDB names it, at size: "w780",
// "original"), at most max bytes, for a server that keeps its own copy (Discover's
// vertical banner): from TMDB's picture servers, which the API's rate limit does not
// cover, following no redirect off the public internet.
func (t *TMDB) Picture(ctx context.Context, size, path string, max int64) ([]byte, error) {
	if !tmdbPicturePath.MatchString(path) || (size != "original" && !tmdbPictureSize.MatchString(size)) {
		return nil, ErrNotAPicturePath
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, t.image(size, path), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent)
	c := *t.client
	c.CheckRedirect = netguard.CheckRedirect
	resp, err := c.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusOK:
	case http.StatusNotFound, http.StatusForbidden, http.StatusGone:
		return nil, fmt.Errorf("%w (status %d)", errImageGone, resp.StatusCode)
	default:
		return nil, fmt.Errorf("status %d", resp.StatusCode)
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, max+1))
	if err != nil {
		return nil, err
	}
	if int64(len(data)) > max {
		return nil, fmt.Errorf("larger than %d MB", max>>20)
	}
	return data, nil
}

var tmdbPictureSize = regexp.MustCompile(`^[wh][0-9]{2,4}$`)

// ---- wire types ----

type tmdbGenre struct {
	Name string `json:"name"`
}

type tmdbCompany struct {
	Name string `json:"name"`
}

type tmdbExternalIDs struct {
	IMDB string `json:"imdb_id"`
	TVDB int    `json:"tvdb_id"`
}

type tmdbImage struct {
	FilePath string  `json:"file_path"`
	Lang     string  `json:"iso_639_1"`
	Votes    float64 `json:"vote_average"`
	Width    int     `json:"width"`
}

type tmdbImages struct {
	Logos     []tmdbImage `json:"logos"`
	Posters   []tmdbImage `json:"posters"`
	Backdrops []tmdbImage `json:"backdrops"`
}

type tmdbMovie struct {
	ID            int              `json:"id"`
	Title         string           `json:"title"`
	OriginalTitle string           `json:"original_title"`
	Overview      string           `json:"overview"`
	Tagline       string           `json:"tagline"`
	ReleaseDate   string           `json:"release_date"`
	Status        string           `json:"status"`
	VoteAverage   float64          `json:"vote_average"`
	VoteCount     int              `json:"vote_count"`
	PosterPath    string           `json:"poster_path"`
	BackdropPath  string           `json:"backdrop_path"`
	Genres        []tmdbGenre      `json:"genres"`
	Companies     []tmdbCompany    `json:"production_companies"`
	ExternalIDs   *tmdbExternalIDs `json:"external_ids"`
	Images        *tmdbImages      `json:"images"`
	ReleaseDates  *struct {
		Results []struct {
			Country  string `json:"iso_3166_1"`
			Releases []struct {
				Certification string `json:"certification"`
			} `json:"release_dates"`
		} `json:"results"`
	} `json:"release_dates"`
}

type tmdbTV struct {
	ID           int           `json:"id"`
	Name         string        `json:"name"`
	OriginalName string        `json:"original_name"`
	Overview     string        `json:"overview"`
	Tagline      string        `json:"tagline"`
	FirstAirDate string        `json:"first_air_date"`
	Status       string        `json:"status"`
	VoteAverage  float64       `json:"vote_average"`
	VoteCount    int           `json:"vote_count"`
	PosterPath   string        `json:"poster_path"`
	BackdropPath string        `json:"backdrop_path"`
	Genres       []tmdbGenre   `json:"genres"`
	Networks     []tmdbCompany `json:"networks"`
	Companies    []tmdbCompany `json:"production_companies"`
	NumEpisodes  int           `json:"number_of_episodes"`
	Seasons      []struct {
		SeasonNumber int    `json:"season_number"`
		EpisodeCount int    `json:"episode_count"`
		PosterPath   string `json:"poster_path"`
	} `json:"seasons"`
	ExternalIDs    *tmdbExternalIDs `json:"external_ids"`
	Images         *tmdbImages      `json:"images"`
	ContentRatings *struct {
		Results []struct {
			Country     string   `json:"iso_3166_1"`
			Rating      string   `json:"rating"`
			Descriptors []string `json:"descriptors"`
		} `json:"results"`
	} `json:"content_ratings"`
}

type tmdbSeason struct {
	SeasonNumber int    `json:"season_number"`
	PosterPath   string `json:"poster_path"`
	Episodes     []struct {
		EpisodeNumber int    `json:"episode_number"`
		SeasonNumber  int    `json:"season_number"`
		Name          string `json:"name"`
		Overview      string `json:"overview"`
		AirDate       string `json:"air_date"`
		StillPath     string `json:"still_path"`
	} `json:"episodes"`
}

type tmdbSearchMovie struct {
	Results []struct {
		ID            int    `json:"id"`
		Title         string `json:"title"`
		OriginalTitle string `json:"original_title"`
		ReleaseDate   string `json:"release_date"`
		Overview      string `json:"overview"`
		PosterPath    string `json:"poster_path"`
	} `json:"results"`
}

type tmdbSearchTV struct {
	Results []struct {
		ID           int    `json:"id"`
		Name         string `json:"name"`
		OriginalName string `json:"original_name"`
		FirstAirDate string `json:"first_air_date"`
		Overview     string `json:"overview"`
		PosterPath   string `json:"poster_path"`
	} `json:"results"`
}

type tmdbFind struct {
	MovieResults []struct {
		ID int `json:"id"`
	} `json:"movie_results"`
	TVResults []struct {
		ID int `json:"id"`
	} `json:"tv_results"`
}

// ---- conversion (pure; unit tested from fixtures) ----

func (t *TMDB) movieResult(m *tmdbMovie) *Result {
	r := &Result{
		Provider:        "tmdb",
		ID:              strconv.Itoa(m.ID),
		Title:           m.Title,
		OriginalTitle:   m.OriginalTitle,
		Year:            dateYear(m.ReleaseDate),
		Overview:        strings.TrimSpace(m.Overview),
		Tagline:         strings.TrimSpace(m.Tagline),
		CommunityRating: round1(m.VoteAverage),
		RatingCount:     m.VoteCount,
		Premiered:       m.ReleaseDate,
		Status:          m.Status,
		ProviderIDs:     map[string]string{"tmdb": strconv.Itoa(m.ID)},
		Images:          map[string]string{},
	}
	for _, g := range m.Genres {
		r.Genres = append(r.Genres, g.Name)
	}
	if len(m.Companies) > 0 {
		r.Studio = m.Companies[0].Name
	}
	if m.ExternalIDs != nil && m.ExternalIDs.IMDB != "" {
		r.ProviderIDs["imdb"] = m.ExternalIDs.IMDB
	}
	if m.ReleaseDates != nil {
		for _, rd := range m.ReleaseDates.Results {
			if rd.Country != "US" {
				continue
			}
			for _, rel := range rd.Releases {
				if rel.Certification != "" {
					r.OfficialRating = rel.Certification
					break
				}
			}
		}
	}
	t.setImages(r, m.PosterPath, m.BackdropPath, m.Images)
	return r
}

func (t *TMDB) tvResult(s *tmdbTV) *Result {
	r := &Result{
		Provider:        "tmdb",
		ID:              strconv.Itoa(s.ID),
		Title:           s.Name,
		OriginalTitle:   s.OriginalName,
		Year:            dateYear(s.FirstAirDate),
		Overview:        strings.TrimSpace(s.Overview),
		Tagline:         strings.TrimSpace(s.Tagline),
		CommunityRating: round1(s.VoteAverage),
		RatingCount:     s.VoteCount,
		Premiered:       s.FirstAirDate,
		Status:          tmdbStatus(s.Status),
		ProviderIDs:     map[string]string{"tmdb": strconv.Itoa(s.ID)},
		Images:          map[string]string{},
		EpisodeCount:    s.NumEpisodes,
	}
	for _, g := range s.Genres {
		r.Genres = append(r.Genres, g.Name)
	}
	if len(s.Networks) > 0 {
		r.Studio = s.Networks[0].Name
	} else if len(s.Companies) > 0 {
		r.Studio = s.Companies[0].Name
	}
	if s.ExternalIDs != nil {
		if s.ExternalIDs.IMDB != "" {
			r.ProviderIDs["imdb"] = s.ExternalIDs.IMDB
		}
		if s.ExternalIDs.TVDB != 0 {
			r.ProviderIDs["tvdb"] = strconv.Itoa(s.ExternalIDs.TVDB)
		}
	}
	if s.ContentRatings != nil {
		for _, cr := range s.ContentRatings.Results {
			if cr.Country == "US" && cr.Rating != "" {
				r.OfficialRating = cr.Rating
				r.Advisories = tmdbAdvisories(cr.Descriptors)
				break
			}
		}
		if r.OfficialRating == "" && len(s.ContentRatings.Results) > 0 {
			r.OfficialRating = s.ContentRatings.Results[0].Rating
		}
	}
	for _, se := range s.Seasons {
		r.Seasons = append(r.Seasons, SeasonInfo{Number: se.SeasonNumber, EpisodeCount: se.EpisodeCount, Poster: t.image("w780", se.PosterPath)})
	}
	t.setImages(r, s.PosterPath, s.BackdropPath, s.Images)
	return r
}

func (t *TMDB) seasonResult(s *tmdbSeason) *Season {
	out := &Season{Number: s.SeasonNumber, Poster: t.image("w780", s.PosterPath)}
	for _, e := range s.Episodes {
		out.Episodes = append(out.Episodes, EpisodeResult{
			Season:   e.SeasonNumber,
			Episode:  e.EpisodeNumber,
			Title:    strings.TrimSpace(e.Name),
			Overview: strings.TrimSpace(e.Overview),
			AirDate:  e.AirDate,
			Thumb:    t.image("w780", e.StillPath),
		})
	}
	return out
}

// logoSize is TMDB's rendition of a logo that is kept: a title page draws one up to 1000 px
// across (a phone's, seven tenths of its width), and w500 was drawn soft. Not the original,
// which can be 12 MB.
const logoSize = "w780"

func (t *TMDB) setImages(r *Result, poster, backdrop string, imgs *tmdbImages) {
	// Full-size originals: the phone crops the backdrop into a banner taller than it is
	// wide and shows the poster across the whole screen, so a 1280 px backdrop or a
	// 780 px poster gets stretched to mush. The server resizes to what each view asks
	// for and caches the variants, so only the stored file grows.
	//
	// Each kind is a list, best first: the rest are tried when the first is gone from
	// TMDB's servers (Result.Fallbacks).
	posters := []string{poster}
	var backdrops, heroes, logos []string
	if imgs != nil {
		// Textless art where the client draws the logo over the picture: the banner on
		// title pages and the Home hero. TMDB marks textless renditions with no language
		// and sorts each list by votes, so the first language-less one is the best.
		backdrops = bannerFirst(imgs.Backdrops)
		heroes = textlessPaths(imgs.Posters)
		for _, p := range imgs.Posters {
			if !strings.HasSuffix(strings.ToLower(p.FilePath), ".svg") {
				posters = append(posters, p.FilePath)
			}
		}
		// Prefer an English (or language-less) logo; TMDB sorts by votes already.
		for _, pass := range []string{"en", "", "*"} {
			for _, l := range imgs.Logos {
				if pass == "*" || l.Lang == pass || (pass == "" && Textless(l.Lang)) {
					if !strings.HasSuffix(strings.ToLower(l.FilePath), ".svg") {
						logos = append(logos, l.FilePath)
					}
				}
			}
		}
	}
	backdrops = append(backdrops, backdrop)
	sized := func(size string, paths []string) []string {
		out := make([]string, 0, len(paths))
		for _, p := range paths {
			out = append(out, t.image(size, p))
		}
		return out
	}
	r.setImage("poster", sized("original", posters)...)
	r.setImage("backdrop", sized("original", backdrops)...)
	r.setImage("hero", sized("original", heroes)...)
	r.setImage("logo", sized(logoSize, logos)...)
}

// BannerWidth is how wide a backdrop should be to be a title's banner: the title pages and
// Home draw it up to the whole width of a window, on a monitor that is 2560 or 3440 px.
const BannerWidth = 2500

// BannerPick says which of a title's textless backdrops is its banner, by their widths
// (TMDB's order: best voted first; 0 = unknown): the first that is wide enough among the
// best few, else the first of 1080p, else the best voted. The best voted alone was 1920 px
// or less for 41 of a library's 89 titles, stretched soft, where 30 of those had a 4K one
// a place or two below it (2026-12-29). Only the best few: further down are pictures
// hardly anybody voted for.
func BannerPick(widths []int) int {
	few := widths[:min(len(widths), 6)]
	for _, least := range []int{BannerWidth, 1900} {
		for i, w := range few {
			if w >= least {
				return i
			}
		}
	}
	return 0
}

// bannerFirst is textlessPaths with the banner (BannerPick) in front of the rest.
func bannerFirst(list []tmdbImage) []string {
	paths := textlessPaths(list)
	width := map[string]int{}
	for _, im := range list {
		width[im.FilePath] = im.Width
	}
	widths := make([]int, len(paths))
	for i, p := range paths {
		widths[i] = width[p]
	}
	if at := BannerPick(widths); at > 0 {
		pick := paths[at]
		paths = append([]string{pick}, slices.Delete(paths, at, at+1)...)
	}
	return paths
}

// textlessPaths are the images of a list with no words on them (no language), best first.
func textlessPaths(list []tmdbImage) []string {
	var out []string
	for _, im := range list {
		if Textless(im.Lang) && !strings.HasSuffix(strings.ToLower(im.FilePath), ".svg") {
			out = append(out, im.FilePath)
		}
	}
	return out
}

// Textless reports an image language that is TMDB's mark of a picture with no words on
// it: none, or "xx" ("No Language"), which TMDB has been sending for some since 2025
// where it sent none before; such a picture was passed over as one with a title on it.
func Textless(lang string) bool { return lang == "" || strings.EqualFold(lang, "xx") }

func tmdbStatus(s string) string {
	switch s {
	case "Returning Series", "In Production", "Pilot":
		return "Continuing"
	case "Ended", "Canceled":
		return "Ended"
	case "Planned":
		return "Upcoming"
	}
	return s
}

func round1(f float64) float64 {
	return float64(int(f*10+0.5)) / 10
}

// ---- Provider ----

func (t *TMDB) Match(ctx context.Context, item *model.Item, hints Hints) (*Result, error) {
	if !t.HasKey() {
		return nil, nil
	}
	isMovie := item.Type == model.TypeMovie
	id := 0
	if v, ok := item.ProviderIDs["tmdb"]; ok && model.ProviderIDValid("tmdb", v) {
		// Only an id of TMDB's shape: a negative one was looked up as it was, answered
		// 404, and the title ended as "no match" without a search.
		id, _ = strconv.Atoi(v)
	}
	if id == 0 {
		for _, src := range []struct{ provider, source string }{{"tvdb", "tvdb_id"}, {"imdb", "imdb_id"}} {
			v, ok := item.ProviderIDs[src.provider]
			if !ok || v == "" {
				continue
			}
			var f tmdbFind
			if err := t.get(ctx, "/find/"+url.PathEscape(v), url.Values{"external_source": {src.source}}, &f); err != nil {
				if isNotFound(err) {
					continue
				}
				return nil, err
			}
			if isMovie && len(f.MovieResults) > 0 {
				id = f.MovieResults[0].ID
			} else if !isMovie && len(f.TVResults) > 0 {
				id = f.TVResults[0].ID
			}
			if id != 0 {
				break
			}
		}
	}
	if id == 0 {
		var err error
		id, err = t.search(ctx, item, isMovie)
		if err != nil || id == 0 {
			return nil, err
		}
	}
	if isMovie {
		var m tmdbMovie
		if err := t.get(ctx, "/movie/"+strconv.Itoa(id), url.Values{"append_to_response": {"external_ids,images,release_dates"}, "include_image_language": {"en,null"}}, &m); err != nil {
			if isNotFound(err) {
				return nil, nil
			}
			return nil, err
		}
		return t.movieResult(&m), nil
	}
	var s tmdbTV
	if err := t.get(ctx, "/tv/"+strconv.Itoa(id), url.Values{"append_to_response": {"external_ids,images,content_ratings"}, "include_image_language": {"en,null"}}, &s); err != nil {
		if isNotFound(err) {
			return nil, nil
		}
		return nil, err
	}
	return t.tvResult(&s), nil
}

func (t *TMDB) search(ctx context.Context, item *model.Item, isMovie bool) (int, error) {
	q := url.Values{"query": {item.Title}, "include_adult": {"false"}}
	if isMovie {
		if item.Year != nil {
			q.Set("year", strconv.Itoa(*item.Year))
		}
		var res tmdbSearchMovie
		if err := t.get(ctx, "/search/movie", q, &res); err != nil {
			return 0, err
		}
		if len(res.Results) == 0 && item.Year != nil {
			q.Del("year")
			if err := t.get(ctx, "/search/movie", q, &res); err != nil {
				return 0, err
			}
		}
		cands := make([]candidate, len(res.Results))
		ids := make([]int, len(res.Results))
		for i, r := range res.Results {
			cands[i] = candidate{names: []string{r.Title, r.OriginalTitle}, year: dateYear(r.ReleaseDate)}
			ids[i] = r.ID
		}
		if i := pickBest(item.Title, item.Year, cands, movieYearGap); i >= 0 {
			return res.Results[i].ID, nil
		}
		if t.addAltTitles(ctx, "movie", ids, cands) {
			if i := pickBest(item.Title, item.Year, cands, movieYearGap); i >= 0 {
				return res.Results[i].ID, nil
			}
		}
		return 0, nil
	}
	if item.Year != nil {
		q.Set("first_air_date_year", strconv.Itoa(*item.Year))
	}
	var res tmdbSearchTV
	if err := t.get(ctx, "/search/tv", q, &res); err != nil {
		return 0, err
	}
	if len(res.Results) == 0 && item.Year != nil {
		q.Del("first_air_date_year")
		if err := t.get(ctx, "/search/tv", q, &res); err != nil {
			return 0, err
		}
	}
	cands := make([]candidate, len(res.Results))
	ids := make([]int, len(res.Results))
	for i, r := range res.Results {
		cands[i] = candidate{names: []string{r.Name, r.OriginalName}, year: dateYear(r.FirstAirDate)}
		ids[i] = r.ID
	}
	if i := pickBest(item.Title, item.Year, cands, 0); i >= 0 {
		return res.Results[i].ID, nil
	}
	if t.addAltTitles(ctx, "tv", ids, cands) {
		if i := pickBest(item.Title, item.Year, cands, 0); i >= 0 {
			return res.Results[i].ID, nil
		}
	}
	return 0, nil
}

// movieYearGap: a movie match more than this many years from the folder's year is
// another film (a remake, a sequel with the same name), not this one.
const movieYearGap = 2

// addAltTitles adds TMDB's alternative titles of the first few search results to their
// names, for a folder named after a release title the main title lacks: TMDB finds
// "Pokemon - The Power of One" (1999) as "Pokémon the Movie 2000", whose US/UK title is
// "Pokémon the Movie 2000: The Power of One". False when there was nothing to add.
func (t *TMDB) addAltTitles(ctx context.Context, kind string, ids []int, cands []candidate) bool {
	type altTitle struct {
		Title string `json:"title"`
	}
	added := false
	for i := range cands {
		if i >= 3 {
			break
		}
		var alt struct {
			Titles  []altTitle `json:"titles"`  // movies
			Results []altTitle `json:"results"` // tv
		}
		if err := t.get(ctx, fmt.Sprintf("/%s/%d/alternative_titles", kind, ids[i]), nil, &alt); err != nil {
			continue
		}
		for _, a := range append(alt.Titles, alt.Results...) {
			if a.Title != "" {
				cands[i].names = append(cands[i].names, a.Title)
				added = true
			}
		}
	}
	return added
}

func (t *TMDB) Episodes(ctx context.Context, series *Result, season int) (*Season, error) {
	if !t.HasKey() || series == nil || series.Provider != "tmdb" {
		return nil, nil
	}
	var s tmdbSeason
	if err := t.get(ctx, fmt.Sprintf("/tv/%s/season/%d", series.ID, season), nil, &s); err != nil {
		if isNotFound(err) {
			return nil, nil
		}
		return nil, err
	}
	return t.seasonResult(&s), nil
}

// tmdbAdvisories maps TMDB's content-rating descriptors (the TV Parental Guidelines'
// D / L / S / V letters, or words) onto the same vocabulary AniList's tags use.
func tmdbAdvisories(descriptors []string) []string {
	seen := map[string]bool{}
	for _, d := range descriptors {
		switch strings.ToLower(strings.TrimSpace(d)) {
		case "s", "sexual content", "sex", "sexual situations":
			seen["Sexual Content"] = true
		case "nudity":
			seen["Nudity"] = true
		case "l", "language", "profanity", "coarse language", "strong language":
			seen["Profanity"] = true
		case "v", "violence", "fv":
			seen["Violence"] = true
		case "graphic violence", "gore":
			seen["Graphic Violence"] = true
		case "drugs", "drug use", "alcohol", "substance abuse", "drug/alcohol use":
			seen["Drug/Alcohol Use"] = true
		case "suicide", "self-harm":
			seen["Suicide/Self-Harm"] = true
		case "horror", "frightening scenes":
			seen["Horror"] = true
		case "d", "suggestive dialogue":
			seen["Sexual Content"] = true
		}
	}
	var out []string
	for _, k := range AdvisoryOrder {
		if seen[k] {
			out = append(out, k)
		}
	}
	return out
}

// PictureGone says a picture read by Picture is not there any more (404, 403, 410).
func PictureGone(err error) bool { return errors.Is(err, errImageGone) }
