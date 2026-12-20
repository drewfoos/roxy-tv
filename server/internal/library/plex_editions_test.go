package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Plex's editions in its two layouts, flat in the library's folder or a folder an edition
// ("Blade Runner (1982) {edition-Final Cut}.mkv", "Alien (1979) {edition-Director's Cut}/
// …"), with and without an id: one film, each edition a version named by its edition. Flat
// or in folders of their own they were films of their own with the same name and no
// edition shown; with an id, versions all labelled by their height.
func TestPlexEditionsAreVersionsOfOneFilm(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	l := New(st, nil, nil)
	streams := []model.MediaStream{{Type: model.StreamVideo, Width: 1920, Height: 1080}}
	for _, film := range []map[string]string{
		{ // flat, Plex's own example
			"Blade Runner (1982).mp4":                          "1080p",
			"Blade Runner (1982) {edition-Director's Cut}.mp4": "Director's Cut",
			"Blade Runner (1982) {edition-Final Cut}.mkv":      "Final Cut",
		},
		{ // a folder an edition, as Plex recommends
			"Alien (1979)/Alien (1979).mkv": "1080p",
			"Alien (1979) {edition-Director's Cut}/Alien (1979) {edition-Director's Cut}.mkv": "Director's Cut",
		},
		{ // flat, with an id
			"Heat (1995) {tmdb-949}.mkv":                    "1080p",
			"Heat (1995) {tmdb-949} {edition-Extended}.mkv": "Extended",
		},
		{ // folders, with an id
			"Aliens (1986) {imdb-tt0090605}/Aliens (1986) {imdb-tt0090605}.mkv":                                                     "1080p",
			"Aliens (1986) {imdb-tt0090605} {edition-Special Edition}/Aliens (1986) {imdb-tt0090605} {edition-Special Edition}.mkv": "Special Edition",
		},
		{ // editions only
			"Brazil (1985) {edition-Director's Cut}.mkv": "Director's Cut",
			"Brazil (1985) {edition-Theatrical}.mkv":     "Theatrical",
		},
	} {
		for rel := range film {
			touch(t, lib.Root, rel)
		}
		ids := map[string]bool{}
		for rel, label := range film {
			p := filepath.Join(lib.Root, filepath.FromSlash(rel))
			it, err := l.resolveItem(ctx, *lib, p)
			if err != nil {
				t.Fatal(err)
			}
			ids[it.ID] = true
			if got := versionLabel(p, streams); got != label {
				t.Errorf("%s: labelled %q, want %q", rel, got, label)
			}
		}
		if len(ids) != 1 {
			t.Errorf("%v: %d films, want one", film, len(ids))
		}
	}
	// Films of their own still: another film of a similar name, and the same name in
	// another year.
	touch(t, lib.Root, "Blade Runner 2049 (2017).mkv", "Alien (2079) {edition-Final Cut}/Alien (2079) {edition-Final Cut}.mkv")
	a, _ := l.resolveItem(ctx, *lib, filepath.Join(lib.Root, "Blade Runner (1982).mp4"))
	b, _ := l.resolveItem(ctx, *lib, filepath.Join(lib.Root, "Blade Runner 2049 (2017).mkv"))
	c, _ := l.resolveItem(ctx, *lib, filepath.Join(lib.Root, "Alien (1979)", "Alien (1979).mkv"))
	d, _ := l.resolveItem(ctx, *lib, filepath.Join(lib.Root, "Alien (2079) {edition-Final Cut}", "Alien (2079) {edition-Final Cut}.mkv"))
	if a.ID == b.ID || c.ID == d.ID {
		t.Errorf("two films made one: %s %s, %s %s", a.GUID, b.GUID, c.GUID, d.GUID)
	}
}

// An edition already in the library as a film of its own (an older release's reading)
// keeps its item and its history: what is new is grouped, nothing stored moves.
func TestAStoredEditionKeepsItsFilm(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	l := New(st, nil, nil)
	for _, rel := range []string{"Blade Runner (1982) {edition-Final Cut}.mkv", "Alien (1979) {edition-Director's Cut}/Alien (1979) {edition-Director's Cut}.mkv"} {
		touch(t, lib.Root, rel)
		p := filepath.Join(lib.Root, filepath.FromSlash(rel))
		dir := filepath.ToSlash(filepath.Dir(rel))
		if dir == "." {
			dir = rel
		}
		old := &model.Item{ID: "old " + rel, GUID: guidFor(nil, "movie", lib.Root, dir), LibraryID: lib.ID, Type: model.TypeMovie, Title: "old"}
		if err := st.UpsertItem(ctx, old); err != nil {
			t.Fatal(err)
		}
		fi, _ := os.Stat(p)
		if err := st.ReplaceSource(ctx, &model.MediaSource{ID: stableID("source", p), ItemID: old.ID, IsPrimary: true, Size: fi.Size(),
			Parts: []model.MediaPart{{ID: stableID("part", p), Path: p, Size: fi.Size(), ModTime: fi.ModTime().UTC()}}}, "{}"); err != nil {
			t.Fatal(err)
		}
		it, err := l.resolveItem(ctx, *lib, p)
		if err != nil {
			t.Fatal(err)
		}
		if it.ID != old.ID {
			t.Errorf("%s: moved from its item to %s", rel, it.GUID)
		}
	}
}
