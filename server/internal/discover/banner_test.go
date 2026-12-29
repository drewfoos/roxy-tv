package discover

import (
	"context"
	"strings"
	"testing"
	"time"
)

// Discover's title pages draw their backdrop across the window: it came as TMDB's w1280,
// stretched 1.7 times on a wide monitor, and was the best voted however small.
func TestATitlesBackdropIsWholeAndWide(t *testing.T) {
	w := newFilmWorld(t)
	w.tv = `{"id":100,"name":"Show","backdrop_path":"/own.jpg","external_ids":{"tvdb_id":7},"seasons":[{"season_number":1,"episode_count":3}],
		"images":{"backdrops":[{"file_path":"/words.jpg","iso_639_1":"en","width":3840},{"file_path":"/small.jpg","width":1280},{"file_path":"/wide.jpg","iso_639_1":"xx","width":3840}],"logos":[],"posters":[]}}`
	d, err := w.s.Detail(context.Background(), "tv", 100)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasSuffix(d.Backdrop, "/original/wide.jpg") {
		t.Errorf("backdrop %s", d.Backdrop)
	}
	if got := pickBanner([]tmdbArt{{FilePath: "/words.jpg", Lang: "en", Width: 3840}, {FilePath: "/a.svg", Width: 3840}}); got != "" {
		t.Errorf("no textless one: %q", got)
	}
}

// What was kept of a title before keeps its picture's address for days.
func TestAKeptTitlesBackdropIsTheOriginalToo(t *testing.T) {
	w := newFilmWorld(t)
	d := w.s.unpack("tv:1", keptTitle{Detail: &Detail{Item: Item{Backdrop: "https://image.tmdb.org/t/p/w1280/b.jpg"}}}, time.Now())
	if d.Backdrop != "https://image.tmdb.org/t/p/original/b.jpg" {
		t.Errorf("backdrop %s", d.Backdrop)
	}
}
