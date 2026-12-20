package api

import (
	"context"
	"encoding/json"
	"net/http"
	"sort"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A favourite set on an episode, a season or an extra was taken (200) and kept where no
// client shows it or can take it back: the Watchlist lists shows and films only, and an
// episode's menu saves its show. Now such a POST is refused with not_a_title (the
// clients never send one), a DELETE clears one set before (by an import or a script),
// and the Watchlist holds what was saved. Marking an episode watched, which goes
// through the same handler, is untouched.
func TestFavouritesAreTitles(t *testing.T) {
	ctx := context.Background()
	w := newAuthWorld(t)
	lib, err := w.st.ListLibraries(ctx)
	if err != nil || len(lib) == 0 {
		t.Fatal(err)
	}
	show, season := "show1", "season1"
	one := 1
	for _, it := range []*model.Item{
		{ID: show, GUID: "g-show1", LibraryID: lib[0].ID, Type: model.TypeSeries, Title: "Show"},
		{ID: season, GUID: "g-season1", LibraryID: lib[0].ID, Type: model.TypeSeason, Title: "Season 1", ParentID: &show, IndexAired: &one},
		{ID: "ep1", GUID: "g-ep1", LibraryID: lib[0].ID, Type: model.TypeEpisode, Title: "Pilot", ParentID: &season, IndexAired: &one},
	} {
		if err := w.st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	alice := bearer(w.aliceTok)
	for _, id := range []string{"ep1", "season1", "trailer1"} {
		rec := w.do(http.MethodPost, "/v1/me/favorite/"+id, alice)
		if rec.Code != 400 || !strings.Contains(rec.Body.String(), `"code":"not_a_title"`) {
			t.Errorf("POST favourite on %s: %d %s, want 400 not_a_title", id, rec.Code, rec.Body)
		}
	}
	for _, id := range []string{"show1", "item1"} {
		if rec := w.do(http.MethodPost, "/v1/me/favorite/"+id, alice); rec.Code != 200 || !strings.Contains(rec.Body.String(), `"isFavorite":true`) {
			t.Errorf("POST favourite on %s: %d %s", id, rec.Code, rec.Body)
		}
	}
	rec := w.do(http.MethodGet, "/v1/items?type=series,movie&recursive=true&favorites=1", alice)
	var list struct {
		Items []struct{ ID string } `json:"items"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &list); err != nil {
		t.Fatalf("watchlist: %d %s", rec.Code, rec.Body)
	}
	var got []string
	for _, it := range list.Items {
		got = append(got, it.ID)
	}
	sort.Strings(got)
	if strings.Join(got, ",") != "item1,show1" {
		t.Errorf("the Watchlist holds %v, want the show and the film", got)
	}
	// One set before, by an import or a script: it can be cleared.
	if err := w.st.SetFavorite(ctx, w.aliceProf, "g-ep1", true); err != nil {
		t.Fatal(err)
	}
	if rec := w.do(http.MethodDelete, "/v1/me/favorite/ep1", alice); rec.Code != 200 || !strings.Contains(rec.Body.String(), `"isFavorite":false`) {
		t.Errorf("DELETE favourite on an episode: %d %s", rec.Code, rec.Body)
	}
	if d, err := w.st.GetUserItemData(ctx, w.aliceProf, "g-ep1"); err != nil || d.IsFavorite {
		t.Errorf("the episode's favourite was not cleared: %+v %v", d, err)
	}
	// Watched is not a favourite: an episode is marked as before.
	if rec := w.do(http.MethodPost, "/v1/me/played/ep1", alice); rec.Code != 200 {
		t.Errorf("mark an episode watched: %d %s", rec.Code, rec.Body)
	}
}
