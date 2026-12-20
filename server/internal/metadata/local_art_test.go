package metadata

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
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
