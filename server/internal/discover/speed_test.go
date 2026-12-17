package discover

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// fakeTMDB answers Discover's lists and titles after a delay, and notes each call: its
// path and whether it was made as Background work (nobody waiting for it).
type fakeTMDB struct {
	srv   *httptest.Server
	delay time.Duration
	gate  chan struct{} // when set, lists wait for it
	mark  string        // put in every listed title's name

	mu    sync.Mutex
	calls []fakeCall
	// reads: the AniList story reads, by title; hold, when set, keeps a read of that
	// title waiting until it is closed.
	reads []fakeCall
	hold  map[string]chan struct{}
}

type fakeCall struct {
	path       string
	background bool
}

type laneWatch struct {
	f    *fakeTMDB
	next http.RoundTripper
}

func (w laneWatch) RoundTrip(r *http.Request) (*http.Response, error) {
	w.f.mu.Lock()
	w.f.calls = append(w.f.calls, fakeCall{r.URL.Path, metadata.InBackground(r.Context())})
	w.f.mu.Unlock()
	return w.next.RoundTrip(r)
}

func newFakeTMDB(t *testing.T, delay time.Duration) (*fakeTMDB, *Service, *store.Store) {
	t.Helper()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	f := &fakeTMDB{delay: delay}
	f.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := r.URL.Path
		f.mu.Lock()
		gate, mark := f.gate, f.mark
		f.mu.Unlock()
		switch {
		case strings.HasPrefix(p, "/genre/"):
			w.Write([]byte(`{"genres":[{"id":16,"name":"Animation"}]}`))
			return
		case strings.HasSuffix(p, "/episode_groups"):
			w.Write([]byte(`{"results":[]}`))
			return
		}
		time.Sleep(f.delay)
		var id int
		if _, err := fmt.Sscanf(p, "/tv/%d", &id); err == nil {
			groups := "" // TMDB puts what was asked to be appended in the same answer
			if strings.Contains(r.URL.Query().Get("append_to_response"), "episode_groups") {
				groups = `,"episode_groups":{"results":[]}`
			}
			fmt.Fprintf(w, `{"id":%d,"name":"Show %d","genres":[{"id":16}],"origin_country":["JP"],"original_language":"ja"%s}`, id, id, groups)
			return
		}
		if _, err := fmt.Sscanf(p, "/movie/%d", &id); err == nil && !strings.Contains(p, "popular") && !strings.Contains(p, "upcoming") {
			fmt.Fprintf(w, `{"id":%d,"title":"Film %d"}`, id, id)
			return
		}
		if gate != nil {
			<-gate
		}
		// A list: two titles of its own (the path tells them apart), with posters.
		base := 1000 * (1 + len(p)%17)
		kind := `"media_type":"tv","name"`
		if strings.Contains(p, "movie") {
			kind = `"media_type":"movie","title"`
		}
		fmt.Fprintf(w, `{"results":[{"id":%d,%s:"A%s","poster_path":"/a.jpg"},{"id":%d,%s:"B%s","poster_path":"/b.jpg"}]}`, base, kind, mark, base+1, kind, mark)
	}))
	t.Cleanup(f.srv.Close)
	s := New(st, &config.Config{}, metadata.NewTMDBThrough("k", f.srv.URL, laneWatch{f, http.DefaultTransport}))
	s.storyGraph = func(ctx context.Context, anilistID int, title string, year int) (*metadata.StoryGraph, error) {
		f.mu.Lock()
		f.reads = append(f.reads, fakeCall{title, metadata.InBackground(ctx)})
		wait := f.hold[title]
		f.mu.Unlock()
		if wait != nil {
			<-wait
		}
		return &metadata.StoryGraph{}, nil
	}
	ctx, stop := context.WithCancel(context.Background())
	t.Cleanup(func() { stop(); s.warming.Wait() })
	s.Start(ctx)
	return f, s, st
}

func (f *fakeTMDB) total() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.calls)
}

// count: the calls whose path matches (a regular expression, whole path).
func (f *fakeTMDB) count(path string) (n, background int) {
	re := regexp.MustCompile("^" + path + "$")
	f.mu.Lock()
	defer f.mu.Unlock()
	for _, c := range f.calls {
		if re.MatchString(c.path) {
			n++
			if c.background {
				background++
			}
		}
	}
	return n, background
}

// The front page's eight lists are asked for at once: the first visit waited for each in
// turn (eight answers back to back, and longer while anything else used TMDB).
func TestFrontPageRowsAreAskedAtOnce(t *testing.T) {
	_, s, _ := newFakeTMDB(t, 200*time.Millisecond)
	start := time.Now()
	rows, err := s.Rows(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if el := time.Since(start); el > 900*time.Millisecond {
		t.Errorf("the front page took %s for 8 lists of 200 ms", el)
	}
	if len(rows) != 8 || rows[0].Key != "trending" || rows[7].Key != "tv-popular" {
		t.Errorf("rows = %d, first %q, last %q: want all eight in their order", len(rows), rows[0].Key, rows[len(rows)-1].Key)
	}
}

// Rows that have aged are answered at once; new ones are made behind the answer (as work
// nobody waits for) and answered from then on.
func TestOldRowsAreAnsweredWhileNewOnesAreMade(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	if _, err := s.Rows(context.Background()); err != nil {
		t.Fatal(err)
	}
	s.mu.Lock()
	s.rowsAt = time.Now().Add(-rowsLife - time.Minute)
	s.mu.Unlock()
	gate := make(chan struct{})
	f.mu.Lock()
	f.gate, f.mark = gate, " (new)"
	f.mu.Unlock()
	answered := make(chan []Row, 1)
	go func() {
		rows, _ := s.Rows(context.Background())
		answered <- rows
	}()
	select {
	case rows := <-answered:
		if strings.Contains(rows[0].Items[0].Title, "(new)") {
			t.Fatal("the old rows were not the answer")
		}
	case <-time.After(2 * time.Second):
		close(gate)
		t.Fatal("the page waited for TMDB while it had rows to show")
	}
	close(gate)
	deadline := time.Now().Add(5 * time.Second)
	for {
		rows, err := s.Rows(context.Background())
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(rows[0].Items[0].Title, "(new)") {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the new rows never came")
		}
		time.Sleep(10 * time.Millisecond)
	}
	if n, bg := f.count("/trending/all/week"); n != 2 || bg != 1 {
		t.Errorf("trending asked %d times, %d in the background: want the first page's and one making behind an answer", n, bg)
	}
}

// The titles on the front page are read as work nobody waits for once it is made, and a
// title opened from it is answered without asking TMDB again.
func TestFrontPageTitlesAreWarmed(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	rows, err := s.Rows(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	s.warming.Wait()
	for _, kind := range []string{`/tv/\d+`, `/movie/\d+`} {
		if n, bg := f.count(kind); n == 0 || bg != n {
			t.Errorf("%s titles read: %d, of them %d in the background", kind, n, bg)
		}
	}
	if n, bg := f.count("/trending/all/week"); n != 1 || bg != 0 {
		t.Errorf("the first front page is waited for: %d calls, %d in the background", n, bg)
	}
	before := f.total()
	it := rows[0].Items[0]
	start := time.Now()
	d, err := s.Detail(context.Background(), it.Type, it.TMDBID)
	if err != nil {
		t.Fatal(err)
	}
	if after := f.total(); after != before {
		t.Errorf("opening %s asked TMDB again (%d calls)", d.Title, after-before)
	}
	if el := time.Since(start); el > 100*time.Millisecond {
		t.Errorf("a warmed title took %s", el)
	}
}

// A title warmed when the front page was made is still kept when the rows are made again
// (and when it is opened between): the facts outlive the rows.
func TestWarmedTitlesOutliveTheRows(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	if _, err := s.Detail(context.Background(), "tv", 7); err != nil {
		t.Fatal(err)
	}
	s.details.mu.Lock()
	e := s.details.data["tv:7"]
	e.at = e.at.Add(-rowsLife - 10*time.Minute)
	s.details.data["tv:7"] = e
	s.details.mu.Unlock()
	if _, err := s.Detail(context.Background(), "tv", 7); err != nil {
		t.Fatal(err)
	}
	if n, _ := f.count("/tv/7"); n != 1 {
		t.Errorf("a title read %s ago was asked for again (%d calls)", rowsLife+10*time.Minute, n)
	}
}

// "Your requests" reads its titles' facts side by side (it waited for each in turn).
func TestRequestsReadTheirTitlesSideBySide(t *testing.T) {
	_, s, st := newFakeTMDB(t, 200*time.Millisecond)
	ctx := context.Background()
	if err := st.CreateUser(ctx, &model.User{ID: "u1", Name: "u"}); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 6; i++ {
		if err := st.UpsertRequest(ctx, &store.Request{ID: fmt.Sprint("r", i), MediaType: "tv", TMDBID: 50 + i, Title: fmt.Sprint("Show ", i), UserID: "u1", Status: "sent"}); err != nil {
			t.Fatal(err)
		}
	}
	start := time.Now()
	items, err := s.Requests(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if el := time.Since(start); el > 700*time.Millisecond {
		t.Errorf("six requests took %s (200 ms a title)", el)
	}
	if len(items) != 6 || !items[0].IsAnime || !items[5].IsAnime {
		t.Errorf("items = %+v, want six, each known as anime", items)
	}
}

// A series' details are one call: its list of episode groups comes in the same answer
// (asked apart, it doubled the calls of every series opened, and of "Your requests").
func TestASeriesIsOneCall(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	if _, err := s.Detail(context.Background(), "tv", 9); err != nil {
		t.Fatal(err)
	}
	if n, _ := f.count("/tv/9/episode_groups"); n != 0 {
		t.Errorf("the episode groups were asked for apart (%d calls)", n)
	}
	if n, _ := f.count(`/tv/9(/.*)?`); n != 1 {
		t.Errorf("a series' details took %d calls", n)
	}
}

// The requests' titles are warmed with the front page ("Your requests" is shown on it).
func TestRequestedTitlesAreWarmedWithTheFrontPage(t *testing.T) {
	f, s, st := newFakeTMDB(t, 0)
	ctx := context.Background()
	if err := st.CreateUser(ctx, &model.User{ID: "u1", Name: "u"}); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertRequest(ctx, &store.Request{ID: "r1", MediaType: "tv", TMDBID: 77, Title: "Asked For", UserID: "u1", Status: "sent"}); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Rows(ctx); err != nil {
		t.Fatal(err)
	}
	s.warming.Wait()
	if n, bg := f.count("/tv/77"); n != 1 || bg != 1 {
		t.Fatalf("the requested title was read %d times, %d in the background", n, bg)
	}
	if _, err := s.Requests(ctx); err != nil {
		t.Fatal(err)
	}
	if n, _ := f.count("/tv/77"); n != 1 {
		t.Errorf("Your requests asked TMDB again (%d calls)", n)
	}
}

// The films of the anime near the head of the front page's rows are read ahead, as work
// nobody waits for; opening one of them does not read AniList again.
func TestFrontPageAnimeFilmsAreWarmed(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	rows, err := s.Rows(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	s.warming.Wait()
	var series []Item
	for _, r := range rows {
		for _, it := range r.Items {
			if it.Type == "tv" {
				series = append(series, it)
			}
		}
	}
	f.mu.Lock()
	reads := append([]fakeCall(nil), f.reads...)
	f.mu.Unlock()
	if len(series) == 0 || len(reads) == 0 {
		t.Fatalf("%d series on the rows, %d read ahead", len(series), len(reads))
	}
	for _, r := range reads {
		if !r.background {
			t.Errorf("%s was read ahead as a page's call", r.path)
		}
	}
	if _, err := s.Films(context.Background(), series[0].TMDBID); err != nil {
		t.Fatal(err)
	}
	f.mu.Lock()
	again := len(f.reads)
	f.mu.Unlock()
	if again != len(reads) {
		t.Errorf("opening %s read AniList again", series[0].Title)
	}
}

// A series being read from AniList (a page's, or a pass in the background) holds up no
// other series: the films of the page that is open came after the whole pass.
func TestOneSeriesBeingReadHoldsUpNoOther(t *testing.T) {
	f, s, _ := newFakeTMDB(t, 0)
	ctx := context.Background()
	release := make(chan struct{})
	f.mu.Lock()
	f.hold = map[string]chan struct{}{"Show 1": release}
	f.mu.Unlock()
	defer close(release)
	go func() { _, _ = s.Films(metadata.Background(ctx), 1) }()
	deadline := time.Now().Add(2 * time.Second)
	for {
		f.mu.Lock()
		n := len(f.reads)
		f.mu.Unlock()
		if n == 1 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the first read never started")
		}
		time.Sleep(5 * time.Millisecond)
	}
	done := make(chan error, 1)
	go func() { _, err := s.Films(ctx, 2); done <- err }()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("a page's films waited for another series being read")
	}
}
