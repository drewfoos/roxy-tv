package store

import (
	"reflect"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A source's chapters are kept with it (a new read of the file replaces them), read for
// the sources asked about only, and written for a file read before they were kept only
// while that read is still the one on record.
func TestChaptersAreKeptWithTheirSource(t *testing.T) {
	s, lib, ctx := openTest(t)
	for _, id := range []string{"a", "b"} {
		if err := s.UpsertItem(ctx, &model.Item{ID: "i" + id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
	}
	put := func(id string, chapters ...model.Chapter) {
		t.Helper()
		src := &model.MediaSource{ID: id, ItemID: "i" + id, IsPrimary: true, DurationMs: 600_000,
			Parts: []model.MediaPart{{ID: "p-" + id, Path: "/m/" + id + ".mkv"}}, Chapters: chapters}
		if err := s.ReplaceSource(ctx, src, ""); err != nil {
			t.Fatal(err)
		}
	}
	read := func(ids ...string) map[string][]model.Chapter {
		t.Helper()
		var srcs []model.MediaSource
		for _, id := range ids {
			srcs = append(srcs, model.MediaSource{ID: id, Chapters: []model.Chapter{{Title: "left over"}}})
		}
		if err := s.AddChapters(ctx, srcs); err != nil {
			t.Fatal(err)
		}
		out := map[string][]model.Chapter{}
		for _, src := range srcs {
			out[src.ID] = src.Chapters
		}
		return out
	}
	aChapters := []model.Chapter{{StartMs: 0, Title: "Opening"}, {StartMs: 90_000, Title: "本編"}, {StartMs: 500_000, Title: ""}}
	put("a", aChapters...)
	put("b", model.Chapter{StartMs: 0, Title: "One"}, model.Chapter{StartMs: 1000, Title: "Two"})
	got := read("a", "b", "nobody")
	if !reflect.DeepEqual(got["a"], aChapters) || len(got["b"]) != 2 || got["nobody"] != nil {
		t.Fatalf("chapters read: %+v", got)
	}

	// A new read of the file keeps what it read, and nothing of the last one.
	put("b")
	if got := read("b")["b"]; got != nil {
		t.Fatalf("a file read again with no chapters kept the old ones: %+v", got)
	}
	if n, err := s.CountSourcesWithoutChapters(ctx); err != nil || n != 0 {
		t.Fatalf("%d without chapters (%v)", n, err)
	}

	// A database from before: neither file's chapters known.
	if _, err := s.db.ExecContext(ctx, `UPDATE media_sources SET chapters_at = NULL`); err != nil {
		t.Fatal(err)
	}
	if got := read("a")["a"]; got != nil {
		t.Fatalf("chapters not known were sent: %+v", got)
	}
	var listed []ChapterSource
	for after := ""; ; {
		next, err := s.SourcesWithoutChapters(ctx, after, 1)
		if err != nil {
			t.Fatal(err)
		}
		if len(next) == 0 {
			break
		}
		listed = append(listed, next...)
		after = next[len(next)-1].SourceID
	}
	if len(listed) != 2 || listed[0].SourceID != "a" || listed[0].Path != "/m/a.mkv" || listed[0].DurationMs != 600_000 || listed[0].ProbedAt == "" {
		t.Fatalf("files whose chapters are to be read: %+v", listed)
	}

	// Read again (a scan) between the listing and the writing: that read's chapters stand.
	put("a", model.Chapter{StartMs: 0, Title: "Newer"}, model.Chapter{StartMs: 5000, Title: "Read"})
	if ok, err := s.SetChapters(ctx, "a", listed[0].ProbedAt, aChapters); err != nil || ok {
		t.Fatalf("chapters of an older read written over a newer one's: ok %v, %v", ok, err)
	}
	if got := read("a")["a"]; len(got) != 2 || got[0].Title != "Newer" {
		t.Fatalf("after a late write: %+v", got)
	}
	// And for the read on record they are kept, and known.
	ok, err := s.SetChapters(ctx, "b", listed[1].ProbedAt, []model.Chapter{{StartMs: 0, Title: "x"}, {StartMs: 10, Title: "y"}})
	if err != nil || !ok {
		t.Fatalf("SetChapters: ok %v, %v", ok, err)
	}
	if got := read("b")["b"]; len(got) != 2 || got[1].Title != "y" {
		t.Fatalf("chapters set: %+v", got)
	}
	if n, _ := s.CountSourcesWithoutChapters(ctx); n != 0 {
		t.Fatalf("%d still without chapters", n)
	}

	// A source deleted takes its chapters with it.
	if err := s.DeleteSource(ctx, "a"); err != nil {
		t.Fatal(err)
	}
	var left int
	if err := s.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM media_chapters WHERE source_id = 'a'`).Scan(&left); err != nil || left != 0 {
		t.Fatalf("%d chapters left of a deleted source (%v)", left, err)
	}
}
