package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"github.com/google/uuid"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A BD batch numbers its specials from 01 in a folder of their own ("Specials/[Grp] Show
// - 01", "OVA/[Grp] Show - 01", "SPs/…"): each is a special (season 0) of its own, never
// the first episode. With episode 1's identity it became a version of episode 1 (both
// 1080p, so either could be the one that played), and an OVA folder was no season at all.
func TestAbsoluteSpecialIsNotEpisodeOne(t *testing.T) {
	l, _, lib, ctx := testLibrary(t)
	resolve := func(rel string) *model.Item {
		t.Helper()
		p := filepath.Join(lib.Root, filepath.FromSlash(rel))
		writeSized(t, p, 1)
		it, err := l.resolveItem(ctx, lib, p)
		if err != nil {
			t.Fatal(err)
		}
		return it
	}
	for _, c := range []struct{ episode, special string }{
		{"Show B/[Grp] Show B - 01 (BD 1080p).mkv", "Show B/Specials/[Grp] Show B - 01 (BD 1080p).mkv"},
		{"Show E (2019)/[Grp] Show E - 01 [1080p].mkv", "Show E (2019)/OVA/[Grp] Show E - 01 [1080p].mkv"},
		{"Show F/Season 1/[Grp] Show F - 01 [1080p].mkv", "Show F/OVAs/[Grp] Show F - 01 [1080p].mkv"},
		{"Show G/[Grp] Show G - 02 [1080p].mkv", "Show G/SPs/[Grp] Show G - 02 [1080p].mkv"},
	} {
		ep, sp := resolve(c.episode), resolve(c.special)
		if ep.ID == sp.ID {
			t.Errorf("%s: the special is a version of the episode (%s)", c.special, ep.GUID)
			continue
		}
		if sp.Type != model.TypeEpisode || sp.SeasonAired == nil || *sp.SeasonAired != 0 {
			t.Errorf("%s: %s in season %v, want a special", c.special, sp.Type, sp.SeasonAired)
		}
		if ep.SeasonAired == nil || *ep.SeasonAired != 1 {
			t.Errorf("%s: episode in season %v", c.episode, ep.SeasonAired)
		}
		if again := resolve(c.special); again.ID != sp.ID {
			t.Errorf("%s: a new item on a rescan", c.special)
		}
		if again := resolve(c.episode); again.ID != ep.ID {
			t.Errorf("%s: a new item on a rescan", c.episode)
		}
	}
}

// An older release made one item of a special and the episode of its number (the item's
// season follows whichever file was saved last, so it moved between Specials and Season
// 1): the special leaves it, the episode keeps it and its history. An item the old
// identity names in the same season with no file elsewhere is still kept (TestLegacyGUIDsKept).
func TestASpecialMergedWithItsEpisodeByAnOlderReleaseLeavesIt(t *testing.T) {
	l, st, lib, ctx := testLibrary(t)
	epPath := filepath.Join(lib.Root, "Show B", "[Grp] Show B - 01 (BD 1080p).mkv")
	spPath := filepath.Join(lib.Root, "Show B", "Specials", "[Grp] Show B - 01 (BD 1080p).mkv")
	writeSized(t, epPath, 1)
	writeSized(t, spPath, 1)
	ep, err := l.resolveItem(ctx, lib, epPath)
	if err != nil {
		t.Fatal(err)
	}
	// As the older release left it: both files on episode 1's item, which the special,
	// saved last, put in Specials.
	specials := &model.Item{ID: uuid.NewString(), GUID: ep.GUID[:len(ep.GUID)-len(":abs0001")] + ":season:0", LibraryID: lib.ID, Type: model.TypeSeason, ParentID: nil, Title: "Specials"}
	season1, _ := st.GetItem(ctx, *ep.ParentID)
	specials.ParentID = season1.ParentID
	if err := st.UpsertItem(ctx, specials); err != nil {
		t.Fatal(err)
	}
	ep.ParentID = &specials.ID
	if err := st.UpsertItem(ctx, ep); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{epPath, spPath} {
		fi, _ := os.Stat(p)
		if err := st.ReplaceSource(context.Background(), &model.MediaSource{ID: stableID("source", p), ItemID: ep.ID, IsPrimary: true, Size: fi.Size(),
			Parts: []model.MediaPart{{ID: stableID("part", p), Path: p, Size: fi.Size(), ModTime: fi.ModTime().UTC()}}}, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	sp, err := l.resolveItem(ctx, lib, spPath)
	if err != nil {
		t.Fatal(err)
	}
	if sp.ID == ep.ID || sp.SeasonAired == nil || *sp.SeasonAired != 0 {
		t.Errorf("the special stayed on episode 1's item (%s, season %v)", sp.GUID, sp.SeasonAired)
	}
	if again, err := l.resolveItem(ctx, lib, epPath); err != nil || again.ID != ep.ID {
		t.Errorf("episode 1 left its item: %v %v", again, err)
	}
}
