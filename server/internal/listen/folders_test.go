package listen

import (
	"fmt"
	"image"
	"image/png"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// Which files are one book.
func TestWhatIsOneBook(t *testing.T) {
	const mb = 1 << 20
	for name, c := range map[string]struct {
		files map[string]int64 // path: size in MB
		want  string           // place: files; …
	}{
		"a folder with one file":             {map[string]int64{"Herbert/Dune/Dune.m4b": 600}, "Herbert/Dune: Dune.m4b"},
		"a folder of chapters":               {map[string]int64{"Herbert/Dune/01.mp3": 30, "Herbert/Dune/02.mp3": 30, "Herbert/Dune/10.mp3": 30}, "Herbert/Dune: 01.mp3, 02.mp3, 10.mp3"},
		"discs":                              {map[string]int64{"Dune/CD 2/01.mp3": 30, "Dune/CD 1/02.mp3": 30, "Dune/CD 1/01.mp3": 30, "Dune/CD 10/01.mp3": 30}, "Dune: 01.mp3, 02.mp3, 01.mp3, 01.mp3"},
		"discs named for the book":           {map[string]int64{"Dune/Dune (Disc 1)/01.mp3": 30, "Dune/Dune (Disc 2)/01.mp3": 30}, "Dune: 01.mp3, 01.mp3"},
		"two plays in parts are two":         {map[string]int64{"Shakespeare/Henry IV Part 1/a.mp3": 30, "Shakespeare/Henry IV Part 2/a.mp3": 30}, "Shakespeare/Henry IV Part 1: a.mp3; Shakespeare/Henry IV Part 2: a.mp3"},
		"an author's books beside another":   {map[string]int64{"Herbert/Dune.m4b": 600, "Herbert/Messiah.m4b": 300, "Herbert/Heretics.m4b": 300}, "Herbert/Dune.m4b: Dune.m4b; Herbert/Heretics.m4b: Heretics.m4b; Herbert/Messiah.m4b: Messiah.m4b"},
		"a large file is one, whatever kind": {map[string]int64{"Herbert/Dune.mp3": 600, "Herbert/Messiah.mp3": 300}, "Herbert/Dune.mp3: Dune.mp3; Herbert/Messiah.mp3: Messiah.mp3"},
		"a book in two large parts":          {map[string]int64{"Herbert/Dune/Dune - Part 1.m4b": 600, "Herbert/Dune/Dune - Part 2.m4b": 300}, "Herbert/Dune: Dune - Part 1.m4b, Dune - Part 2.m4b"},
		"parts, beside other books":          {map[string]int64{"Dune (1 of 2).m4b": 600, "Dune (2 of 2).m4b": 300, "Emma.m4b": 300}, "Dune (1 of 2).m4b: Dune (1 of 2).m4b, Dune (2 of 2).m4b; Emma.m4b: Emma.m4b"},
		"a series is not one book":           {map[string]int64{"X/Book 1.m4b": 600, "X/Book 2.m4b": 300}, "X/Book 1.m4b: Book 1.m4b; X/Book 2.m4b: Book 2.m4b"},
		"files at the top are each one":      {map[string]int64{"Emma.mp3": 90, "Dune.mp3": 90, "Persuasion.mp3": 90}, "Dune.mp3: Dune.mp3; Emma.mp3: Emma.mp3; Persuasion.mp3: Persuasion.mp3"},
		"chapters with an extra folder":      {map[string]int64{"Dune/1.mp3": 30, "Dune/2.mp3": 30, "Dune/3.mp3": 30, "Dune/Extras/talk.mp3": 30}, "Dune: 1.mp3, 2.mp3, 3.mp3; Dune/Extras: talk.mp3"},
		"a file beside an author's folders":  {map[string]int64{"Herbert/Emma.mp3": 30, "Herbert/Dune/1.mp3": 30, "Herbert/Dune/2.mp3": 30}, "Herbert/Emma.mp3: Emma.mp3; Herbert/Dune: 1.mp3, 2.mp3"},
		"deeper: a series":                   {map[string]int64{"Herbert/Dune Saga/1 - Dune/a1.mp3": 30, "Herbert/Dune Saga/1 - Dune/a2.mp3": 30, "Herbert/Dune Saga/2 - Messiah/m.m4b": 30}, "Herbert/Dune Saga/1 - Dune: a1.mp3, a2.mp3; Herbert/Dune Saga/2 - Messiah: m.m4b"},
		"nothing":                            {nil, ""},
	} {
		var files []onDisk
		for rel, size := range c.files {
			files = append(files, onDisk{path: "/b/" + rel, rel: rel, size: size * mb})
		}
		sortByName(files)
		var got []string
		for _, b := range shelve(files, nil) {
			var names []string
			for _, f := range b.files {
				names = append(names, f.name())
			}
			got = append(got, b.place+": "+strings.Join(names, ", "))
		}
		if s := strings.Join(got, "; "); s != c.want {
			t.Errorf("%s:\n got %s\nwant %s", name, s, c.want)
		}
	}
}

func TestWhatNamesSayOfABook(t *testing.T) {
	for place, want := range map[string]model.ListenItem{
		"Frank Herbert/Dune": {Title: "Dune", Author: "Frank Herbert"},
		"Frank Herbert/Dune Saga/Book 1 - Dune (1965) {Simon Vance}": {Title: "Dune", Author: "Frank Herbert", Series: "Dune Saga", SeriesPart: "1", Year: 1965},
		"Frank Herbert/1965 - Dune [Unabridged]":                     {Title: "Dune", Author: "Frank Herbert", Year: 1965},
		"Frank Herbert/Dune Saga/02. Dune Messiah":                   {Title: "Dune Messiah", Author: "Frank Herbert", Series: "Dune Saga", SeriesPart: "2"},
		"Frank Herbert - Dune":                                       {Title: "Dune", Author: "Frank Herbert"},
		"Dune":                                                       {Title: "Dune"},
		"George Orwell/1984":                                         {Title: "1984", Author: "George Orwell"},
		"Arthur C. Clarke/2001 - A Space Odyssey":                    {Title: "A Space Odyssey", Author: "Arthur C. Clarke", Year: 2001}, // (its tags say better)
		"Frank Herbert/{x}":                                          {Title: "01", Author: "Frank Herbert"},
	} {
		if got := (onShelf{place: place, files: []onDisk{{rel: place + "/01.mp3"}}}).called(); !reflect.DeepEqual(got, want) {
			t.Errorf("%s:\n got %+v\nwant %+v", place, got, want)
		}
	}
	if got := (onShelf{place: "Herbert/Dune_Saga (1 of 2).m4b", alone: true, files: []onDisk{{rel: "Herbert/Dune_Saga (1 of 2).m4b"}}}).called(); got.Title != "Dune Saga" || got.Author != "Herbert" {
		t.Errorf("a file: %+v", got)
	}
}

// books is a folder of audiobooks on a disk of the test's own.
type books struct {
	*world
	root string
	id   int64
}

func newBooks(t *testing.T) *books {
	w := newWorld(t)
	b := &books{world: w, root: filepath.Join(t.TempDir(), "books")}
	b.ok(os.Mkdir(b.root, 0o755))
	b.ok(EnsureFolders(bg, w.st, []string{b.root}))
	safefs.SetMediaRoots([]string{b.root})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	b.id = must[[]model.ListenFolder](t)(w.st.ListenFolders(bg))[0].ID
	return b
}

func (b *books) ok(err error) {
	b.t.Helper()
	if err != nil {
		b.t.Fatal(err)
	}
}

// put writes a file that says of itself: how long it is, its tags and its chapters.
func (b *books) put(rel string, seconds int, tags, more string) {
	b.t.Helper()
	path := filepath.Join(b.root, rel)
	b.ok(os.MkdirAll(filepath.Dir(path), 0o755))
	if more == "" {
		more = `"chapters":[]`
	}
	b.ok(os.WriteFile(path, fmt.Appendf(nil, "PROBE:{\"format\":{\"format_name\":\"mp3\",\"duration\":\"%d\",\"tags\":{%s}},\"streams\":[{\"index\":0,\"codec_type\":\"audio\",\"tags\":{\"language\":\"eng\"}}],%s}\n", seconds, tags, more), 0o644))
}

func (b *books) scan() FolderResult {
	b.t.Helper()
	b.ok(b.ScanFolders(bg))
	st := b.FoldersStatus()
	if st.Scanning || len(st.Folders) != 1 || st.FinishedAt == nil || st.Error != "" {
		b.t.Fatalf("the reading: %+v", st)
	}
	return st.Folders[0]
}

func (b *books) all() map[string]model.ListenItem {
	out := map[string]model.ListenItem{}
	for _, m := range must[[]model.ListenItem](b.t)(b.st.ListenBooks(bg, me)) {
		out[m.Title] = m
	}
	return out
}

func TestAFolderOfAudiobooks(t *testing.T) {
	b := newBooks(t)
	b.put("Frank Herbert/Dune/01 - Arrakis.mp3", 600, `"album":"Dune (Unabridged)","artist":"Frank Herbert","composer":"Simon Vance","title":"Arrakis","date":"1965-08-01"`, "")
	b.put("Frank Herbert/Dune/02 - Muad'Dib.mp3", 900, `"album":"Dune (Unabridged)","artist":"Frank Herbert","title":"Muad'Dib"`, "")
	b.put("Jane Austen/Emma.m4b", 3600, `"title":"Emma","album_artist":"Jane Austen","comment":"A novel. 0:30:00 it turns."`, `"chapters":[{"start_time":"0","tags":{"title":"One"}},{"start_time":"1800","tags":{"title":"Two"}}]`)
	b.put("Jane Austen/Persuasion.m4b", 3600, ``, "")
	b.ok(os.WriteFile(filepath.Join(b.root, "Frank Herbert/Dune/notes.txt"), []byte("x"), 0o644))
	b.put(".trash/Old.mp3", 60, "", "")

	if r := b.scan(); r.Files != 4 || r.Added != 3 || r.Updated+r.Moved+r.Missing+r.Failed != 0 || r.LeftAlone != "" {
		t.Errorf("the first reading: %+v", r)
	}
	all := b.all()
	dune := must[*Page](t)(b.PageOf(bg, me, all["Dune"].ID))
	if dune == nil || dune.Author != "Frank Herbert" || dune.Reader != "Simon Vance" || dune.Year != 1965 || dune.Language != "eng" || dune.LengthMs != 1_500_000 || !dune.Measured || dune.Kind != "book" {
		t.Fatalf("Dune: %+v", dune)
	}
	if want := []Chapter{{StartMs: 0, Title: "Arrakis"}, {StartMs: 600_000, Title: "Muad'Dib"}}; !reflect.DeepEqual(dune.Chapters, want) {
		t.Errorf("its chapters: %+v", dune.Chapters)
	}
	if len(dune.Files) != 2 || dune.Files[1].StartMs != 600_000 || dune.Files[1].Kind != "audio/mpeg" || b.file(dune.Files[1].ID).Path != filepath.Join(b.root, "Frank Herbert/Dune/02 - Muad'Dib.mp3") {
		t.Errorf("its files: %+v", dune.Files)
	}
	emma := must[*Page](t)(b.PageOf(bg, me, all["Emma"].ID))
	if emma.Free || emma.Link != "" {
		t.Errorf("a book of a folder's goes with its files: free %v, link %q", emma.Free, emma.Link)
	}
	if emma == nil || len(emma.Chapters) != 2 || emma.Chapters[1].Title != "Two" || len(emma.Notes) != 1 || emma.Files[0].Kind != "audio/mp4" {
		t.Errorf("Emma: %+v", emma)
	}
	if p := all["Persuasion"]; p.Author != "Jane Austen" {
		t.Errorf("one that says nothing of itself: %+v", p)
	}

	// Nothing has changed, and nothing is read.
	if r := b.scan(); r.Added+r.Updated+r.Moved+r.Missing != 0 || b.FoldersStatus().Total != 0 {
		t.Errorf("read again: %+v, %d books", r, b.FoldersStatus().Total)
	}
	// A book that is moved is the same one, and the place in it is where it was.
	b.hear(dune.ID, 700_000)
	b.ok(os.MkdirAll(filepath.Join(b.root, "Herbert, Frank"), 0o755))
	b.ok(os.Rename(filepath.Join(b.root, "Frank Herbert/Dune"), filepath.Join(b.root, "Herbert, Frank/Dune")))
	if r := b.scan(); r.Moved != 1 || r.Added+r.Missing != 0 {
		t.Errorf("moved: %+v", r)
	}
	if p := must[*Page](t)(b.PageOf(bg, me, dune.ID)); p == nil || p.Place == nil || p.Place.PositionMs != 700_000 || b.file(p.Files[0].ID).Path != filepath.Join(b.root, "Herbert, Frank/Dune/01 - Arrakis.mp3") {
		t.Errorf("after it was moved: %+v", p)
	}
	// So is one whose files changed where it lies.
	b.put("Jane Austen/Emma.m4b", 3700, `"title":"Emma","artist":"Jane Austen"`, "")
	if r := b.scan(); r.Updated != 1 || r.Added+r.Missing+r.Moved != 0 {
		t.Errorf("changed: %+v", r)
	}
	if e := b.all()["Emma"]; e.ID != emma.ID || e.LengthMs != 3_700_000 {
		t.Errorf("after it changed: %+v", e)
	}
	// One that is gone is hidden, and back when its files are.
	away := filepath.Join(t.TempDir(), "Persuasion.m4b")
	b.ok(os.Rename(filepath.Join(b.root, "Jane Austen/Persuasion.m4b"), away))
	if r := b.scan(); r.Missing != 1 {
		t.Errorf("gone: %+v", r)
	}
	if _, there := b.all()["Persuasion"]; there {
		t.Error("a book that is gone is still shown")
	}
	b.ok(os.Rename(away, filepath.Join(b.root, "Jane Austen/Persuasion.m4b")))
	if r := b.scan(); r.Updated != 1 || b.all()["Persuasion"].ID != all["Persuasion"].ID {
		t.Errorf("back: %+v", r)
	}
	// Ninety days later it is forgotten.
	b.ok(os.Rename(filepath.Join(b.root, "Jane Austen/Persuasion.m4b"), away))
	b.scan()
	b.tick(91 * 24 * time.Hour)
	b.scan()
	if n := len(must[[]any](t)(known(b))); n != 2 {
		t.Errorf("%d books are known", n)
	}

	// The folder taken out and added again: the same books, and the places in them.
	b.ok(b.st.DeleteListenFolder(bg, b.id))
	if len(b.all()) != 0 {
		t.Error("its books are still there")
	}
	b.ok(EnsureFolders(bg, b.st, []string{b.root}))
	b.scan()
	if p := must[*Page](t)(b.PageOf(bg, me, b.all()["Dune"].ID)); p == nil || p.Place == nil || p.Place.PositionMs != 700_000 {
		t.Errorf("added again: %+v", p)
	}
}

func known(b *books) ([]any, error) {
	all, err := b.st.ListenFolderBooks(bg, b.id)
	return make([]any, len(all)), err
}

func (b *books) hear(id string, at int64) {
	b.t.Helper()
	_, err := b.Hear(bg, me, id, Heard{PositionMs: at})
	b.ok(err)
}

// A drive that is not there looks like an empty folder. A folder that is the same one, and is
// empty, has lost its books.
func TestAnEmptyFolderAndAMissingDrive(t *testing.T) {
	b := newBooks(t)
	b.put("Emma.m4b", 3600, `"title":"Emma"`, "")
	b.scan()
	b.ok(os.Rename(b.root, b.root+"-away"))
	if r := b.scan(); r.LeftAlone == "" || len(b.all()) != 1 {
		t.Errorf("with no folder: %+v", r)
	}
	b.ok(os.Mkdir(b.root, 0o755))
	if r := b.scan(); r.LeftAlone == "" || r.Missing != 0 || len(b.all()) != 1 {
		t.Errorf("with another, empty one in its place: %+v", r)
	}
	b.ok(os.Remove(b.root))
	b.ok(os.Rename(b.root+"-away", b.root))
	if r := b.scan(); r.LeftAlone != "" || r.Updated+r.Added != 0 {
		t.Errorf("with the drive back: %+v", r)
	}
	b.ok(os.Remove(filepath.Join(b.root, "Emma.m4b")))
	if r := b.scan(); r.LeftAlone != "" || r.Missing != 1 || len(b.all()) != 0 {
		t.Errorf("emptied: %+v", r)
	}
	// A folder inside it that cannot be read says nothing of what is in it.
	b.put("A/Emma.m4b", 3600, `"title":"Emma"`, "")
	b.put("B/Dune.m4b", 3600, `"title":"Dune"`, "")
	b.scan()
	b.ok(os.Chmod(filepath.Join(b.root, "A"), 0))
	defer os.Chmod(filepath.Join(b.root, "A"), 0o755)
	if os.Getuid() == 0 {
		t.Skip("root reads every folder")
	}
	if r := b.scan(); r.Missing != 0 || len(b.all()) != 2 {
		t.Errorf("with a folder that cannot be read: %+v", r)
	}
}

func TestFilesThatAreNoBook(t *testing.T) {
	b := newBooks(t)
	b.put("Dune/1.mp3", 600, `"title":"One"`, "")
	b.ok(os.WriteFile(filepath.Join(b.root, "Dune/2.mp3"), []byte("PK\x03\x04 an archive"), 0o644))
	b.ok(os.WriteFile(filepath.Join(b.root, "Broken.m4b"), []byte("nothing of use"), 0o644))
	r := b.scan()
	if r.Added != 1 || r.Failed != 2 || len(r.Problems) != 2 {
		t.Errorf("%+v", r)
	}
	if s := strings.Join(r.Problems, "|"); !strings.Contains(s, "Dune/2.mp3: it is not what its name says") || !strings.Contains(s, "Broken.m4b: it cannot be played") || strings.Contains(s, b.root) {
		t.Errorf("said of them: %q", s)
	}
	if d := b.all()["Dune"]; d.LengthMs != 600_000 {
		t.Errorf("the rest of the book: %+v", b.all())
	}
	// They are not tried again until they change, and are still said.
	if r := b.scan(); r.Failed != 2 || r.Updated != 0 || b.FoldersStatus().Total != 0 {
		t.Errorf("again: %+v", r)
	}
	b.put("Broken.m4b", 60, `"title":"Mended"`, "")
	if r := b.scan(); r.Failed != 1 || r.Added != 1 || b.all()["Mended"].ID == "" {
		t.Errorf("mended: %+v", r)
	}
}

// Two copies of a book are two books, and neither takes the other's place.
func TestTwoCopiesOfABook(t *testing.T) {
	b := newBooks(t)
	b.put("A/Emma.m4b", 3600, `"title":"Emma"`, "")
	b.put("B/Emma.m4b", 3600, `"title":"Emma"`, "")
	if r := b.scan(); r.Added != 2 {
		t.Errorf("%+v", r)
	}
	ids := map[string]bool{}
	for _, m := range must[[]model.ListenItem](t)(b.st.ListenBooks(bg, me)) {
		ids[m.ID] = true
	}
	if len(ids) != 2 {
		t.Errorf("%d books", len(ids))
	}
	if r := b.scan(); r.Added+r.Updated+r.Moved+r.Missing != 0 {
		t.Errorf("again: %+v", r)
	}
}

// What is written in a book's files goes before the names they lie under.
func TestWhatIsToldOfABook(t *testing.T) {
	read := func(length int64, tags ...string) *probed {
		p := &probed{length: length, picture: -1, tags: map[string]string{}}
		for i := 0; i < len(tags); i += 2 {
			p.tags[tags[i]] = tags[i+1]
		}
		return p
	}
	files := []onDisk{{rel: "someone/rip 7/track_01.mp3"}, {rel: "someone/rip 7/track_02.mp3"}, {rel: "someone/rip 7/track_03.mp3"}}
	got := told(onShelf{place: "someone/rip 7", files: files}, []*probed{
		read(1000, "album", "Dune [Unabridged]", "artist", "Frank Herbert", "title", "Dune", "series", "Dune Saga", "series-part", "1"),
		read(1000, "album", "Dune [Unabridged]", "artist", "Frank Herbert", "title", "Dune", "series", "Dune Saga", "series-part", "1"),
		read(1000, "album", "Unknown Album", "artist", "Various Artists", "title", "Dune"),
	})
	if m := got.Item; m.Title != "Dune" || m.Author != "Frank Herbert" || m.Series != "Dune Saga" || m.SeriesPart != "1" || m.LengthMs != 3000 {
		t.Errorf("%+v", m)
	}
	if len(got.Chapters) != 3 || got.Chapters[2].Title != "Part 3" { // (the title on each is the book's, the names are a ripper's)
		t.Errorf("its chapters: %+v", got.Chapters)
	}
	// Each file has chapters of its own.
	a, b := read(5000), read(5000)
	a.chapters, b.chapters = []Chapter{{Title: "1"}, {StartMs: 2000, Title: "2"}}, []Chapter{{Title: "3"}, {StartMs: 4000, Title: "4"}}
	got = told(onShelf{place: "x/y", files: files[:2]}, []*probed{a, b})
	if c := got.Chapters; len(c) != 4 || c[2] != (Chapter{StartMs: 5000, Title: "3"}) || c[3] != (Chapter{StartMs: 9000, Title: "4"}) {
		t.Errorf("chapters within: %+v", c)
	}
}

func TestTheOrderOfABooksFiles(t *testing.T) {
	file := func(names ...string) (out []onDisk) {
		for _, n := range names {
			out = append(out, onDisk{rel: n + ".mp3"})
		}
		sortByName(out)
		return out
	}
	track := func(files []onDisk, of map[string]string) (out []*probed) {
		for _, f := range files {
			disc, n, _ := strings.Cut(of[f.stem()], ".")
			out = append(out, &probed{tags: map[string]string{"disc": disc, "track": n}})
		}
		return out
	}
	names := func(files []onDisk) string {
		var out []string
		for _, f := range files {
			out = append(out, f.stem())
		}
		return strings.Join(out, " ")
	}
	files := file("Introduction", "Chapter 1", "Chapter 2", "Epilogue")
	inOrder(files, track(files, map[string]string{"Introduction": ".1/4", "Chapter 1": ".2/4", "Chapter 2": ".3/4", "Epilogue": ".4/4"}))
	if got := names(files); got != "Introduction Chapter 1 Chapter 2 Epilogue" {
		t.Errorf("by their own numbers: %s", got)
	}
	files = file("a1", "a2", "a10")
	inOrder(files, track(files, map[string]string{"a1": ".3", "a2": ".2", "a10": ".1"}))
	if got := names(files); got != "a1 a2 a10" {
		t.Errorf("numbered names: %s", got)
	}
	files = file("a", "b", "c")
	inOrder(files, track(files, map[string]string{"a": ".2", "b": ".1", "c": ".1"}))
	if got := names(files); got != "a b c" {
		t.Errorf("numbers that are not each one's own: %s", got)
	}
}

func TestTheCoverOfABook(t *testing.T) {
	b := newBooks(t)
	picture := func(path string, side int) {
		if !filepath.IsAbs(path) {
			path = filepath.Join(b.root, path)
		}
		f, err := os.Create(path)
		b.ok(err)
		b.ok(png.Encode(f, image.NewRGBA(image.Rect(0, 0, side, side))))
		b.ok(f.Close())
	}
	b.put("Emma/Emma.m4b", 3600, `"title":"Emma"`, "")
	picture("Emma/back.png", 900)
	picture("Emma/Cover.png", 300)
	b.scan()
	emma := b.all()["Emma"]
	if at := must[string](t)(b.st.ListenPicture(bg, emma.Image)); !strings.HasSuffix(at, "/Emma/Cover.png") {
		t.Errorf("its cover is %q", at)
	}
	if path := must[string](t)(b.Picture(bg, emma.Image)); path == "" {
		t.Error("it is not had")
	}
	// What is not in a folder of media is not read, whatever a row says.
	outside := filepath.Join(t.TempDir(), "x.png")
	picture(outside, 100)
	at := "own:file:1-1:" + outside
	b.ok(b.st.SaveListenPictures(bg, map[string]string{PictureKey(at): at}))
	if _, err := b.Picture(bg, PictureKey(at)); err == nil {
		t.Error("a picture outside the folders was read")
	}
	// And no feed names one of those.
	f := must[*Feed](t)(ParseFeed(strings.NewReader(`<rss><channel><title>x</title><itunes:image xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" href="own:file:1-1:/etc/passwd"/></channel></rss>`), nil))
	if f.Image != "" {
		t.Errorf("a feed's picture is at %q", f.Image)
	}
}

func TestFoldersThatAreConfigured(t *testing.T) {
	b := newBooks(t)
	b.ok(b.st.SetRootRemoved(bg, "/media/removed", true))
	b.ok(EnsureFolders(bg, b.st, []string{b.root + "/", b.root + "/inside", "/media/removed", "/media/more"}))
	var roots []string
	for _, f := range must[[]model.ListenFolder](t)(b.st.ListenFolders(bg)) {
		roots = append(roots, f.Root)
	}
	if want := []string{b.root, "/media/more"}; !reflect.DeepEqual(roots, want) {
		t.Errorf("the folders are %v, want %v", roots, want)
	}
}
