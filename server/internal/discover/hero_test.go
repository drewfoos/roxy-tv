package discover

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"image"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// heroTMDB is a stand-in TMDB that counts what it is asked: its API (a title's details,
// with its images in TMDB's shape) and its picture servers (image.tmdb.org, answered by
// the transport itself).
type heroTMDB struct {
	mu      sync.Mutex
	api     map[string]int // path -> calls
	pics    map[string]int // picture path -> reads
	posters map[int]string // title -> the "posters" list it answers with
	gone    map[string]bool
	picture []byte
}

func (h *heroTMDB) count() (api, pics int) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for p, n := range h.api {
		if !strings.HasPrefix(p, "/genre/") {
			api += n
		}
	}
	for _, n := range h.pics {
		pics += n
	}
	return api, pics
}

func (h *heroTMDB) RoundTrip(r *http.Request) (*http.Response, error) {
	if r.URL.Host != "image.tmdb.org" {
		return http.DefaultTransport.RoundTrip(r)
	}
	h.mu.Lock()
	h.pics[r.URL.Path]++
	gone := h.gone[r.URL.Path]
	h.mu.Unlock()
	if gone {
		return &http.Response{StatusCode: 404, Body: io.NopCloser(strings.NewReader("")), Header: http.Header{}, Request: r}, nil
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(bytes.NewReader(h.picture)), Header: http.Header{"Content-Type": {"image/png"}}, Request: r}, nil
}

// A poster in TMDB's shape (developer.themoviedb.org, "Images"): each list best-voted first.
func tmdbPoster(path, lang string) string {
	l := "null"
	if lang != "" {
		l = `"` + lang + `"`
	}
	return fmt.Sprintf(`{"aspect_ratio":0.667,"height":3000,"iso_639_1":%s,"file_path":"%s","vote_average":5.4,"vote_count":8,"width":2000}`, l, path)
}

func newHeroWorld(t *testing.T) (*heroTMDB, *Service) {
	t.Helper()
	var pic bytes.Buffer
	if err := png.Encode(&pic, image.NewRGBA(image.Rect(0, 0, 3000, 4500))); err != nil {
		t.Fatal(err)
	}
	h := &heroTMDB{api: map[string]int{}, pics: map[string]int{}, posters: map[int]string{}, gone: map[string]bool{}, picture: pic.Bytes()}
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h.mu.Lock()
		h.api[r.URL.Path]++
		h.mu.Unlock()
		if strings.HasPrefix(r.URL.Path, "/genre/") {
			w.Write([]byte(`{"genres":[]}`))
			return
		}
		var id int
		if _, err := fmt.Sscanf(r.URL.Path, "/movie/%d", &id); err != nil {
			http.NotFound(w, r)
			return
		}
		if !strings.Contains(r.URL.Query().Get("append_to_response"), "images") || !strings.Contains(r.URL.Query().Get("include_image_language"), "null") {
			t.Errorf("the details were asked without their textless images: %s", r.URL.RawQuery)
		}
		h.mu.Lock()
		posters := h.posters[id]
		h.mu.Unlock()
		fmt.Fprintf(w, `{"id":%d,"title":"Film %d","poster_path":"/en.jpg","backdrop_path":"/b.jpg","images":{"backdrops":[],"logos":[],"posters":[%s]}}`, id, id, posters)
	}))
	t.Cleanup(api.Close)
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	data := t.TempDir()
	safefs.Init(data)
	floor := room.Floor
	room.Floor = 0
	t.Cleanup(func() { room.Floor = floor })
	return h, New(st, &config.Config{DataDir: data}, metadata.NewTMDBThrough("k", api.URL, h))
}

// A title page's vertical banner is TMDB's best poster with no words on it ("xx" is TMDB's
// "no language" too), named by the server's own address; a poster with the title on it is
// none, and the page keeps the backdrop. It comes with the details: no call of its own.
func TestTheDetailsCarryATextlessPosterAsTheVerticalBanner(t *testing.T) {
	h, s := newHeroWorld(t)
	h.posters[1] = tmdbPoster("/en.jpg", "en") + "," + tmdbPoster("/xx.jpg", "xx") + "," + tmdbPoster("/none.jpg", "")
	h.posters[2] = tmdbPoster("/en.jpg", "en")
	d, err := s.Detail(context.Background(), "movie", 1)
	if err != nil {
		t.Fatal(err)
	}
	if want := "/v1/discover/movie/1/images/hero?v=" + heroTag("/xx.jpg"); d.Hero != want {
		t.Errorf("the vertical banner is %q, want %q (the best-voted poster with no words on it)", d.Hero, want)
	}
	if api, pics := h.count(); api != 1 || pics != 0 {
		t.Errorf("the details took %d calls and read %d pictures, want one call and no picture", api, pics)
	}
	d, err = s.Detail(context.Background(), "movie", 2)
	if err != nil {
		t.Fatal(err)
	}
	if d.Hero != "" {
		t.Errorf("a poster with words on it was taken as the vertical banner: %q", d.Hero)
	}
	if d.Backdrop == "" {
		t.Error("the backdrop is gone")
	}
	if _, _, err := s.HeroPicture(context.Background(), "movie", 2); !errors.Is(err, ErrNoHero) {
		t.Errorf("a title with no vertical banner served one (%v)", err)
	}
}

// Drew 2026-12-21: "I'd ensure the server caches the selected portrait artwork and avoids
// making additional TMDB requests on every page load". The picture is read from TMDB once
// and kept as the server's own copy; a second load of the page and its banner asks TMDB
// for nothing; when the details are read again (they are kept 3 h) and TMDB has put
// another textless poster first, the choice stays, so the address and the kept copy do.
func TestTheVerticalBannerIsReadFromTMDBOnce(t *testing.T) {
	h, s := newHeroWorld(t)
	h.posters[7] = tmdbPoster("/one.jpg", "") + "," + tmdbPoster("/two.jpg", "")
	ctx := context.Background()
	load := func() (string, string) {
		t.Helper()
		d, err := s.Detail(ctx, "movie", 7)
		if err != nil {
			t.Fatal(err)
		}
		path, tag, err := s.HeroPicture(ctx, "movie", 7)
		if err != nil {
			t.Fatal(err)
		}
		if !strings.HasSuffix(d.Hero, "?v="+tag) {
			t.Fatalf("the page names %q, the picture served is tagged %q", d.Hero, tag)
		}
		return d.Hero, path
	}
	first, path := load()
	if api, pics := h.count(); api != 1 || pics != 1 {
		t.Fatalf("the first load took %d calls and %d picture reads, want 1 and 1", api, pics)
	}
	if n := h.pics["/t/p/original/one.jpg"]; n != 1 {
		t.Errorf("the picture read was not the chosen one whole: %v", h.pics)
	}
	// The server's own copy: a JPEG, no wider than heroWidest.
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width != heroWidest {
		t.Errorf("the copy kept is %dx%d (%v), want a JPEG %d wide", cfg.Width, cfg.Height, err, heroWidest)
	}

	for i := 0; i < 3; i++ {
		again, _ := load()
		if again != first {
			t.Errorf("load %d: the address moved: %q, then %q", i+2, first, again)
		}
	}
	if api, pics := h.count(); api != 1 || pics != 1 {
		t.Errorf("three more loads asked TMDB %d more times and read %d more pictures, want none", api-1, pics-1)
	}

	// The details are old (read again, as any page whose facts are old is) and TMDB has
	// another textless poster first: the banner stays what it was.
	s.details.drop("movie:7")
	h.mu.Lock()
	h.posters[7] = tmdbPoster("/two.jpg", "") + "," + tmdbPoster("/one.jpg", "")
	h.mu.Unlock()
	if again, _ := load(); again != first {
		t.Errorf("with the details read again the banner moved: %q, then %q", first, again)
	}
	if api, pics := h.count(); api != 2 || pics != 1 {
		t.Errorf("reading the details again took %d calls and %d more picture reads, want one call and no picture", api-1, pics-1)
	}

	// A server started again knows no choice: the banner's address (kept by an app) is
	// answered from the details the page reads anyway, with the copy on disk.
	s.heroPicks.drop("movie:7")
	s.details.drop("movie:7")
	if _, _, err := s.HeroPicture(ctx, "movie", 7); err != nil {
		t.Fatal(err)
	}
	if _, pics := h.count(); pics != 1 {
		t.Errorf("the picture was read again (%d reads) where the server's copy was kept", pics)
	}
}

// A picture TMDB took away is not served, not asked for again at once, and the next
// details choose another.
func TestAVerticalBannerTMDBTookAwayIsChosenAgain(t *testing.T) {
	h, s := newHeroWorld(t)
	h.posters[3] = tmdbPoster("/old.jpg", "") + "," + tmdbPoster("/new.jpg", "")
	h.gone["/t/p/original/old.jpg"] = true
	ctx := context.Background()
	if _, err := s.Detail(ctx, "movie", 3); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.HeroPicture(ctx, "movie", 3); !errors.Is(err, ErrNoHero) {
		t.Fatalf("a picture TMDB does not have was served (%v)", err)
	}
	h.mu.Lock()
	h.posters[3] = tmdbPoster("/new.jpg", "")
	h.mu.Unlock()
	d, err := s.Detail(ctx, "movie", 3)
	if err != nil {
		t.Fatal(err)
	}
	if want := heroAddress("movie", 3, "/new.jpg"); d.Hero != want {
		t.Errorf("after the picture was gone the banner is %q, want %q", d.Hero, want)
	}
	if _, _, err := s.HeroPicture(ctx, "movie", 3); err != nil {
		t.Errorf("the new choice was not served: %v", err)
	}
}

// Pictures nothing asked for in heroesKept go, with their copies; the rest stay.
func TestOldVerticalBannersAreSwept(t *testing.T) {
	_, s := newHeroWorld(t)
	dir := s.heroDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	for _, n := range []string{"movie-1-aa", "movie-1-aa.w640.jpg", "tv-2-bb", "tv-2-bb.w1280.jpg"} {
		if err := os.WriteFile(filepath.Join(dir, n), []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	long := time.Now().Add(-heroesKept - time.Hour)
	_ = os.Chtimes(filepath.Join(dir, "movie-1-aa"), long, long)
	if n := s.sweepHeroes(time.Now()); n != 2 {
		t.Errorf("%d files removed, want the old picture and its copy", n)
	}
	for _, n := range []string{"tv-2-bb", "tv-2-bb.w1280.jpg"} {
		if _, err := os.Stat(filepath.Join(dir, n)); err != nil {
			t.Errorf("%s was removed: %v", n, err)
		}
	}
}
