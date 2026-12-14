package music

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// What an audit found in the reading of the music folders (2026-12-13), each as the case
// that showed it.

// probeCalls makes the stand-in ffprobe count its runs, and returns a way to read the count.
func (l *testLib) probeCalls() func() int {
	l.t.Helper()
	base := filepath.Dir(l.root)
	log := filepath.Join(base, "ffprobe.calls")
	script := "#!/bin/sh\nfor a; do f=\"$a\"; done\necho \"$f\" >> \"" + log + "\"\n[ -f \"$f.probe\" ] || { echo \"$f: Invalid data found when processing input\" >&2; exit 1; }\ncat \"$f.probe\"\n"
	if err := os.WriteFile(filepath.Join(base, "ffprobe"), []byte(script), 0o755); err != nil {
		l.t.Fatal(err)
	}
	return func() int {
		b, _ := os.ReadFile(log)
		return strings.Count(string(b), "\n")
	}
}

// A song the library knows whose file was changed into something that cannot be read was
// read again, and failed again, at every pass (the memory of files that cannot be read was
// asked only about files the library did not know).
func TestAKnownSongThatCannotBeReadAnyMoreIsNotReadAtEveryPass(t *testing.T) {
	l := newTestLib(t)
	calls := l.probeCalls()
	l.put("A/good.mp3", song{tags: tags("title", "Good", "artist", "A")})
	p := l.put("A/later-broken.mp3", song{tags: tags("title", "Was Fine", "artist", "A")})
	l.scan(false)
	l.put("A/later-broken.mp3", song{noProbe: true})
	later := time.Now().Add(time.Hour)
	os.Chtimes(p, later, later)
	l.scan(false)
	n := calls()
	for i := 0; i < 5; i++ {
		l.scan(false)
	}
	if calls() != n {
		t.Errorf("five passes over an unchanged folder ran ffprobe %d times", calls()-n)
	}
}

// A song's own picture that could not be copied out once (ffmpeg was killed, the disk of
// the cache was full) was gone for good: the file has not changed, and is not read again.
// It is tried again at the next passes.
func TestAPictureThatCouldNotBeKeptIsTriedAgain(t *testing.T) {
	l := newTestLib(t)
	p := l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), picture: testPicture(t, 50)})
	pic, _ := os.ReadFile(p + ".pic")
	os.Remove(p + ".pic") // ffmpeg fails this once
	l.scan(false)
	os.WriteFile(p+".pic", pic, 0o644)
	for i := 0; i < 3; i++ {
		l.scan(false)
	}
	if l.track("One").Art == "" {
		t.Errorf("the song never gets its picture")
	}
}

// The picture store is a cache: it is not in a backup, and can be emptied. Covers kept
// as files beside the songs came back by themselves; the songs' own pictures did not (a
// file that has not changed is not read again), and every one of them was a name for a
// picture that was nowhere until somebody forced a scan.
func TestSongsOwnPicturesComeBackWhenThePictureStoreWasEmptied(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Album/1.mp3", song{tags: tags("title", "One", "artist", "A", "album", "Album"), picture: testPicture(t, 50)})
	l.put("A/Album/2.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "Album"), picture: testPicture(t, 50)})
	l.put("B/Record/1.mp3", song{tags: tags("title", "Three", "artist", "B", "album", "Record")})
	l.put("B/Record/2.mp3", song{tags: tags("title", "Four", "artist", "B", "album", "Record")})
	l.write("B/Record/cover.png", testPicture(t, 90))
	l.scan(false)
	one, rec := l.track("One"), l.album("Record")
	if !l.svc.Art().Has(one.Art) || !l.svc.Art().Has(rec.Art) {
		t.Fatal("no pictures to begin with")
	}
	if err := os.RemoveAll(l.svc.Art().Dir()); err != nil {
		t.Fatal(err)
	}
	// A restart (nothing remembered) and three passes.
	l.svc = New(l.st, l.svc.ff, l.svc.Art().Dir())
	for i := 0; i < 3; i++ {
		l.scan(false)
	}
	one, rec = l.track("One"), l.album("Record")
	if !l.svc.Art().Has(one.Art) {
		t.Errorf("the songs' own pictures are not brought back")
	}
}

// A new copy of a song arrives in one music folder while another folder's drive is away
// (an empty folder stands in its place). Every file of that folder "was gone", and the
// new copy took the row of the copy on the drive: back again, the file that had never
// moved was a new song, without its plays and out of its playlists.
func TestANewCopyDoesNotTakeTheRowOfASongOnADriveThatIsAway(t *testing.T) {
	l := newTestLib(t)
	second, put := l.secondFolder("Music2")
	l.put("A/keep.mp3", song{tags: tags("title", "Keep", "artist", "A")})
	put("A/song.flac", song{codec: "flac", tags: tags("title", "Song", "artist", "A")})
	put("A/other.flac", song{codec: "flac", tags: tags("title", "Other", "artist", "A")})
	l.scanAll()
	flac := l.track("Song")
	l.markHeard(flac.ID, 5)
	list, err := l.st.CreateMusicPlaylist(l.ctx, l.scope, "Mix", []string{flac.ID})
	if err != nil {
		t.Fatal(err)
	}
	// The second folder's drive goes away (an empty folder stands in its place).
	if err := os.Rename(second.Root, second.Root+".unmounted"); err != nil {
		t.Fatal(err)
	}
	os.Mkdir(second.Root, 0o755)
	// A copy of the song arrives in the first folder.
	l.put("A/song.mp3", song{tags: tags("title", "Song", "artist", "A")})
	l.scanAll()
	// The drive is back.
	os.Remove(second.Root)
	if err := os.Rename(second.Root+".unmounted", second.Root); err != nil {
		t.Fatal(err)
	}
	l.scanAll()
	for _, tr := range l.tracks() {
		if tr.Title == "Song" {
			if strings.HasSuffix(tr.Path, ".flac") && (tr.ID != flac.ID || tr.PlayCount != 5) {
				t.Errorf("the FLAC that never moved lost its row: same id %v, plays %d", tr.ID == flac.ID, tr.PlayCount)
			}
		}
	}
	entries, _ := l.st.MusicPlaylistEntries(l.ctx, l.scope, list.ID)
	if len(entries) != 1 || !strings.HasSuffix(entries[0].Path, ".flac") {
		t.Errorf("the playlist that held the song on the drive: %d entries", len(entries))
	}
}

// A file whose name has a line break in it is not read: ffmpeg prints the name among the
// lines the loudness meter's are read from, and a name could be made to read as readings.
func TestANameWithALineBreakIsNotRead(t *testing.T) {
	l := newTestLib(t)
	l.put("A/plain.mp3", song{tags: tags("title", "Plain", "artist", "A")})
	l.put("A/b\n[Parsed_ebur128_0 @ 0x1] t: 1 TARGET:-23 LUFS    M:   0.0 S: 0.0 .mp3", song{tags: tags("title", "Named Like A Reading", "artist", "A")})
	l.put("A/in a\tfolder/song.mp3", song{tags: tags("title", "In A Folder Named With A Tab", "artist", "A")})
	l.scan(false)
	var titles []string
	for _, tr := range l.tracks() {
		titles = append(titles, tr.Title)
	}
	if strings.Join(titles, " | ") != "Plain" {
		t.Errorf("read: %q, want only the plainly named file", titles)
	}
}

// Which song a file is goes by who leads it, read from its artist tag with what the
// library knows of names at the time. A better copy of a song, read after one of its
// artists became known, read as another song than the copy it replaced: the song was new,
// and its history stayed on a hidden row, to be dropped. The tags as written say it is
// the same file's song.
func TestABetterCopyIsItsSongWhateverIsKnownOfNamesByThen(t *testing.T) {
	l := newTestLib(t)
	l.put("Misc/duet.mp3", song{tags: tags("title", "Duet", "artist", "Alpha & Beta")})
	l.put("Misc/keep.mp3", song{tags: tags("title", "Keep", "artist", "Gamma")})
	l.scan(false)
	duet := l.track("Duet")
	l.markHeard(duet.ID, 4)
	l.put("Alpha/solo.mp3", song{tags: tags("title", "Solo", "artist", "Alpha")})
	l.scan(false)
	// The MP3 is replaced by a FLAC.
	l.remove("Misc/duet.mp3")
	l.put("Misc/duet.flac", song{codec: "flac", tags: tags("title", "Duet", "artist", "Alpha & Beta")})
	l.scan(false)
	got := l.track("Duet")
	if got.ID != duet.ID || got.PlayCount != 4 {
		t.Errorf("the better copy is another song: same id %v, plays %d", got.ID == duet.ID, got.PlayCount)
	}
}

// A file moved from one music folder to another, where a row of the same song had left
// earlier, took that row, and the row with the history, of this very file, was left
// hidden in the folder it came from.
func TestAFileMovedBetweenFoldersKeepsItsOwnHistory(t *testing.T) {
	l := newTestLib(t)
	second, put := l.secondFolder("Music2")
	l.put("A/keep.mp3", song{tags: tags("title", "Keep", "artist", "A")})
	l.put("A/song.flac", song{codec: "flac", tags: tags("title", "Song", "artist", "A"), contents: "the flac's bytes"})
	put("A/stay.mp3", song{tags: tags("title", "Stay", "artist", "A")})
	old := put("A/song.mp3", song{tags: tags("title", "Song", "artist", "A")})
	l.scanAll()
	var flacID string
	for _, tr := range l.tracks() {
		if strings.HasSuffix(tr.Path, "song.flac") {
			flacID = tr.ID
		}
	}
	// The MP3 in the second folder is deleted (its row is kept, hidden).
	os.Remove(old)
	os.Remove(old + ".probe")
	l.scanAll()
	l.markHeard(flacID, 7)
	// Later the FLAC is moved from the first folder to the second.
	for _, ext := range []string{"", ".probe"} {
		if err := os.Rename(filepath.Join(l.root, "A", "song.flac"+ext), filepath.Join(second.Root, "A", "song.flac"+ext)); err != nil {
			t.Fatal(err)
		}
	}
	l.scanAll()
	got := l.track("Song")
	var hidden int
	l.st.DB().QueryRow(`SELECT COUNT(*) FROM music_tracks WHERE missing_since IS NOT NULL`).Scan(&hidden)
	// The row that is this very file's: its id (what was kept under it is where it was)
	// and its plays, at once, and no row of the song left behind.
	if got.PlayCount != 7 || got.ID != flacID || hidden != 0 {
		t.Errorf("same row %v, plays %d (want 7), hidden rows left: %d", got.ID == flacID, got.PlayCount, hidden)
	}
}

// A song's copy in one music folder is deleted while its copy in another stays: the one
// that stays has the plays, the favourite and the playlist places (as it does when both
// are in one folder).
func TestTheCopyThatStaysInAnotherFolderInheritsTheHistory(t *testing.T) {
	l := newTestLib(t)
	_, put := l.secondFolder("FLAC")
	l.put("A/song.mp3", song{tags: tags("title", "Song", "artist", "A")})
	l.put("A/keep.mp3", song{tags: tags("title", "Keep", "artist", "A")})
	put("A/song.flac", song{codec: "flac", tags: tags("title", "Song", "artist", "A")})
	l.scanAll()
	var mp3, flac string
	for _, tr := range l.tracks() {
		if tr.Title == "Song" && tr.Codec == "flac" {
			flac = tr.ID
		} else if tr.Title == "Song" {
			mp3 = tr.ID
		}
	}
	l.markHeard(mp3, 4)
	list, _ := l.st.CreateMusicPlaylist(l.ctx, l.scope, "Mix", []string{mp3})
	l.remove("A/song.mp3")
	l.scanAll()
	got, _ := l.st.GetMusicTrack(l.ctx, l.scope, flac)
	entries, _ := l.st.MusicPlaylistEntries(l.ctx, l.scope, list.ID)
	var hidden int
	l.st.DB().QueryRow(`SELECT COUNT(*) FROM music_tracks WHERE missing_since IS NOT NULL`).Scan(&hidden)
	if got.PlayCount != 4 || len(entries) != 1 || hidden != 0 {
		t.Errorf("the copy that stayed has %d plays, the playlist shows %d songs", got.PlayCount, len(entries))
	}
}

// A pass that finds nothing changed changes nothing, and the library's counter stands
// still (clients read their lists again when it moves). It moved at every pass, for good,
// where two folders disagreed about one artist's spelling or one album's cover: each was
// written over the other, in turn.
func TestTwoFoldersOfOneArtistDoNotMoveTheCounter(t *testing.T) {
	l := newTestLib(t)
	l.put("Beyonce/a.mp3", song{tags: tags("title", "One", "artist", "Beyonce")})
	l.put("Beyoncé/b.mp3", song{tags: tags("title", "Two", "artist", "Beyoncé")})
	l.scan(false)
	l.scan(false)
	before := l.version()
	for i := 0; i < 3; i++ {
		res := l.scan(false)
		if res.Added+res.Updated+res.Moved+res.Missing+res.Removed != 0 {
			t.Fatalf("found something: %+v", res)
		}
	}
	if l.version() != before {
		t.Errorf("idle scans moved the version by %d", l.version()-before)
	}
}

func TestAnArtistSpelledTwoWaysInTwoMusicFoldersDoesNotMoveTheCounter(t *testing.T) {
	l := newTestLib(t)
	_, put := l.secondFolder("Music2")
	l.put("Bring Me the Horizon/a.mp3", song{tags: tags("title", "One", "artist", "Bring Me The Horizon")})
	put("Bring Me The Horizon/b.mp3", song{tags: tags("title", "Two", "artist", "Bring Me The Horizon")})
	l.scanAll()
	l.scanAll()
	before := l.version()
	for i := 0; i < 3; i++ {
		l.scanAll()
	}
	if l.version() != before {
		t.Errorf("idle passes moved the version by %d", l.version()-before)
	}
}

func TestAnAlbumWithACoverInEachOfTwoMusicFoldersKeepsOne(t *testing.T) {
	l := newTestLib(t)
	_, put := l.secondFolder("Music2")
	l.put("Band/Album/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1")})
	l.write("Band/Album/cover.png", testPicture(t, 100))
	put("Band/Album/02.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "2")})
	if err := os.WriteFile(filepath.Join(filepath.Dir(l.root), "Music2", "Band", "Album", "cover.png"), testPicture(t, 200), 0o644); err != nil {
		t.Fatal(err)
	}
	l.scanAll()
	l.scanAll()
	before := l.version()
	for i := 0; i < 3; i++ {
		l.scanAll()
	}
	if l.version() != before {
		t.Errorf("idle passes moved the version by %d", l.version()-before)
	}
	// It is the cover of the music folder that was added first; when that one is taken
	// away, the other folder's is shown.
	first, second := l.svc.pictureHash(filepath.Join(l.root, "Band", "Album", "cover.png")), l.svc.pictureHash(filepath.Join(filepath.Dir(l.root), "Music2", "Band", "Album", "cover.png"))
	if got := l.album("Album").Art; got != first || first == second {
		t.Errorf("the album's cover is %q; the first folder's is %q, the second's %q", got, first, second)
	}
	if err := os.Remove(filepath.Join(l.root, "Band", "Album", "cover.png")); err != nil {
		t.Fatal(err)
	}
	l.scanAll()
	l.scanAll()
	if got := l.album("Album").Art; got != second {
		t.Errorf("with the first folder's cover gone the album shows %q, want the second folder's %q", got, second)
	}
}

func TestAnArtistWithAPictureInEachOfTwoMusicFoldersKeepsOne(t *testing.T) {
	l := newTestLib(t)
	_, put := l.secondFolder("Music2")
	l.put("Band/a.mp3", song{tags: tags("title", "One", "artist", "Band")})
	l.write("Band/artist.png", testPicture(t, 100))
	put("Band/b.mp3", song{tags: tags("title", "Two", "artist", "Band")})
	if err := os.WriteFile(filepath.Join(filepath.Dir(l.root), "Music2", "Band", "artist.png"), testPicture(t, 200), 0o644); err != nil {
		t.Fatal(err)
	}
	l.scanAll()
	l.scanAll()
	before := l.version()
	for i := 0; i < 3; i++ {
		l.scanAll()
	}
	if l.version() != before {
		t.Errorf("idle passes moved the version by %d", l.version()-before)
	}
}

// A cover file is an album's picture where the folder is the album's own. An album kept
// in a folder a disc had its songs in two folders, and so no folder of its own and no
// cover; a folder at the top of the music folder was always taken for an artist's.
func TestCoverFilesOfAlbumsKeptInOtherShapes(t *testing.T) {
	l := newTestLib(t)
	l.put("Band/Album/CD1/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1", "disc", "1")})
	l.put("Band/Album/CD2/01.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "1", "disc", "2")})
	l.write("Band/Album/cover.png", testPicture(t, 100))
	l.write("Band/Album/CD1/cover.png", testPicture(t, 110))
	// Only the first disc's folder has one.
	l.put("Band/Other/Disc 1/01.mp3", song{tags: tags("title", "Five", "artist", "Band", "album", "Other", "track", "1", "disc", "1")})
	l.put("Band/Other/Disc 2/01.mp3", song{tags: tags("title", "Six", "artist", "Band", "album", "Other", "track", "1", "disc", "2")})
	l.write("Band/Other/Disc 1/cover.png", testPicture(t, 130))
	// A folder at the top that is one album, and one that is an artist's with loose songs.
	l.put("Solo - Record/01.mp3", song{tags: tags("title", "Three", "artist", "Solo", "album", "Record", "track", "1")})
	l.put("Solo - Record/02.mp3", song{tags: tags("title", "Four", "artist", "Solo", "album", "Record", "track", "2")})
	l.write("Solo - Record/cover.png", testPicture(t, 120))
	l.put("Loose/a.mp3", song{tags: tags("title", "Seven", "artist", "Loose", "album", "First", "track", "1")})
	l.put("Loose/b.mp3", song{tags: tags("title", "Eight", "artist", "Loose", "album", "First", "track", "2")})
	l.put("Loose/c.mp3", song{tags: tags("title", "Nine", "artist", "Loose", "album", "Second", "track", "1")})
	l.put("Loose/d.mp3", song{tags: tags("title", "Ten", "artist", "Loose", "album", "Second", "track", "2")})
	l.write("Loose/cover.png", testPicture(t, 140))
	// An artist's folder with one album's songs loose in it and another album in a folder
	// of its own: the picture in the artist's folder is not the loose album's.
	l.put("Both/a.mp3", song{tags: tags("title", "Fifteen", "artist", "Both", "album", "Loosely", "track", "1")})
	l.put("Both/b.mp3", song{tags: tags("title", "Sixteen", "artist", "Both", "album", "Loosely", "track", "2")})
	l.put("Both/Kept/c.mp3", song{tags: tags("title", "Seventeen", "artist", "Both", "album", "Kept", "track", "1")})
	l.put("Both/Kept/d.mp3", song{tags: tags("title", "Eighteen", "artist", "Both", "album", "Kept", "track", "2")})
	l.write("Both/cover.png", testPicture(t, 160))
	// Discs of one album beside another album's songs: that folder is not the album's own.
	l.put("Mixed/Box/CD1/01.mp3", song{tags: tags("title", "Eleven", "artist", "Mixed", "album", "Box", "track", "1", "disc", "1")})
	l.put("Mixed/Box/CD2/01.mp3", song{tags: tags("title", "Twelve", "artist", "Mixed", "album", "Box", "track", "1", "disc", "2")})
	l.put("Mixed/Box/extra1.mp3", song{tags: tags("title", "Thirteen", "artist", "Mixed", "album", "Extras", "track", "1")})
	l.put("Mixed/Box/extra2.mp3", song{tags: tags("title", "Fourteen", "artist", "Mixed", "album", "Extras", "track", "2")})
	l.write("Mixed/Box/cover.png", testPicture(t, 150))
	l.scan(false)
	hash := func(rel string) string { return l.svc.pictureHash(filepath.Join(l.root, filepath.FromSlash(rel))) }
	for album, want := range map[string]string{
		"Album":   hash("Band/Album/cover.png"),
		"Other":   hash("Band/Other/Disc 1/cover.png"),
		"Record":  hash("Solo - Record/cover.png"),
		"First":   "",
		"Second":  "",
		"Box":     "",
		"Loosely": "",
	} {
		if got := l.album(album).Art; got != want {
			t.Errorf("%s: cover %q, want %q", album, got, want)
		}
	}
}
