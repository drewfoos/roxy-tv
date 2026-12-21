// Package arr talks to Sonarr and Radarr (API v3) to add titles the household requests
// from Discover. The arr apps do the searching and downloading; Roxy only adds the
// series or movie, monitored, with a search kicked off. The settings: one server each,
// a root folder and quality profile for new requests, separate ones for anime series,
// optional tags, and Radarr's minimum availability. The calls use the v3 API; Test
// connection in the app checks them against a live server.
package arr

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// Config is what the admin saves for one arr server.
type Config struct {
	URL    string `json:"url"`    // http://sonarr:8989, with any URL base included
	APIKey string `json:"apiKey"` // Settings → General → Security in the arr app
	// Defaults for new requests; ids and paths as the arr app reports them.
	RootFolder       string `json:"rootFolder"`
	QualityProfileID int    `json:"qualityProfileId"`
	// Used instead of the above when the title is anime (TMDB: Animation + Japan): Sonarr
	// for series, Radarr for films (an "Anime Movies" folder, say).
	AnimeRootFolder       string `json:"animeRootFolder,omitempty"`
	AnimeQualityProfileID int    `json:"animeQualityProfileId,omitempty"`
	// Sonarr only: the profile for older anime (first aired before OldAnimeBefore and
	// ended), which often exists only as DVD / 480p rips that an HD profile rejects. A
	// long runner that started earlier but still airs (One Piece) keeps the anime profile:
	// its new episodes are HD. 0 = no special case.
	OldAnimeQualityProfileID int   `json:"oldAnimeQualityProfileId,omitempty"`
	Tags                     []int `json:"tags,omitempty"`
	AnimeTags                []int `json:"animeTags,omitempty"`
	// Sonarr only: the series type an anime request is added with, "standard" (default:
	// SxxEyy release names, which most groups and hand-tuned profiles expect) or "anime"
	// (absolute numbering, "Show - 05").
	AnimeSeriesType string `json:"animeSeriesType,omitempty"`
	SeasonFolders   *bool  `json:"seasonFolders,omitempty"` // Sonarr; default true
	// Radarr only: announced | inCinemas | released (default released).
	MinimumAvailability string `json:"minimumAvailability,omitempty"`
	SearchOnAdd         *bool  `json:"searchOnAdd,omitempty"` // default true
	ExternalURL         string `json:"externalUrl,omitempty"` // a public address for links, optional
}

// Clone returns a copy that shares nothing with c: the pointer and slice fields are
// copied too. A plain copy shares them, so decoding JSON into the copy (the settings
// PUT does) wrote through to the live settings even when the update was then refused.
func (c Config) Clone() Config {
	if c.SeasonFolders != nil {
		v := *c.SeasonFolders
		c.SeasonFolders = &v
	}
	if c.SearchOnAdd != nil {
		v := *c.SearchOnAdd
		c.SearchOnAdd = &v
	}
	c.Tags = append([]int(nil), c.Tags...)
	c.AnimeTags = append([]int(nil), c.AnimeTags...)
	return c
}

func (c Config) Configured() bool {
	return strings.TrimSpace(c.URL) != "" && strings.TrimSpace(c.APIKey) != ""
}

// ReadyForRequests: connected, and a root folder and quality profile chosen in the
// settings. An address and key alone (from the environment, say) do not turn requests
// on: without the choices a request would land in whatever folder and profile come first.
func (c Config) ReadyForRequests() bool {
	return c.Configured() && strings.TrimSpace(c.RootFolder) != "" && c.QualityProfileID > 0
}

func (c Config) seasonFolders() bool { return c.SeasonFolders == nil || *c.SeasonFolders }
func (c Config) searchOnAdd() bool   { return c.SearchOnAdd == nil || *c.SearchOnAdd }

// OldAnimeBefore: a series first aired before this year (and ended) counts as older anime.
const OldAnimeBefore = 2010

// ErrManagedByHand: Sonarr already has the series and it is unmonitored, so someone
// keeps it by hand (subtitles only, a few episodes). A request must not turn on
// downloads for the whole thing (a long runner would pull in a thousand episodes).
var ErrManagedByHand = errors.New("already in Sonarr and not monitored there (kept by hand); an admin can turn it on in Sonarr")

// animeSeriesType is Sonarr's seriesType for an anime request: "standard" unless the
// admin chose "anime".
func (c Config) animeSeriesType() string {
	if strings.EqualFold(strings.TrimSpace(c.AnimeSeriesType), "anime") {
		return "anime"
	}
	return "standard"
}

// Client is one arr instance.
type Client struct {
	Name string // "sonarr" | "radarr"
	cfg  Config
	http *http.Client
	// packFinder, when set, is asked first for each season about to be searched; true
	// means it found (and Sonarr took) a season pack, so that season needs no search.
	packFinder func(ctx context.Context, seriesID, season int) bool
}

// SetPackFinder installs the season-pack finder (see packs.go). Set before use.
func (c *Client) SetPackFinder(f func(ctx context.Context, seriesID, season int) bool) {
	if c != nil {
		c.packFinder = f
	}
}

// searchTimeout bounds a background search pass (the pack finder's indexer searches
// included).
const searchTimeout = 10 * time.Minute

// New returns a client, or nil when the config is incomplete.
func New(name string, cfg Config) *Client {
	if !cfg.Configured() {
		return nil
	}
	cfg = cfg.Clone()
	cfg.URL = strings.TrimRight(strings.TrimSpace(cfg.URL), "/")
	cfg.APIKey = strings.TrimSpace(cfg.APIKey)
	return &Client{Name: name, cfg: cfg, http: noRedirects(30 * time.Second)}
}

// maxReply bounds one reply from Sonarr / Radarr (a variable so a test can lower it).
// Pokemon's episode list is 1.4 MB and a busy show's history 1.6 MB; an interactive
// search of a popular season returns several megabytes.
var maxReply int64 = 64 << 20

func (c *Client) do(ctx context.Context, method, path string, q url.Values, body any, out any) error {
	var rdr io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		rdr = bytes.NewReader(b)
	}
	u := c.cfg.URL + "/api/v3" + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, method, u, rdr)
	if err != nil {
		return &Error{App: c.Name, Kind: KindAway, text: err.Error(), err: err} // an address that is not one
	}
	req.Header.Set("X-Api-Key", c.cfg.APIKey)
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := c.http.Do(req)
	if err != nil {
		if errors.Is(err, context.DeadlineExceeded) || strings.Contains(err.Error(), "deadline exceeded") {
			return &Error{App: c.Name, Kind: KindAway, err: err,
				text: fmt.Sprintf("%s at %s did not answer (check the address, and that Roxy Server can reach it)", c.Name, c.cfg.URL)}
		}
		return &Error{App: c.Name, Kind: KindAway, err: err, text: fmt.Sprintf("%s: %v", c.Name, err)}
	}
	defer resp.Body.Close()
	// One byte past the limit shows a reply that does not fit. A reply cut short used to
	// be handed to the JSON decoder ("unexpected end of JSON input"): a long show's
	// episode list or history, or a big search result, is well over a megabyte.
	data, err := io.ReadAll(io.LimitReader(resp.Body, maxReply+1))
	if err != nil {
		return &Error{App: c.Name, Kind: KindAway, err: err, text: fmt.Sprintf("%s: reading the reply to %s %s: %v", c.Name, method, path, err)}
	}
	if int64(len(data)) > maxReply {
		return &Error{App: c.Name, Kind: KindUnreadable, text: fmt.Sprintf("%s: the reply to %s %s is larger than %d MB", c.Name, method, path, maxReply>>20)}
	}
	if resp.StatusCode == 401 {
		return &Error{App: c.Name, Kind: KindKey, Status: 401, text: fmt.Sprintf("%s: the API key was rejected", c.Name)}
	}
	if resp.StatusCode >= 300 {
		msg := arrMessage(data)
		return &Error{App: c.Name, Kind: KindRefused, Status: resp.StatusCode, Message: msg,
			text: fmt.Sprintf("%s: HTTP %d %s %s: %s", c.Name, resp.StatusCode, method, path, msg)}
	}
	if out != nil && len(data) > 0 {
		if err := json.Unmarshal(data, out); err != nil {
			return &Error{App: c.Name, Kind: KindUnreadable, err: err, text: err.Error()}
		}
	}
	return nil
}

// NamedID is a root folder (Path), quality profile (ID, Name) or tag (ID, Label).
type NamedID struct {
	ID    int    `json:"id"`
	Name  string `json:"name,omitempty"`
	Label string `json:"label,omitempty"`
	Path  string `json:"path,omitempty"`
	// Roxy (root folders only): the Roxy library that reads this folder, and how sure:
	// "yes" (same path or inside it) or "maybe" (same folder name: likely the same disk
	// seen from another container). Empty: Roxy doesn't read it, so downloads saved here
	// would never show up.
	Roxy      string `json:"roxy,omitempty"`
	RoxyMatch string `json:"roxyMatch,omitempty"`
	// Free space on a root folder, bytes (0 when unknown).
	FreeSpace int64 `json:"freeSpace,omitempty"`
}

// Probe is what Test connection returns: proof the key works and the choices to offer.
type Probe struct {
	Version string `json:"version"`
	AppName string `json:"appName"`
	// Supported: a version Roxy is tested with; Note explains otherwise.
	Supported       bool      `json:"supported"`
	Note            string    `json:"note,omitempty"`
	RootFolders     []NamedID `json:"rootFolders"`
	QualityProfiles []NamedID `json:"qualityProfiles"`
	Tags            []NamedID `json:"tags"`
}

// Test checks the instance answers with our key and lists its root folders, quality
// profiles and tags so the admin can pick from dropdowns. A host that does not answer
// fails within a few seconds (the admin is waiting on a button).
func (c *Client) Test(ctx context.Context) (*Probe, error) {
	ctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	var st struct {
		Version string `json:"version"`
		AppName string `json:"appName"`
	}
	if err := c.do(ctx, http.MethodGet, "/system/status", nil, nil, &st); err != nil {
		return nil, err
	}
	p := &Probe{Version: st.Version, AppName: st.AppName}
	p.Supported, p.Note = CheckVersion(c.Name, st.Version)
	if err := c.do(ctx, http.MethodGet, "/rootfolder", nil, nil, &p.RootFolders); err != nil {
		return nil, err
	}
	if err := c.do(ctx, http.MethodGet, "/qualityprofile", nil, nil, &p.QualityProfiles); err != nil {
		return nil, err
	}
	_ = c.do(ctx, http.MethodGet, "/tag", nil, nil, &p.Tags) // tags are optional
	return p, nil
}

func (c *Client) rootAndProfile(ctx context.Context, anime bool) (string, int, []int, error) {
	root, profile, tags := c.cfg.RootFolder, c.cfg.QualityProfileID, c.cfg.Tags
	if anime {
		if c.cfg.AnimeRootFolder != "" {
			root = c.cfg.AnimeRootFolder
		}
		if c.cfg.AnimeQualityProfileID != 0 {
			profile = c.cfg.AnimeQualityProfileID
		}
		if len(c.cfg.AnimeTags) > 0 {
			tags = c.cfg.AnimeTags
		}
	}
	// Nothing saved yet: take the first the server reports (keeps env-only setups working).
	if root == "" || profile == 0 {
		p, err := c.Test(ctx)
		if err != nil {
			return "", 0, nil, err
		}
		if root == "" {
			if len(p.RootFolders) == 0 {
				return "", 0, nil, fmt.Errorf("%s has no root folders", c.Name)
			}
			root = p.RootFolders[0].Path
		}
		if profile == 0 {
			if len(p.QualityProfiles) == 0 {
				return "", 0, nil, fmt.Errorf("%s has no quality profiles", c.Name)
			}
			profile = p.QualityProfiles[0].ID
		}
	}
	if tags == nil {
		tags = []int{}
	}
	return root, profile, tags, nil
}

// MonitorEpisodes marks specific episodes of a Sonarr series monitored and searches for
// them (specials are asked for one at a time; Sonarr cannot search season 0 usefully).
// codes are "S0E5"-style; specials says how the asking side numbers the specials, when
// that is not Sonarr's numbering (see RenumberSpecials).
func (c *Client) MonitorEpisodes(ctx context.Context, seriesID int, codes []string, specials []EpisodeRef) error {
	if len(codes) == 0 {
		return nil
	}
	want := map[string]bool{}
	for _, code := range codes {
		want[strings.ToUpper(code)] = true
	}
	eps, err := c.Episodes(ctx, seriesID)
	if err != nil {
		return err
	}
	eps = RenumberSpecials(eps, specials)
	var ids []int
	for _, e := range eps {
		if want[fmt.Sprintf("S%dE%d", e.SeasonNumber, e.EpisodeNumber)] && !e.HasFile {
			ids = append(ids, e.ID)
		}
	}
	if len(ids) == 0 {
		return nil
	}
	if err := c.do(ctx, http.MethodPut, "/episode/monitor", nil, map[string]any{"episodeIds": ids, "monitored": true}, nil); err != nil {
		return err
	}
	if c.cfg.searchOnAdd() {
		_ = c.do(ctx, http.MethodPost, "/command", nil, map[string]any{"name": "EpisodeSearch", "episodeIds": ids}, nil)
	}
	return nil
}

// AddSeries adds a series to Sonarr by TVDB id (monitored, search on add; series type
// "anime" with the anime root / profile when asked). With seasons, only those are
// monitored and searched (per-season requests); empty means the whole series.
// episodes ("S0E5" codes, specials) are monitored and searched one by one; seasons [-1]
// means those episodes only, nothing else monitored. Returns the Sonarr series id. A series
// Sonarr already has gets the requested seasons monitored and a SeasonSearch for each
// instead of an error.
func (c *Client) AddSeries(ctx context.Context, tvdbID int, anime bool, seasons []int, episodes []string, specials []EpisodeRef) (int, error) {
	want := map[int]bool{}
	for _, n := range seasons {
		want[n] = true
	}
	// Only single episodes asked for: no season is monitored or searched whole (a request
	// for one special must not pull in every special).
	episodesOnly := want[-1]
	delete(want, -1)
	whole := len(want) == 0 && !episodesOnly
	var existing []map[string]any
	if err := c.do(ctx, http.MethodGet, "/series", url.Values{"tvdbId": {strconv.Itoa(tvdbID)}}, nil, &existing); err == nil {
		for _, s := range existing {
			id, _ := s["id"].(float64)
			if tv, _ := s["tvdbId"].(float64); int(tv) != tvdbID || id == 0 {
				continue
			}
			if m, _ := s["monitored"].(bool); !m {
				return 0, ErrManagedByHand
			}
			// Already there: monitor the asked-for seasons (all when none given) and search them.
			changed := false
			if ss, ok := s["seasons"].([]any); ok {
				for _, x := range ss {
					sm, ok := x.(map[string]any)
					if !ok {
						continue
					}
					n, _ := sm["seasonNumber"].(float64)
					if (whole && n != 0) || want[int(n)] {
						if m, _ := sm["monitored"].(bool); !m {
							sm["monitored"] = true
							changed = true
						}
					}
				}
			}
			s["monitored"] = true
			// Asked for the whole series: follow its new seasons too.
			if whole && s["monitorNewItems"] != "all" {
				s["monitorNewItems"] = "all"
				changed = true
			}
			if changed {
				if err := c.do(ctx, http.MethodPut, "/series/"+strconv.Itoa(int(id)), nil, s, nil); err != nil {
					return 0, err
				}
			}
			// In the background: the person asking gets an answer now, and the pack finder's
			// searches can take a minute.
			if c.cfg.searchOnAdd() && !episodesOnly {
				safe.Go("sonarr: season search", func() {
					sctx, cancel := context.WithTimeout(context.Background(), searchTimeout)
					defer cancel()
					c.searchSeasons(sctx, int(id), want)
				})
			}
			// Sonarr has the episodes already: monitor (and search) the asked-for ones now.
			if err := c.MonitorEpisodes(ctx, int(id), episodes, specials); err != nil {
				return 0, err
			}
			return int(id), nil
		}
	}
	var lookup []map[string]any
	if err := c.do(ctx, http.MethodGet, "/series/lookup", url.Values{"term": {"tvdb:" + strconv.Itoa(tvdbID)}}, nil, &lookup); err != nil {
		return 0, err
	}
	if len(lookup) == 0 {
		return 0, fmt.Errorf("sonarr: tvdb:%d not found", tvdbID)
	}
	root, profile, tags, err := c.rootAndProfile(ctx, anime)
	if err != nil {
		return 0, err
	}
	series := lookup[0]
	series["qualityProfileId"] = profile
	series["rootFolderPath"] = root
	series["monitored"] = true
	series["seasonFolder"] = c.cfg.seasonFolders()
	series["tags"] = tags
	if anime {
		series["seriesType"] = c.cfg.animeSeriesType()
		if c.cfg.OldAnimeQualityProfileID != 0 && olderSeries(series) {
			series["qualityProfileId"] = c.cfg.OldAnimeQualityProfileID
		}
	}
	if ss, ok := series["seasons"].([]any); ok {
		for _, x := range ss {
			if sm, ok := x.(map[string]any); ok {
				n, _ := sm["seasonNumber"].(float64)
				sm["monitored"] = (whole && n != 0) || want[int(n)]
			}
		}
	}
	// New seasons that start airing later are grabbed only for a whole-series request;
	// asking for Season 1 of an ongoing show must not pull in Season 4 next year. (The
	// lookup carries Sonarr's default, "all".) New episodes of a monitored season are
	// grabbed as they air either way.
	if whole {
		series["monitorNewItems"] = "all"
	} else {
		series["monitorNewItems"] = "none"
	}
	// No "monitor" option: Sonarr keeps the per-season flags set above. Sonarr's own
	// search on add is off: it searches episode by episode, which never matches a season
	// pack, so it grabs one stray episode and that file then blocks the pack as a
	// "downgrade". Season searches find the packs (and single episodes when there are none).
	series["addOptions"] = map[string]any{"searchForMissingEpisodes": false, "ignoreEpisodesWithFiles": true}
	var added struct {
		ID int `json:"id"`
	}
	if err := c.do(ctx, http.MethodPost, "/series", nil, series, &added); err != nil {
		return 0, err
	}
	if added.ID != 0 && (c.cfg.searchOnAdd() || len(episodes) > 0) {
		safe.Go("sonarr: search when ready", func() { c.searchWhenReady(added.ID, want, !episodesOnly, episodes, specials) })
	}
	return added.ID, nil
}

// How often, and for how long, a new series is checked for its episode list before the
// first search. readyPoll is atomic so tests can shorten it while an earlier test's
// background search is still reading it.
var (
	readyPoll    atomicDuration
	readyTimeout atomicDuration
)

func init() {
	readyPoll.Store(2 * time.Second)
	readyTimeout.Store(2 * time.Minute)
}

type atomicDuration struct{ v atomic.Int64 }

func (d *atomicDuration) Load() time.Duration   { return time.Duration(d.v.Load()) }
func (d *atomicDuration) Store(v time.Duration) { d.v.Store(int64(v)) }

// searchWhenReady waits until Sonarr has loaded a new series' episodes, then searches
// the seasons and monitors (and searches) the single episodes asked for. Sonarr adds the
// series first and fills in its episodes from TVDB a moment later; a search sent straight
// after the add runs against no episodes and finds nothing ("Series search completed. 0
// reports downloaded.", and no episode ever marked searched), and there is nothing yet to
// monitor one by one.
func (c *Client) searchWhenReady(seriesID int, want map[int]bool, seasons bool, episodes []string, specials []EpisodeRef) {
	ctx, cancel := context.WithTimeout(context.Background(), readyTimeout.Load())
	defer cancel()
wait:
	for { // safe: one series' wait for its episodes; a panic ends this search alone
		if eps, err := c.Episodes(ctx, seriesID); err == nil && len(eps) > 0 {
			break
		}
		select {
		case <-ctx.Done():
			slog.Warn("sonarr: episodes never loaded; searching anyway", "series", seriesID)
			ctx = context.Background()
			break wait
		case <-time.After(readyPoll.Load()):
		}
	}
	if c.cfg.searchOnAdd() && seasons {
		sctx, cancel := context.WithTimeout(context.Background(), searchTimeout)
		defer cancel()
		c.searchSeasons(sctx, seriesID, want)
	}
	// Their own time: the wait's context may have run out during the season searches
	// above (the pack finder's indexer searches take minutes), and the single episodes
	// were then never monitored.
	ectx, ecancel := context.WithTimeout(context.Background(), readyTimeout.Load())
	defer ecancel()
	if err := c.MonitorEpisodes(ectx, seriesID, episodes, specials); err != nil {
		slog.Warn("sonarr: monitor requested episodes", "series", seriesID, "err", err)
	}
}

// olderSeries: Sonarr's lookup says the series first aired before OldAnimeBefore and has ended.
func olderSeries(s map[string]any) bool {
	year, _ := s["year"].(float64)
	status, _ := s["status"].(string)
	return year > 0 && int(year) < OldAnimeBefore && strings.EqualFold(status, "ended")
}

// searchSeasons searches the asked-for seasons of a series, or the whole series (Sonarr's
// SeriesSearch, which goes season by season) when none were named. Best effort: the
// series is already added, and Sonarr's RSS still picks up new episodes.
func (c *Client) searchSeasons(ctx context.Context, seriesID int, want map[int]bool) {
	var seasons []int
	for n := range want {
		seasons = append(seasons, n)
	}
	if len(seasons) == 0 {
		if c.packFinder == nil {
			_ = c.do(ctx, http.MethodPost, "/command", nil, map[string]any{"name": "SeriesSearch", "seriesId": seriesID}, nil)
			return
		}
		// The whole series, season by season, so the pack finder can look at each.
		seen := map[int]bool{}
		if eps, err := c.Episodes(ctx, seriesID); err == nil {
			for _, e := range eps {
				if e.SeasonNumber > 0 && e.Monitored && !seen[e.SeasonNumber] {
					seen[e.SeasonNumber] = true
					seasons = append(seasons, e.SeasonNumber)
				}
			}
		}
		if len(seasons) == 0 {
			_ = c.do(ctx, http.MethodPost, "/command", nil, map[string]any{"name": "SeriesSearch", "seriesId": seriesID}, nil)
			return
		}
	}
	sort.Ints(seasons)
	for _, n := range seasons {
		_ = safe.Do("sonarr: season search", n, func() {
			if c.packFinder != nil && c.packFinder(ctx, seriesID, n) {
				return // a season pack is on its way
			}
			_ = c.do(ctx, http.MethodPost, "/command", nil, map[string]any{"name": "SeasonSearch", "seriesId": seriesID, "seasonNumber": n}, nil)
		})
	}
}

// HasMovie says whether Radarr already holds a film (monitored or not, with a file or
// without). Nothing is changed.
func (c *Client) HasMovie(ctx context.Context, tmdbID int) (bool, error) {
	var existing []map[string]any
	if err := c.do(ctx, http.MethodGet, "/movie", url.Values{"tmdbId": {strconv.Itoa(tmdbID)}}, nil, &existing); err != nil {
		return false, err
	}
	for _, m := range existing {
		if tm, _ := m["tmdbId"].(float64); int(tm) == tmdbID {
			return true, nil
		}
	}
	return false, nil
}

// AddMovie adds a movie to Radarr by TMDB id (monitored, search on add). Returns the Radarr movie id.
func (c *Client) AddMovie(ctx context.Context, tmdbID int, anime bool) (int, error) {
	var existing []map[string]any
	if err := c.do(ctx, http.MethodGet, "/movie", url.Values{"tmdbId": {strconv.Itoa(tmdbID)}}, nil, &existing); err == nil {
		for _, m := range existing {
			id, _ := m["id"].(float64)
			if tm, _ := m["tmdbId"].(float64); int(tm) != tmdbID || id == 0 {
				continue
			}
			// Already in Radarr (an earlier request, or added by hand and dropped): make sure
			// it is monitored and look for it. Returning the id alone left a
			// re-request doing nothing.
			if mon, _ := m["monitored"].(bool); !mon {
				m["monitored"] = true
				if err := c.do(ctx, http.MethodPut, "/movie/"+strconv.Itoa(int(id)), nil, m, nil); err != nil {
					return 0, err
				}
			}
			if has, _ := m["hasFile"].(bool); !has && c.cfg.searchOnAdd() {
				_ = c.SearchMovie(ctx, int(id))
			}
			return int(id), nil
		}
	}
	var movie map[string]any
	if err := c.do(ctx, http.MethodGet, "/movie/lookup/tmdb", url.Values{"tmdbId": {strconv.Itoa(tmdbID)}}, nil, &movie); err != nil {
		return 0, err
	}
	if movie == nil || movie["title"] == nil {
		return 0, fmt.Errorf("radarr: tmdb:%d not found", tmdbID)
	}
	root, profile, tags, err := c.rootAndProfile(ctx, anime)
	if err != nil {
		return 0, err
	}
	avail := c.cfg.MinimumAvailability
	if avail == "" {
		avail = "released"
	}
	movie["qualityProfileId"] = profile
	movie["rootFolderPath"] = root
	movie["monitored"] = true
	movie["tags"] = tags
	movie["minimumAvailability"] = avail
	movie["addOptions"] = map[string]any{"searchForMovie": c.cfg.searchOnAdd()}
	var added struct {
		ID int `json:"id"`
	}
	if err := c.do(ctx, http.MethodPost, "/movie", nil, movie, &added); err != nil {
		return 0, err
	}
	return added.ID, nil
}

// Supported versions: what Roxy is built and tested against (API v3 in all of them).
const (
	SupportedSonarr = "Sonarr v4"
	SupportedRadarr = "Radarr v5 and v6"
)

// CheckVersion says whether an arr version is one Roxy is tested with, and why not.
func CheckVersion(name, version string) (bool, string) {
	major, _ := strconv.Atoi(strings.SplitN(version, ".", 2)[0])
	switch name {
	case "sonarr":
		if major >= 4 {
			return true, ""
		}
		return false, "Sonarr v" + version + " is older than Roxy is tested with (Sonarr v4). Requests may work, but download status needs v4."
	case "radarr":
		if major >= 5 {
			return true, ""
		}
		return false, "Radarr v" + version + " is older than Roxy is tested with (Radarr v5 or v6). Requests may work, but download status needs v5 or newer."
	}
	return true, ""
}

// noRedirects: an HTTP client that never follows a redirect. Go strips Authorization on a
// cross-host redirect but not X-Api-Key, so following one could hand the key to any host.
func noRedirects(timeout time.Duration) *http.Client {
	return &http.Client{Timeout: timeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
}

// arrMessage: the arr app's own error words from a JSON error body ({"message"} or a
// validation list of {"errorMessage"}), never the raw body: an address that is not an
// arr app (a mistyped or internal one) must not have its page echoed back.
func arrMessage(data []byte) string {
	var one struct {
		Message string `json:"message"`
	}
	if json.Unmarshal(data, &one) == nil && one.Message != "" {
		return clip(one.Message)
	}
	var list []struct {
		ErrorMessage string `json:"errorMessage"`
	}
	if json.Unmarshal(data, &list) == nil {
		var msgs []string
		for _, l := range list {
			if l.ErrorMessage != "" {
				msgs = append(msgs, l.ErrorMessage)
			}
		}
		if len(msgs) > 0 {
			return clip(strings.Join(msgs, "; "))
		}
	}
	return "(no details)"
}

func clip(s string) string {
	s = strings.TrimSpace(s)
	if len(s) > 300 {
		s = s[:300]
	}
	return s
}
