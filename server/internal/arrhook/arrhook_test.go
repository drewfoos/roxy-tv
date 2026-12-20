package arrhook

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

func TestResolve(t *testing.T) {
	roots := []string{`D:\media\tv`, `D:\media\movies`}
	existing := map[string]bool{
		filepath.FromSlash(`D:/media/tv/Show (2020)/Season 01/Show - S01E01.mkv`): true,
		filepath.FromSlash(`D:/media/movies/Film (2019)/Film.mkv`):                true,
	}
	exists := func(p string) bool { return existing[p] }

	// Explicit mapping wins.
	got, ok := Resolve("/data/media/tv/Show (2020)/Season 01/Show - S01E01.mkv", []PathMapping{{From: "/data/media", To: `D:\media`}}, roots, exists)
	if !ok || got != filepath.FromSlash(`D:/media/tv/Show (2020)/Season 01/Show - S01E01.mkv`) {
		t.Fatalf("mapping: got %q ok=%v", got, ok)
	}
	// No mapping: the suffix that exists under a root.
	got, ok = Resolve("/srv/stuff/tv/Show (2020)/Season 01/Show - S01E01.mkv", nil, roots, exists)
	if !ok || got != filepath.FromSlash(`D:/media/tv/Show (2020)/Season 01/Show - S01E01.mkv`) {
		t.Fatalf("suffix: got %q ok=%v", got, ok)
	}
	// Already local.
	got, ok = Resolve(`D:\media\movies\Film (2019)\Film.mkv`, nil, roots, exists)
	if !ok || got != filepath.FromSlash(`D:/media/movies/Film (2019)/Film.mkv`) {
		t.Fatalf("local: got %q ok=%v", got, ok)
	}
	// Nothing matches.
	if _, ok = Resolve("/elsewhere/x.mkv", nil, roots, exists); ok {
		t.Fatal("unrelated path resolved")
	}
}

func TestPayloadShapes(t *testing.T) {
	var p payload
	body := `{"EventType":"Download","Series":{"Title":"Show","Path":"/data/tv/Show"},"Episodes":[{"SeasonNumber":1,"EpisodeNumber":3}],"EpisodeFile":{"RelativePath":"Season 01/Show - S01E03.mkv"}}`
	if err := json.Unmarshal([]byte(body), &p); err != nil {
		t.Fatal(err)
	}
	if p.title() != "Show S1 E3" {
		t.Errorf("title = %q", p.title())
	}
	if got := p.absolute(*p.EpisodeFile); got != "/data/tv/Show/Season 01/Show - S01E03.mkv" {
		t.Errorf("absolute = %q", got)
	}
	var m payload
	if err := json.Unmarshal([]byte(`{"eventType":"MovieFileDelete","movie":{"title":"Film","folderPath":"/data/movies/Film"},"movieFile":{"path":"/data/movies/Film/Film.mkv"}}`), &m); err != nil {
		t.Fatal(err)
	}
	if m.title() != "Film" || m.absolute(*m.MovieFile) != "/data/movies/Film/Film.mkv" {
		t.Errorf("movie: %q %q", m.title(), m.absolute(*m.MovieFile))
	}
}

// A webhook must not name a library root (or "/") as a series folder, nor climb out of
// a root with "..".
func TestResolveRefusesRootsAndDotDot(t *testing.T) {
	roots := []string{"/mnt/media/TV"}
	exists := func(string) bool { return true }
	if got, ok := Resolve("/", nil, roots, exists); ok && got == "/mnt/media/TV" {
		t.Fatalf("\"/\" resolved to the root")
	}
	if _, ok := Resolve("/mnt/media/TV/../../etc/passwd", nil, roots, func(p string) bool { return p == "/mnt/media/TV/../../etc/passwd" }); ok {
		t.Fatal("dot-dot escaped the root")
	}
	if !rootOrAbove("/mnt/media/TV", roots) || !rootOrAbove("/mnt/media", roots) || rootOrAbove("/mnt/media/TV/Show", roots) {
		t.Fatal("rootOrAbove")
	}
}

// Exactly one mapping applies, the longest From matching the path as sent, whatever the
// list order; a later mapping never matches the rewritten path.
func TestResolveMappingsLongestOnlyAnyOrder(t *testing.T) {
	roots := []string{"/mnt/media/tv", "/mnt/a", "/mnt/x"}
	all := func(string) bool { return true }
	overlapping := []PathMapping{{From: "/data", To: "/mnt/a"}, {From: "/data/tv", To: "/mnt/media/tv"}}
	chaining := []PathMapping{{From: "/data", To: "/mnt/x"}, {From: "/mnt/x/tv", To: "/mnt/media/tv"}}
	reversed := func(m []PathMapping) []PathMapping { return []PathMapping{m[1], m[0]} }
	cases := []struct {
		name     string
		mappings []PathMapping
		want     string
	}{
		{"overlapping", overlapping, "/mnt/media/tv/Show/x.mkv"},
		{"overlapping reversed", reversed(overlapping), "/mnt/media/tv/Show/x.mkv"},
		{"chaining", chaining, "/mnt/x/tv/Show/x.mkv"},
		{"chaining reversed", reversed(chaining), "/mnt/x/tv/Show/x.mkv"},
	}
	for _, c := range cases {
		got, ok := Resolve("/data/tv/Show/x.mkv", c.mappings, roots, all)
		if !ok || got != filepath.FromSlash(c.want) {
			t.Errorf("%s: got %q ok=%v, want %q", c.name, got, ok, c.want)
		}
	}
	// A From must end on a folder boundary: /data/tvshows is not under /data/tv.
	got, ok := Resolve("/data/tvshows/x.mkv", overlapping, roots, all)
	if !ok || got != filepath.FromSlash("/mnt/a/tvshows/x.mkv") {
		t.Errorf("boundary: got %q ok=%v", got, ok)
	}
}

// The same folder name in two libraries: the folder above it in the arr path picks the
// library; when nothing does, nothing is resolved (a folder delete must not guess).
func TestResolveSameFolderInTwoLibraries(t *testing.T) {
	roots := []string{"/m/TV", "/m/Anime"}
	exists := func(p string) bool {
		return p == filepath.FromSlash("/m/TV/Avatar") || p == filepath.FromSlash("/m/Anime/Avatar")
	}
	cases := []struct {
		in, want string
		ok       bool
	}{
		{"/data/Anime/Avatar", "/m/Anime/Avatar", true},
		{"/data/anime/Avatar", "/m/Anime/Avatar", true},
		{"/data/TV/Avatar", "/m/TV/Avatar", true},
		{"/data/other/Avatar", "", false},
		{"/Avatar", "", false},
	}
	for _, c := range cases {
		for _, rs := range [][]string{roots, {roots[1], roots[0]}} {
			got, ok := Resolve(c.in, nil, rs, exists)
			want := ""
			if c.want != "" {
				want = filepath.FromSlash(c.want)
			}
			if ok != c.ok || got != want {
				t.Errorf("%s with roots %v: got %q ok=%v, want %q ok=%v", c.in, rs, got, ok, want, c.ok)
			}
		}
	}
}

// "deletedFiles" is a list on an import (what an upgrade replaced) and true / false on
// SeriesDelete and MovieDelete. Read as a list only, a delete notice was "bad JSON":
// the title stayed in the library after Sonarr or Radarr deleted it. And false means the
// files are still on disk, so the title stays.
func TestTitleDeleteNotice(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	folder := filepath.Join(lib.Root, "Film (2000)")
	if err := st.UpsertItem(ctx, &model.Item{ID: "m", GUID: "g-m", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"}); err != nil {
		t.Fatal(err)
	}
	if err := st.ReplaceSource(ctx, &model.MediaSource{ID: "src", ItemID: "m", IsPrimary: true,
		Parts: []model.MediaPart{{ID: "part", Path: filepath.Join(folder, "Film.mkv")}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	s := New(st, library.New(st, nil, nil))
	files := func() int {
		paths, err := st.ListPartPaths(ctx, lib.ID)
		if err != nil {
			t.Fatal(err)
		}
		return len(paths)
	}
	notice := func(deletedFiles string) string {
		body := fmt.Sprintf(`{"eventType":"MovieDelete","movie":{"title":"Film","folderPath":%q},"deletedFiles":%s}`, folder, deletedFiles)
		ev, err := s.Handle(ctx, "radarr", []byte(body))
		if err != nil {
			t.Fatalf("deletedFiles %s: %v", deletedFiles, err)
		}
		return ev.Result
	}
	if got := notice("false"); !strings.HasPrefix(got, "kept") || files() != 1 {
		t.Fatalf("files left on disk: result %q, %d file(s) recorded; want it kept", got, files())
	}
	if got := notice("true"); got != "removed 1 file(s)" || files() != 0 {
		t.Fatalf("files deleted: result %q, %d file(s) recorded; want it removed", got, files())
	}

	// The list form still reads (an upgrade names the file it replaced).
	var p payload
	if err := json.Unmarshal([]byte(`{"eventType":"Download","isUpgrade":true,"deletedFiles":[{"path":"/data/a.mkv"}]}`), &p); err != nil || len(p.DeletedFiles.Files) != 1 || p.DeletedFiles.Kept {
		t.Fatalf("list form: %+v err %v", p.DeletedFiles, err)
	}
	// Anything else under that name is still an error, not silently nothing.
	if err := json.Unmarshal([]byte(`{"deletedFiles":"yes"}`), &p); err == nil {
		t.Fatal("a string was accepted")
	}
}

// deleteWorld is a show of two episodes on the disk and in the library, a service whose
// looks after a delete notice come at looks, and what the rule reads of the library
// folder (drive) as a stand-in.
type deleteWorld struct {
	s        *Service
	st       *store.Store
	lib      *model.Library
	folder   string
	drive    *atomic.Value
	ep       func(n int) string
	recorded func() []string
	notice   func() string
	waitFor  func(what string, ok func() bool)
}

func newDeleteWorld(t *testing.T, looks ...time.Duration) *deleteWorld {
	t.Helper()
	ctx, stop := context.WithCancel(context.Background())
	was, identity := titleDeleteLooks, rootIdentity
	titleDeleteLooks = looks
	// What the library folder is, as the stand-in says (read by the looks while they run).
	drive := &atomic.Value{}
	drive.Store("the drive")
	rootIdentity = func(string) (string, error) { return drive.Load().(string), nil }
	t.Cleanup(func() { stop(); safe.WaitForWork(5 * time.Second); titleDeleteLooks, rootIdentity = was, identity })

	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "TV", Kind: model.KindSeries, Root: t.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	folder := filepath.Join(lib.Root, "Show (2020)")
	season := filepath.Join(folder, "Season 01")
	if err := os.MkdirAll(season, 0o755); err != nil {
		t.Fatal(err)
	}
	w := &deleteWorld{st: st, lib: lib, folder: folder, drive: drive}
	w.ep = func(n int) string { return filepath.Join(season, fmt.Sprintf("Show - S01E%02d.mkv", n)) }
	sid := "series"
	for i, it := range []*model.Item{
		{ID: sid, GUID: "g-series", LibraryID: lib.ID, Type: model.TypeSeries, Title: "Show"},
		{ID: "e1", GUID: "g-e1", LibraryID: lib.ID, Type: model.TypeEpisode, Title: "One", ParentID: &sid},
		{ID: "e2", GUID: "g-e2", LibraryID: lib.ID, Type: model.TypeEpisode, Title: "Two", ParentID: &sid},
	} {
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
		if i == 0 {
			continue
		}
		if err := os.WriteFile(w.ep(i), []byte("video"), 0o644); err != nil {
			t.Fatal(err)
		}
		id := fmt.Sprint(i)
		if err := st.ReplaceSource(ctx, &model.MediaSource{ID: "src" + id, ItemID: it.ID, IsPrimary: true,
			Parts: []model.MediaPart{{ID: "part" + id, Path: w.ep(i)}}}, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	w.s = New(st, library.New(st, nil, nil)).Under(ctx)
	w.recorded = func() []string {
		paths, err := st.PartPathsUnder(context.Background(), folder)
		if err != nil {
			t.Fatal(err)
		}
		return paths
	}
	w.notice = func() string {
		body := fmt.Sprintf(`{"eventType":"SeriesDelete","series":{"title":"Show","path":%q},"deletedFiles":true}`, folder)
		ev, err := w.s.Handle(context.Background(), "sonarr", []byte(body))
		if err != nil {
			t.Fatal(err)
		}
		return ev.Result
	}
	w.waitFor = func(what string, ok func() bool) {
		t.Helper()
		for end := time.Now().Add(3 * time.Second); !ok(); time.Sleep(5 * time.Millisecond) {
			if time.Now().After(end) {
				t.Fatalf("%s: never (recorded %v)", what, w.recorded())
			}
		}
	}
	return w
}

// Sonarr and Radarr send "deleted with its files" before they delete anything, and say
// nothing more when the delete then fails (the audit's rig: the folders made read-only,
// Sonarr logged "Access to the path ... is denied" and the episode stayed on disk). Every
// file under the folder was dropped at the notice: a file still on the disk was out of the
// library until the next full scan, up to 12 hours. Now each goes once it is gone; a file
// the arr did not delete stays; and nothing goes while the library folder is not itself.
func TestTitleDeleteWhoseFilesStayed(t *testing.T) {
	ctx := context.Background()
	w := newDeleteWorld(t, 20*time.Millisecond, 60*time.Millisecond, 150*time.Millisecond)

	// The notice comes while both files are on the disk: nothing goes yet.
	if got := w.notice(); got != "removed 0 file(s); 2 still on disk, each removed once it is gone" || len(w.recorded()) != 2 {
		t.Fatalf("notice before the delete: %q, recorded %v; want both kept until they are gone", got, w.recorded())
	}
	// The arr deletes one; the other it cannot.
	if err := os.Remove(w.ep(1)); err != nil {
		t.Fatal(err)
	}
	w.waitFor("the deleted file dropped", func() bool { return len(w.recorded()) == 1 })
	w.waitFor("the looks over", func() bool { _, busy := w.s.looking.Load(w.folder); return !busy })
	if got := w.recorded(); len(got) != 1 || got[0] != w.ep(2) {
		t.Fatalf("after the looks: %v, want the file still on disk kept", got)
	}
	if it, err := w.st.GetItem(ctx, "e2"); err != nil || it == nil {
		t.Fatalf("the episode still on disk lost its item: %v %v", it, err)
	}

	// The library folder is another directory than the one scanned (the drive away,
	// Docker's stand-in in its place): a file not found there is not gone.
	if err := w.st.SetLibraryRootIdentity(ctx, w.lib.ID, "the drive"); err != nil {
		t.Fatal(err)
	}
	w.drive.Store("a stand-in")
	if err := os.Remove(w.ep(2)); err != nil {
		t.Fatal(err)
	}
	if got := w.notice(); got != "removed 0 file(s); 1 still on disk, each removed once it is gone" || len(w.recorded()) != 1 {
		t.Fatalf("library folder not itself: %q, recorded %v; want nothing removed", got, w.recorded())
	}
	// The drive back: the file really is gone, and goes.
	w.drive.Store("the drive")
	w.waitFor("the gone file dropped once the drive is back", func() bool { return len(w.recorded()) == 0 })
	if got := w.notice(); got != "ignored: unknown folder" {
		t.Fatalf("a notice for a folder with nothing recorded: %q", got)
	}
}

// A second notice for a folder whose looks are under way (the title added and deleted
// again) starts them over: their next look may be half an hour off.
func TestASecondDeleteNoticeLooksAgainSoon(t *testing.T) {
	w := newDeleteWorld(t, 20*time.Millisecond, time.Hour)
	if got := w.notice(); !strings.Contains(got, "2 still on disk") {
		t.Fatalf("first notice: %q", got)
	}
	time.Sleep(100 * time.Millisecond) // the first look is over; the next is an hour off
	if got := w.notice(); !strings.Contains(got, "2 still on disk") {
		t.Fatalf("second notice: %q", got)
	}
	for _, n := range []int{1, 2} {
		if err := os.Remove(w.ep(n)); err != nil {
			t.Fatal(err)
		}
	}
	w.waitFor("the files dropped by the looks begun again", func() bool { return len(w.recorded()) == 0 })
}
