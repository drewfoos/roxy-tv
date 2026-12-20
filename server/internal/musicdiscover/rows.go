package musicdiscover

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"log/slog"
	"math/rand"
	"sort"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The rows, made per profile:
//
//	"From your history"           the songs its imported history played that the library
//	                              lacks; listed from the library's own tables, the source
//	                              asked once a song for its ref, its length and its picture
//	"Because you listened to X"   three of them, the X changing by the day: songs like one
//	                              of the profile's most played of the last weeks or newest hearts
//	"More from artists you play"  this year's and last year's albums and singles of its
//	                              top artists
//	"Artists like X"              artists like one of those, that the library does not have
//
// A profile's rows stand for RowsLife; older ones are answered at once and made again
// behind the answer. Whether the library has a thing, whether the profile hid it and
// whether it is being fetched is looked at when the rows are answered, every time: that
// is the library's own word, and costs no call to the source.

const (
	// rowLength is how many cards a row holds.
	rowLength = 24
	// The slots a profile's made rows stand in, in the order they are shown (the row
	// from the history goes before them).
	slotBecause = 0 // and the two after it
	slotMore    = 3
	slotLike    = 4
	slots       = 5
	// seedRows: how many "Because you listened to" rows.
	seedRows = 3
	// recentWeeks: "of the last weeks".
	recentWeeks = 4
	// topArtists, pickedArtists: the artists a profile plays most, and how many of them a
	// day's rows are made from.
	topArtists    = 12
	pickedArtists = 6
	// missPlays: how often a song of the history must have been played to be suggested;
	// missesRead: how many such songs are read; resolveAtOnce: how many of them the
	// source is asked about in one making of the rows.
	missPlays     = 3
	missesRead    = 600
	resolveAtOnce = 2 * musicsource.MaxResolve
	// notKnownFor: how long "the source does not know this song" stands before it is asked again.
	notKnownFor = 30 * 24 * time.Hour
	// rowsRetry: how soon rows that could not be made again are tried again.
	rowsRetry = 5 * time.Minute
	// topUpEvery: how often, at most, more of the history's songs are resolved because
	// the row ran short (its cards were got or hidden).
	topUpEvery = 30 * time.Second
)

// ErrNoSource: no music source is set.
var ErrNoSource = errors.New("no music source is set up")

// Row is one row of Discover.
type Row struct {
	Key   string `json:"key"` // "history", "because:<track id>", "more", "like:<artist id>"
	Title string `json:"title"`
	Items []Card `json:"items"`
}

// Limits are how many songs a profile may get, and how many it has.
type Limits struct {
	AtOnce   int `json:"atOnce"`
	PerDay   int `json:"perDay"`
	UnderWay int `json:"underWay"`
	Today    int `json:"today"`
}

// Page is Discover's front page for a profile.
type Page struct {
	Source SourceState `json:"source"`
	// Making: rows are being made now. With none to show yet, the page asks again shortly.
	Making bool   `json:"making"`
	Rows   []Row  `json:"rows"`
	Gets   []Get  `json:"gets"`
	Limits Limits `json:"limits"`
}

// profile is what is kept of one profile's Discover.
type profile struct {
	rows  [slots]Row // as last made (a slot with no key: none)
	made  bool       // rows were made at least once
	at    time.Time  // when they were last made
	job   chan struct{}
	names map[string]string // the names its history gives artists (music.ImportNames)
	// hidden: what it does not want suggested, by kind and key (nil: not read yet).
	hidden map[string]bool
	// misses: the songs of its history the library lacks, the ones to suggest first.
	misses    []miss
	topUpAt   time.Time
	toppingUp bool
}

// miss is a song of a profile's history that the library lacks, with what the source
// said of it (asked: it was asked; a song with no ref: the source does not know it).
type miss struct {
	store.MusicImportedMiss
	asked bool
	song  store.MusicSourceSong
}

func (s *Service) profileLocked(scope string) *profile {
	p := s.profiles[scope]
	if p == nil {
		p = &profile{}
		s.profiles[scope] = p
	}
	return p
}

// Rows is Discover's front page for a profile: the rows as they stand, looked at against
// the library, the profile's hidden things and its gets as they are now. It never waits
// for the source: rows that are not made yet are being made, and Making says so.
func (s *Service) Rows(ctx context.Context, scope string) (*Page, error) {
	c, _, gen := s.source()
	if c == nil {
		return nil, ErrNoSource
	}
	now := s.Now()
	s.mu.Lock()
	p := s.profileLocked(scope)
	if p.job == nil && (!p.made || now.Sub(p.at) > RowsLife) {
		s.makeRowsLocked(scope, p, p.made, gen)
	}
	rows, names, making := p.rows, p.names, p.job != nil
	history := historyCards(p.misses)
	s.mu.Unlock()

	v, err := s.viewOf(ctx, scope, names)
	if err != nil {
		return nil, err
	}
	out := &Page{Source: s.sourceState(), Making: making, Rows: []Row{}, Gets: v.list, Limits: v.limits()}
	seen := map[string]bool{}
	items := v.suggest(history, seen, rowLength)
	if len(items) > 0 {
		out.Rows = append(out.Rows, Row{Key: "history", Title: "From your history", Items: items})
	}
	short := len(items) < rowLength
	for _, r := range rows {
		if r.Key == "" {
			continue
		}
		if items := v.suggest(r.Items, seen, rowLength); len(items) > 0 {
			out.Rows = append(out.Rows, Row{Key: r.Key, Title: r.Title, Items: items})
		}
	}
	lists := make([][]Card, len(out.Rows))
	for i, r := range out.Rows {
		lists[i] = r.Items
	}
	if err := v.fill(ctx, s, scope, lists...); err != nil {
		return nil, err
	}
	for _, r := range out.Rows {
		s.remember(r.Items)
	}
	// The history's row ran short (its songs were got, or hidden): more of them are
	// asked of the source behind this answer.
	if short && !making {
		s.topUp(scope, gen)
	}
	return out, nil
}

// historyCards are the cards of the history's songs the source knows (s.mu held).
func historyCards(misses []miss) []Card {
	var out []Card
	for _, m := range misses {
		if !m.asked || m.song.Ref == "" {
			continue
		}
		c := Card{Kind: "song", Ref: m.song.Ref, Title: m.song.Title, Seconds: m.song.Seconds, Year: m.song.Year, Art: m.song.Art,
			Why: fmt.Sprintf("played %d times", m.Plays)}
		for _, a := range m.song.Artists {
			c.Artists = append(c.Artists, Named{Name: a.Name, Ref: a.Ref})
		}
		if len(c.Artists) == 0 && m.Artist != "" {
			c.Artists = []Named{{Name: m.Artist}}
		}
		if m.song.Album != "" {
			c.Album = &AlbumOf{Title: m.song.Album, Ref: m.song.AlbumRef}
		}
		c.Key = publicKey("song", songKeyOf(c.Title, c.names()))
		out = append(out, c)
	}
	return out
}

// ---- what a request looks at ----

// getsShown: how long a get that ended stays on a profile's list.
const getsShown = 7 * 24 * time.Hour

// view is what a profile's cards are looked at against, read once a request.
type view struct {
	lm     *music.LibraryMatcher
	hidden map[string]bool
	gets   map[string]*Get // by the key of their song, the newest
	list   []Get           // the profile's list, the newest first
	today  int
	// longest: the longest song the source fetches, in seconds (0: it does not say).
	longest int
}

// viewOf reads what a profile's cards are looked at against: the library's matcher (one
// statement when the library did not change), the profile's hidden things (kept), and
// its gets (one statement).
func (s *Service) viewOf(ctx context.Context, scope string, names map[string]string) (*view, error) {
	lm, err := s.music.LibraryMatcher(ctx)
	if err != nil {
		return nil, err
	}
	hidden, err := s.hiddenOf(ctx, scope)
	if err != nil {
		return nil, err
	}
	v, err := s.getsView(ctx, scope)
	if err != nil {
		return nil, err
	}
	v.lm, v.hidden, v.longest = lm.WithNames(names), hidden, s.longest()
	return v, nil
}

// getsView is a view with the profile's gets alone.
func (s *Service) getsView(ctx context.Context, scope string) (*view, error) {
	now := s.Now()
	gets, today, err := s.store.MusicGetsOf(ctx, scope, now.Add(-getsShown), now)
	if err != nil {
		return nil, err
	}
	v := &view{gets: map[string]*Get{}, today: today, list: make([]Get, 0, len(gets))}
	for _, g := range gets {
		v.list = append(v.list, s.getOut(g))
	}
	for i := range v.list {
		g := &v.list[i]
		if _, newer := v.gets[g.Key]; !newer { // (the list is the newest first)
			v.gets[g.Key] = g
		}
	}
	return v, nil
}

func (v *view) limits() Limits {
	l := Limits{AtOnce: GetsAtOnce, PerDay: GetsADay, Today: v.today}
	for _, g := range v.list {
		if store.MusicGetUnderWay(g.State) {
			l.UnderWay++
		}
	}
	return l
}

// withGet puts the profile's get of a card's song on the card.
func (v *view) withGet(c *Card) *Get {
	g := v.gets[c.Key]
	if g != nil {
		cg := *g
		cg.Track = nil
		c.Get = &cg
	}
	return g
}

// suggest is what of cards is suggested to the profile: not what the library has, not
// what it hid (a song or an album of an artist it hid neither), not a song longer than
// the source fetches (hours of rain a history played: a get of it would only fail), each
// thing once across the rows of a page (seen), at most limit. A song it is getting
// stays, with its get; one whose get arrived stays as the library's own song (fill
// reads it).
func (v *view) suggest(cards []Card, seen map[string]bool, limit int) []Card {
	out := []Card{}
	for _, c := range cards {
		if len(out) >= limit {
			break
		}
		if seen[c.Kind+c.Key] || v.hidden[c.Kind+"\x1f"+hiddenKey(&c)] {
			continue
		}
		if c.Kind != "artist" && len(c.Artists) > 0 && v.hidden["artist\x1f"+music.ArtistKey(c.Artists[0].Name)] {
			continue
		}
		switch c.Kind {
		case "song":
			g := v.withGet(&c)
			_, has := v.lm.Song(c.Title, c.names())
			switch {
			case g != nil && g.TrackID != "":
				c.track = g.TrackID // it arrived: the card becomes the library's song
			case has:
				continue // the library has it (also when a get of it failed and it came another way)
			case g == nil && v.longest > 0 && c.Seconds > v.longest:
				continue // longer than the source fetches
			}
		case "album":
			if v.lm.HasRelease(c.Title, c.names()) {
				continue
			}
		case "artist":
			if v.lm.HasArtist(c.Title) {
				continue
			}
		}
		seen[c.Kind+c.Key] = true
		out = append(out, c)
	}
	return out
}

// onPage is cards as an artist's page, an album's page or a search shows them: all of
// them, each saying what the library has of it. A song the library has carries the
// library's song (fill reads it); an album or an artist it has says so.
func (v *view) onPage(cards []Card) []Card {
	out := make([]Card, 0, len(cards))
	for _, c := range cards {
		switch c.Kind {
		case "song":
			g := v.withGet(&c)
			if id, has := v.lm.Song(c.Title, c.names()); has {
				c.InLibrary, c.track = true, id
			}
			if c.track == "" && g != nil {
				c.track = g.TrackID
			}
		case "album":
			c.InLibrary = v.lm.HasRelease(c.Title, c.names())
		case "artist":
			c.InLibrary = v.lm.HasArtist(c.Title)
		}
		out = append(out, c)
	}
	return out
}

// fill reads the library's songs that the cards of these lists, and the profile's gets,
// name, in one read, and puts each where it belongs.
func (v *view) fill(ctx context.Context, s *Service, scope string, lists ...[]Card) error {
	want := map[string]bool{}
	for _, list := range lists {
		for _, c := range list {
			if c.track != "" {
				want[c.track] = true
			}
		}
	}
	for _, g := range v.list {
		if g.TrackID != "" {
			want[g.TrackID] = true
		}
	}
	if len(want) == 0 {
		return nil
	}
	ids := make([]string, 0, len(want))
	for id := range want {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	tracks, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{IDs: ids, Limit: len(ids)})
	if err != nil {
		return err
	}
	by := make(map[string]*model.MusicTrack, len(tracks))
	for i := range tracks {
		by[tracks[i].ID] = &tracks[i]
	}
	for _, list := range lists {
		for i := range list {
			if t := by[list[i].track]; t != nil {
				list[i].Track = t
			}
		}
	}
	for i := range v.list {
		if t := by[v.list[i].TrackID]; t != nil {
			v.list[i].Track = t
		}
	}
	return nil
}

// hiddenOf is what a profile does not want suggested, by kind and key: read once, and
// kept with every change made here.
func (s *Service) hiddenOf(ctx context.Context, scope string) (map[string]bool, error) {
	s.mu.Lock()
	p := s.profileLocked(scope)
	if p.hidden != nil {
		h := p.hidden
		s.mu.Unlock()
		return h, nil
	}
	s.mu.Unlock()
	list, err := s.store.MusicHiddenOf(ctx, scope)
	if err != nil {
		return nil, err
	}
	h := map[string]bool{}
	for _, x := range list {
		h[x.Kind+"\x1f"+x.Key] = true
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.profileLocked(scope); p.hidden == nil {
		p.hidden = h
	} else {
		h = p.hidden // (read by another request meanwhile: one map, so that a change reaches both)
	}
	return h, nil
}

// Hide takes something off a profile's suggestions (on), or puts it back. kind is "song",
// "album" or "artist"; title and artists are the card's.
func (s *Service) Hide(ctx context.Context, scope, kind, title string, artists []string, on bool) error {
	if kind != "song" && kind != "album" && kind != "artist" {
		return errors.New("kind must be song, album or artist")
	}
	title = musicsource.Text(title)
	if title == "" {
		return errors.New("a title is needed")
	}
	c := Card{Kind: kind, Title: title}
	for _, a := range artists {
		if a = musicsource.Text(a); a != "" && len(c.Artists) < 20 {
			c.Artists = append(c.Artists, Named{Name: a})
		}
	}
	h := store.MusicHidden{Kind: kind, Key: hiddenKey(&c), Title: title, Artist: c.credit()}
	if _, err := s.hiddenOf(ctx, scope); err != nil { // (read before the change, so that the kept list has it once)
		return err
	}
	if err := s.store.SetMusicHidden(ctx, scope, h, on); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.profileLocked(scope)
	// A new map: a request that is reading the old one goes on reading it.
	next := make(map[string]bool, len(p.hidden)+1)
	for k := range p.hidden {
		next[k] = true
	}
	if on {
		next[kind+"\x1f"+h.Key] = true
	} else {
		delete(next, kind+"\x1f"+h.Key)
	}
	p.hidden = next
	return nil
}

// ---- making the rows ----

// makeRowsLocked starts the making of a profile's rows (s.mu held; none is under way).
// behind: rows are being answered meanwhile, so nobody waits for these calls.
func (s *Service) makeRowsLocked(scope string, p *profile, behind bool, gen int) {
	done := make(chan struct{})
	p.job = done
	life := s.life
	s.waiting.Add(1)
	safe.Work("music discover: a profile's rows", func() {
		defer s.waiting.Done()
		ctx, cancel := context.WithTimeout(life, 4*time.Minute)
		defer cancel()
		if behind {
			ctx = musicsource.Background(ctx)
		}
		err := safe.DoErr("music discover: a profile's rows", scope, func() error { return s.makeRows(ctx, scope, gen) })
		if err != nil && ctx.Err() == nil {
			slog.Warn("music discover: a profile's rows were not all made; what there is stands", "err", err)
		}
		s.mu.Lock()
		if gen == s.gen {
			p.job = nil
			p.made = true
			p.at = s.Now()
			if err != nil {
				p.at = s.Now().Add(rowsRetry - RowsLife) // tried again shortly, not at every request
			}
		}
		s.mu.Unlock()
		close(done)
	})
}

// setRow puts a made row in its slot (an empty one clears the slot).
func (s *Service) setRow(scope string, gen, slot int, r Row) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if gen == s.gen {
		s.profileLocked(scope).rows[slot] = r
	}
}

// makeRows makes a profile's rows, each put in its place as it is ready. A row the
// source could not be asked for stays as it was; the error says something was not made.
func (s *Service) makeRows(ctx context.Context, scope string, gen int) error {
	c, about, _ := s.source()
	if c == nil {
		return ErrNoSource
	}
	// Until the source said what it can do, everything is tried.
	can := func(what string) bool { return about == nil || about.Does(what) }
	lm, err := s.music.LibraryMatcher(ctx)
	if err != nil {
		return err
	}
	names, err := s.music.ImportNames(ctx, lm, scope)
	if err != nil {
		return err
	}
	s.mu.Lock()
	if gen == s.gen {
		s.profileLocked(scope).names = names
	}
	s.mu.Unlock()
	lm = lm.WithNames(names)
	// note keeps what the source could not be asked for: the rows are then tried again
	// shortly. (How each call went is noted where it is made: heard.)
	var failed error
	note := func(err error) {
		if err != nil && !errors.Is(err, musicsource.ErrNotFound) && !errors.Is(err, musicsource.ErrUnsupported) {
			failed = errors.Join(failed, err)
		}
	}

	// From the history: listed from the library's own tables (what the source said of
	// its songs before is with them, so the row stands at once).
	if err := s.readMisses(ctx, scope, gen); err != nil {
		return err
	}

	// Because you listened to X.
	seeds, err := s.seeds(ctx, scope)
	if err != nil {
		return err
	}
	for i := 0; i < seedRows; i++ {
		if i >= len(seeds) || !can("similar") {
			s.setRow(scope, gen, slotBecause+i, Row{})
			continue
		}
		seed := seeds[i]
		songs, err := s.similarTo(ctx, c, gen, seed.id, seed.seed)
		note(err)
		if err != nil {
			continue // the row of before stands
		}
		row := Row{Key: "because:" + seed.id, Title: "Because you listened to " + seed.seed.Title}
		for _, song := range songs {
			card := songCard(song)
			card.Why = "like " + seed.seed.Title
			row.Items = append(row.Items, card)
		}
		s.setRow(scope, gen, slotBecause+i, row)
	}

	// The history's songs the source was not asked about yet: asked now, after the rows
	// that are one quick call each. A source that reads at a pace may take a while over
	// fifty songs it never read (and say "later" on the way: resolve waits that out).
	if can("resolve") {
		// (With nothing left to ask about, the source said nothing: not noted as an answer.)
		if asked, err := s.resolveMisses(ctx, c, scope, gen, resolveAtOnce); asked {
			note(err)
		} else if err != nil {
			return err
		}
	}

	// More from artists you play, and artists like one of them.
	if !can("artist") || !can("resolve") {
		s.setRow(scope, gen, slotMore, Row{})
		s.setRow(scope, gen, slotLike, Row{})
		return failed
	}
	pages, err := s.artistPages(ctx, c, gen, scope, lm, note)
	if err != nil {
		return err
	}
	if pages == nil {
		return failed // the source could not be asked: the rows of before stand
	}
	year := s.Now().Year()
	more := Row{Key: "more", Title: "More from artists you play"}
	perArtist := make([][]Card, len(pages))
	for i, p := range pages {
		for _, list := range [][]musicsource.Album{p.page.Singles, p.page.Albums} {
			for _, a := range list {
				if int(a.Year) < year-1 {
					continue
				}
				card := albumCard(a)
				if len(card.Artists) == 0 {
					card.Artists = []Named{{Name: p.page.Artist.Name, Ref: p.page.Artist.Ref}}
					card.Key = publicKey("album", songKeyOf(card.Title, card.names()))
				}
				card.Why = "new from " + p.page.Artist.Name
				perArtist[i] = append(perArtist[i], card)
			}
		}
		sort.SliceStable(perArtist[i], func(a, b int) bool { return perArtist[i][a].Year > perArtist[i][b].Year })
	}
	for n := 0; ; n++ { // one of each artist in turn
		any := false
		for i := range perArtist {
			if n < len(perArtist[i]) {
				more.Items = append(more.Items, perArtist[i][n])
				any = true
			}
		}
		if !any {
			break
		}
	}
	if len(more.Items) == 0 {
		more = Row{}
	}
	s.setRow(scope, gen, slotMore, more)

	like, most := Row{}, 2 // (an artist with three unknown artists like them, at least)
	for _, p := range pages {
		var cards []Card
		for _, a := range p.page.Similar {
			if lm.HasArtist(a.Name) {
				continue
			}
			card := artistCard(a)
			card.Why = "like " + p.name
			cards = append(cards, card)
		}
		if len(cards) > most {
			most = len(cards)
			like = Row{Key: "like:" + p.id, Title: "Artists like " + p.name, Items: cards}
		}
	}
	s.setRow(scope, gen, slotLike, like)
	return failed
}

// readMisses reads the songs of a profile's history that the library lacks, the ones
// played of late before the others and the most played first, with what was kept of
// what the source said of each.
func (s *Service) readMisses(ctx context.Context, scope string, gen int) error {
	read, err := s.store.MusicImportedMisses(ctx, scope, missPlays, missesRead)
	if err != nil {
		return err
	}
	now := s.Now()
	weight := func(m store.MusicImportedMiss) float64 {
		switch age := now.Sub(m.LastAt); {
		case age < 90*24*time.Hour:
			return 3 * float64(m.Plays)
		case age < 365*24*time.Hour:
			return 1.5 * float64(m.Plays)
		}
		return float64(m.Plays)
	}
	sort.SliceStable(read, func(a, b int) bool { return weight(read[a]) > weight(read[b]) })
	known := make([]store.MusicKnown, len(read))
	for i, m := range read {
		known[i] = m.Known
	}
	said, err := s.store.MusicSourceSongs(ctx, known)
	if err != nil {
		return err
	}
	misses := make([]miss, len(read))
	for i, m := range read {
		misses[i].MusicImportedMiss = m
		if k, ok := said[m.Known]; ok && (k.Ref != "" || now.Sub(k.ResolvedAt) < notKnownFor) {
			misses[i].asked, misses[i].song = true, k
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if gen == s.gen {
		s.profileLocked(scope).misses = misses
	}
	return nil
}

// resolveMisses asks the source about the first songs of a profile's history it was not
// asked about yet (at most atMost of them, the ones the profile hid left out), keeps what
// it said and puts it with the songs. asked: the source was asked (the error, if any, is
// then how that went; with asked false it is the server's own).
func (s *Service) resolveMisses(ctx context.Context, c *musicsource.Client, scope string, gen, atMost int) (asked bool, err error) {
	hidden, err := s.hiddenOf(ctx, scope)
	if err != nil {
		return false, err
	}
	s.mu.Lock()
	var ask []store.MusicImportedMiss
	for _, m := range s.profileLocked(scope).misses {
		if len(ask) >= atMost {
			break
		}
		if !m.asked && !hidden["song\x1f"+songKeyOf(m.Title, []string{m.Artist})] {
			ask = append(ask, m.MusicImportedMiss)
		}
	}
	s.mu.Unlock()
	for start := 0; start < len(ask); start += musicsource.MaxResolve {
		part := ask[start:min(start+musicsource.MaxResolve, len(ask))]
		seeds := make([]musicsource.Seed, len(part))
		for i, m := range part {
			seeds[i] = musicsource.Seed{Title: m.Title, Artists: []string{m.Artist}, Known: []musicsource.Known{{Service: m.Known.Service, ID: m.Known.ID}}}
		}
		asked = true
		songs, err := s.resolve(ctx, c, gen, seeds)
		if err != nil {
			return true, err
		}
		now := s.Now()
		said := make([]store.MusicSourceSong, len(part))
		for i, m := range part {
			said[i] = store.MusicSourceSong{Known: m.Known, ResolvedAt: now}
			if song := songs[i]; song != nil {
				k := &said[i]
				k.Ref, k.Title, k.Seconds, k.Year, k.Art = song.Ref, song.Title, int(song.Seconds), int(song.Year), song.Art
				for _, a := range song.Artists {
					k.Artists = append(k.Artists, store.MusicSourceArtist{Name: a.Name, Ref: a.Ref})
				}
				if song.Album != nil {
					k.Album, k.AlbumRef = song.Album.Title, song.Album.Ref
				}
			}
		}
		if err := s.store.SaveMusicSourceSongs(ctx, said); err != nil {
			return false, err
		}
		by := map[store.MusicKnown]store.MusicSourceSong{}
		for _, k := range said {
			by[k.Known] = k
		}
		s.mu.Lock()
		if gen == s.gen {
			p := s.profileLocked(scope)
			for i := range p.misses {
				if k, ok := by[p.misses[i].Known]; ok {
					p.misses[i].asked, p.misses[i].song = true, k
				}
			}
		}
		s.mu.Unlock()
	}
	return asked, nil
}

// topUp asks the source about more of a profile's history, behind the answer that found
// its row short: once at a time, and not more often than topUpEvery.
func (s *Service) topUp(scope string, gen int) {
	c, about, _ := s.source()
	if c == nil || (about != nil && !about.Does("resolve")) {
		return
	}
	s.mu.Lock()
	p := s.profileLocked(scope)
	left := false
	for _, m := range p.misses {
		if !m.asked {
			left = true
			break
		}
	}
	// (Nor while the source holds back: it said "later" for longer than is waited out, and was asked again a moment
	// after by the page that came next, its row being short: CI caught the second ask once.)
	if !left || p.toppingUp || s.Now().Sub(p.topUpAt) < topUpEvery || gen != s.gen || s.Now().Before(s.heldUntil) {
		s.mu.Unlock()
		return
	}
	p.toppingUp, p.topUpAt = true, s.Now()
	life := s.life
	s.mu.Unlock()
	s.waiting.Add(1)
	safe.Work("music discover: more of a history's songs", func() {
		defer s.waiting.Done()
		ctx, cancel := context.WithTimeout(musicsource.Background(life), 2*time.Minute)
		defer cancel()
		err := safe.DoErr("music discover: more of a history's songs", scope, func() error {
			_, err := s.resolveMisses(ctx, c, scope, gen, musicsource.MaxResolve)
			return err
		})
		if err != nil && ctx.Err() == nil {
			slog.Warn("music discover: more of a history's songs could not be asked about", "err", err)
		}
		s.mu.Lock()
		p.toppingUp = false
		s.mu.Unlock()
	})
}

// seed is a song of the library that a row is made from.
type seed struct {
	id   string
	seed musicsource.Seed
}

// seeds are the songs today's "Because you listened to" rows are made from: three of
// the profile's most played of the last weeks and its newest hearts (of its most played
// ever, when those are too few), the same three for the whole day.
func (s *Service) seeds(ctx context.Context, scope string) ([]seed, error) {
	now := s.Now()
	ids, err := s.store.MusicPlayedMostSince(ctx, scope, now.Add(-recentWeeks*7*24*time.Hour), 12)
	if err != nil {
		return nil, err
	}
	hearts, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{Favorite: true, Sort: "favorited", Limit: 6})
	if err != nil {
		return nil, err
	}
	for _, t := range hearts {
		ids = append(ids, t.ID)
	}
	if len(ids) < seedRows {
		ever, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{Played: true, Sort: "plays", Limit: 12})
		if err != nil {
			return nil, err
		}
		for _, t := range ever {
			ids = append(ids, t.ID)
		}
	}
	ids = unique(ids)
	if len(ids) == 0 {
		return nil, nil
	}
	picked := pickForTheDay(ids, scope, now, seedRows)
	return s.seedsOf(ctx, scope, picked)
}

// seedsOf are songs of the library as the source is told of them: title, every artist
// credited, album, length, and the names imported histories have for them.
func (s *Service) seedsOf(ctx context.Context, scope string, ids []string) ([]seed, error) {
	tracks, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{IDs: ids, Limit: len(ids)})
	if err != nil {
		return nil, err
	}
	known, err := s.store.MusicKnownNames(ctx, ids)
	if err != nil {
		return nil, err
	}
	by := map[string]model.MusicTrack{}
	for _, t := range tracks {
		by[t.ID] = t
	}
	var out []seed
	for _, id := range ids {
		t, ok := by[id]
		if !ok {
			continue
		}
		sd := musicsource.Seed{Title: t.Title, Album: t.Album, Seconds: int(t.DurationMs / 1000)}
		for _, a := range t.Artists {
			sd.Artists = append(sd.Artists, a.Name)
		}
		if len(sd.Artists) == 0 {
			sd.Artists = []string{t.Artist}
		}
		for _, k := range known[id] {
			sd.Known = append(sd.Known, musicsource.Known{Service: k.Service, ID: k.ID})
		}
		out = append(out, seed{id: id, seed: sd})
	}
	return out, nil
}

func unique(ids []string) []string {
	seen := map[string]bool{}
	out := ids[:0:0]
	for _, id := range ids {
		if !seen[id] {
			seen[id] = true
			out = append(out, id)
		}
	}
	return out
}

// pickForTheDay picks n of ids, the same ones for a profile for the whole of a day (the
// server's own day) and others the next.
func pickForTheDay(ids []string, scope string, now time.Time, n int) []string {
	sum := sha256.Sum256([]byte(scope + "\x1f" + now.Format("2006-01-02")))
	r := rand.New(rand.NewSource(int64(binary.LittleEndian.Uint64(sum[:8]))))
	order := r.Perm(len(ids))
	if n > len(ids) {
		n = len(ids)
	}
	out := make([]string, n)
	for i := 0; i < n; i++ {
		out[i] = ids[order[i]]
	}
	return out
}

// similarTo are the songs like a song of the library, kept for pageLife.
func (s *Service) similarTo(ctx context.Context, c *musicsource.Client, gen int, id string, sd musicsource.Seed) ([]musicsource.Song, error) {
	if songs, ok := s.similar.get(id, s.Now()); ok {
		return songs, nil
	}
	songs, err := c.Similar(ctx, []musicsource.Seed{sd}, 50)
	s.heard(gen, err)
	if err != nil {
		return nil, err
	}
	s.similar.put(id, songs, s.Now())
	return songs, nil
}

// artistOf is one of the profile's top artists with their page at the source.
type artistOf struct {
	id, name string
	page     *musicsource.ArtistPage
}

// artistPages are the source's pages of the artists today's rows are made from: some of
// the profile's top artists, the same for the whole day. The source is asked where each
// of them is (by one of their songs, once, kept a week) and for each page (kept a day).
// nil with no error: the source could not be asked (note was told why).
func (s *Service) artistPages(ctx context.Context, c *musicsource.Client, gen int, scope string, lm *music.LibraryMatcher, note func(error)) ([]artistOf, error) {
	top, _, err := s.store.ListMusicArtists(ctx, scope, store.MusicArtistQuery{Sort: "plays", Limit: topArtists})
	if err != nil {
		return nil, err
	}
	by := map[string]model.MusicArtist{}
	var ids []string
	for _, a := range top {
		if a.PlayCount > 0 {
			by[a.ID] = a
			ids = append(ids, a.ID)
		}
	}
	now := s.Now()
	picked := pickForTheDay(ids, scope, now, pickedArtists)
	// Where the source has each of them: asked by their most played songs, all in one call.
	var seeds []musicsource.Seed
	var whose []string
	for _, id := range picked {
		if _, ok := s.refs.get(id, now); ok {
			continue
		}
		songs, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{ArtistID: id, Sort: "plays", Limit: 2})
		if err != nil {
			return nil, err
		}
		var songIDs []string
		for _, t := range songs {
			songIDs = append(songIDs, t.ID)
		}
		of, err := s.seedsOf(ctx, scope, songIDs)
		if err != nil {
			return nil, err
		}
		for _, sd := range of {
			if len(seeds) < musicsource.MaxResolve {
				seeds = append(seeds, sd.seed)
				whose = append(whose, id)
			}
		}
	}
	if len(seeds) > 0 {
		songs, err := s.resolve(ctx, c, gen, seeds)
		note(err)
		if err != nil {
			return nil, nil
		}
		found := map[string]string{}
		for i, song := range songs {
			if song == nil || found[whose[i]] != "" {
				continue
			}
			want := music.ArtistKey(by[whose[i]].Name)
			for _, a := range song.Artists {
				if a.Ref != "" && music.ArtistKey(a.Name) == want {
					found[whose[i]] = a.Ref
					break
				}
			}
			// The song has one artist there, under another spelling: theirs.
			if found[whose[i]] == "" && len(song.Artists) == 1 && song.Artists[0].Ref != "" && lm.HasArtist(song.Artists[0].Name) {
				found[whose[i]] = song.Artists[0].Ref
			}
		}
		for _, id := range unique(whose) {
			s.refs.put(id, found[id], now) // ("": the source does not know them; asked again in a week)
		}
	}
	var out []artistOf
	for _, id := range picked {
		ref, _ := s.refs.get(id, now)
		if ref == "" {
			continue
		}
		page, err := s.artistPage(ctx, c, gen, ref)
		note(err)
		if errors.Is(err, musicsource.ErrNotFound) {
			continue
		}
		if err != nil {
			return nil, nil
		}
		out = append(out, artistOf{id: id, name: by[id].Name, page: page})
	}
	if out == nil {
		out = []artistOf{}
	}
	return out, nil
}

// artistPage is an artist's page at the source, kept for pageLife.
func (s *Service) artistPage(ctx context.Context, c *musicsource.Client, gen int, ref string) (*musicsource.ArtistPage, error) {
	if page, ok := s.artists.get(ref, s.Now()); ok {
		return page, nil
	}
	page, err := c.Artist(ctx, ref)
	s.heard(gen, err)
	if err != nil {
		return nil, err
	}
	s.artists.put(ref, page, s.Now())
	return page, nil
}
