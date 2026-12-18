package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Two films whose .nfo files both said tmdb "0" (a tool that knew no id) were the same film
// to the history-follows-by-provider-id rule: one's history went to the other. A
// placeholder is nobody's id.
func TestHistoryDoesNotFollowAPlaceholderID(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, scope := moveFixture(t, model.KindMovies)
	old := filepath.Join(root, "One Film (2010)", "one.film.2010.mkv")
	writeSized(t, old, 900)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	film := itemAt(t, st, old)
	if err := st.SetProviderIDs(ctx, film.ID, map[string]string{"tmdb": "0"}); err != nil {
		t.Fatal(err)
	}
	if err := st.MarkPlayed(ctx, scope, film.GUID, true); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(old); err != nil {
		t.Fatal(err)
	}
	other := filepath.Join(root, "Another Film (2015)", "another.film.2015.mkv")
	writeSized(t, other, 5000)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	nw := itemAt(t, st, other)
	if err := st.SetProviderIDs(ctx, nw.ID, map[string]string{"tmdb": "0"}); err != nil {
		t.Fatal(err)
	}
	if n, err := st.SettleByProvider(ctx, nw.ID); err != nil || n != 0 {
		t.Fatalf("settle by provider: %d carried, %v; want none", n, err)
	}
	if d, _ := st.GetUserItemData(ctx, scope, nw.GUID); d != nil && d.Played {
		t.Fatal("another film's history came with a placeholder id")
	}
}
