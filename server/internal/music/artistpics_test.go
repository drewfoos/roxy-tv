package music

import (
	"database/sql"
	"errors"
	"slices"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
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

// Files with no tags at all in the layout Jellyfin documents, Artist/Album/NN - Title:
// the folder is their album (its year after it is the album's year), the number their
// name begins with their place, a disc folder below the album its disc. Where nothing
// says the folder is an album (a song alone in it, a folder named as one for songs of no
// album such as "Unknown Album", the artist's own folder) the song stays on no album, and
// a file that has tags keeps what they say (interop audit MUS-6).
func TestAnUntaggedAlbumFolderIsItsAlbum(t *testing.T) {
	l := newTestLib(t)
	for _, name := range []string{"01 - First Song.mp3", "02 - Second Song.mp3", "10 - Tenth Song.mp3"} {
		l.put("Cobalt Street/Untagged Album (1999)/"+name, song{})
	}
	l.put("Cobalt Street/Two Discs/CD2/03 Third.mp3", song{})
	l.put("Cobalt Street/Two Discs/CD2/04 Fourth.mp3", song{})
	// One file of the album untagged: it joins its tagged fellows.
	l.put("Cobalt Street/Its Own/05 - Tagged.mp3", song{tags: tags("title", "Tagged", "artist", "Cobalt Street", "album", "Its Own", "track", "5")})
	l.put("Cobalt Street/Its Own/06 - Loose.mp3", song{})
	// Drew's: a download tool's "Unknown Album" with a tagged song in it, alone.
	l.put("Macon/Unknown Album/hanging tree.mp3", song{tags: tags("title", "hanging tree", "artist", "Macon", "track", "147")})
	l.put("Somebody/Unknown Album/01 - One.mp3", song{})
	l.put("Somebody/Unknown Album/02 - Two.mp3", song{})
	l.put("Somebody/Alone/01 - Single.mp3", song{})
	l.put("Somebody/03 - Loose Three.mp3", song{})
	l.put("Somebody/04 - Loose Too.mp3", song{})
	l.scan(false)

	type place struct {
		album       string
		disc, track int
		year        int
	}
	want := map[string]place{
		"First Song":   {"Untagged Album", 0, 1, 1999},
		"Second Song":  {"Untagged Album", 0, 2, 1999},
		"Tenth Song":   {"Untagged Album", 0, 10, 1999},
		"Third":        {"Two Discs", 2, 3, 0},
		"Fourth":       {"Two Discs", 2, 4, 0},
		"Tagged":       {"Its Own", 0, 5, 0},
		"Loose":        {"Its Own", 0, 6, 0},
		"hanging tree": {"", 0, 147, 0},
		"One":          {"", 0, 0, 0},
		"Two":          {"", 0, 0, 0},
		"Single":       {"", 0, 0, 0},
		"Loose Too":    {"", 0, 0, 0},
		"Loose Three":  {"", 0, 0, 0},
	}
	for title, w := range want {
		tr := l.track(title)
		got := place{tr.Album, tr.Disc, tr.Track, tr.Year}
		if got != w {
			t.Errorf("%s: %+v, want %+v", title, got, w)
		}
	}
	if a := l.album("Untagged Album"); a.TrackCount != 3 || a.Artist != "Cobalt Street" {
		t.Errorf("the album: %+v", a)
	}
	if a := l.album("Its Own"); a.TrackCount != 2 {
		t.Errorf("the untagged file did not join its album: %+v", a)
	}
	var order []string
	tracks, _, err := l.st.ListMusicTracks(l.ctx, l.scope, store.MusicTrackQuery{AlbumID: l.album("Untagged Album").ID, Sort: "album"})
	if err != nil {
		t.Fatal(err)
	}
	for _, tr := range tracks {
		order = append(order, tr.Title)
	}
	if !slices.Equal(order, []string{"First Song", "Second Song", "Tenth Song"}) {
		t.Errorf("in the album's order: %q", order)
	}
}
