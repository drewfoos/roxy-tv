package listen

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// one is a show with one episode whose sound is at /sound.
func (w *world) one() *model.ListenFile {
	w.t.Helper()
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", w.at("/sound")})
	return w.file(w.episodes(w.add("/feed"))[0].ID)
}

// slowly sends a file's first part, and the rest when it is let go.
func slowly(all []byte, first int, go1 <-chan struct{}, tag string) http.HandlerFunc {
	return func(rw http.ResponseWriter, r *http.Request) {
		rw.Header().Set("Content-Length", fmt.Sprint(len(all)))
		rw.Header().Set("Content-Type", "audio/mpeg")
		if tag != "" {
			rw.Header().Set("ETag", tag)
		}
		_, _ = rw.Write(all[:first])
		rw.(http.Flusher).Flush()
		select {
		case <-go1:
			_, _ = rw.Write(all[first:])
		case <-r.Context().Done():
		}
	}
}

func waitFor(t *testing.T, what string, is func() bool) {
	t.Helper()
	for end := time.Now().Add(5 * time.Second); time.Now().Before(end); time.Sleep(2 * time.Millisecond) {
		if is() {
			return
		}
	}
	t.Fatalf("waited in vain for %s", what)
}

// Two devices play an episode nobody has had: the host is asked once, both hear it while it
// comes in, and the next one hears the same copy.
func TestAnEpisodeIsFetchedOnce(t *testing.T) {
	w := newWorld(t)
	f := w.one()
	all, rest := sound(600, 300_000), make(chan struct{})
	w.page("/sound", slowly(all, 100_000, rest, ""))
	ctx, leave := context.WithTimeout(bg, 10*time.Second)
	defer leave()
	a, b := must[*Cut](t)(w.Open(ctx, f)), must[*Cut](t)(w.Open(ctx, f))
	if a.Size != int64(len(all)) || a.Kind != "audio/mpeg" || a.Whole() || a.Tag == "" || a.Tag != b.Tag {
		t.Errorf("while it comes in: %+v and %+v", a, b)
	}
	first := make([]byte, 90_000)
	if _, err := io.ReadFull(a, first); err != nil || !bytes.Equal(first, all[:90_000]) {
		t.Fatalf("the first of it: %v", err)
	}
	// One of them goes near the end, and waits for it.
	if _, err := b.Seek(-50, io.SeekEnd); err != nil {
		t.Fatal(err)
	}
	var end []byte
	var wg sync.WaitGroup
	wg.Go(func() { end, _ = io.ReadAll(b) })
	time.Sleep(20 * time.Millisecond)
	close(rest)
	tail, err := io.ReadAll(a)
	if err != nil || !bytes.Equal(tail, all[90_000:]) {
		t.Errorf("the rest: %d bytes, %v", len(tail), err)
	}
	if wg.Wait(); !bytes.Equal(end, all[len(all)-50:]) {
		t.Errorf("the end: %q", end)
	}
	w.landed()
	c := must[*Cut](t)(w.Open(ctx, f))
	if got, err := io.ReadAll(c); err != nil || !bytes.Equal(got, all) || !c.Whole() || c.Tag != a.Tag {
		t.Errorf("the copy: %d bytes, %v, %+v", len(got), err, c)
	}
	if n := w.count("/sound"); n != 1 {
		t.Errorf("the host was asked %d times", n)
	}
	for _, c := range []*Cut{a, b, c} {
		_ = c.Close()
	}
	page := must[*Page](t)(w.PageOf(bg, me, f.ID))
	if page.LengthMs != 600_000 || !page.Measured || len(page.Files) != 1 || page.Files[0].LengthMs != 600_000 || page.Files[0].Size != a.Size {
		t.Errorf("its page: %+v", page)
	}
	if len(page.Chapters) != 2 || page.Chapters[1].Title != "Out" || page.Chapters[1].StartMs != 300_500 {
		t.Errorf("the chapters inside it: %+v", page.Chapters)
	}
	// The cache was cleared by hand: fetched again.
	if err := os.Remove(w.cuts.path(f.ID)); err != nil {
		t.Fatal(err)
	}
	d := must[*Cut](t)(w.Open(ctx, f))
	_, _ = io.ReadAll(d)
	_ = d.Close()
	if n := w.count("/sound"); n != 2 {
		t.Errorf("asked %d times after the cache was cleared", n)
	}
	w.landed()
	// And so is one that lost its end.
	if err := os.Truncate(w.cuts.path(f.ID), 1000); err != nil {
		t.Fatal(err)
	}
	e := must[*Cut](t)(w.Open(ctx, f))
	_, _ = io.ReadAll(e)
	_ = e.Close()
	if n := w.count("/sound"); n != 3 {
		t.Errorf("asked %d times after a copy lost its end", n)
	}
}

// Whoever asked first leaves: it is fetched to its end for the next one.
func TestAFetchingGoesOnWithoutItsListener(t *testing.T) {
	w := newWorld(t)
	f := w.one()
	all, rest := sound(60, 300_000), make(chan struct{})
	w.page("/sound", slowly(all, 10_000, rest, ""))
	ctx, leave := context.WithCancel(bg)
	a := must[*Cut](t)(w.Open(ctx, f))
	leave()
	_, _ = a.Seek(200_000, io.SeekStart)
	if _, err := a.Read(make([]byte, 10)); !errors.Is(err, context.Canceled) {
		t.Errorf("one that left reads on: %v", err)
	}
	_ = a.Close()
	close(rest)
	w.landed()
}

// The line breaks: the rest of the same file is asked for, and only that is taken for it.
func TestABrokenOffFetchingGoesOnWhereItWas(t *testing.T) {
	all := sound(60, 300_000)
	other := append([]byte("ID3"), bytes.Repeat([]byte("o"), 299_997)...)
	for name, c := range map[string]struct {
		second func(rw http.ResponseWriter, r *http.Request)
		want   bool
	}{
		"the rest": {func(rw http.ResponseWriter, r *http.Request) {
			rw.Header().Set("ETag", `"a"`)
			http.ServeContent(rw, r, "", time.Time{}, bytes.NewReader(all))
		}, true},
		"another file whole": {func(rw http.ResponseWriter, r *http.Request) { _, _ = rw.Write(other) }, false},
		"the rest of one of another length": {func(rw http.ResponseWriter, r *http.Request) {
			http.ServeContent(rw, r, "", time.Time{}, bytes.NewReader(append(bytes.Clone(other), "more"...)))
		}, false},
	} {
		t.Run(name, func(t *testing.T) {
			w := newWorld(t)
			f := w.one()
			var n int
			w.page("/sound", func(rw http.ResponseWriter, r *http.Request) { http.Redirect(rw, r, "/cdn", http.StatusFound) })
			w.page("/cdn", func(rw http.ResponseWriter, r *http.Request) {
				if n++; n > 1 {
					if r.Header.Get("Range") != "bytes=100000-" || r.Header.Get("If-Range") != `"a"` {
						t.Errorf("asked for %q if %q", r.Header.Get("Range"), r.Header.Get("If-Range"))
					}
					if strings.HasPrefix(name, "the rest of one") {
						r.Header.Del("If-Range")
					}
					c.second(rw, r)
					return
				}
				rw.Header().Set("ETag", `"a"`)
				rw.Header().Set("Content-Length", fmt.Sprint(len(all)))
				_, _ = rw.Write(all[:100_000])
				rw.(http.Flusher).Flush()
				time.Sleep(10 * time.Millisecond)
				panic(http.ErrAbortHandler)
			})
			cut := must[*Cut](t)(w.Open(bg, f))
			defer cut.Close()
			got, err := io.ReadAll(cut)
			if c.want && (err != nil || !bytes.Equal(got, all)) {
				t.Errorf("%d bytes, %v", len(got), err)
			}
			if !c.want && (err == nil || !bytes.Equal(got, all[:100_000])) {
				t.Errorf("%d bytes of two files sewn together, %v", len(got), err)
			}
			if w.count("/sound") != 1 {
				t.Errorf("asked the whole way again, where another copy may be given: %d times", w.count("/sound"))
			}
		})
	}
}

func TestWhatIsNoSoundIsNotKept(t *testing.T) {
	program := append([]byte("\x7fELF\x02\x01\x01"), make([]byte, 2000)...)
	for name, c := range map[string]struct {
		page http.HandlerFunc
		want error
	}{
		"a page": {func(rw http.ResponseWriter, _ *http.Request) {
			_, _ = io.WriteString(rw, "<!doctype html><title>Sorry</title>")
		}, ErrNotSound},
		"a program": {func(rw http.ResponseWriter, _ *http.Request) {
			rw.Header().Set("Content-Type", "audio/mpeg")
			_, _ = rw.Write(program)
		}, ErrNotSound},
		"junk that is called a sound": {func(rw http.ResponseWriter, _ *http.Request) {
			rw.Header().Set("Content-Type", "audio/mpeg")
			_, _ = rw.Write(bytes.Repeat([]byte{1, 2, 3, 0}, 5000))
		}, ErrNotSound},
		"nothing": {func(rw http.ResponseWriter, _ *http.Request) {}, nil},
		"gone":    {func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(404) }, nil},
	} {
		t.Run(name, func(t *testing.T) {
			w := newWorld(t)
			f := w.one()
			w.page("/sound", c.page)
			cut, err := w.Open(bg, f)
			if err == nil { // (its end is what could not be probed)
				_, err = io.ReadAll(cut)
				_ = cut.Close()
			}
			if name == "junk that is called a sound" {
				w.landed()
			} else if err == nil {
				t.Error("it was played")
			}
			if c.want != nil && err != nil && !errors.Is(err, c.want) {
				t.Errorf("the error is %v", err)
			}
			if row, _ := w.st.GetListenCut(bg, f.ID); row != nil {
				t.Error("it was kept")
			}
			if _, err := os.Stat(w.cuts.path(f.ID) + ".partial"); err == nil {
				t.Error("its part was left behind")
			}
			// A player asks again at once: the host is left alone for a moment.
			n := w.count("/sound")
			if _, err := w.Open(bg, f); err == nil || w.count("/sound") != n {
				t.Errorf("asked again at once: %v, %d times", err, w.count("/sound")-n)
			}
			w.tick(time.Minute)
			all := sound(60, 5000)
			w.page("/sound", func(rw http.ResponseWriter, _ *http.Request) { _, _ = rw.Write(all) })
			again := must[*Cut](t)(w.Open(bg, f))
			if got, err := io.ReadAll(again); err != nil || !bytes.Equal(got, all) {
				t.Errorf("when it is there: %d bytes, %v", len(got), err)
			}
			_ = again.Close()
		})
	}
}

// slowLog is a log that takes its time to write a line down.
type slowLog struct{ slog.Handler }

func (s slowLog) Handle(ctx context.Context, r slog.Record) error {
	time.Sleep(60 * time.Millisecond)
	return s.Handler.Handle(ctx, r)
}

// Whoever is told that a fetching failed may ask again in that very moment, and that is a
// new one: it is not given the end of the one before, which may not be done being put away.
func TestOneThatFailedIsOffTheListWhenItIsTold(t *testing.T) {
	w := newWorld(t)
	f := w.one()
	w.page("/sound", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(404) })
	quick := slog.Default()
	slog.SetDefault(slog.New(slowLog{quick.Handler()}))
	defer slog.SetDefault(quick)
	if _, err := w.Open(bg, f); err == nil {
		t.Fatal("it was played")
	}
	w.cuts.mu.Lock()
	flying, failed := len(w.cuts.flights), len(w.cuts.failed)
	w.cuts.mu.Unlock()
	if flying != 0 || failed != 1 {
		t.Errorf("told of its end with %d under way and %d known to have failed", flying, failed)
	}
}

// A host that says nothing more is given up, and everybody who waits is told.
func TestAHostThatStops(t *testing.T) {
	before := stallAfter
	stallAfter = 30 * time.Millisecond
	t.Cleanup(func() { stallAfter = before })
	w := newWorld(t)
	f := w.one()
	w.page("/sound", slowly(sound(60, 300_000), 10_000, nil, ""))
	w.page("/late", nil)
	cut := must[*Cut](t)(w.Open(bg, f))
	defer cut.Close()
	done := make(chan error, 1)
	go func() { _, err := io.ReadAll(cut); done <- err }()
	select {
	case err := <-done:
		if err == nil {
			t.Error("the end of it was made up")
		}
	case <-time.After(20 * time.Second):
		t.Fatal("still waiting")
	}
}

// A host that does not say how long a file is: it is played when all of it is here.
func TestALengthThatIsNotSaid(t *testing.T) {
	w := newWorld(t)
	f := w.one()
	all := sound(60, 300_000)
	w.page("/sound", func(rw http.ResponseWriter, _ *http.Request) {
		_, _ = rw.Write(all[:1000])
		rw.(http.Flusher).Flush()
		_, _ = rw.Write(all[1000:])
	})
	cut := must[*Cut](t)(w.Open(bg, f))
	defer cut.Close()
	if got, err := io.ReadAll(cut); err != nil || !bytes.Equal(got, all) || cut.Size != int64(len(all)) {
		t.Errorf("%d bytes, %v, said to be %d", len(got), err, cut.Size)
	}
}

// The room is needed: what was finished goes first, then what nobody has begun, the longest
// unused first; never what is being read, nor what somebody is in the middle of today.
func TestTheRoomForCopies(t *testing.T) {
	before := CutsMost
	CutsMost = 5500
	t.Cleanup(func() { CutsMost = before })
	w := newWorld(t)
	var eps []ep
	for _, name := range []string{"finished", "begun", "next", "older", "newer", "read"} {
		eps = append(eps, ep{name, name, "Wed, 16 Dec 2026 08:00:00 +0000", ""})
		w.page("/media/"+name+".mp3", func(rw http.ResponseWriter, _ *http.Request) { _, _ = rw.Write(sound(600, 1000)) })
	}
	w.feed("/feed", "", eps...)
	ids := map[string]string{}
	for _, m := range w.episodes(w.add("/feed")) {
		ids[m.Title] = m.ID
	}
	fetch := func(name string) *Cut {
		w.tick(time.Minute)
		cut := must[*Cut](t)(w.Open(bg, w.file(ids[name])))
		_, _ = io.ReadAll(cut)
		w.landed()
		return cut
	}
	here := func() string {
		var out []string
		for _, name := range []string{"finished", "begun", "next", "older", "newer", "read"} {
			if c, _ := w.st.GetListenCut(bg, ids[name]); c != nil {
				if _, err := os.Stat(w.cuts.path(ids[name])); err != nil {
					t.Errorf("%s is noted and is not there", name)
				}
				out = append(out, name)
			}
		}
		return strings.Join(out, " ")
	}
	hear := func(name string, at int64, finished bool) {
		must[*model.ListenPlace](t)(w.Hear(bg, me, ids[name], Heard{PositionMs: at, Finished: &finished}))
	}
	reading := fetch("read")
	for _, name := range []string{"begun", "next", "older", "newer"} {
		_ = fetch(name).Close()
	}
	hear("begun", 9000, false)
	must[[]string](t)(w.st.ChangeListenQueue(bg, me, func([]string) []string { return []string{ids["next"]} }))
	_ = fetch("finished").Close() // (the sixth: one has to go)
	if got := here(); got != "finished begun next newer read" {
		t.Errorf("here: %q; the one nobody wants that was unused longest goes", got)
	}
	hear("finished", 9000, true)
	CutsMost = 4500
	w.cuts.makeRoom(bg, 0, "")
	if got := here(); got != "begun next newer read" {
		t.Errorf("here: %q; what was finished goes", got)
	}
	CutsMost = 1500
	w.cuts.makeRoom(bg, 0, "")
	if got := here(); got != "begun next read" {
		t.Errorf("here: %q; what is wanted today stays, and what is being read", got)
	}
	w.tick(48 * time.Hour)
	w.cuts.makeRoom(bg, 0, "")
	if got := here(); got != "read" {
		t.Errorf("here: %q, two days later", got)
	}
	_ = reading.Close()
	CutsMost = 500
	w.cuts.makeRoom(bg, 0, "")
	if got := here(); got != "" {
		t.Errorf("here: %q", got)
	}
}

func TestLeftoversAreCleared(t *testing.T) {
	w := newWorld(t)
	path := w.cuts.path("e0123456789abcdef") + ".partial"
	if err := os.MkdirAll(w.cuts.dir+"/01", 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	w.cuts.begin(w.cuts.life)
	if _, err := os.Stat(path); err == nil {
		t.Error("what an earlier server left half done is still there")
	}
}

// ---- where a profile is ----

func TestAPlace(t *testing.T) {
	w := newWorld(t)
	f := w.one()
	hear := func(h Heard) model.ListenPlace {
		t.Helper()
		return *must[*model.ListenPlace](t)(w.Hear(bg, me, f.ID, h))
	}
	must[[]string](t)(w.st.ChangeListenQueue(bg, me, func([]string) []string { return []string{f.ID} }))
	if p := hear(Heard{PositionMs: 60_000, OfMs: 600_000}); p.PositionMs != 60_000 || p.OfMs != 600_000 || p.Finished || !p.HeardAt.Equal(w.clock) {
		t.Errorf("noted as %+v", p)
	}
	// A phone that was away tells of an hour ago, and is told where it is now.
	if p := hear(Heard{PositionMs: 5_000, OfMs: 600_000, Ago: time.Hour}); p.PositionMs != 60_000 {
		t.Errorf("an older word won: %+v", p)
	}
	w.tick(time.Hour)
	if p := hear(Heard{PositionMs: 70_000, OfMs: 600_000, Ago: time.Minute}); p.PositionMs != 70_000 {
		t.Errorf("a later word lost: %+v", p)
	}
	if p := hear(Heard{PositionMs: 571_000, OfMs: 600_000}); !p.Finished {
		t.Errorf("half a minute before its end: %+v", p)
	}
	if ids := must[[]string](t)(w.st.ListenQueue(bg, me)); len(ids) != 0 {
		t.Error("what was heard to its end is still lined up")
	}
	w.tick(time.Minute)
	if p := hear(Heard{PositionMs: 1_000, OfMs: 600_000}); p.Finished {
		t.Errorf("heard again: %+v", p)
	}
	if p := hear(Heard{PositionMs: -5, OfMs: 600_000}); p.PositionMs != 0 {
		t.Errorf("before its start: %+v", p)
	}
	if p := hear(Heard{PositionMs: 9_000_000, OfMs: 600_000}); p.PositionMs != 600_000 || !p.Finished {
		t.Errorf("past its end: %+v", p)
	}
	no := false
	if p := hear(Heard{PositionMs: 590_000, OfMs: 600_000, Finished: &no}); p.Finished {
		t.Errorf("said not to be: %+v", p)
	}
	if p, err := w.Hear(bg, me, "e00000000000000000000000000000000", Heard{PositionMs: 1}); p != nil || err != nil {
		t.Errorf("a place in nothing: %+v %v", p, err)
	}
	for _, c := range []struct {
		kind             string
		position, length int64
		want             bool
	}{{"episode", 570_000, 600_000, true}, {"episode", 569_999, 600_000, false}, {"episode", 90_000, 120_000, false}, {"episode", 114_000, 120_000, true}, {"book", 3_575_000, 3_600_000, false}, {"book", 3_590_000, 3_600_000, true}, {"episode", 0, 0, false}} {
		if got := atTheEnd(c.kind, c.position, c.length); got != c.want {
			t.Errorf("%+v: %v", c, got)
		}
	}
}

// The same episode fetched again, with fewer adverts in front.
func TestAPlaceInAnotherCopy(t *testing.T) {
	at := func(position, of int64) *model.ListenPlace { return &model.ListenPlace{PositionMs: position, OfMs: of} }
	for _, c := range []struct {
		name     string
		p        *model.ListenPlace
		length   int64
		measured bool
		want     int64
	}{
		{"the same", at(500_000, 600_000), 600_000, true, 500_000},
		{"a minute shorter", at(500_000, 600_000), 540_000, true, 440_000},
		{"a minute longer", at(500_000, 600_000), 660_000, true, 500_000},
		{"shorter, near its start", at(10_000, 600_000), 540_000, true, 0},
		{"not here yet", at(500_000, 600_000), 540_000, false, 500_000},
		{"never measured", at(500_000, 0), 540_000, true, 500_000},
	} {
		if got := PlaceIn(c.p, c.length, c.measured); got.PositionMs != c.want {
			t.Errorf("%s: %d, want %d", c.name, got.PositionMs, c.want)
		}
	}
	if PlaceIn(nil, 1, true) != nil {
		t.Error("a place in what was never heard")
	}
}

func TestAnEpisodesPage(t *testing.T) {
	w := newWorld(t)
	w.text("/chapters.json", "application/json", `{"chapters":[{"startTime":0,"title":"One"},{"startTime":30,"title":"Two"}]}`)
	w.text("/feed", "text/xml", openFeed+`<title>S</title><item><guid>g</guid><title>one</title><pubDate>Wed, 16 Dec 2026 08:00:00 +0000</pubDate><link>https://show.example/1</link><itunes:duration>100</itunes:duration><description>About <![CDATA[<a href="https://a.example">it</a>]]>
00:00 Start
00:50 Half
01:10 Last</description><podcast:chapters url="`+w.at("/chapters.json")+`"/><enclosure url="`+w.at("/sound")+`" type="audio/mpeg"/></item>`+closeFeed)
	show := w.add("/feed")
	id := w.episodes(show)[0].ID
	page := must[*Page](t)(w.PageOf(bg, me, id))
	if page.Link != "https://show.example/1" || page.LengthMs != 100_000 || page.Measured || len(page.Notes) != 4 || page.Notes[0].Spans[1].Href != "https://a.example" {
		t.Errorf("its page: %+v", page)
	}
	if len(page.Chapters) != 3 || page.Chapters[1].Title != "Half" {
		t.Errorf("the chapters in its notes: %+v", page.Chapters)
	}
	// Played: the feed's own list of them is fetched beside it. (A file with none inside.)
	all := append([]byte("ID3"+strings.Repeat("s", 600)), "\nPROBE:{\"format\":{\"format_name\":\"mp3\",\"duration\":\"95.0\"},\"streams\":[{\"codec_type\":\"audio\"}]}\n"...)
	w.page("/sound", func(rw http.ResponseWriter, _ *http.Request) { _, _ = rw.Write(all) })
	w.Fetch(bg, w.file(id))
	waitFor(t, "the chapters", func() bool {
		page = must[*Page](t)(w.PageOf(bg, me, id))
		return len(page.Chapters) == 2 && page.Measured
	})
	if page.LengthMs != 95_000 || page.Chapters[1].Title != "Two" {
		t.Errorf("its page when it is here: %+v", page)
	}
	if err := w.st.SaveListenChoices(bg, me, show, model.ListenChoices{Speed: 1.5}); err != nil {
		t.Fatal(err)
	}
	if page = must[*Page](t)(w.PageOf(bg, me, id)); page.Choices.Speed != 1.5 {
		t.Errorf("how its show is heard: %+v", page.Choices)
	}
	if p, err := w.PageOf(bg, me, "b00000000000000000000000000000000"); p != nil || err != nil {
		t.Errorf("a page of nothing: %+v %v", p, err)
	}
}

func TestTheListOfEpisodes(t *testing.T) {
	w := newWorld(t)
	w.feed("/feed", "", ep{"g3", "Three 100%", "Wed, 30 Dec 2026 08:00:00 +0000", ""}, ep{"g2", "Two", "Wed, 23 Dec 2026 08:00:00 +0000", ""}, ep{"g1", "One_a", "Wed, 16 Dec 2026 08:00:00 +0000", ""}, ep{"g0", "Undated", "", ""})
	show := w.add("/feed")
	yes := true
	must[*model.ListenPlace](t)(w.Hear(bg, me, w.episodes(show)[1].ID, Heard{PositionMs: 1, Finished: &yes}))
	for _, c := range []struct {
		name  string
		a     store.ListenEpisodesAsked
		want  string
		total int
	}{
		{"newest first", store.ListenEpisodesAsked{Limit: 10}, "Three 100% Two One_a Undated", 4},
		{"oldest first", store.ListenEpisodesAsked{Limit: 10, OldestFirst: true}, "Undated One_a Two Three 100%", 4},
		{"a part", store.ListenEpisodesAsked{Limit: 2, Offset: 1}, "Two One_a", 4},
		{"not finished", store.ListenEpisodesAsked{Limit: 10, Unfinished: true}, "Three 100% One_a Undated", 3},
		{"words", store.ListenEpisodesAsked{Limit: 10, Words: "t"}, "Three 100% Two Undated", 3},
		{"a percent sign", store.ListenEpisodesAsked{Limit: 10, Words: "%"}, "Three 100%", 1},
		{"an underscore", store.ListenEpisodesAsked{Limit: 10, Words: "_"}, "One_a", 1},
	} {
		got, total, err := w.st.ListenEpisodes(bg, me, show, c.a)
		if err != nil || titles(got) != c.want || total != c.total {
			t.Errorf("%s: %q of %d, %v; want %q of %d", c.name, titles(got), total, err, c.want, c.total)
		}
	}
}
