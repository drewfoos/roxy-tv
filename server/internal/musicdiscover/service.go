// Package musicdiscover is music Discover: rows of songs, albums and artists the library
// does not have, suggested by a music source the owner set up (internal/musicsource,
// docs/api/music-source.md), and the getting of one song at a time.
//
// The source only ever suggests and fetches. What is shown is decided here: everything
// is checked against the library with the imported history's own matcher, against what
// the profile said it does not want, and against what it is already getting. A song that
// was fetched is found by a scan of the music folders, never by a path the source names.
package musicdiscover

import (
	"context"
	"errors"
	"log/slog"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// settingsKey is where the source's address and key are saved.
const settingsKey = "music-source"

// How long things stand.
const (
	// RowsLife: how long a profile's rows stand. Older ones are still answered at once,
	// and made again behind the answer.
	RowsLife = 12 * time.Hour
	// pageLife: how long an artist's or an album's page, and the songs like a song, are
	// kept: they do not change by the hour, and every one is a call to the source.
	pageLife = 24 * time.Hour
	// searchLife: how long what a search found is kept (typing a word again, going back).
	searchLife = 10 * time.Minute
	// probeEvery: how often a source that has not answered yet is asked what it is.
	probeEvery = time.Minute
	// saveWait: how long a save of the source's settings waits for the source to say
	// what it is, so that the answer to the save can say whether it does.
	saveWait = 4 * time.Second
)

// Service is music Discover for one server.
type Service struct {
	store    *store.Store
	music    *music.Service
	cfg      *config.Config
	cacheDir string // pictures read from the source (pictures.go)

	mu     sync.Mutex
	saved  musicsource.Config
	client *musicsource.Client
	about  *musicsource.About // what the source last said it is (nil: it has not answered since it was set)
	// problem: why the source's last call gave nothing ("away", "key", "later"), "" when it answered.
	problem string
	// heldUntil: the source said "later" for this long (a resolve it holds back): what nobody waits for does not ask
	// it again before then (the making of the rows does, when they are next made).
	heldUntil time.Time
	life      context.Context
	// gen counts the sources there have been: what was asked of one is not kept for the next.
	gen      int
	profiles map[string]*profile
	seen     map[string]Card // what was shown, by ref: a get names its song by ref alone
	keys     map[string]bool // the picture keys the source named: only those are asked of it
	artists  *kept[*musicsource.ArtistPage]
	albums   *kept[*musicsource.AlbumPage]
	similar  *kept[[]musicsource.Song]
	found    *kept[*musicsource.Found]
	refs     *kept[string] // a library artist's ref at the source ("" = the source does not know them)

	kick     chan struct{}      // wakes the tracker
	progress map[string]float64 // how far each fetch is, by get
	unseen   map[string]int     // how often a get that arrived was not found in the library
	waiting  sync.WaitGroup     // background work a test waits for (rows being made, a probe)
	pics     pictures

	// Scan reads the music folders now (set by the server: the music scanner's own pass).
	Scan func(ctx context.Context)
	// Now is the time (tests move it).
	Now func() time.Time
}

// New makes the service; Start begins its background work. cacheDir is where the
// pictures read from the source are kept (inside the server's cache).
func New(st *store.Store, ms *music.Service, cfg *config.Config, cacheDir string) *Service {
	s := &Service{
		store: st, music: ms, cfg: cfg, cacheDir: cacheDir, life: context.Background(),
		profiles: map[string]*profile{}, seen: map[string]Card{}, keys: map[string]bool{},
		kick: make(chan struct{}, 1), progress: map[string]float64{}, unseen: map[string]int{},
		Now: time.Now,
	}
	s.pics.init()
	s.forgetLocked()
	s.load(context.Background())
	return s
}

// forgetLocked drops everything that was read from a source (s.mu held, or nobody else
// has the service yet).
func (s *Service) forgetLocked() {
	s.gen++
	s.profiles = map[string]*profile{}
	s.seen, s.keys = map[string]Card{}, map[string]bool{}
	s.artists = newKept[*musicsource.ArtistPage](pageLife, 500)
	s.albums = newKept[*musicsource.AlbumPage](pageLife, 500)
	s.similar = newKept[[]musicsource.Song](pageLife, 500)
	s.found = newKept[*musicsource.Found](searchLife, 300)
	s.refs = newKept[string](7*24*time.Hour, 2000)
	s.about, s.problem = nil, ""
}

// load builds the client from the saved setting, falling back to the environment.
func (s *Service) load(ctx context.Context) {
	cfg := musicsource.Config{URL: s.cfg.MusicSourceURL, APIKey: s.cfg.MusicSourceKey}
	if _, err := s.store.GetSetting(ctx, settingsKey, &cfg); err != nil {
		slog.Warn("music discover: the source's settings are unreadable; using the environment", "err", err)
	}
	cfg.URL = strings.TrimRight(strings.TrimSpace(cfg.URL), "/")
	s.mu.Lock()
	s.saved, s.client = cfg, musicsource.New(cfg)
	s.mu.Unlock()
	if s.client != nil {
		slog.Info("music discover: a music source is set", "url", cfg.URL)
	}
}

// Settings is the source's address and key as saved (the caller masks the key).
func (s *Service) Settings() musicsource.Config {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.saved
}

// Save keeps the source's address and key and begins with it: what the source before it
// said is forgotten, and when the address is another, so is what it said of the
// history's songs, and what it was fetching ends (a ref and a fetch are one source's).
// The new source is asked what it is at once, for a few seconds at most: whoever saved
// it is told whether it answers (On), and the apps show Discover from then. One that
// does not answer in that time is asked again behind, every minute.
func (s *Service) Save(ctx context.Context, cfg musicsource.Config) error {
	cfg.URL = strings.TrimRight(strings.TrimSpace(cfg.URL), "/")
	cfg.APIKey = strings.TrimSpace(cfg.APIKey)
	was := s.Settings()
	if err := s.store.SetSetting(ctx, settingsKey, cfg); err != nil {
		return err
	}
	if !sameAddress(was.URL, cfg.URL) {
		if err := s.store.ForgetMusicSource(ctx, "source_changed", s.Now()); err != nil {
			return err
		}
	}
	s.mu.Lock()
	s.saved, s.client = cfg, musicsource.New(cfg)
	s.forgetLocked()
	c, gen := s.client, s.gen
	s.mu.Unlock()
	if c != nil {
		first, cancel := context.WithTimeout(ctx, saveWait)
		answered := s.probe(first, c, gen)
		cancel()
		if answered {
			return nil
		}
	}
	s.probeSoon()
	return nil
}

// sameAddress: the same address, ignoring case, spaces and a trailing slash.
func sameAddress(a, b string) bool {
	norm := func(s string) string { return strings.ToLower(strings.TrimRight(strings.TrimSpace(s), "/")) }
	return norm(a) == norm(b)
}

// SameAddress is sameAddress for the settings' handlers: a saved key is used only for
// the saved address.
func SameAddress(a, b string) bool { return sameAddress(a, b) }

// Test asks a source what it is, with an address and a key that need not be saved.
func (s *Service) Test(ctx context.Context, cfg musicsource.Config) (*musicsource.About, error) {
	c := musicsource.New(cfg)
	if c == nil {
		return nil, errors.New("An address that starts with http:// or https://, and a key, are needed.")
	}
	return c.About(ctx)
}

// Configured: a source is set.
func (s *Service) Configured() bool {
	if s == nil {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.client != nil
}

// On: a source is set and has answered since it was set (or since the server started).
// It is what the apps go by to show Discover at all: an address that was mistyped shows
// nothing, a source that went away later still shows its old rows.
func (s *Service) On() bool {
	if s == nil {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.client != nil && s.about != nil
}

// longest is the longest song the source says it fetches, in seconds (0: it does not say,
// or has not answered yet). A longer song is not suggested: a get of it would only fail.
func (s *Service) longest() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.about == nil {
		return 0
	}
	return int(s.about.Limits.Seconds)
}

// How a source that says "later" to a resolve is asked again. A source that reads its
// catalogue at a pace answers a first asking so when it could not read every song in
// time, and the same asking again from what it kept.
const (
	// resolveAgain: how many more times the same songs are asked about.
	resolveAgain = 3
	// resolveWait: the longest "later" that is waited out; a source holding back for
	// longer is left alone until the rows are next made.
	resolveWait = time.Minute
)

// resolve asks the source what it knows of songs, and again, after the while it names,
// when it says "later" for a short while. Only for work nobody waits for (the making of
// rows): a page never waits here. How it went in the end is noted (heard).
func (s *Service) resolve(ctx context.Context, c *musicsource.Client, gen int, seeds []musicsource.Seed) ([]*musicsource.Song, error) {
	for asked := 0; ; asked++ {
		songs, err := c.Resolve(ctx, seeds)
		var later *musicsource.Later
		if !errors.As(err, &later) || asked >= resolveAgain || later.RetryAfter > resolveWait {
			s.heard(gen, err)
			return songs, err
		}
		t := time.NewTimer(later.RetryAfter)
		select {
		case <-ctx.Done():
			t.Stop()
			return nil, ctx.Err()
		case <-t.C:
		}
	}
}

// source is the client and what the source said it is, with the count of sources so far
// (nil client: none is set).
func (s *Service) source() (*musicsource.Client, *musicsource.About, int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.client, s.about, s.gen
}

// SourceState is what the apps are told of the source.
type SourceState struct {
	Name string `json:"name,omitempty"`
	// Problem: why it gave nothing when it was last asked: "away" (no answer), "key" (it
	// refused the key), "later" (it is holding back). Absent when it answered.
	Problem string `json:"problem,omitempty"`
	// CanGet, CanSearch: what it can do of what a page offers.
	CanGet    bool `json:"canGet"`
	CanSearch bool `json:"canSearch"`
}

func (s *Service) sourceState() SourceState {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := SourceState{Problem: s.problem}
	if s.about != nil {
		out.Name, out.CanGet, out.CanSearch = s.about.Name, s.about.Does("fetch"), s.about.Does("search")
	}
	return out
}

// heard notes how a call to the source of generation gen went: it answered, or why not.
// The error itself is logged by whoever made the call. Told only of calls that were
// made: an answer from what was kept says nothing of how the source is now.
func (s *Service) heard(gen int, err error) {
	var later *musicsource.Later
	problem := ""
	var until time.Time
	switch {
	case err == nil, errors.Is(err, musicsource.ErrNotFound), errors.Is(err, musicsource.ErrUnsupported):
	case errors.Is(err, context.Canceled):
		return // whoever asked left: that says nothing of the source
	case errors.Is(err, musicsource.ErrKey):
		problem = "key"
	case errors.As(err, &later):
		problem = "later"
		until = s.Now().Add(later.RetryAfter)
	default:
		problem = "away"
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if gen == s.gen {
		s.problem, s.heldUntil = problem, until
	}
}

// Start begins the background work, all of which ends with ctx: asking a new source what
// it is, the tracker of the gets under way (gets.go), and a daily tidying.
func (s *Service) Start(ctx context.Context) {
	s.mu.Lock()
	s.life = ctx
	s.mu.Unlock()
	s.probeSoon()
	s.startTracker(ctx)
	safe.Work("music discover: the daily tidying", func() {
		wait := 10 * time.Minute
		for {
			select {
			case <-ctx.Done():
				return
			case <-time.After(wait):
			}
			wait = 24 * time.Hour
			_ = safe.Do("music discover: the daily tidying", nil, func() { s.tidy(ctx) })
		}
	})
}

// tidy removes the gets that ended long ago and the pictures nothing asked for in a while.
func (s *Service) tidy(ctx context.Context) {
	if n, err := s.store.TrimMusicGets(ctx, s.Now().Add(-getsKept)); err != nil && ctx.Err() == nil {
		slog.Warn("music discover: old gets were not removed", "err", err)
	} else if n > 0 {
		slog.Info("music discover: old gets removed", "gets", n)
	}
	if n := s.pics.sweep(s.cacheDir, s.Now().Add(-picturesKept)); n > 0 {
		slog.Info("music discover: pictures nothing asked for in a while removed", "files", n)
	}
}

// probeSoon asks the source what it is, in the background, again every probeEvery until
// it answers (or another source is set, or the server stops).
func (s *Service) probeSoon() {
	c, _, gen := s.source()
	if c == nil {
		return
	}
	s.mu.Lock()
	life := s.life
	s.mu.Unlock()
	s.waiting.Add(1)
	safe.Work("music discover: asking the source what it is", func() {
		defer s.waiting.Done()
		for {
			done := false
			_ = safe.Do("music discover: asking the source what it is", nil, func() { done = s.probe(life, c, gen) })
			if done {
				return
			}
			select {
			case <-life.Done():
				return
			case <-time.After(probeEvery):
			}
			if _, _, now := s.source(); now != gen {
				return
			}
		}
	})
}

// probe asks once; true when there is nothing more to ask (it answered, or it is not the
// source any more).
func (s *Service) probe(ctx context.Context, c *musicsource.Client, gen int) bool {
	about, err := c.About(ctx)
	s.heard(gen, err)
	if err != nil {
		if ctx.Err() == nil {
			slog.Warn("music discover: the source did not say what it is", "err", err)
		}
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if gen != s.gen {
		return true
	}
	if s.about == nil {
		slog.Info("music discover: the source answered", "name", about.Name, "version", about.Version)
	}
	s.about = about
	return true
}

// Wait waits for the background work a request began (rows being made, the source being
// asked what it is). Tests only.
func (s *Service) Wait() { s.waiting.Wait() }

// ---- what is kept of the source's answers ----

// kept is a small bounded memory with an age: a courtesy to the source, not state.
type kept[T any] struct {
	mu   sync.Mutex
	life time.Duration
	max  int
	data map[string]keptEntry[T]
}

type keptEntry[T any] struct {
	v  T
	at time.Time
}

func newKept[T any](life time.Duration, max int) *kept[T] {
	return &kept[T]{life: life, max: max, data: map[string]keptEntry[T]{}}
}

func (k *kept[T]) get(key string, now time.Time) (T, bool) {
	k.mu.Lock()
	defer k.mu.Unlock()
	e, ok := k.data[key]
	if !ok || now.Sub(e.at) > k.life {
		var none T
		return none, false
	}
	return e.v, true
}

func (k *kept[T]) put(key string, v T, now time.Time) {
	k.mu.Lock()
	defer k.mu.Unlock()
	if len(k.data) >= k.max {
		for old, e := range k.data { // the aged first, then whatever comes up
			if now.Sub(e.at) > k.life || len(k.data) >= k.max {
				delete(k.data, old)
			}
			if len(k.data) < k.max/2 {
				break
			}
		}
	}
	k.data[key] = keptEntry[T]{v: v, at: now}
}

// seenMax, keysMax: how many songs shown and picture keys named are remembered before
// the memory is begun again.
const (
	seenMax = 20000
	keysMax = 50000
)

// remember notes cards that are about to be shown: a get that names one of them by its
// ref finds its title and artist here, and their pictures may be asked of the source.
func (s *Service) remember(cards []Card) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, c := range cards {
		if c.Art != "" {
			if len(s.keys) >= keysMax {
				s.keys = map[string]bool{}
			}
			s.keys[c.Art] = true
		}
		if c.Ref == "" {
			continue
		}
		if len(s.seen) >= seenMax {
			s.seen = map[string]Card{}
		}
		c.Get, c.Track, c.track, c.Why, c.InLibrary = nil, nil, "", "", false
		s.seen[c.Kind+":"+c.Ref] = c
	}
}

// shown is a card that was shown, by its kind and ref.
func (s *Service) shown(kind, ref string) (Card, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.seen[kind+":"+ref]
	return c, ok
}
