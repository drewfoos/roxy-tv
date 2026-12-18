package main

import (
	"context"
	"errors"
	"path/filepath"
	"sort"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Files read by an older prober (every file of a library from before the revisions were
// kept, and those an older build read since) are read again after the start's scan, one
// at a time, through the library's own ingest, as background work. One that fails is
// left for the next start, and the rest are still read.
func TestFilesProbedByAnOlderProberAreProbedAgain(t *testing.T) {
	ctx := context.Background()
	db, err := store.Open(filepath.Join(t.TempDir(), "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	root := t.TempDir()
	lib := model.Library{Name: "Films", Kind: model.KindMovies, Root: root}
	if err := db.CreateLibrary(ctx, &lib); err != nil {
		t.Fatal(err)
	}
	source := func(id string) *model.MediaSource {
		return &model.MediaSource{ID: id, ItemID: "i" + id, IsPrimary: true, Parts: []model.MediaPart{{ID: "p" + id, Path: filepath.Join(root, id+".mkv")}},
			Streams: []model.MediaStream{{Index: 0, Type: model.StreamVideo, Codec: "h264"}}}
	}
	for _, id := range []string{"a", "b", "c", "d"} {
		if err := db.UpsertItem(ctx, &model.Item{ID: "i" + id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
		if err := db.ReplaceSource(ctx, source(id), "{}"); err != nil {
			t.Fatal(err)
		}
	}
	// a, b and c were read before revisions were kept; d by this prober.
	if _, err := db.DB().ExecContext(ctx, `UPDATE media_sources SET probe_version = 0 WHERE id IN ('a', 'b', 'c')`); err != nil {
		t.Fatal(err)
	}
	reprobePause = 0
	var read []string
	add := func(ctx context.Context, l model.Library, path string) error {
		if l.ID != lib.ID {
			t.Errorf("read in library %v", l)
		}
		id := strings.TrimSuffix(filepath.Base(path), ".mkv")
		read = append(read, id)
		if id == "b" {
			return errors.New("the file cannot be read now")
		}
		return db.ReplaceSource(ctx, source(id), "{}") // (what the library's ingest writes)
	}
	reprobeOlder(ctx, db, add)
	sort.Strings(read)
	if strings.Join(read, " ") != "a b c" {
		t.Fatalf("read again: %v, want the three read by an older prober, each once", read)
	}
	if n, err := db.CountSourcesToProbeAgain(ctx); err != nil || n != 1 {
		t.Fatalf("left to read again: %d %v (want the one that failed)", n, err)
	}
	// The next start tries the one that failed; nothing read by this prober is read again.
	read = nil
	reprobeOlder(ctx, db, add)
	if strings.Join(read, " ") != "b" {
		t.Fatalf("the next start read %v", read)
	}
	// The owner can turn it off.
	t.Setenv("ROXY_REPROBE", "0")
	read = nil
	reprobeOlder(ctx, db, add)
	if len(read) != 0 {
		t.Fatalf("turned off, it read %v", read)
	}
}
