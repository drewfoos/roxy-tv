package store

import (
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A file read by an older prober kept what that prober read until a forced scan: the
// facts a newer prober reads (the picture as it is shown, a video's field order) were
// never there for it. And after a rollback, a file the older build read again lost them
// for good, the newer build none the wiser. Each source says which prober revision read
// it, at which write: those of an older revision (all sources from before this was kept)
// and those an older build wrote since are found to be read again.
func TestSourcesReadByAnOlderProberAreFound(t *testing.T) {
	s, lib, ctx := openTest(t)
	for _, id := range []string{"a", "b", "c"} {
		if err := s.UpsertItem(ctx, &model.Item{ID: "i" + id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
		putFile(t, s, ctx, id, "i"+id, true, tracks{1: {"jpn", ""}}, nil)
	}
	found := func() []string {
		t.Helper()
		var ids []string
		for after := ""; ; {
			next, err := s.SourcesToProbeAgain(ctx, after, 2)
			if err != nil {
				t.Fatal(err)
			}
			if len(next) == 0 {
				break
			}
			for _, p := range next {
				if p.LibraryID != lib.ID || p.Path != "/m/"+p.SourceID+".mkv" {
					t.Fatalf("a file to read again: %+v", p)
				}
				ids = append(ids, p.SourceID)
				after = p.SourceID
			}
		}
		n, err := s.CountSourcesToProbeAgain(ctx)
		if err != nil || n != len(ids) {
			t.Fatalf("counted %d, listed %v (%v)", n, ids, err)
		}
		return ids
	}
	if got := found(); len(got) != 0 {
		t.Fatalf("files read by this prober are to be read again: %v", got)
	}
	// Read before revisions were kept (migration 0069 gives them 0).
	if _, err := s.db.ExecContext(ctx, `UPDATE media_sources SET probe_version = 0, probe_version_at = NULL WHERE id = 'a'`); err != nil {
		t.Fatal(err)
	}
	// Read again by an older build: its write sets what it knows of, probed_at among it.
	if _, err := s.db.ExecContext(ctx, `INSERT INTO media_sources (id, item_id, name, size, probed_at) VALUES ('c', 'ic', 'c', 1, '2099-01-01T00:00:00.000Z')
		ON CONFLICT(id) DO UPDATE SET size = excluded.size, probed_at = excluded.probed_at`); err != nil {
		t.Fatal(err)
	}
	if got := found(); len(got) != 2 || got[0] != "a" || got[1] != "c" {
		t.Fatalf("to read again: %v, want a (an older revision) and c (an older build since)", got)
	}
	// Read again by this build: done.
	putFile(t, s, ctx, "a", "ia", true, tracks{1: {"jpn", ""}}, nil)
	putFile(t, s, ctx, "c", "ic", true, tracks{1: {"jpn", ""}}, nil)
	if got := found(); len(got) != 0 {
		t.Fatalf("read again by this prober, still to read again: %v", got)
	}
}
