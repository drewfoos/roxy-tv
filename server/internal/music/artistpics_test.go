package music

import (
	"database/sql"
	"errors"
	"slices"
	"testing"
)

// folderArt is the picture an artist was given from the folders ("" for none).
func (l *testLib) folderArt(artist string) string {
	l.t.Helper()
	var art string
	err := l.st.DB().QueryRowContext(l.ctx, `SELECT folder_art FROM music_artists WHERE id = ?`, ArtistID(artist)).Scan(&art)
	if errors.Is(err, sql.ErrNoRows) {
		l.t.Fatalf("no artist %q", artist)
	}
	if err != nil {
		l.t.Fatal(err)
	}
	return art
}

// An artist's picture as Jellyfin and Kodi keep it: "folder.jpg" (Jellyfin's saver writes
// it), "poster.jpg", "artist.jpg", in the artist's folder wherever that folder is. Only
// "artist.jpg" in a folder right under the music folder was read, and only for an artist
// who led every song in it (interop audit MUS-1).
func TestArtistPicturesByOtherServersNames(t *testing.T) {
	l := newTestLib(t)
	pics := map[string][]byte{}
	pic := func(rel string, shade uint8) {
		pics[rel] = testPicture(t, shade)
		l.write(rel, pics[rel])
	}
	hash := func(rel string) string {
		h, err := l.svc.Art().Put(pics[rel])
		if err != nil {
			t.Fatal(err)
		}
		return h
	}
	albumSong := func(rel, title, artist, album, albumArtist string) {
		l.put(rel, song{tags: tags("title", title, "artist", artist, "album", album, "album_artist", albumArtist)})
	}
	// Jellyfin's layout: Artist/folder.jpg over the artist's albums, each with its own.
	albumSong("Aurora Lane/Northern Lights/01.mp3", "Opening", "Aurora Lane", "Northern Lights", "Aurora Lane")
	albumSong("Aurora Lane/Double Live/01.mp3", "Disc One", "Aurora Lane", "Double Live", "Aurora Lane")
	pic("Aurora Lane/folder.jpg", 20)
	pic("Aurora Lane/Double Live/folder.jpg", 30)
	// poster.jpg.
	albumSong("Cobalt Street/Box Set/01.mp3", "Box Song", "Cobalt Street", "Box Set", "Cobalt Street")
	pic("Cobalt Street/poster.jpg", 40)
	// Nested: Genre/Artist/Album, "artist.jpg" one level down.
	albumSong("Genres/Rock/Delta Harbor/Harbor Lights/01.mp3", "Harbor", "Delta Harbor", "Harbor Lights", "Delta Harbor")
	albumSong("Genres/Rock/Echo Bay/Bay Songs/01.mp3", "Bay", "Echo Bay", "Bay Songs", "Echo Bay")
	pic("Genres/Rock/Delta Harbor/artist.jpg", 50)
	pic("Genres/Rock/folder.jpg", 55) // the genre's, shared by two artists: nobody's
	// A song of the artist's album led by a guest does not take the artist's picture away;
	// the album's discs are in folders of their own.
	albumSong("Brightwater/Two Sides/CD1/01.mp3", "Side One", "Brightwater", "Two Sides", "Brightwater")
	albumSong("Brightwater/Two Sides/CD2/01.mp3", "Guest Turn", "Guest Star", "Two Sides", "Brightwater")
	pic("Brightwater/Two Sides/cover.png", 60)
	pic("Brightwater/folder.jpg", 70)
	// An album's own folder.jpg is never the artist's, nor a cover beside the songs of
	// several of the artist's albums (a collection's).
	albumSong("Dune/Sand/01.mp3", "Sand", "Dune", "Sand", "Dune")
	pic("Dune/Sand/folder.jpg", 80)
	albumSong("Fable/Collection/01.mp3", "One", "Fable", "First", "Fable")
	albumSong("Fable/Collection/02.mp3", "Two", "Fable", "Second", "Fable")
	pic("Fable/Collection/cover.jpg", 90)
	l.scan(false)

	for artist, want := range map[string]string{
		"Aurora Lane":   hash("Aurora Lane/folder.jpg"),
		"Cobalt Street": hash("Cobalt Street/poster.jpg"),
		"Delta Harbor":  hash("Genres/Rock/Delta Harbor/artist.jpg"),
		"Echo Bay":      "",
		"Brightwater":   hash("Brightwater/folder.jpg"),
		"Dune":          "",
		"Fable":         "",
	} {
		if got := l.folderArt(artist); got != want {
			t.Errorf("%s: picture %q, want %q", artist, got, want)
		}
	}
	if got := l.album("Double Live").Art; got != hash("Aurora Lane/Double Live/folder.jpg") {
		t.Errorf("the album's own picture: %q", got)
	}
	if got := l.album("Sand").Art; got != hash("Dune/Sand/folder.jpg") {
		t.Errorf("Dune's album lost its cover: %q", got)
	}
}

// The same tags give the same artists however deep the artist's folder is: a band whose
// name holds a comma is kept whole in Genres/Pop/<band>/ as at the top (Jellyfin and
// Plex both keep it whole), where the folder under the music folder ("Genres") was the
// only one asked (interop audit MUS-8). A nested folder named with what always separates
// two artists ("A feat. B": tools file songs by their album artist's tag so) keeps them
// apart, and does not lead the credits.
func TestTheArtistFolderIsTheHintAtAnyDepth(t *testing.T) {
	credits := func(l *testLib, title string) []string {
		t.Helper()
		var out []string
		for _, a := range l.track(title).Artists {
			out = append(out, a.Name)
		}
		return out
	}
	band := func(l *testLib, rel string) {
		l.put(rel, song{tags: tags("title", "Young Folks", "artist", "Peter, Bjorn and John", "album_artist", "Peter, Bjorn and John", "album", "Writer's Block")})
	}
	top, deep := newTestLib(t), newTestLib(t)
	band(top, "Peter, Bjorn and John/Writer's Block/01.mp3")
	band(deep, "Genres/Pop/Peter, Bjorn and John/Writer's Block/01.mp3")
	top.scan(false)
	deep.scan(false)
	want := []string{"Peter, Bjorn and John"}
	if got := credits(top, "Young Folks"); !slices.Equal(got, want) {
		t.Errorf("at the top: %q", got)
	}
	if got := credits(deep, "Young Folks"); !slices.Equal(got, want) {
		t.Errorf("nested: %q, want %q", got, want)
	}
	if got := deep.album("Writer's Block").Artist; got != "Peter, Bjorn and John" {
		t.Errorf("nested, the album's artist: %q", got)
	}
	l := newTestLib(t)
	l.put("YouTube/Tsumiki feat. KAFU/Song/01.mp3", song{tags: tags("title", "Song", "artist", "Tsumiki feat. KAFU", "album_artist", "Tsumiki feat. KAFU", "album", "Song")})
	l.put("YouTube/Creepy Nuts/Album/01.mp3", song{tags: tags("title", "Guest Song", "artist", "Guest, Creepy Nuts", "album_artist", "Creepy Nuts", "album", "Album")})
	l.scan(false)
	if got := credits(l, "Song"); !slices.Equal(got, []string{"Tsumiki", "KAFU"}) {
		t.Errorf("a nested folder named \"A feat. B\": %q", got)
	}
	if got := credits(l, "Guest Song"); !slices.Equal(got, []string{"Guest", "Creepy Nuts"}) {
		t.Errorf("a nested folder led the credits: %q", got)
	}
}
