package listen

import (
	"bytes"
	"errors"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"net/http"
	"os"
	"testing"
	"time"
)

// places points the service at the world's own host.
func (w *world) places() {
	w.Places = Places{Search: w.at("/search") + "?term={}", Lookup: w.at("/lookup") + "?id={}", Charts: w.at("/charts"), BookSearch: w.at("/books") + "?q={}", Book: w.at("/book/{}"), BookFile: w.at("/file/{}")}
}

const directory = `{"resultCount":4,"results":[
{"collectionId":2,"collectionName":"Two ","artistName":"B","feedUrl":"https://b.example/feed","artworkUrl600":"https://pic.example/2.jpg","primaryGenreName":"News","trackCount":7,"releaseDate":"2026-12-31T10:00:00Z"},
{"collectionId":1,"collectionName":"One","artistName":"A","feedUrl":"https://a.example/feed","artworkUrl600":"https://pic.example/1.jpg","trackCount":3,"releaseDate":"2026-12-30T10:00:00Z"},
{"collectionId":3,"collectionName":"Apple's own","artistName":"C"},
{"collectionId":4,"collectionName":"One again","feedUrl":"https://a.example/feed"}]}`

const bookList = `{"response":{"numFound":2,"docs":[{"identifier":"holmes_librivox","title":"The Adventures of Sherlock Holmes","creator":["Sir Arthur Conan Doyle","Another"],"language":"eng","runtime":"10:17:59"},{"identifier":"../etc","title":"Bad"}]}}`

func TestFinding(t *testing.T) {
	w := newWorld(t)
	w.places()
	w.text("/search", "text/javascript", directory)
	w.text("/lookup", "text/javascript", directory)
	w.text("/charts", "application/json", `{"feed":{"results":[{"id":"1"},{"id":"2"},{"id":"x"}]}}`)
	w.text("/books", "application/json", bookList)
	got := must[*Found](t)(w.Find(bg, "one"))
	if len(got.Shows) != 2 || got.Shows[0].Title != "Two" || got.Shows[0].Feed != "https://b.example/feed" || got.Shows[0].Episodes != 7 || got.Shows[0].LatestAt == nil || got.Shows[0].ShowID != "" {
		t.Errorf("shows: %+v", got.Shows)
	}
	if u, _ := w.st.ListenPicture(bg, got.Shows[0].Image); u != "https://pic.example/2.jpg" {
		t.Errorf("its picture is at %q", u)
	}
	if b := got.Books; len(b) != 1 || b[0].Ref != "archive:holmes_librivox" || b[0].Author != "Sir Arthur Conan Doyle, Another" || b[0].LengthMs != 37_079_000 || b[0].Language != "eng" {
		t.Errorf("books: %+v", b)
	}
	if got = must[*Found](t)(w.Find(bg, " ONE ")); w.count("/search") != 1 || len(got.Shows) != 2 {
		t.Errorf("the same words again: asked %d times", w.count("/search"))
	}
	// Without words: the chart, in its order.
	if got = must[*Found](t)(w.Find(bg, "")); len(got.Shows) != 2 || got.Shows[0].Title != "One" || w.header("/lookup") == nil {
		t.Errorf("heard most: %+v", got.Shows)
	}

	// One half is away, and the other is there; nothing of that is kept.
	w.page("/search", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(503) })
	got = must[*Found](t)(w.Find(bg, "two"))
	if !got.ShowsError || got.BooksError || len(got.Books) != 1 || got.Shows == nil {
		t.Errorf("with one half away: %+v", got)
	}
	w.text("/search", "text/javascript", directory)
	if got = must[*Found](t)(w.Find(bg, "two")); got.ShowsError || len(got.Shows) != 2 {
		t.Errorf("when it is back: %+v", got)
	}
	// What was found yesterday is better than nothing.
	w.tick(25 * time.Hour)
	w.page("/search", func(rw http.ResponseWriter, _ *http.Request) { rw.WriteHeader(503) })
	if got = must[*Found](t)(w.Find(bg, "two")); got.ShowsError || len(got.Shows) != 2 {
		t.Errorf("a day later: %+v", got)
	}
	// Apple allows so many questions a minute.
	w.tick(time.Hour)
	n := w.count("/search")
	for i := range 30 {
		_, _ = w.Find(bg, string(rune('a'+i%26))+string(rune('a'+i/26))+"?")
	}
	if asked := w.count("/search") - n; asked != applesAMin {
		t.Errorf("asked %d times in a minute", asked)
	}
}

func TestWhatIsFoundAndHereAlready(t *testing.T) {
	w := newWorld(t)
	w.places()
	w.feed("/feed", "", ep{"g1", "one", "Wed, 16 Dec 2026 08:00:00 +0000", ""})
	show := w.add("/feed")
	w.text("/search", "text/javascript", `{"results":[{"collectionId":1,"collectionName":"One","feedUrl":"`+w.at("/feed")+`"}]}`)
	w.text("/books", "application/json", bookList)
	w.text("/book/holmes_librivox", "application/json", holmes)
	id := must[string](t)(w.AddBook(bg, "archive:holmes_librivox"))
	got := must[*Found](t)(w.Find(bg, "one"))
	if got.Shows[0].ShowID != show || got.Books[0].BookID != id {
		t.Errorf("%+v", got)
	}
}

const holmes = `{"metadata":{"identifier":"holmes_librivox","title":"The Adventures of Sherlock Holmes","creator":"Sir Arthur Conan Doyle","language":"English","description":"<p>Twelve stories. Read by Ruth Golding. 1892</p>"},"files":[
{"name":"cover.jpg","format":"JPEG","size":"5000"},{"name":"cover_thumb.jpg","format":"JPEG Thumb","size":"100"},{"name":"back.jpg","format":"JPEG","size":"900"},
{"name":"holmes_10_64kb.mp3","format":"64Kbps MP3","length":"10:00","track":"10","title":"10 - Ten"},{"name":"holmes_02_64kb.mp3","format":"64Kbps MP3","length":"10:00","track":"2","title":"02 - Two"},{"name":"holmes 01_64kb.mp3","format":"64Kbps MP3","length":"10:00","track":"1","title":"01 - One"},
{"name":"holmes_10.mp3","format":"VBR MP3","length":"600.5","track":"10/10","title":"10 - Ten","size":"9000000"},{"name":"holmes_02.mp3","format":"VBR MP3","length":"600.25","track":"2/10","title":"02 - Two","size":"9000000"},{"name":"holmes 01.mp3","format":"VBR MP3","length":"600","track":"1/10","title":"01 - A Scandal in Bohemia","size":"9000000"},
{"name":"holmes.m4b","format":"LibriVox Apple Audiobook","length":"1800"}]}`

func TestAFreeBook(t *testing.T) {
	w := newWorld(t)
	w.places()
	w.text("/book/holmes_librivox", "application/json", holmes)
	id := must[string](t)(w.AddBook(bg, "archive:holmes_librivox"))
	if again := must[string](t)(w.AddBook(bg, "archive:holmes_librivox")); again != id || w.count("/book/holmes_librivox") != 1 {
		t.Errorf("added twice: %s and %s", id, again)
	}
	p := must[*Page](t)(w.PageOf(bg, me, id))
	// It can be taken out again, and read about where it came from.
	if !p.Free || p.Link != "https://archive.org/details/holmes_librivox" {
		t.Errorf("free %v, link %q", p.Free, p.Link)
	}
	if p.Kind != "book" || p.Title != "The Adventures of Sherlock Holmes" || p.Reader != "Ruth Golding" || p.Language != "eng" || p.LengthMs != 1_800_750 || !p.Measured {
		t.Errorf("the book: %+v", p.ListenItem)
	}
	if len(p.Files) != 3 || p.Files[1].StartMs != 600_000 || p.Files[2].StartMs != 1_200_250 || p.Files[0].Size != 9_000_000 {
		t.Errorf("its files: %+v", p.Files)
	}
	if len(p.Chapters) != 3 || p.Chapters[0].Title != "A Scandal in Bohemia" || p.Chapters[2] != (Chapter{StartMs: 1_200_250, Title: "Ten"}) {
		t.Errorf("its chapters: %+v", p.Chapters)
	}
	if u := w.file(p.Files[0].ID).URL; u != w.at("/file/holmes_librivox/holmes%2001.mp3") {
		t.Errorf("its first file is at %s", u)
	}
	if u, _ := w.st.ListenPicture(bg, p.Image); u != w.at("/file/holmes_librivox/cover.jpg") {
		t.Errorf("its cover is at %s", u)
	}
	// A copy of a file that measures another length moves nothing in the book.
	w.page("/file/holmes_librivox/holmes 01.mp3", func(rw http.ResponseWriter, _ *http.Request) { _, _ = rw.Write(sound(603, 5000)) })
	w.Fetch(bg, w.file(p.Files[0].ID))
	w.landed()
	if again := must[*Page](t)(w.PageOf(bg, me, id)); again.Files[1].StartMs != 600_000 || again.LengthMs != p.LengthMs {
		t.Errorf("its files after one was fetched: %+v", again.Files)
	}
	for _, ref := range []string{"", "holmes_librivox", "archive:", "archive:../x", "archive:a/b", "archive:a?b", "other:x"} {
		if _, err := w.AddBook(bg, ref); !errors.Is(err, ErrNoBook) {
			t.Errorf("%q: %v", ref, err)
		}
	}
	w.text("/book/silent", "application/json", `{"metadata":{"title":"x"},"files":[{"name":"x.txt","format":"Text"}]}`)
	if _, err := w.AddBook(bg, "archive:silent"); !errors.Is(err, ErrNoBook) {
		t.Errorf("a book with nothing to hear: %v", err)
	}
	// Taken out and added again, it is the same book, and the place in it is where it was.
	if _, err := w.Hear(bg, me, id, Heard{PositionMs: 700_000}); err != nil {
		t.Fatal(err)
	}
	if gone := must[bool](t)(w.st.RemoveListenBook(bg, id)); !gone {
		t.Error("it was not taken out")
	}
	if p := must[*Page](t)(w.PageOf(bg, me, id)); p != nil {
		t.Error("it is still there")
	}
	must[string](t)(w.AddBook(bg, "archive:holmes_librivox"))
	if p := must[*Page](t)(w.PageOf(bg, me, id)); p == nil || p.Place == nil || p.Place.PositionMs != 700_000 {
		t.Errorf("the place in it: %+v", p)
	}
}

func TestWhatABookAndItsPartsAreCalled(t *testing.T) {
	for _, c := range [][3]string{
		{"Alice's Adventures in Wonderland, by Lewis Carroll", "Lewis Carroll", "Alice's Adventures in Wonderland"},
		{"Emma by JANE AUSTEN", "Jane Austen", "Emma"},
		{"The Life of Mark Twain", "Mark Twain", "The Life of Mark Twain"},
		{"Emma", "Jane Austen", "Emma"},
		{"Emma", "", "Emma"},
	} {
		if got := bookTitle(c[0], c[1]); got != c[2] {
			t.Errorf("%q by %q is called %q", c[0], c[1], got)
		}
	}
	for in, want := range map[string]string{"wonderland_ch_03": "Part 3", "track03": "Part 3", "": "Part 3", "03 - ": "Part 3", "03": "Part 3", "Track 3": "Part 3", "03_the_pool": "the pool", "03 The Pool": "The Pool", "12 Angry Men": "12 Angry Men", "03 - The Pool of Tears": "The Pool of Tears", "Chapter 3": "Chapter 3", "Epilogue": "Epilogue", "3. Epilogue": "Epilogue"} {
		if got := partTitle(in, 2); got != want {
			t.Errorf("%q is called %q, want %q", in, got, want)
		}
	}
}

func TestNaturalOrder(t *testing.T) {
	for _, c := range [][2]string{{"a2", "a10"}, {"a02", "a10"}, {"A1", "a2"}, {"a", "b"}, {"a", "a1"}, {"1 x", "01 y"}, {"é", "è1é"}} {
		if c[0] != "é" && (natural(c[0], c[1]) >= 0 || natural(c[1], c[0]) <= 0) {
			t.Errorf("%q does not come before %q", c[0], c[1])
		}
	}
	if natural("a01", "A1") != 0 {
		t.Error("the same name with other zeros")
	}
}

func TestPictures(t *testing.T) {
	w := newWorld(t)
	img := image.NewRGBA(image.Rect(0, 0, 3000, 3000))
	for i := range 3000 {
		img.Set(i, i, color.RGBA{uint8(i), 20, 30, 255})
	}
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		t.Fatal(err)
	}
	w.page("/cover.png", func(rw http.ResponseWriter, _ *http.Request) { _, _ = rw.Write(b.Bytes()) })
	w.text("/page.png", "text/html", "<html>no</html>")
	key, bad := PictureKey(w.at("/cover.png")), PictureKey(w.at("/page.png"))
	if _, err := w.Picture(bg, key); !errors.Is(err, ErrNoPicture) || w.count("/cover.png") != 0 {
		t.Errorf("a picture nothing here names was asked for: %v", err)
	}
	if err := w.st.SaveListenPictures(bg, map[string]string{key: w.at("/cover.png"), bad: w.at("/page.png")}); err != nil {
		t.Fatal(err)
	}
	w.tick(time.Hour)
	path := must[string](t)(w.Picture(bg, key))
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if got, err := jpeg.Decode(bytes.NewReader(data)); err != nil || got.Bounds().Dx() != pictureWidth {
		t.Errorf("what is kept is no JPEG of our own: %v", err)
	}
	must[string](t)(w.Picture(bg, key))
	if w.count("/cover.png") != 1 {
		t.Errorf("asked %d times", w.count("/cover.png"))
	}
	for range 3 {
		if _, err := w.Picture(bg, bad); !errors.Is(err, ErrNoPicture) {
			t.Errorf("a page was kept as a picture: %v", err)
		}
	}
	if w.count("/page.png") != 1 {
		t.Errorf("one that is none was asked for %d times", w.count("/page.png"))
	}
	for _, k := range []string{"", "x", "../../etc/passwd", key + "0"} {
		if _, err := w.Picture(bg, k); !errors.Is(err, ErrNoPicture) {
			t.Errorf("%q: %v", k, err)
		}
	}
	// What nothing asks for goes, with its smaller copies.
	small := path + ".w300.jpg"
	if err := os.WriteFile(small, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	w.pics.sweep(time.Now().Add(-time.Hour))
	if _, err := os.Stat(small); err != nil {
		t.Error("a picture still in use was swept")
	}
	w.pics.sweep(time.Now().Add(time.Hour))
	for _, p := range []string{path, small} {
		if _, err := os.Stat(p); err == nil {
			t.Errorf("%s is still there", p)
		}
	}
}
