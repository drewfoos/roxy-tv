package metadata

import (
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
