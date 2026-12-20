package music

import (
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

func testMatcher(tracks []store.MusicTrackToMatch, albums ...store.MusicAlbumToMatch) *LibraryMatcher {
	lm := &LibraryMatcher{m: newMatcher(tracks), albums: map[string][][]string{}}
	for _, a := range albums {
		key := Fold(bareTitle(a.Title))
		lm.albums[key] = append(lm.albums[key], nameKeys(a.Artist))
	}
	return lm
}

// Whether the library has what another service names: by the bare title and a credited
// artist, any one of several, never by the title alone.
func TestTheLibraryHasWhatAnotherServiceNames(t *testing.T) {
	lm := testMatcher([]store.MusicTrackToMatch{
		{ID: "europapa", Title: "Europapa", Artist: "Joost", Credits: []string{"Joost"}},
		{ID: "home-a", Title: "Home", Artist: "Artist A", Credits: []string{"Artist A"}},
		{ID: "duet", Title: "Friesenjung", Artist: "Ski Aggu, Joost & Otto Waalkes", Credits: []string{"Ski Aggu", "Joost", "Otto Waalkes"}},
		{ID: "live", Title: "Anthem (Live)", Artist: "The Band", Credits: []string{"The Band"}},
		{ID: "studio", Title: "Anthem", Artist: "The Band", Credits: []string{"The Band"}},
		{ID: "twin-1", Title: "Twins", Artist: "Pair", Credits: []string{"Pair"}},
		{ID: "twin-2", Title: "Twins", Artist: "Pair", Credits: []string{"Pair"}},
		{ID: "sg", Title: "The Boxer", Artist: "Simon & Garfunkel", Credits: []string{"Simon & Garfunkel"}},
	}, store.MusicAlbumToMatch{Title: "Unity (Deluxe)", Artist: "Joost"})
	for _, c := range []struct {
		title   string
		artists []string
		id      string
		has     bool
	}{
		{"Europapa", []string{"Joost"}, "europapa", true},
		{"Europapa (Official Video)", []string{"Joost"}, "europapa", true},
		{"EUROPAPA", []string{"joost", "Someone Else"}, "europapa", true},   // one of two artists is credited
		{"Europapa", []string{"Someone Else"}, "", false},                   // a cover under another name
		{"Europapa", []string{"Someone Else", "Joost"}, "europapa", true},   // credited second: each of the artists is tried
		{"Europapa", nil, "", false},                                        // no artist: never by the title alone
		{"Home", []string{"Artist B"}, "", false},                           // the library's "Home" is another artist's
		{"Friesenjung", []string{"Joost"}, "duet", true},                    // credited among three
		{"Friesenjung", []string{"Otto Waalkes", "Ski Aggu"}, "duet", true}, // in any order
		{"Anthem (Live)", []string{"The Band"}, "live", true},               // the recording the title names
		{"Anthem", []string{"The Band"}, "studio", true},                    //
		{"Twins", []string{"Pair"}, "", true},                               // two the title does not tell apart: it has it, not which
		{"The Boxer", []string{"Simon & Garfunkel"}, "sg", true},            // a name with "&" in it is one artist's
		{"Europapa (Nightcore Remix)", []string{"Joost"}, "", false},        // another recording than the song's own
		{"Something New", []string{"Joost"}, "", false},
	} {
		id, has := lm.Song(c.title, c.artists)
		if id != c.id || has != c.has {
			t.Errorf("Song(%q, %v) = %q, %v; want %q, %v", c.title, c.artists, id, has, c.id, c.has)
		}
	}
	if got := lm.Songs("Twins", []string{"Pair"}); len(got) != 2 {
		t.Errorf("the songs \"Twins\" may be: %v", got)
	}
	for name, want := range map[string]bool{"Joost": true, "JOOST": true, "Ski Aggu": true, "Simon & Garfunkel": true, "Nobody": false, "": false} {
		if got := lm.HasArtist(name); got != want {
			t.Errorf("HasArtist(%q) = %v", name, got)
		}
	}
	for _, c := range []struct {
		title   string
		artists []string
		want    bool
	}{
		{"Unity", []string{"Joost"}, true},         // an album of that bare title by them
		{"Unity", []string{"Someone Else"}, false}, // another artist's album of that name
		{"Europapa", []string{"Joost"}, true},      // a single is its song
		{"Albino", []string{"Joost"}, false},
	} {
		if got := lm.HasRelease(c.title, c.artists); got != c.want {
			t.Errorf("HasRelease(%q, %v) = %v", c.title, c.artists, got)
		}
	}
	// A name the profile's history gives an artist is that artist's.
	named := lm.WithNames(map[string]string{Fold("ヨースト"): Fold("Joost")})
	if id, has := named.Song("Europapa", []string{"ヨースト"}); id != "europapa" || !has {
		t.Errorf("under the history's name: %q, %v", id, has)
	}
	if !named.HasArtist("ヨースト") || lm.HasArtist("ヨースト") {
		t.Error("the history's name for an artist is known with it, and only with it")
	}
	if id, _ := lm.Song("Europapa", []string{"ヨースト"}); id != "" {
		t.Errorf("without the names, the same song was found: %q", id)
	}
}

// A song has one key whoever names it.
func TestSongKey(t *testing.T) {
	want := SongKey("Europapa", []string{"Joost"})
	for _, c := range []struct {
		title   string
		artists []string
	}{
		{"Europapa (Official Video)", []string{"Joost"}},
		{"EUROPAPA", []string{"joost", "A Guest"}},
		{"Europapa", []string{"Joost & A Guest"}},
		{"Europapa - Radio Edit", []string{"Joost feat. A Guest"}},
	} {
		if got := SongKey(c.title, c.artists); got != want {
			t.Errorf("SongKey(%q, %v) = %q, want %q", c.title, c.artists, got, want)
		}
	}
	for _, c := range []struct {
		title   string
		artists []string
	}{{"Europapa", []string{"Someone Else"}}, {"Europapa 2", []string{"Joost"}}, {"Europapa", nil}} {
		if got := SongKey(c.title, c.artists); got == want {
			t.Errorf("SongKey(%q, %v) is Europapa's by Joost", c.title, c.artists)
		}
	}
}

// The matcher is kept until the library's songs change, and the names a history teaches
// are read from the history.
func TestTheLibraryMatcherIsKeptUntilTheSongsChange(t *testing.T) {
	l := newTestLib(t)
	l.put("Kenshi Yonezu/Lemon.mp3", song{tags: tags("title", "Lemon", "artist", "Kenshi Yonezu"), seconds: 120})
	l.put("Kenshi Yonezu/Kick Back.mp3", song{tags: tags("title", "KICK BACK", "artist", "Kenshi Yonezu"), seconds: 120})
	l.scan(false)
	first, err := l.svc.LibraryMatcher(l.ctx)
	if err != nil {
		t.Fatal(err)
	}
	before := l.st.Statements()
	again, err := l.svc.LibraryMatcher(l.ctx)
	if err != nil || again != first {
		t.Fatalf("asked again with nothing changed: another matcher (%v)", err)
	}
	if n := l.st.Statements() - before; n != 1 {
		t.Errorf("finding the library unchanged cost %d statements, want 1", n)
	}
	if _, has := first.Song("Peace Sign", []string{"Kenshi Yonezu"}); has {
		t.Fatal("a song that is not there yet was found")
	}
	l.put("Kenshi Yonezu/Peace Sign.mp3", song{tags: tags("title", "Peace Sign", "artist", "Kenshi Yonezu"), seconds: 120})
	l.scan(false)
	after, err := l.svc.LibraryMatcher(l.ctx)
	if err != nil || after == first {
		t.Fatalf("after a song came in: the old matcher (%v)", err)
	}
	if id, has := after.Song("Peace Sign", []string{"Kenshi Yonezu"}); id == "" || !has {
		t.Error("the song that came in is not found")
	}

	// Two songs of his played under the name the service writes: the history teaches it.
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	var history []store.MusicImportedEntry
	for i, title := range []string{"Lemon", "KICK BACK"} {
		history = append(history, store.MusicImportedEntry{Service: "music", Video: "vaaaaaaaaa" + string(rune('a'+i)), Title: title, Artist: "米津玄師", At: t0.Add(time.Duration(i) * time.Hour)})
	}
	if _, err := l.st.SaveMusicImported(l.ctx, l.scope, history); err != nil {
		t.Fatal(err)
	}
	names, err := l.svc.ImportNames(l.ctx, after, l.scope)
	if err != nil || names[Fold("米津玄師")] != Fold("Kenshi Yonezu") {
		t.Fatalf("the names the history teaches = %v, %v", names, err)
	}
	if id, _ := after.WithNames(names).Song("Peace Sign", []string{"米津玄師"}); id == "" {
		t.Error("a song under the name the history taught is not found")
	}
	// And the names the profile said itself.
	if err := l.svc.SetImportAlias(l.ctx, l.scope, "Hachi", "Kenshi Yonezu"); err != nil {
		t.Fatal(err)
	}
	names, err = l.svc.ImportNames(l.ctx, after, l.scope)
	if err != nil || names[Fold("Hachi")] != Fold("Kenshi Yonezu") {
		t.Fatalf("with the name the profile said = %v, %v", names, err)
	}
}
