package music

import (
	"database/sql"
	"errors"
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
