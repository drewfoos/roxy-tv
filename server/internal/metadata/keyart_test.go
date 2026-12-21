package metadata

import (
	"bytes"
	"image"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Kodi's "keyart" beside the media (a poster with no words on it) is the title's vertical
// banner, "hero", the picture the phone's banners take (Drew 2026-12-21: "on the phone all
// banners should be vertical"). It was not read: a title that carried one was given a
// provider's textless poster, or none (One Pace, known to no provider).
func TestKeyartBesideTheMediaIsTheVerticalBanner(t *testing.T) {
	f := artFixture(t)
	root := f.lib.Root
	own := f.film("own", filepath.Join(root, "Own (2005)", "Own (2005).mkv"))
	writePNG(t, filepath.Join(root, "Own (2005)", "keyart.png"))
	named := f.film("named", filepath.Join(root, "Named (2006)", "Named (2006).mkv"))
	writePNG(t, filepath.Join(root, "Named (2006)", "keyart.jpg"))
	writePNG(t, filepath.Join(root, "Named (2006)", "Named (2006)-keyart.jpg"))
	// Films loose in one folder: a keyart there is the folder's, no film's.
	flat := f.film("flat", filepath.Join(root, "Flat", "Flat One (2003).mkv"))
	writePNG(t, filepath.Join(root, "Flat", "keyart.jpg"))
	mine := f.film("mine", filepath.Join(root, "Flat", "Flat Two (2004).mkv"))
	writePNG(t, filepath.Join(root, "Flat", "Flat Two (2004)-keyart.webp"))

	for _, it := range []*model.Item{own, named, flat, mine} {
		f.svc.overlayLocal(f.ctx, it)
	}
	for id, want := range map[string]string{
		"own":   "keyart.png",
		"named": "Named (2006)-keyart.jpg",
		"flat":  "",
		"mine":  "Flat Two (2004)-keyart.webp",
	} {
		if got := f.pictureOf(id, "hero"); got != want {
			t.Errorf("%s: the vertical banner is %q, want %q", id, got, want)
		}
		// The film's other pictures are not taken from it.
		if got := f.pictureOf(id, "poster"); strings.Contains(got, "keyart") {
			t.Errorf("%s: the keyart was taken as the poster", id)
		}
	}
}

// A series' keyart beside the media is laid before the provider's textless poster, which
// is then never downloaded over it, at the first lookup or at a refresh (META-6's rule for
// every picture beside the media); with the file gone, the provider's takes its place.
func TestKeyartIsNotReplacedByTheProvidersTextlessPoster(t *testing.T) {
	var mu sync.Mutex
	gets := map[string]int{}
	var pic bytes.Buffer
	if err := png.Encode(&pic, image.NewRGBA(image.Rect(0, 0, 800, 1200))); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		gets[r.URL.Path]++
		mu.Unlock()
		w.Header().Set("Content-Type", "image/png")
		_, _ = w.Write(pic.Bytes())
	}))
	defer srv.Close()
	heroGets := func() int {
		mu.Lock()
		defer mu.Unlock()
		return gets["/hero.png"]
	}

	f := artFixture(t)
	f.svc.images = srv.Client()
	show := filepath.Join(f.lib.Root, "Show")
	writeFile(t, filepath.Join(show, "tvshow.nfo"), `<tvshow><title>Show</title><uniqueid type="tmdb">1399</uniqueid></tvshow>`)
	writePNG(t, filepath.Join(show, "KeyArt.PNG"))
	if err := os.MkdirAll(filepath.Join(show, "Season 1"), 0o755); err != nil {
		t.Fatal(err)
	}
	f.nfoEpisode(filepath.Join(show, "Season 1"), "Show - S01E01.mkv", "e1", 1, 1)
	f.tmdb.result = &Result{Provider: "tmdb", Title: "Show", ProviderIDs: map[string]string{"tmdb": "1399"},
		Images: map[string]string{"poster": srv.URL + "/poster.png", "hero": srv.URL + "/hero.png"}}
	f.tmdb.seasons[1] = &Season{Number: 1, Episodes: []EpisodeResult{{Season: 1, Episode: 1, Title: "Pilot"}}}

	for i := 0; i < 3; i++ {
		if err := f.run(i > 0); err != nil {
			t.Fatal(err)
		}
		if got := f.pictureOf("series", "hero"); got != "KeyArt.PNG" {
			t.Fatalf("lookup %d: the vertical banner is %q, want the keyart beside the media", i, got)
		}
	}
	if n := heroGets(); n != 0 {
		t.Errorf("the provider's textless poster was downloaded %d times over the keyart beside the media", n)
	}
	// The poster is still the provider's: the keyart is not a poster.
	if got := f.pictureOf("series", "poster"); got != "poster.png" {
		t.Errorf("the poster is %q, want the provider's", got)
	}

	if err := os.Remove(filepath.Join(show, "KeyArt.PNG")); err != nil {
		t.Fatal(err)
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if got := f.pictureOf("series", "hero"); got != "hero.png" {
		t.Errorf("with no keyart beside the media the vertical banner is %q, want the provider's", got)
	}
}
