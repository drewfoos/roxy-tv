package api

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/manga"
	"github.com/roxy-media/roxy/server/internal/manga/mangatest"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A device that shows a list of the music at a width nobody asked for before finds every
// other cover of it made: a walk down the albums waited for each cover to be made.
func TestTheMusicsCoversAreMadeAheadAtTheWidthsAskedFor(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	s := w.server(w.cfg, metadata.NewTMDBAt("", "http://127.0.0.1:1"))
	s.music = music.New(w.st, nil, filepath.Join(w.cfg.DataDir, "music"))
	folder := &model.MusicFolder{Name: "Music", Root: t.TempDir()}
	if err := w.st.CreateMusicFolder(ctx, folder); err != nil {
		t.Fatal(err)
	}
	var covers []string
	for i := range 4 {
		pic := jpegOf(t, 1200+i, 1200) // (larger than every width asked for: a copy could be made at each)
		if i == 3 {
			pic = jpegOf(t, 200, 200) // (no larger than what is asked for: it is sent as it is)
		}
		hash, err := s.music.Art().Put(pic)
		if err != nil {
			t.Fatal(err)
		}
		covers = append(covers, hash)
		if i == 2 {
			continue // no song has this one (any more)
		}
		id := fmt.Sprint("song", i)
		if err := w.st.SaveMusicTrack(ctx, &store.MusicTrackRow{ID: id, FolderID: folder.ID, Path: "/" + id, Title: id, Artist: "A", Art: hash, Credits: []store.MusicArtistRow{{ID: "a", Key: "a", Name: "A"}}}); err != nil {
			t.Fatal(err)
		}
	}
	router := chi.NewRouter()
	router.Get("/v1/music/art/{hash}", s.musicArt)
	ask := func(hash string, width int) {
		rec := httptest.NewRecorder()
		router.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, fmt.Sprintf("/v1/music/art/%s?w=%d", hash, width), nil))
		if rec.Code != 200 {
			t.Fatalf("the cover answered %d", rec.Code)
		}
	}
	made := func(i, width int) bool {
		_, err := os.Stat(coverCopy(s.music.Art().Path(covers[i]), width))
		return err == nil
	}
	ready := func() {
		s.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
	}

	ready()
	if made(0, 320) || made(0, 160) {
		t.Fatal("nobody asked for a cover, and copies were made")
	}
	ask(covers[0], 300)
	ask(covers[0], 1080) // (what plays: one cover, made when it is asked for)
	ready()
	if !made(1, 320) {
		t.Fatal("the next cover is not ready at the width that was asked for")
	}
	for _, x := range [][2]int{{1, 160}, {1, 640}, {1, 1080}, {2, 320}, {3, 320}} {
		if made(x[0], x[1]) {
			t.Fatalf("cover %d was made at %d, which nothing is waiting for", x[0], x[1])
		}
	}

	// Another start of the server knows the widths without being asked again, and a disk
	// that is nearly full is left alone.
	next := w.server(w.cfg, metadata.NewTMDBAt("", "http://127.0.0.1:1"))
	next.music = s.music
	next.asked.load(ctx, w.st)
	if err := os.Remove(coverCopy(s.music.Art().Path(covers[1]), 320)); err != nil {
		t.Fatal(err)
	}
	floor := room.Floor
	room.Floor = 1 << 62
	next.makeMusicCovers(ctx, 0)
	room.Floor = floor
	if made(1, 320) {
		t.Fatal("a copy was made on a full disk")
	}
	next.makeMusicCovers(ctx, 0)
	if !made(1, 320) {
		t.Fatal("after another start the widths asked for are forgotten")
	}
}

// Manga's covers too: a cover asked for at a width is ready at it for every other book.
func TestMangasCoversAreMadeAheadAtTheWidthsAskedFor(t *testing.T) {
	ctx := context.Background()
	w := newFilmWorld(t)
	s := w.server(w.cfg, metadata.NewTMDBAt("", "http://127.0.0.1:1"))
	s.manga = manga.New(w.st, filepath.Join(w.cfg.DataDir, "manga"), nil)
	root := t.TempDir()
	safefs.SetMediaRoots([]string{root})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	for i, name := range []string{"Akira/Akira v01.cbz", "Akira/Akira v02.cbz", "Tower/Tower v01.cbz"} {
		mangatest.Write(t, filepath.Join(root, name), mangatest.ZIP(mangatest.Pages(2+i, 400+i, 600, func(n int) string { return fmt.Sprintf("%d.png", n) })))
	}
	if err := manga.EnsureFolders(ctx, w.st, []string{root}); err != nil {
		t.Fatal(err)
	}
	if err := s.manga.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	used, err := w.st.MangaCoversInUse(ctx)
	if err != nil || len(used) != 3 {
		t.Fatalf("%v %v", used, err)
	}
	made := func() (n int) {
		for hash := range used {
			if _, err := os.Stat(coverCopy(s.manga.Art().Path(hash), 160)); err == nil {
				n++
			}
		}
		return n
	}
	s.makeMangaCovers(ctx, 0)
	if made() != 0 {
		t.Fatal("nobody asked for a cover, and copies were made")
	}
	router := chi.NewRouter()
	router.Get("/v1/manga/art/{hash}", s.mangaArt)
	for hash := range used {
		router.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/v1/manga/art/"+hash+"?w=150", nil))
		break
	}
	s.makePagesReady(ctx, &pagesReady{good: map[string]time.Time{}, logos: map[string]bool{}}, 0)
	if made() != 3 {
		t.Errorf("%d of 3 covers are ready", made())
	}
}
