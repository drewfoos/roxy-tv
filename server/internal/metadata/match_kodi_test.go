package metadata

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// "Title AKA Other Title (Year)" that matches nothing whole is looked up by each of its
// names (Kodi drops what follows "aka"): it was looked up whole only, and matched nothing.
func TestAnAKATitleIsSearchedByEachName(t *testing.T) {
	f := newFixture(t, false)
	known := &titleProvider{name: "tmdb", known: map[string]*Result{"Battleship Potemkin": {Provider: "tmdb", ID: "643", Title: "Battleship Potemkin", ProviderIDs: map[string]string{"tmdb": "643"}}}}
	f.svc.providers = []Provider{known}
	f.svc.anilist = &titleProvider{name: "anilist"}
	if err := f.st.UpsertItem(f.ctx, &model.Item{ID: "film", GUID: "path:movie:film", LibraryID: f.lib.ID, Type: model.TypeMovie, Title: "Bronenosets Potyomkin AKA Battleship Potemkin"}); err != nil {
		t.Fatal(err)
	}
	if err := f.svc.process(f.ctx, job{itemID: "film", force: true}); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, "film")
	if it.ProviderIDs["tmdb"] != "643" || it.Title != "Battleship Potemkin" {
		t.Errorf("%q ids %v; asked for %q, want it matched by its second name", it.Title, it.ProviderIDs, known.asked)
	}
	for title, want := range map[string]int{"A AKA B": 2, "A a.k.a. B aka C": 3, "Akame ga Kill": 0, "Shaka": 0} {
		if got := akaNames(title); len(got) != want {
			t.Errorf("%q: %q", title, got)
		}
	}
}

// titleProvider matches only the titles it knows, by the name it is asked for.
type titleProvider struct {
	name  string
	known map[string]*Result
	asked []string
}

func (p *titleProvider) Name() string { return p.name }
func (p *titleProvider) Match(_ context.Context, it *model.Item, _ Hints) (*Result, error) {
	p.asked = append(p.asked, it.Title)
	if r, ok := p.known[it.Title]; ok {
		c := *r
		return &c, nil
	}
	return nil, nil
}
func (p *titleProvider) Episodes(context.Context, *Result, int) (*Season, error) { return nil, nil }

// A daily show's file named with a date that reads both ways ("04.05.2024": 4 May, or
// April 5 as the US writes it) is the episode of the day the guide has. A date read one
// way only stays that day.
func TestAnAmbiguousDateIsTheGuidesDay(t *testing.T) {
	f := newFixture(t, false)
	sn := 1
	f.upsert(&model.Item{ID: "season1", GUID: f.series.GUID + ":season:1", LibraryID: f.lib.ID, Type: model.TypeSeason, ParentID: &f.series.ID, Title: "Season 1", IndexAired: &sn})
	sid := "season1"
	dated := func(id, name, day string) {
		f.upsert(&model.Item{ID: id, GUID: f.series.GUID + ":date:" + id, LibraryID: f.lib.ID, Type: model.TypeEpisode, ParentID: &sid, SeasonAired: &sn, Title: name})
		if err := f.st.SetAirDateIfUnset(f.ctx, id, day); err != nil {
			t.Fatal(err)
		}
		p := filepath.Join(f.lib.Root, "Show", name)
		writeFile(t, p, "x")
		if err := f.st.ReplaceSource(f.ctx, &model.MediaSource{ID: "src" + id, ItemID: id, IsPrimary: true, Parts: []model.MediaPart{{ID: "p" + id, Path: p}}}, ""); err != nil {
			t.Fatal(err)
		}
	}
	dated("us", "The.Daily.Show.04.05.2024.Guest.mkv", "2024-05-04")
	dated("iso", "The.Daily.Show.2024.05.06.Guest.mkv", "2024-05-06")
	f.tmdb.result = &Result{Provider: "tmdb", ProviderIDs: map[string]string{"tmdb": "1"}, Title: "Show", Seasons: []SeasonInfo{{Number: 29, EpisodeCount: 2}}}
	f.tmdb.seasons[29] = &Season{Number: 29, Episodes: []EpisodeResult{
		{Season: 29, Episode: 50, Title: "Guest of April 5", AirDate: "2024-04-05"},
		{Season: 29, Episode: 51, Title: "Guest of June 5", AirDate: "2024-06-05"},
	}}
	if err := f.run(false); err != nil {
		t.Fatal(err)
	}
	if us, _ := f.st.GetItem(f.ctx, "us"); us.IndexAired == nil || *us.IndexAired != 50 || us.Title != "Guest of April 5" {
		t.Errorf("04.05.2024: E%v %q, want the guide's April 5, episode 50", us.IndexAired, us.Title)
	}
	if iso, _ := f.st.GetItem(f.ctx, "iso"); iso.IndexAired != nil {
		t.Errorf("2024.05.06, read one way only, was placed as episode %d", *iso.IndexAired)
	}
}
