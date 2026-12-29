package metadata

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"image"
	"image/jpeg"
	"image/png" // AniList covers are sometimes PNG (re-encoded to JPEG); logos are kept as PNG

	_ "golang.org/x/image/webp" // artwork next to the media may be .webp (re-encoded to JPEG/PNG)
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"

	"github.com/google/uuid"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/netguard"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/stills"
	"github.com/roxy-media/roxy/server/internal/store"
)

const (
	// refreshInterval is how long a successful lookup stays fresh.
	refreshInterval = 7 * 24 * time.Hour
	// retryFailed is how long an unmatched item is left alone (in-process) before the
	// next scan may try it again.
	retryFailed = time.Hour
	// retryUnmatched is how long a title no provider matched is left alone across
	// restarts (the last attempt is stored on the item).
	retryUnmatched = 24 * time.Hour
	// maxRetries is how many times in a row a lookup a provider failed to answer is
	// re-queued (after retryDelay, doubling) before it waits for the next scan.
	maxRetries = 4
	// queueSize is how many lookups wait in the worker's channel; more wait behind it in
	// overflow, in order.
	queueSize = 1024
)

// Service runs metadata lookups off a work queue: one worker goroutine, items by id.
type Service struct {
	store     *store.Store
	cfg       *config.Config
	providers []Provider // in default preference order (TMDB first when configured)
	anilist   Provider
	tmdb      *TMDB
	images    *http.Client
	ff        *ffmpeg.FFmpeg // frame grabs for episodes with no still; nil without ffmpeg

	queue chan job
	// overflow holds the lookups asked for while the queue was full, in the order asked,
	// under mu; the worker moves them into the queue as it takes from it (refillLocked).
	// They were dropped: a sweep after every scan asked for every title at once, and past
	// the queue's 1,024 the same oldest titles were dropped each time, never refreshed.
	// Bounded by the library: a title waits once (pending).
	overflow []job
	// working is 1 while the worker has a lookup in hand: it is off the queue by then, and
	// the queue alone said "nothing left" while the last one (or the only one) still ran.
	working atomic.Int32
	force   bool // the job being processed was a forced refresh (worker-local)
	// replaceImages: the job re-downloads art even when the provider's URL is unchanged
	// (locked images are still kept). Set by the worker, also read by SetImage on a
	// request's goroutine: atomic.
	replaceImages atomic.Bool
	mu            sync.Mutex
	pending       map[string]bool      // queued but not yet picked up (dedupe)
	failed        map[string]time.Time // top-level item id -> last unmatched attempt
	retries       map[string]int       // top-level item id -> provider failures in a row
	retryDelay    time.Duration        // first re-queue delay after a provider failure

	// OnSeasonMal is called with a season's id when it gets a new MyAnimeList id, so skip
	// segments can be looked up for it (main wires it to the segment detector).
	OnSeasonMal func(seasonID string)

	// airDates gives the air dates of a series' episodes from Sonarr, in TheTVDB's
	// numbering (UseEpisodeAirDates); nil without it. airDatesTried: series id -> last ask.
	airDates      func(ctx context.Context, tvdbID int) (map[[2]int]string, error)
	airDatesTried map[string]time.Time
	sonarrSeen    map[string]map[[2]int]string // series id -> Sonarr's last air dates (sonarrDates)

	// fanart.tv, for art TMDB has none of (fanart.go). The key is a setting an admin can
	// change while the server runs, so the client is made again when the key changes.
	fanartClient *Fanart
	fanartBase   string // tests: the API root to use instead of fanart.tv's
}

// UseEpisodeAirDates gives the service a source of episode air dates in TheTVDB's
// numbering (Sonarr's): fillAirDates uses it for episodes no provider dated.
func (s *Service) UseEpisodeAirDates(f func(ctx context.Context, tvdbID int) (map[[2]int]string, error)) {
	s.mu.Lock()
	s.airDates = f
	s.mu.Unlock()
}

// airDatesRetry is how long a series whose undated episodes Sonarr could not date waits
// before it is asked again.
const airDatesRetry = 24 * time.Hour

// sonarrDates is Sonarr's air date per (season, episode) for a series it has; nil when
// there is no Sonarr, the series has no TheTVDB id or Sonarr does not know it. When Sonarr
// does not answer, its last answer for the series (this run of the server); an error
// only when there is none.
func (s *Service) sonarrDates(ctx context.Context, seriesID, tvdbID string) (map[[2]int]string, error) {
	s.mu.Lock()
	source := s.airDates
	s.mu.Unlock()
	tvdb, err := strconv.Atoi(tvdbID)
	if source == nil || err != nil || tvdb <= 0 {
		return nil, nil
	}
	dates, err := source(ctx, tvdb)
	s.mu.Lock()
	defer s.mu.Unlock()
	if err != nil {
		if seen, ok := s.sonarrSeen[seriesID]; ok {
			return seen, nil
		}
		return nil, err
	}
	if s.sonarrSeen == nil {
		s.sonarrSeen = map[string]map[[2]int]string{}
	}
	s.sonarrSeen[seriesID] = dates
	return dates, nil
}

// realEpisodeNumbers is, per regular season, the episode numbers of its real files.
func (s *Service) realEpisodeNumbers(ctx context.Context, seasons []model.Item) map[int][]int {
	out := map[int][]int{}
	for _, se := range seasons {
		if se.IndexAired == nil || *se.IndexAired < 1 {
			continue
		}
		eps, err := s.store.Children(ctx, se.ID, model.TypeEpisode)
		if err != nil {
			continue
		}
		for _, e := range eps {
			if !e.IsVirtual && e.IndexAired != nil {
				out[*se.IndexAired] = append(out[*se.IndexAired], *e.IndexAired)
			}
		}
	}
	return out
}

// fillAirDates gives a series' real episodes that have no air date the one Sonarr has for
// the same season and episode number. Specials are the ones without: Sonarr names their
// files in TheTVDB's numbering, where TMDB's specials of the same number are other videos
// (High School DxD's S00E01 is the first OVA there, a short on TMDB), so the provider's
// data is refused for them and they had no date at all, which left them nowhere to go in
// release order. Never replaces a date; asks Sonarr only when something is missing, and
// at most once a day per series.
func (s *Service) fillAirDates(ctx context.Context, it *model.Item) {
	s.mu.Lock()
	source := s.airDates
	last, tried := s.airDatesTried[it.ID]
	s.mu.Unlock()
	if source == nil || it.Type != model.TypeSeries || (tried && time.Since(last) < airDatesRetry) {
		return
	}
	tvdb, err := strconv.Atoi(it.ProviderIDs["tvdb"])
	if err != nil || tvdb <= 0 {
		return
	}
	eps, err := s.store.EpisodesOf(ctx, it.ID)
	if err != nil {
		return
	}
	var undated []model.Item
	for _, e := range eps {
		if !e.IsVirtual && e.IndexAired != nil && e.SeasonAired != nil && len(e.Premiered) < 10 {
			undated = append(undated, e)
		}
	}
	if len(undated) == 0 {
		return
	}
	s.mu.Lock()
	if s.airDatesTried == nil {
		s.airDatesTried = map[string]time.Time{}
	}
	s.airDatesTried[it.ID] = time.Now()
	s.mu.Unlock()
	dates, err := source(ctx, tvdb)
	if err != nil {
		slog.Warn("metadata: air dates from Sonarr", "series", it.Title, "err", err)
		return
	}
	filled := 0
	for _, e := range undated {
		if d, ok := dates[[2]int{*e.SeasonAired, *e.IndexAired}]; ok {
			if err := s.store.SetAirDateIfUnset(ctx, e.ID, d); err == nil {
				filled++
			}
		}
	}
	if filled > 0 {
		slog.Info("metadata: air dates from Sonarr", "series", it.Title, "count", filled)
	}
}

type job struct {
	itemID string
	force  bool
	images bool // also re-download images whose URL did not change
	// retry: re-queued by retryLater after a provider did not answer. It is not held
	// back by s.failed (which the failure itself set), or the retry would do nothing.
	retry bool
	// art: not a lookup; only fill the title's missing art from fanart.tv (fillArt).
	art bool
}

// key is what a waiting job is remembered by: an art job does not stand in for a lookup
// of the same title, nor the other way round.
func (j job) key() string {
	if j.art {
		return "art:" + j.itemID
	}
	return j.itemID
}

// TMDB exposes the TMDB client when it has a key (Discover), else nil.
func (s *Service) TMDB() *TMDB {
	if s.tmdb.HasKey() {
		return s.tmdb
	}
	return nil
}

// TMDBProvider is the TMDB client whether or not it has a key yet (so Discover can be
// set up once and come alive when a key is entered).
func (s *Service) TMDBProvider() *TMDB { return s.tmdb }

// AniList exposes the AniList client for non-matching uses (profile avatars).
func (s *Service) AniList() *AniList { a, _ := s.anilist.(*AniList); return a }

func New(st *store.Store, cfg *config.Config) *Service {
	s := &Service{
		store:      st,
		cfg:        cfg,
		images:     &http.Client{Timeout: 30 * time.Second, CheckRedirect: netguard.CheckRedirect},
		queue:      make(chan job, queueSize),
		pending:    map[string]bool{},
		failed:     map[string]time.Time{},
		retries:    map[string]int{},
		retryDelay: 2 * time.Minute,
	}
	s.anilist = NewAniList()
	// Always there; without a key it matches nothing until one is entered (setup / settings).
	s.tmdb = NewTMDB(cfg.TMDBAPIKey)
	if !s.tmdb.HasKey() {
		slog.Warn("metadata: no TMDB key yet; AniList only until one is entered in setup or settings")
	}
	s.providers = append(s.providers, s.tmdb, s.anilist)
	return s
}

// NewWith is New asking tmdb and nobody else (a test's stand-in).
func NewWith(st *store.Store, cfg *config.Config, tmdb *TMDB) *Service {
	s := New(st, cfg)
	s.tmdb, s.anilist, s.providers = tmdb, nil, []Provider{tmdb}
	return s
}

// Start launches the worker; it stops when ctx ends.
func (s *Service) Start(ctx context.Context) {
	safe.Work("fanart.tv sweep", func() { s.SweepArt(ctx) })
	safe.Work("metadata", func() {
		// safe: each lookup is made under safe.DoErr (processSafe), and noted when it panics
		for {
			j, ok := s.take(ctx)
			if !ok {
				return
			}
			// Nobody waits on a lookup: its TMDB and AniList calls give way to a page's.
			s.processSafe(Background(ctx), j)
			s.working.Store(0)
		}
	})
}

// take waits for the next lookup and hands it to the worker (working is 1 from then on);
// false when the server is stopping.
func (s *Service) take(ctx context.Context) (job, bool) {
	select {
	case <-ctx.Done():
		return job{}, false
	case j := <-s.queue:
		s.working.Store(1)
		s.mu.Lock()
		delete(s.pending, j.key())
		s.refillLocked()
		s.mu.Unlock()
		return j, true
	}
}

// refillLocked moves waiting lookups from overflow into the queue while it has room
// (mu held).
func (s *Service) refillLocked() {
	for len(s.overflow) > 0 {
		select {
		case s.queue <- s.overflow[0]:
			s.overflow[0] = job{}
			s.overflow = s.overflow[1:]
		default:
			return
		}
	}
	s.overflow = nil // (lets go of the array the slice was cut from)
}

// Enqueue schedules a lookup for an item (or the series/movie above it). Cheap and
// non-blocking; a title already waiting is not queued twice, and none is ever dropped.
func (s *Service) Enqueue(itemID string) { s.enqueue(itemID, false) }

// Refresh schedules a forced lookup, ignoring the 7-day freshness window.
func (s *Service) Refresh(itemID string) { s.enqueue(itemID, true) }

// RefreshImages is Refresh that also re-downloads every image (Library > Refresh >
// Replace images): a broken or low-quality cached copy is fetched again.
func (s *Service) RefreshImages(itemID string) {
	s.enqueueJob(job{itemID: itemID, force: true, images: true})
}

func (s *Service) enqueue(itemID string, force bool) { s.enqueueJob(job{itemID: itemID, force: force}) }

func (s *Service) enqueueJob(j job) {
	if j.itemID == "" {
		return
	}
	itemID, force := j.key(), j.force
	s.mu.Lock()
	if s.pending[itemID] && !force {
		s.mu.Unlock()
		return
	}
	s.pending[itemID] = true
	defer s.mu.Unlock()
	if len(s.overflow) == 0 {
		select {
		case s.queue <- j:
			return
		default:
		}
	}
	s.overflow = append(s.overflow, j) // behind what waits already: the order stays as asked
}

func (s *Service) processSafe(ctx context.Context, j job) {
	err := safe.DoErr("metadata", j.itemID, func() error {
		if j.art {
			s.fillArt(ctx, j.itemID)
			return nil
		}
		return s.process(ctx, j)
	})
	switch {
	case errors.Is(err, safe.ErrPanicked):
		_ = safe.Do("metadata: noting a panic", j.itemID, func() { s.notePanic(ctx, j) })
	case err != nil:
		slog.Warn("metadata: lookup failed", "item", j.itemID, "err", err)
	}
}

// panickedFor is how long a title whose lookup panicked is left alone by lookups that are
// not forced (a sweep at every start and after every scan would meet it again).
const panickedFor = refreshInterval

// notePanic remembers, across restarts, that a title's lookup panicked (a setting of its
// own); a forced refresh (Library > Refresh) tries it again at once.
func (s *Service) notePanic(ctx context.Context, j job) {
	top, err := s.store.TopLevelID(ctx, j.itemID)
	if err != nil || top == "" {
		top = j.itemID
	}
	s.mu.Lock()
	s.failed[top] = time.Now()
	s.mu.Unlock()
	if err := s.store.SetSetting(ctx, panickedKey(top), time.Now().UTC().Format(time.RFC3339)); err != nil {
		slog.Warn("metadata: noting a lookup that panicked", "item", top, "err", err)
	}
}

func panickedKey(id string) string { return "metadata:panicked:" + id }

// panickedRecently says whether the title's lookup panicked within panickedFor.
func (s *Service) panickedRecently(ctx context.Context, id string) bool {
	var at string
	if ok, err := s.store.GetSetting(ctx, panickedKey(id), &at); err != nil || !ok {
		return false
	}
	t, err := time.Parse(time.RFC3339, at)
	return err == nil && time.Since(t) < panickedFor
}

func (s *Service) process(ctx context.Context, j job) error {
	topID, err := s.store.TopLevelID(ctx, j.itemID)
	if err != nil {
		return err
	}
	if !j.force && s.panickedRecently(ctx, topID) {
		return nil // left alone: see notePanic
	}
	it, err := s.store.GetItem(ctx, topID)
	if err != nil || it == nil {
		return err
	}
	// Nothing is looked up, read or made for a title none of whose files can be seen (its
	// drive away): it waits until they are back (filesAway).
	if away, err := s.filesAway(ctx, it); err != nil {
		return err
	} else if away {
		slog.Info("metadata: the title's files cannot be seen (is the drive mounted?): its lookup waits", "item", it.Title)
		s.retryLater(j)
		return nil
	}
	// Whatever the lookup finds, every episode (and a film nobody has art for) ends up
	// with a picture: a frame of its own file where no still came from a provider or
	// from a file next to the media.
	defer s.fillStills(ctx, it)
	// Episodes no provider dated (specials numbered as Sonarr names them) get Sonarr's
	// date, so they have a place in release order.
	defer s.fillAirDates(ctx, it)
	// Once it is matched to a provider (here or by its .nfo), a film or episode that left
	// the library under another name can be recognised by that identity and its watch
	// history brought over (store.SettleByProvider). Deferred: it needs this job's ids.
	defer func() {
		if n, err := s.store.SettleByProvider(ctx, it.ID); err != nil {
			slog.Warn("moved: matching departures by provider id", "item", it.Title, "err", err)
		} else if n > 0 {
			slog.Info("moved: watch history followed by provider id", "item", it.Title, "count", n)
		}
	}()
	s.force = j.force
	s.replaceImages.Store(j.images)
	// Details set by hand (or a custom show no provider knows) stay as they are.
	if locked, err := s.store.MetadataLocked(ctx, it.ID); err == nil && locked {
		return nil
	}
	// An id not of its provider's shape (an .nfo's "0" saved before ids were checked) is
	// dropped, or the title would go on failing the same way at every refresh.
	if err := s.dropMisshapenIDs(ctx, it); err != nil {
		return err
	}
	// Kodi .nfo files and artwork next to the media (One Pace ships them) come first:
	// an .nfo with provider ids steers the lookup below; one without ids is the metadata.
	handled, loc, err := s.applyLocalAt(ctx, it)
	if errors.Is(err, errNFOUnreadable) {
		// An .nfo that is there and cannot be read now: nothing is written, and the
		// title is looked at again later (never as one with no .nfo).
		slog.Warn("metadata: an .nfo cannot be read: the title's lookup waits", "item", it.Title, "err", err)
		s.retryLater(j)
		return nil
	} else if handled || err != nil {
		return err
	}
	// A provider's picture is not downloaded over one beside the media (localFirst): held
	// back through the lookup, and downloaded at its end only where none was laid.
	plain := ctx
	ctx, held := withLocalFirst(ctx)
	defer s.releaseHeld(plain, held)
	// After the lookup below, however it ends: what the .nfo sets, episode .nfo files and
	// artwork next to the media win over the provider's (Jellyfin's order).
	defer s.overlayLocal(ctx, it)
	startedAt := time.Now()
	attempted, _ := s.store.MetadataAttemptedAt(ctx, it.ID)
	onlyNewEpisodes := false
	if !j.force {
		// .nfo files or artwork added or changed next to the media since the last lookup
		// count as a reason to look again, so "Scan for new files" picks them up.
		if it.MetadataRefreshedAt != nil && time.Since(*it.MetadataRefreshedAt) < refreshInterval && !s.localChangedSince(ctx, it, *it.MetadataRefreshedAt) && !s.bannerBackdrop(ctx, it) && !needsRatingCount(it) && !s.listedTwice(ctx, it) && !s.narrowBackdrop(ctx, it) {
			if it.Type != model.TypeSeries {
				return nil
			}
			// Only episodes that arrived since the last attempt: the ones a provider could
			// not fill then (no data yet, unparseable names) do not trigger a lookup on
			// every start.
			n, err := s.store.CountUnrefreshedEpisodes(ctx, it.ID, attempted)
			if err != nil || n == 0 {
				return err
			}
			onlyNewEpisodes = true
		}
		s.mu.Lock()
		last, tried := s.failed[it.ID]
		s.mu.Unlock()
		if tried && !j.retry && time.Since(last) < retryFailed {
			return nil
		}
		// A title no provider matched is not asked again on every restart either.
		if it.MetadataRefreshedAt == nil && attempted != nil && time.Since(*attempted) < retryUnmatched {
			return nil
		}
	}

	hints := Hints{}
	if libs, err := s.store.ListLibraries(ctx); err == nil {
		for _, l := range libs {
			if l.ID == it.LibraryID {
				hints.Anime = l.AnimeMode
			}
		}
	}

	primary, secondary, failed, err := s.match(ctx, it, hints)
	if err != nil {
		// A provider that should have answered did not (AniList's 429, an outage): keep
		// everything as it is rather than overwrite it with the other provider's view,
		// and try again later.
		s.mu.Lock()
		s.failed[it.ID] = time.Now()
		s.mu.Unlock()
		s.retryLater(j)
		return err
	}
	if primary == nil {
		s.mu.Lock()
		delete(s.retries, j.itemID)
		s.failed[it.ID] = time.Now()
		s.mu.Unlock()
		if len(failed) == 0 {
			_ = s.store.SetMetadataAttempted(ctx, it.ID, startedAt)
		}
		slog.Info("metadata: no match", "item", it.Title, "type", it.Type, "anime", hints.Anime, "failed", failed)
		return nil
	}
	merged := merge(primary, secondary)
	// Sonarr's air dates line seasons up with the provider's (dateShifts). Unreachable
	// with no earlier answer to fall back on (a restart while it is down): the episodes
	// would be written in the provider's numbering, which for some shows names every file
	// after the episode before it. Keep everything as it is and try again, as when a
	// provider does not answer. Checked before anything is written, so the retry redoes
	// the whole refresh.
	var sonarr map[[2]int]string
	if it.Type == model.TypeSeries {
		var err error
		tvdb := it.ProviderIDs["tvdb"]
		if tvdb == "" { // matched for the first time: the id comes with this match
			tvdb = merged.ProviderIDs["tvdb"]
		}
		if sonarr, err = s.sonarrDates(ctx, it.ID, tvdb); err != nil {
			slog.Warn("metadata: Sonarr unreachable, refresh postponed", "item", it.Title, "err", err)
			s.mu.Lock()
			s.failed[it.ID] = time.Now()
			s.mu.Unlock()
			s.retryLater(j)
			return err
		}
	}
	if !onlyNewEpisodes {
		meta := itemMetadata(merged, it.Type)
		if it.Type == model.TypeSeries {
			// Season numbering follows TMDB (TVDB-style seasons), never AniList's chain of
			// sequels, which counts spin-offs and split cours as seasons of their own. A
			// season TMDB lists before it has any episodes (announced only) does not count.
			for _, r := range []*Result{primary, secondary} {
				if r != nil && r.Provider == "tmdb" {
					meta.SeasonCount = 0
					for _, se := range r.Seasons {
						if se.Number > 0 && se.EpisodeCount > 0 {
							meta.SeasonCount++
						}
					}
				}
			}
		}
		if err := s.store.UpdateItemMetadata(ctx, it.ID, meta); err != nil {
			return err
		}
		s.fillFromFanart(ctx, it, merged)
		// The title's pictures beside the media first, so the provider's are held back
		// from the first lookup on (localFirst).
		if loc != nil {
			s.localArtwork(ctx, it, loc)
		}
		for _, typ := range model.ImageTypes {
			if u := merged.Images[typ]; u != "" {
				s.fetchImageFrom(ctx, it.ID, typ, merged.imageChoices(typ))
			}
		}
		slog.Info("metadata: matched", "item", it.Title, "type", it.Type, "provider", primary.Provider, "title", merged.Title, "year", merged.Year, "ids", merged.ProviderIDs)
		if failed["anilist"] {
			// Related titles come from AniList; without its answer an empty list would
			// only erase the ones saved before.
			slog.Info("metadata: relations kept (AniList did not answer)", "item", it.Title)
		} else {
			rels := make([]store.ItemRelation, 0, len(merged.Related))
			for _, r := range merged.Related {
				rels = append(rels, store.ItemRelation{Provider: r.Provider, ProviderID: r.ProviderID, Relation: r.Type, Title: r.Title, Format: r.Format, Year: r.Year, PosterURL: r.Poster, Episodes: r.Episodes, Story: r.Story})
			}
			if err := s.store.ReplaceRelations(ctx, it.ID, rels); err != nil {
				slog.Warn("metadata: saving relations", "item", it.Title, "err", err)
			} else if len(rels) > 0 {
				slog.Info("metadata: relations", "item", it.Title, "count", len(rels), "seasons", len(merged.Seasons))
			}
		}
	}
	if it.Type == model.TypeSeries {
		// After the providers' season posters (and the placeholders' seasons) are in.
		defer func() {
			tvdb := it.ProviderIDs["tvdb"]
			if tvdb == "" {
				tvdb = merged.ProviderIDs["tvdb"]
			}
			s.fillSeasonPosters(ctx, it, tvdb)
		}()
		n, unanswered := s.applySeries(ctx, it, primary, secondary, onlyNewEpisodes, sonarr)
		if unanswered {
			// A provider did not answer for a season (a timeout, a 429 mid-series): its
			// episodes were left as they are. Not a finished attempt, or they would stay
			// "Episode N" until the weekly refresh: ask again shortly.
			s.mu.Lock()
			s.failed[it.ID] = time.Now()
			s.mu.Unlock()
			s.retryLater(j)
			return nil
		}
		if onlyNewEpisodes && n == 0 {
			// Nothing the providers know about yet; back off instead of retrying every scan.
			s.mu.Lock()
			s.failed[it.ID] = time.Now()
			s.mu.Unlock()
		}
	}
	s.mu.Lock()
	delete(s.retries, j.itemID)
	s.mu.Unlock()
	if len(failed) == 0 {
		_ = s.store.SetMetadataAttempted(ctx, it.ID, startedAt)
	}
	return nil
}

// dropMisshapenIDs removes the ids of it that are not of their provider's shape.
func (s *Service) dropMisshapenIDs(ctx context.Context, it *model.Item) error {
	var dropped []string
	for k, v := range it.ProviderIDs {
		if !model.ProviderIDValid(k, v) {
			dropped = append(dropped, k+"="+v)
			delete(it.ProviderIDs, k)
		}
	}
	if len(dropped) == 0 {
		return nil
	}
	slog.Info("metadata: ids not of their provider's shape dropped", "item", it.Title, "ids", dropped)
	return s.store.ReplaceProviderIDs(ctx, it.ID, it.ProviderIDs)
}

// retryLater re-queues a job whose lookup a provider failed to answer, after a delay
// that doubles with every failure in a row; after maxRetries it waits for the next scan
// or refresh (s.failed holds plain scans back for retryFailed meanwhile).
func (s *Service) retryLater(j job) {
	s.mu.Lock()
	n := s.retries[j.itemID]
	if n >= maxRetries {
		delete(s.retries, j.itemID)
		s.mu.Unlock()
		slog.Warn("metadata: giving up for now; the next scan or refresh tries again", "item", j.itemID)
		return
	}
	s.retries[j.itemID] = n + 1
	delay := s.retryDelay << n
	s.mu.Unlock()
	j.retry = true
	time.AfterFunc(delay, func() { s.enqueueJob(j) })
}

// errProviderDown is a provider error for an item that provider is responsible for.
type errProviderDown struct {
	provider string
	err      error
}

func (e *errProviderDown) Error() string { return e.provider + " did not answer: " + e.err.Error() }
func (e *errProviderDown) Unwrap() error { return e.err }

// mustAnswer reports whether the item's lookup is meaningless without p: AniList for
// anime (an anime-mode library, or a title already matched on AniList), TMDB for a title
// already matched on TMDB. Without them the other provider's answer would replace the
// metadata, art and related titles.
func mustAnswer(p Provider, it *model.Item, hints Hints) bool {
	switch p.Name() {
	case "anilist":
		return hints.Anime || it.ProviderIDs["anilist"] != ""
	case "tmdb":
		return it.ProviderIDs["tmdb"] != ""
	}
	return false
}

// match tries every provider: the first hit is primary (TMDB unless the library is in
// anime mode, where AniList leads), later hits enrich. AniList is always consulted so
// anime gets its anilist id even when TMDB matched first. A provider error is an error
// (errProviderDown) when that provider is responsible for the item (mustAnswer);
// otherwise the provider is skipped and named in failed.
func (s *Service) match(ctx context.Context, it *model.Item, hints Hints) (primary, secondary *Result, failed map[string]bool, err error) {
	primary, secondary, failed, err = s.matchAs(ctx, it, hints)
	if err != nil || primary != nil || len(failed) > 0 {
		return primary, secondary, failed, err
	}
	// "Bronenosets Potyomkin AKA Battleship Potemkin (1925)": a title named both ways that
	// matched nothing whole is looked up by each of its names. It was looked up whole only.
	for _, name := range akaNames(it.Title) {
		alt := *it
		alt.Title = name
		if p, sec, f, err := s.matchAs(ctx, &alt, hints); err != nil || p != nil || len(f) > 0 {
			return p, sec, f, err
		}
	}
	return primary, secondary, failed, nil
}

// reAKA is the word between two names of one title, "AKA" or "a.k.a.".
var reAKA = regexp.MustCompile(`(?i)\s+a\.?k\.?a\.?\s+`)

// akaNames are the names a title "X AKA Y" gives, in their order; none for a title with
// one name.
func akaNames(title string) []string {
	var out []string
	for _, n := range reAKA.Split(title, -1) {
		if n = strings.TrimSpace(n); n != "" {
			out = append(out, n)
		}
	}
	if len(out) < 2 {
		return nil
	}
	return out
}

// matchAs is match for the title as it is called.
func (s *Service) matchAs(ctx context.Context, it *model.Item, hints Hints) (primary, secondary *Result, failed map[string]bool, err error) {
	order := make([]Provider, 0, len(s.providers))
	if hints.Anime {
		order = append(order, s.anilist)
		for _, p := range s.providers {
			if p != s.anilist {
				order = append(order, p)
			}
		}
	} else {
		order = append(order, s.providers...)
	}
	for _, p := range order {
		r, err := p.Match(ctx, it, hints)
		if err != nil {
			if mustAnswer(p, it, hints) {
				return nil, nil, nil, &errProviderDown{provider: p.Name(), err: err}
			}
			slog.Warn("metadata: provider error", "provider", p.Name(), "item", it.Title, "err", err)
			if failed == nil {
				failed = map[string]bool{}
			}
			failed[p.Name()] = true
			continue
		}
		if r == nil {
			slog.Debug("metadata: provider has no match", "provider", p.Name(), "item", it.Title)
			continue
		}
		if primary == nil {
			primary = r
		} else if secondary == nil {
			secondary = r
		}
	}
	return primary, secondary, failed, nil
}

// merge fills gaps in a with b and unions provider ids and images.
func merge(a, b *Result) *Result {
	if b == nil {
		return a
	}
	out := *a
	out.ProviderIDs = map[string]string{}
	out.Images = map[string]string{}
	out.Fallbacks = nil
	for k, v := range b.ProviderIDs {
		out.ProviderIDs[k] = v
	}
	for k, v := range a.ProviderIDs {
		out.ProviderIDs[k] = v
	}
	for k, v := range b.Images {
		out.Images[k] = v
	}
	for k, v := range a.Images {
		out.Images[k] = v
	}
	// AniList's banner is a 1900x400 strip; TMDB's backdrop is real 16:9 key art, which
	// the TV's hero and title pages fill the screen with. Take TMDB's whichever side it
	// came from, and keep the banner only when there is nothing else.
	if v := tmdbBackdrop(a, b); v != "" {
		out.Images["backdrop"] = v
	}
	// Behind each choice, the rest of its own side's, then the other side's: what is
	// tried when it is gone, and (a poster) when it is too small (PosterFloor). An
	// anime's AniList cover, about 460 px wide, has TMDB's posters behind it.
	for k, chosen := range out.Images {
		first, second := a, b
		if a.Images[k] != chosen {
			first, second = b, a
		}
		out.setImage(k, append(append([]string{chosen}, first.imageChoices(k)...), second.imageChoices(k)...)...)
	}
	// The banner strip is no stand-in for TMDB's backdrop (and one kept would make
	// bannerBackdrop look the title up again and again).
	if fb := out.Fallbacks["backdrop"]; len(fb) > 0 {
		out.Fallbacks["backdrop"] = slices.DeleteFunc(slices.Clone(fb), func(u string) bool { return strings.Contains(u, anilistBanner) })
	}
	if out.Overview == "" {
		out.Overview = b.Overview
	}
	if out.Tagline == "" {
		out.Tagline = b.Tagline
	}
	if len(out.Genres) == 0 {
		out.Genres = b.Genres
	}
	// Advisories add up: TMDB's descriptors and AniList's tags see different things.
	out.Advisories = mergeAdvisories(a.Advisories, b.Advisories)
	if out.CommunityRating == 0 {
		out.CommunityRating = b.CommunityRating
		out.RatingCount = b.RatingCount // the count goes with the rating it is of
	}
	if out.OfficialRating == "" {
		out.OfficialRating = b.OfficialRating
	}
	if out.Premiered == "" {
		out.Premiered = b.Premiered
	}
	if out.Status == "" {
		out.Status = b.Status
	}
	if out.Studio == "" {
		out.Studio = b.Studio
	}
	if out.Year == 0 {
		out.Year = b.Year
	}
	if len(out.Related) == 0 {
		out.Related = b.Related
	}
	if len(out.Seasons) <= 1 && len(b.Seasons) > len(out.Seasons) {
		// The secondary knows the season structure better (AniList chain vs a
		// single-season TMDB hit, or vice versa); take it for episode lookups.
		out.Seasons = b.Seasons
	}
	return &out
}

// mergeAdvisories unions two descriptor lists in a fixed, readable order.
// bannerBackdrop reports a title whose backdrop is still AniList's banner strip although
// TMDB knows it: a reason to look again, so the 16:9 art replaces the strip.
func (s *Service) bannerBackdrop(ctx context.Context, it *model.Item) bool {
	if it.ProviderIDs["tmdb"] == "" {
		return false
	}
	img, err := s.store.GetItemImage(ctx, it.ID, "backdrop")
	if err != nil || img == nil || img.Locked {
		return false
	}
	return strings.Contains(img.SourceURL, "anilistcdn/media/anime/banner")
}

// ratingCountSince is when lookups began to keep how many ratings a rating comes from.
var ratingCountSince = time.Date(2026, 11, 15, 18, 54, 0, 0, time.UTC)

// needsRatingCount reports a title rated by a lookup made before the count was kept: a
// reason to look again once, so "4.9 * (42.9K)" does not wait for the weekly refresh. A
// title looked up since then with still no count has none to give and is left alone.
func needsRatingCount(it *model.Item) bool {
	return it.CommunityRating != nil && it.RatingCount == nil && it.MetadataRefreshedAt != nil && it.MetadataRefreshedAt.Before(ratingCountSince)
}

// widerBackdropsSince is when a wide backdrop began to be taken before a narrow one with a
// few more votes (BannerPick).
var widerBackdropsSince = time.Date(2026, 12, 29, 23, 45, 0, 0, time.UTC)

// narrowBackdrop reports a title looked up before then whose banner is narrower than the
// pages draw it: a reason to look again once, so it does not wait for the weekly refresh.
func (s *Service) narrowBackdrop(ctx context.Context, it *model.Item) bool {
	if it.ProviderIDs["tmdb"] == "" || it.MetadataRefreshedAt == nil || !it.MetadataRefreshedAt.Before(widerBackdropsSince) {
		return false
	}
	img, err := s.store.GetItemImage(ctx, it.ID, "backdrop")
	return err == nil && img != nil && !img.Locked && img.Width > 0 && img.Width < BannerWidth && strings.HasPrefix(img.SourceURL, "https://")
}

// episodesOnceSince is when a split season's episodes began to be named again as the season's
// place moves, and files numbered on from the season before to count as the episodes they are.
var episodesOnceSince = time.Date(2026, 12, 25, 0, 0, 0, 0, time.UTC)

// listedTwice reports a show looked up before then that lists one episode twice (by title and
// air date, or by its description), the sign of either fault: a reason to look again once, so it does not wait for
// the weekly refresh.
func (s *Service) listedTwice(ctx context.Context, it *model.Item) bool {
	if it.Type != model.TypeSeries || it.MetadataRefreshedAt == nil || !it.MetadataRefreshedAt.Before(episodesOnceSince) {
		return false
	}
	twice, err := s.store.ListsAnEpisodeTwice(ctx, it.ID)
	return err == nil && twice
}

// tmdbBackdrop returns the first TMDB backdrop among the results, or "".
func tmdbBackdrop(rs ...*Result) string {
	for _, r := range rs {
		if r != nil && r.Provider == "tmdb" && r.Images["backdrop"] != "" {
			return r.Images["backdrop"]
		}
	}
	return ""
}

func mergeAdvisories(a, b []string) []string {
	seen := map[string]bool{}
	for _, x := range append(append([]string{}, a...), b...) {
		seen[x] = true
	}
	var out []string
	for _, k := range AdvisoryOrder {
		if seen[k] {
			out = append(out, k)
		}
	}
	return out
}

func itemMetadata(r *Result, t model.ItemType) store.ItemMetadata {
	m := store.ItemMetadata{
		Title:           r.Title,
		Overview:        r.Overview,
		Tagline:         r.Tagline,
		Genres:          r.Genres,
		Advisories:      r.Advisories,
		CommunityRating: r.CommunityRating,
		RatingCount:     r.RatingCount,
		OfficialRating:  r.OfficialRating,
		Premiered:       r.Premiered,
		Studio:          r.Studio,
		ProviderIDs:     r.ProviderIDs,
	}
	if t == model.TypeSeries {
		m.Status = r.Status
	}
	if r.Year != 0 {
		y := r.Year
		m.Year = &y
	}
	return m
}

// applySeries fills season posters and episode titles/overviews/air dates/stills.
// Returns the number of episodes updated, and whether a provider failed to answer for a
// season (its episodes are left alone; the caller asks again).
//
// Episode data comes from TMDB first whichever provider matched first: its seasons
// follow the TVDB-style numbering Sonarr files by, while AniList's Crunchyroll lists are
// per AniList entry and sometimes another season's. A file whose name carries an episode
// title (Sonarr's "Show - S00E03 - Title") is matched by that title within the season
// before its number: TVDB and TMDB number specials (and some shows' episodes)
// differently, so the number alone can name another episode.
func (s *Service) applySeries(ctx context.Context, series *model.Item, primary, secondary *Result, onlyNew bool, sonarr map[[2]int]string) (updated int, unanswered bool) {
	seasons, err := s.store.Children(ctx, series.ID, model.TypeSeason)
	if err != nil {
		slog.Warn("metadata: listing seasons", "series", series.Title, "err", err)
		return 0, false
	}
	fileTitles, withFile := s.episodeFiles(ctx, series)
	cache := map[string]*Season{} // "<provider>:<season>" -> fetched season (nil = unknown)
	errored := map[string]bool{}  // the lookups a provider did not answer
	fetch := func(r *Result, n int) *Season {
		if r == nil {
			return nil
		}
		key := fmt.Sprintf("%s:%d", r.Provider, n)
		if se, ok := cache[key]; ok {
			return se
		}
		var se *Season
		for _, p := range s.providers {
			if p.Name() != r.Provider {
				continue
			}
			var err error
			se, err = p.Episodes(ctx, r, n)
			if err != nil {
				slog.Warn("metadata: season lookup failed", "provider", p.Name(), "series", series.Title, "season", n, "err", err)
				errored[key], unanswered = true, true
			}
		}
		cache[key] = se
		return se
	}
	// Episodes named by their air date (daily shows): filed under the provider's episode
	// that aired that day, before the numbered pass below.
	if n := s.matchDatedEpisodes(ctx, series, tmdbFirst(primary, secondary), fetch); n > 0 {
		slog.Info("metadata: episodes found by air date", "series", series.Title, "count", n)
		if seasons, err = s.store.Children(ctx, series.ID, model.TypeSeason); err != nil {
			return 0, unanswered
		}
	}
	// How the library's seasons line up with each provider's (see layout.go).
	lengths := knownSeasonLengths(s.realSeasonLengths(ctx, seasons), sonarr)
	layouts := map[*Result]*seasonLayout{}
	for _, r := range []*Result{primary, secondary} {
		if r != nil {
			layouts[r] = layoutFor(r, lengths)
			if layouts[r].split {
				slog.Debug("metadata: seasons split differently from the provider", "series", series.Title, "provider", r.Provider)
			}
		}
	}
	// Seasons whose episode numbers run differently from the provider's, by Sonarr's air
	// dates (see dateShifts).
	if dates := sonarr; len(dates) > 0 {
		ens := s.realEpisodeNumbers(ctx, seasons)
		for r, lay := range layouts {
			if lay.split {
				continue
			}
			if lay.shift = dateShifts(r, fetch, ens, dates); len(lay.shift) > 0 {
				slog.Info("metadata: episode numbers offset from the provider's, by air date", "series", series.Title, "provider", r.Provider, "shift", lay.shift)
			}
		}
	}
	byPref := tmdbFirst(primary, secondary)
	src := placeholderSource(primary, secondary)
	// A season that begins elsewhere in a provider's numbering than at the last look (more
	// files came, or Sonarr answered): all of its episodes are named again, not only the new.
	places, moved := s.seasonPlaces(ctx, series, seasons, layouts)
	// Episodes (in the library's numbering, per season) that a file of the season is although
	// it carries another number, by its title or its absolute number: no "missing"
	// placeholder for them.
	claimed := map[int]map[int]bool{}
	claim := func(season, number, providerEpisode int) {
		lay := layouts[src]
		if lay == nil || (lay.split && season != 0) {
			return
		}
		if n := providerEpisode - lay.shift[season]; n != number {
			if claimed[season] == nil {
				claimed[season] = map[int]bool{}
			}
			claimed[season][n] = true
		}
	}
	for i := range seasons {
		season := &seasons[i]
		num := 1
		if season.IndexAired != nil {
			num = *season.IndexAired
		}
		if _, ok := season.Images["poster"]; !ok || !onlyNew || moved[num] {
			for _, r := range []*Result{primary, secondary} {
				if r == nil {
					continue
				}
				ps, ok := layouts[r].posterSeason(r, num, lengths[num])
				if !ok {
					continue
				}
				if se := fetch(r, ps); se != nil && se.Poster != "" {
					s.fetchImage(ctx, season.ID, "poster", se.Poster)
					break
				}
			}
		}
		// A forced refresh on a season whose provider data turned out to be wrong
		// (see SeasonInfo.NoEpisodeData) clears what an earlier run wrote so the
		// episodes fall back to "Episode N" until a provider with real data fills them.
		// "No answer" from the other provider is not "it has none": nothing is cleared then.
		if s.force && num >= 1 && num-1 < len(primary.Seasons) && primary.Seasons[num-1].NoEpisodeData && fetch(secondary, num) == nil &&
			(secondary == nil || !errored[fmt.Sprintf("%s:%d", secondary.Provider, num)]) {
			if err := s.store.ResetEpisodeMetadata(ctx, season.ID); err == nil {
				slog.Info("metadata: season episode data untrusted, reset", "series", series.Title, "season", num, "provider", primary.Provider)
			}
			continue
		}
		episodes, err := s.store.Children(ctx, season.ID, model.TypeEpisode)
		if err != nil {
			continue
		}
		restarts := absoluteRestarts(episodes)
		for j := range episodes {
			ep := &episodes[j]
			sn, en := num, 0
			if ep.IndexAired != nil {
				en = *ep.IndexAired
			}
			if onlyNew && ep.MetadataRefreshedAt != nil && !moved[num] {
				if lay := layouts[src]; !ep.IsVirtual && lay != nil && (sn == 0 || !lay.split) {
					if n := namedAfter(fetch(src, sn), ep); n > 0 {
						claim(sn, en, n) // what it was found to be still holds
					}
				}
				continue
			}
			// Absolute-numbered files ("Show - 013 - Title") carry index == absolute; map
			// them through the provider's season lengths. In a later season's folder the
			// numbers may instead restart at 1 (InuYasha's "The Final Act" folder holds
			// 01..26): then they are that season's own, unless the provider puts the
			// absolute number in that very season.
			abs := 0
			if ep.IndexAbsolute != nil && (ep.IndexAired == nil || *ep.IndexAired == *ep.IndexAbsolute) {
				abs = *ep.IndexAbsolute
				if num > 1 && restarts {
					inSeason := true
					for _, r := range byPref {
						if ms, _, ok := r.AbsoluteToAired(abs); ok {
							inSeason = ms != num
							break
						}
					}
					if inSeason {
						abs = 0
					}
				}
			}
			if en == 0 && abs == 0 {
				continue
			}
			toProvider := func(r *Result) (int, int, bool) {
				if abs > 0 {
					if ps, pe, ok := r.AbsoluteToAired(abs); ok {
						return ps, pe, true
					}
				}
				if en == 0 {
					return 0, 0, false
				}
				return layouts[r].toProvider(r, sn, en)
			}
			fileTitle := fileTitles[ep.ID]
			// A special whose file is still being read in (the scanner makes the episode
			// before it has probed the file, and the previous file's ingest started this
			// pass) has no name to check the provider's special against yet: by number
			// alone it would take whatever special TMDB numbers so, and be marked done.
			// Its own ingest asks again once the file is in.
			if sn == 0 && fileTitle == "" && !ep.IsVirtual && withFile != nil && !withFile[ep.ID] {
				continue
			}
			var hit *EpisodeResult
			var among []EpisodeResult // the provider's season the hit is in
			if fileTitle != "" {
				for _, r := range byPref {
					ps, pe, ok := toProvider(r)
					if !ok {
						continue
					}
					if se := fetch(r, ps); se != nil {
						if k := matchEpisodeTitle(se.Episodes, fileTitle, pe); k >= 0 {
							hit, among = &se.Episodes[k], se.Episodes
							if r == src && ps == sn && !ep.IsVirtual {
								claim(sn, en, hit.Episode)
							}
							break
						}
					}
				}
			}
			mismatch := false
			if hit == nil {
				for _, r := range byPref {
					ps, pe, ok := toProvider(r)
					if !ok {
						continue
					}
					if se := fetch(r, ps); se != nil {
						for k := range se.Episodes {
							if se.Episodes[k].Episode == pe {
								hit, among = &se.Episodes[k], se.Episodes
								break
							}
						}
					}
					if hit != nil {
						if r == src && ps == sn && abs > 0 && !ep.IsVirtual {
							claim(sn, en, pe) // numbered on from the season before
						}
						break
					}
				}
				// A special named after something else than the provider's special of the
				// same number (JUJUTSU KAISEN 0 filed as S00E01, TMDB's S00E01 a New Year's
				// short) is not that special: it keeps its own name.
				if hit != nil && sn == 0 && namesSomething(fileTitle) && !titleAgrees(fileTitle, hit.Title) {
					hit, mismatch = nil, true
				}
			}
			if hit == nil {
				if mismatch && ep.Title != fileTitle {
					if err := s.store.ResetEpisodeToFile(ctx, ep.ID, fileTitle); err == nil {
						slog.Info("metadata: special keeps its file's title", "series", series.Title, "episode", en, "title", fileTitle)
					}
				}
				slog.Debug("metadata: no episode data", "series", series.Title, "season", sn, "episode", en)
				continue
			}
			title := layouts[src].titleFor(sn, en, hit)
			if ep.IndexAired != nil && ep.IndexAiredEnd != nil && *ep.IndexAiredEnd > *ep.IndexAired {
				// A file holding several episodes (SpongeBob's segments as they aired):
				// every one's title, as Jellyfin shows them.
				title = joinedTitle(hit, *ep.IndexAiredEnd-*ep.IndexAired, byPref, toProvider, fetch)
			}
			if overview, still := s.keepsAnothers(ctx, ep, hit, among); overview || still {
				if err := s.store.ForgetAnothers(ctx, ep.ID, overview, still); err != nil {
					slog.Warn("metadata: another episode's description", "episode", ep.ID, "err", err)
				}
			}
			meta := store.ItemMetadata{Title: title, Overview: hit.Overview, Premiered: hit.AirDate}
			if err := s.store.UpdateItemMetadata(ctx, ep.ID, meta); err != nil {
				slog.Warn("metadata: updating episode", "episode", ep.ID, "err", err)
				continue
			}
			if hit.Thumb != "" {
				s.fetchImage(ctx, ep.ID, "thumb", hit.Thumb)
			}
			updated++
		}
	}
	if updated > 0 {
		slog.Info("metadata: episodes updated", "series", series.Title, "count", updated)
	}
	if n, err := s.store.SyncChildLibrary(ctx, series.ID); err == nil && n > 0 {
		slog.Info("metadata: seasons/episodes moved to the series' library", "series", series.Title, "count", n)
	}
	s.createPlaceholders(ctx, series, seasons, src, otherResult(src, primary, secondary), fetch, layouts, lengths, claimed)
	s.storeSeasonIDs(ctx, series, primary, secondary, layouts, lengths)
	if places != nil && !unanswered {
		if err := s.store.SetSetting(ctx, seasonPlacesKey(series.ID), places); err != nil {
			slog.Warn("metadata: noting where the seasons begin", "series", series.Title, "err", err)
		}
	}
	return updated, unanswered
}

// keepsAnothers reports whether an episode still has the description, and the still, of another
// episode of its provider's season, from a look that took it for that one, where the provider
// has none for the episode it is: nothing would write over them. (The Apothecary Diaries,
// 2026-12-24: S03E13 to E21, months from airing, were named "Episode 13" again and kept the
// descriptions and pictures of E04 to E12.)
func (s *Service) keepsAnothers(ctx context.Context, ep *model.Item, hit *EpisodeResult, among []EpisodeResult) (overview, still bool) {
	picture := ""
	if hit.Thumb == "" {
		if img, err := s.store.GetItemImage(ctx, ep.ID, "thumb"); err == nil && img != nil {
			picture = img.SourceURL
		}
	}
	for i := range among {
		e := &among[i]
		if e.Episode == hit.Episode {
			continue
		}
		overview = overview || hit.Overview == "" && e.Overview != "" && e.Overview == ep.Overview
		still = still || picture != "" && e.Thumb == picture
	}
	return overview, still
}

func seasonPlacesKey(seriesID string) string { return "metadata:seasons:" + seriesID }

// seasonPlaces compares where each library season begins in the providers' numbering now with
// what was noted at the last look: the seasons that moved, and what to note once this look is
// done (nil: nothing new). Only seasons that begin elsewhere than at their own first episode
// are noted, so most shows have no note.
func (s *Service) seasonPlaces(ctx context.Context, series *model.Item, seasons []model.Item, layouts map[*Result]*seasonLayout) (note map[string]string, moved map[int]bool) {
	noted := map[string]string{}
	if _, err := s.store.GetSetting(ctx, seasonPlacesKey(series.ID), &noted); err != nil {
		return nil, nil
	}
	moved = map[int]bool{}
	for r, lay := range layouts {
		for _, se := range seasons {
			if se.IndexAired == nil || *se.IndexAired < 1 {
				continue
			}
			key := fmt.Sprintf("%s:%d", r.Provider, *se.IndexAired)
			at := lay.place(r, *se.IndexAired)
			if noted[key] == at {
				continue
			}
			moved[*se.IndexAired] = true
			if at == "" {
				delete(noted, key)
			} else {
				noted[key] = at
			}
		}
	}
	if len(moved) == 0 {
		return nil, nil
	}
	return noted, moved
}

// namedAfter is the number, in a provider's season, of the episode a file was named after at
// an earlier look (its title and air date both); 0 when none or more than one is.
func namedAfter(se *Season, ep *model.Item) int {
	if se == nil || ep.Title == "" || len(ep.Premiered) < 10 {
		return 0
	}
	found := 0
	for _, e := range se.Episodes {
		if e.Title == ep.Title && len(e.AirDate) >= 10 && e.AirDate[:10] == ep.Premiered[:10] {
			if found != 0 {
				return 0
			}
			found = e.Episode
		}
	}
	return found
}

// matchDatedEpisodes files each real episode of the series that has an air date but no
// number (a file named "Show 2024.03.15") under the provider episode that aired that day:
// its season, number, title and synopsis. Returns how many were placed.
func (s *Service) matchDatedEpisodes(ctx context.Context, series *model.Item, results []*Result, fetch func(*Result, int) *Season) int {
	eps, err := s.store.EpisodesOf(ctx, series.ID)
	if err != nil {
		return 0
	}
	var dated []model.Item
	for _, e := range eps {
		if e.IndexAired == nil && e.IndexAbsolute == nil && !e.IsVirtual && len(e.Premiered) >= 10 {
			dated = append(dated, e)
		}
	}
	if len(dated) == 0 {
		return 0
	}
	byDate := map[string]EpisodeResult{}
	for _, r := range results {
		for _, si := range r.Seasons {
			if se := fetch(r, si.Number); se != nil {
				for _, ep := range se.Episodes {
					if _, seen := byDate[ep.AirDate]; !seen && ep.AirDate != "" {
						byDate[ep.AirDate] = ep
					}
				}
			}
		}
		if len(byDate) > 0 {
			break // the preferred provider's dates are enough
		}
	}
	placed := 0
	for _, e := range dated {
		hit, ok := byDate[e.Premiered[:10]]
		if !ok {
			// A date its file's name gives two ways ("04.05.2024": 4 May, or April 5 as
			// the US writes it) is the day the guide has (library.AirDateReadings).
			for _, day := range s.airDateReadings(ctx, e) {
				if hit, ok = byDate[day]; ok {
					break
				}
			}
		}
		if !ok {
			continue
		}
		season := s.seasonByNumber(ctx, series, hit.Season, "")
		n := hit.Episode
		if err := s.placeInSeason(ctx, e.ID, season, &n, nil); err != nil {
			continue
		}
		_ = s.store.UpdateItemMetadata(ctx, e.ID, store.ItemMetadata{Title: hit.Title, Overview: hit.Overview, Premiered: hit.AirDate})
		placed++
	}
	return placed
}

// airDateReadings are the days the name of a dated episode's file can say, when the one
// it was given is among them; none otherwise.
func (s *Service) airDateReadings(ctx context.Context, e model.Item) []string {
	paths, err := s.store.PathsUnder(ctx, e.ID)
	if err != nil || len(paths) == 0 {
		return nil
	}
	name := filepath.Base(paths[0].Path)
	days := library.AirDateReadings(strings.TrimSuffix(name, filepath.Ext(name)))
	if !slices.Contains(days, e.Premiered[:10]) {
		return nil
	}
	return days
}

// joinedTitle is the title of a file that holds span+1 episodes starting at hit: the
// provider's titles of all of them in order, joined with " / " ("Help Wanted / Reef Blower
// / Tea at the Treedome"). Taken from the provider season hit came from; hit's own title
// when that season does not list them all.
// maxEpisodeSpan is the most episodes one file is taken to hold: a range wider than that
// (a stored end from before the .nfo's numbers were bounded, or any other) is not walked.
const maxEpisodeSpan = 100

func joinedTitle(hit *EpisodeResult, span int, byPref []*Result, toProvider func(*Result) (int, int, bool), fetch func(*Result, int) *Season) string {
	if span < 0 || span > maxEpisodeSpan {
		return ""
	}
	for _, r := range byPref {
		ps, _, ok := toProvider(r)
		if !ok {
			continue
		}
		se := fetch(r, ps)
		if se == nil {
			continue
		}
		byNum := map[int]string{}
		for _, e := range se.Episodes {
			byNum[e.Episode] = e.Title
		}
		if byNum[hit.Episode] != hit.Title {
			continue // hit came from another provider's season
		}
		titles := make([]string, 0, span+1)
		for n := hit.Episode; n <= hit.Episode+span; n++ {
			t, ok := byNum[n]
			if !ok || t == "" {
				return hit.Title
			}
			titles = append(titles, t)
		}
		// One story in parts ("Psych: The Musical", or "Title (1)" / "Title (2)", "Title,
		// Part 2"): the shared title once, not repeated.
		if base := partlessTitle(titles[0]); base != "" {
			same := true
			for _, t := range titles[1:] {
				if partlessTitle(t) != base {
					same = false
					break
				}
			}
			if same {
				return strings.TrimSpace(reTitlePart.ReplaceAllString(titles[0], ""))
			}
		}
		return strings.Join(titles, " / ")
	}
	return hit.Title
}

// reTitlePart is a part number at the end of an episode title: " (1)", " (Part 2)",
// ", Part 2", " - Part II", " Pt. 3".
var reTitlePart = regexp.MustCompile(`(?i)[\s,:-]*(?:\((?:part|pt\.?)?\s*(?:\d+|[ivx]+)\)|(?:part|pt\.?)\s*(?:\d+|[ivx]+|one|two|three))\s*$`)

// partlessTitle is a title without its part number, lower case, for comparing parts.
func partlessTitle(t string) string {
	return strings.ToLower(strings.TrimSpace(reTitlePart.ReplaceAllString(t, "")))
}

// tmdbFirst lists the non-nil results with TMDB's first.
func tmdbFirst(rs ...*Result) []*Result {
	var out []*Result
	for _, r := range rs {
		if r != nil && r.Provider == "tmdb" {
			out = append(out, r)
		}
	}
	for _, r := range rs {
		if r != nil && r.Provider != "tmdb" {
			out = append(out, r)
		}
	}
	return out
}

// placeholderSource is the result whose seasons placeholders follow: TMDB's whenever
// TMDB matched (TVDB-style seasons), AniList's only without a TMDB match at all. AniList's
// chain of sequels counts spin-offs as seasons (Yu-Gi-Oh! GX and 5D's would become
// seasons 2 and 3 of Duel Monsters), and its Crunchyroll lists are sometimes another
// season's.
func placeholderSource(primary, secondary *Result) *Result {
	if rs := tmdbFirst(primary, secondary); len(rs) > 0 {
		return rs[0]
	}
	return nil
}

// otherResult is whichever of primary/secondary is not r.
func otherResult(r, primary, secondary *Result) *Result {
	if r == primary {
		return secondary
	}
	return primary
}

// absoluteRestarts reports whether a season's absolute-only files start at 1 (their
// numbers count within the season folder rather than across the show).
func absoluteRestarts(eps []model.Item) bool {
	lowest := 0
	for _, e := range eps {
		if e.IsVirtual || e.IndexAbsolute == nil || (e.IndexAired != nil && *e.IndexAired != *e.IndexAbsolute) {
			continue
		}
		if lowest == 0 || *e.IndexAbsolute < lowest {
			lowest = *e.IndexAbsolute
		}
	}
	return lowest == 1
}

// episodeFiles reads the media file names under a series: the episode title each one
// carries, by item id ("" when none), and the last episode of every multi-episode file
// (stored for files scanned before the store kept it).
func (s *Service) episodeFiles(ctx context.Context, series *model.Item) (map[string]string, map[string]bool) {
	paths, err := s.store.PathsUnder(ctx, series.ID)
	if err != nil {
		return nil, nil
	}
	titles, withFile := map[string]string{}, map[string]bool{}
	for _, p := range paths {
		withFile[p.ItemID] = true
		name := filepath.Base(p.Path)
		if t := library.FileEpisodeTitle(name); t != "" && titles[p.ItemID] == "" {
			titles[p.ItemID] = t
		}
		if pn := library.ParseEpisodeFile(name); pn.Episode != nil && pn.EpisodeEnd != nil && *pn.EpisodeEnd > *pn.Episode {
			_ = s.store.SetIndexEnd(ctx, p.ItemID, pn.EpisodeEnd)
		}
	}
	return titles, withFile
}

// compactTitle folds a title for comparing a file name's copy with a provider's: case,
// accents, punctuation and spaces all go ("God's Blessings on This Wonderful Choker!"
// and Sonarr's "Gods Blessings On This Wonderful Choker!" are the same).
func compactTitle(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(s) {
		if f, ok := accentFold[r]; ok {
			r = f
		}
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// sameTitle: equal once compacted, or one a prefix of the other when the shorter still
// says enough (Sonarr shortens long titles).
func sameTitle(a, b string) bool {
	ca, cb := compactTitle(a), compactTitle(b)
	if ca == "" || cb == "" {
		return false
	}
	if ca == cb {
		return true
	}
	if sa := wordStems(a); len(strings.Fields(sa)) >= 3 && sa == wordStems(b) {
		return true
	}
	if len(ca) > len(cb) {
		ca, cb = cb, ca
	}
	return len(ca) >= 15 && strings.HasPrefix(cb, ca)
}

// wordStems folds a title's words to compare copies that differ by a plural or an
// apostrophe: KonoSuba's special on TMDB is "God's Blessing on This Wonderful Choker!",
// on TheTVDB (so in Sonarr's file name) "Gods Blessings On This Wonderful Choker!".
// Words are lowercased, a lone "s" (the split of "God's") dropped, a trailing s cut.
// sameTitle uses it only for titles of three words or more: "Partner" and "Partners"
// can be two episodes of one season, a whole sentence differing by a plural rarely is
// (and an exact match still outranks it in matchEpisodeTitle).
func wordStems(t string) string {
	var out []string
	for _, w := range strings.FieldsFunc(compactWords(t), func(r rune) bool { return r == ' ' }) {
		if w == "s" {
			continue
		}
		if len(w) > 3 {
			w = strings.TrimSuffix(w, "s")
		}
		out = append(out, w)
	}
	return strings.Join(out, " ")
}

// compactWords is compactTitle keeping a space between words.
func compactWords(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(s) {
		if f, ok := accentFold[r]; ok {
			r = f
		}
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		} else {
			b.WriteRune(' ')
		}
	}
	return b.String()
}

// titleCandidates is a file's title and, for a multi-episode file ("Help Wanted + Reef
// Blower + Tea at the Treedome"), its first part.
func titleCandidates(t string) []string {
	out := []string{t}
	for _, sep := range []string{" + ", " / "} {
		if i := strings.Index(t, sep); i > 0 {
			out = append(out, strings.TrimSpace(t[:i]))
		}
	}
	return out
}

// matchEpisodeTitle finds the provider episode a file's title names: an exact match
// before a shortened one, the episode numbered nearest the file's number among equals.
// -1 when none matches.
func matchEpisodeTitle(eps []EpisodeResult, fileTitle string, near int) int {
	best, bestRank, bestDist := -1, 0, 0
	for _, cand := range titleCandidates(fileTitle) {
		cf := compactTitle(cand)
		for k := range eps {
			if !sameTitle(cand, eps[k].Title) {
				continue
			}
			rank := 1
			if compactTitle(eps[k].Title) == cf {
				rank = 2
			}
			d := eps[k].Episode - near
			if d < 0 {
				d = -d
			}
			if best < 0 || rank > bestRank || rank == bestRank && d < bestDist {
				best, bestRank, bestDist = k, rank, d
			}
		}
		if best >= 0 {
			return best
		}
	}
	return -1
}

// titleAgrees reports whether a provider episode's title can be the file's: the same
// title, or a provider title that names nothing ("", "Episode 3").
func titleAgrees(fileTitle, providerTitle string) bool {
	if providerTitle == "" || reGenericEpisode.MatchString(providerTitle) {
		return true
	}
	for _, c := range titleCandidates(fileTitle) {
		if sameTitle(c, providerTitle) {
			return true
		}
	}
	return false
}

// namesSomething reports whether a file's episode title is a name rather than a label
// ("S1 sp 17.5", "OVA 2"): it has a word of three or more letters that is not one of the
// words such labels are made of.
func namesSomething(t string) bool {
	for _, w := range strings.FieldsFunc(strings.ToLower(t), func(r rune) bool { return !unicode.IsLetter(r) }) {
		if len([]rune(w)) >= 3 && !labelWords[w] {
			return true
		}
	}
	return false
}

var labelWords = map[string]bool{"ova": true, "oad": true, "ona": true, "special": true, "specials": true, "extra": true, "extras": true,
	"episode": true, "part": true, "season": true, "bonus": true, "recap": true, "preview": true, "picture": true, "drama": true}

var reGenericEpisode = regexp.MustCompile(`(?i)^\s*(?:episode|ep\.?|special)\s*\d+\s*$`)

// storeSeasonIDs records each season's own AniList and MyAnimeList ids. AniList models
// every TV season as its own entry and AniSkip looks skip times up by that entry's MAL id,
// but library seasons follow TMDB's numbering, which can differ from AniList's chain of
// sequels (split cours, arcs). So a season gets the ids only when the two agree on it:
// TMDB lists the same episode count (one off allowed, for an OVA AniList counts in), or,
// with no TMDB season to compare (or TMDB split differently from the folders), every file
// in it fits inside the AniList entry. When the folders split AniList's seasons (see
// layout.go), a season gets the ids of the AniList entry it covers exactly, from its
// first episode, and none otherwise. A season that stops agreeing loses the ids, so it
// never borrows another season's times.
func (s *Service) storeSeasonIDs(ctx context.Context, series *model.Item, primary, secondary *Result, layouts map[*Result]*seasonLayout, lengths map[int]int) {
	var al, other *Result
	for _, r := range []*Result{primary, secondary} {
		switch {
		case r == nil:
		case r.Provider == "anilist":
			al = r
		case other == nil:
			other = r
		}
	}
	if al == nil || len(al.Seasons) == 0 {
		return
	}
	seasons, err := s.store.Children(ctx, series.ID, model.TypeSeason)
	if err != nil {
		return
	}
	alLayout := layouts[al]
	for _, se := range seasons {
		if se.IndexAired == nil || *se.IndexAired < 1 {
			continue
		}
		n := *se.IndexAired
		var si SeasonInfo
		trusted := false
		if alLayout != nil && alLayout.split {
			if ps, ok := alLayout.wholeSeason(al, n, lengths[n]); ok && lengths[n] > 0 {
				if p := seasonInfo(al, ps); p != nil && p.ProviderID != "" {
					si, trusted = *p, true
				}
			}
		} else {
			if n > len(al.Seasons) {
				continue
			}
			si = al.Seasons[n-1]
			if si.Number != n || si.ProviderID == "" {
				continue
			}
			otherSplit := other != nil && layouts[other] != nil && layouts[other].split
			if o := seasonInfo(other, n); o != nil && o.EpisodeCount > 0 && !otherSplit {
				d := o.EpisodeCount - si.EpisodeCount
				trusted = si.EpisodeCount > 0 && d >= -1 && d <= 1
			} else {
				maxIdx := 0
				if eps, err := s.store.Children(ctx, se.ID, model.TypeEpisode); err == nil {
					for _, e := range eps {
						if !e.IsVirtual && e.IndexAired != nil && *e.IndexAired > maxIdx {
							maxIdx = *e.IndexAired
						}
					}
				}
				trusted = maxIdx > 0 && si.EpisodeCount > 0 && maxIdx <= si.EpisodeCount
			}
		}
		if !trusted {
			_ = s.store.DeleteProviderIDs(ctx, se.ID, "anilist", "mal")
			continue
		}
		before, _ := s.store.ProviderID(ctx, se.ID, "mal")
		ids := map[string]string{"anilist": si.ProviderID, "mal": si.MalID}
		if err := s.store.SetProviderIDs(ctx, se.ID, ids); err != nil {
			slog.Warn("metadata: season ids", "series", series.Title, "season", n, "err", err)
			continue
		}
		if si.MalID != "" && si.MalID != before && s.OnSeasonMal != nil {
			s.OnSeasonMal(se.ID)
		}
	}
}

func seasonInfo(r *Result, n int) *SeasonInfo {
	if r == nil {
		return nil
	}
	for i := range r.Seasons {
		if r.Seasons[i].Number == n {
			return &r.Seasons[i]
		}
	}
	return nil
}

// createPlaceholders adds virtual seasons/episodes for everything the providers list
// that the library does not have, so the UI can show "missing" and "unaired" entries
// (Jellyfin-style). Regular seasons are always created; Specials (season 0) only when
// the library already has a Specials season with at least one real file, because
// provider specials lists are long and mostly recaps/shorts. Placeholders share the
// GUIDs the scanner uses, so an arriving file flips the same row to real.
//
// The seasons and their lengths come from src alone (placeholderSource: TMDB whenever it
// matched); other only lends titles for episodes src has no data for. An episode a file
// covers in another way (a multi-episode file's range, a title claimed in claimed) gets
// no placeholder.
//
// When the library's seasons split the provider's differently (layout.go: JJK's three
// season folders against TMDB's one season of 59), the folders win: a season gets
// placeholders only for gaps up to its last real episode, the last real season also for
// what the provider has after it in the same provider season, and later provider seasons
// become the seasons after the last real one. Nothing duplicates a real season.
func (s *Service) createPlaceholders(ctx context.Context, series *model.Item, seasons []model.Item, src, other *Result, fetch func(*Result, int) *Season, layouts map[*Result]*seasonLayout, lengths map[int]int, claimed map[int]map[int]bool) {
	if src == nil || len(src.Seasons) == 0 {
		return
	}
	layoutOf := func(r *Result) *seasonLayout {
		if l := layouts[r]; l != nil {
			return l
		}
		return layoutFor(r, lengths)
	}
	lay := layoutOf(src)
	bySeason := map[int]*model.Item{}
	for i := range seasons {
		n := 1
		if seasons[i].IndexAired != nil {
			n = *seasons[i].IndexAired
		}
		bySeason[n] = &seasons[i]
	}
	// episodeAt finds provider data for library (season, episode n) through the layout.
	episodeAt := func(season, n int) *EpisodeResult {
		for _, r := range []*Result{src, other} {
			if r == nil {
				continue
			}
			ps, pe, ok := layoutOf(r).toProvider(r, season, n)
			if !ok {
				continue
			}
			if se := fetch(r, ps); se != nil {
				for k := range se.Episodes {
					if se.Episodes[k].Episode == pe {
						return &se.Episodes[k]
					}
				}
			}
		}
		return nil
	}
	type plan struct {
		number, count int
		poster        string
	}
	var plans []plan
	hasSpecials := func() bool {
		sp, ok := bySeason[0]
		if !ok {
			return false
		}
		eps, err := s.store.Children(ctx, sp.ID, model.TypeEpisode)
		return err == nil && len(eps) > 0
	}
	// seasonCount is a provider season's episode count, or its list's length when longer.
	seasonCount := func(si SeasonInfo) int {
		count := si.EpisodeCount
		if se := fetch(src, si.Number); se != nil && len(se.Episodes) > count {
			count = len(se.Episodes)
		}
		return count
	}
	if lay.split {
		for _, si := range src.Seasons {
			if si.Number == 0 && hasSpecials() {
				plans = append(plans, plan{number: 0, count: seasonCount(si), poster: si.Poster})
			}
		}
		for n := 1; n <= lay.last; n++ {
			count := lengths[n]
			if n == lay.last {
				count += lay.tail
			}
			plans = append(plans, plan{number: n, count: count})
		}
		for n := lay.last + 1; ; n++ {
			ps, ok := lay.beyond[n]
			if !ok {
				break
			}
			si := seasonInfo(src, ps)
			if count := seasonCount(*si); count > 0 {
				plans = append(plans, plan{number: n, count: count, poster: si.Poster})
			}
		}
	} else {
		for _, si := range src.Seasons {
			if si.Number == 0 && !hasSpecials() {
				continue
			}
			count := seasonCount(si)
			if d := lay.shift[si.Number]; d > 0 && count > d {
				count -= d // the provider's first d are not this season's (by air date)
			}
			if _, ok := bySeason[si.Number]; !ok && count == 0 {
				continue // announced season with no episodes yet: nothing to show
			}
			plans = append(plans, plan{number: si.Number, count: count, poster: si.Poster})
		}
	}

	keep := map[string]bool{}
	created := 0
	for _, pl := range plans {
		seasonGUID := fmt.Sprintf("%s:season:%d", series.GUID, pl.number)
		keep[seasonGUID] = true
		season, ok := bySeason[pl.number]
		if !ok {
			title := fmt.Sprintf("Season %d", pl.number)
			if pl.number == 0 {
				title = "Specials"
			}
			n := pl.number
			it := &model.Item{ID: newID(), GUID: seasonGUID, LibraryID: series.LibraryID, Type: model.TypeSeason, ParentID: &series.ID, Title: title, IndexAired: &n}
			stored, made, err := s.store.EnsureVirtualItem(ctx, it)
			if err != nil {
				slog.Warn("metadata: creating virtual season", "series", series.Title, "season", pl.number, "err", err)
				continue
			}
			if made && pl.poster != "" {
				s.fetchImage(ctx, stored.ID, "poster", pl.poster)
			}
			season = stored
			bySeason[pl.number] = season
		}
		// What the season already holds, by episode number; a file with only an absolute
		// number ("Show - 03.mkv") counts as that episode, as the shadow cleanup does,
		// and a multi-episode file (S01E01-E03) as every episode in its range.
		existing := map[int]bool{}
		if eps, err := s.store.Children(ctx, season.ID, model.TypeEpisode); err == nil {
			for _, e := range eps {
				switch {
				case e.IndexAired != nil:
					existing[*e.IndexAired] = true
					if !e.IsVirtual && e.IndexAiredEnd != nil && *e.IndexAiredEnd-*e.IndexAired <= maxEpisodeSpan {
						for n := *e.IndexAired + 1; n <= *e.IndexAiredEnd; n++ {
							existing[n] = true
						}
					}
				case e.IndexAbsolute != nil && !e.IsVirtual:
					existing[*e.IndexAbsolute] = true
				}
			}
		}
		for n := 1; n <= pl.count; n++ {
			guid := fmt.Sprintf("%s:s%02de%04d", series.GUID, pl.number, n)
			if claimed[pl.number][n] {
				continue // a file under another number is this episode (by its title)
			}
			keep[guid] = true
			if existing[n] {
				continue
			}
			hit := episodeAt(pl.number, n)
			sn, en := pl.number, n
			it := &model.Item{ID: newID(), GUID: guid, LibraryID: series.LibraryID, Type: model.TypeEpisode, ParentID: &season.ID, Title: fmt.Sprintf("Episode %d", n), IndexAired: &en, SeasonAired: &sn}
			if hit != nil && hit.Title != "" {
				it.Title = lay.titleFor(sn, en, hit)
			}
			stored, made, err := s.store.EnsureVirtualItem(ctx, it)
			if err != nil || !made {
				continue
			}
			if hit != nil {
				_ = s.store.UpdateItemMetadata(ctx, stored.ID, store.ItemMetadata{Title: it.Title, Overview: hit.Overview, Premiered: hit.AirDate})
				if hit.Thumb != "" {
					s.fetchImage(ctx, stored.ID, "thumb", hit.Thumb)
				}
			}
			created++
		}
	}
	if dropped, err := s.store.DeleteVirtualChildren(ctx, series.ID, keep); err == nil && dropped > 0 {
		slog.Info("metadata: stale placeholders removed", "series", series.Title, "count", dropped)
	}
	// A file that arrived under a different GUID (absolute numbering) or covers several
	// episodes now covers its placeholder: drop the placeholder rather than list the
	// episode twice.
	if dropped, err := s.store.DeleteShadowedPlaceholders(ctx, series.ID); err == nil && dropped > 0 {
		slog.Info("metadata: shadowed placeholders removed", "series", series.Title, "count", dropped)
	}
	if created > 0 {
		slog.Info("metadata: placeholders created", "series", series.Title, "count", created)
	}
}

func newID() string { return uuid.NewString() }

// UseFFmpeg lets the service grab frames for episodes that have no still.
func (s *Service) UseFFmpeg(ff *ffmpeg.FFmpeg) { s.ff = ff }

// fillStills grabs a frame for every episode of a series (or the film itself when it has
// neither a thumb nor a backdrop), and every extra of either (trailers, openings, shorts:
// no provider has a picture of those, and their rows had none), that still has no thumb.
// Cheap when nothing is missing.
func (s *Service) fillStills(ctx context.Context, it *model.Item) {
	if s.ff == nil {
		return
	}
	var targets []model.Item
	switch it.Type {
	case model.TypeSeries:
		seasons, err := s.store.Children(ctx, it.ID, model.TypeSeason)
		if err != nil {
			return
		}
		for _, se := range seasons {
			eps, err := s.store.Children(ctx, se.ID, model.TypeEpisode)
			if err != nil {
				return
			}
			targets = append(targets, eps...)
		}
	case model.TypeMovie:
		if b, err := s.store.GetItemImage(ctx, it.ID, "backdrop"); err == nil && b == nil {
			targets = []model.Item{*it}
		}
	default:
		return
	}
	if extras, err := s.store.Children(ctx, it.ID, model.TypeExtra); err == nil {
		targets = append(targets, extras...)
	}
	made := 0
	for i := range targets {
		if targets[i].IsVirtual {
			continue
		}
		if img, err := s.store.GetItemImage(ctx, targets[i].ID, "thumb"); err != nil || img != nil {
			continue
		}
		img, err := stills.Grab(ffmpeg.Background(ctx), s.ff, s.store, s.cfg, targets[i].ID) // a refresh's, nobody waits
		if err != nil {
			slog.Warn("metadata: frame still failed", "item", targets[i].Title, "err", err)
			continue
		}
		if img != nil {
			made++
		}
	}
	if made > 0 {
		slog.Info("metadata: frame stills made", "item", it.Title, "count", made)
	}
}

// fetchImage downloads an image into the cache and records it: photos (poster, backdrop,
// thumb) as JPEG, logos as PNG so their transparency survives. Already-cached files from
// the same URL in the same format are kept.
func (s *Service) fetchImage(ctx context.Context, itemID, typ, srcURL string) {
	s.fetchImages(ctx, itemID, typ, []string{srcURL}, false)
}

// fetchImageFrom is fetchImage with the pictures to fall back on after the first (a
// Result's Fallbacks): the next is tried when one is gone from its provider (404, 403,
// 410), and for a poster narrower than PosterFloor, until one is not.
func (s *Service) fetchImageFrom(ctx context.Context, itemID, typ string, srcs []string) {
	s.fetchImages(ctx, itemID, typ, srcs, false)
}

// WiderLogo fetches a title's logo again that was kept at the size taken before (w500).
// It says whether there was one to fetch.
func (s *Service) WiderLogo(ctx context.Context, img store.ItemImage) bool {
	wider := strings.Replace(img.SourceURL, "/t/p/w500/", "/t/p/"+logoSize+"/", 1)
	if img.Type != "logo" || img.Locked || wider == img.SourceURL {
		return false
	}
	s.fetchImage(ctx, img.ItemID, "logo", wider)
	return true
}

// SetImage stores art the admin chose (any https URL) and locks it, so refreshes keep it.
func (s *Service) SetImage(ctx context.Context, itemID, typ, srcURL string) error {
	s.fetchImageOpt(ctx, itemID, typ, srcURL, true)
	img, err := s.store.GetItemImage(ctx, itemID, typ)
	if err != nil {
		return err
	}
	if img == nil || img.SourceURL != srcURL {
		return fmt.Errorf("could not fetch %s", srcURL)
	}
	return nil
}

// PosterFloor is the narrowest poster a title keeps while its providers have another:
// the next one is tried, and the widest taken when none reaches it. Measured on this
// library's titles (2026-12-18): AniList's covers, every anime's poster, were 225 to 460
// px wide (438 on average, 77 titles, each also known to TMDB); TMDB's posters 1806 on
// average and up to 2000. A phone shows a poster across its whole screen (1080 to 1440
// px), where one under about 700 px is stretched to mush (as TMDB's 780 px rendition was
// before originals were taken).
const PosterFloor = 700

// maxLocalArt is the most a picture beside the media may hold.
const maxLocalArt = 20 << 20

// maxRemoteArt is the most a picture from a provider may hold: TMDB's largest originals
// are a few megabytes. A larger one is refused, not cut at the limit and kept (its header
// still read as a picture's).
const maxRemoteArt = 20 << 20

// errImageGone: the provider says the picture is not there (404, 403, 410). Providers do
// send addresses of pictures they no longer serve; the next one is tried.
var errImageGone = errors.New("the picture is not there")

// readImageSource fetches an image's bytes: over HTTP, or from disk for "file://<path>"
// sources (artwork next to the media: poster.jpg, fanart.jpg, episode thumbs). A local
// source may carry "#<mtime>" so a replaced file counts as a new source.
func (s *Service) readImageSource(ctx context.Context, srcURL string) ([]byte, error) {
	if local, ok := strings.CutPrefix(srcURL, "file://"); ok {
		if i := strings.LastIndex(local, "#"); i > 0 {
			local = local[:i]
		}
		// Only artwork in a library's own folders, where the library's own scan found it: an
		// address a provider answered with is never a file of the server's (a provider's
		// "file:///config/…" was read), and artwork symlinked out of the media folders, a
		// pipe in its place or one larger than 20 MB is not read either. Checked of the file
		// that was opened: a name checked and then opened again could be another file.
		libs, err := s.store.ListLibraries(ctx)
		if err != nil {
			return nil, err
		}
		roots := make([]string, 0, len(libs))
		for _, l := range libs {
			roots = append(roots, l.Root)
		}
		return safefs.ReadUnder(local, maxLocalArt, roots...)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, srcURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent)
	resp, err := s.images.Do(req)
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
	data, err := io.ReadAll(io.LimitReader(resp.Body, maxRemoteArt+1))
	if err != nil {
		return nil, err
	}
	if len(data) > maxRemoteArt {
		return nil, fmt.Errorf("larger than %d MB", maxRemoteArt>>20)
	}
	return data, nil
}

// fetchImageOpt downloads one image into the cache. A locked image (admin's choice) is
// kept unless force is set, which is how the admin replaces it.
func (s *Service) fetchImageOpt(ctx context.Context, itemID, typ, srcURL string, force bool) {
	s.fetchImages(ctx, itemID, typ, []string{srcURL}, force)
}

// fetchImages downloads the first picture of srcs that can be had (see fetchImageFrom)
// into the cache. A locked image (admin's choice) is kept unless force is set.
func (s *Service) fetchImages(ctx context.Context, itemID, typ string, srcs []string, force bool) {
	var list []string
	for _, u := range srcs {
		if u != "" && !slices.Contains(list, u) {
			list = append(list, u)
		}
	}
	if len(list) == 0 {
		return
	}
	lf := localFirstOf(ctx)
	beside := strings.HasPrefix(list[0], "file://") // a picture beside the media
	if lf != nil && beside {
		lf.offer(imageKey{itemID, typ}, list[0])
	}
	dir := filepath.Join(s.cfg.ImagesDir(), itemID)
	ext := ".jpg"
	if typ == "logo" {
		ext = ".png"
	}
	path := filepath.Join(dir, typ+ext)
	narrow := 0 // how wide the backdrop is that only a wider one replaces
	if existing, err := s.store.GetItemImage(ctx, itemID, typ); err == nil && existing != nil {
		if existing.Locked && !force {
			return
		}
		// A provider's picture over one beside the media: held back while the lookup lays
		// the local ones (localFirst).
		if lf != nil && !force && !beside && strings.HasPrefix(existing.SourceURL, "file://") {
			lf.hold(imageKey{itemID, typ}, list)
			return
		}
		at := slices.Index(list, existing.SourceURL)
		// A poster under the floor with another after it to try is looked at again (one
		// saved before the floor was: an anime's AniList cover, TMDB's behind it).
		small := typ == "poster" && existing.Width > 0 && existing.Width < PosterFloor && at >= 0 && at < len(list)-1
		// A narrow backdrop with another in front of it now (BannerPick): that one, if it is
		// the wider.
		if typ == "backdrop" && at > 0 && !force && existing.Width > 0 && existing.Width < BannerWidth {
			small, narrow = true, existing.Width
		}
		if at >= 0 && !small && filepath.Ext(existing.Path) == ext && !s.replaceImages.Load() {
			if _, err := os.Stat(existing.Path); err == nil {
				// The admin picked the image already in use: nothing to download, but
				// it is their choice now, so the next refresh must not replace it.
				if force && !existing.Locked {
					existing.Locked = true
					if err := s.store.SetItemImage(ctx, *existing); err != nil {
						slog.Warn("metadata: keeping the chosen image", "item", itemID, "type", typ, "err", err)
					}
				}
				return
			}
		}
	}
	var got *fetchedImage
	for i, src := range list {
		f, err := s.downloadImage(ctx, src, ext)
		if err != nil {
			slog.Warn("metadata: image download failed", "url", src, "err", err)
			if errors.Is(err, errImageGone) && i < len(list)-1 {
				continue
			}
			break
		}
		if got == nil || f.cfg.Width > got.cfg.Width {
			got = f
		}
		if typ != "poster" || got.cfg.Width >= PosterFloor {
			break
		}
	}
	if got == nil || got.cfg.Width <= narrow {
		return
	}
	if err := safefs.MkdirAll(dir, 0o755); err != nil {
		slog.Warn("metadata: image cache dir", "err", err)
		return
	}
	// A unique temp file: two refreshes of the same item can save the same image at once.
	if err := safefs.WriteFileAtomic(path, got.data, 0o644); err != nil {
		return
	}
	dropResizedVariants(dir, typ)
	if err := s.store.SetItemImage(ctx, store.ItemImage{ItemID: itemID, Type: typ, Path: path, Width: got.cfg.Width, Height: got.cfg.Height, SourceURL: got.src, Locked: force}); err != nil {
		slog.Warn("metadata: recording image", "item", itemID, "type", typ, "err", err)
	}
}

// fetchedImage is a picture downloaded and made ready to keep.
type fetchedImage struct {
	src  string
	data []byte // as it is kept: JPEG, or PNG for a logo
	cfg  image.Config
}

// downloadImage fetches one picture and makes it what is kept for kind ext (".jpg", or
// ".png" for a logo). It is decoded whole once, here: a header that reads as a picture's
// says nothing of the rest, and a download cut short or a broken file was kept as it
// came, then failed at every resize. One costs a decode per download.
func (s *Service) downloadImage(ctx context.Context, src, ext string) (*fetchedImage, error) {
	data, err := s.readImageSource(ctx, src)
	if err != nil {
		return nil, err
	}
	cfg, format, err := imaging.CheckConfig(data) // refuses decompression bombs before decoding
	if err != nil {
		return nil, fmt.Errorf("undecodable image: %w", err)
	}
	img, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil, fmt.Errorf("undecodable image: %w", err)
	}
	want := "jpeg"
	if ext == ".png" {
		want = "png"
	}
	if format != want {
		var buf bytes.Buffer
		if want == "png" {
			err = png.Encode(&buf, img)
		} else {
			err = jpeg.Encode(&buf, img, &jpeg.Options{Quality: 90})
		}
		if err != nil {
			return nil, err
		}
		data = buf.Bytes()
	}
	return &fetchedImage{src: src, data: data, cfg: cfg}, nil
}

// dropResizedVariants removes the resized copies (<type>.w<px>.jpg, or .png for logos,
// which keep their transparency) made from the previous image of that type. Only .jpg
// used to be removed, so a new logo kept being served at every width a client had
// already asked for.
func dropResizedVariants(dir, typ string) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	for _, e := range entries {
		n := e.Name()
		rest, ok := strings.CutPrefix(n, typ+".w")
		if !ok {
			continue
		}
		digits, ext, ok := strings.Cut(rest, ".")
		if !ok || (ext != "jpg" && ext != "png") || digits == "" || strings.Trim(digits, "0123456789") != "" {
			continue
		}
		safefs.Remove(filepath.Join(dir, n))
	}
}
