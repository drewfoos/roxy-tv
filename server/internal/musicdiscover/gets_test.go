package musicdiscover_test

import (
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
	"github.com/roxy-media/roxy/server/internal/store"
)

// suggested is a world whose profile is shown songs like one it plays.
func suggested(t *testing.T, titles ...string) *world {
	t.Helper()
	w := newWorld(t)
	w.played(w.song("Bye Bye Bye", "*NSYNC"), 3, time.Hour)
	for _, title := range titles {
		w.src.Similar["Bye Bye Bye"] = append(w.src.Similar["Bye Bye Bye"], sourcetest.Song(title, "Backstreet Boys", 225))
	}
	if page := w.rows(); row(page, "because") == nil || len(row(page, "because").Items) != len(titles) {
		t.Fatalf("the songs suggested: %+v", page.Rows)
	}
	return w
}

func (w *world) get(ref string) *musicdiscover.Get {
	w.t.Helper()
	g, _, err := w.d.Get(w.ctx, w.scope, ref, nil)
	if err != nil {
		w.t.Fatalf("getting %s: %v", ref, err)
	}
	return g
}

// state is how a get of the profile stands now.
func (w *world) state(id string) musicdiscover.Get {
	w.t.Helper()
	gets, _, err := w.d.Gets(w.ctx, w.scope)
	if err != nil {
		w.t.Fatal(err)
	}
	for _, g := range gets {
		if g.ID == id {
			return g
		}
	}
	return musicdiscover.Get{}
}

// A get from the press to the song: asked for, taken by the source, fetched, arrived,
// found in the library by a scan and matched back to its card.
func TestAGetFromThePressToTheSong(t *testing.T) {
	w := suggested(t, "Everybody")
	// Nothing under way: the tracker asks the source nothing, and says so.
	w.src.Forget()
	if wait := w.d.TrackOnce(w.ctx); wait != 0 || len(w.src.Calls("")) != 0 {
		t.Fatalf("an idle look: wait %s, %d calls to the source", wait, len(w.src.Calls("")))
	}
	g := w.get("s-everybody")
	if g.State != "queued" || g.Title != "Everybody" || g.Artist != "Backstreet Boys" || g.Seconds != 225 || g.Art != "p-everybody" || g.Key == "" {
		t.Fatalf("the get = %+v", g)
	}
	if len(w.src.Calls("")) != 0 {
		t.Fatal("the source was told within the request: the answer waited for it")
	}
	// The look after: the source is told, with who asked.
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.TrackEvery {
		t.Errorf("the look that hands a get over waits %s, want %s", wait, musicdiscover.TrackEvery)
	}
	asked := w.src.Calls("/v1/fetches")
	if len(asked) < 1 || asked[0].Method != "POST" || !strings.Contains(asked[0].Body, `"ref":"s-everybody"`) || !strings.Contains(asked[0].Body, `"by":"Drew"`) {
		t.Fatalf("the source was asked: %+v", asked)
	}
	fetch := w.src.FetchOf("s-everybody")
	if fetch == "" || w.state(g.ID).State != "queued" {
		t.Fatalf("after the hand-over: fetch %q, state %q", fetch, w.state(g.ID).State)
	}
	// It is being fetched: the card on the page says so, with how far.
	w.src.Set(fetch, func(f *musicsource.Fetch) { f.State, f.Progress = musicsource.FetchFetching, 0.4 })
	w.d.TrackOnce(w.ctx)
	if st := w.state(g.ID); st.State != "fetching" || st.Progress != 0.4 {
		t.Fatalf("while fetching: %+v", st)
	}
	page := w.rows()
	card := row(page, "because").Items[0]
	if card.Get == nil || card.Get.State != "fetching" || card.Get.ID != g.ID || card.Track != nil {
		t.Fatalf("the card while fetching = %+v", card)
	}
	if page.Limits != (musicdiscover.Limits{AtOnce: 3, PerDay: 50, UnderWay: 1, Today: 1}) {
		t.Errorf("limits = %+v", page.Limits)
	}
	// It arrived: the folders are read, and the song is found by its tags, as the source
	// read them back (it tagged the song under another name for the artist than the card
	// had, and with a guest).
	w.arriving("Everybody (Backstreet's Back)", "BSB Official|A Guest")
	w.src.Set(fetch, func(f *musicsource.Fetch) {
		f.State = musicsource.FetchDone
		f.Arrived = &musicsource.Arrived{Title: "Everybody (Backstreet's Back)", Artists: []string{"BSB Official", "A Guest"}, Album: "Backstreet's Back", Seconds: 225, Codec: "opus"}
	})
	if wait := w.d.TrackOnce(w.ctx); wait != 0 {
		t.Errorf("the look in which the last get arrived waits %s, want 0 (nothing under way)", wait)
	}
	if w.scanned() != 1 {
		t.Fatalf("the music folders were read %d times, want once", w.scanned())
	}
	st := w.state(g.ID)
	if st.State != "done" || st.TrackID == "" || st.Track == nil || st.Track.Title != "Everybody (Backstreet's Back)" {
		t.Fatalf("once arrived: %+v", st)
	}
	// Its card is the library's own song now.
	card = row(w.rows(), "because").Items[0]
	if card.Get == nil || card.Get.State != "done" || card.Track == nil || card.Track.ID != st.TrackID {
		t.Fatalf("the card once arrived = %+v", card)
	}
	// And nothing is asked of the source any more.
	w.src.Forget()
	if wait := w.d.TrackOnce(w.ctx); wait != 0 || len(w.src.Calls("")) != 0 {
		t.Errorf("after it arrived: wait %s, %d calls", wait, len(w.src.Calls("")))
	}
	// A song the library has is not asked for.
	w.song("Larger Than Life", "Backstreet Boys")
	var has *musicdiscover.InLibrary
	if _, _, err := w.d.Get(w.ctx, w.scope, "s-x", &musicdiscover.Said{Title: "Larger Than Life (Official Video)", Artists: []string{"Backstreet Boys"}}); !errors.As(err, &has) || has.TrackID == "" {
		t.Errorf("asking for a song the library has: %v, want InLibrary", err)
	}
}

// What may be asked for: a song that was shown, or one the app names itself when the
// server no longer remembers the card; never one the library has; so many at once.
func TestWhatMayBeAskedFor(t *testing.T) {
	w := suggested(t, "One", "Two", "Three", "Four")
	if _, _, err := w.d.Get(w.ctx, w.scope, "s-never-shown", nil); !errors.Is(err, musicdiscover.ErrUnknownSong) {
		t.Errorf("a ref that was never shown: %v", err)
	}
	if _, _, err := w.d.Get(w.ctx, w.scope, "../../etc/passwd", &musicdiscover.Said{Title: "X"}); !errors.Is(err, musicdiscover.ErrUnknownSong) {
		t.Errorf("a ref that is none: %v", err)
	}
	// Named by the app (the server was started since the card was read): its words, cut.
	g, made, err := w.d.Get(w.ctx, w.scope, "s-said", &musicdiscover.Said{Title: "  Said\nSong " + strings.Repeat("x", 500), Artists: []string{"An Artist", ""}, Album: "Al", Seconds: -4, Art: "../x"})
	if err != nil || !made || len(g.Title) > 300 || !strings.HasPrefix(g.Title, "Said Song x") || g.Artist != "An Artist" || g.Seconds != 0 || g.Art != "" || g.Album != "Al" {
		t.Fatalf("a song the app named: %+v, %v, %v", g, made, err)
	}
	// The same song twice is one get, by its ref and by which song it is.
	one := w.get("s-one")
	if again, made, err := w.d.Get(w.ctx, w.scope, "s-one", nil); err != nil || made || again.ID != one.ID {
		t.Errorf("asked for twice: %+v, %v, %v", again, made, err)
	}
	if again, made, err := w.d.Get(w.ctx, w.scope, "another-ref", &musicdiscover.Said{Title: "One (Official Video)", Artists: []string{"Backstreet Boys"}}); err != nil || made || again.ID != one.ID {
		t.Errorf("the same song under another ref: %+v, %v, %v", again, made, err)
	}
	// Three at once.
	w.get("s-two")
	var many *store.TooManyGets
	if _, _, err := w.d.Get(w.ctx, w.scope, "s-three", nil); !errors.As(err, &many) || many.Day || many.Limit != musicdiscover.GetsAtOnce {
		t.Errorf("a fourth at once: %v", err)
	}
	// A song the library has, under any of its artists.
	w.song("Four", "Someone", "Backstreet Boys")
	var has *musicdiscover.InLibrary
	if _, _, err := w.d.Get(w.ctx, w.scope, "s-four", nil); !errors.As(err, &has) || has.TrackID == "" {
		t.Errorf("a song the library has: %v", err)
	}
	// A source that only suggests.
	w.src.Lock()
	w.src.Can = []string{"similar"}
	w.src.Unlock()
	only := w.service(w.src.Config())
	only.Start(w.ctxFor(t))
	only.Wait()
	if _, _, err := only.Get(w.ctx, w.scope, "s-x", &musicdiscover.Said{Title: "X"}); !errors.Is(err, musicdiscover.ErrCannotFetch) {
		t.Errorf("a source that cannot fetch: %v", err)
	}
	none := w.service(musicsource.Config{})
	if _, _, err := none.Get(w.ctx, w.scope, "s-x", &musicdiscover.Said{Title: "X"}); !errors.Is(err, musicdiscover.ErrNoSource) {
		t.Errorf("no source: %v", err)
	}
	if _, err := none.Rows(w.ctx, w.scope); !errors.Is(err, musicdiscover.ErrNoSource) {
		t.Errorf("rows with no source: %v", err)
	}
}

// What a get comes to when it does not arrive.
func TestWhenAGetDoesNotArrive(t *testing.T) {
	w := suggested(t, "Held Back", "Not There", "Lost", "Unseen")

	// The source holds back: the get waits, with when; looked at once a minute, not every
	// five seconds; and again every time, without a write, while nothing changes.
	held := w.get("s-held-back")
	w.d.TrackOnce(w.ctx)
	when := w.clock().Add(2 * time.Hour)
	w.src.Set(w.src.FetchOf("s-held-back"), func(f *musicsource.Fetch) {
		f.State, f.When, f.Reason, f.Error = musicsource.FetchLater, &when, "refused", "the source's own words"
	})
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.LaterEvery {
		t.Errorf("with only a held-back get: wait %s, want %s", wait, musicdiscover.LaterEvery)
	}
	st := w.state(held.ID)
	if st.State != "later" || st.RetryAt == nil || !st.RetryAt.Equal(when) || st.Reason != "refused" || !strings.Contains(st.Message, "try again later") {
		t.Fatalf("held back: %+v", st)
	}
	// Nothing changed, also when the source no longer says when: the time it said stands,
	// and nothing is written.
	w.src.Set(w.src.FetchOf("s-held-back"), func(f *musicsource.Fetch) { f.When = nil })
	w.later(time.Minute)
	before := w.st.Statements()
	w.d.TrackOnce(w.ctx)
	if n := w.st.Statements() - before; n > 2 {
		t.Errorf("a look at a get that did not change cost %d statements, want the read of the gets (and the library's counter)", n)
	}
	if st := w.state(held.ID); st.RetryAt == nil || !st.RetryAt.Equal(when) {
		t.Errorf("held back, the time no longer said: %+v", st.RetryAt)
	}
	// It came another way meanwhile: found, and the source is not asked to take anything back.
	w.song("Held Back", "Backstreet Boys")
	w.src.Forget()
	w.d.TrackOnce(w.ctx)
	if st := w.state(held.ID); st.State != "found" || st.TrackID == "" || st.Track == nil {
		t.Fatalf("came another way: %+v", st)
	}
	for _, c := range w.src.Calls("") {
		if c.Method == "DELETE" {
			t.Errorf("the source was told to drop a fetch whose song came another way: %+v", c)
		}
	}

	// The source says it failed: the reason in a word, and Roxy's words for it.
	missing := w.get("s-not-there")
	w.d.TrackOnce(w.ctx)
	w.src.Set(w.src.FetchOf("s-not-there"), func(f *musicsource.Fetch) { f.State, f.Reason = musicsource.FetchFailed, "not_found" })
	w.d.TrackOnce(w.ctx)
	if st := w.state(missing.ID); st.State != "failed" || st.Reason != "not_found" || st.Message != "The source could not find this song." {
		t.Fatalf("failed at the source: %+v", st)
	}
	// Its card offers it again; asked for again, the failed one gives way.
	if card := row(w.rows(), "because").Items; len(card) == 0 || card[0].Get == nil {
		t.Fatalf("the cards: %+v", card)
	}
	again := w.get("s-not-there")
	if again.ID == missing.ID || again.State != "queued" || w.state(missing.ID).ID != "" {
		t.Errorf("asked for again: %+v; the failed one: %+v", again, w.state(missing.ID))
	}
	if err := w.d.GiveUp(w.ctx, w.scope, again.ID); err != nil {
		t.Fatal(err)
	}

	// The source was started anew and knows nothing of the fetch.
	lost := w.get("s-lost")
	w.d.TrackOnce(w.ctx)
	w.src.Lose(w.src.FetchOf("s-lost"))
	w.d.TrackOnce(w.ctx)
	if st := w.state(lost.ID); st.State != "failed" || st.Reason != "lost" {
		t.Fatalf("lost by the source: %+v", st)
	}

	// The source says it arrived, and no scan finds it: looked for a few times, then failed
	// with the reason (the source saves somewhere Roxy does not read).
	unseen := w.get("s-unseen")
	w.d.TrackOnce(w.ctx)
	w.src.Set(w.src.FetchOf("s-unseen"), func(f *musicsource.Fetch) {
		f.State, f.Arrived = musicsource.FetchDone, &musicsource.Arrived{Title: "Unseen", Artists: []string{"Backstreet Boys"}}
	})
	scans := w.scanned()
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.ArrivalEvery || w.state(unseen.ID).State != "queued" {
		t.Errorf("arrived and not found yet: wait %s, state %q", wait, w.state(unseen.ID).State)
	}
	w.d.TrackOnce(w.ctx)
	w.d.TrackOnce(w.ctx)
	if st := w.state(unseen.ID); st.State != "failed" || st.Reason != "unseen" || w.scanned()-scans != 3 {
		t.Fatalf("never seen: %+v after %d scans", st, w.scanned()-scans)
	}
}

// A source that does not answer: the get waits for it, and fails after a while.
func TestAGetWaitsForASourceThatIsAway(t *testing.T) {
	w := suggested(t, "Everybody")
	w.src.Lock()
	w.src.Status["/v1/fetches"], w.src.Refusal = 500, `{"error":"broken"}`
	w.src.Unlock()
	g := w.get("s-everybody")
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.AwayEvery || w.state(g.ID).State != "queued" {
		t.Fatalf("with the source away: wait %s, state %q", wait, w.state(g.ID).State)
	}
	if page := w.rows(); page.Source.Problem != "away" {
		t.Errorf("the page says %q of the source", page.Source.Problem)
	}
	// Back within the while: taken.
	w.src.Lock()
	delete(w.src.Status, "/v1/fetches")
	w.src.Unlock()
	w.later(10 * time.Minute)
	w.d.TrackOnce(w.ctx)
	if w.src.FetchOf("s-everybody") == "" {
		t.Fatal("the get was not handed over once the source was back")
	}
	// The source holds back at the door (it is refused where it gets songs).
	w.src.Lock()
	w.src.Status["/v1/fetches"], w.src.Refusal = 503, `{"error":"held","code":"later","retryAfter":3600}`
	w.src.Unlock()
	if err := w.d.GiveUp(w.ctx, w.scope, g.ID); err != nil {
		t.Fatal(err)
	}
	g2, _, err := w.d.Get(w.ctx, w.scope, "s-other", &musicdiscover.Said{Title: "Other", Artists: []string{"Someone"}})
	if err != nil {
		t.Fatal(err)
	}
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.LaterEvery {
		t.Errorf("held back at the door: wait %s", wait)
	}
	if st := w.state(g2.ID); st.State != "later" || st.RetryAt == nil || !st.RetryAt.Equal(w.clock().Add(time.Hour)) {
		t.Fatalf("held back at the door: %+v", st)
	}
	// Not asked again before then.
	posts := func() (n int) {
		for _, c := range w.src.Calls("/v1/fetches") {
			if c.Method == "POST" {
				n++
			}
		}
		return n
	}
	had := posts()
	w.later(30 * time.Minute)
	w.d.TrackOnce(w.ctx)
	if posts() != had {
		t.Error("a held-back get was asked for again before its time")
	}
	w.src.Lock()
	w.src.Status["/v1/fetches"], w.src.Refusal = 500, `{}`
	w.src.Unlock()
	w.later(31 * time.Minute)
	w.d.TrackOnce(w.ctx)
	if posts() != had+1 {
		t.Errorf("at its time it was asked for %d times, want once", posts()-had)
	}
	// Still away half an hour after it was asked for: failed.
	w.later(time.Minute)
	w.d.TrackOnce(w.ctx)
	if st := w.state(g2.ID); st.State != "failed" || st.Reason != "source_away" {
		t.Fatalf("after half an hour without the source: %+v", st)
	}

	// A get the source took, and then the source is gone for good: it waits for hours
	// (a source being updated comes back), then fails, and nothing more is asked.
	w.src.Lock()
	delete(w.src.Status, "/v1/fetches")
	w.src.Unlock()
	g3, _, err := w.d.Get(w.ctx, w.scope, "s-third", &musicdiscover.Said{Title: "Third", Artists: []string{"Someone"}})
	if err != nil {
		t.Fatal(err)
	}
	w.d.TrackOnce(w.ctx)
	if w.src.FetchOf("s-third") == "" {
		t.Fatal("the third get was not handed over")
	}
	w.src.Lock()
	w.src.Status["/v1/fetches"], w.src.Refusal = 500, `{}`
	w.src.Unlock()
	w.later(5 * time.Hour)
	if wait := w.d.TrackOnce(w.ctx); wait != musicdiscover.AwayEvery || w.state(g3.ID).State != "queued" {
		t.Fatalf("five hours without a word of a fetch: wait %s, state %q", wait, w.state(g3.ID).State)
	}
	w.later(2 * time.Hour)
	if wait := w.d.TrackOnce(w.ctx); wait != 0 {
		t.Errorf("after the get failed the tracker waits %s, want 0 (nothing under way)", wait)
	}
	if st := w.state(g3.ID); st.State != "failed" || st.Reason != "source_away" {
		t.Fatalf("seven hours without a word of a fetch: %+v", st)
	}
	w.src.Forget()
	if wait := w.d.TrackOnce(w.ctx); wait != 0 || len(w.src.Calls("")) != 0 {
		t.Errorf("with every get ended: wait %s, %d calls to the source", wait, len(w.src.Calls("")))
	}
}

// Giving a get up: the source is told while it is under way, unless another profile waits
// for the same fetch; and never for a song that arrived.
func TestGivingAGetUp(t *testing.T) {
	w := suggested(t, "Everybody", "Shared", "Arrived")
	deletes := func() (n int) {
		for _, c := range w.src.Calls("/v1/fetches/") {
			if c.Method == "DELETE" {
				n++
			}
		}
		return n
	}
	g := w.get("s-everybody")
	w.d.TrackOnce(w.ctx)
	fetch := w.src.FetchOf("s-everybody")
	if err := w.d.GiveUp(w.ctx, w.scope, g.ID); err != nil {
		t.Fatal(err)
	}
	if deletes() != 1 || w.state(g.ID).ID != "" {
		t.Fatalf("given up: %d fetches dropped at the source, on the list: %+v", deletes(), w.state(g.ID))
	}
	if states, _ := musicsource.New(w.src.Config()).Fetches(w.ctx, []string{fetch}); len(states) != 0 {
		t.Errorf("the source still has the fetch: %+v", states)
	}
	// It still counts for the day.
	if _, limits, _ := w.d.Gets(w.ctx, w.scope); limits.Today != 1 || limits.UnderWay != 0 {
		t.Errorf("limits after giving up = %+v", limits)
	}
	// Twice, or somebody else's: no such get.
	if err := w.d.GiveUp(w.ctx, w.scope, g.ID); !errors.Is(err, musicdiscover.ErrNoSuchGet) {
		t.Errorf("given up twice: %v", err)
	}
	// Another profile gets the same song: one of them gives up, the other still waits.
	other, err := w.st.CreateProfile(w.ctx, "u1", "Coffee", "", "")
	if err != nil {
		t.Fatal(err)
	}
	mine := w.get("s-shared")
	theirs, _, err := w.d.Get(w.ctx, other.ID, "s-shared", nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := w.d.GiveUp(w.ctx, w.scope, theirs.ID); !errors.Is(err, musicdiscover.ErrNoSuchGet) {
		t.Errorf("giving up another profile's get: %v", err)
	}
	// (The stand-in gives each ask a fetch of its own; a source may give one for both.)
	w.d.TrackOnce(w.ctx)
	w.exec(`UPDATE music_gets SET fetch_id = (SELECT fetch_id FROM music_gets WHERE id = ?) WHERE id = ?`, mine.ID, theirs.ID)
	had := deletes()
	if err := w.d.GiveUp(w.ctx, w.scope, mine.ID); err != nil {
		t.Fatal(err)
	}
	if deletes() != had {
		t.Error("a fetch another profile waits for was dropped at the source")
	}
	// One that arrived: off the list, and the source is told nothing.
	done := w.get("s-arrived")
	w.d.TrackOnce(w.ctx)
	w.arriving("Arrived", "Backstreet Boys")
	w.src.Set(w.src.FetchOf("s-arrived"), func(f *musicsource.Fetch) { f.State = musicsource.FetchDone })
	w.d.TrackOnce(w.ctx)
	if st := w.state(done.ID); st.State != "done" {
		t.Fatalf("arrived (found by the get's own title): %+v", st)
	}
	had = deletes()
	if err := w.d.GiveUp(w.ctx, w.scope, done.ID); err != nil {
		t.Fatal(err)
	}
	if deletes() != had {
		t.Error("the source was told to drop a song that arrived")
	}
}

// Another source: what the one before said is forgotten, what it was fetching ends, and
// Discover is on only once the new one answered.
func TestAnotherSource(t *testing.T) {
	w := suggested(t, "Everybody")
	w.heard("vid-a", "A History Song", "Artist", 4, time.Hour, "")
	known := sourcetest.Song("A History Song", "Artist", 100)
	w.src.Resolved["A History Song"] = &known
	w.later(13 * time.Hour)
	if r := row(w.rows(), "history"); r == nil {
		t.Fatal("no row from the history")
	}
	g := w.get("s-everybody")
	w.d.TrackOnce(w.ctx)
	if w.d.On() {
		t.Fatal("Discover is on before the source said what it is")
	}
	w.d.Start(w.ctxFor(t))
	w.d.Wait()
	if !w.d.On() || !w.d.Configured() {
		t.Fatal("Discover is not on though the source answered")
	}

	other := sourcetest.New(t)
	other.Name = "Another"
	// How often it was asked about the history's song (it is also asked where the
	// profile's artists are, by other songs).
	askedOfHistory := func() (n int) {
		for _, c := range other.Calls("/v1/resolve") {
			if strings.Contains(c.Body, "A History Song") {
				n++
			}
		}
		return n
	}
	if err := w.d.Save(w.ctx, other.Config()); err != nil {
		t.Fatal(err)
	}
	if st := w.state(g.ID); st.State != "failed" || st.Reason != "source_changed" {
		t.Errorf("a get under way at the old source: %+v", st)
	}
	w.d.Wait()
	if !w.d.On() {
		t.Error("Discover is not on once the new source answered")
	}
	// The new one is asked about the history's song anew (the old one's ref is not its).
	if r := row(w.rows(), "history"); r != nil {
		t.Errorf("the old source's word on the history is still shown: %+v", r)
	}
	if n := askedOfHistory(); n != 1 {
		t.Errorf("the new source was asked about the history %d times", n)
	}
	if page := w.rows(); page.Source.Name != "Another" {
		t.Errorf("the page names the source %q", page.Source.Name)
	}
	// The same address saved again (a new key): nothing is forgotten in the database.
	other.Resolved["A History Song"] = &known
	w.later(31 * 24 * time.Hour) // (what a source did not know is asked again after a month)
	if r := row(w.rows(), "history"); r == nil {
		t.Fatal("the new source's word on the history is not shown")
	}
	asked := askedOfHistory()
	if err := w.d.Save(w.ctx, other.Config()); err != nil {
		t.Fatal(err)
	}
	w.d.Wait()
	if r := row(w.rows(), "history"); r == nil || askedOfHistory() != asked {
		t.Errorf("the same address saved again: asked %d times more", askedOfHistory()-asked)
	}
	// Taken away: off, and a server started with what was saved has none either.
	if err := w.d.Save(w.ctx, musicsource.Config{}); err != nil {
		t.Fatal(err)
	}
	if w.d.On() || w.d.Configured() {
		t.Error("Discover is on with no source")
	}
	if again := w.service(w.src.Config()); again.Configured() {
		t.Error("the environment's source is used though the saved setting says none")
	}
	// An address that does not answer: set, and not on.
	if err := w.d.Save(w.ctx, musicsource.Config{URL: "http://127.0.0.1:1", APIKey: "k"}); err != nil {
		t.Fatal(err)
	}
	time.Sleep(50 * time.Millisecond)
	if !w.d.Configured() || w.d.On() {
		t.Error("an address that does not answer: Discover must be set and not on")
	}
	if err := w.d.Save(w.ctx, musicsource.Config{}); err != nil { // (ends the asking)
		t.Fatal(err)
	}
}
