package musicsource_test

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
)

func client(t *testing.T, src *sourcetest.Source) *musicsource.Client {
	t.Helper()
	c := musicsource.New(src.Config())
	if c == nil {
		t.Fatal("no client for the stand-in's address and key")
	}
	return c
}

// The calls of protocol v1, each against the stand-in: what is sent, and what is read.
func TestTheCallsOfTheProtocol(t *testing.T) {
	src := sourcetest.New(t)
	c := client(t, src)
	ctx := context.Background()

	about, err := c.About(ctx)
	if err != nil || about.Name != "Stand-in source" || about.Protocol != 1 || !about.Does("similar") || !about.Does("fetch") || about.Does("listen") {
		t.Fatalf("about = %+v, %v", about, err)
	}

	src.Similar["Bye Bye Bye"] = []musicsource.Song{sourcetest.Song("It's Gonna Be Me", "*NSYNC", 192), sourcetest.Song("Everybody", "Backstreet Boys", 225)}
	seed := musicsource.Seed{Title: "Bye Bye Bye", Artists: []string{"*NSYNC"}, Album: "No Strings Attached", Seconds: 200, Known: []musicsource.Known{{Service: "music", ID: "abcDEF12345"}}}
	songs, err := c.Similar(ctx, []musicsource.Seed{seed}, 50)
	if err != nil || len(songs) != 2 || songs[0].Title != "It's Gonna Be Me" || songs[0].Artists[0].Name != "*NSYNC" || songs[0].Artists[0].Ref != "a--nsync" || songs[1].Seconds != 225 {
		t.Fatalf("similar = %+v, %v", songs, err)
	}
	sent := src.Calls("/v1/similar")
	if len(sent) != 1 || sent[0].Method != "POST" || sent[0].Key != "source-key" {
		t.Fatalf("similar was asked as %+v", sent)
	}
	for _, want := range []string{`"title":"Bye Bye Bye"`, `"artists":["*NSYNC"]`, `"known":[{"service":"music","id":"abcDEF12345"}]`, `"limit":50`, `"seconds":200`} {
		if !strings.Contains(sent[0].Body, want) {
			t.Errorf("the seed sent lacks %s: %s", want, sent[0].Body)
		}
	}

	known := sourcetest.Song("Friesenjung", "Joost", 150)
	src.Resolved["Friesenjung"] = &known
	res, err := c.Resolve(ctx, []musicsource.Seed{{Title: "Nobody Knows This"}, {Title: "Friesenjung", Artists: []string{"Joost"}}})
	if err != nil || len(res) != 2 || res[0] != nil || res[1] == nil || res[1].Ref != "s-friesenjung" {
		t.Fatalf("resolve = %+v, %v", res, err)
	}

	src.Found["joost"] = &musicsource.Found{Songs: []musicsource.Song{known}, Albums: []musicsource.Album{{Ref: "b-1", Title: "Unity", Artists: musicsource.NamedList{{Name: "Joost"}}, Year: 2025, Kind: "album"}}, Artists: []musicsource.Artist{{Ref: "a-joost", Name: "Joost"}}}
	found, err := c.Search(ctx, "joost", 20)
	if err != nil || len(found.Songs) != 1 || len(found.Albums) != 1 || found.Albums[0].Year != 2025 || len(found.Artists) != 1 {
		t.Fatalf("search = %+v, %v", found, err)
	}
	if q := src.Calls("/v1/search"); len(q) != 1 || q[0].Path != "/v1/search?limit=20&q=joost" {
		t.Fatalf("search was asked as %+v", q)
	}

	src.Artists["a-joost"] = &musicsource.ArtistPage{Artist: musicsource.Artist{Ref: "a-joost", Name: "Joost"}, Songs: []musicsource.Song{known},
		Singles: []musicsource.Album{{Ref: "b-2", Title: "Europapa", Kind: "single", Year: 2024}}, Similar: []musicsource.Artist{{Ref: "a-x", Name: "Someone Else"}}}
	page, err := c.Artist(ctx, "a-joost")
	if err != nil || page.Artist.Name != "Joost" || len(page.Songs) != 1 || page.Singles[0].Kind != "single" || page.Similar[0].Name != "Someone Else" {
		t.Fatalf("artist = %+v, %v", page, err)
	}
	if _, err := c.Artist(ctx, "a-nobody"); !errors.Is(err, musicsource.ErrNotFound) {
		t.Fatalf("an artist the source does not know: %v, want ErrNotFound", err)
	}

	src.Albums["b-1"] = &musicsource.AlbumPage{Album: musicsource.Album{Ref: "b-1", Title: "Unity"}, Songs: []musicsource.Song{known}}
	album, err := c.Album(ctx, "b-1")
	if err != nil || album.Album.Title != "Unity" || album.Album.Kind != "album" || len(album.Songs) != 1 {
		t.Fatalf("album = %+v, %v", album, err)
	}

	src.Pictures["p-1"] = []byte("\x89PNG\r\n\x1a\nnot really")
	pic, err := c.Picture(ctx, "p-1")
	if err != nil || !strings.HasPrefix(string(pic), "\x89PNG") {
		t.Fatalf("picture = %q, %v", pic, err)
	}
	if q := src.Calls("/v1/art/"); len(q) != 1 || q[0].Path != "/v1/art/p-1?w=640" {
		t.Fatalf("the picture was asked as %+v", q)
	}

	id, err := c.Fetch(ctx, "s-friesenjung", "drew")
	if err != nil || id != "f1" {
		t.Fatalf("fetch = %q, %v", id, err)
	}
	if q := src.Calls("/v1/fetches"); len(q) != 1 || !strings.Contains(q[0].Body, `"ref":"s-friesenjung"`) || !strings.Contains(q[0].Body, `"by":"drew"`) {
		t.Fatalf("the fetch was asked as %+v", q)
	}
	when := time.Date(2026, 12, 20, 3, 0, 0, 0, time.UTC)
	src.Set("f1", func(f *musicsource.Fetch) {
		f.State, f.When, f.Reason, f.Error = musicsource.FetchLater, &when, "refused", "The exit is refused for now"
	})
	states, err := c.Fetches(ctx, []string{"f1", "f-unknown"})
	if err != nil || len(states) != 1 || states[0].State != "later" || states[0].When == nil || !states[0].When.Equal(when) || states[0].Reason != "refused" {
		t.Fatalf("fetches = %+v, %v", states, err)
	}
	src.Set("f1", func(f *musicsource.Fetch) {
		f.State = musicsource.FetchDone
		f.Arrived = &musicsource.Arrived{Title: "Friesenjung", Artists: []string{"Joost", "Ski Aggu"}, Album: "Friesenjung", Seconds: 150, Codec: "opus"}
	})
	states, err = c.Fetches(ctx, []string{"f1"})
	if err != nil || len(states) != 1 || states[0].Arrived == nil || states[0].Arrived.Artists[1] != "Ski Aggu" || states[0].Arrived.Codec != "opus" {
		t.Fatalf("a fetch that arrived = %+v, %v", states, err)
	}
	if err := c.GiveUp(ctx, "f1"); err != nil {
		t.Fatalf("giving a fetch up: %v", err)
	}
	if states, _ := c.Fetches(ctx, []string{"f1"}); len(states) != 0 {
		t.Fatalf("a fetch given up is still known: %+v", states)
	}
}

// A client is made only for an http or https address with a key; nothing else is asked.
func TestNoClientWithoutAnAddressAndAKey(t *testing.T) {
	for _, cfg := range []musicsource.Config{
		{}, {URL: "http://source:9000"}, {APIKey: "k"},
		{URL: "ftp://source/", APIKey: "k"}, {URL: "source:9000", APIKey: "k"}, {URL: "file:///etc/passwd", APIKey: "k"},
		{URL: "http://user:pass@source:9000", APIKey: "k"}, {URL: "http://source:9000/?x=1", APIKey: "k"},
	} {
		if musicsource.New(cfg) != nil {
			t.Errorf("a client was made for %q with key %q", cfg.URL, cfg.APIKey)
		}
	}
	if musicsource.New(musicsource.Config{URL: " http://source:9000/base/ ", APIKey: " k "}) == nil {
		t.Error("no client for an address with a base path and spaces around it")
	}
}

// A redirect is not followed: followed, the key went to wherever the source pointed.
func TestARedirectIsNotFollowedWithTheKey(t *testing.T) {
	var elsewhere atomic.Int64
	other := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		elsewhere.Add(1)
		_, _ = w.Write([]byte(`{"name":"elsewhere","protocol":1,"can":["similar"]}`))
	}))
	defer other.Close()
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, other.URL+r.URL.Path, http.StatusFound)
	}))
	defer src.Close()
	c := musicsource.New(musicsource.Config{URL: src.URL, APIKey: "the-key"})
	about, err := c.About(context.Background())
	if err == nil {
		t.Fatalf("a redirect was followed: %+v", about)
	}
	if elsewhere.Load() != 0 {
		t.Fatal("the redirect's target was asked")
	}
	if strings.Contains(err.Error(), "the-key") || strings.Contains(err.Error(), other.URL) {
		t.Errorf("the error says too much: %v", err)
	}
}

// What a refusal is taken for.
func TestRefusals(t *testing.T) {
	src := sourcetest.New(t)
	c := client(t, src)
	ctx := context.Background()

	wrong := musicsource.New(musicsource.Config{URL: src.URL, APIKey: "not-the-key"})
	if _, err := wrong.About(ctx); !errors.Is(err, musicsource.ErrKey) {
		t.Errorf("a wrong key: %v, want ErrKey", err)
	}

	src.Status["/v1/similar"], src.Refusal = 503, `{"error":"The exit is refused","code":"later","retryAfter":7200}`
	var later *musicsource.Later
	if _, err := c.Similar(ctx, nil, 10); !errors.As(err, &later) || later.RetryAfter != 2*time.Hour {
		t.Errorf("a source holding back: %v, want Later of two hours", err)
	}
	src.Status["/v1/similar"], src.Refusal = 501, `{"error":"no radio here","code":"unsupported"}`
	if _, err := c.Similar(ctx, nil, 10); !errors.Is(err, musicsource.ErrUnsupported) {
		t.Errorf("a source that cannot: %v, want ErrUnsupported", err)
	}
	// Any other refusal: its status and its own words, cut and cleaned, never its page.
	src.Status["/v1/similar"], src.Refusal = 500, `{"error":"it broke\nbadly `+strings.Repeat("x", 1000)+`"}`
	var failed *musicsource.Failed
	if _, err := c.Similar(ctx, nil, 10); !errors.As(err, &failed) || failed.Status != 500 || !strings.HasPrefix(failed.Message, "it broke badly xxx") || len(failed.Message) > musicsource.MaxText {
		t.Errorf("a failing source: %v", err)
	}
	src.Status["/v1/similar"], src.Refusal = 502, `<html><body>Bad gateway at http://10.0.0.7/secret</body></html>`
	if _, err := c.Similar(ctx, nil, 10); !errors.As(err, &failed) || failed.Message != "" || strings.Contains(err.Error(), "secret") {
		t.Errorf("a page that is not the source's JSON was passed on: %v", err)
	}
	// No answer at all says nothing of the address or the key.
	gone := musicsource.New(musicsource.Config{URL: "http://127.0.0.1:1", APIKey: "the-key"})
	if _, err := gone.About(ctx); err == nil || strings.Contains(err.Error(), "the-key") || strings.Contains(err.Error(), "127.0.0.1:1/v1") {
		t.Errorf("a source that is not there: %v", err)
	}
}

// An answer is read to a size, a list to a length, a string to a length; an item whose
// ref could not be one is dropped.
func TestAnAnswerIsHeldToWhatItMayBe(t *testing.T) {
	src := sourcetest.New(t)
	c := client(t, src)
	ctx := context.Background()

	var many strings.Builder
	many.WriteString(`{"songs":[`)
	for i := 0; i < 500; i++ {
		if i > 0 {
			many.WriteByte(',')
		}
		fmt.Fprintf(&many, `{"ref":"s%d","title":"Song %d","artists":["A"]}`, i, i)
	}
	many.WriteString(`]}`)
	src.Raw["/v1/similar"] = many.String()
	songs, err := c.Similar(ctx, nil, 500)
	if err != nil || len(songs) != musicsource.MaxList {
		t.Fatalf("a list of 500 songs was read as %d, %v; want %d", len(songs), err, musicsource.MaxList)
	}

	long := strings.Repeat("é", 400)
	src.Raw["/v1/similar"] = `{"songs":[
		{"ref":"ok-1","title":"` + long + `","artists":[{"name":"Line\nBreak\u0000Artist","ref":"../../etc"},"Plain Name"],"album":"Plain Album","seconds":"215","year":2024,"art":"p/1"},
		{"ref":"../../v1/fetches","title":"A path for a ref","artists":["A"]},
		{"ref":".hidden","title":"A dot first","artists":["A"]},
		{"ref":"has space","title":"A space","artists":["A"]},
		{"ref":"q?x=1","title":"A question","artists":["A"]},
		{"ref":"","title":"No ref","artists":["A"]},
		{"ref":"ok-2","title":"   ","artists":["A"]},
		{"ref":"ok-3","title":"Kept","artists":"One Name","album":{"title":"T","ref":"b:1"},"seconds":1e12,"year":"nineteen"}
	]}`
	songs, err = c.Similar(ctx, nil, 50)
	if err != nil || len(songs) != 2 {
		t.Fatalf("songs kept = %+v, %v; want the two with a ref and a title", songs, err)
	}
	a := songs[0]
	if len(a.Title) > musicsource.MaxText || !strings.HasPrefix(a.Title, "ééé") || strings.ContainsRune(a.Title, '�') {
		t.Errorf("a long title was kept as %d bytes", len(a.Title))
	}
	if len(a.Artists) != 2 || a.Artists[0].Name != "Line BreakArtist" || a.Artists[0].Ref != "" || a.Artists[1].Name != "Plain Name" {
		t.Errorf("artists = %+v", a.Artists)
	}
	if a.Album == nil || a.Album.Title != "Plain Album" || a.Seconds != 215 || a.Year != 2024 || a.Art != "" {
		t.Errorf("the first song = %+v (album %+v)", a, a.Album)
	}
	b := songs[1]
	if b.Ref != "ok-3" || len(b.Artists) != 1 || b.Artists[0].Name != "One Name" || b.Album.Ref != "b:1" || b.Seconds != 0 || b.Year != 0 {
		t.Errorf("the second song = %+v (album %+v)", b, b.Album)
	}

	// Larger than an answer may be: refused whole, not read half.
	src.Raw["/v1/similar"] = `{"songs":[{"ref":"a","title":"` + strings.Repeat("x", musicsource.MaxAnswer) + `"}]}`
	if _, err := c.Similar(ctx, nil, 50); err == nil {
		t.Error("an answer over the size was read")
	}
	src.Raw["/v1/similar"] = `this is not JSON`
	if _, err := c.Similar(ctx, nil, 50); err == nil {
		t.Error("an answer that is not JSON was read")
	}
	// A picture over its size is refused too.
	src.Pictures["big"] = make([]byte, musicsource.MaxPicture+1)
	if _, err := c.Picture(ctx, "big"); err == nil {
		t.Error("a picture over the size was read")
	}
	// A ref that could not be one is not sent anywhere.
	src.Forget()
	for _, ref := range []string{"", "../x", "a/b", ".x", "a b", strings.Repeat("r", musicsource.MaxRef+1), "a?b", "a#b", "a%2Fb"} {
		if _, err := c.Artist(ctx, ref); !errors.Is(err, musicsource.ErrNotFound) {
			t.Errorf("artist %q: %v", ref, err)
		}
		if _, err := c.Album(ctx, ref); !errors.Is(err, musicsource.ErrNotFound) {
			t.Errorf("album %q: %v", ref, err)
		}
		if _, err := c.Picture(ctx, ref); !errors.Is(err, musicsource.ErrNotFound) {
			t.Errorf("picture %q: %v", ref, err)
		}
		if _, err := c.Fetch(ctx, ref, "x"); !errors.Is(err, musicsource.ErrNotFound) {
			t.Errorf("fetch %q: %v", ref, err)
		}
		if err := c.GiveUp(ctx, ref); !errors.Is(err, musicsource.ErrNotFound) {
			t.Errorf("give up %q: %v", ref, err)
		}
	}
	if sent := src.Calls(""); len(sent) != 0 {
		t.Errorf("the source was asked with a ref that is none: %+v", sent)
	}
	// A fetch whose id could not be one is no fetch.
	src.Raw["/v1/fetches"] = `{"id":"../../v1/about"}`
	if id, err := c.Fetch(ctx, "ok-1", "x"); err == nil {
		t.Errorf("a fetch id that is a path was taken: %q", id)
	}
	src.Raw["/v1/fetches?ids=f1"] = `{"fetches":[
		{"id":"f1","ref":"ok-1","state":"exploding","progress":0.5},
		{"id":"f1","ref":"ok-1","state":"fetching","progress":7,"when":"next tuesday","reason":"Not A Word!","error":"line\nbreak"},
		{"id":"a/b","state":"done"}]}`
	states, err := c.Fetches(ctx, []string{"f1"})
	if err != nil || len(states) != 1 || states[0].State != "fetching" || states[0].Progress != 1 || states[0].When != nil || states[0].Reason != "" || states[0].Error != "line break" {
		t.Fatalf("fetches = %+v, %v", states, err)
	}
}

// What "about" may look like.
func TestAboutIsReadLeniently(t *testing.T) {
	src := sourcetest.New(t)
	c := client(t, src)
	src.Raw["/v1/about"] = `{"name":"S","version":"2","protocol":1,"can":{"similar":true,"fetch":false,"search":true,"launch-missiles":true}}`
	about, err := c.About(context.Background())
	if err != nil || !about.Does("similar") || about.Does("fetch") || !about.Does("search") || about.Does("launch-missiles") || len(about.Can) != 2 {
		t.Fatalf("about = %+v, %v", about, err)
	}
	var none *musicsource.About
	if none.Does("similar") {
		t.Error("no answer can do something")
	}
}

// Work nobody waits for goes one call at a time, a gap apart, and a page's call does not
// wait behind it.
func TestBackgroundCallsGiveWay(t *testing.T) {
	old := musicsource.BackgroundGap
	musicsource.BackgroundGap = 150 * time.Millisecond
	defer func() { musicsource.BackgroundGap = old }()
	src := sourcetest.New(t)
	c := client(t, src)
	behind := musicsource.Background(context.Background())

	var stamps []time.Time
	var mu sync.Mutex
	var wg sync.WaitGroup
	begin := time.Now()
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, err := c.Similar(behind, nil, 5); err != nil {
				t.Error(err)
			}
			mu.Lock()
			stamps = append(stamps, time.Now())
			mu.Unlock()
		}()
	}
	// A page's call, made while those wait their turns: answered at once.
	time.Sleep(20 * time.Millisecond)
	asked := time.Now()
	if _, err := c.Search(context.Background(), "x", 5); err != nil {
		t.Fatal(err)
	}
	if took := time.Since(asked); took > 100*time.Millisecond {
		t.Errorf("a page's call took %s behind the background's", took)
	}
	wg.Wait()
	if took := time.Since(begin); took < 3*musicsource.BackgroundGap {
		t.Errorf("four background calls took %s: they did not keep their gap of %s", took, musicsource.BackgroundGap)
	}
	// And it does not use its time up waiting for its turn: the wait is not the call's.
	src.Slow["/v1/similar"] = 10 * time.Millisecond
	ctx, cancel := context.WithCancel(behind)
	cancel()
	if _, err := c.Similar(ctx, nil, 5); !errors.Is(err, context.Canceled) {
		t.Errorf("a background call given up while it waits: %v", err)
	}
}

// While a page's call is under way, the background's waits.
func TestBackgroundWaitsForAPagesCall(t *testing.T) {
	old := musicsource.BackgroundGap
	musicsource.BackgroundGap = time.Millisecond
	defer func() { musicsource.BackgroundGap = old }()
	src := sourcetest.New(t)
	c := client(t, src)
	src.Slow["/v1/search"] = 200 * time.Millisecond
	front := make(chan time.Time, 1)
	go func() {
		_, _ = c.Search(context.Background(), "x", 5)
		front <- time.Now()
	}()
	time.Sleep(40 * time.Millisecond) // the page's call is out
	if _, err := c.Similar(musicsource.Background(context.Background()), nil, 5); err != nil {
		t.Fatal(err)
	}
	behindDone := time.Now()
	if frontDone := <-front; behindDone.Before(frontDone) {
		t.Error("a background call went out while a page's call was under way")
	}
}

// A call is given its time and no more; a resolve is given longer than another call (it
// names up to twenty-five songs a source may have to look up one by one), so that a
// source that needs most of it to say "later" is heard, and not taken for away.
func TestACallIsGivenItsTime(t *testing.T) {
	call, resolve := musicsource.CallTime, musicsource.ResolveTime
	musicsource.CallTime, musicsource.ResolveTime = 60*time.Millisecond, 2*time.Second
	t.Cleanup(func() { musicsource.CallTime, musicsource.ResolveTime = call, resolve })
	src := sourcetest.New(t)
	c := musicsource.New(src.Config())
	song := sourcetest.Song("One", "Artist", 100)
	src.Resolved["One"] = &song
	src.Slow["/v1/similar"], src.Slow["/v1/resolve"] = 300*time.Millisecond, 300*time.Millisecond
	began := time.Now()
	if _, err := c.Similar(context.Background(), []musicsource.Seed{{Title: "One"}}, 10); err == nil || time.Since(began) > 250*time.Millisecond {
		t.Errorf("a call that takes longer than a call may: %v after %s", err, time.Since(began))
	}
	got, err := c.Resolve(context.Background(), []musicsource.Seed{{Title: "One", Artists: []string{"Artist"}}})
	if err != nil || len(got) != 1 || got[0] == nil || got[0].Ref != "s-one" {
		t.Fatalf("a resolve that takes longer than another call may: %+v, %v", got, err)
	}
	// And it has its own limit.
	musicsource.ResolveTime = 60 * time.Millisecond
	if _, err := c.Resolve(context.Background(), []musicsource.Seed{{Title: "One"}}); err == nil {
		t.Error("a resolve that takes longer than a resolve may was waited for")
	}
}
