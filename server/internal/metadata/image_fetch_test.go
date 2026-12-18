package metadata

import (
	"bytes"
	"image"
	"image/color"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

func jpegSized(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y += 3 {
		for x := 0; x < w; x += 3 {
			img.Set(x, y, color.RGBA{uint8(x), uint8(y), 90, 255})
		}
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 80}); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// pictureHost is a provider's image server: each path a picture, a status, or bytes.
type pictureHost struct {
	srv   *httptest.Server
	mu    sync.Mutex
	asked map[string]int
}

func newPictureHost(t *testing.T, files map[string][]byte, statuses map[string]int) *pictureHost {
	h := &pictureHost{asked: map[string]int{}}
	h.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h.mu.Lock()
		h.asked[r.URL.Path]++
		h.mu.Unlock()
		if code := statuses[r.URL.Path]; code != 0 {
			w.WriteHeader(code)
			return
		}
		if b, ok := files[r.URL.Path]; ok {
			w.Write(b)
			return
		}
		w.WriteHeader(404)
	}))
	t.Cleanup(h.srv.Close)
	return h
}

func (h *pictureHost) url(p string) string { return h.srv.URL + p }

func (h *pictureHost) times(p string) int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.asked[p]
}

func imageFixture(t *testing.T, anime bool, h *pictureHost) *svcFixture {
	f := newFixture(t, anime)
	data := t.TempDir()
	safefs.Init(data)
	f.svc.cfg = &config.Config{DataDir: data}
	f.svc.images = h.srv.Client()
	return f
}

// An anime's poster was AniList's cover, about 460 px wide, where TMDB has one of 2000:
// the phone shows a poster across its whole screen. A poster under PosterFloor gives way
// to the next one its providers have, and the widest is kept when none reaches it.
func TestAPosterUnderTheFloorGivesWayToTMDBs(t *testing.T) {
	h := newPictureHost(t, map[string][]byte{
		"/anilist.jpg":     jpegSized(t, 460, 650),
		"/anilist-big.jpg": jpegSized(t, PosterFloor+20, 1000),
		"/tmdb.jpg":        jpegSized(t, 800, 1200),
		"/tmdb-small.jpg":  jpegSized(t, 600, 900),
	}, nil)
	run := func(anilist, tmdb string) (string, int) {
		t.Helper()
		f := imageFixture(t, true, h)
		f.al.result = &Result{Provider: "anilist", ID: "1", Title: "Show", ProviderIDs: map[string]string{"anilist": "1"}, Images: map[string]string{"poster": h.url(anilist)}}
		f.tmdb.result = &Result{Provider: "tmdb", ID: "2", Title: "Show", ProviderIDs: map[string]string{"tmdb": "2"}, Images: map[string]string{"poster": h.url(tmdb)}}
		if err := f.run(true); err != nil {
			t.Fatal(err)
		}
		img, err := f.st.GetItemImage(f.ctx, "series", "poster")
		if err != nil || img == nil {
			t.Fatalf("no poster: %v", err)
		}
		return strings.TrimPrefix(img.SourceURL, h.srv.URL), img.Width
	}
	if src, w := run("/anilist.jpg", "/tmdb.jpg"); src != "/tmdb.jpg" || w != 800 {
		t.Errorf("AniList's 460 px cover and TMDB's 800 px poster: kept %s (%d px), want TMDB's", src, w)
	}
	if src, _ := run("/anilist.jpg", "/tmdb-small.jpg"); src != "/tmdb-small.jpg" {
		t.Errorf("neither reaches the floor: kept %s, want the wider (TMDB's 600 px)", src)
	}
	before := h.times("/tmdb.jpg")
	if src, _ := run("/anilist-big.jpg", "/tmdb.jpg"); src != "/anilist-big.jpg" {
		t.Errorf("AniList's cover is wide enough: kept %s, want it", src)
	}
	if h.times("/tmdb.jpg") != before {
		t.Error("TMDB's poster was fetched although AniList's reached the floor")
	}

	// A title that kept AniList's small cover before the floor: the next refresh gives way.
	f := imageFixture(t, true, h)
	f.al.result = &Result{Provider: "anilist", ID: "1", Title: "Show", ProviderIDs: map[string]string{"anilist": "1"}, Images: map[string]string{"poster": h.url("/anilist.jpg")}}
	f.tmdb.result = &Result{Provider: "tmdb", ID: "2", Title: "Show", ProviderIDs: map[string]string{"tmdb": "2"}}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if img, _ := f.st.GetItemImage(f.ctx, "series", "poster"); img == nil || img.Width != 460 {
		t.Fatalf("with no TMDB poster: %+v, want AniList's", img)
	}
	f.tmdb.result.Images = map[string]string{"poster": h.url("/tmdb.jpg")}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if img, _ := f.st.GetItemImage(f.ctx, "series", "poster"); img == nil || img.Width != 800 {
		t.Errorf("the refresh after: %+v, want TMDB's 800 px poster", img)
	}
	// And it is not fetched again at every refresh after that.
	n := h.times("/tmdb.jpg")
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if h.times("/tmdb.jpg") != n {
		t.Error("the poster kept was fetched again by a refresh")
	}
}

// A provider's address that is gone (404, 403) is passed over for the next picture of
// that kind; any other failure leaves things as they are (the refresh after tries again).
func TestAPictureThatIsGoneGivesWayToTheNext(t *testing.T) {
	h := newPictureHost(t, map[string][]byte{"/second.jpg": jpegSized(t, 640, 360)},
		map[string]int{"/gone.jpg": 404, "/refused.jpg": 403, "/down.jpg": 503})
	f := imageFixture(t, false, h)
	f.svc.fetchImageFrom(f.ctx, "series", "backdrop", []string{h.url("/gone.jpg"), h.url("/refused.jpg"), h.url("/second.jpg")})
	if img, _ := f.st.GetItemImage(f.ctx, "series", "backdrop"); img == nil || img.SourceURL != h.url("/second.jpg") {
		t.Fatalf("after a 404 and a 403: %+v, want the third", img)
	}
	f.svc.fetchImageFrom(f.ctx, "series", "logo", []string{h.url("/down.jpg"), h.url("/second.jpg")})
	if img, _ := f.st.GetItemImage(f.ctx, "series", "logo"); img != nil {
		t.Errorf("a server that is down is not a picture that is gone: %+v", img)
	}

	// TMDB's answer carries the next textless backdrop, the details' own, and the next logo.
	p := NewTMDB("k")
	r := &Result{Images: map[string]string{}}
	p.setImages(r, "/poster.jpg", "/backdrop.jpg", &tmdbImages{
		Backdrops: []tmdbImage{{FilePath: "/b1.jpg"}, {FilePath: "/b-en.jpg", Lang: "en"}, {FilePath: "/b2.jpg", Lang: "xx"}},
		Logos:     []tmdbImage{{FilePath: "/l-en.png", Lang: "en"}, {FilePath: "/l-en2.png", Lang: "en"}, {FilePath: "/l.svg", Lang: "en"}},
	})
	orig := "https://image.tmdb.org/t/p/original"
	if got := r.imageChoices("backdrop"); strings.Join(got, " ") != orig+"/b1.jpg "+orig+"/b2.jpg "+orig+"/backdrop.jpg" {
		t.Errorf("backdrops %q", got)
	}
	if got := r.imageChoices("logo"); len(got) != 2 || !strings.HasSuffix(got[1], "/l-en2.png") {
		t.Errorf("logos %q", got)
	}
}

// A picture is decoded whole before it is kept: a header that reads as a picture's says
// nothing of the rest, and a download cut short was kept, then failed at every resize. A
// download larger than the limit is refused, where it was cut at the limit and kept.
func TestABrokenOrOversizedPictureIsNotKept(t *testing.T) {
	whole := jpegSized(t, 640, 360)
	big := append(jpegSized(t, 64, 64), bytes.Repeat([]byte{0xAB}, maxRemoteArt)...)
	h := newPictureHost(t, map[string][]byte{"/good.jpg": whole, "/cut.jpg": whole[:len(whole)/3], "/big.jpg": big}, nil)
	f := imageFixture(t, false, h)
	f.svc.fetchImage(f.ctx, "series", "backdrop", h.url("/good.jpg"))
	for _, p := range []string{"/cut.jpg", "/big.jpg"} {
		f.svc.fetchImage(f.ctx, "series", "backdrop", h.url(p))
		if img, _ := f.st.GetItemImage(f.ctx, "series", "backdrop"); img == nil || img.SourceURL != h.url("/good.jpg") {
			t.Errorf("%s replaced the picture: %+v", p, img)
		}
	}
	f.svc.fetchImage(f.ctx, "series", "poster", h.url("/cut.jpg"))
	if img, _ := f.st.GetItemImage(f.ctx, "series", "poster"); img != nil {
		t.Errorf("a picture cut short was kept: %+v", img)
	}
}
