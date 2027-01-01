package manga

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"github.com/roxy-media/roxy/server/internal/imaging"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"math/rand/v2"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/manga/mangatest"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

type world struct {
	t    *testing.T
	st   *store.Store
	root string
	svc  *Service
	said *fakeDetails
}

type fakeDetails struct {
	asked []string
	known map[string]*metadata.Manga
	err   error
}

func (f *fakeDetails) Manga(_ context.Context, title string, year int) (*metadata.Manga, error) {
	f.asked = append(f.asked, title)
	return f.known[title], f.err
}

func (f *fakeDetails) Picture(_ context.Context, address string) ([]byte, error) {
	if strings.Contains(address, "gone") {
		return nil, errors.New("gone")
	}
	return mangatest.PNG(20, 30, 9), nil
}

func newWorld(t *testing.T) *world {
	t.Helper()
	root := mediaDir(t)
	data := t.TempDir()
	safefs.Init(data)
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	if err := st.CreateUser(context.Background(), &model.User{ID: "alice", Name: "alice", Role: model.RoleBasic}); err != nil {
		t.Fatal(err)
	}
	if err := EnsureFolders(context.Background(), st, []string{root}); err != nil {
		t.Fatal(err)
	}
	said := &fakeDetails{known: map[string]*metadata.Manga{}}
	return &world{t: t, st: st, root: root, said: said, svc: New(st, filepath.Join(data, "art"), said)}
}

// scope is alice's own profile.
func (w *world) scope() string {
	w.t.Helper()
	id, err := w.st.DefaultProfileID(context.Background(), "alice")
	if err != nil || id == "" {
		w.t.Fatal("no profile", err)
	}
	return id
}

func (w *world) volume(rel string, n, wide, high int) {
	w.t.Helper()
	pages := mangatest.Pages(n, wide, high, func(i int) string { return fmt.Sprintf("%s/%03d.png", filepath.Base(rel), i) })
	mangatest.Write(w.t, filepath.Join(w.root, rel), mangatest.RAR(pages))
}

func (w *world) scan() FolderResult {
	w.t.Helper()
	if err := w.svc.Scan(context.Background()); err != nil {
		w.t.Fatal(err)
	}
	st := w.svc.Status()
	if len(st.Folders) != 1 || st.Scanning {
		w.t.Fatalf("status %+v", st)
	}
	return st.Folders[0]
}

func (w *world) shelf() *store.MangaShelf {
	w.t.Helper()
	l, err := w.st.MangaShelfOf(context.Background(), w.scope(), "")
	if err != nil {
		w.t.Fatal(err)
	}
	return l
}

func (w *world) say() string {
	var out []string
	l := w.shelf()
	for _, m := range l.Series {
		s := m.Title
		for _, e := range l.Editions[m.ID] {
			s += " {" + e.Kind + " " + e.Name + ":"
			for _, v := range e.Volumes {
				s += " " + v.Name + ";"
			}
			s += "}"
		}
		out = append(out, s)
	}
	return strings.Join(out, "\n")
}

func TestScanMakesALibraryOfTheFolders(t *testing.T) {
	w := newWorld(t)
	w.volume("Akira (1982)/Akira Vol 10.cbz", 3, 6, 9)
	w.volume("Akira (1982)/Akira Vol 02.cbz", 2, 6, 9)
	w.volume("Akira (1982)/[Alt Edition]/Akira v01 [VIZ Media].cbz", 2, 6, 9)
	w.volume("Akira (1982)/[Extras]/Akira Club.cbz", 2, 6, 9)
	mangatest.Write(t, filepath.Join(w.root, "The Tower (2010)/The Tower v01.cbz"), mangatest.ZIP(append(
		mangatest.Pages(7, 2, 9000, func(i int) string { return fmt.Sprintf("%03d.png", i) }), // past what the server resizes
		mangatest.Pages(3, 6, 60, func(i int) string { return fmt.Sprintf("%03d.png", i+7) })...)))
	w.volume("Loose Book v03.cbz", 2, 6, 9)
	mangatest.Write(t, filepath.Join(w.root, "Akira (1982)/Akira Vol 03.cbz"), []byte("half a file"))
	mangatest.Write(t, filepath.Join(w.root, "Akira (1982)/notes.txt"), []byte("x"))
	mangatest.Write(t, filepath.Join(w.root, ".trash/Old v01.cbz"), []byte("x"))
	res := w.scan()
	if res.Added != 6 || res.Failed != 1 || len(res.Problems) != 1 || !strings.Contains(res.Problems[0], "not a ZIP or RAR") {
		t.Fatalf("%+v", res)
	}
	want := `Akira {main Main edition: Volume 2; Volume 10;} {other VIZ Media: Volume 1;} {extra Extras: Club;}
Loose Book {main Main edition: Volume 3;}
The Tower {main Main edition: Volume 1;}`
	if got := w.say(); got != want {
		t.Errorf("got\n%s\nwant\n%s", got, want)
	}
	l := w.shelf()
	if m := l.Series[0]; m.Year != 1982 || m.Volumes != 2 || m.Cover == "" || !w.svc.Art().Has(m.Cover) {
		t.Errorf("%+v", m)
	}
	if v := l.Editions[l.Series[2].ID][0].Volumes[0]; !v.Strip || v.Pages != 10 || v.Cover == "" {
		t.Errorf("a strip is not seen as one: %+v", v)
	}
	if l.Editions[l.Series[0].ID][0].Volumes[0].Strip {
		t.Error("pages are seen as a strip")
	}
	// Nothing changed: nothing is read again, the damaged one is still told of.
	if res := w.scan(); res.Added+res.Updated+res.Moved+res.Missing != 0 || res.Failed != 1 {
		t.Errorf("a second pass: %+v", res)
	}
}

// The first piece of a strip is most often a title on black: its cover is a stretch with
// something drawn on it.
func TestAStripsCoverShowsSomething(t *testing.T) {
	w := newWorld(t)
	pieces := mangatest.Pages(12, 60, 600, func(i int) string { return fmt.Sprintf("%03d.png", i) })
	pieces[0].Data = mangatest.PNG(60, 600, 0)
	drawn := image.NewRGBA(image.Rect(0, 0, 60, 600))
	for y := range 600 {
		for x := range 60 {
			drawn.Set(x, y, color.RGBA{uint8(x * 4), uint8(y * 7), uint8((x ^ y) * 3), 255})
		}
	}
	var b bytes.Buffer
	if err := png.Encode(&b, drawn); err != nil {
		t.Fatal(err)
	}
	pieces[7].Data = b.Bytes()
	mangatest.Write(t, filepath.Join(w.root, "The Tower/The Tower v01.cbz"), mangatest.ZIP(pieces))
	w.scan()
	l := w.shelf()
	data, err := os.ReadFile(w.svc.Art().Path(l.Editions[l.Series[0].ID][0].Volumes[0].Cover))
	if err != nil {
		t.Fatal(err)
	}
	img, _, err := imaging.Decode(data)
	if err != nil {
		t.Fatal(err)
	}
	if got := img.Bounds(); got.Dy()*2 != got.Dx()*3 || muchToSee(img, got) < 0.2 {
		t.Errorf("the cover is %v with %.2f to see", got, muchToSee(img, got))
	}
}

func TestReadingFollowsTheFile(t *testing.T) {
	w := newWorld(t)
	ctx := context.Background()
	w.volume("Akira (1982)/Akira v01.cbz", 5, 6, 9)
	w.volume("Akira (1982)/Akira v02.cbz", 6, 6, 9)
	w.scan()
	l := w.shelf()
	v := l.Editions[l.Series[0].ID][0].Volumes[0]
	if _, err := w.st.SaveMangaProgress(ctx, w.scope(), v.ID, model.MangaProgress{Page: 3, ReadAt: time.Now()}); err != nil {
		t.Fatal(err)
	}
	now := func() model.MangaVolume {
		t.Helper()
		for _, es := range w.shelf().Editions {
			for _, e := range es {
				for _, v := range e.Volumes {
					if v.Progress != nil && v.Progress.Page == 3 {
						return v
					}
				}
			}
		}
		return model.MangaVolume{}
	}
	// Renamed, and put in another folder.
	if err := os.MkdirAll(filepath.Join(w.root, "Akira"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(filepath.Join(w.root, "Akira (1982)/Akira v01.cbz"), filepath.Join(w.root, "Akira/Akira Volume 7.cbz")); err != nil {
		t.Fatal(err)
	}
	if res := w.scan(); res.Moved != 1 || res.Missing != 0 || res.Added != 0 {
		t.Errorf("moved: %+v", res)
	}
	if got := now(); got.ID != v.ID || got.Name != "Volume 7" {
		t.Errorf("after the move: %+v", got)
	}
	// A better copy put in its place.
	w.volume("Akira/Akira Volume 7.cbz", 8, 7, 10)
	if res := w.scan(); res.Updated != 1 || res.Added != 0 {
		t.Errorf("replaced: %+v", res)
	}
	if got := now(); got.ID != v.ID || got.Pages != 8 {
		t.Errorf("after a new copy: %+v", got)
	}
	// Gone, then back.
	p := filepath.Join(w.root, "Akira/Akira Volume 7.cbz")
	if err := os.Rename(p, p+".away"); err != nil {
		t.Fatal(err)
	}
	if res := w.scan(); res.Missing != 1 {
		t.Errorf("gone: %+v", res)
	}
	if now().ID != "" || len(w.shelf().Series) != 1 {
		t.Error("a volume whose file is gone is still shown")
	}
	if err := os.Rename(p+".away", p); err != nil {
		t.Fatal(err)
	}
	w.scan()
	if now().ID != v.ID {
		t.Error("a volume that came back lost its reading")
	}
}

func TestAFolderTakenOutAndAddedAgainHasItsReading(t *testing.T) {
	w := newWorld(t)
	ctx := context.Background()
	w.volume("Akira (1982)/Akira v01.cbz", 5, 6, 9)
	w.scan()
	l := w.shelf()
	id := l.Editions[l.Series[0].ID][0].Volumes[0].ID
	if _, err := w.st.SaveMangaProgress(ctx, w.scope(), id, model.MangaProgress{Page: 2, ReadAt: time.Now()}); err != nil {
		t.Fatal(err)
	}
	folders, _ := w.st.MangaFolders(ctx)
	if err := w.st.DeleteMangaFolder(ctx, folders[0].ID); err != nil {
		t.Fatal(err)
	}
	if any, _ := w.st.MangaAny(ctx); any {
		t.Error("the volumes stayed")
	}
	if err := EnsureFolders(ctx, w.st, []string{w.root}); err != nil {
		t.Fatal(err)
	}
	w.scan()
	l = w.shelf()
	if v := l.Editions[l.Series[0].ID][0].Volumes[0]; v.Progress == nil || v.Progress.Page != 2 {
		t.Errorf("%+v", v)
	}
}

func TestADriveThatIsNotThereChangesNothing(t *testing.T) {
	w := newWorld(t)
	w.volume("Akira (1982)/Akira v01.cbz", 5, 6, 9)
	w.scan()
	away := w.root + "-away"
	if err := os.Rename(w.root, away); err != nil {
		t.Fatal(err)
	}
	if res := w.scan(); res.LeftAlone == "" || res.Missing != 0 {
		t.Errorf("no folder: %+v", res)
	}
	if err := os.Mkdir(w.root, 0o755); err != nil { // what a mount point is without its drive
		t.Fatal(err)
	}
	if res := w.scan(); res.LeftAlone == "" || res.Missing != 0 {
		t.Errorf("an empty folder: %+v", res)
	}
	if len(w.shelf().Series) != 1 {
		t.Error("the library was emptied")
	}
	if err := os.Remove(w.root); err == nil {
		_ = os.Rename(away, w.root)
	}
}

func TestTheSameFileTwice(t *testing.T) {
	w := newWorld(t)
	w.volume("A/A v01.cbz", 3, 6, 9)
	data, err := os.ReadFile(filepath.Join(w.root, "A/A v01.cbz"))
	if err != nil {
		t.Fatal(err)
	}
	mangatest.Write(t, filepath.Join(w.root, "B/B v01.cbz"), data)
	if res := w.scan(); res.Added != 2 {
		t.Fatalf("%+v", res)
	}
	if len(w.shelf().Series) != 2 {
		t.Error("one of the two is not shown")
	}
	for _, d := range []string{"A/A v01.cbz", "B/B v01.cbz"} {
		if err := os.Remove(filepath.Join(w.root, d)); err != nil {
			t.Fatal(err)
		}
	}
	w.volume("C/C v01.cbz", 4, 6, 9)
	if res := w.scan(); res.Missing != 2 {
		t.Errorf("both are gone: %+v", res)
	}
}

// A cover in colour is the series' own and stands in for one that is not, in the same
// volume of another edition.
func TestCoversInColourAreSharedAndPreferred(t *testing.T) {
	w := newWorld(t)
	red := image.NewPaletted(image.Rect(0, 0, 60, 90), color.Palette{color.RGBA{200, 20, 20, 255}})
	var b bytes.Buffer
	if err := png.Encode(&b, red); err != nil {
		t.Fatal(err)
	}
	coloured := func(rel string, n int) {
		pages := mangatest.Pages(n, 60, 90, func(i int) string { return fmt.Sprintf("%s %03d.png", rel, i) })
		pages[0].Data = b.Bytes()
		mangatest.Write(t, filepath.Join(w.root, rel), mangatest.ZIP(pages))
	}
	coloured("Akira/Akira v01.cbz", 3)
	w.volume("Akira/Akira v02.cbz", 4, 60, 90)
	w.volume("Akira/Akira v03.cbz", 5, 60, 90)
	coloured("Akira/[Alt Edition]/Akira v02.cbz", 6)
	w.said.known["Akira"] = &metadata.Manga{ID: 7, Title: "Akira", Cover: "https://x/c.png"}
	w.scan()
	l := w.shelf()
	eds := l.Editions[l.Series[0].ID]
	main, other := eds[0].Volumes, eds[1].Volumes
	if l.Series[0].Cover != main[0].Cover {
		t.Error("the volume's own cover is not the series'")
	}
	if main[1].Cover != other[0].Cover {
		t.Error("volume 2 does not show the cover its other edition has")
	}
	if main[2].Cover == "" || main[2].Cover == main[1].Cover {
		t.Errorf("volume 3 has no other: it keeps its first page: %q", main[2].Cover)
	}
}

func TestDetailsAreAskedOnce(t *testing.T) {
	w := newWorld(t)
	w.volume("Akira (1982)/Akira v01.cbz", 3, 6, 9)
	w.volume("Akira - Colored/Akira v01.cbz", 4, 6, 9)
	w.volume("Zine/Zine v01.cbz", 5, 6, 9)
	w.said.known["Akira"] = &metadata.Manga{ID: 7, Title: "AKIRA", OriginalTitle: "Akira", Overview: "Neo-Tokyo.", Year: 1982, Status: "Finished", Score: 8.4, Color: "#aa0000",
		Cover: "https://x/c.png", Banner: "https://x/gone.png", Genres: []string{"Action"}, Authors: []model.MangaPerson{{Name: "Katsuhiro Otomo", Role: "Story & Art"}}, Anime: []int{47}}
	borrowed := *w.said.known["Akira"]
	borrowed.Borrowed = true
	w.said.known["Akira - Colored"] = &borrowed
	w.scan()
	w.scan()
	if got := strings.Join(w.said.asked, ","); got != "Akira,Akira - Colored,Zine" {
		t.Errorf("asked %s", got)
	}
	l := w.shelf()
	var titles []string
	for _, m := range l.Series {
		titles = append(titles, m.Title)
	}
	if got := strings.Join(titles, ","); got != "AKIRA,Akira - Colored,Zine" {
		t.Errorf("titles %s", got)
	}
	if m := l.Series[0]; m.AniListID != 7 || m.Overview == "" || m.Score != 8.4 || m.Banner != "" || len(m.Authors) != 1 || len(m.Genres) != 1 || len(m.Anime) != 1 {
		t.Errorf("%+v", m)
	}
	own := func(m model.MangaSeries) string { return l.Editions[m.ID][0].Volumes[0].Cover }
	if m := l.Series[0]; m.Cover == own(m) || !w.svc.Art().Has(m.Cover) {
		t.Errorf("AniList's cover is not used: %q", m.Cover)
	}
	if m := l.Series[1]; m.Cover != own(m) {
		t.Error("a series with another's details has the other's cover too")
	}
	if m := l.Series[2]; m.AniListID != 0 || m.Genres == nil || m.Authors == nil {
		t.Errorf("a series AniList does not know: %+v", m)
	}
}

// A backup holds the database and no pictures: after a restore every cover was gone, and
// stayed gone, as neither the files nor what was asked of them had changed.
func TestPicturesThatAreLostAreMadeAgain(t *testing.T) {
	w := newWorld(t)
	w.volume("Frieren/Frieren v01.cbr", 3, 200, 300)
	w.volume("Akira/Akira v01.cbr", 3, 200, 300)
	w.said.known["Frieren"] = &metadata.Manga{ID: 1, Title: "Frieren", Cover: "https://pictures/cover", Banner: "https://pictures/banner"}
	w.scan()
	inUse := func() map[string]bool {
		t.Helper()
		all, err := w.st.MangaArtInUse(context.Background())
		if err != nil || len(all) < 2 {
			t.Fatalf("%d pictures in use, %v", len(all), err)
		}
		return all
	}
	before := inUse()
	if err := os.RemoveAll(w.svc.art.Dir()); err != nil {
		t.Fatal(err)
	}
	if res := w.scan(); res.Updated != 2 || res.Added != 0 {
		t.Errorf("read again: %+v", res)
	}
	after := inUse()
	for hash := range before {
		if !after[hash] || !w.svc.art.Has(hash) {
			t.Errorf("picture %s is not there again", hash)
		}
	}
	if len(w.said.asked) != 3 { // (Akira is not known there, and has no picture to lose)
		t.Errorf("asked of %v", w.said.asked)
	}
	// And once they are there, nothing is read or asked again.
	if res := w.scan(); res.Updated != 0 || len(w.said.asked) != 3 {
		t.Errorf("read again with nothing lost: %+v, asked of %v", res, w.said.asked)
	}
}

// With AniList away the rest is not held up, and the details in hand stay.
func TestALostPictureAniListDoesNotGiveKeepsTheDetails(t *testing.T) {
	w := newWorld(t)
	w.volume("Frieren/Frieren v01.cbr", 3, 200, 300)
	w.said.known["Frieren"] = &metadata.Manga{ID: 1, Title: "Frieren: Beyond Journey\u2019s End", Cover: "https://pictures/cover"}
	w.scan()
	if err := os.RemoveAll(w.svc.art.Dir()); err != nil {
		t.Fatal(err)
	}
	w.said.err = errors.New("away")
	w.scan()
	w.scan()
	if len(w.said.asked) != 2 {
		t.Errorf("asked of %v: a question that failed waits its time", w.said.asked)
	}
	if l := w.shelf(); len(l.Series) != 1 || l.Series[0].Title != "Frieren: Beyond Journey\u2019s End" {
		t.Errorf("the details went with the picture: %+v", l.Series)
	}
}

func TestDetailsThatFailAreLeftForLater(t *testing.T) {
	w := newWorld(t)
	for i := range 6 {
		w.volume(fmt.Sprintf("S%d/S%d v01.cbz", i, i), 3+i, 6, 9)
	}
	w.said.err = errors.New("away")
	w.scan()
	if len(w.said.asked) != givesUpAfter {
		t.Errorf("asked %d times while AniList is away", len(w.said.asked))
	}
	if len(w.shelf().Series) != 6 {
		t.Error("the series are not shown without their details")
	}
}

func TestEnsureFoldersLeavesOverlapsAndRemovedOnes(t *testing.T) {
	w := newWorld(t)
	ctx := context.Background()
	other := t.TempDir()
	if err := w.st.SetRootRemoved(ctx, other, true); err != nil {
		t.Fatal(err)
	}
	if err := EnsureFolders(ctx, w.st, []string{w.root, filepath.Join(w.root, "Akira"), filepath.Dir(w.root), other}); err != nil {
		t.Fatal(err)
	}
	if fs, _ := w.st.MangaFolders(ctx); len(fs) != 1 {
		t.Errorf("%+v", fs)
	}
}

// A copy is no wider than asked for, and never heavier than the page it is made of.
func TestASmallPage(t *testing.T) {
	w := newWorld(t)
	rnd := rand.New(rand.NewPCG(1, 2))
	img := image.NewRGBA(image.Rect(0, 0, 900, 1200))
	for i := range img.Pix {
		img.Pix[i] = uint8(rnd.Uint32())
	}
	var page bytes.Buffer
	if err := jpeg.Encode(&page, img, nil); err != nil {
		t.Fatal(err)
	}
	for width, want := range map[int]int{160: 160, 640: 640, 900: 900, 1080: 900} {
		small, err := w.svc.Small(context.Background(), page.Bytes(), width)
		if err != nil {
			t.Fatal(err)
		}
		if c, err := jpeg.DecodeConfig(bytes.NewReader(small)); err != nil || c.Width != want {
			t.Errorf("%d: %+v %v", width, c, err)
		}
		if width >= 900 && !bytes.Equal(small, page.Bytes()) {
			t.Errorf("%d: made again, though it is no wider", width)
		}
	}
	light := mangatest.PNG(1000, 1500, 9) // one colour: nothing packs it better
	if small, err := w.svc.Small(context.Background(), light, 640); err != nil || !bytes.Equal(small, light) {
		t.Errorf("a heavier copy: %d bytes of %d, %v", len(small), len(light), err)
	}
}
