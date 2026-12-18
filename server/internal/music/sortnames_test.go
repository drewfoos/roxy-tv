package music

import (
	"reflect"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
)

// Lists of songs, albums and artists go by SortName: numbers by their size, and an article
// only where a space follows it as written. A library sorted by the rule before ("a-ha"
// under H) is sorted anew once, files unchanged and not read again.
func TestTheLibraryIsSortedByTheNewRule(t *testing.T) {
	l := newTestLib(t)
	l.put("a-ha/Hunting/01 Take On Me.mp3", song{tags: tags("title", "Take On Me", "artist", "a-ha", "album", "Hunting High and Low")})
	l.put("Band/Vol/Vol. 10.mp3", song{tags: tags("title", "Vol. 10", "artist", "Band", "album", "Vol. 10")})
	l.put("Band/Vol/Vol. 2.mp3", song{tags: tags("title", "Vol. 2", "artist", "Band", "album", "Vol. 2")})
	l.put("Band/Vol/Ōkami.mp3", song{tags: tags("title", "Ōkami", "artist", "Band", "album", "Vol. 2")})
	l.put("Band/Vol/Pokémon.mp3", song{tags: tags("title", "Pokémon", "artist", "Band", "album", "Vol. 2")})
	l.scan(false)
	order := func() ([]string, []string) {
		t.Helper()
		var songs, artists []string
		for _, tr := range l.tracks() {
			songs = append(songs, tr.Title)
		}
		as, _, err := l.st.ListMusicArtists(l.ctx, l.scope, store.MusicArtistQuery{})
		if err != nil {
			t.Fatal(err)
		}
		for _, a := range as {
			artists = append(artists, a.Name)
		}
		return songs, artists
	}
	wantSongs, wantArtists := []string{"Ōkami", "Pokémon", "Take On Me", "Vol. 2", "Vol. 10"}, []string{"a-ha", "Band"}
	songs, artists := order()
	if !reflect.DeepEqual(songs, wantSongs) || !reflect.DeepEqual(artists, wantArtists) {
		t.Fatalf("songs %q, artists %q; want %q and %q", songs, artists, wantSongs, wantArtists)
	}

	// Sorted by the rule before: a-ha under H, Vol. 10 before Vol. 2, Ōkami after Z.
	for _, q := range []string{
		`UPDATE music_artists SET sort_name = 'ha' WHERE name = 'a-ha'`,
		`UPDATE music_tracks SET sort_title = 'vol 10' WHERE title = 'Vol. 10'`,
		`UPDATE music_tracks SET sort_title = 'vol 2' WHERE title = 'Vol. 2'`,
		`UPDATE music_tracks SET sort_title = 'ōkami' WHERE title = 'Ōkami'`,
		`DELETE FROM settings WHERE key = 'music.sort-rule'`,
	} {
		if _, err := l.st.DB().ExecContext(l.ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	l.svc = New(l.st, l.svc.ff, l.svc.art.dir) // the server started again
	l.scan(false)
	if songs, artists := order(); !reflect.DeepEqual(songs, wantSongs) || !reflect.DeepEqual(artists, wantArtists) {
		t.Errorf("after the next start: songs %q, artists %q; want %q and %q", songs, artists, wantSongs, wantArtists)
	}
	// Once: a sort name put back by hand stays until the rule changes again.
	if _, err := l.st.DB().ExecContext(l.ctx, `UPDATE music_tracks SET sort_title = 'zzz' WHERE title = 'Take On Me'`); err != nil {
		t.Fatal(err)
	}
	l.svc = New(l.st, l.svc.ff, l.svc.art.dir)
	l.scan(false)
	if songs, _ := order(); !reflect.DeepEqual(songs, []string{"Ōkami", "Pokémon", "Vol. 2", "Vol. 10", "Take On Me"}) {
		t.Errorf("the library was sorted anew at every start: %q", songs)
	}
}
