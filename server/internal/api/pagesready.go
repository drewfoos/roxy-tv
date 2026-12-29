package api

import (
	"context"
	"errors"
	"log/slog"
	"slices"
	"strconv"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What the page of a film, a series or a title on Discover needs and is slow to come by is
// got before anybody opens it: TMDB's facts and "More like this", an anime's voice casts
// (AniList), and the pictures at the sizes the devices of this house ask for. Measured on
// 32 films opened for the first time: TMDB's facts were a quarter of a second in half of
// them and up to three in the rest, and the first copy of a phone's banner took the server
// 0.3 s to make. On series and Discover's titles it was 0.5 s in half of them, and three
// where AniList had a part in it.

const (
	pagesReadyStart  = time.Minute            // let the server finish starting
	pagesReadyEvery  = 10 * time.Minute       // new titles come in with the scans
	pagesReadyGap    = 300 * time.Millisecond // between two titles asked about
	pagesReadyRetry  = time.Hour              // a title TMDB did not answer for
	pagesReadySoon   = 20 * time.Second       // after a size not asked for before
	animeReadyEvery  = 24 * time.Hour         // what AniList says of a title on Discover
	keptSweepEvery   = 24 * time.Hour
	titlePicturesMax = 2000 // pictures (about 500 titles) copies are made of ahead
	bannersFailMax   = 5    // banners TMDB did not send in a row: the rest wait for the next round
)

// discoverBanner is the vertical banner of a title of Discover's among the sizes asked for.
const discoverBanner = "discover-hero"

// pagesReady is what the background pass remembers from one round to the next.
type pagesReady struct {
	good  map[string]time.Time  // by title: until when nothing is to be asked
	swept time.Time             // when answers about titles that left were last dropped
	logos map[string]bool       // titles whose logo was asked for again this run, whatever came of it
	front []discover.FrontTitle // the titles of Discover's front page, as last read
}

func (s *Server) startPagesReady(ctx context.Context) {
	wake := make(chan struct{}, 1)
	s.asked.mu.Lock()
	s.asked.wake = wake
	s.asked.mu.Unlock()
	safe.Work("pages made ready", func() {
		st := &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}
		_ = safe.Do("pages made ready: the sizes asked for", nil, func() { s.asked.load(ctx, s.store) })
		wait := pagesReadyStart
		for {
			select {
			case <-ctx.Done():
				return
			case <-wake: // (the pages' other pictures are asked for right behind the first)
				wait = pagesReadySoon
				continue
			case <-time.After(wait):
			}
			_ = safe.Do("pages made ready", nil, func() { s.makePagesReady(ctx, st, pagesReadyGap) })
			wait = pagesReadyEvery
		}
	})
}

// makePagesReady is one round: what is missing or old, one title at a time, the library's
// first.
func (s *Server) makePagesReady(ctx context.Context, st *pagesReady, gap time.Duration) {
	ctx = metadata.Background(ctx) // (a page's own questions go first)
	s.asked.save(ctx, s.store)
	if t := s.meta.TMDB(); t != nil && t.HasKey() {
		if !s.makeAnswersReady(ctx, st, gap) {
			return
		}
	}
	s.makeTitlePictures(ctx, st)
	s.makeMusicCovers(ctx, min(gap, coversReadyGap))
	s.makeMangaCovers(ctx, min(gap, coversReadyGap))
	s.makeDiscoverBanners(ctx, st.front, gap)
}

// makeAnswersReady is the part of a round that asks; false: the server is stopping.
func (s *Server) makeAnswersReady(ctx context.Context, st *pagesReady, gap time.Duration) bool {
	library, err := s.store.TitlesOnTMDB(ctx)
	if err != nil {
		slog.Warn("pages made ready: the titles", "err", err)
		return ctx.Err() == nil
	}
	asked, failed := 0, 0
	once := func(key string, ready func() (time.Time, error)) bool {
		if time.Now().Before(st.good[key]) {
			return true
		}
		until, err := ready()
		if ctx.Err() != nil {
			return false
		}
		asked++
		if err != nil {
			failed++
			until = time.Now().Add(pagesReadyRetry)
		}
		st.good[key] = until
		return pause(ctx, gap)
	}
	wanted := map[string]bool{}
	for _, t := range library {
		id, err := strconv.Atoi(t.TMDB)
		if err != nil || id == 0 {
			continue
		}
		wanted[factsKey(t.Movie, id)] = true
		if !once(t.ID+"/"+t.TMDB, func() (time.Time, error) { return s.titleReady(ctx, t, id) }) {
			return false
		}
	}
	all := true // everything that may be opened is in wanted
	if s.discover.Enabled() {
		front, err := s.discover.FrontPage(ctx)
		if err != nil {
			slog.Warn("pages made ready: Discover's front page", "err", err)
			all = false
		} else {
			st.front = front
		}
		for _, t := range front {
			wanted[factsKey(t.Kind == "movie", t.TMDBID)] = true
			if !once("discover/"+factsKey(t.Kind == "movie", t.TMDBID), func() (time.Time, error) { return s.discoverTitleReady(ctx, t) }) {
				return false
			}
		}
		for _, t := range front {
			if !t.Head && !once("anilist/"+factsKey(t.Kind == "movie", t.TMDBID), func() (time.Time, error) { return s.discoverAnimeReady(ctx, t) }) {
				return false
			}
		}
	}
	if asked > 0 {
		slog.Info("pages made ready", "titles", asked, "failed", failed)
	}
	if all && time.Since(st.swept) > keptSweepEvery {
		st.swept = time.Now()
		keep := func(key string) bool { return wanted[key] }
		err := s.keptFacts().Sweep(ctx, keep)
		if s.discover != nil {
			err = errors.Join(err, s.discover.SweepKept(ctx, keep))
		}
		if err != nil {
			slog.Warn("pages made ready: dropping what is kept about titles that left", "err", err)
		}
	}
	return ctx.Err() == nil
}

// titleReady reads what TMDB and AniList were not asked about a library title yet (or
// long ago), and says until when that is good.
func (s *Server) titleReady(ctx context.Context, t store.TitleToName, id int) (time.Time, error) {
	until, err := s.keptFacts().Renew(ctx, factsKey(t.Movie, id))
	if err != nil {
		return until, err
	}
	if s.discover.Enabled() {
		u, err := s.discover.RenewSimilar(ctx, tmdbKind(t.Movie), id)
		if err != nil {
			return until, err
		}
		until = earlier(until, u)
		if !t.Movie { // (a series' page shows the seasons the library lacks)
			if u, err = s.discover.RenewDetail(ctx, "tv", id); err != nil {
				return until, err
			}
			until = earlier(until, u)
		}
	}
	it, err := s.wholeItem(ctx, t.ID) // (as its page has it: whether it is anime is in no row)
	if err != nil || it == nil {
		return until, err
	}
	facts, err := s.store.ItemMediaFacts(ctx, it.ID)
	if err != nil {
		return until, err
	}
	x, _ := s.titleExtras(ctx, t.Movie, id, false)
	if ask, ok := itemCastAsk(it, id, facts, x, ""); ok {
		s.castsReady(ctx, ask)
	}
	return until, ctx.Err()
}

// discoverTitleReady is titleReady for a title of Discover's front page.
func (s *Server) discoverTitleReady(ctx context.Context, t discover.FrontTitle) (time.Time, error) {
	until, err := s.discover.RenewDetail(ctx, t.Kind, t.TMDBID)
	if err != nil {
		return until, err
	}
	u, err := s.keptFacts().Renew(ctx, factsKey(t.Kind == "movie", t.TMDBID))
	if err != nil {
		return until, err
	}
	until = earlier(until, u)
	if t.Head {
		u, err = s.discoverAnimeReady(ctx, t)
		until = earlier(until, u)
	}
	return until, err
}

// discoverAnimeReady reads what AniList says of an anime on the front page: a series'
// films and the voice casts. It answers thirty questions a minute, so the first of each
// row have them read with the rest of their page, and the others once every page is ready.
func (s *Server) discoverAnimeReady(ctx context.Context, t discover.FrontTitle) (time.Time, error) {
	d, ok := s.discover.DetailAtHand(ctx, t.Kind, t.TMDBID)
	if !ok || !d.IsAnime {
		return time.Now().Add(animeReadyEvery), ctx.Err()
	}
	if t.Kind == "tv" {
		if _, err := s.discover.Films(ctx, t.TMDBID); err != nil {
			return time.Now().Add(pagesReadyRetry), err
		}
	}
	x, _ := s.titleExtras(ctx, t.Kind == "movie", t.TMDBID, false)
	s.castsReady(ctx, s.discoverCastAsk(ctx, t.Kind, t.TMDBID, d, x, ""))
	return time.Now().Add(animeReadyEvery), ctx.Err()
}

// castsReady reads an anime's voice casts when they were not: one title at a time, as
// AniList answers 30 questions a minute.
func (s *Server) castsReady(ctx context.Context, ask castAsk) {
	if _, _, there := s.castsAtHand(ctx, ask); there {
		return
	}
	select {
	case <-s.readVoiceCast(ask).done:
	case <-ctx.Done():
	}
}

func earlier(a, b time.Time) time.Time {
	if b.Before(a) {
		return b
	}
	return a
}

// makeTitlePictures makes the titles' pictures at the sizes that are asked for, one at a
// time, and none on a disk that is nearly full.
func (s *Server) makeTitlePictures(ctx context.Context, st *pagesReady) {
	pictures, err := s.store.TitleImages(ctx)
	if err != nil {
		slog.Warn("pages made ready: the pictures", "err", err)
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
	if len(pictures) > titlePicturesMax {
		pictures = pictures[:titlePicturesMax]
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
		slog.Info("pages made ready: pictures", "copies", made, "logos", wider)
	}
}

// bannerWidths is how wide Discover's vertical banners are asked for here: as they were, or
// while none was yet, as those of the library's titles, which a phone draws in the same
// place (a phone that kept a banner itself does not ask for it, and says no width).
func bannerWidths(asked []askedPicture) (widths []int) {
	for _, kind := range []string{discoverBanner, "hero"} {
		for _, a := range asked {
			if a.Type == kind {
				widths = append(widths, a.W)
			}
		}
		if len(widths) > 0 {
			break
		}
	}
	return widths
}

// makeDiscoverBanners keeps the vertical banners of the front page's titles, at the widths
// the phones of this house ask for (a house without one: none is read). Read from TMDB at
// the press, a title's picture came half a second after its words.
func (s *Server) makeDiscoverBanners(ctx context.Context, front []discover.FrontTitle, gap time.Duration) {
	widths := bannerWidths(s.asked.sizes())
	if len(widths) == 0 {
		return
	}
	made, failed := 0, 0
	for _, t := range front {
		d, ok := s.discover.DetailAtHand(ctx, t.Kind, t.TMDBID)
		if !ok || d.Hero == "" {
			continue
		}
		path, _, err := s.discover.HeroPicture(ctx, t.Kind, t.TMDBID)
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			if failed++; failed >= bannersFailMax {
				break
			}
			continue
		}
		failed = 0
		before := made
		for _, width := range widths {
			variant := bannerCopy(path, width)
			if variantFresh(variant, path) {
				continue
			}
			if room.Check(s.cfg.CacheDir()) != nil {
				return
			}
			if itemPictures.smaller(ctx, path, variant, width) {
				made++
			}
		}
		if made > before && !pause(ctx, gap) {
			return
		}
	}
	if made > 0 {
		slog.Info("pages made ready: Discover's banners", "copies", made)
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

// askedPicture is a size a title's page asked one of its pictures at.
type askedPicture struct {
	Type string    `json:"type"`
	W    int       `json:"w"`
	H    int       `json:"h,omitempty"`
	At   time.Time `json:"at"`
}

func (a askedPicture) same(b askedPicture) bool { return a.Type == b.Type && a.W == b.W && a.H == b.H }

const (
	askedKey      = "films:pictures"
	askedMax      = 32                  // sizes remembered: a few for each kind of device
	askedLife     = 60 * 24 * time.Hour // a device that is gone
	askedPageLife = time.Minute         // a page asks for its pictures right behind itself
	askedEarly    = time.Second         // or just before: they cross on the way
	askedEarlyMax = 64
)

// askedPictures is which pictures the titles' pages of this house's devices ask for, and
// at which sizes: every device draws them at its own, and no list of ours could name them.
type askedPictures struct {
	wake chan struct{} // told of a size not asked for before

	mu    sync.Mutex
	pages map[string]time.Time // titles whose page was asked for a moment ago
	early []earlyPicture       // pictures asked for a moment ago, of no such page yet
	list  []askedPicture
	dirty bool
}

type earlyPicture struct {
	id string
	p  askedPicture
}

// opened: the page of title id was asked for.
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

// always: a picture only a title's page asks for was asked for, whichever title's.
func (a *askedPictures) always(p askedPicture) {
	a.mu.Lock()
	defer a.mu.Unlock()
	p.At = time.Now()
	a.count(p)
}

// note: a picture of item id was asked for. Only a title's page counts, and the two may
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

// count is note for a picture that is such a page's. The lock is held.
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
		slog.Warn("pages made ready: the sizes asked for", "err", err)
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
		slog.Warn("pages made ready: the sizes asked for", "err", err)
	}
}
