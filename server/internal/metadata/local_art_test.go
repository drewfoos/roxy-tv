package metadata

import (
	"bytes"
	"fmt"
	"image"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// artFixture is a service fixture whose pictures are kept (an images folder of its own).
func artFixture(t *testing.T) *svcFixture {
	t.Helper()
	f := newFixture(t, false)
	data := t.TempDir()
	safefs.Init(data)
	f.svc.cfg = &config.Config{DataDir: data}
	return f
}

// film adds a film item backed by the file at path (made, with its folder).
func (f *svcFixture) film(id, path string) *model.Item {
	f.t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		f.t.Fatal(err)
	}
	writeFile(f.t, path, "x")
	it := &model.Item{ID: id, GUID: "g:" + id, LibraryID: f.lib.ID, Type: model.TypeMovie, Title: id}
	f.upsert(it)
	if err := f.st.ReplaceSource(f.ctx, &model.MediaSource{ID: "s-" + id, ItemID: id, IsPrimary: true, Parts: []model.MediaPart{{ID: "p-" + id, Path: path}}}, "{}"); err != nil {
		f.t.Fatal(err)
	}
	return it
}

// pictureOf is the file name of the picture an item has of a kind ("" for none).
func (f *svcFixture) pictureOf(id, typ string) string {
	f.t.Helper()
	img, err := f.st.GetItemImage(f.ctx, id, typ)
	if err != nil {
		f.t.Fatal(err)
	}
	if img == nil {
		return ""
	}
	src := strings.TrimPrefix(img.SourceURL, "file://")
	if i := strings.LastIndex(src, "#"); i > 0 {
		src = src[:i]
	}
	return filepath.Base(src)
}

// A film's poster named as its file, "Film (2010).jpg" (Plex's first form, the only one
// a film loose among others has; Jellyfin's; Kodi's "Film (2010).tbn"), is its poster
// (interop audit 2026-12-20, META-1). It was not read: such films had no poster at all.
func TestAPosterNamedAsTheFilmIsItsPoster(t *testing.T) {
	f := artFixture(t)
	root := f.lib.Root
	own := f.film("own", filepath.Join(root, "Own (2005)", "Own (2005).mkv"))
	writePNG(t, filepath.Join(root, "Own (2005)", "Own (2005).jpg"))
	tbn := f.film("tbn", filepath.Join(root, "Kodi (2001)", "Kodi (2001).mkv"))
	writePNG(t, filepath.Join(root, "Kodi (2001)", "Kodi (2001).tbn"))
	wins := f.film("wins", filepath.Join(root, "Wins (2002)", "Wins (2002).mkv"))
	writePNG(t, filepath.Join(root, "Wins (2002)", "Wins (2002).jpg"))
	writePNG(t, filepath.Join(root, "Wins (2002)", "Wins (2002)-poster.jpg"))
	writePNG(t, filepath.Join(root, "Wins (2002)", "poster.jpg"))
	// Plex's flat layout: films loose in one folder, each with its picture.
	flat := f.film("flat", filepath.Join(root, "Flat", "Flat One (2003).mkv"))
	writePNG(t, filepath.Join(root, "Flat", "Flat One (2003).jpg"))
	other := f.film("other", filepath.Join(root, "Flat", "Flat Two (2004).mkv"))
	writePNG(t, filepath.Join(root, "Flat", "poster.jpg")) // the folder's, no film's

	for _, it := range []*model.Item{own, tbn, wins, flat, other} {
		f.svc.overlayLocal(f.ctx, it)
	}
	for id, want := range map[string]string{
		"own":   "Own (2005).jpg",
		"tbn":   "Kodi (2001).tbn",
		"wins":  "Wins (2002)-poster.jpg",
		"flat":  "Flat One (2003).jpg",
		"other": "",
	} {
		if got := f.pictureOf(id, "poster"); got != want {
			t.Errorf("%s: the poster is %q, want %q", id, got, want)
		}
	}
}

// A season's poster inside the folder that holds its episodes, whatever the folder is called
// (Jellyfin reads poster/folder/cover/default there; Plex wants "Season01.jpg" there, and
// "season-specials-poster" in the specials' folder), is that season's poster (interop audit
// 2026-12-20, META-5). Only folders named exactly "Season NN", "Season N" or "Specials" were
// looked into, for poster/folder/cover. A poster in the show folder still wins; a folder
// holding episodes of two seasons, a season whose episodes lie in two folders, and the
// show folder itself give no season its poster.
func TestSeasonPostersInFoldersOfAnyName(t *testing.T) {
	f := artFixture(t)
	show := filepath.Join(f.lib.Root, "Odd Seasons (2013)")
	in := func(folder, name, id string, season, episode int) string {
		t.Helper()
		dir := filepath.Join(show, folder)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		return f.nfoEpisode(dir, name, id, season, episode)
	}
	in("S01", "Odd S01E01.mkv", "e1", 1, 1)
	writePNG(t, filepath.Join(show, "S01", "poster.jpg"))
	in("season 2", "Odd S02E01.mkv", "e2", 2, 1)
	writePNG(t, filepath.Join(show, "season 2", "poster.jpg"))
	in("Season 03 (2015)", "Odd S03E01.mkv", "e3", 3, 1)
	writePNG(t, filepath.Join(show, "Season 03 (2015)", "folder.jpg"))
	in("Season 04", "Odd S04E01.mkv", "e4", 4, 1)
	writePNG(t, filepath.Join(show, "Season 04", "Season04.jpg"))
	in("Extras of Five", "Odd S05E01.mkv", "e5", 5, 1) // the show folder's wins
	writePNG(t, filepath.Join(show, "Extras of Five", "poster.jpg"))
	writePNG(t, filepath.Join(show, "season05-poster.jpg"))
	in("Specials", "Odd S00E01.mkv", "e0", 0, 1)
	writePNG(t, filepath.Join(show, "Specials", "season-specials-poster.jpg"))
	in("Mixed", "Odd S06E01.mkv", "e6", 6, 1) // a folder of two seasons: no season's
	in("Mixed", "Odd S07E01.mkv", "e7", 7, 1)
	writePNG(t, filepath.Join(show, "Mixed", "poster.jpg"))
	in("Eight A", "Odd S08E01.mkv", "e8a", 8, 1) // a season in two folders: neither
	in("Eight B", "Odd S08E02.mkv", "e8b", 8, 2)
	writePNG(t, filepath.Join(show, "Eight A", "poster.jpg"))
	writePNG(t, filepath.Join(show, "Eight B", "cover.jpg"))
	in("", "Odd S09E01.mkv", "e9", 9, 1) // in the show folder itself
	writePNG(t, filepath.Join(show, "poster.jpg"))

	f.svc.overlayLocal(f.ctx, f.series)
	for n, want := range map[int]string{1: "S01/poster.jpg", 2: "season 2/poster.jpg", 3: "Season 03 (2015)/folder.jpg",
		4: "Season 04/Season04.jpg", 5: "season05-poster.jpg", 0: "Specials/season-specials-poster.jpg", 6: "", 7: "", 8: "", 9: ""} {
		got := ""
		if se, _ := f.st.GetItemByGUID(f.ctx, fmt.Sprintf("%s:season:%d", f.series.GUID, n)); se != nil {
			if img, _ := f.st.GetItemImage(f.ctx, se.ID, "poster"); img != nil {
				src := strings.TrimPrefix(img.SourceURL[:strings.LastIndex(img.SourceURL, "#")], "file://")
				got, _ = filepath.Rel(show, src)
			}
		}
		if got != want {
			t.Errorf("season %d: the poster is %q, want %q", n, got, want)
		}
	}
}

// One Pace's shape, as in the library this server runs on: each arc's folder has a
// season.nfo and a poster.png, and one arc's season.nfo names no season, so its episodes
// stay in the season the scanner gave them, beside another arc's. Each season keeps the
// poster of the folder its season.nfo is in; the folder the two share gives none.
func TestSeasonNFOPostersStayWithTheirFolders(t *testing.T) {
	f := artFixture(t)
	show := filepath.Join(f.lib.Root, "One Pace")
	writeFile(t, filepath.Join(show, "tvshow.nfo"), `<tvshow><lockdata>true</lockdata><title>One Pace</title></tvshow>`)
	arc := func(folder string, number string, eps ...[3]string) {
		t.Helper()
		dir := filepath.Join(show, folder)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		writeFile(t, filepath.Join(dir, "season.nfo"), `<season><title>`+folder+`</title>`+number+`</season>`)
		writePNG(t, filepath.Join(dir, "poster.png"))
		for _, e := range eps {
			var sn, en int
			fmt.Sscan(e[1], &sn)
			fmt.Sscan(e[2], &en)
			f.nfoEpisode(dir, e[0], e[0], sn, en)
		}
	}
	arc("[One Pace][1-7] Romance Dawn", "<seasonnumber>1</seasonnumber>", [3]string{"Romance Dawn 01.mp4", "1", "1"})
	arc("[One Pace][8-21] Orange Town", "<seasonnumber>2</seasonnumber>", [3]string{"Orange Town 01.mp4", "1", "2"})
	arc("[One Pace][375-430] Enies Lobby", "", [3]string{"Enies Lobby 01.mp4", "1", "3"})

	it, _ := f.st.GetItem(f.ctx, f.series.ID)
	if handled, err := f.svc.applyLocal(f.ctx, it); err != nil || !handled {
		t.Fatalf("applyLocal: %v %v", handled, err)
	}
	for n, want := range map[int]string{1: "[One Pace][1-7] Romance Dawn/poster.png", 2: "[One Pace][8-21] Orange Town/poster.png"} {
		got := ""
		if se, _ := f.st.GetItemByGUID(f.ctx, fmt.Sprintf("%s:season:%d", f.series.GUID, n)); se != nil {
			if img, _ := f.st.GetItemImage(f.ctx, se.ID, "poster"); img != nil {
				src := strings.TrimPrefix(img.SourceURL[:strings.LastIndex(img.SourceURL, "#")], "file://")
				got, _ = filepath.Rel(show, src)
			}
		}
		if got != want {
			t.Errorf("season %d: the poster is %q, want %q", n, got, want)
		}
	}
}

// A title matched to a provider whose pictures lie beside its media keeps them at every
// refresh, and the provider's are not downloaded (interop audit 2026-12-20, META-6). Each
// refresh downloaded the provider's poster over the local one, served it for a moment,
// dropped the resized copies, then read the local file back over it: a new picture tag
// every time, and clients fetched it again. The same for a season's poster and an
// episode's thumb beside the media (held back from the second refresh on). A picture
// beside the media that is gone gives way to the provider's again.
func TestALocalPosterIsNotReplacedByTheProvidersAtARefresh(t *testing.T) {
	var gets atomic.Int32
	var pic bytes.Buffer
	if err := png.Encode(&pic, image.NewRGBA(image.Rect(0, 0, 800, 1200))); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gets.Add(1)
		w.Header().Set("Content-Type", "image/png")
		_, _ = w.Write(pic.Bytes())
	}))
	defer srv.Close()

	f := artFixture(t)
	f.svc.images = srv.Client()
	show := filepath.Join(f.lib.Root, "Show")
	writeFile(t, filepath.Join(show, "tvshow.nfo"), `<tvshow><title>Show</title><uniqueid type="tmdb">1399</uniqueid></tvshow>`)
	writePNG(t, filepath.Join(show, "poster.png"))
	writePNG(t, filepath.Join(show, "season01-poster.png"))
	if err := os.MkdirAll(filepath.Join(show, "Season 1"), 0o755); err != nil {
		t.Fatal(err)
	}
	f.nfoEpisode(filepath.Join(show, "Season 1"), "Show - S01E01.mkv", "e1", 1, 1)
	writePNG(t, filepath.Join(show, "Season 1", "Show - S01E01-thumb.png"))
	f.tmdb.result = &Result{Provider: "tmdb", Title: "Show", ProviderIDs: map[string]string{"tmdb": "1399"},
		Images: map[string]string{"poster": srv.URL + "/poster.png"}}
	f.tmdb.seasons[1] = &Season{Number: 1, Poster: srv.URL + "/season1.png", Episodes: []EpisodeResult{{Season: 1, Episode: 1, Title: "Pilot", Thumb: srv.URL + "/e1.png"}}}

	local := func(id, typ string) string {
		t.Helper()
		img, err := f.st.GetItemImage(f.ctx, id, typ)
		if err != nil || img == nil {
			t.Fatalf("%s %s: no picture (%v)", id, typ, err)
		}
		if !strings.HasPrefix(img.SourceURL, "file://") {
			t.Fatalf("%s %s: the provider's picture %q, not the one beside the media", id, typ, img.SourceURL)
		}
		return img.SourceURL
	}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	if n := gets.Load(); n > 2 {
		t.Errorf("the first lookup downloaded %d provider pictures; the series' poster beside the media is laid first (at most the season's and the episode's, once)", n)
	}
	first := gets.Load()
	poster, season, thumb := local("series", "poster"), local("season1", "poster"), local("e1", "thumb")
	// A resized copy of each, as a client's asking makes them.
	resized := []string{filepath.Join(f.svc.cfg.ImagesDir(), "series", "poster.w300.jpg"), filepath.Join(f.svc.cfg.ImagesDir(), "season1", "poster.w300.jpg"), filepath.Join(f.svc.cfg.ImagesDir(), "e1", "thumb.w300.jpg")}
	for _, p := range resized {
		writeFile(t, p, "resized")
	}
	for i := 0; i < 2; i++ {
		if err := f.run(true); err != nil {
			t.Fatal(err)
		}
	}
	if n := gets.Load() - first; n != 0 {
		t.Errorf("two refreshes downloaded %d provider pictures over the ones beside the media", n)
	}
	if local("series", "poster") != poster || local("season1", "poster") != season || local("e1", "thumb") != thumb {
		t.Error("a picture beside the media was taken again")
	}
	for _, p := range resized {
		if _, err := os.Stat(p); err != nil {
			t.Errorf("a resized copy was dropped: %v", err)
		}
	}

	// The series' poster beside the media is gone: the provider's takes its place.
	if err := os.Remove(filepath.Join(show, "poster.png")); err != nil {
		t.Fatal(err)
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	if img, _ := f.st.GetItemImage(f.ctx, "series", "poster"); img == nil || img.SourceURL != srv.URL+"/poster.png" {
		t.Errorf("with no poster beside the media the series' poster is %+v, want the provider's", img)
	}
	if local("season1", "poster") != season || local("e1", "thumb") != thumb {
		t.Error("the season's or the episode's picture beside the media was replaced")
	}
}
