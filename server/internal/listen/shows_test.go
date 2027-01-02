package listen

import (
	"context"
	"errors"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

var bg = context.Background()

// A show is followed, its feed read again and again: what is news and what is not.
func TestAShowIsKeptUpWith(t *testing.T) {
	w := newWorld(t)
	old := []ep{{"g3", "three", "Wed, 30 Dec 2026 08:00:00 +0000", ""}, {"g2", "two", "Wed, 23 Dec 2026 08:00:00 +0000", ""}, {"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""}}
	w.feed("/feed", "", old...)
	show := w.add("/feed")
	if again := w.add("/feed"); again != show || w.count("/feed") != 1 {
		t.Errorf("added twice: %s and %s, read %d times", show, again, w.count("/feed"))
	}
	if got := titles(w.episodes(show)); got != "three two one" {
		t.Errorf("its episodes: %q", got)
	}
	if got := w.news(); got != "" {
		t.Errorf("new, of a show nobody follows: %q", got)
	}
	if err := w.st.FollowListenShow(bg, me, show, w.clock); err != nil {
		t.Fatal(err)
	}
	if got := w.news(); got != "three" {
		t.Errorf("new, on the day it is followed: %q, want the newest alone", got)
	}

	// One new one; one put in late from a year ago; one that says something else now.
	w.tick(time.Hour)
	day := w.clock.UTC().Format(time.RFC1123Z)
	changed := old[1]
	changed.title = "two-b"
	w.feed("/feed", "", ep{"g4", "four", day, ""}, old[0], changed, old[2], ep{"g0", "archive", "Wed, 01 Jan 2025 08:00:00 +0000", ""})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	if got := titles(w.episodes(show)); got != "four three two-b one archive" {
		t.Errorf("its episodes now: %q", got)
	}
	if got := w.news(); got != "four three" {
		t.Errorf("new: %q; one put in from the archive is none", got)
	}

	// A feed that holds the newest alone takes nothing away.
	w.tick(time.Hour)
	w.feed("/feed", "", ep{"g4", "four", day, ""})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	if got := len(w.episodes(show)); got != 5 {
		t.Errorf("%d episodes after the feed dropped four", got)
	}

	// What was begun is not new any more; what was not is as it was.
	four := w.episodes(show)[0]
	if _, err := w.Hear(bg, me, four.ID, Heard{PositionMs: 5000}); err != nil {
		t.Fatal(err)
	}
	if got := w.news(); got != "three" {
		t.Errorf("new, after hearing some of one: %q", got)
	}
	begun := must[[]model.ListenItem](t)(w.st.ListenBegun(bg, me, 10))
	if titles(begun) != "four" || begun[0].Place.PositionMs != 5000 {
		t.Errorf("to go on with: %+v", begun)
	}
}

// Hosts give an episode another guid, or another address, or both when a show moves house.
func TestAnEpisodeUnderAnotherNameIsTheSameOne(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed", "", ep{"g2", "two", "Wed, 23 Dec 2026 08:00:00 +0000", w.at("/a/2.mp3")}, ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", w.at("/a/1.mp3")})
	show := w.add("/feed")
	before := w.episodes(show)
	if err := w.st.FollowListenShow(bg, me, show, w.clock); err != nil {
		t.Fatal(err)
	}
	w.tick(time.Hour)
	w.feed("/feed", "", ep{"new-2", "two", "Wed, 23 Dec 2026 09:30:00 +0000", w.at("/b/2.mp3")}, ep{"new-1", "one, again", "Wed, 16 Dec 2026 08:00:00 +0000", w.at("/a/1.mp3")})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	after := w.episodes(show)
	if len(after) != 2 || after[0].ID != before[0].ID || after[1].ID != before[1].ID {
		t.Fatalf("they are %+v, were %+v", after, before)
	}
	if got := w.file(after[0].ID).URL; got != w.at("/b/2.mp3") {
		t.Errorf("heard from its old address: %s", got)
	}
	// The guid an episode had is another one's now: both are there.
	w.tick(time.Hour)
	w.feed("/feed", "", ep{"g2", "three", w.clock.UTC().Format(time.RFC1123Z), w.at("/b/3.mp3")}, ep{"new-2", "two", "Wed, 23 Dec 2026 09:30:00 +0000", w.at("/b/2.mp3")})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	if got := titles(w.episodes(show)); got != "three two one, again" {
		t.Errorf("its episodes: %q", got)
	}
}

func TestAFeedThatHasNotChangedIsNotReadAgain(t *testing.T) {
	w := newWorld(t)
	whole := 0 // times all of it was sent
	w.feed("/body", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	w.page("/feed", func(rw http.ResponseWriter, r *http.Request) {
		rw.Header().Set("ETag", `"v1"`)
		rw.Header().Set("Last-Modified", "Wed, 16 Dec 2026 08:00:00 GMT")
		if r.Header.Get("If-None-Match") == `"v1"` && r.Header.Get("If-Modified-Since") != "" {
			rw.WriteHeader(http.StatusNotModified)
			return
		}
		whole++
		w.pages["/body"](rw, r)
	})
	show := w.add("/feed")
	for range 2 {
		w.tick(time.Hour)
		if err := w.Refresh(bg, show); err != nil {
			t.Fatal(err)
		}
	}
	f, err := w.st.ListenFeedOf(bg, show)
	if err != nil || f.ETag != `"v1"` || f.Failures != 0 || !f.AskedAt.Equal(w.clock) {
		t.Errorf("noted of it: %+v %v", f, err)
	}
	if whole != 1 {
		t.Errorf("all of it was sent %d times", whole)
	}
	if len(w.episodes(show)) != 1 {
		t.Error("its episode went")
	}
	// Asked again within the minute it is not.
	n := w.count("/feed")
	if err := w.Refresh(bg, show); err != nil || w.count("/feed") != n {
		t.Errorf("asked %d times within a minute: %v", w.count("/feed")-n, err)
	}
}

func TestAFeedInTroubleKeepsItsShow(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	show := w.add("/feed")
	due := func() int {
		n := must[[]struct{}](t)(func() (out []struct{}, err error) {
			all, err := w.st.ListenFeedsDue(bg, w.clock)
			for range all {
				out = append(out, struct{}{})
			}
			return out, err
		}())
		return len(n)
	}
	if err := w.st.FollowListenShow(bg, me, show, w.clock); err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		trouble string
		page    http.HandlerFunc
	}{
		{"gone", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(410) }},
		{"missing", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(404) }},
		{"locked", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(403) }},
		{"away", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(503) }},
		{"no_feed", func(rw http.ResponseWriter, _ *http.Request) {
			_, _ = rw.Write([]byte("<html><body>Parked</body></html>"))
		}},
		{"away", func(rw http.ResponseWriter, _ *http.Request) {
			_, _ = rw.Write([]byte(openFeed + "<title>x</title><item>"))
		}},
	} {
		w.tick(48 * time.Hour)
		w.page("/feed", c.page)
		if due() != 1 {
			t.Fatalf("%s: the feed is never asked again", c.trouble)
		}
		if err := w.Refresh(bg, show); err == nil {
			t.Errorf("%s: no error", c.trouble)
		}
		m, err := w.st.GetListenShow(bg, me, show)
		if err != nil || m.Trouble != c.trouble || m.Title != "The Show" || m.Episodes != 1 {
			t.Errorf("%s: the show is %+v %v", c.trouble, m, err)
		}
		if due() != 0 {
			t.Errorf("%s: asked again at once", c.trouble)
		}
	}
	w.tick(48 * time.Hour)
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	if m, _ := w.st.GetListenShow(bg, me, show); m.Trouble != "" {
		t.Errorf("still in trouble: %q", m.Trouble)
	}
	// A host that says when to come back is not asked before that.
	w.tick(48 * time.Hour)
	w.page("/feed", func(rw http.ResponseWriter, _ *http.Request) {
		rw.Header().Set("Retry-After", "64800")
		rw.WriteHeader(429)
	})
	_ = w.Refresh(bg, show)
	if w.tick(12 * time.Hour); due() != 0 {
		t.Error("asked again after 12 hours, not 18")
	}
	if w.tick(12 * time.Hour); due() != 1 {
		t.Error("not asked again a day later")
	}
}

// A show that puts its archive back, or begins with one: none of that is news.
func TestWhatIsNews(t *testing.T) {
	w := newWorld(t)
	day := func(n int) string { return w.clock.Add(time.Duration(n) * 24 * time.Hour).UTC().Format(time.RFC1123Z) }
	one, two := ep{"g1", "one", day(-20), ""}, ep{"g2", "two", day(-13), ""}
	w.feed("/feed", "", two, one)
	show := w.add("/feed")
	if err := w.st.FollowListenShow(bg, me, show, w.clock); err != nil {
		t.Fatal(err)
	}
	w.tick(time.Hour)
	w.feed("/feed", "", ep{"g3", "three", day(0), ""}, two, one, ep{"g0", "long ago", day(-25), ""})
	if err := w.Refresh(bg, show); err != nil {
		t.Fatal(err)
	}
	if got := titles(must[[]model.ListenItem](t)(w.st.ListenNew(bg, me, w.clock.Add(-30*24*time.Hour), 10))); got != "three two" { // (two: the one it began with)
		t.Errorf("news: %q", got)
	}
}

func TestAnAddressAsOtherAppsWriteIt(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	show := w.add("/feed")
	for _, at := range []string{" " + w.at("/feed") + "\n", "feed:" + w.at("/feed")} {
		if again := must[string](t)(w.Add(bg, at)); again != show {
			t.Errorf("%q is another show", at)
		}
	}
	if w.count("/feed") != 1 {
		t.Errorf("read %d times", w.count("/feed"))
	}
}

// A feed says it has moved. It is followed there when that is the same show, and not when it
// is a feed copied from another one's, or nothing at all.
func TestAFeedThatMoved(t *testing.T) {
	w := newWorld(t)
	one := ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""}
	moved := func(to string) string { return "<itunes:new-feed-url>" + w.at(to) + "</itunes:new-feed-url>" }
	w.feed("/new", "", one)
	w.feed("/old", moved("/new"), one)
	show := w.add("/old")
	if f, _ := w.st.ListenFeedOf(bg, show); f.URL != w.at("/new") {
		t.Errorf("read from %s", f.URL)
	}
	for _, at := range []string{"/old", "/new"} {
		if again := w.add(at); again != show {
			t.Errorf("%s is another show now", at)
		}
	}
	w.feed("/other", "", ep{"x1", "elsewhere", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	w.feed("/copied", moved("/other"), one)
	if f, _ := w.st.ListenFeedOf(bg, w.add("/copied")); f.URL != w.at("/copied") {
		t.Errorf("a copied feed is read from %s", f.URL)
	}
	w.feed("/lost", moved("/nowhere"), one)
	if f, _ := w.st.ListenFeedOf(bg, w.add("/lost")); f.URL != w.at("/lost") {
		t.Errorf("a feed that moved nowhere is read from %s", f.URL)
	}
}

func TestAShowsOwnPageLeadsToItsFeed(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed.xml", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	w.text("/show", "text/html", `<!doctype html><html><head><link rel="stylesheet" href="/x.css"><link rel='alternate' type='application/rss+xml' title="Feed" href='/feed.xml'></head><body>Hi</body></html>`)
	show := w.add("/show")
	if got := titles(w.episodes(show)); got != "one" {
		t.Errorf("its episodes: %q", got)
	}
	w.text("/blog", "text/html", `<!doctype html><html><body>No feed</body></html>`)
	var tr *Trouble
	if _, err := w.Add(bg, w.at("/blog")); !errors.As(err, &tr) || tr.Kind != "no_feed" {
		t.Errorf("a page with no feed: %v", err)
	}
	if _, err := w.Add(bg, "the daily"); !errors.Is(err, ErrNoAddress) {
		t.Errorf("words: %v", err)
	}
}

// The address of a feed can be a key. It is in no error and in no line of the log, and no
// other host is told of it.
func TestTheAddressOfAFeedIsNotTold(t *testing.T) {
	w := newWorld(t)
	const key = "s3cr3t-key"
	w.page("/private/"+key, func(rw http.ResponseWriter, r *http.Request) {
		http.Redirect(rw, r, "/moved?auth="+key, http.StatusFound)
	})
	w.feed("/moved", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", w.at("/sound/" + key)})
	show := w.add("/private/" + key)
	if got := w.header("/moved").Get("Referer"); got != "" {
		t.Errorf("the next host is told %q", got)
	}
	if got := w.header("/moved").Get("User-Agent"); got != agent {
		t.Errorf("it called itself %q", got)
	}
	w.page("/moved", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(500) })
	w.tick(time.Hour)
	errs := []error{w.Refresh(bg, show)}
	_, err := w.Open(bg, w.file(w.episodes(show)[0].ID))
	errs = append(errs, err)
	_, err = w.Add(bg, "http://127.0.0.1:1/"+key)
	errs = append(errs, err)
	w.page("/loop", func(rw http.ResponseWriter, r *http.Request) { http.Redirect(rw, r, "/loop?k="+key, http.StatusFound) })
	_, err = w.Add(bg, w.at("/loop"))
	errs = append(errs, err)
	for i, err := range errs {
		if err == nil {
			t.Errorf("no error at %d", i)
		} else if strings.Contains(err.Error(), key) {
			t.Errorf("an error tells it: %v", err)
		}
	}
	if strings.Contains(w.said.String(), key) {
		t.Errorf("the log tells it:\n%s", w.said)
	}
	if n := w.count("/loop"); n > hopsMost+1 {
		t.Errorf("sent on %d times", n)
	}
}

// Nothing in the house is reached, by its address or through one that leads there.
func TestTheHouseIsNotReached(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	w.Allow = publicOnly
	_, err := w.Add(bg, w.at("/feed"))
	var tr *Trouble
	if !errors.As(err, &tr) || tr.Kind != "away" || w.count("/feed") != 0 {
		t.Errorf("a feed in the house: %v, asked %d times", err, w.count("/feed"))
	}
	for _, s := range []string{"10.0.0.1", "127.0.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "::1", "fd00::1", "fe80::1", "0.0.0.0", "::ffff:10.0.0.1"} {
		if publicOnly(parseIP(s)) {
			t.Errorf("%s is taken for the internet", s)
		}
	}
	if !publicOnly(parseIP("93.184.216.34")) || !publicOnly(parseIP("2606:2800:220:1::1")) {
		t.Error("the internet is not")
	}
}

func TestHowOftenAFeedIsAsked(t *testing.T) {
	days := func(every time.Duration, n int) (out []time.Time) {
		for i := range n {
			out = append(out, time.Date(2026, 12, 1, 0, 0, 0, 0, time.UTC).Add(-time.Duration(i)*every))
		}
		return out
	}
	for _, c := range []struct {
		name string
		days []time.Time
		want time.Duration
	}{
		{"daily", days(24*time.Hour, 20), 4 * time.Hour},
		{"weekly", days(7*24*time.Hour, 20), 24 * time.Hour},
		{"hourly", days(time.Hour, 20), time.Hour},
		{"two", days(time.Hour, 2), 6 * time.Hour},
		{"none", nil, 6 * time.Hour},
		{"no dates", make([]time.Time, 30), 6 * time.Hour},
	} {
		for range 50 {
			if got := every(c.days); got < c.want*84/100 || got > c.want*116/100 {
				t.Fatalf("%s: %v, want about %v", c.name, got, c.want)
			}
		}
	}
}

// What nobody follows, has begun or has lined up goes after a while; the rest stays.
func TestTidying(t *testing.T) {
	w := newWorld(t)
	var shows []string
	for _, at := range []string{"/followed", "/begun", "/next", "/looked-at"} {
		w.feed(at, `<itunes:image href="`+w.at(at+".jpg")+`"/>`, ep{"g", at[1:], "Wed, 16 Dec 2026 08:00:00 +0000", ""})
		shows = append(shows, w.add(at))
	}
	if err := w.st.FollowListenShow(bg, me, shows[0], w.clock); err != nil {
		t.Fatal(err)
	}
	if _, err := w.Hear(bg, me, w.episodes(shows[1])[0].ID, Heard{PositionMs: 1}); err != nil {
		t.Fatal(err)
	}
	queued := []string{w.episodes(shows[2])[0].ID}
	must[[]string](t)(w.st.ChangeListenQueue(bg, me, func([]string) []string { return queued }))
	there := func() (n int) {
		for _, id := range shows {
			if m, _ := w.st.GetListenShow(bg, me, id); m != nil {
				n++
			}
		}
		return n
	}
	w.tidy(bg)
	if there() != 4 {
		t.Errorf("%d shows left on the day they came", there())
	}
	w.tick(8 * 24 * time.Hour)
	w.tidy(bg)
	if m, _ := w.st.GetListenShow(bg, me, shows[3]); m != nil || there() != 3 {
		t.Errorf("%d shows left, the one only looked at among them: %v", there(), m != nil)
	}
	if u, _ := w.st.ListenPicture(bg, PictureKey(w.at("/looked-at.jpg"))); u != "" {
		t.Error("its picture is still named")
	}
	if u, _ := w.st.ListenPicture(bg, PictureKey(w.at("/begun.jpg"))); u == "" {
		t.Error("another show's picture is not named any more")
	}
}

func parseIP(s string) net.IP { return net.ParseIP(s) }
