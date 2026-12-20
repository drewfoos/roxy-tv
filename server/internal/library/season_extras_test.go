package library

import (
	"context"
	"path/filepath"
	"sort"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Extras in a season's folder (Jellyfin's "Season 1/trailers/trailer1.mp4", Plex's
// "Season 01/Behind The Scenes/…", a suffixed one) are the season's, as both keep them; the
// show's own stay the show's, and the show's list of extras still holds them all. They were
// all the show's.
func TestASeasonsExtrasBelongToTheSeason(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindSeries)
	ep := filepath.Join(root, "Show (2010)", "Season 01", "Show - S01E01.mkv")
	seasonExtras := []string{
		filepath.Join(root, "Show (2010)", "Season 01", "trailers", "trailer1.mp4"),
		filepath.Join(root, "Show (2010)", "Season 01", "Behind The Scenes", "Set Tour.mkv"),
		filepath.Join(root, "Show (2010)", "Season 01", "Preview Trailer.trailer.mp4"),
	}
	showExtra := filepath.Join(root, "Show (2010)", "interviews", "Interview with the Director.mp4")
	for _, p := range append(seasonExtras, ep, showExtra) {
		writeSized(t, p, 10)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	episode := itemAt(t, st, ep)
	season := *episode.ParentID
	seasonItem, _ := st.GetItem(ctx, season)
	series := *seasonItem.ParentID
	for _, p := range seasonExtras {
		if x := itemAt(t, st, p); x.Type != model.TypeExtra || x.ParentID == nil || *x.ParentID != season {
			t.Errorf("%s: %s under %v, want an extra of season 1", filepath.Base(p), x.Type, deref2(x.ParentID))
		}
	}
	if x := itemAt(t, st, showExtra); x.ParentID == nil || *x.ParentID != series {
		t.Errorf("the show's own extra is under %v", deref2(x.ParentID))
	}
	titles := func(id string) []string {
		xs, err := st.Extras(ctx, id)
		if err != nil {
			t.Fatal(err)
		}
		var out []string
		for _, x := range xs {
			out = append(out, x.Title)
		}
		sort.Strings(out)
		return out
	}
	if got := titles(series); len(got) != 4 {
		t.Errorf("the show lists %v, want all four extras", got)
	}
	if got := titles(season); len(got) != 3 {
		t.Errorf("the season lists %v, want its three", got)
	}
}

func deref2(p *string) string {
	if p == nil {
		return "-"
	}
	return *p
}

// An extra of a season's folder already in the library under its show (as every release
// before filed them) stays there on a rescan, forced or not: its show lists it as before.
func TestAStoredSeasonExtraStaysWithItsShow(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := moveFixture(t, model.KindSeries)
	ep := filepath.Join(root, "Beastars (2019)", "Season 01", "Beastars - S01E01.mkv")
	extra := filepath.Join(root, "Beastars (2019)", "Season 01", "extras", "Beastars S01 - Opening.mkv")
	writeSized(t, ep, 10)
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	season, _ := st.GetItem(ctx, *itemAt(t, st, ep).ParentID)
	series := *season.ParentID
	// As an older release filed it: under the show.
	old := &model.Item{ID: "old-extra", GUID: "extra:" + hashHex(extra), LibraryID: lib.ID, Type: model.TypeExtra, ParentID: &series, Title: "Opening", ExtraType: "extra"}
	if err := st.UpsertItem(ctx, old); err != nil {
		t.Fatal(err)
	}
	writeSized(t, extra, 10)
	if err := st.ReplaceSource(ctx, &model.MediaSource{ID: stableID("source", extra), ItemID: old.ID, IsPrimary: true, Size: 10,
		Parts: []model.MediaPart{{ID: stableID("part", extra), Path: extra, Size: 10}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	if err := l.scan(ctx, lib, true); err != nil {
		t.Fatal(err)
	}
	if x := itemAt(t, st, extra); x.ID != old.ID || x.ParentID == nil || *x.ParentID != series {
		t.Errorf("the stored extra moved: %s under %v", x.ID, deref2(x.ParentID))
	}
}
