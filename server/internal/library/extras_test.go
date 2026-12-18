package library

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

func TestExtraOf(t *testing.T) {
	cases := []struct {
		rel, kind, owner, base string
		ok                     bool
	}{
		{"Film (2020)/Film (2020)-trailer.mkv", "trailer", "Film (2020)", "Film (2020)", true},
		{"Film (2020)/Film (2020)-featurette2.mkv", "featurette", "Film (2020)", "Film (2020)", true},
		{"Film (2020)/Film (2020)-deletedscene.mkv", "deleted", "Film (2020)", "Film (2020)", true},
		{"Film (2020)/Film (2020).trailer.mkv", "trailer", "Film (2020)", "Film (2020)", true},
		{"Film (2020)/Film (2020)_trailer2.mkv", "trailer", "Film (2020)", "Film (2020)", true},
		{"Show/Season 01/Show - S01E01-deleted.mkv", "deleted", "Show/Season 01", "Show - S01E01", true},
		// Kinds other than trailer only after a dash, as Jellyfin reads them: after a dot or
		// underscore they are titles (these were all taken for extras, found by an audit).
		{"MASH/Season 4/M.A.S.H.S04E24.The.Interview.mkv", "", "", "", false},
		{"Show/Season 1/Show.S01E05.The.Other.mkv", "", "", "", false},
		{"Show/Season 1/Show_-_S01E03_-_The_Short.mkv", "", "", "", false},
		{"Show/Season 2/Show.S02E01.Theme.mkv", "", "", "", false},
		{"The Other (1972)/The.Other.1972.mkv", "", "", "", false},
		{"Film (2020)/Film (2020).featurette2.mkv", "", "", "", false},
		{"Film (2020)/Trailers/Teaser.mkv", "trailer", "Film (2020)", "", true},
		{"Film (2020)/Behind The Scenes/Making of.mkv", "behindthescenes", "Film (2020)", "", true},
		{"Show/Season 01/Extras/Clean OP.mkv", "extra", "Show/Season 01", "", true},
		{"Show/Featurettes/Interview.mkv", "featurette", "Show", "", true},
		{"Film (2020)/Film (2020).mkv", "", "", "", false},
		{"Trailers/Thing.mkv", "", "", "", false},                       // a folder at the root is a title
		{"Film (2020)/trailer.mkv", "trailer", "Film (2020)", "", true}, // a trailer named only so (it was a film called "trailer")
		{"Show/Season 01/Show - S01E01 - The Interview.mkv", "", "", "", false},
		{"Scenes From a Marriage (1973)/Scenes From a Marriage (1973).mkv", "", "", "", false},
	}
	for _, c := range cases {
		kind, owner, base, ok := ExtraOf(c.rel)
		if kind != c.kind || owner != c.owner || base != c.base || ok != c.ok {
			t.Errorf("%s: %q %q %q %v", c.rel, kind, owner, base, ok)
		}
	}
}

// Trailers and samples named in the other common ways: "trailer.mkv" and "trailer2.mkv"
// became films called "trailer" (and made their film's folder "not one film"), "Film
// (2020) - trailer.mkv" a version of the film (a 2160p trailer the version that played),
// and "sample1.mkv" a film. Jellyfin's cases (ExtraTests): the kind word alone with its
// number, or after " - "; never a word inside a title.
func TestTrailersAndSamplesNamedOtherWays(t *testing.T) {
	for rel, want := range map[string][3]string{
		"Film (2020)/trailer.mkv":               {"trailer", "Film (2020)", ""},
		"Film (2020)/Trailer2.mkv":              {"trailer", "Film (2020)", ""},
		"Film (2020)/Film (2020) - trailer.mkv": {"trailer", "Film (2020)", "Film (2020)"},
		"300 (2006)/300 - trailer.mp4":          {"trailer", "300 (2006)", "300"},
		"300 (2006)/300 - Trailer 2.mp4":        {"trailer", "300 (2006)", "300"},
		"Show/Season 01/trailer.mkv":            {"trailer", "Show/Season 01", ""},
	} {
		kind, owner, base, ok := ExtraOf(rel)
		if !ok || [3]string{kind, owner, base} != want {
			t.Errorf("%s: %q %q %q %v, want %q", rel, kind, owner, base, ok, want)
		}
	}
	for _, rel := range []string{
		"I Live In A Trailer (2020)/I Live In A Trailer (2020).mp4",
		"Stuff/stuff trailerthings.mkv",
		"Trailer Park (2020)/Trailer Park (2020).mkv",
		"Show/Season 00/Show - S00E01 - Trailer.mkv", // a special a show's guide calls "Trailer"
		"Show/Season 01/[Grp] Show - 05 - Trailer.mkv",
		"The Trailer (2021)/The Trailer (2021).mkv",
	} {
		if kind, _, _, ok := ExtraOf(rel); ok {
			t.Errorf("%s taken for an extra (%s)", rel, kind)
		}
	}
	if got := extraTitle("Trailer2.mkv", "trailer"); got != "Trailer 2" {
		t.Errorf("title %q", got)
	}
	if got := extraTitle("Film (2020) - trailer.mkv", "trailer"); got != "Trailer" {
		t.Errorf("title %q", got)
	}
	for _, name := range []string{"sample1.mkv", "Sample2.mkv", "Film - sample.mkv", "Film-sample3.mkv", "minta2.avi", "Film_minta.mkv"} {
		if SkipFileReason(name) == "" {
			t.Errorf("%q should be skipped", name)
		}
	}
	for _, name := range []string{"The DNA Sample.mp4", "Shomin Sample - S01E01.mkv", "Samples of Life - 01.mkv", "Sample Size 3.mkv", "Show - S01E05 - Sample.mkv"} {
		if r := SkipFileReason(name); r != "" {
			t.Errorf("%q should be scanned, got %q", name, r)
		}
	}
	// What it was about: the trailer beside a film is not a version of it, and its folder
	// is still the film's.
	root := t.TempDir()
	touch(t, root, "Film (2020)/Film (2020).mkv", "Film (2020)/trailer.mkv", "Film (2020)/Film (2020) - trailer.mkv", "Film (2020)/sample1.mkv")
	if one, err := folderHoldsOneFilm(filepath.Join(root, "Film (2020)")); err != nil || !one {
		t.Errorf("a film with its trailers is one film: %v %v", one, err)
	}
}

// A film's trailer (suffix) and a featurette (folder) are extras of the film, not a
// second version of it (the trailer used to be taken for one) and not titles of their
// own; the film keeps one version.
func TestScanMakesExtras(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindMovies)
	film := filepath.Join(root, "Film (2020)", "Film (2020).mkv")
	writeSized(t, film, 1000)
	writeSized(t, filepath.Join(root, "Film (2020)", "Film (2020)-trailer.mkv"), 100)
	writeSized(t, filepath.Join(root, "Film (2020)", "Featurettes", "Making Of.mkv"), 200)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	f := itemAt(t, st, film)
	src, err := st.SourcesForItem(ctx, f.ID)
	if err != nil {
		t.Fatal(err)
	}
	if len(src) != 1 {
		t.Fatalf("the film has %d versions, want 1", len(src))
	}
	extras, err := st.Extras(ctx, f.ID)
	if err != nil {
		t.Fatal(err)
	}
	kinds := map[string]string{}
	for _, e := range extras {
		kinds[e.Title] = e.ExtraType
	}
	if len(extras) != 2 || kinds["Trailer"] != "trailer" || kinds["Making Of"] != "featurette" {
		t.Fatalf("extras: %v", kinds)
	}
	items, _, err := st.ListItems(ctx, store.ItemQuery{LibraryID: lib.ID})
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 1 {
		t.Fatalf("library lists %d items, want only the film", len(items))
	}
	// A second scan leaves them alone.
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if again, _ := st.Extras(ctx, f.ID); len(again) != 2 {
		t.Fatalf("after a rescan: %d extras", len(again))
	}
}

func TestVersionLabel(t *testing.T) {
	video := func(h int) []model.MediaStream {
		if h == 0 {
			return nil
		}
		return []model.MediaStream{{Type: model.StreamVideo, Width: h * 16 / 9, Height: h * 802 / 1080}} // scope: 1920x802
	}
	for _, c := range []struct {
		path, want string
		h          int
	}{
		{"/m/Film (2020)/Film (2020) - 2160p.mkv", "2160p", 2160},
		{"/m/Film (2020)/Film (2020) - Director's Cut.mkv", "Director's Cut", 1080},
		{"/m/Film (2020)/Film (2020).mkv", "1080p", 1080},
		{"/m/Film (2020)/film.mkv", "720p", 720},
		{"/m/Film (2020)/film.mkv", "", 0},
	} {
		if got := versionLabel(c.path, video(c.h)); got != c.want {
			t.Errorf("%s: %q, want %q", c.path, got, c.want)
		}
	}
}
