package store

import (
	"context"
	"path/filepath"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A title made now is dated by the time it is given (its file's), never later than now;
// one that exists keeps its date. Every new item was "added" the minute it was made, so a
// library whose records were made again (a drive away, a library moved) was all added
// that day.
func TestANewTitleIsAsNewAsItsFile(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "M", Kind: model.KindMovies, Root: "/m"}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	then := time.Date(2020, 5, 1, 12, 0, 0, 0, time.UTC)
	save := func(id string, at time.Time, virtual bool) *model.Item {
		t.Helper()
		it := &model.Item{ID: id, GUID: "g-" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id, DateCreated: at, IsVirtual: virtual}
		if err := s.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
		got, err := s.GetItem(ctx, it.ID)
		if err != nil || got == nil {
			t.Fatal(got, err)
		}
		return got
	}
	if got := save("old", then, false); !got.DateCreated.Equal(then) {
		t.Errorf("a title whose file came in 2020: added %v", got.DateCreated)
	}
	before := time.Now().Add(-time.Second)
	if got := save("future", time.Now().Add(24*time.Hour), false); got.DateCreated.After(time.Now()) {
		t.Errorf("a file dated tomorrow: added %v", got.DateCreated)
	}
	if got := save("none", time.Time{}, false); got.DateCreated.Before(before) {
		t.Errorf("no time given: added %v, want now", got.DateCreated)
	}
	// Saved again with another time: it keeps when it came.
	if got := save("old", time.Now(), false); !got.DateCreated.Equal(then) {
		t.Errorf("saved again: added %v, want %v", got.DateCreated, then)
	}
	// A placeholder that gets its file is as new as the file.
	save("placeholder", time.Time{}, true)
	if got := save("placeholder", then, false); !got.DateCreated.Equal(then) {
		t.Errorf("a placeholder given its file: added %v", got.DateCreated)
	}
}
