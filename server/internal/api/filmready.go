package api

import (
	"context"
	"log/slog"
	"slices"
	"strconv"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What a film's page needs and is slow to come by is got before anybody opens it: TMDB's
// facts and "More like this", an anime film's voice casts, and its pictures at the sizes
// the devices of this house ask for. Measured on 32 films opened for the first time:
// TMDB's facts were a quarter of a second in half of them and up to three in the rest,
// and the first copy of a phone's banner took the server 0.3 s to make.

const (
	filmsReadyStart = time.Minute            // let the server finish starting
	filmsReadyEvery = 10 * time.Minute       // new films come in with the scans
	filmsReadyGap   = 300 * time.Millisecond // between two films asked about
	filmsReadyRetry = time.Hour              // a film TMDB did not answer for
	filmsReadySoon  = 20 * time.Second       // after a size not asked for before
	keptSweepEvery  = 24 * time.Hour
	filmPicturesMax = 2000 // pictures (about 500 films) copies are made of ahead
)

// filmsReady is what the background pass remembers from one round to the next.
type filmsReady struct {
	good  map[string]time.Time // by film and TMDB id: until when nothing is to be asked
	swept time.Time            // when answers about titles that left were last dropped
	logos map[string]bool      // films whose logo was asked for again this run, whatever came of it
}

func (s *Server) startFilmsReady(ctx context.Context) {
	wake := make(chan struct{}, 1)
	s.asked.mu.Lock()
	s.asked.wake = wake
	s.asked.mu.Unlock()
	safe.Work("films made ready", func() {
		st := &filmsReady{good: map[string]time.Time{}, logos: map[string]bool{}}
		_ = safe.Do("films made ready: the sizes asked for", nil, func() { s.asked.load(ctx, s.store) })
		wait := filmsReadyStart
		for {
			select {
			case <-ctx.Done():
				return
			case <-wake: // (the pages' other pictures are asked for right behind the first)
				wait = filmsReadySoon
				continue
			case <-time.After(wait):
			}
			_ = safe.Do("films made ready", nil, func() { s.makeFilmsReady(ctx, st, filmsReadyGap) })
			wait = filmsReadyEvery
		}
	})
}

// makeFilmsReady is one round: what is missing or old, one film at a time.
func (s *Server) makeFilmsReady(ctx context.Context, st *filmsReady, gap time.Duration) {
	ctx = metadata.Background(ctx) // (a page's own questions go first)
	s.asked.save(ctx, s.store)
	if t := s.meta.TMDB(); t != nil && t.HasKey() {
		titles, err := s.store.TitlesOnTMDB(ctx)
		if err != nil {
			slog.Warn("films made ready: the films", "err", err)
			return
		}
		asked, failed := 0, 0
		for _, f := range titles {
			key := f.ID + "/" + f.TMDB
			if !f.Movie || time.Now().Before(st.good[key]) {
				continue
			}
			until, err := s.filmReady(ctx, f)
			if ctx.Err() != nil {
				return
			}
			asked++
			if err != nil {
				failed++
				until = time.Now().Add(filmsReadyRetry)
			}
			st.good[key] = until
			if !pause(ctx, gap) {
				return
			}
		}
		if asked > 0 {
			slog.Info("films made ready", "films", asked, "failed", failed)
		}
		if time.Since(st.swept) > keptSweepEvery {
			st.swept = time.Now()
			s.dropKept(ctx, titles)
		}
	}
	s.makeFilmPictures(ctx, st)
}

// filmReady reads what TMDB and AniList were not asked about a film yet (or long ago),
// and says until when that is good.
func (s *Server) filmReady(ctx context.Context, f store.TitleToName) (time.Time, error) {
	id, err := strconv.Atoi(f.TMDB)
	if err != nil {
		return time.Now().Add(titleExtrasLife), nil
	}
	until, err := s.keptFacts().Renew(ctx, factsKey(true, id))
	if err != nil {
		return until, err
	}
	if s.discover != nil {
		u, err := s.discover.RenewSimilar(ctx, "movie", id)
		if err != nil {
			return until, err
		}
		if u.Before(until) {
			until = u
		}
	}
	it, err := s.wholeItem(ctx, f.ID) // (as its page has it: whether it is anime is in no row)
	if err != nil || it == nil {
		return until, err
	}
	facts, err := s.store.ItemMediaFacts(ctx, it.ID)
	if err != nil {
		return until, err
	}
	x, _ := s.titleExtras(ctx, true, id, false)
	if ask, ok := itemCastAsk(it, id, facts, x, ""); ok {
		if _, _, there := s.castsAtHand(ctx, ask); !there {
			// (One title at a time: AniList answers 30 questions a minute.)
			select {
			case <-s.readVoiceCast(ask).done:
			case <-ctx.Done():
			}
		}
	}
	return until, ctx.Err()
}

// dropKept takes out what is kept about titles the library no longer has.
func (s *Server) dropKept(ctx context.Context, titles []store.TitleToName) {
	have := map[string]bool{}
	for _, t := range titles {
		id, _ := strconv.Atoi(t.TMDB)
		have[factsKey(t.Movie, id)] = true
	}
	prefixes := []string{s.keptFacts().Prefix()}
	if s.discover != nil {
		prefixes = append(prefixes, s.discover.SimilarPrefix())
	}
	for _, p := range prefixes {
		keys, err := s.store.SettingKeys(ctx, p)
		if err != nil {
			slog.Warn("films made ready: what is kept", "err", err)
			return
		}
		for _, k := range keys {
			if !have[k[len(p):]] {
				if err := s.store.DeleteSetting(ctx, k); err != nil {
					slog.Warn("films made ready: dropping what is kept", "err", err)
					return
				}
			}
		}
	}
}

// makeFilmPictures makes the films' pictures at the sizes that are asked for, one at a
// time, and none on a disk that is nearly full.
func (s *Server) makeFilmPictures(ctx context.Context, st *filmsReady) {
	pictures, err := s.store.FilmImages(ctx)
	if err != nil {
		slog.Warn("films made ready: the pictures", "err", err)
		return
	}
	wider := 0
	for i, img := range pictures {
		if ctx.Err() != nil || room.Check(s.cfg.ImagesDir()) != nil {
			return
		}
		if img.Type == "logo" && !st.logos[img.ItemID] && s.meta.WiderLogo(ctx, *img) {
			st.logos[img.ItemID] = true
			wider++
			if now, err := s.store.GetItemImage(ctx, img.ItemID, img.Type); err == nil && now != nil {
				pictures[i] = now
			}
		}
	}
	if len(pictures) > filmPicturesMax {
		pictures = pictures[:filmPicturesMax]
	}
	made := 0
	asked := s.asked.sizes()
	for _, img := range pictures {
		for _, a := range asked {
			if a.Type != img.Type {
				continue
			}
			variant, width := copyFor(img, img.Type, a.W, a.H)
			if variant == "" || variantFresh(variant, img.Path) {
				continue
			}
			if ctx.Err() != nil || room.Check(s.cfg.ImagesDir()) != nil {
				return
			}
			if itemPictures.smaller(ctx, img.Path, variant, width) {
				made++
			}
		}
	}
	if made > 0 || wider > 0 {
		slog.Info("films made ready: pictures", "copies", made, "logos", wider)
	}
}

func pause(ctx context.Context, d time.Duration) bool {
	select {
	case <-ctx.Done():
		return false
	case <-time.After(d):
		return true
	}
}

// askedPicture is a size a film's page asked one of its pictures at.
type askedPicture struct {
	Type string    `json:"type"`
	W    int       `json:"w"`
	H    int       `json:"h,omitempty"`
	At   time.Time `json:"at"`
}

func (a askedPicture) same(b askedPicture) bool { return a.Type == b.Type && a.W == b.W && a.H == b.H }

const (
	askedKey      = "films:pictures"
	askedMax      = 24                  // sizes remembered: a few for each kind of device
	askedLife     = 60 * 24 * time.Hour // a device that is gone
	askedPageLife = time.Minute         // a page asks for its pictures right behind itself
	askedEarly    = time.Second         // or just before: they cross on the way
	askedEarlyMax = 64
)

// askedPictures is which pictures the films' pages of this house's devices ask for, and
// at which sizes: every device draws them at its own, and no list of ours could name them.
type askedPictures struct {
	wake chan struct{} // told of a size not asked for before

	mu    sync.Mutex
	pages map[string]time.Time // films whose page was asked for a moment ago
	early []earlyPicture       // pictures asked for a moment ago, of no such page yet
	list  []askedPicture
	dirty bool
}

type earlyPicture struct {
	id string
	p  askedPicture
}

// opened: the page of film id was asked for.
func (a *askedPictures) opened(id string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	now := time.Now()
	for k, at := range a.pages {
		if now.Sub(at) > askedPageLife {
			delete(a.pages, k)
		}
	}
	if a.pages == nil {
		a.pages = map[string]time.Time{}
	}
	a.pages[id] = now
	for _, e := range a.early {
		if e.id == id && now.Sub(e.p.At) <= askedEarly {
			a.count(e.p)
		}
	}
	a.early = slices.DeleteFunc(a.early, func(e earlyPicture) bool { return e.id == id || now.Sub(e.p.At) > askedEarly })
}

// note: a picture of item id was asked for. Only a film's page counts, and the two may
// come in either order: a page asks for its pictures and itself in the same moment.
func (a *askedPictures) note(id string, p askedPicture) {
	a.mu.Lock()
	defer a.mu.Unlock()
	now := time.Now()
	p.W, p.At = snapWidth(p.W), now
	if at, ok := a.pages[id]; !ok || now.Sub(at) > askedPageLife {
		if len(a.early) >= askedEarlyMax {
			a.early = slices.Delete(a.early, 0, 1)
		}
		a.early = append(a.early, earlyPicture{id, p})
		return
	}
	a.count(p)
}

// count is note for a picture that is a film page's. The lock is held.
func (a *askedPictures) count(p askedPicture) {
	now := p.At
	for i := range a.list {
		if a.list[i].same(p) {
			a.dirty = a.dirty || now.Sub(a.list[i].At) > 24*time.Hour
			a.list[i].At = now
			return
		}
	}
	a.add(p)
	a.dirty = true
	select {
	case a.wake <- struct{}{}:
	default:
	}
}

// add puts one in, and out goes the one asked for longest ago when there are too many.
func (a *askedPictures) add(p askedPicture) {
	a.list = append(a.list, p)
	if len(a.list) <= askedMax {
		return
	}
	oldest := 0
	for i := range a.list {
		if a.list[i].At.Before(a.list[oldest].At) {
			oldest = i
		}
	}
	a.list = append(a.list[:oldest], a.list[oldest+1:]...)
}

func (a *askedPictures) sizes() []askedPicture {
	a.mu.Lock()
	defer a.mu.Unlock()
	return append([]askedPicture(nil), a.list...)
}

func (a *askedPictures) load(ctx context.Context, st *store.Store) {
	var saved []askedPicture
	if _, err := st.GetSetting(ctx, askedKey, &saved); err != nil {
		slog.Warn("films made ready: the sizes asked for", "err", err)
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	for _, p := range saved {
		known := false
		for _, q := range a.list {
			known = known || q.same(p)
		}
		if !known && time.Since(p.At) < askedLife {
			a.add(p)
		}
	}
}

func (a *askedPictures) save(ctx context.Context, st *store.Store) {
	a.mu.Lock()
	dirty, list := a.dirty, append([]askedPicture(nil), a.list...)
	a.dirty = false
	a.mu.Unlock()
	if !dirty {
		return
	}
	if err := st.SetSetting(ctx, askedKey, list); err != nil {
		slog.Warn("films made ready: the sizes asked for", "err", err)
	}
}
