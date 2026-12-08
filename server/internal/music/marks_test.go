package music

import (
	"os"
	"sort"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// liked lists what the profile marked as a favourite among the albums (singles too) and
// the artists that are there, by name.
func (l *testLib) liked() string {
	l.t.Helper()
	var out []string
	albums, _, err := l.st.ListMusicAlbums(l.ctx, l.scope, store.MusicAlbumQuery{Singles: true})
	if err != nil {
		l.t.Fatal(err)
	}
	for _, a := range albums {
		if a.Favorite {
			out = append(out, "album "+a.Title)
		}
	}
	artists, _, err := l.st.ListMusicArtists(l.ctx, l.scope, store.MusicArtistQuery{Guests: true})
	if err != nil {
		l.t.Fatal(err)
	}
	for _, a := range artists {
		if a.Favorite {
			out = append(out, "artist "+a.Name)
		}
	}
	sort.Strings(out)
	return strings.Join(out, ", ")
}

func (l *testLib) like(kind, id string) {
	l.t.Helper()
	if err := l.st.SetMusicFavorite(l.ctx, l.scope, kind, id, true); err != nil {
		l.t.Fatal(err)
	}
}

// retag writes other tags into a file that is there (and makes it look written later, as
// a tagger leaves it).
func (l *testLib) retag(rel string, kv ...string) {
	l.t.Helper()
	p := l.put(rel, song{tags: tags(kv...)})
	l.retags++
	later := time.Now().Add(time.Duration(l.retags) * time.Hour)
	if err := os.Chtimes(p, later, later); err != nil {
		l.t.Fatal(err)
	}
}

// An album whose songs are all given another album name is the same album to whoever
// marked it, and an artist respelled is the same artist: the favourite goes along. It
// stayed behind, on an id that nothing has any more.
func TestFavouritesFollowARetag(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Alpha/1.mp3", song{tags: tags("title", "One", "artist", "Ann", "album", "Alpha", "track", "1")})
	l.put("A/Alpha/2.mp3", song{tags: tags("title", "Two", "artist", "Ann", "album", "Alpha", "track", "2")})
	l.put("B/Beta/1.mp3", song{tags: tags("title", "Three", "artist", "Bea", "album", "Beta", "track", "1")})
	l.put("B/Beta/2.mp3", song{tags: tags("title", "Four", "artist", "Bea", "album", "Beta", "track", "2")})
	l.put("C/Split/1.mp3", song{tags: tags("title", "Five", "artist", "Cy", "album", "Split", "track", "1")})
	l.put("C/Split/2.mp3", song{tags: tags("title", "Six", "artist", "Cy", "album", "Split", "track", "2")})
	l.scan(false)
	one, three, five := l.track("One"), l.track("Three"), l.track("Five")
	l.like("album", one.AlbumID)
	l.like("artist", one.ArtistID)
	l.like("album", three.AlbumID)
	l.like("artist", three.ArtistID)
	l.like("album", five.AlbumID)
	if got := l.liked(); got != "album Alpha, album Beta, album Split, artist Ann, artist Bea" {
		t.Fatalf("to begin with: %s", got)
	}

	// Alpha becomes "Alpha (Deluxe)", both songs: the same album under a better name.
	l.retag("A/Alpha/1.mp3", "title", "One", "artist", "Ann", "album", "Alpha (Deluxe)", "track", "1")
	l.retag("A/Alpha/2.mp3", "title", "Two", "artist", "Ann", "album", "Alpha (Deluxe)", "track", "2")
	l.scan(false)
	if got := l.liked(); got != "album Alpha (Deluxe), album Beta, album Split, artist Ann, artist Bea" {
		t.Errorf("after the album was renamed: %s", got)
	}
	if l.track("One").ID != one.ID {
		t.Error("the song itself became another song")
	}

	// Only one of Beta's two songs moves to another album: Beta is still Beta, and the
	// other album is new to everyone.
	l.retag("B/Beta/2.mp3", "title", "Four", "artist", "Bea", "album", "Gamma", "track", "1")
	l.scan(false)
	if got := l.liked(); got != "album Alpha (Deluxe), album Beta, album Split, artist Ann, artist Bea" {
		t.Errorf("after one of two songs left its album: %s", got)
	}

	// Split's songs end on two different albums at once: neither of them is "Split", and
	// the mark is not handed to one of them by chance.
	l.retag("C/Split/1.mp3", "title", "Five", "artist", "Cy", "album", "Left", "track", "1")
	l.retag("C/Split/2.mp3", "title", "Six", "artist", "Cy", "album", "Right", "track", "1")
	l.scan(false)
	if got := l.liked(); got != "album Alpha (Deluxe), album Beta, artist Ann, artist Bea" {
		t.Errorf("after an album's songs went two ways: %s", got)
	}

	// The artist is respelled on every song of hers: the same artist.
	l.retag("A/Alpha/1.mp3", "title", "One", "artist", "Anne", "album", "Alpha (Deluxe)", "track", "1")
	l.retag("A/Alpha/2.mp3", "title", "Two", "artist", "Anne", "album", "Alpha (Deluxe)", "track", "2")
	l.scan(false)
	if got := l.liked(); got != "album Alpha (Deluxe), album Beta, artist Anne, artist Bea" {
		t.Errorf("after the artist was respelled: %s", got)
	}

	// One of Bea's songs is given to someone else: Bea is still Bea, with her other song,
	// and the other artist is nobody's favourite.
	l.retag("B/Beta/2.mp3", "title", "Four", "artist", "Cleo", "album", "Gamma", "track", "1")
	l.scan(false)
	if got := l.liked(); got != "album Alpha (Deluxe), album Beta, artist Anne, artist Bea" {
		t.Errorf("after one song was given to another artist: %s", got)
	}
}

// Someone who had already marked the album the songs move to keeps one mark, not two,
// and a mark carried to an album already marked stays a mark.
func TestFavouriteCarriedOntoOneAlreadyMarked(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Alpha/1.mp3", song{tags: tags("title", "One", "artist", "Ann", "album", "Alpha", "track", "1")})
	l.put("A/Omega/1.mp3", song{tags: tags("title", "Two", "artist", "Ann", "album", "Omega", "track", "1")})
	l.scan(false)
	l.like("album", l.track("One").AlbumID)
	l.like("album", l.track("Two").AlbumID)
	l.retag("A/Alpha/1.mp3", "title", "One", "artist", "Ann", "album", "Omega", "track", "2")
	l.scan(false)
	if got := l.liked(); got != "album Omega" {
		t.Errorf("after one marked album was folded into another: %s", got)
	}
	var n int
	if err := l.st.DB().QueryRowContext(l.ctx, `SELECT COUNT(*) FROM music_user_data WHERE kind = 'album'`).Scan(&n); err != nil || n != 1 {
		t.Errorf("album marks kept: %d (%v), want the one", n, err)
	}
}

// A file moved to another folder and given another album name in one go is still the
// album's song, and the album's mark goes where it went.
func TestFavouriteFollowsAnAlbumRenamedAndMoved(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Alpha/1.mp3", song{tags: tags("title", "One", "artist", "Ann", "album", "Alpha", "track", "1"), contents: "the first song"})
	l.put("A/Alpha/2.mp3", song{tags: tags("title", "Two", "artist", "Ann", "album", "Alpha", "track", "2"), contents: "the second song"})
	l.scan(false)
	one := l.track("One")
	l.like("album", one.AlbumID)
	l.move("A/Alpha/1.mp3", "A/Alpha (Deluxe)/1.mp3")
	l.move("A/Alpha/2.mp3", "A/Alpha (Deluxe)/2.mp3")
	l.put("A/Alpha (Deluxe)/1.mp3", song{tags: tags("title", "One", "artist", "Ann", "album", "Alpha (Deluxe)", "track", "1"), contents: "the first song"})
	l.put("A/Alpha (Deluxe)/2.mp3", song{tags: tags("title", "Two", "artist", "Ann", "album", "Alpha (Deluxe)", "track", "2"), contents: "the second song"})
	l.scan(false)
	if l.track("One").ID != one.ID {
		t.Fatal("the moved file became another song: this test is about the album")
	}
	if got := l.liked(); got != "album Alpha (Deluxe)" {
		t.Errorf("after the album's folder and name changed together: %q", got)
	}
}

func TestCarryMusicMarksIsForAlbumsAndArtists(t *testing.T) {
	l := newTestLib(t)
	// A mark is never carried to an id nothing has (it would be lost there for good).
	l.put("A/Alpha/1.mp3", song{tags: tags("title", "One", "artist", "Ann", "album", "Alpha", "track", "1")})
	l.scan(false)
	if _, err := l.st.DB().ExecContext(l.ctx, `INSERT INTO music_user_data (scope_id, kind, ref_id, is_favorite) VALUES (?, 'album', 'an-album-that-left', 1)`, l.scope); err != nil {
		t.Fatal(err)
	}
	if err := l.st.CarryMusicMarks(l.ctx, "album", map[string]map[string]bool{"an-album-that-left": {"nowhere": true}}); err != nil {
		t.Fatal(err)
	}
	var at string
	if err := l.st.DB().QueryRowContext(l.ctx, `SELECT ref_id FROM music_user_data WHERE kind = 'album'`).Scan(&at); err != nil || at != "an-album-that-left" {
		t.Errorf("a mark whose album went to an id nothing has is now on %q (%v)", at, err)
	}
	if err := l.st.CarryMusicMarks(l.ctx, "track", map[string]map[string]bool{"a": {"b": true}}); err == nil {
		t.Error("a song's marks are carried by another way (MoveMusicUserData), and this one took them")
	}
	if err := l.st.CarryMusicMarks(l.ctx, "album", nil); err != nil {
		t.Errorf("nothing to carry: %v", err)
	}
}

// Working every album's loudness out again (the first scan after each start does) finds
// what it found before: the library has not changed, and its counter says so. It cleared
// every album's figure and wrote it back, two changes an album that ended where they
// began, and every restart looked like a changed library to whoever keeps lists.
func TestWorkingAlbumLoudnessOutAgainIsNotAChange(t *testing.T) {
	l := newTestLib(t)
	a := l.put("A/Album/1.mp3", song{tags: tags("title", "One", "artist", "A", "album", "Album", "track", "1")})
	b := l.put("A/Album/2.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "Album", "track", "2")})
	c := l.put("B/Other/1.mp3", song{tags: tags("title", "Three", "artist", "B", "album", "Other", "track", "1")})
	l.put("B/Other/2.mp3", song{tags: tags("title", "Four", "artist", "B", "album", "Other", "track", "2")}) // never measured: ffmpeg fails on it
	os.WriteFile(a+".loud", loud("-8.0", "-0.1"), 0o644)
	os.WriteFile(b+".loud", loud("-12.0", "-1.0"), 0o644)
	os.WriteFile(c+".loud", loud("-10.0", "-2.0"), 0o644)
	l.scan(false)
	if n, err := l.svc.MeasureLoudness(l.ctx); n != 3 || err != nil {
		t.Fatalf("measured %d: %v", n, err)
	}
	version := func() int64 {
		t.Helper()
		v, err := l.st.MusicVersion(l.ctx)
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
	one := l.track("One")
	if one.AlbumLoudness == nil {
		t.Fatal("the album has no loudness to begin with: this test would prove nothing")
	}
	before := version()
	for i := 0; i < 3; i++ {
		if err := l.svc.RefreshAlbumLoudness(l.ctx, nil); err != nil {
			t.Fatal(err)
		}
	}
	if got := version(); got != before {
		t.Errorf("every album's loudness worked out again, three times: version %d, was %d", got, before)
	}
	if got := l.track("One"); got.AlbumLoudness == nil || *got.AlbumLoudness != *one.AlbumLoudness {
		t.Errorf("the album's loudness after it: %v, was %v", got.AlbumLoudness, *one.AlbumLoudness)
	}

	// What it is for still holds: an album that has no figure any more loses the one it had
	// (and that is a change).
	if _, err := l.st.DB().ExecContext(l.ctx, `UPDATE music_tracks SET loudness = NULL, true_peak = NULL, loudness_blocks = NULL, loudness_mtime = 0 WHERE id = ?`, one.ID); err != nil {
		t.Fatal(err)
	}
	before = version()
	if err := l.svc.RefreshAlbumLoudness(l.ctx, nil); err != nil {
		t.Fatal(err)
	}
	if got := l.track("Two"); got.AlbumLoudness != nil || got.AlbumPeak != nil {
		t.Errorf("an album with a song still to be measured keeps a figure: %v %v", got.AlbumLoudness, got.AlbumPeak)
	}
	if got := version(); got != before+1 {
		t.Errorf("one album lost its figure: version %d, want %d", got, before+1)
	}
}
