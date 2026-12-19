package metadata

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A show described by its own tvshow.nfo (no ids, lockdata: a fan edit), one episode on
// the disk, and a provider that would match its folder's name to another show.
func describedShow(t *testing.T) *svcFixture {
	t.Helper()
	f := newFixture(t, false)
	show := filepath.Join(f.lib.Root, "Show")
	writeFile(t, filepath.Join(show, "tvshow.nfo"), `<tvshow><lockdata>true</lockdata><title>My Fan Edit</title><plot>Ours.</plot></tvshow>`)
	f.realSeason(1, 1)
	p := filepath.Join(show, "Season 01", "Show - S01E01.mkv")
	writeFile(t, p, "x")
	if err := f.st.ReplaceSource(f.ctx, &model.MediaSource{ID: "src1", ItemID: "s1e1", IsPrimary: true, Parts: []model.MediaPart{{ID: "part1", Path: p}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	f.tmdb.result = &Result{Provider: "tmdb", Title: "Some Other Show", Overview: "Theirs.", ProviderIDs: map[string]string{"tmdb": "999"}, Seasons: []SeasonInfo{{Number: 1, EpisodeCount: 5}, {Number: 2, EpisodeCount: 4}}}
	f.tmdb.seasons[1] = episodes(1, 5, 0, "Their episode ")
	f.tmdb.seasons[2] = episodes(2, 4, 0, "Their episode ")
	return f
}

// as it should stay: the .nfo's title and plot, its mark and no provider's id, one real
// episode and no placeholders, its title the file's, no provider asked.
func (f *svcFixture) leftAsDescribed(when string) {
	f.t.Helper()
	it, _ := f.st.GetItem(f.ctx, f.series.ID)
	if it.Title != "My Fan Edit" || it.Overview != "Ours." || len(it.ProviderIDs) != 1 || it.ProviderIDs["nfo"] != "1" {
		f.t.Errorf("%s: %q %q ids %v, want the .nfo's and no provider's", when, it.Title, it.Overview, it.ProviderIDs)
	}
	real, virtual := 0, 0
	for _, m := range f.layout() {
		r, v := countVirtual(m)
		real, virtual = real+r, virtual+v
	}
	if ep, _ := f.st.GetItem(f.ctx, "s1e1"); real != 1 || virtual != 0 || ep.Title != "Episode 1" {
		f.t.Errorf("%s: %d episodes and %d placeholders, episode 1 %q; want 1, none and its own title", when, real, virtual, ep.Title)
	}
	if f.tmdb.matches != 0 {
		f.t.Errorf("%s: the provider was asked %d time(s)", when, f.tmdb.matches)
	}
}

// The show's drive goes away (Docker's empty stand-in where the library was) and the show
// is refreshed: it is not looked up online as one with no .nfo. It was: renamed after
// another show, given its id and 8 of its placeholders, and the id, the placeholders and
// the episode titles stayed after the drive was back (the .nfo pass replaces no id and
// removes no episode).
func TestADescribedShowIsLeftAloneWhileItsDriveIsAway(t *testing.T) {
	f := describedShow(t)
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	f.leftAsDescribed("drive here")

	if err := os.Rename(f.lib.Root, f.lib.Root+".away"); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(f.lib.Root, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	f.leftAsDescribed("drive away")
	f.svc.mu.Lock()
	waits := f.svc.retries[f.series.ID]
	f.svc.mu.Unlock()
	if waits != 1 {
		t.Errorf("the lookup was not put off for later (%d retries)", waits)
	}

	if err := os.RemoveAll(f.lib.Root); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(f.lib.Root+".away", f.lib.Root); err != nil {
		t.Fatal(err)
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	f.leftAsDescribed("drive back")
}

// A tvshow.nfo that is there and cannot be read (its permissions) is not "no .nfo": the
// lookup waits and nothing is written. It was looked up online as one with none.
func TestAnUnreadableNFOPostponesTheLookup(t *testing.T) {
	if os.Geteuid() == 0 {
		t.Skip("root reads any file")
	}
	f := describedShow(t)
	nfo := filepath.Join(f.lib.Root, "Show", "tvshow.nfo")
	if err := os.Chmod(nfo, 0); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(nfo, 0o644) })
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, f.series.ID)
	if it.Title != "Show" || len(it.ProviderIDs) != 0 || f.tmdb.matches != 0 {
		t.Errorf("an unreadable .nfo read as none: %q ids %v, the provider asked %d time(s)", it.Title, it.ProviderIDs, f.tmdb.matches)
	}
	f.svc.mu.Lock()
	waits := f.svc.retries[f.series.ID]
	f.svc.mu.Unlock()
	if waits != 1 {
		t.Errorf("the lookup was not put off for later (%d retries)", waits)
	}
	// Readable again: it is the metadata.
	if err := os.Chmod(nfo, 0o644); err != nil {
		t.Fatal(err)
	}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	f.leftAsDescribed("readable again")
}
