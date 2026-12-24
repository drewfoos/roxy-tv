package store

import (
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Yu-Gi-Oh! and Digimon (Drew, 2026-12-24, "still showing up in my app despite deleting the
// show"): their files went, but both had episodes the library lacked, and those placeholders
// kept the show; the next refresh then listed all of its 224 episodes as missing. A show goes
// with its last file. One that still has a file keeps its placeholders, a season of nothing
// else too.
func TestAShowGoesWithItsLastFile(t *testing.T) {
	st, lib, ctx := openTest(t)
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	item := func(id, parent string, typ model.ItemType, n int, file, missing bool) {
		t.Helper()
		it := &model.Item{ID: id, GUID: "guid:" + id, LibraryID: lib.ID, Type: typ, Title: id}
		if parent != "" {
			it.ParentID, it.IndexAired = &parent, &n
		}
		if missing {
			_, _, err := st.EnsureVirtualItem(ctx, it)
			must(err)
			return
		}
		must(st.UpsertItem(ctx, it))
		if file {
			must(st.ReplaceSource(ctx, &model.MediaSource{ID: "src-" + id, ItemID: id, Parts: []model.MediaPart{{ID: "part-" + id, Path: lib.Root + "/" + id + ".mkv"}}}, "{}"))
		}
	}
	for _, show := range []string{"yugioh", "kept", "extras"} {
		item(show, "", model.TypeSeries, 0, false, false)
		item(show+"-s1", show, model.TypeSeason, 1, false, false)
		item(show+"-s1e1", show+"-s1", model.TypeEpisode, 1, true, false)
		item(show+"-s1e2", show+"-s1", model.TypeEpisode, 2, false, true)
		item(show+"-s2", show, model.TypeSeason, 2, false, true)
		item(show+"-s2e1", show+"-s2", model.TypeEpisode, 1, false, true)
	}
	item("extras-trailer", "extras", model.TypeExtra, 0, true, false)
	there := func(id string) bool {
		it, err := st.GetItem(ctx, id)
		must(err)
		return it != nil
	}
	_, err := st.PruneOrphans(ctx)
	must(err)
	for _, id := range []string{"yugioh", "yugioh-s1e2", "yugioh-s2e1"} {
		if !there(id) {
			t.Fatalf("%s is gone while the show has a file", id)
		}
	}
	must(st.DeleteSource(ctx, "src-yugioh-s1e1"))
	must(st.DeleteSource(ctx, "src-extras-s1e1"))
	_, err = st.PruneOrphans(ctx)
	must(err)
	for _, id := range []string{"yugioh", "yugioh-s1", "yugioh-s1e1", "yugioh-s1e2", "yugioh-s2", "yugioh-s2e1"} {
		if there(id) {
			t.Errorf("%s is still there although the show's last file is gone", id)
		}
	}
	for _, id := range []string{"kept", "kept-s1e2", "kept-s2", "kept-s2e1", "extras", "extras-trailer"} {
		if !there(id) {
			t.Errorf("%s went, but its show still has a file", id)
		}
	}
}
