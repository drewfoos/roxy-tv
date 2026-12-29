package api

import (
	"bytes"
	"fmt"
	"image/jpeg"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/manga/mangatest"
	"github.com/roxy-media/roxy/server/internal/model"
)

type mangaHomeAnswer struct {
	Continue []model.MangaContinue `json:"continue"`
	Series   []model.MangaSeries   `json:"series"`
}

type mangaSeriesAnswer struct {
	Series   model.MangaSeries    `json:"series"`
	Editions []model.MangaEdition `json:"editions"`
	Choices  model.MangaChoices   `json:"choices"`
	Continue *struct {
		Volume model.MangaVolume `json:"volume"`
		Next   bool              `json:"next"`
	} `json:"continue"`
}

type mangaVolumeAnswer struct {
	Volume   model.MangaVolume    `json:"volume"`
	Pages    [][2]int             `json:"pages"`
	Chapters []model.MangaChapter `json:"chapters"`
	Version  string               `json:"version"`
	Previous *model.MangaVolume   `json:"previous"`
	Next     *model.MangaVolume   `json:"next"`
	Choices  model.MangaChoices   `json:"choices"`
}

// newMangaWorld is a music world with a manga folder: three volumes of Akira, a second
// edition of it, and a strip.
func newMangaWorld(t *testing.T) *musicWorld {
	w := newMusicWorld(t)
	put := func(rel string, n, wide, high int) {
		mangatest.Write(t, filepath.Join(w.outside, rel), mangatest.RAR(mangatest.Pages(n, wide, high, func(i int) string { return fmt.Sprintf("%s/c%03d - %03d.png", rel, i/3+1, i) })))
	}
	put("Akira (1982)/Akira v01.cbz", 6, 6, 9)
	put("Akira (1982)/Akira v02.cbz", 4, 6, 9)
	put("Akira (1982)/Akira v03.cbz", 3, 6, 9)
	put("Akira (1982)/[Alt Edition]/Akira v01.cbz", 5, 6, 9)
	put("Tower/Tower v01.cbz", 9, 6, 90)
	if rec := w.do("POST", "/v1/manga/folders", w.adminTok, map[string]string{"path": w.outside}); rec.Code != 201 {
		t.Fatalf("add folder: %d %s", rec.Code, rec.Body)
	}
	startingUp.Wait()
	return w
}

func (w *musicWorld) mangaAll() mangaHomeAnswer {
	w.t.Helper()
	var h mangaHomeAnswer
	w.get("/v1/manga", w.aliceTok, 200, &h)
	return h
}

// The shelf holds each series once: the edition being read, else the first.
func TestTheMangaShelfHoldsTheEditionBeingRead(t *testing.T) {
	w := newMangaWorld(t)
	type shelf struct {
		Series []struct {
			ID, Title string
			Volumes   []model.MangaVolume
		}
	}
	var s shelf
	w.get("/v1/manga/shelf", w.aliceTok, 200, &s)
	if len(s.Series) != 2 || s.Series[0].Title != "Akira" || len(s.Series[0].Volumes) != 3 || s.Series[0].Volumes[0].Pages != 6 {
		t.Fatalf("%+v", s)
	}
	var one mangaSeriesAnswer
	w.get("/v1/manga/series/"+s.Series[0].ID, w.aliceTok, 200, &one)
	other := one.Editions[1].Volumes[0]
	if rec := w.do("PUT", "/v1/manga/volumes/"+other.ID+"/progress", w.aliceTok, map[string]any{"page": 2}); rec.Code != 200 {
		t.Fatal(rec.Code)
	}
	w.get("/v1/manga/shelf", w.aliceTok, 200, &s)
	if got := s.Series[0].Volumes; len(got) != 1 || got[0].ID != other.ID || got[0].Progress == nil {
		t.Errorf("another edition is being read: %+v", got)
	}
}

// The books of a run come on one picture, drawn by the scan already.
func TestTheBacksOfARunAreOnePicture(t *testing.T) {
	w := newMangaWorld(t)
	var s struct {
		Series []struct {
			Volumes []model.MangaVolume
			Backs   []string
		}
	}
	w.get("/v1/manga/shelf", w.aliceTok, 200, &s)
	if len(s.Series[0].Backs) != 1 {
		t.Fatalf("%+v", s.Series[0].Backs)
	}
	for x, wide := range map[string]int{"1": 3 * 64, "2": 3 * 128} {
		rec := w.do("GET", "/v1/manga/backs/"+s.Series[0].Backs[0]+"?x="+x, w.aliceTok, nil)
		if rec.Code != 200 || !strings.Contains(rec.Header().Get("Cache-Control"), "immutable") {
			t.Fatalf("%d %v", rec.Code, rec.Header())
		}
		if img, err := jpeg.DecodeConfig(rec.Body); err != nil || img.Width != wide || img.Height != wide*240/(3*64) {
			t.Errorf("x%s: %+v %v", x, img, err)
		}
	}
	for _, name := range []string{strings.Repeat("0", 40), "..%2Fart", "x"} {
		if rec := w.do("GET", "/v1/manga/backs/"+name, w.aliceTok, nil); rec.Code != 404 {
			t.Errorf("%s: %d", name, rec.Code)
		}
	}
}

func TestMangaIsReadFromCoverToTheNextVolume(t *testing.T) {
	w := newMangaWorld(t)
	h := w.mangaAll()
	if len(h.Series) != 2 || h.Series[0].Title != "Akira" || h.Series[0].Volumes != 3 || h.Series[0].Read != 0 || len(h.Continue) != 0 {
		t.Fatalf("%+v", h)
	}
	var s mangaSeriesAnswer
	w.get("/v1/manga/series/"+h.Series[0].ID, w.aliceTok, 200, &s)
	if len(s.Editions) != 2 || len(s.Editions[0].Volumes) != 3 || s.Continue != nil {
		t.Fatalf("%+v", s)
	}
	first := s.Editions[0].Volumes[0]
	var v mangaVolumeAnswer
	w.get("/v1/manga/volumes/"+first.ID, w.aliceTok, 200, &v)
	if len(v.Pages) != 6 || v.Pages[0] != [2]int{6, 9} || len(v.Chapters) != 2 || v.Chapters[1].Page != 3 || v.Previous != nil || v.Next == nil || v.Next.Name != "Volume 2" {
		t.Fatalf("%+v", v)
	}
	save := func(id string, body map[string]any, want bool) {
		t.Helper()
		rec := w.do("PUT", "/v1/manga/volumes/"+id+"/progress", w.aliceTok, body)
		if rec.Code != 200 || strings.Contains(rec.Body.String(), "true") != want {
			t.Errorf("progress %v: %d %s", body, rec.Code, rec.Body)
		}
	}
	at := time.Now().Add(-time.Hour).UTC()
	save(first.ID, map[string]any{"page": 3, "readAt": at}, true)
	save(first.ID, map[string]any{"page": 1, "readAt": at.Add(-time.Hour)}, false) // told late
	if h := w.mangaAll(); len(h.Continue) != 1 || h.Continue[0].Next || h.Continue[0].Volume.Progress.Page != 3 {
		t.Errorf("in the middle: %+v", h.Continue)
	}
	save(first.ID, map[string]any{"page": 5, "readAt": at.Add(time.Minute)}, true)
	if h := w.mangaAll(); len(h.Continue) != 1 || !h.Continue[0].Next || h.Continue[0].Volume.Name != "Volume 2" || h.Series[0].Read != 1 {
		t.Errorf("after the last page: %+v", h)
	}
	// Read again from the start: it stays finished.
	save(first.ID, map[string]any{"page": 2, "readAt": at.Add(2 * time.Minute)}, true)
	if h := w.mangaAll(); len(h.Continue) != 1 || h.Continue[0].Volume.ID != first.ID || h.Series[0].Read != 1 {
		t.Errorf("read again: %+v", h)
	}
	for _, body := range []map[string]any{{"page": 6}, {"page": -1}} {
		if rec := w.do("PUT", "/v1/manga/volumes/"+first.ID+"/progress", w.aliceTok, body); rec.Code != 400 {
			t.Errorf("%v: %d", body, rec.Code)
		}
	}
	// A clock that is ahead does not shut out what comes after.
	save(first.ID, map[string]any{"page": 3, "readAt": time.Now().Add(1000 * time.Hour)}, true)
	time.Sleep(5 * time.Millisecond)
	save(first.ID, map[string]any{"page": 4}, true)
	// Another person's reading is their own.
	var admins mangaHomeAnswer
	w.get("/v1/manga", w.adminTok, 200, &admins)
	if len(admins.Continue) != 0 || admins.Series[0].Read != 0 {
		t.Error("the admin sees alice's reading")
	}
}

func TestMangaPagesAreSentAsTheyAre(t *testing.T) {
	w := newMangaWorld(t)
	var s mangaSeriesAnswer
	w.get("/v1/manga/series/"+w.mangaAll().Series[0].ID, w.aliceTok, 200, &s)
	id := s.Editions[0].Volumes[0].ID
	var v mangaVolumeAnswer
	w.get("/v1/manga/volumes/"+id, w.aliceTok, 200, &v)
	page := "/v1/manga/volumes/" + id + "/pages/2"
	rec := w.do("GET", page+"?v="+v.Version, w.aliceTok, nil)
	want := mangatest.Pages(6, 6, 9, func(i int) string { return fmt.Sprintf("Akira (1982)/Akira v01.cbz/c%03d - %03d.png", i/3+1, i) })[2].Data
	if rec.Code != 200 || !bytes.Equal(rec.Body.Bytes(), want) || rec.Header().Get("Content-Type") != "image/png" || !strings.Contains(rec.Header().Get("Cache-Control"), "immutable") || rec.Header().Get("X-Content-Type-Options") != "nosniff" {
		t.Errorf("%d %v", rec.Code, rec.Header())
	}
	if again := w.do("GET", page, w.aliceTok, nil, func(r *http.Request) { r.Header.Set("If-None-Match", rec.Header().Get("ETag")) }); again.Code != 304 {
		t.Errorf("asked again: %d", again.Code)
	}
	if rec := w.do("GET", page+"?v=old", w.aliceTok, nil); strings.Contains(rec.Header().Get("Cache-Control"), "immutable") {
		t.Error("a page asked for by an old version is kept for good")
	}
	for _, n := range []string{"6", "-1", "x", "99999999999999999999"} {
		if rec := w.do("GET", "/v1/manga/volumes/"+id+"/pages/"+n, w.aliceTok, nil); rec.Code != 404 {
			t.Errorf("page %s: %d", n, rec.Code)
		}
	}
	if small := w.do("GET", page+"?w=160&v="+v.Version, w.aliceTok, nil); small.Code != 200 || small.Header().Get("ETag") == rec.Header().Get("ETag") {
		t.Errorf("a small copy: %d %v", small.Code, small.Header())
	}
	// Wider than the page is: the page itself, not a copy that is worse and no lighter.
	if same := w.do("GET", page+"?w=1080&v="+v.Version, w.aliceTok, nil); same.Code != 200 || !bytes.Equal(same.Body.Bytes(), rec.Body.Bytes()) || same.Header().Get("Content-Type") != rec.Header().Get("Content-Type") {
		t.Errorf("as wide as it is: %d %v", same.Code, same.Header())
	}
	for _, bad := range []string{"0", "-5", "x", "5000"} {
		if rec := w.do("GET", page+"?w="+bad, w.aliceTok, nil); rec.Code != 400 {
			t.Errorf("w=%s: %d", bad, rec.Code)
		}
	}
	if rec := w.do("GET", page, "", nil); rec.Code != 401 {
		t.Errorf("signed out: %d", rec.Code)
	}
	if rec := w.do("GET", "/v1/manga/art/"+s.Editions[0].Volumes[0].Cover, w.aliceTok, nil); rec.Code != 200 || rec.Header().Get("Content-Type") != "image/jpeg" {
		t.Errorf("cover: %d", rec.Code)
	}
}

func TestAPageThatIsNoPictureIsNotSent(t *testing.T) {
	w := newMusicWorld(t)
	mangatest.Write(t, filepath.Join(w.outside, "Trap/Trap v01.cbz"), mangatest.ZIP([]mangatest.Entry{
		{Name: "1.png", Data: mangatest.PNG(6, 9, 1)}, {Name: "2.png", Data: []byte("<html><script>alert(1)</script>")}, {Name: "3.png", Data: []byte(`<svg xmlns="http://www.w3.org/2000/svg"/>`)}}))
	if rec := w.do("POST", "/v1/manga/folders", w.adminTok, map[string]string{"path": w.outside}); rec.Code != 201 {
		t.Fatal(rec.Code)
	}
	startingUp.Wait()
	var s mangaSeriesAnswer
	w.get("/v1/manga/series/"+w.mangaAll().Series[0].ID, w.aliceTok, 200, &s)
	for n, want := range []int{200, 422, 422} {
		rec := w.do("GET", fmt.Sprintf("/v1/manga/volumes/%s/pages/%d", s.Editions[0].Volumes[0].ID, n), w.aliceTok, nil)
		if rec.Code != want || want != 200 && rec.Header().Get("Cache-Control") != "no-store" {
			t.Errorf("page %d: %d %v", n, rec.Code, rec.Header())
		}
	}
}

func TestMangaChoicesAndMarks(t *testing.T) {
	w := newMangaWorld(t)
	id := w.mangaAll().Series[0].ID
	var s mangaSeriesAnswer
	w.get("/v1/manga/series/"+id, w.aliceTok, 200, &s)
	at := "/v1/manga/series/" + id + "/choices"
	if rec := w.do("PATCH", at, w.aliceTok, map[string]any{"mode": "double", "direction": "ltr", "shifted": true}); rec.Code != 200 {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	if rec := w.do("PATCH", at, w.aliceTok, map[string]any{"favorite": true, "editionId": s.Editions[1].ID}); rec.Code != 200 {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	for _, bad := range []map[string]any{{"mode": "upside-down"}, {"direction": "up"}, {"editionId": "nosuch"}} {
		if rec := w.do("PATCH", at, w.aliceTok, bad); rec.Code != 400 {
			t.Errorf("%v: %d", bad, rec.Code)
		}
	}
	w.get("/v1/manga/series/"+id, w.aliceTok, 200, &s)
	if want := (model.MangaChoices{Mode: "double", Direction: "ltr", Shifted: true, EditionID: s.Editions[1].ID, Favorite: true}); s.Choices != want || !s.Series.Favorite {
		t.Errorf("%+v", s.Choices)
	}
	var ids []string
	for _, v := range s.Editions[0].Volumes {
		ids = append(ids, v.ID)
	}
	if rec := w.do("POST", "/v1/manga/read", w.aliceTok, map[string]any{"volumes": ids[:2], "read": true}); rec.Code != 204 {
		t.Fatal(rec.Code)
	}
	if h := w.mangaAll(); h.Series[0].Read != 2 || len(h.Continue) != 1 || h.Continue[0].Volume.ID != ids[2] {
		t.Errorf("two read: %+v", h)
	}
	if rec := w.do("POST", "/v1/manga/read", w.aliceTok, map[string]any{"volumes": ids, "read": false}); rec.Code != 204 {
		t.Fatal(rec.Code)
	}
	if h := w.mangaAll(); h.Series[0].Read != 0 || len(h.Continue) != 0 {
		t.Errorf("none read: %+v", h)
	}
}

func TestMangaFolders(t *testing.T) {
	w := newMangaWorld(t)
	for _, p := range []string{"", "manga", filepath.Join(w.outside, "Akira (1982)"), filepath.Dir(w.outside), w.outside, "/etc", filepath.Join(w.outside, "Tower/Tower v01.cbz")} {
		if rec := w.do("POST", "/v1/manga/folders", w.adminTok, map[string]string{"path": p}); rec.Code != 400 {
			t.Errorf("%q: %d", p, rec.Code)
		}
	}
	var list struct {
		Folders []struct {
			ID        int64 `json:"id"`
			Volumes   int   `json:"volumes"`
			Reachable bool  `json:"reachable"`
		} `json:"folders"`
	}
	w.get("/v1/manga/folders", w.adminTok, 200, &list)
	var picker struct {
		Dirs []struct {
			Name   string
			Comics int
		}
	}
	if w.get("/v1/library/browse?path="+url.QueryEscape(w.outside), w.adminTok, 200, &picker); len(picker.Dirs) != 2 || picker.Dirs[0].Comics != 4 {
		t.Errorf("the folder picker does not count volumes: %+v", picker)
	}
	if len(list.Folders) != 1 || list.Folders[0].Volumes != 5 || !list.Folders[0].Reachable {
		t.Fatalf("%+v", list)
	}
	if rec := w.do("DELETE", fmt.Sprintf("/v1/manga/folders/%d", list.Folders[0].ID), w.adminTok, nil); rec.Code != 204 {
		t.Fatal(rec.Code)
	}
	if h := w.mangaAll(); len(h.Series) != 0 || h.Series == nil || h.Continue == nil {
		t.Errorf("%+v", h)
	}
}
