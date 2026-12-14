package store

import (
	"context"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The functions that make several writes make them together or not at all (write, tx.go).
// Each of these has its LAST write made to fail, by a trigger the test puts in the way,
// and must then leave nothing of its earlier writes behind. Before, each write was a
// commit of its own: an item was left without the ids it is found by, a profile with a
// new name and its old picture, a carried mark with the move that caused it still noted.

// failing puts a trigger in the way: the statement kind on table fails when cond holds.
func failing(t *testing.T, st *Store, ctx context.Context, name, kind, table, cond string) {
	t.Helper()
	q := `CREATE TRIGGER ` + name + ` BEFORE ` + kind + ` ON ` + table + ` WHEN ` + cond + ` BEGIN SELECT RAISE(ABORT, 'made to fail by the test'); END`
	if _, err := st.db.ExecContext(ctx, q); err != nil {
		t.Fatal(err)
	}
}

func count(t *testing.T, st *Store, ctx context.Context, q string, args ...any) (n int) {
	t.Helper()
	if err := st.db.QueryRowContext(ctx, q, args...).Scan(&n); err != nil {
		t.Fatalf("%s: %v", q, err)
	}
	return n
}

func TestAnItemIsSavedWithItsIDsOrNotAtAll(t *testing.T) {
	st, lib, ctx := openTest(t)
	// The second provider id of an item cannot be written.
	failing(t, st, ctx, "second_id", "INSERT", "item_provider_ids", `(SELECT COUNT(*) FROM item_provider_ids WHERE item_id = NEW.item_id) >= 1`)
	it := &model.Item{ID: "m1", GUID: "g:m1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film",
		ProviderIDs: map[string]string{"tmdb": "1", "imdb": "tt1", "tvdb": "9"}}
	if err := st.UpsertItem(ctx, it); err == nil {
		t.Fatal("the save went through though an id could not be written")
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM items WHERE id = 'm1'`); n != 0 {
		t.Errorf("the item is there without its ids (%d ids written)", count(t, st, ctx, `SELECT COUNT(*) FROM item_provider_ids WHERE item_id = 'm1'`))
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM item_provider_ids`); n != 0 {
		t.Errorf("%d ids are there of a save that failed", n)
	}

	// With one id it is saved; then its metadata and more ids: together or not at all.
	one := &model.Item{ID: "m2", GUID: "g:m2", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Before", ProviderIDs: map[string]string{"tmdb": "2"}}
	if err := st.UpsertItem(ctx, one); err != nil {
		t.Fatal(err)
	}
	if err := st.UpdateItemMetadata(ctx, "m2", ItemMetadata{Title: "After", ProviderIDs: map[string]string{"imdb": "tt2"}}); err == nil {
		t.Fatal("the metadata was saved though its id could not be written")
	}
	if got, _ := st.GetItem(ctx, "m2"); got == nil || got.Title != "Before" {
		t.Errorf("the title changed to %q though the ids that came with it were not written", got.Title)
	}
	if err := st.SetProviderIDs(ctx, "m2", map[string]string{"imdb": "tt2", "tvdb": "7"}); err == nil {
		t.Fatal("ids were set though one could not be written")
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM item_provider_ids WHERE item_id = 'm2'`); n != 1 {
		t.Errorf("%d ids on the item after a set that failed, want the 1 from before", n)
	}
}

func TestProviderIDsAreRemovedTogetherOrNotAtAll(t *testing.T) {
	st, lib, ctx := openTest(t)
	it := &model.Item{ID: "m1", GUID: "g:m1", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film",
		ProviderIDs: map[string]string{"tmdb": "1", "imdb": "tt1"}}
	if err := st.UpsertItem(ctx, it); err != nil {
		t.Fatal(err)
	}
	// The last id an item has cannot be removed.
	failing(t, st, ctx, "last_id", "DELETE", "item_provider_ids", `(SELECT COUNT(*) FROM item_provider_ids WHERE item_id = OLD.item_id) <= 1`)
	if err := st.DeleteProviderIDs(ctx, "m1", "tmdb", "imdb"); err == nil {
		t.Fatal("both ids were removed though the second could not be")
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM item_provider_ids WHERE item_id = 'm1'`); n != 2 {
		t.Errorf("%d ids left after a removal that failed, want both", n)
	}
}

func TestAnEpisodeIsResetWithItsPictureOrNotAtAll(t *testing.T) {
	st, lib, ctx := openTest(t)
	seriesWithEpisodes(t, st, lib, ctx, 2)
	for _, id := range []string{"e1", "e2"} {
		if _, err := st.db.ExecContext(ctx, `UPDATE items SET title = 'From the provider', overview = 'o' WHERE id = ?`, id); err != nil {
			t.Fatal(err)
		}
		if _, err := st.db.ExecContext(ctx, `INSERT INTO item_images (item_id, type, path, source_url, fetched_at) VALUES (?, 'thumb', 'p', 'https://x/y.jpg', 'now')`, id); err != nil {
			t.Fatal(err)
		}
	}
	failing(t, st, ctx, "keep_pictures", "DELETE", "item_images", `1`)
	if err := st.ResetEpisodeMetadata(ctx, "se"); err == nil {
		t.Fatal("a season's episodes were reset though their pictures could not be removed")
	}
	if err := st.ResetEpisodeToFile(ctx, "e1", "From the file"); err == nil {
		t.Fatal("an episode was reset though its picture could not be removed")
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM items WHERE id IN ('e1', 'e2') AND title = 'From the provider' AND overview = 'o'`); n != 2 {
		t.Errorf("%d of 2 episodes still have what the provider gave them: a reset that failed changed the rest", n)
	}
}

func TestAProfileIsChangedWholeOrNotAtAll(t *testing.T) {
	st, _, ctx := openTest(t)
	if err := st.CreateUser(ctx, &model.User{ID: "u9", Name: "u9"}); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(ctx, "u9", "Old name", "", "")
	if err != nil {
		t.Fatal(err)
	}
	failing(t, st, ctx, "no_picture", "UPDATE OF avatar_url", "profiles", `1`)
	if err := st.UpdateProfile(ctx, p.ID, "New name", "https://x/pic.png", "Pic"); err == nil {
		t.Fatal("the profile was changed though its picture could not be")
	}
	if got, _ := st.GetProfile(ctx, p.ID); got == nil || got.Name != "Old name" {
		t.Errorf("the name changed to %q though the picture that came with it was refused", got.Name)
	}
}

func TestAWebhookEventIsWrittenWithItsTrimOrNotAtAll(t *testing.T) {
	st, _, ctx := openTest(t)
	for i := 0; i < 500; i++ {
		if err := st.AddWebhookEvent(ctx, WebhookEvent{Source: "sonarr", EventType: "Download"}); err != nil {
			t.Fatal(err)
		}
	}
	failing(t, st, ctx, "keep_events", "DELETE", "webhook_events", `1`)
	if err := st.AddWebhookEvent(ctx, WebhookEvent{Source: "sonarr", EventType: "Download"}); err == nil {
		t.Fatal("an event was written though the older ones could not be cleared")
	}
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM webhook_events`); n != 500 {
		t.Errorf("%d events after one that could not be finished, want the 500 from before", n)
	}
}

// Marks are carried to an album's new id and the move let go of in one go: when the
// letting-go fails, the mark has not moved either, and the next pass does both.
func TestMarksAreCarriedWithTheirMoveOrNotAtAll(t *testing.T) {
	st, _, ctx := openTest(t)
	if _, err := st.db.ExecContext(ctx, `INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', 'now')`); err != nil {
		t.Fatal(err)
	}
	if err := st.CreateUser(ctx, &model.User{ID: "u", Name: "u"}); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(ctx, "u", "p", "", "")
	if err != nil {
		t.Fatal(err)
	}
	artist := MusicArtistRow{ID: "ar", Key: "a", Name: "A", SortName: "A"}
	save := func(id, albumID string) {
		t.Helper()
		row := MusicTrackRow{ID: id, FolderID: 1, Path: "/m/" + id + ".mp3", Size: 1, Mtime: 1, Identity: "i-" + id, Title: id, SortTitle: id,
			Artist: "A", Credits: []MusicArtistRow{artist}, Album: &MusicAlbumRow{ID: albumID, Key: "key-" + albumID, Title: albumID, SortTitle: albumID, Artist: artist}}
		if err := st.SaveMusicTrack(ctx, &row); err != nil {
			t.Fatal(err)
		}
	}
	liked := func() (id string) {
		t.Helper()
		st.db.QueryRowContext(ctx, `SELECT ref_id FROM music_user_data WHERE kind = 'album' AND is_favorite = 1`).Scan(&id)
		return id
	}
	save("one", "old")
	if err := st.SetMusicFavorite(ctx, p.ID, "album", "old", true); err != nil {
		t.Fatal(err)
	}
	save("one", "new") // the album's only song is on another album now: a move is noted
	if n := count(t, st, ctx, `SELECT COUNT(*) FROM music_pending_moves`); n != 1 {
		t.Fatalf("%d moves noted, want 1", n)
	}
	failing(t, st, ctx, "keep_moves", "DELETE", "music_pending_moves", `1`)
	if err := st.CarryPendingMusicMarks(ctx); err == nil {
		t.Fatal("the marks were carried though the move could not be let go of")
	}
	if liked() != "old" {
		t.Errorf("the favourite is on %q after a carrying that failed, want it where it was", liked())
	}
	if _, err := st.db.ExecContext(ctx, `DROP TRIGGER keep_moves`); err != nil {
		t.Fatal(err)
	}
	if err := st.CarryPendingMusicMarks(ctx); err != nil {
		t.Fatal(err)
	}
	if liked() != "new" || count(t, st, ctx, `SELECT COUNT(*) FROM music_pending_moves`) != 0 {
		t.Errorf("the next pass: the favourite is on %q, %d moves still noted", liked(), count(t, st, ctx, `SELECT COUNT(*) FROM music_pending_moves`))
	}
}
