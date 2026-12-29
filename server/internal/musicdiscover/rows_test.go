package musicdiscover_test

import (
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
)

// The row from the history: the songs the profile's imported history played three times
// or more that the library lacks, the ones played of late first; the source is asked
// about each once, whatever is restarted, and never about a song the library has.
func TestTheHistorysSongsAreSuggested(t *testing.T) {
	w := newWorld(t)
	lib := w.song("Europapa", "Joost")
	w.heard("vid-europapa", "Europapa", "Joost", 9, time.Hour, lib) // in the library: a listen of it
	w.heard("vid-old", "An Old Favourite", "Band", 12, 400*24*time.Hour, "")
	w.heard("vid-new", "Played Last Week", "Singer", 5, 7*24*time.Hour, "")
	w.heard("vid-twice", "Played Twice", "Singer", 2, time.Hour, "")
	w.heard("vid-gone", "Nobody Knows This", "Ghost", 4, time.Hour, "")
	old, recent := sourcetest.Song("An Old Favourite", "Band", 201), sourcetest.Song("Played Last Week", "Singer", 187)
	w.src.Resolved["An Old Favourite"], w.src.Resolved["Played Last Week"] = &old, &recent

	page := w.rows()
	r := row(page, "history")
	if r == nil || r.Title != "From your history" || titles(r.Items) != "Played Last Week | An Old Favourite" {
		t.Fatalf("the history's row = %+v (rows: %s)", r, keys(page))
	}
	if c := r.Items[0]; c.Kind != "song" || c.Ref != "s-played-last-week" || c.Why != "played 5 times" || c.Seconds != 187 || c.Art != "p-played-last-week" || c.Artists[0].Name != "Singer" || c.Key == "" {
		t.Errorf("its first card = %+v", c)
	}
	// What the source was asked: the three songs the library lacks, in one call, each
	// with the name the history has for it; not the song of the library, not the one
	// played twice.
	asked := w.src.Calls("/v1/resolve")
	if len(asked) != 1 {
		t.Fatalf("resolve was asked %d times: %+v", len(asked), asked)
	}
	for _, want := range []string{`"title":"Played Last Week"`, `"known":[{"service":"music","id":"vid-new"}]`, `"An Old Favourite"`, `"Nobody Knows This"`} {
		if !strings.Contains(asked[0].Body, want) {
			t.Errorf("resolve was asked without %s: %s", want, asked[0].Body)
		}
	}
	for _, not := range []string{"Europapa", "Played Twice"} {
		if strings.Contains(asked[0].Body, not) {
			t.Errorf("resolve was asked about %q: %s", not, asked[0].Body)
		}
	}
	// Asked again, and by a server started anew: what the source said is kept.
	w.later(13 * time.Hour)
	_ = w.rows()
	again := w.service(w.src.Config())
	if _, err := again.Rows(w.ctx, w.scope); err != nil {
		t.Fatal(err)
	}
	again.Wait()
	page, err := again.Rows(w.ctx, w.scope)
	if err != nil || row(page, "history") == nil || len(row(page, "history").Items) != 2 {
		t.Fatalf("the history's row after a restart = %+v, %v", page, err)
	}
	if n := len(w.src.Calls("/v1/resolve")); n != 1 {
		t.Errorf("resolve was asked %d times in all, want once (what it said is kept; also that it does not know a song)", n)
	}
	// The song comes into the library: it is not suggested any more.
	w.song("Played Last Week", "Singer")
	if r := row(w.rows(), "history"); r == nil || titles(r.Items) != "An Old Favourite" {
		t.Errorf("after the song came in: %+v", r)
	}
}

// "Because you listened to X": the songs like three of the profile's most played of late,
// without what the library has, what the profile hid, and what a row above already shows.
func TestBecauseYouListenedTo(t *testing.T) {
	w := newWorld(t)
	bye := w.song("Bye Bye Bye", "*NSYNC")
	gossip := w.song("GOSSIP", "Måneskin", "Tom Morello")
	crown := w.song("Heavy Is the Crown", "Linkin Park")
	w.song("I Want It That Way", "Backstreet Boys") // in the library, never played
	w.played(bye, 5, 24*time.Hour)
	w.played(gossip, 3, 24*time.Hour)
	w.played(crown, 2, 24*time.Hour)
	w.heard("vid-bye", "Bye Bye Bye", "*NSYNC", 4, time.Hour, bye)
	w.src.Similar["Bye Bye Bye"] = []musicsource.Song{
		sourcetest.Song("It's Gonna Be Me", "*NSYNC", 192),
		sourcetest.Song("I Want It That Way", "Backstreet Boys", 213), // the library has it
		sourcetest.Song("Everybody", "Backstreet Boys", 225),
		sourcetest.Song("Bye Bye Bye", "*NSYNC", 200), // the seed itself
	}
	w.src.Similar["GOSSIP"] = []musicsource.Song{
		sourcetest.Song("Everybody (Radio Edit)", "Backstreet Boys", 225), // shown in the row above
		sourcetest.Song("Beggin'", "Måneskin", 211),
	}
	w.src.Similar["Heavy Is the Crown"] = []musicsource.Song{sourcetest.Song("The Emptiness Machine", "Linkin Park", 190)}

	page := w.rows()
	if keys(page) != "because because because" {
		t.Fatalf("rows = %q", keys(page))
	}
	// (Which of the three comes first changes by the day: "Everybody" is in whichever of
	// the two rows that name it comes first, and only there.)
	everybody := 0
	for _, r := range page.Rows {
		everybody += strings.Count(titles(r.Items), "Everybody")
	}
	if everybody != 1 {
		t.Errorf("\"Everybody\" is on the page %d times, want once", everybody)
	}
	for key, want := range map[string]string{bye: "It's Gonna Be Me", gossip: "Beggin'", crown: "The Emptiness Machine"} {
		if r := row(page, "because:"+key); r == nil || without(r.Items, "Everybody") != want {
			t.Errorf("the row of %s = %+v, want %q", key, r, want)
		}
	}
	if r := row(page, "because:"+bye); r == nil || r.Title != "Because you listened to Bye Bye Bye" {
		t.Fatalf("the row of Bye Bye Bye = %+v", r)
	}
	if c := row(page, "because:"+bye).Items[0]; c.Why != "like Bye Bye Bye" {
		t.Errorf("why = %q", c.Why)
	}
	// The seed went out with every artist it credits and the name the history has for it.
	var sent string
	for _, c := range w.src.Calls("/v1/similar") {
		if strings.Contains(c.Body, "GOSSIP") {
			sent += c.Body
		}
		if strings.Contains(c.Body, "Bye Bye Bye") && !strings.Contains(c.Body, `"known":[{"service":"music","id":"vid-bye"}]`) {
			t.Errorf("the seed went out without the history's name for it: %s", c.Body)
		}
	}
	if !strings.Contains(sent, `"artists":["Måneskin","Tom Morello"]`) || !strings.Contains(sent, `"seconds":200`) {
		t.Errorf("the seed sent for GOSSIP: %s", sent)
	}
	if n := len(w.src.Calls("/v1/similar")); n != 3 {
		t.Errorf("similar was asked %d times, want 3", n)
	}

	// Not interested: the song goes from the profile's rows, and comes back when taken back.
	if err := w.d.Hide(w.ctx, w.scope, "song", "Beggin'", []string{"Måneskin"}, true); err != nil {
		t.Fatal(err)
	}
	if r := row(w.rows(), "because:"+gossip); r != nil && strings.Contains(titles(r.Items), "Beggin'") {
		t.Errorf("a hidden song is still suggested: %q", titles(r.Items))
	}
	// An artist hidden takes their songs along.
	if err := w.d.Hide(w.ctx, w.scope, "artist", "Linkin Park", nil, true); err != nil {
		t.Fatal(err)
	}
	if r := row(w.rows(), "because:"+crown); r != nil {
		t.Errorf("the songs of a hidden artist are still suggested: %q", titles(r.Items))
	}
	if err := w.d.Hide(w.ctx, w.scope, "song", "Beggin'", []string{"Måneskin"}, false); err != nil {
		t.Fatal(err)
	}
	if r := row(w.rows(), "because:"+gossip); r == nil || !strings.Contains(titles(r.Items), "Beggin'") {
		t.Errorf("a song shown again is not suggested: %+v", r)
	}
	// What a profile hid is its own, and is kept: a server started anew knows it.
	again := w.service(w.src.Config())
	if _, err := again.Rows(w.ctx, w.scope); err != nil {
		t.Fatal(err)
	}
	again.Wait()
	page, _ = again.Rows(w.ctx, w.scope)
	if r := row(page, "because:"+crown); r != nil {
		t.Errorf("after a restart the hidden artist's songs are suggested: %q", titles(r.Items))
	}
	// And none of that asked the source again within the rows' life.
	if n := len(w.src.Calls("/v1/similar")); n != 6 {
		t.Errorf("similar was asked %d times, want 6 (three for each server)", n)
	}
}

// With too little played of late, the seeds are the profile's newest hearts and its most
// played ever; a library nobody listened to has no such rows, and asks the source nothing.
func TestTheSeedsOfAQuietProfile(t *testing.T) {
	w := newWorld(t)
	a, b := w.song("Old One", "A"), w.song("Hearted", "B")
	w.song("Never Played", "C")
	if page := w.rows(); len(page.Rows) != 0 || len(w.src.Calls("/v1/similar")) != 0 {
		t.Fatalf("a library nobody listened to: rows %q, %d calls", keys(page), len(w.src.Calls("/v1/similar")))
	}
	w.played(a, 3, 300*24*time.Hour) // long ago
	if err := w.st.SetMusicFavorite(w.ctx, w.scope, "track", b, true); err != nil {
		t.Fatal(err)
	}
	w.src.Similar[""] = []musicsource.Song{sourcetest.Song("Something New", "D", 100)}
	w.later(13 * time.Hour)
	page := w.rows()
	if keys(page) != "because" { // the two seeds' rows name the same song: it is shown once
		t.Fatalf("rows = %q", keys(page))
	}
	var seeds string
	for _, c := range w.src.Calls("/v1/similar") {
		seeds += c.Body
	}
	if !strings.Contains(seeds, "Old One") || !strings.Contains(seeds, "Hearted") || strings.Contains(seeds, "Never Played") {
		t.Errorf("the seeds: %s", seeds)
	}
}

// A request never waits for the source: the first answer says rows are being made, and
// aged rows are answered as they are while new ones are made behind the answer.
func TestRowsNeverWaitForTheSource(t *testing.T) {
	gap := musicsource.BackgroundGap
	musicsource.BackgroundGap = 150 * time.Millisecond
	defer func() { musicsource.BackgroundGap = gap }()
	w := newWorld(t)
	for i, title := range []string{"One", "Two", "Three"} {
		w.played(w.song(title, "Artist "+title), 3-i, time.Hour)
		w.src.Similar[title] = []musicsource.Song{sourcetest.Song("Like "+title, "Someone", 100)}
	}
	// The source answers nothing until the rows were: whoever waits for it waits for good.
	// (Held to 90 ms by the clock, this failed on a machine that was only busy.)
	meanwhile := func(what string) *musicdiscover.Page {
		t.Helper()
		held := make(chan struct{})
		w.src.Lock()
		w.src.Held["/v1/similar"] = held
		w.src.Unlock()
		defer func() {
			w.src.Lock()
			delete(w.src.Held, "/v1/similar")
			w.src.Unlock()
			close(held)
		}()
		var page *musicdiscover.Page
		var err error
		done := make(chan struct{})
		go func() { defer close(done); page, err = w.d.Rows(w.ctx, w.scope) }()
		select {
		case <-done:
		case <-time.After(10 * time.Second):
			t.Fatalf("%s waited for the source", what)
		}
		if err != nil {
			t.Fatalf("%s: %v", what, err)
		}
		return page
	}
	began := time.Now()
	page := meanwhile("the first answer")
	if !page.Making || len(page.Rows) != 0 {
		t.Fatalf("the first answer = %+v; want none yet, and Making", page)
	}
	w.d.Wait()
	first := time.Since(began)
	page, _ = w.d.Rows(w.ctx, w.scope)
	if page.Making || keys(page) != "because because because" {
		t.Fatalf("once made: making %v, rows %q", page.Making, keys(page))
	}
	// Within their life the rows are answered and nothing is asked.
	w.later(11 * time.Hour)
	if page, _ = w.d.Rows(w.ctx, w.scope); page.Making || len(w.src.Calls("/v1/similar")) != 3 {
		t.Fatalf("within the rows' life: making %v, %d calls", page.Making, len(w.src.Calls("/v1/similar")))
	}
	// Aged: answered at once as they are, and made again behind the answer. The songs like
	// a song are kept a day: rows made again half a day on ask the source nothing.
	w.later(2 * time.Hour)
	if page, _ = w.d.Rows(w.ctx, w.scope); !page.Making || keys(page) != "because because because" {
		t.Fatalf("aged rows: making %v, rows %q", page.Making, keys(page))
	}
	w.d.Wait()
	if n := len(w.src.Calls("/v1/similar")); n != 3 {
		t.Fatalf("made again within a day: %d calls, want the first three alone", n)
	}
	// A day on they are asked for again, in the background's lane (a call at a time, a
	// gap apart), while the rows of before are answered.
	w.later(13 * time.Hour)
	w.src.Lock()
	w.src.Similar["One"] = []musicsource.Song{sourcetest.Song("Newer Like One", "Someone", 100)}
	w.src.Unlock()
	began = time.Now()
	page = meanwhile("the answer with aged rows")
	if !page.Making || keys(page) != "because because because" || strings.Contains(fmt.Sprint(page.Rows), "Newer Like One") {
		t.Fatalf("aged rows: making %v, rows %q", page.Making, keys(page))
	}
	w.d.Wait()
	if behind := time.Since(began); behind < 2*musicsource.BackgroundGap {
		t.Errorf("made again in %s (the first time: %s): three calls did not keep the background's gap of %s", behind, first, musicsource.BackgroundGap)
	}
	if page, _ = w.d.Rows(w.ctx, w.scope); page.Making || !strings.Contains(fmt.Sprint(page.Rows), "Newer Like One") || len(w.src.Calls("/v1/similar")) != 6 {
		t.Errorf("after the making: making %v, %d calls, rows %+v", page.Making, len(w.src.Calls("/v1/similar")), page.Rows)
	}
}

// A source that is away: the rows of before stand, the page says so, and it is asked
// again in a while, not at every request.
func TestTheRowsOfBeforeStandWhileTheSourceIsAway(t *testing.T) {
	w := newWorld(t)
	w.played(w.song("One", "Artist"), 3, time.Hour)
	w.src.Similar["One"] = []musicsource.Song{sourcetest.Song("Like One", "Someone", 100)}
	if page := w.rows(); keys(page) != "because" || page.Source.Problem != "" {
		t.Fatalf("rows = %q, problem %q", keys(page), page.Source.Problem)
	}
	w.later(25 * time.Hour)
	w.src.Lock()
	w.src.Status["/v1/"], w.src.Refusal = 500, `{"error":"broken"}`
	w.src.Unlock()
	page := w.rows()
	if keys(page) != "because" || titles(page.Rows[0].Items) != "Like One" || page.Source.Problem != "away" {
		t.Fatalf("with the source away: rows %q, problem %q", keys(page), page.Source.Problem)
	}
	failed := len(w.src.Calls("/v1/similar"))
	for i := 0; i < 5; i++ {
		_ = w.rows()
	}
	if n := len(w.src.Calls("/v1/similar")); n != failed {
		t.Errorf("a source that is away was asked at every request: %d more calls", n-failed)
	}
	// Back: asked again after a while, and the page says nothing is wrong.
	w.src.Lock()
	delete(w.src.Status, "/v1/")
	w.src.Unlock()
	w.later(6 * time.Minute)
	if page := w.rows(); page.Source.Problem != "" || len(w.src.Calls("/v1/similar")) != failed+1 {
		t.Errorf("once back: problem %q, %d calls more", page.Source.Problem, len(w.src.Calls("/v1/similar"))-failed)
	}
	// A key it refuses, and a source that holds back, are said too.
	w.later(25 * time.Hour)
	w.src.Lock()
	w.src.Key = "another-key"
	w.src.Unlock()
	if page := w.rows(); page.Source.Problem != "key" {
		t.Errorf("a refused key: problem %q", page.Source.Problem)
	}
}

// "More from artists you play" and "Artists like X": from the source's pages of some of
// the profile's top artists, found there by one of their songs.
func TestRowsFromTheArtistsAProfilePlays(t *testing.T) {
	w := newWorld(t)
	europapa := w.song("Europapa", "Joost")
	w.song("Luchtballon", "Joost")
	w.played(europapa, 6, time.Hour)
	w.played(w.song("Numb", "Linkin Park"), 2, time.Hour)
	w.song("Tarantallegra", "Kenji") // an artist the library has: never "like" anyone
	year := w.clock().Year()
	song := sourcetest.Song("Europapa", "Joost", 160)
	w.src.Resolved["Europapa"] = &song
	w.src.Artists["a-joost"] = &musicsource.ArtistPage{
		Artist: musicsource.Artist{Ref: "a-joost", Name: "Joost"},
		Singles: []musicsource.Album{
			{Ref: "b-new", Title: "Brand New Single", Kind: "single", Year: musicsource.Number(year)},
			{Ref: "b-luchtballon", Title: "Luchtballon", Kind: "single", Year: musicsource.Number(year)}, // the library has its song
			{Ref: "b-old", Title: "An Old Single", Kind: "single", Year: musicsource.Number(year - 4)},
		},
		Albums:  []musicsource.Album{{Ref: "b-unity", Title: "Unity", Kind: "album", Year: musicsource.Number(year - 1), Songs: 12, Artists: musicsource.NamedList{{Name: "Joost"}}}},
		Similar: []musicsource.Artist{{Ref: "a-1", Name: "Ski Aggu"}, {Ref: "a-2", Name: "Kenji"}, {Ref: "a-3", Name: "Froukje"}, {Ref: "a-4", Name: "S10"}},
	}
	page := w.rows()
	more := row(page, "more")
	if more == nil || more.Title != "More from artists you play" || titles(more.Items) != "Brand New Single | Unity" {
		t.Fatalf("more from artists = %+v (rows %q)", more, keys(page))
	}
	if c := more.Items[0]; c.Kind != "album" || c.Release != "single" || c.Why != "new from Joost" || c.Artists[0].Name != "Joost" || c.Ref != "b-new" {
		t.Errorf("its first card = %+v", c)
	}
	like := row(page, "like")
	if like == nil || like.Title != "Artists like Joost" || titles(like.Items) != "Ski Aggu | Froukje | S10" || like.Items[0].Kind != "artist" || like.Items[0].Why != "like Joost" {
		t.Fatalf("artists like = %+v", like)
	}
	// Linkin Park's song is not known to the source: nothing of theirs, and it is not
	// asked about again for a while.
	if n := len(w.src.Calls("/v1/artists/")); n != 1 {
		t.Errorf("%d artist pages were asked for, want Joost's alone", n)
	}
	// Which artist the row is of: the one with the most artists like them that the
	// library does not have, under whatever name the profile's history gives them. Linkin
	// Park's four are all in the library, under other names; Joost's three are not.
	numb := sourcetest.Song("Numb", "Linkin Park", 185)
	w.src.Lock()
	w.src.Resolved["Numb"] = &numb
	w.src.Artists["a-linkin-park"] = &musicsource.ArtistPage{Artist: musicsource.Artist{Ref: "a-linkin-park", Name: "Linkin Park"},
		Similar: []musicsource.Artist{{Ref: "a-5", Name: "別名一"}, {Ref: "a-6", Name: "別名二"}, {Ref: "a-7", Name: "別名三"}, {Ref: "a-8", Name: "別名四"}}}
	w.src.Unlock()
	for i, alias := range []string{"別名一", "別名二", "別名三", "別名四"} {
		name := fmt.Sprintf("Band %d", i)
		w.song("A Song", name)
		if err := w.ms.SetImportAlias(w.ctx, w.scope, alias, name); err != nil {
			t.Fatal(err)
		}
	}
	w.later(8 * 24 * time.Hour) // (where the source has an artist is kept a week)
	if like := row(w.rows(), "like"); like == nil || like.Title != "Artists like Joost" || len(like.Items) != 3 {
		t.Fatalf("artists like, with an artist whose like are all in the library = %+v", like)
	}
	w.src.Forget()
	w.later(13 * time.Hour)
	_ = w.rows()
	if asked, pages := len(w.src.Calls("/v1/resolve")), len(w.src.Calls("/v1/artists/")); asked != 0 || pages != 0 {
		t.Errorf("made again half a day later: the artists were looked up %d times, %d pages asked for; want none (kept)", asked, pages)
	}
	pagesAsked := len(w.src.Calls("/v1/artists/"))
	// A source that has no artists' pages: no such rows, and nothing asked.
	w.src.Lock()
	w.src.Can = []string{"similar", "resolve", "fetch"}
	w.src.Unlock()
	quiet := w.service(w.src.Config())
	quiet.Start(w.ctxFor(t))
	quiet.Wait() // it said what it can do
	if _, err := quiet.Rows(w.ctx, w.scope); err != nil {
		t.Fatal(err)
	}
	quiet.Wait()
	page, _ = quiet.Rows(w.ctx, w.scope)
	if row(page, "more") != nil || row(page, "like") != nil || len(w.src.Calls("/v1/artists/")) != pagesAsked {
		t.Errorf("a source without artists' pages: rows %q, %d pages asked for", keys(page), len(w.src.Calls("/v1/artists/"))-pagesAsked)
	}
}

// When the history's row runs short (its songs were hidden, or got), more of the history
// is asked of the source behind the answer.
func TestTheHistorysRowIsFilledAgain(t *testing.T) {
	w := newWorld(t)
	for i := 0; i < 120; i++ {
		title := fmt.Sprintf("Song %03d", i)
		w.heard(fmt.Sprintf("vid-%03d", i), title, "Artist", 130-i, time.Hour, "")
		s := sourcetest.Song(title, "Artist", 100)
		w.src.Resolved[title] = &s
	}
	hide := func(from, to int) {
		t.Helper()
		for i := from; i < to; i++ {
			if err := w.d.Hide(w.ctx, w.scope, "song", fmt.Sprintf("Song %03d", i), []string{"Artist"}, true); err != nil {
				t.Fatal(err)
			}
		}
	}
	history := func() *musicdiscover.Row {
		t.Helper()
		page, err := w.d.Rows(w.ctx, w.scope)
		if err != nil {
			t.Fatal(err)
		}
		r := row(page, "history")
		if r == nil {
			t.Fatal("no row from the history")
		}
		return r
	}
	_ = w.rows()
	if r := history(); len(r.Items) != 24 || r.Items[0].Title != "Song 000" {
		t.Fatalf("the history's row: %d cards from %q", len(r.Items), r.Items[0].Title)
	}
	if n := len(w.src.Calls("/v1/resolve")); n != 2 {
		t.Fatalf("resolve was asked %d times for the first rows, want 2 (fifty songs)", n)
	}
	// Forty hidden: ten of the fifty the source was asked about are left.
	hide(0, 40)
	if r := history(); len(r.Items) != 10 {
		t.Fatalf("after hiding forty: %d cards", len(r.Items))
	}
	w.d.Wait() // the row was short: more are asked about, behind that answer
	if n := len(w.src.Calls("/v1/resolve")); n != 3 {
		t.Fatalf("resolve was asked %d times, want one more", n)
	}
	if r := history(); len(r.Items) != 24 || r.Items[0].Title != "Song 040" {
		t.Fatalf("filled again: %d cards from %q", len(r.Items), r.Items[0].Title)
	}
	// Short again at once: not at every request, once in a while.
	hide(40, 64)
	for i := 0; i < 5; i++ {
		if r := history(); len(r.Items) != 11 {
			t.Fatalf("after hiding more: %d cards", len(r.Items))
		}
		w.d.Wait()
	}
	if n := len(w.src.Calls("/v1/resolve")); n != 3 {
		t.Errorf("resolve was asked %d times within the same half minute, want 3", n)
	}
	w.later(time.Minute)
	_ = history()
	w.d.Wait()
	if n := len(w.src.Calls("/v1/resolve")); n != 4 {
		t.Errorf("resolve was asked %d times a minute later, want 4", n)
	}
	if r := history(); len(r.Items) != 24 {
		t.Errorf("filled a second time: %d cards", len(r.Items))
	}
}

// The names a profile's history gives artists are the matcher's: a song suggested under
// the name the service writes is the library's song under its own.
func TestSuggestionsGoByTheNamesTheHistoryTaught(t *testing.T) {
	w := newWorld(t)
	lemon := w.song("Lemon", "Kenshi Yonezu")
	kick := w.song("KICK BACK", "Kenshi Yonezu")
	w.song("Peace Sign", "Kenshi Yonezu")
	w.played(lemon, 3, time.Hour)
	// Two of his songs played under the name the service writes: not matched by the
	// import (it learns the name from them), so they are "misses" that teach the name.
	w.heard("vid-lemon", "Lemon", "米津玄師", 3, time.Hour, "")
	w.heard("vid-kick", "KICK BACK", "米津玄師", 3, time.Hour, "")
	_ = kick
	w.src.Similar["Lemon"] = []musicsource.Song{sourcetest.Song("Peace Sign", "米津玄師", 240), sourcetest.Song("Uma to Shika", "米津玄師", 260)}
	page := w.rows()
	r := row(page, "because")
	if r == nil || titles(r.Items) != "Uma to Shika" {
		t.Fatalf("suggested = %+v; want the one song the library lacks", r)
	}
}

// A song longer than the source says it fetches is not suggested (ten hours of rain a
// history played, an hour's mix among the songs like one): a get of it would only fail.
// A song of no stated length stays, and so does everything while the source states no limit.
func TestSongsLongerThanTheSourceFetchesAreNotSuggested(t *testing.T) {
	w := newWorld(t)
	w.played(w.song("One", "Artist"), 3, time.Hour)
	w.heard("vid-rain", "Ten Hours Of Rain", "Weather", 40, time.Hour, "")
	w.heard("vid-song", "A Song Played", "Singer", 5, time.Hour, "")
	rain, song := sourcetest.Song("Ten Hours Of Rain", "Weather", 36001), sourcetest.Song("A Song Played", "Singer", 200)
	w.src.Resolved["Ten Hours Of Rain"], w.src.Resolved["A Song Played"] = &rain, &song
	w.src.Similar["One"] = []musicsource.Song{
		sourcetest.Song("An Hour's Mix", "Someone", 3600), sourcetest.Song("Just Within", "Someone", 900),
		sourcetest.Song("Just Over", "Someone", 901), sourcetest.Song("Of No Stated Length", "Someone", 0),
	}
	// No limit stated: all of them.
	page := w.rows()
	if got := titles(row(page, "history").Items) + " / " + titles(row(page, "because").Items); got != "Ten Hours Of Rain | A Song Played / An Hour's Mix | Just Within | Just Over | Of No Stated Length" {
		t.Fatalf("with no limit stated: %s", got)
	}
	// Fifteen minutes stated.
	w.src.Lock()
	w.src.Longest = 900
	w.src.Unlock()
	limited := w.service(w.src.Config())
	limited.Start(w.ctxFor(t))
	limited.Wait()
	if _, err := limited.Rows(w.ctx, w.scope); err != nil {
		t.Fatal(err)
	}
	limited.Wait()
	page, err := limited.Rows(w.ctx, w.scope)
	if err != nil {
		t.Fatal(err)
	}
	if got := titles(row(page, "history").Items) + " / " + titles(row(page, "because").Items); got != "A Song Played / Just Within | Of No Stated Length" {
		t.Fatalf("with fifteen minutes stated: %s", got)
	}
	// "More like this" goes by the same rule.
	w.src.Similar["Just Within"] = []musicsource.Song{sourcetest.Song("Another Mix", "Someone", 5000), sourcetest.Song("Another Song", "Someone", 180)}
	like, err := limited.Similar(w.ctx, w.scope, "s-just-within")
	if err != nil || titles(like.Items) != "Another Song" {
		t.Fatalf("more like this: %+v, %v", like, err)
	}
	// One that is being got all the same (asked for from a page) keeps its card.
	if _, _, err := limited.Get(w.ctx, w.scope, "s-just-over", &musicdiscover.Said{Title: "Just Over", Artists: []string{"Someone"}, Seconds: 901}); err != nil {
		t.Fatal(err)
	}
	if page, err = limited.Rows(w.ctx, w.scope); err != nil || titles(row(page, "because").Items) != "Just Within | Just Over | Of No Stated Length" {
		t.Fatalf("with one of them being got: %+v, %v", row(page, "because"), err)
	}
}

// A source that reads its catalogue at a pace says "later" for a moment when it could
// not read every song asked about in time, and answers the same asking from what it
// kept. The making of rows waits that out and asks again: the rows are whole after one
// making, not after several tries five minutes apart. A source that holds back for
// longer is not waited for.
func TestASourceThatSaysLaterForAMomentIsAskedAgain(t *testing.T) {
	w := newWorld(t)
	europapa := w.song("Europapa", "Joost")
	w.played(europapa, 4, time.Hour)
	w.heard("vid-a", "A Song Played", "Singer", 5, time.Hour, "")
	song := sourcetest.Song("A Song Played", "Singer", 200)
	w.src.Resolved["A Song Played"] = &song
	at := sourcetest.Song("Europapa", "Joost", 160)
	w.src.Resolved["Europapa"] = &at
	w.src.Artists["a-joost"] = &musicsource.ArtistPage{
		Artist:  musicsource.Artist{Ref: "a-joost", Name: "Joost"},
		Singles: []musicsource.Album{{Ref: "b-new", Title: "A New Single", Year: musicsource.Number(w.clock().Year()), Kind: "single"}},
	}
	w.src.Lock()
	w.src.Later["/v1/resolve"] = 3 // (twice for the history's songs, once for the artists')
	w.src.Unlock()
	page := w.rows()
	if row(page, "history") == nil || titles(row(page, "history").Items) != "A Song Played" || row(page, "more") == nil || page.Source.Problem != "" {
		t.Fatalf("after one making: rows %q, problem %q", keys(page), page.Source.Problem)
	}
	if n := len(w.src.Calls("/v1/resolve")); n != 5 {
		t.Errorf("resolve was asked %d times, want 5 (three said later, two answered)", n)
	}

	// Holding back for an hour: left alone, the page says so, and what was made stands.
	w.heard("vid-b", "Another Played", "Singer", 6, time.Hour, "")
	w.later(13 * time.Hour)
	w.src.Lock()
	w.src.Status["/v1/resolve"], w.src.Refusal = 503, `{"error":"held","code":"later","retryAfter":3600}`
	w.src.Unlock()
	w.src.Forget()
	began := time.Now()
	page = w.rows()
	// What the page set going behind its answer (more of the history's songs, its row being short) is done before
	// the source's calls are counted: counted while it ran, its ask landed first only on a slow machine (CI, once).
	w.d.Wait()
	if took := time.Since(began); took > 5*time.Second {
		t.Errorf("a source holding back for an hour was waited for: %s", took)
	}
	if n := len(w.src.Calls("/v1/resolve")); n != 1 {
		t.Errorf("a source holding back for an hour was asked %d times, want once", n)
	}
	if titles(row(page, "history").Items) != "A Song Played" || page.Source.Problem != "later" {
		t.Errorf("while it holds back: history %q, problem %q", titles(row(page, "history").Items), page.Source.Problem)
	}
}

// The songs a day's "Because you listened to" rows are made from are that day's: the
// same ones at any hour of it, whoever makes the rows (a server started in the evening
// shows the rows of the morning), and others on other days.
func TestTheSeedsAreTheDays(t *testing.T) {
	w := newWorld(t)
	for i := 0; i < 10; i++ {
		title := fmt.Sprintf("Played %d", i)
		w.played(w.song(title, "Artist"), 3, time.Hour)
		w.src.Similar[title] = []musicsource.Song{sourcetest.Song("Like "+title, "Someone", 100)}
	}
	because := func(d *musicdiscover.Service) string {
		t.Helper()
		if _, err := d.Rows(w.ctx, w.scope); err != nil {
			t.Fatal(err)
		}
		d.Wait()
		page, err := d.Rows(w.ctx, w.scope)
		if err != nil {
			t.Fatal(err)
		}
		var titles []string
		for _, r := range page.Rows {
			if strings.HasPrefix(r.Key, "because:") {
				titles = append(titles, r.Title)
			}
		}
		if len(titles) != 3 {
			t.Fatalf("rows from the songs played: %v", titles)
		}
		return strings.Join(titles, " | ")
	}
	noon := because(w.d) // (the world's clock stands at noon)
	w.later(11*time.Hour + 59*time.Minute)
	if night := because(w.service(w.src.Config())); night != noon {
		t.Errorf("the same day, a minute to midnight: %s; at noon: %s", night, noon)
	}
	days := map[string]bool{noon: true}
	for i := 0; i < 6; i++ {
		w.later(24 * time.Hour)
		days[because(w.service(w.src.Config()))] = true
	}
	if len(days) < 3 {
		t.Errorf("seven days had the same songs to go by but for %d", len(days))
	}
}
