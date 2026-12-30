package api

import (
	"fmt"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

type mixesAnswer struct {
	Mixes []musicMixInfo `json:"mixes"`
}

// The mixes are the profile's own, and the tile and the page behind it are the same songs.
func TestMusicMixes(t *testing.T) {
	w := newMusicWorld(t)
	for a := 0; a < 4; a++ {
		for n := 0; n < 4; n++ {
			w.song(fmt.Sprintf("A%d/S%d-%d.mp3", a, a, n), smallPNG(t), "title", fmt.Sprintf("S%d-%d", a, n), "artist", fmt.Sprintf("Artist %d", a), "date", "2012", "genre", "R&B; Synth Pop", "__duration", "100")
		}
	}
	if rec := w.do("POST", "/v1/music/folders", w.adminTok, map[string]string{"path": w.root}); rec.Code != 201 {
		t.Fatalf("adding the folder: %d %s", rec.Code, rec.Body.String())
	}
	w.scanned()

	var got mixesAnswer
	w.get("/v1/music/mixes", w.aliceTok, 200, &got)
	if len(got.Mixes) == 0 {
		t.Fatal("no mixes")
	}
	kinds := map[string]int{}
	for _, m := range got.Mixes {
		kinds[m.Kind]++
		if m.Name == "" || m.Note == "" || len(m.Art) == 0 || len(m.Art) > mixCovers {
			t.Errorf("a mix a tile cannot show: %+v", m)
		}
		var page struct {
			Mix    musicMixInfo       `json:"mix"`
			Tracks []model.MusicTrack `json:"tracks"`
		}
		w.get("/v1/music/mixes/"+strings.ReplaceAll(m.ID, "/", "%2F"), w.aliceTok, 200, &page)
		if page.Mix.ID != m.ID || page.Mix.Name != m.Name || len(page.Tracks) != m.TrackCount {
			t.Errorf("%s: the page is %q with %d songs, the tile said %q with %d", m.ID, page.Mix.Name, len(page.Tracks), m.Name, m.TrackCount)
		}
	}
	if kinds["artist"] == 0 || kinds["genre"] != 2 || kinds["decade"] != 1 || kinds["repeat"] != 0 {
		t.Errorf("the kinds of mix are %v", kinds)
	}
	w.get("/v1/music/mixes/nothing", w.aliceTok, 404, nil)
}

// A library too small for one has none, said as an empty list.
func TestNoMixesInASmallLibrary(t *testing.T) {
	w := browseWorld(t)
	rec := w.do("GET", "/v1/music/mixes", w.aliceTok, nil)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"mixes":[]`) {
		t.Errorf("%d %s", rec.Code, rec.Body.String())
	}
}

// A genre names a few of its songs' pictures; one whose songs have none names none.
func TestMusicGenresHavePictures(t *testing.T) {
	w := browseWorld(t)
	var out struct {
		Genres []model.MusicGenre `json:"genres"`
	}
	w.get("/v1/music/genres", w.aliceTok, 200, &out)
	art := map[string]int{}
	for _, g := range out.Genres {
		art[g.Name] = len(g.Art)
	}
	if art["Rock"] != 1 || art["Indie"] != 1 || art["Pop"] != 0 {
		t.Errorf("pictures by genre: %v", art)
	}
}
