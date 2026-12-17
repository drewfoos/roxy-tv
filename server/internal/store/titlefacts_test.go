package store

import (
	"context"
	"path/filepath"
	"reflect"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A list's titles' languages and episode counts are worked out once and kept (they were
// most of what Browse cost), and every change to what they are read from shows at once:
// a file's streams replaced, a file removed, an episode added.
func TestTitleFactsAreKeptUntilWhatTheyAreReadFromChanges(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	ctx := context.Background()
	lib := &model.Library{Name: "Anime", Kind: "series", Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	p := func(v string) *string { return &v }
	up := func(it *model.Item) {
		t.Helper()
		it.GUID, it.LibraryID, it.Title = "g:"+it.ID, lib.ID, it.ID
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	file := func(item string, langs ...string) {
		t.Helper()
		src := &model.MediaSource{ID: "src-" + item, ItemID: item, IsPrimary: true, Parts: []model.MediaPart{{ID: "part-" + item, Path: "/m/" + item + ".mkv"}}}
		for i, l := range langs {
			src.Streams = append(src.Streams, model.MediaStream{SourceID: src.ID, Index: i, Type: model.StreamAudio, Codec: "aac", Language: l})
		}
		if err := s.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	for _, it := range []*model.Item{
		{ID: "show", Type: model.TypeSeries}, {ID: "season", Type: model.TypeSeason, ParentID: p("show")},
		{ID: "ep1", Type: model.TypeEpisode, ParentID: p("season")}, {ID: "ep2", Type: model.TypeEpisode, ParentID: p("season")},
		{ID: "film", Type: model.TypeMovie}, {ID: "silent", Type: model.TypeMovie}, {ID: "empty", Type: model.TypeSeries},
	} {
		up(it)
	}
	file("ep1", "jpn")
	file("ep2", "jpn", "eng")
	file("film", "eng")
	titles, series := []string{"show", "film", "silent", "empty"}, []string{"show", "empty"}
	read := func(what string, langs map[string][]string, eps map[string]int) {
		t.Helper()
		got, err := s.TitleFactsFor(ctx, titles, series)
		if err != nil {
			t.Fatal(err)
		}
		if !reflect.DeepEqual(got.Languages, langs) || !reflect.DeepEqual(got.Episodes, eps) {
			t.Fatalf("%s: languages %v, episodes %v; want %v, %v", what, got.Languages, got.Episodes, langs, eps)
		}
	}
	read("first read", map[string][]string{"show": {"eng", "jpn"}, "film": {"eng"}}, map[string]int{"show": 2})
	before := s.Statements()
	read("read again", map[string][]string{"show": {"eng", "jpn"}, "film": {"eng"}}, map[string]int{"show": 2})
	if n := s.Statements() - before; n != 1 {
		t.Errorf("reading the same titles again cost %d statements, want 1 (the count of changes)", n)
	}
	file("ep2", "jpn", "spa") // re-downloaded with another dub
	read("a file's streams replaced", map[string][]string{"show": {"jpn", "spa"}, "film": {"eng"}}, map[string]int{"show": 2})
	if err := s.DeleteSource(ctx, "src-film"); err != nil {
		t.Fatal(err)
	}
	read("a file removed", map[string][]string{"show": {"jpn", "spa"}}, map[string]int{"show": 2})
	up(&model.Item{ID: "ep3", Type: model.TypeEpisode, ParentID: p("season")})
	read("an episode added", map[string][]string{"show": {"jpn", "spa"}}, map[string]int{"show": 3})
	// The kept facts are answers of their own: changing one does not change the next read.
	got, _ := s.TitleFactsFor(ctx, titles, series)
	got.Languages["show"][0] = "xxx"
	read("after a caller changed its copy", map[string][]string{"show": {"jpn", "spa"}}, map[string]int{"show": 3})
}
