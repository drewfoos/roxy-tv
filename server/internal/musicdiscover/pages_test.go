package musicdiscover_test

import (
	"bytes"
	"errors"
	"image"
	_ "image/jpeg"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
)

// A picture is asked of the source only when the source itself named it; what is kept
// is the server's own copy of it, not the bytes that came; each is asked for once.
func TestPicturesOfTheSource(t *testing.T) {
	w := suggested(t, "Everybody")
	w.src.Pictures["p-everybody"] = picture(t, 1200, 1200)
	w.src.Pictures["p-never-named"] = picture(t, 10, 10)
	w.src.Pictures["p-not-a-picture"] = []byte("<html><script>alert(1)</script></html>")
	w.src.Pictures["p-enormous"] = picture(t, 5000, 10)
	asked := func() int { return len(w.src.Calls("/v1/art/")) }

	// One the source never named: not asked for, whoever asks.
	if _, err := w.d.Picture(w.ctx, "p-never-named"); !errors.Is(err, musicdiscover.ErrNoPicture) || asked() != 0 {
		t.Fatalf("a picture the source never named: %v, %d calls to the source", err, asked())
	}
	for _, key := range []string{"", "../../roxy.db", "a/b", ".x"} {
		if _, err := w.d.Picture(w.ctx, key); !errors.Is(err, musicdiscover.ErrNoPicture) || asked() != 0 {
			t.Fatalf("a key that is none (%q): %v, %d calls", key, err, asked())
		}
	}
	// The card's picture: asked for once, by everyone who wants it at the same moment.
	var wg sync.WaitGroup
	paths := make([]string, 6)
	for i := range paths {
		wg.Add(1)
		go func() {
			defer wg.Done()
			p, err := w.d.Picture(w.ctx, "p-everybody")
			if err != nil {
				t.Error(err)
			}
			paths[i] = p
		}()
	}
	wg.Wait()
	if asked() != 1 {
		t.Fatalf("the picture was asked of the source %d times, want once", asked())
	}
	path := paths[0]
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	// Roxy's own copy: a JPEG no wider than it asks for, inside the cache, under a name
	// that is not the source's.
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || format != "jpeg" || cfg.Width != musicsource.PictureWidth || cfg.Height != musicsource.PictureWidth {
		t.Fatalf("the copy kept: %s %dx%d, %v", format, cfg.Width, cfg.Height, err)
	}
	if !strings.HasPrefix(path, filepath.Join(w.data, "cache")) || strings.Contains(path, "everybody") {
		t.Errorf("kept at %s", path)
	}
	if again, err := w.d.Picture(w.ctx, "p-everybody"); err != nil || again != path || asked() != 1 {
		t.Errorf("asked for again: %s, %v, %d calls", again, err, asked())
	}
	// Kept: a server started anew serves it without asking, though nothing named it yet.
	if p, err := w.service(w.src.Config()).Picture(w.ctx, "p-everybody"); err != nil || p != path || asked() != 1 {
		t.Errorf("after a restart: %s, %v, %d calls", p, err, asked())
	}
	// Another source's key of the same letters is another picture.
	other := sourcetest.New(t)
	if p, err := w.service(other.Config()).Picture(w.ctx, "p-everybody"); !errors.Is(err, musicdiscover.ErrNoPicture) {
		t.Errorf("another source's picture of the same key: %s, %v", p, err)
	}

	// What is not a picture is not kept, and not asked for again at once.
	w.src.Similar["Bye Bye Bye"] = []musicsource.Song{
		{Ref: "s-1", Title: "One", Artists: musicsource.NamedList{{Name: "A"}}, Art: "p-not-a-picture"},
		{Ref: "s-2", Title: "Two", Artists: musicsource.NamedList{{Name: "A"}}, Art: "p-enormous"},
		{Ref: "s-3", Title: "Three", Artists: musicsource.NamedList{{Name: "A"}}, Art: "p-gone"},
	}
	w.later(25 * time.Hour)
	_ = w.rows()
	for _, key := range []string{"p-not-a-picture", "p-enormous", "p-gone"} {
		before := asked()
		if p, err := w.d.Picture(w.ctx, key); !errors.Is(err, musicdiscover.ErrNoPicture) {
			t.Errorf("%s was kept: %s, %v", key, p, err)
		}
		if _, err := w.d.Picture(w.ctx, key); !errors.Is(err, musicdiscover.ErrNoPicture) || asked() != before+1 {
			t.Errorf("%s: asked %d times, want once (a failure is remembered a while)", key, asked()-before)
		}
	}
	// After a while it is tried again.
	w.later(11 * time.Minute)
	before := asked()
	_, _ = w.d.Picture(w.ctx, "p-gone")
	if asked() != before+1 {
		t.Errorf("a picture that failed was asked for %d times after a while, want once", asked()-before)
	}
	// Nothing but the one picture is in the cache.
	var files []string
	_ = filepath.Walk(filepath.Join(w.data, "cache", "music", "discover"), func(p string, fi os.FileInfo, err error) error {
		if err == nil && !fi.IsDir() {
			files = append(files, p)
		}
		return nil
	})
	if len(files) != 1 || files[0] != path {
		t.Errorf("kept in the cache: %v", files)
	}
}

// A search at the source: the songs and albums the library lacks, the artists it lacks
// first; kept a while; the words held to a length.
func TestSearchAtTheSource(t *testing.T) {
	w := newWorld(t)
	w.song("Europapa", "Joost")
	w.exec(`INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, track_count, added_at, created_at) VALUES ('al1', 'k1', 'Albino', 'albino', 'ar-joost', 'Joost', 9, 'now', 'now')`)
	joost := &musicsource.Found{
		Songs: []musicsource.Song{sourcetest.Song("Europapa", "Joost", 160), sourcetest.Song("Friesenjung", "Joost", 150)},
		Albums: []musicsource.Album{
			{Ref: "b-albino", Title: "Albino", Artists: musicsource.NamedList{{Name: "Joost"}}, Year: 2019},
			{Ref: "b-unity", Title: "Unity", Artists: musicsource.NamedList{{Name: "Joost"}}, Year: 2025, Songs: 12},
		},
		Artists: []musicsource.Artist{{Ref: "a-joost", Name: "Joost"}, {Ref: "a-joost-klein", Name: "Joost Klein Fanclub"}},
	}
	w.src.Found["JOOST"], w.src.Found["joost"] = joost, joost // (the words go out as they were typed)
	found, err := w.d.Search(w.ctx, w.scope, "  JOOST  ")
	if err != nil {
		t.Fatal(err)
	}
	if titles(found.Songs) != "Friesenjung" || titles(found.Albums) != "Unity" || titles(found.Artists) != "Joost Klein Fanclub | Joost" {
		t.Fatalf("found: songs %q, albums %q, artists %q", titles(found.Songs), titles(found.Albums), titles(found.Artists))
	}
	// The library's own song among them is said apart: what the source finds by more than a
	// name ("the opening of …"), the library's own search does not.
	if len(found.Here) != 1 || found.Here[0].Title != "Europapa" {
		t.Errorf("of the library's own: %+v", found.Here)
	}
	if !found.Artists[1].InLibrary || found.Artists[0].InLibrary || found.Albums[0].Songs != 12 {
		t.Errorf("found = %+v", found)
	}
	// The same words again, whatever their case: not asked again.
	if _, err := w.d.Search(w.ctx, w.scope, "joost"); err != nil || len(w.src.Calls("/v1/search")) != 1 {
		t.Errorf("searched again: %v, %d calls", err, len(w.src.Calls("/v1/search")))
	}
	// What was found can be asked for.
	if g, made, err := w.d.Get(w.ctx, w.scope, "s-friesenjung", nil); err != nil || !made || g.Title != "Friesenjung" {
		t.Errorf("getting a song that was found: %+v, %v, %v", g, made, err)
	}
	// And is then shown with its get.
	if found, _ := w.d.Search(w.ctx, w.scope, "joost"); len(found.Songs) != 1 || found.Songs[0].Get == nil || found.Songs[0].Get.State != "queued" {
		t.Errorf("found, once asked for: %+v", found.Songs)
	}
	// Once it arrived it is the library's, and no longer among what the library lacks.
	w.d.TrackOnce(w.ctx)
	w.arriving("Friesenjung", "Joost")
	w.src.Set(w.src.FetchOf("s-friesenjung"), func(f *musicsource.Fetch) { f.State = musicsource.FetchDone })
	w.d.TrackOnce(w.ctx)
	if found, _ := w.d.Search(w.ctx, w.scope, "joost"); len(found.Songs) != 0 || len(found.Here) != 2 {
		t.Errorf("found, once it arrived: %+v", found.Songs)
	}
	if empty, err := w.d.Search(w.ctx, w.scope, " \n "); err != nil || len(empty.Songs)+len(empty.Albums)+len(empty.Artists)+len(empty.Here) != 0 || empty.Here == nil || len(w.src.Calls("/v1/search")) != 1 {
		t.Errorf("a search for nothing: %+v, %v", empty, err)
	}
	w.later(11 * time.Minute)
	if _, err := w.d.Search(w.ctx, w.scope, "joost"); err != nil || len(w.src.Calls("/v1/search")) != 2 {
		t.Errorf("searched again later: %v, %d calls", err, len(w.src.Calls("/v1/search")))
	}
}

// An artist's page and an album's: everything on them, a song the library has as the
// library's own song, an album and an artist it has marked so.
func TestAnArtistsAndAnAlbumsPage(t *testing.T) {
	w := newWorld(t)
	europapa := w.song("Europapa", "Joost")
	w.song("Wachtmuziek", "Joost")
	w.song("Something", "Ski Aggu")
	w.src.Artists["a-joost"] = &musicsource.ArtistPage{
		Artist:  musicsource.Artist{Ref: "a-joost", Name: "Joost", Art: "p-joost"},
		Songs:   []musicsource.Song{sourcetest.Song("Europapa", "Joost", 160), sourcetest.Song("Friesenjung", "Joost", 150)},
		Albums:  []musicsource.Album{{Ref: "b-unity", Title: "Unity", Year: 2025, Kind: "album"}},
		Singles: []musicsource.Album{{Ref: "b-europapa", Title: "Europapa", Year: 2024, Kind: "single"}},
		Similar: []musicsource.Artist{{Ref: "a-ski", Name: "Ski Aggu"}, {Ref: "a-new", Name: "Someone New"}},
	}
	page, err := w.d.Artist(w.ctx, w.scope, "a-joost")
	if err != nil {
		t.Fatal(err)
	}
	if page.Artist.Title != "Joost" || !page.Artist.InLibrary || page.Artist.Art != "p-joost" {
		t.Errorf("the artist = %+v", page.Artist)
	}
	if len(page.Songs) != 2 || page.Songs[0].Track == nil || page.Songs[0].Track.ID != europapa || !page.Songs[0].InLibrary || page.Songs[1].Track != nil || page.Songs[1].InLibrary {
		t.Fatalf("the songs = %+v", page.Songs)
	}
	if len(page.Albums) != 1 || page.Albums[0].InLibrary || page.Albums[0].Artists[0].Name != "Joost" {
		t.Errorf("the albums = %+v", page.Albums)
	}
	if len(page.Singles) != 1 || !page.Singles[0].InLibrary || page.Singles[0].Release != "single" {
		t.Errorf("the singles = %+v", page.Singles)
	}
	if titles(page.Similar) != "Ski Aggu | Someone New" || !page.Similar[0].InLibrary || page.Similar[1].InLibrary {
		t.Errorf("artists like them = %+v", page.Similar)
	}
	if _, err := w.d.Artist(w.ctx, w.scope, "a-joost"); err != nil || len(w.src.Calls("/v1/artists/")) != 1 {
		t.Errorf("opened again: %v, %d calls", err, len(w.src.Calls("/v1/artists/")))
	}
	if _, err := w.d.Artist(w.ctx, w.scope, "a-nobody"); !errors.Is(err, musicsource.ErrNotFound) {
		t.Errorf("an artist the source does not know: %v", err)
	}

	w.src.Albums["b-unity"] = &musicsource.AlbumPage{
		Album: musicsource.Album{Ref: "b-unity", Title: "Unity", Artists: musicsource.NamedList{{Name: "Joost", Ref: "a-joost"}}, Year: 2025, Art: "p-unity"},
		Songs: []musicsource.Song{
			{Ref: "s-u1", Title: "Wachtmuziek", Seconds: 100},
			{Ref: "s-u2", Title: "Luchtballon", Seconds: 120, Artists: musicsource.NamedList{{Name: "Joost"}, {Name: "A Guest"}}, Art: "p-own"},
		},
	}
	album, err := w.d.Album(w.ctx, w.scope, "b-unity")
	if err != nil {
		t.Fatal(err)
	}
	if album.Album.Title != "Unity" || album.Album.InLibrary || len(album.Songs) != 2 {
		t.Fatalf("the album = %+v", album)
	}
	// A song listed without its artist is the album's: found in the library by it.
	if s := album.Songs[0]; s.Track == nil || s.Track.Title != "Wachtmuziek" || s.Artists[0].Name != "Joost" || s.Art != "p-unity" || s.Album.Title != "Unity" {
		t.Errorf("the first song = %+v", s)
	}
	if s := album.Songs[1]; s.Track != nil || s.Art != "p-own" || len(s.Artists) != 2 {
		t.Errorf("the second song = %+v", s)
	}
	// Each song of an album has its own get.
	if g, made, err := w.d.Get(w.ctx, w.scope, "s-u2", nil); err != nil || !made || g.Album != "Unity" || g.Artist != "Joost, A Guest" {
		t.Errorf("getting a song of the album: %+v, %v, %v", g, made, err)
	}

	// More like a song that was shown: what the library lacks of the songs like it.
	w.src.Similar["Friesenjung"] = []musicsource.Song{sourcetest.Song("Europapa", "Joost", 160), sourcetest.Song("Party Song", "Ski Aggu", 140), sourcetest.Song("Friesenjung", "Joost", 150)}
	like, err := w.d.Similar(w.ctx, w.scope, "s-friesenjung")
	if err != nil || like.Song.Title != "Friesenjung" || titles(like.Items) != "Party Song" || like.Items[0].Why != "like Friesenjung" {
		t.Fatalf("more like it = %+v, %v", like, err)
	}
	sent := w.src.Calls("/v1/similar")
	if len(sent) != 1 || !strings.Contains(sent[0].Body, `"ref":"s-friesenjung"`) || !strings.Contains(sent[0].Body, `"title":"Friesenjung"`) {
		t.Errorf("the seed sent: %+v", sent)
	}
	if _, err := w.d.Similar(w.ctx, w.scope, "s-never-shown"); !errors.Is(err, musicdiscover.ErrUnknownSong) {
		t.Errorf("more like a song that was never shown: %v", err)
	}
}

// The daily tidying: gets that ended long ago go, and pictures nothing asked for.
func TestWhatIsNotKeptForGood(t *testing.T) {
	w := suggested(t, "Everybody")
	w.src.Pictures["p-everybody"] = picture(t, 100, 100)
	path, err := w.d.Picture(w.ctx, "p-everybody")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path+".w160.jpg", []byte("a smaller copy"), 0o644); err != nil {
		t.Fatal(err)
	}
	g := w.get("s-everybody")
	if err := w.d.GiveUp(w.ctx, w.scope, g.ID); err != nil {
		t.Fatal(err)
	}
	// Seventy days on: the picture was not asked for since; another one was, today (a
	// copy's own age says nothing: its picture's does).
	w.later(70 * 24 * time.Hour)
	old, today := w.clock().Add(-70*24*time.Hour), w.clock()
	keep := filepath.Join(filepath.Dir(path), "ffffffffffffffffffffffffffffffffffffffff")
	for _, p := range []string{keep, keep + ".w320.jpg"} {
		if err := os.WriteFile(p, []byte("asked for of late"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	for p, at := range map[string]time.Time{path: old, path + ".w160.jpg": today, keep: today, keep + ".w320.jpg": old} {
		if err := os.Chtimes(p, at, at); err != nil {
			t.Fatal(err)
		}
	}
	musicdiscover.Tidy(w.d, w.ctx)
	for _, p := range []string{path, path + ".w160.jpg"} {
		if _, err := os.Stat(p); err == nil {
			t.Errorf("%s is still there", filepath.Base(p))
		}
	}
	for _, p := range []string{keep, keep + ".w320.jpg"} {
		if _, err := os.Stat(p); err != nil {
			t.Errorf("%s went: %v", filepath.Base(p), err)
		}
	}
	var n int
	if err := w.st.DB().QueryRowContext(w.ctx, `SELECT COUNT(*) FROM music_gets`).Scan(&n); err != nil || n != 0 {
		t.Errorf("gets kept: %d, %v", n, err)
	}
}

// Every page says whether the source fetches songs: a client shows a Get only then.
func TestThePagesSayWhetherASongCanBeGot(t *testing.T) {
	for _, c := range []struct {
		can  []string
		want bool
	}{
		{[]string{"similar", "resolve", "search", "artist", "album", "art", "fetch"}, true},
		{[]string{"similar", "resolve", "search", "artist", "album", "art"}, false},
	} {
		w := newWorld(t)
		w.played(w.song("One", "Artist"), 3, time.Hour)
		w.src.Can = c.can
		w.src.Similar[""] = []musicsource.Song{sourcetest.Song("Like One", "Someone", 100)}
		w.src.Found["one"] = &musicsource.Found{Songs: []musicsource.Song{sourcetest.Song("Like One", "Someone", 100)}}
		w.src.Artists["a-someone"] = &musicsource.ArtistPage{Artist: musicsource.Artist{Ref: "a-someone", Name: "Someone"}}
		w.src.Albums["b-x"] = &musicsource.AlbumPage{Album: musicsource.Album{Ref: "b-x", Title: "X"}}
		d := w.service(w.src.Config())
		d.Start(w.ctxFor(t))
		d.Wait()
		if _, err := d.Rows(w.ctx, w.scope); err != nil {
			t.Fatal(err)
		}
		d.Wait()
		page, err := d.Rows(w.ctx, w.scope)
		if err != nil || page.Source.CanGet != c.want {
			t.Errorf("can %v: the rows say canGet %v (%v)", c.can, page.Source.CanGet, err)
		}
		found, err := d.Search(w.ctx, w.scope, "one")
		if err != nil || found.CanGet != c.want {
			t.Errorf("can %v: a search says canGet %v (%v)", c.can, found, err)
		}
		artist, err := d.Artist(w.ctx, w.scope, "a-someone")
		if err != nil || artist.CanGet != c.want {
			t.Errorf("can %v: an artist's page says canGet %v (%v)", c.can, artist, err)
		}
		album, err := d.Album(w.ctx, w.scope, "b-x")
		if err != nil || album.CanGet != c.want {
			t.Errorf("can %v: an album's page says canGet %v (%v)", c.can, album, err)
		}
		like, err := d.Similar(w.ctx, w.scope, "s-like-one")
		if err != nil || like.CanGet != c.want {
			t.Errorf("can %v: more like this says canGet %v (%v)", c.can, like, err)
		}
	}
}
