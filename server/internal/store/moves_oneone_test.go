package store

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Two files of one size left (made-up files, copies of one file, placeholders) and one
// file of that size came: it is the match of neither. Each departure took it in turn, and
// both films' histories were merged into the one item that arrived.
func TestAnArrivalIsNotClaimedByTwoDepartures(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`) // a profile "p" without its user
	lib := &model.Library{Name: "M", Kind: model.KindMovies, Root: "/m"}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	for _, f := range []struct{ id, title string }{{"a", "Alpha"}, {"b", "Beta"}} {
		if err := s.UpsertItem(ctx, &model.Item{ID: f.id, GUID: "g-" + f.id, LibraryID: lib.ID, Type: model.TypeMovie, Title: f.title}); err != nil {
			t.Fatal(err)
		}
		path := "/m/" + f.title + "/" + f.title + ".mkv"
		if err := s.ReplaceSource(ctx, &model.MediaSource{ID: "s-" + f.id, ItemID: f.id, Parts: []model.MediaPart{{ID: "p-" + f.id, Path: path, Size: 4242}}}, "{}"); err != nil {
			t.Fatal(err)
		}
		if err := s.SetProgress(ctx, "p", "g-"+f.id, 60_000, nil, nil); err != nil {
			t.Fatal(err)
		}
		if err := s.RecordDeparture(ctx, path); err != nil {
			t.Fatal(err)
		}
		if err := s.DeleteSource(ctx, "s-"+f.id); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.UpsertItem(ctx, &model.Item{ID: "c", GUID: "g-c", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Gamma"}); err != nil {
		t.Fatal(err)
	}
	if err := s.ReplaceSource(ctx, &model.MediaSource{ID: "s-c", ItemID: "c", Parts: []model.MediaPart{{ID: "p-c", Path: "/m/Gamma/Gamma.mkv", Size: 4242}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	n, err := s.SettleDepartures(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if n != 0 {
		t.Errorf("%d carried into the one file that is the match of two", n)
	}
	if d, _ := s.GetUserItemData(ctx, "p", "g-c"); d != nil {
		t.Errorf("the arrival took a history: %+v", d)
	}
	for _, g := range []string{"g-a", "g-b"} {
		if d, _ := s.GetUserItemData(ctx, "p", g); d == nil || d.PositionMs != 60_000 {
			t.Errorf("%s lost its history: %+v", g, d)
		}
	}
	deps, err := s.pendingDepartures(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(deps) != 2 {
		t.Errorf("%d departures kept, want both (a later arrival or the provider's ids may tell them apart)", len(deps))
	}

	// One of them comes back as a file of its own (another size, its own name): the other
	// is the lone claim on the first arrival now.
	if err := s.UpsertItem(ctx, &model.Item{ID: "a2", GUID: "g-a", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Alpha"}); err != nil {
		t.Fatal(err)
	}
	if err := s.ReplaceSource(ctx, &model.MediaSource{ID: "s-a2", ItemID: "a", Parts: []model.MediaPart{{ID: "p-a2", Path: "/m/Alpha/Alpha (remux).mkv", Size: 9999}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	if _, err := s.SettleDepartures(ctx); err != nil {
		t.Fatal(err)
	}
	if d, _ := s.GetUserItemData(ctx, "p", "g-c"); d == nil || d.PositionMs != 60_000 {
		t.Errorf("the lone claim was not carried: %+v", d)
	}
}
