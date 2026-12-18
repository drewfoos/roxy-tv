package music

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/rootid"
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
		l.svc.catalogTouched() // (a pass with nothing to bring in line would prove nothing)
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
		l.svc.catalogTouched() // (a pass with nothing to bring in line would prove nothing)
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
		l.svc.catalogTouched() // (a pass with nothing to bring in line would prove nothing)
		l.scanAll()
	}
	if l.version() != before {
		t.Errorf("idle passes moved the version by %d", l.version()-before)
	}
	// It is the cover of the music folder that was added first; when that one is taken
	// away, the other folder's is shown.
	other := filepath.Join(filepath.Dir(l.root), "Music2")
	first, second := l.svc.pictureHash(l.root, filepath.Join(l.root, "Band", "Album", "cover.png")), l.svc.pictureHash(other, filepath.Join(other, "Band", "Album", "cover.png"))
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
		l.svc.catalogTouched() // (a pass with nothing to bring in line would prove nothing)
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
	hash := func(rel string) string {
		return l.svc.pictureHash(l.root, filepath.Join(l.root, filepath.FromSlash(rel)))
	}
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

// A cover file is looked at by its name (a link is no cover) and opened a moment later.
// The open followed a link: a name swapped in between for a link to any picture the
// server can read had that picture kept and shown as the album's. What is opened is
// checked to be inside the music folder.
func TestACoverIsReadOnlyFromInsideItsMusicFolder(t *testing.T) {
	l := newTestLib(t)
	outside := filepath.Join(t.TempDir(), "private.png")
	if err := os.WriteFile(outside, testPicture(t, 90), 0o644); err != nil {
		t.Fatal(err)
	}
	l.write("Band/Album/cover.png", testPicture(t, 100))
	inside := filepath.Join(l.root, "Band", "Album", "cover.png")
	if b, err := readPicture(inside, l.root); err != nil || len(b) == 0 {
		t.Fatalf("a cover in the music folder: %d bytes, %v", len(b), err)
	}
	// The name as it stands once swapped.
	link := filepath.Join(l.root, "Band", "Album", "folder.png")
	if err := os.Symlink(outside, link); err != nil {
		t.Skip("no links here:", err)
	}
	if b, err := readPicture(link, l.root); err == nil {
		t.Errorf("a name that leads outside the music folder was read: %d bytes", len(b))
	} else if !errors.Is(err, ErrNotAPicture) {
		t.Errorf("a name that leads outside the music folder: %v, want it to be no picture", err)
	}
	// A music folder that is itself reached through a link is still read.
	alias := filepath.Join(t.TempDir(), "alias")
	if err := os.Symlink(l.root, alias); err != nil {
		t.Fatal(err)
	}
	if b, err := readPicture(filepath.Join(alias, "Band", "Album", "cover.png"), alias); err != nil || len(b) == 0 {
		t.Errorf("a cover in a music folder reached through a link: %d bytes, %v", len(b), err)
	}
}

// readableUntouched makes a file ffprobe could not read readable without changing its
// size or its time (what ffprobe says of a file is kept beside it in these tests): a pass
// that reads it again adds it, one that remembers it as unreadable does not.
func (l *testLib) readableUntouched(rel, title string) {
	l.t.Helper()
	path := filepath.Join(l.root, filepath.FromSlash(rel))
	body, err := os.ReadFile(path)
	if err != nil {
		l.t.Fatal(err)
	}
	fi, _ := os.Stat(path)
	os.Remove(path + ".killed")
	l.put(rel, song{tags: tags("title", title, "artist", "A"), contents: string(body)})
	os.Chtimes(path, fi.ModTime(), fi.ModTime())
}

// A file that could not be read is left alone for some hours, not for as long as the
// server runs: its rights put right, or the machine no longer out of memory, changes
// neither its size nor its time. One whose reading was stopped or killed (which says
// little about the file) is tried again sooner than one the program itself gave up on.
func TestAFileThatCouldNotBeReadIsTriedAgainLater(t *testing.T) {
	l := newTestLib(t)
	at := time.Now()
	l.svc.clock = func() time.Time { return at }
	l.put("A/good.mp3", song{tags: tags("title", "Good", "artist", "A")})
	l.put("A/broken.mp3", song{noProbe: true})
	killed := l.put("A/killed.mp3", song{noProbe: true})
	if err := os.WriteFile(killed+".killed", nil, 0o644); err != nil {
		t.Fatal(err)
	}
	if res := l.scan(false); res.Added != 1 || res.Failed != 2 {
		t.Fatalf("the first pass: %+v", res)
	}
	l.readableUntouched("A/broken.mp3", "Broken Once")
	l.readableUntouched("A/killed.mp3", "Killed Once")
	if res := l.scan(false); res.Added != 0 || res.Failed != 2 {
		t.Fatalf("the pass right after: they were read again: %+v", res)
	}
	at = at.Add(unreadKeptStopped + time.Minute)
	if res := l.scan(false); res.Added != 1 || res.Failed != 1 || l.track("Killed Once").ID == "" {
		t.Fatalf("after an hour the file whose reading was killed is read, the other not yet: %+v", res)
	}
	at = at.Add(unreadKept)
	if res := l.scan(false); res.Added != 1 || res.Failed != 0 || l.track("Broken Once").ID == "" {
		t.Fatalf("after six hours the file that could not be read is tried again: %+v", res)
	}
}

// A pass in which not one file could be read, and many could not, says something about
// the program that reads them. Nothing is remembered of it: every file is tried again at
// the next pass (remembered, the whole folder stayed unread for hours after the program
// was put right).
func TestNothingIsRememberedOfAPassThatCouldReadNoFile(t *testing.T) {
	for _, batch := range []int{0, 3} { // in one go, and a few files at a time
		t.Run(strconv.Itoa(batch), func(t *testing.T) { nothingRememberedWhenNoFileCouldBeRead(t, batch) })
	}
}

// Many files that cannot be read among some that can are those files' doing: remembered.
func TestManyUnreadableFilesAmongReadableOnesAreRemembered(t *testing.T) {
	l := newTestLib(t)
	l.svc.batch = 4
	names := make([]string, unreadAllFailed+2)
	for i := range names {
		names[i] = "A/" + strconv.Itoa(100+i) + ".mp3"
		l.put(names[i], song{noProbe: true})
	}
	l.put("A/900.mp3", song{tags: tags("title", "Good", "artist", "A")}) // the last to be read
	if res := l.scan(false); res.Failed != len(names) || res.Added != 1 {
		t.Fatalf("the first pass: %+v", res)
	}
	for i, name := range names {
		l.readableUntouched(name, "Song "+strconv.Itoa(i))
	}
	if res := l.scan(false); res.Added != 0 || res.Failed != len(names) {
		t.Fatalf("the pass after: the files that could not be read were read again: %+v", res)
	}
}

func nothingRememberedWhenNoFileCouldBeRead(t *testing.T, batch int) {
	l := newTestLib(t)
	l.svc.batch = batch
	names := make([]string, unreadAllFailed)
	for i := range names {
		names[i] = "A/" + strconv.Itoa(100+i) + ".mp3"
		l.put(names[i], song{noProbe: true})
	}
	if res := l.scan(false); res.Failed != len(names) || res.Added != 0 {
		t.Fatalf("the first pass: %+v", res)
	}
	for i, name := range names {
		l.readableUntouched(name, "Song "+strconv.Itoa(i))
	}
	if res := l.scan(false); res.Added != len(names) || res.Failed != 0 {
		t.Fatalf("the pass after the program was put right: %+v", res)
	}
}

// A drive mounted on a folder inside the music folder, when it is away, leaves an empty
// folder among the others, with no error. Its songs were "gone": hidden, and dropped a
// month later with their plays. A folder that was seen on another drive than the folder
// it is in, and is now empty on that folder's own drive, is a drive that is away: its
// songs and their covers are kept. A folder emptied by hand is no such thing.
func TestADriveMountedInsideTheMusicFolderThatIsAway(t *testing.T) {
	l := newTestLib(t)
	archive := filepath.Join(l.root, "Archive")
	mounted := true
	l.svc.device = func(path string) (uint64, bool) {
		if _, err := os.Stat(path); err != nil {
			return 0, false
		}
		if mounted && (path == archive || within(path, archive)) {
			return 2, true
		}
		return 1, true
	}
	fill := func() {
		l.put("Archive/Old/Record/01.mp3", song{tags: tags("title", "Old One", "artist", "Old", "album", "Record", "track", "1"), contents: "the first old song"})
		l.put("Archive/Old/Record/02.mp3", song{tags: tags("title", "Old Two", "artist", "Old", "album", "Record", "track", "2"), contents: "the second old song"})
		l.write("Archive/Old/Record/cover.png", testPicture(t, 100))
	}
	fill()
	l.put("Band/Album/01.mp3", song{tags: tags("title", "Here", "artist", "Band", "album", "Album", "track", "1")})
	l.put("Band/Album/02.mp3", song{tags: tags("title", "Here Too", "artist", "Band", "album", "Album", "track", "2")})
	l.put("Tidied/Album/01.mp3", song{tags: tags("title", "Thrown Away", "artist", "Tidied", "album", "Emptied", "track", "1")})
	l.put("Tidied/Album/02.mp3", song{tags: tags("title", "Thrown Away Too", "artist", "Tidied", "album", "Emptied", "track", "2")})
	l.scan(false)
	old := l.track("Old One")
	l.markHeard(old.ID, 3)
	cover := l.album("Record").Art
	if cover == "" {
		t.Fatal("the album on the mounted drive has no cover to begin with")
	}
	hidden := func() (n int) {
		t.Helper()
		if err := l.st.DB().QueryRow(`SELECT COUNT(*) FROM music_tracks WHERE missing_since IS NOT NULL`).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}

	// The drive goes away: what is left is an empty folder on the music folder's drive.
	// An ordinary folder is emptied by hand, and left there.
	if err := os.RemoveAll(archive); err != nil {
		t.Fatal(err)
	}
	if err := os.Mkdir(archive, 0o755); err != nil {
		t.Fatal(err)
	}
	mounted = false
	l.remove("Tidied/Album/01.mp3")
	l.remove("Tidied/Album/02.mp3")
	for pass := 1; pass <= 2; pass++ {
		res := l.scan(false)
		if hidden() != 2 {
			t.Fatalf("pass %d with the drive away: %d songs hidden, want the 2 thrown away (%+v)", pass, hidden(), res)
		}
		said := false
		for _, p := range res.Problems {
			said = said || strings.Contains(p, "Archive is empty where a drive was mounted")
		}
		if !said {
			t.Errorf("pass %d: nothing said of the drive that is away: %v", pass, res.Problems)
		}
		if got := l.track("Old One"); got.ID != old.ID || got.PlayCount != 3 {
			t.Errorf("pass %d: the song on the drive that is away: same %v, plays %d", pass, got.ID == old.ID, got.PlayCount)
		}
		if got := l.album("Record").Art; got != cover {
			t.Errorf("pass %d: the cover of an album on the drive that is away is %q, was %q", pass, got, cover)
		}
	}

	// The drive is back: nothing happened to its songs.
	mounted = true
	fill()
	if res := l.scan(false); res.Added+res.Missing+res.Moved != 0 || l.track("Old One").ID != old.ID {
		t.Errorf("the drive back: %+v", res)
	}

	// The folder becomes an ordinary one (it holds other music, on the music folder's own
	// drive): what was on the drive is gone like anything else.
	mounted = false
	if err := os.RemoveAll(filepath.Join(archive, "Old")); err != nil {
		t.Fatal(err)
	}
	l.put("Archive/New/01.mp3", song{tags: tags("title", "New", "artist", "New")})
	l.scan(false)
	if hidden() != 4 {
		t.Errorf("the folder is an ordinary one now: %d songs hidden, want 4 (the 2 that were on the drive too)", hidden())
	}
	// And, emptied after that, it is an emptied folder.
	l.remove("Archive/New/01.mp3")
	os.Remove(filepath.Join(archive, "New"))
	l.scan(false)
	if hidden() != 5 {
		t.Errorf("an ordinary folder, emptied: %d songs hidden, want 5", hidden())
	}
}

// The songs of the files that were read are written down a batch at a time. All of a
// folder was read before any of it was written down: a first scan of a large folder that
// was stopped before its last file had nothing to show for itself.
func TestWhatWasReadIsKeptWhenAPassIsStopped(t *testing.T) {
	l := newTestLib(t)
	l.svc.batch, l.svc.Workers = 2, 1
	for i := 1; i <= 6; i++ {
		p := l.put("A/0"+strconv.Itoa(i)+".mp3", song{tags: tags("title", "Song "+strconv.Itoa(i), "artist", "A")})
		if i > 2 {
			os.WriteFile(p+".slow", nil, 0o644) // read slowly: the pass is stopped among these
		}
	}
	ctx, stop := context.WithCancel(l.ctx)
	defer stop()
	go func() {
		// The third file has been read: the first two were written down a while ago, the
		// fourth is being read.
		for ctx.Err() == nil {
			if l.svc.Status().Done >= 3 {
				stop()
			}
			time.Sleep(5 * time.Millisecond)
		}
	}()
	if err := l.svc.Scan(ctx, false); err == nil {
		t.Fatal("the pass was not stopped: this test would prove nothing")
	}
	if got := titles(l.tracks()); len(got) != 2 {
		t.Fatalf("after a pass stopped at its fourth file: %d songs written down (%v), want the 2 of the first batch", len(got), got)
	}
	// The next pass reads what is left, and only that.
	for i := 3; i <= 6; i++ {
		os.Remove(filepath.Join(l.root, "A", "0"+strconv.Itoa(i)+".mp3.slow"))
	}
	if res := l.scan(false); res.Added != 4 || res.Updated != 0 || len(l.tracks()) != 6 {
		t.Errorf("the pass after it: %+v, %d songs", res, len(l.tracks()))
	}
}

// Which artists a tag names can go by which names the library knows, and a pass knows
// those of its files only at its end. Written down a batch at a time, a tag of two is
// still read with every name of the pass known: it waits for the end.
func TestATagOfTwoIsReadWithEveryNameOfThePassKnown(t *testing.T) {
	l := newTestLib(t)
	l.svc.batch, l.svc.Workers = 1, 1
	l.put("A/duet.mp3", song{tags: tags("title", "Duet", "artist", "Alpha & Beta")}) // read first
	l.put("B/solo.mp3", song{tags: tags("title", "Solo", "artist", "Alpha")})        // names Alpha
	l.put("Aa/album.mp3", song{tags: tags("title", "On An Album", "artist", "Gamma", "album", "Both", "album_artist", "Alpha & Beta")})
	l.put("Aa/album2.mp3", song{tags: tags("title", "On An Album Too", "artist", "Gamma", "album", "Both", "album_artist", "Alpha & Beta")})
	l.scan(false)
	duet, solo := l.track("Duet"), l.track("Solo")
	if len(duet.Artists) != 2 || duet.ArtistID != solo.ArtistID {
		t.Errorf("the duet, read before Alpha was known: artists %+v, led by Alpha: %v", duet.Artists, duet.ArtistID == solo.ArtistID)
	}
	if got := l.album("Both").ArtistID; got != solo.ArtistID {
		t.Errorf("the album of \"Alpha & Beta\", read before Alpha was known: its artist is %q, want Alpha", l.album("Both").Artist)
	}
}

// With nothing written since the albums and artists were last brought in line with the
// songs, and the folders saying what they said then, a pass brings nothing in line: every
// album and artist was worked out again from every song at every pass of every folder.
// (What an album says of itself is spoiled by hand here: a working-out puts it right.)
func TestAnIdlePassDoesNotWorkTheAlbumsOutAgain(t *testing.T) {
	l := newTestLib(t)
	l.put("Band/Album/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1")})
	l.put("Band/Album/02.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "2")})
	l.scan(false)
	songs := func() (n int) {
		t.Helper()
		if err := l.st.DB().QueryRow(`SELECT track_count FROM music_albums WHERE title = 'Album'`).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}
	spoil := func() {
		t.Helper()
		if _, err := l.st.DB().Exec(`UPDATE music_albums SET track_count = 99`); err != nil {
			t.Fatal(err)
		}
	}
	spoil()
	l.scan(false)
	if songs() != 99 {
		t.Errorf("a pass that found nothing worked the albums out again (the album has %d songs)", songs())
	}
	// A cover file comes, with no song changed.
	l.write("Band/Album/cover.png", testPicture(t, 100))
	l.scan(false)
	if songs() != 2 || l.album("Album").Art == "" {
		t.Errorf("a cover file came: the album has %d songs and the cover %q", songs(), l.album("Album").Art)
	}
	// A song comes.
	spoil()
	l.put("Band/Album/03.mp3", song{tags: tags("title", "Three", "artist", "Band", "album", "Album", "track", "3")})
	l.scan(false)
	if songs() != 3 {
		t.Errorf("a song came: the album has %d songs", songs())
	}
	// A pass that fails after it has written a song leaves the working-out owed.
	if _, err := l.st.DB().Exec(`CREATE TRIGGER no_fifth BEFORE INSERT ON music_tracks WHEN NEW.title = 'Five' BEGIN SELECT RAISE(ABORT, 'not this one'); END`); err != nil {
		t.Fatal(err)
	}
	l.put("Band/Album/04.mp3", song{tags: tags("title", "Four", "artist", "Band", "album", "Album", "track", "4")})
	l.put("Band/Album/05.mp3", song{tags: tags("title", "Five", "artist", "Band", "album", "Album", "track", "5")})
	if err := l.svc.Scan(l.ctx, false); err == nil {
		t.Fatal("the pass did not fail: this test would prove nothing")
	}
	if songs() != 3 {
		t.Fatalf("the failed pass worked the albums out after all (%d songs)", songs())
	}
	l.remove("Band/Album/05.mp3")
	if res := l.scan(false); res.Added != 0 || songs() != 4 {
		t.Errorf("the pass after a failed one found nothing new (%+v) and left the album with %d songs, want 4", res, songs())
	}
	// A folder removed elsewhere, and a server started anew: the first pass works them out.
	spoil()
	l.svc.FolderRemoved()
	l.scan(false)
	if songs() != 4 {
		t.Errorf("after a folder was removed: %d songs", songs())
	}
	spoil()
	l.svc = New(l.st, l.svc.ff, filepath.Join(filepath.Dir(l.root), "data", "cache", "music", "art"))
	l.scan(false)
	if songs() != 4 {
		t.Errorf("a server started anew: the album has %d songs", songs())
	}
}

// The folder Docker makes for a drive that did not mount, with one song written into it:
// another directory than the one read before, holding far fewer songs. It is left alone
// as an empty one is. Every other song was "gone": hidden, and purged a month later with
// its plays, its favourite and its playlist places.
func TestAMusicFolderThatIsAnotherDirectoryWithFewSongs(t *testing.T) {
	l := newTestLib(t)
	for i, title := range []string{"One", "Two", "Three", "Four"} {
		l.put(fmt.Sprintf("Band/Album/%02d.mp3", i+1), song{tags: tags("title", title, "artist", "Band", "album", "Album", "track", fmt.Sprint(i+1))})
	}
	drive, _ := rootid.Of(l.root)
	if drive == "" {
		t.Skip("this file system does not tell a directory's identity")
	}
	l.scan(false)
	if got, _ := l.st.MusicFolderRootIdentity(l.ctx, l.folder.ID); got != drive {
		t.Errorf("the folder's identity is not recorded: %q, want %q", got, drive)
	}
	one := l.track("One")
	l.markHeard(one.ID, 3)
	list, err := l.st.CreateMusicPlaylist(l.ctx, l.scope, "Mix", []string{one.ID})
	if err != nil {
		t.Fatal(err)
	}
	hidden := func() (n int) {
		t.Helper()
		if err := l.st.DB().QueryRow(`SELECT COUNT(*) FROM music_tracks WHERE missing_since IS NOT NULL`).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}

	// The drive does not mount; the stand-in gets one song.
	if err := os.Rename(l.root, l.root+".unmounted"); err != nil {
		t.Fatal(err)
	}
	l.put("New/Single/01.mp3", song{tags: tags("title", "New", "artist", "New")})
	res := l.scan(false)
	if !strings.Contains(res.LeftAlone, "is the drive mounted") {
		t.Errorf("not left alone: %+v", res)
	}
	if n := hidden(); n != 0 {
		t.Errorf("%d songs hidden in a stand-in holding one", n)
	}
	if got, _ := l.st.MusicFolderRootIdentity(l.ctx, l.folder.ID); got != drive {
		t.Errorf("the stand-in's identity was taken: %q, was %q", got, drive)
	}

	// The drive is back: nothing happened to its songs.
	if err := os.RemoveAll(l.root); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(l.root+".unmounted", l.root); err != nil {
		t.Fatal(err)
	}
	if res := l.scan(false); res.LeftAlone != "" || res.Missing+res.Added+res.Moved != 0 {
		t.Errorf("the drive back: %+v", res)
	}
	if got := l.track("One"); got.ID != one.ID || got.PlayCount != 3 {
		t.Errorf("the song heard: same %v, plays %d", got.ID == one.ID, got.PlayCount)
	}
	if entries, _ := l.st.MusicPlaylistEntries(l.ctx, l.scope, list.ID); len(entries) != 1 {
		t.Errorf("the playlist: %d entries", len(entries))
	}
}
