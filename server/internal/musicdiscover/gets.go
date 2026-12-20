package musicdiscover

import (
	"context"
	"errors"
	"log/slog"
	"time"

	"github.com/google/uuid"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Getting a song. A get is asked of the source as one fetch of one song; the source says
// how it stands when asked (the tracker asks while a get is under way, and never
// otherwise); when the source says it is done, the music folders are read and the song
// is found there by its title and artists, as any other song is. Nothing the source says
// about where it put the file is used.

// What a profile may ask for (docs/SECURITY.md).
const (
	// GetsAtOnce: how many gets a profile may have under way.
	GetsAtOnce = 3
	// GetsADay: how many it may ask for within a day.
	GetsADay = 50
)

const (
	// getsKept: how long a get that ended is kept at all (its row counts for nothing by then).
	getsKept = 30 * 24 * time.Hour
	// picturesKept: how long a picture nothing asked for is kept.
	picturesKept = 60 * 24 * time.Hour
	// handOverFor: how long a get waits for a source that does not answer before it fails.
	handOverFor = 30 * time.Minute
	// silentFor: how long a get the source took may go without the source saying how it
	// stands (it does not answer at all) before it fails.
	silentFor = 6 * time.Hour
	// unseenTries: how often a song the source says arrived is looked for in the library
	// (a scan each time) before the get fails as "unseen".
	unseenTries = 3
)

// How often the tracker looks. (Variables for the tests.)
var (
	// TrackEvery: while a get is waiting at the source or being fetched.
	TrackEvery = 5 * time.Second
	// LaterEvery: while the only gets under way are held back by the source.
	LaterEvery = time.Minute
	// AwayEvery: after the source did not answer.
	AwayEvery = 30 * time.Second
	// ArrivalEvery: after a song that arrived was not in the library yet.
	ArrivalEvery = 20 * time.Second
)

// ErrUnknownSong: the song asked for is not one that was shown (the server was started
// since, and the app did not say what the song is).
var ErrUnknownSong = errors.New("that suggestion is not known any more")

// ErrCannotFetch: the source suggests, and does not fetch.
var ErrCannotFetch = errors.New("the music source cannot fetch songs")

// ErrNoSuchGet: the profile has no such get on its list.
var ErrNoSuchGet = errors.New("no such request")

// InLibrary is Get's answer for a song the library has: TrackID is it, where the library
// can say which of its recordings it is.
type InLibrary struct{ TrackID string }

func (e *InLibrary) Error() string { return "that song is already in the library" }

// Said is what an app says of the song it asks for. It is used only when the server does
// not remember the card (it was started since the card was read): then the get is named
// by these words, cut and cleaned.
type Said struct {
	Title   string   `json:"title"`
	Artists []string `json:"artists"`
	Album   string   `json:"album"`
	Seconds int      `json:"seconds"`
	Art     string   `json:"art"`
}

// Get asks for one song for a profile. made is false when the profile was getting that
// song already (the answer is that get). The source is told behind the answer.
func (s *Service) Get(ctx context.Context, scope, ref string, said *Said) (got *Get, made bool, err error) {
	c, about, _ := s.source()
	switch {
	case c == nil:
		return nil, false, ErrNoSource
	case about != nil && !about.Does("fetch"):
		return nil, false, ErrCannotFetch
	case !musicsource.ValidRef(ref):
		return nil, false, ErrUnknownSong
	}
	card, ok := s.shown("song", ref)
	if !ok {
		if said == nil || musicsource.Text(said.Title) == "" {
			return nil, false, ErrUnknownSong
		}
		card = Card{Kind: "song", Ref: ref, Title: musicsource.Text(said.Title), Seconds: said.Seconds}
		for _, a := range said.Artists {
			if a = musicsource.Text(a); a != "" && len(card.Artists) < 20 {
				card.Artists = append(card.Artists, Named{Name: a})
			}
		}
		if album := musicsource.Text(said.Album); album != "" {
			card.Album = &AlbumOf{Title: album}
		}
		if card.Seconds < 0 || card.Seconds > 86400 {
			card.Seconds = 0
		}
		if musicsource.ValidRef(said.Art) {
			card.Art = said.Art
		}
	}
	lm, err := s.music.LibraryMatcher(ctx)
	if err != nil {
		return nil, false, err
	}
	if id, has := lm.WithNames(s.namesOf(scope)).Song(card.Title, card.names()); has {
		return nil, false, &InLibrary{TrackID: id}
	}
	g := &store.MusicGet{ID: uuid.NewString(), Scope: scope, Ref: ref, SongKey: songKeyOf(card.Title, card.names()),
		Title: card.Title, Artist: card.credit(), Seconds: card.Seconds, Art: card.Art}
	if card.Album != nil {
		g.Album = card.Album.Title
	}
	kept, made, err := s.store.CreateMusicGet(ctx, g, GetsAtOnce, GetsADay, s.Now())
	if err != nil {
		return nil, false, err
	}
	if made {
		s.remember([]Card{card}) // (its picture may be asked for, whoever named the song)
		s.kickTracker()
	}
	out := s.getOut(*kept)
	return &out, made, nil
}

// namesOf are the names a profile's history gives artists, as its rows were last made with.
func (s *Service) namesOf(scope string) map[string]string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.profiles[scope]; p != nil {
		return p.names
	}
	return nil
}

// Gets are a profile's gets (the ones under way, and the ones that ended of late), each
// with the library's song once it is there, and how many it may still ask for.
func (s *Service) Gets(ctx context.Context, scope string) ([]Get, Limits, error) {
	v, err := s.getsView(ctx, scope)
	if err != nil {
		return nil, Limits{}, err
	}
	if err := v.fill(ctx, s, scope); err != nil {
		return nil, Limits{}, err
	}
	return v.list, v.limits(), nil
}

// GiveUp takes a get off a profile's list. One that is under way is given up at the
// source too, unless another profile is getting the same song by the same fetch. A song
// that arrived stays where it is: nothing here ever takes a file back.
func (s *Service) GiveUp(ctx context.Context, scope, id string) error {
	was, err := s.store.TakeMusicGetOff(ctx, scope, id, s.Now())
	if err != nil {
		return err
	}
	if was == nil {
		return ErrNoSuchGet
	}
	if !store.MusicGetUnderWay(was.State) || was.FetchID == "" {
		return nil
	}
	others, err := s.store.MusicGetsUnderWay(ctx)
	if err != nil {
		return err
	}
	for _, o := range others {
		if o.FetchID == was.FetchID {
			return nil
		}
	}
	c, _, gen := s.source()
	if c == nil {
		return nil
	}
	err = c.GiveUp(ctx, was.FetchID)
	s.heard(gen, err)
	if err != nil && !errors.Is(err, musicsource.ErrNotFound) {
		// Off the profile's list all the same: the source may fetch a song nobody waits for.
		slog.Warn("music discover: the source was not told that a fetch is given up", "title", was.Title, "err", err)
	}
	return nil
}

// ---- the tracker ----

func (s *Service) kickTracker() {
	select {
	case s.kick <- struct{}{}:
	default:
	}
}

// startTracker runs the tracker: a look at the gets under way, then a wait for as long
// as that look said (for ever, when nothing is under way: until a get is asked for).
func (s *Service) startTracker(ctx context.Context) {
	safe.Work("music discover: the tracker", func() {
		for {
			wait := time.Minute // after a look that panicked
			_ = safe.Do("music discover: a look at the gets", nil, func() { wait = s.TrackOnce(ctx) })
			var due <-chan time.Time
			var timer *time.Timer
			if wait > 0 {
				timer = time.NewTimer(wait)
				due = timer.C
			}
			select {
			case <-ctx.Done():
				if timer != nil {
					timer.Stop()
				}
				return
			case <-s.kick:
				if timer != nil {
					timer.Stop()
				}
			case <-due:
			}
		}
	})
}

// arrival is a get whose song the source says arrived, with what it says arrived.
type arrival struct {
	g       *store.MusicGet
	arrived *musicsource.Arrived
}

// TrackOnce looks at every get under way once: hands the new ones to the source, asks it
// how the others stand, and finds in the library the songs it says arrived. Its answer
// is how long to wait before the next look: 0 when nothing is under way (nothing is
// asked of the source then, and nothing of the database but this one read).
func (s *Service) TrackOnce(ctx context.Context) time.Duration {
	gets, err := s.store.MusicGetsUnderWay(ctx)
	if err != nil {
		return time.Minute
	}
	if len(gets) == 0 {
		s.mu.Lock()
		s.progress, s.unseen = map[string]float64{}, map[string]int{}
		s.mu.Unlock()
		return 0
	}
	c, about, gen := s.source()
	if c == nil {
		return 0 // (a source that was taken away ended its gets where the change was saved)
	}
	now := s.Now()
	var wait time.Duration
	sooner := func(d time.Duration) {
		if wait == 0 || d < wait {
			wait = d
		}
	}
	move := func(g *store.MusicGet, was string) {
		if _, err := s.store.MoveMusicGet(ctx, g, was, now); err != nil && ctx.Err() == nil {
			slog.Warn("music discover: a get's state was not written", "title", g.Title, "err", err)
		}
	}
	fail := func(g *store.MusicGet, reason, message string) {
		was := g.State
		g.State, g.Reason, g.Message, g.RetryAt = store.GetFailed, reason, message, nil
		move(g, was)
		slog.Info("music discover: a get failed", "title", g.Title, "reason", reason)
	}

	// The ones the source has not been told of yet.
	var asked []*store.MusicGet
	for i := range gets {
		g := &gets[i]
		if g.FetchID != "" {
			asked = append(asked, g)
			continue
		}
		if g.State == store.GetLater && g.RetryAt != nil && now.Before(*g.RetryAt) {
			sooner(LaterEvery)
			continue
		}
		if about != nil && !about.Does("fetch") {
			fail(g, "unsupported", "")
			continue
		}
		was := g.State
		id, err := c.Fetch(ctx, g.Ref, s.profileName(ctx, g.Scope))
		s.heard(gen, err)
		var later *musicsource.Later
		var refused *musicsource.Failed
		switch {
		case err == nil:
			g.FetchID, g.State, g.Reason, g.Message, g.RetryAt = id, store.GetQueued, "", "", nil
			move(g, was)
			asked = append(asked, g)
		case errors.As(err, &later):
			at := now.Add(later.RetryAfter)
			g.State, g.Reason, g.RetryAt = store.GetLater, "later", &at
			move(g, was)
			sooner(LaterEvery)
		case errors.Is(err, musicsource.ErrNotFound):
			fail(g, "not_found", "")
		case errors.Is(err, musicsource.ErrUnsupported):
			fail(g, "unsupported", "")
		case errors.As(err, &refused) && refused.Status >= 400 && refused.Status < 500:
			fail(g, "rejected", refused.Message)
		default:
			// No answer, a failure of its own, or the key: the get waits for the source,
			// for a while.
			if ctx.Err() == nil {
				slog.Warn("music discover: the source did not take a get", "title", g.Title, "err", err)
			}
			if now.Sub(g.CreatedAt) > handOverFor {
				fail(g, "source_away", "")
			} else {
				sooner(AwayEvery)
			}
		}
	}

	// How the ones it has stand.
	var arrived []arrival
	if len(asked) > 0 {
		var ids []string
		for _, g := range asked {
			ids = append(ids, g.FetchID)
		}
		states, err := c.Fetches(ctx, unique(ids))
		s.heard(gen, err)
		if err != nil {
			if ctx.Err() == nil {
				slog.Warn("music discover: the source did not say how its fetches stand", "err", err)
			}
			// Asked again shortly; but a get the source has said nothing of for a long
			// while fails, or a source that never comes back would be asked for ever
			// and its gets would hold their places for good.
			for _, g := range asked {
				if now.Sub(g.UpdatedAt) > silentFor {
					fail(g, "source_away", "")
				} else {
					sooner(AwayEvery)
				}
			}
			asked = nil
		}
		by := map[string]musicsource.Fetch{}
		for _, f := range states {
			by[f.ID] = f
		}
		for _, g := range asked {
			f, known := by[g.FetchID]
			was := g.State
			switch {
			case !known:
				fail(g, "lost", "") // the source was started anew, or dropped it
			case f.State == musicsource.FetchWaiting:
				if g.State != store.GetQueued {
					g.State, g.Reason, g.Message, g.RetryAt = store.GetQueued, "", "", nil
					move(g, was)
				}
				sooner(TrackEvery)
			case f.State == musicsource.FetchFetching:
				s.mu.Lock()
				s.progress[g.ID] = f.Progress
				s.mu.Unlock()
				if g.State != store.GetFetching {
					g.State, g.Reason, g.Message, g.RetryAt = store.GetFetching, "", "", nil
					move(g, was)
				}
				sooner(TrackEvery)
			case f.State == musicsource.FetchLater:
				// When it says; else when it was said before; else in an hour.
				at := now.Add(time.Hour).UTC().Truncate(time.Millisecond)
				if f.When != nil && f.When.After(now) {
					at = f.When.UTC().Truncate(time.Millisecond)
				} else if g.State == store.GetLater && g.RetryAt != nil {
					at = *g.RetryAt
				}
				if g.State != store.GetLater || g.RetryAt == nil || !g.RetryAt.Equal(at) {
					reason := f.Reason
					if reason == "" {
						reason = "later"
					}
					g.State, g.Reason, g.Message, g.RetryAt = store.GetLater, reason, f.Error, &at
					move(g, was)
				}
				sooner(LaterEvery)
			case f.State == musicsource.FetchFailed:
				reason := f.Reason
				if reason == "" {
					reason = "failed"
				}
				fail(g, reason, f.Error)
			case f.State == musicsource.FetchDone:
				arrived = append(arrived, arrival{g: g, arrived: f.Arrived})
			}
		}
	}
	if len(arrived) > 0 && s.arrive(ctx, arrived, now, move, fail) {
		sooner(ArrivalEvery)
	}

	// Found another way: a get that waits (held back, or not taken by the source yet)
	// whose song the library has by now.
	var lm *music.LibraryMatcher
	for i := range gets {
		g := &gets[i]
		waits := g.State == store.GetLater || (g.State == store.GetQueued && g.FetchID == "")
		if !waits {
			continue
		}
		if lm == nil {
			if lm, err = s.music.LibraryMatcher(ctx); err != nil {
				break
			}
		}
		if id := s.findSong(ctx, lm.WithNames(s.namesOf(g.Scope)), g, nil); id != "" {
			was := g.State
			g.State, g.TrackID, g.Reason, g.Message, g.RetryAt = store.GetFound, id, "", "", nil
			move(g, was)
			slog.Info("music discover: a song that was waited for came another way", "title", g.Title)
		}
	}
	return wait
}

// arrive finds in the library the songs the source says arrived: the music folders are
// read, and each song is looked for by the title and artists it was tagged with, then by
// the get's own. One that is not there (yet) is looked for again at the next looks, a
// few times, and then fails as "unseen". pending: some are still to be looked for.
func (s *Service) arrive(ctx context.Context, arrived []arrival, now time.Time, move func(*store.MusicGet, string), fail func(*store.MusicGet, string, string)) (pending bool) {
	if s.Scan != nil {
		s.Scan(ctx)
	}
	lm, err := s.music.LibraryMatcher(ctx)
	if err != nil {
		return true
	}
	scanning := s.music.Status().Scanning
	for _, a := range arrived {
		g := a.g
		if id := s.findSong(ctx, lm.WithNames(s.namesOf(g.Scope)), g, a.arrived); id != "" {
			was := g.State
			g.State, g.TrackID, g.Reason, g.Message, g.RetryAt = store.GetDone, id, "", "", nil
			move(g, was)
			s.mu.Lock()
			delete(s.unseen, g.ID)
			delete(s.progress, g.ID)
			s.mu.Unlock()
			slog.Info("music discover: a song arrived", "title", g.Title, "artist", g.Artist)
			continue
		}
		if scanning {
			pending = true // a pass over the folders is still running: it may be in it
			continue
		}
		s.mu.Lock()
		s.unseen[g.ID]++
		tries := s.unseen[g.ID]
		s.mu.Unlock()
		if tries >= unseenTries {
			fail(g, "unseen", "")
			continue
		}
		pending = true
	}
	return pending
}

// findSong is the song of the library a get is: by what arrived (its tags, as the source
// read them back), then by the get's own title and artist. Where the library has several
// recordings the title does not tell apart, the one that came in last.
func (s *Service) findSong(ctx context.Context, lm *music.LibraryMatcher, g *store.MusicGet, arrived *musicsource.Arrived) string {
	type named struct {
		title   string
		artists []string
	}
	var tries []named
	if arrived != nil && arrived.Title != "" {
		tries = append(tries, named{arrived.Title, arrived.Artists})
	}
	tries = append(tries, named{g.Title, []string{g.Artist}})
	for _, n := range tries {
		id, has := lm.Song(n.title, n.artists)
		if id != "" {
			return id
		}
		if !has {
			continue
		}
		ids := lm.Songs(n.title, n.artists)
		tracks, _, err := s.store.ListMusicTracks(ctx, g.Scope, store.MusicTrackQuery{IDs: ids, Limit: len(ids)})
		if err != nil || len(tracks) == 0 {
			continue
		}
		newest := tracks[0]
		for _, t := range tracks[1:] {
			if t.AddedAt.After(newest.AddedAt) {
				newest = t
			}
		}
		return newest.ID
	}
	return ""
}

// profileName is a profile's name, for the source's own notes of who asked.
func (s *Service) profileName(ctx context.Context, scope string) string {
	if p, err := s.store.GetProfile(ctx, scope); err == nil && p != nil {
		return p.Name
	}
	return ""
}
