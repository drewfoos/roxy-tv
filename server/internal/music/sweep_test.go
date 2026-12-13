package music

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What a sweep of the scan and the catalog found. Each test is a thing done to a music
// folder, with what the library made of it before.

func (l *testLib) version() int64 {
	l.t.Helper()
	v, err := l.st.MusicVersion(l.ctx)
	if err != nil {
		l.t.Fatal(err)
	}
	return v
}

func (l *testLib) write(rel string, data []byte) {
	l.t.Helper()
	p := filepath.Join(l.root, filepath.FromSlash(rel))
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		l.t.Fatal(err)
	}
	if err := os.WriteFile(p, data, 0o644); err != nil {
		l.t.Fatal(err)
	}
}

func (l *testLib) album(title string) model.MusicAlbum {
	l.t.Helper()
	albums, _, err := l.st.ListMusicAlbums(l.ctx, l.scope, store.MusicAlbumQuery{Singles: true})
	if err != nil {
		l.t.Fatal(err)
	}
	for _, a := range albums {
		if a.Title == title {
			return a
		}
	}
	l.t.Fatalf("no album %q among %s", title, albumTitles(albums))
	return model.MusicAlbum{}
}

func albumTitles(as []model.MusicAlbum) string {
	out := make([]string, len(as))
	for i, a := range as {
		out[i] = a.Title
	}
	return strings.Join(out, " | ")
}

// secondFolder makes another music folder beside the first and returns a way to put
// files into it.
func (l *testLib) secondFolder(name string) (model.MusicFolder, func(rel string, s song) string) {
	l.t.Helper()
	root := filepath.Join(filepath.Dir(l.root), name)
	if err := os.MkdirAll(root, 0o755); err != nil {
		l.t.Fatal(err)
	}
	f := model.MusicFolder{Name: name, Root: root}
	if err := l.st.CreateMusicFolder(l.ctx, &f); err != nil {
		l.t.Fatal(err)
	}
	return f, func(rel string, s song) string {
		first := l.root
		l.root = root
		defer func() { l.root = first }()
		return l.put(rel, s)
	}
}

func (l *testLib) scanAll() {
	l.t.Helper()
	if err := l.svc.Scan(l.ctx, false); err != nil {
		l.t.Fatalf("scan: %v", err)
	}
}

// ---- pictures kept in the folders ----

// A cover file in an album's folder and a picture in an artist's are what the album and
// the artist show, and a scan that finds nothing new changes nothing: each was reset to
// the songs' picture and set back, by every scan, two changes that ended as they began.
func TestFolderPicturesAreNoChangeWhenNothingChanged(t *testing.T) {
	l := newTestLib(t)
	inFile, cover, face := testPicture(t, 10), testPicture(t, 120), testPicture(t, 250)
	l.put("Band/Album/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1"), picture: inFile})
	l.put("Band/Album/02.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "2"), picture: inFile})
	l.write("Band/Album/cover.png", cover)
	l.write("Band/artist.png", face)
	l.scan(false)
	song := l.track("One")
	shown := l.album("Album").Art
	if shown == "" || shown == song.Art {
		t.Fatalf("the album shows %q, its songs carry %q: the cover file is not what it shows", shown, song.Art)
	}
	before := l.version()
	for i := 0; i < 3; i++ {
		if res := l.scan(false); res.Added+res.Updated+res.Moved+res.Missing+res.Removed != 0 {
			t.Fatalf("the scan found something: %+v", res)
		}
	}
	if got := l.version(); got != before {
		t.Errorf("three scans that found nothing moved the library's version by %d", got-before)
	}
	if got := l.album("Album").Art; got != shown {
		t.Errorf("the album's picture after them: %q, was %q", got, shown)
	}
	// The cover file goes: the album shows its songs' picture again.
	if err := os.Remove(filepath.Join(l.root, "Band", "Album", "cover.png")); err != nil {
		t.Fatal(err)
	}
	l.scan(false)
	if got := l.album("Album").Art; got != song.Art {
		t.Errorf("after the cover file was removed the album shows %q, want its songs' %q", got, song.Art)
	}
}

// With two music folders, the scan of the one does not take the other's covers away; nor
// does removing a folder.
func TestFolderPicturesAreTheirOwnFoldersBusiness(t *testing.T) {
	l := newTestLib(t)
	inFile, cover := testPicture(t, 10), testPicture(t, 120)
	l.put("Band/Album/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1"), picture: inFile})
	l.put("Band/Album/02.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "2"), picture: inFile})
	l.write("Band/Album/cover.png", cover)
	l.scanAll()
	shown := l.album("Album").Art
	if shown == "" || shown == l.track("One").Art {
		t.Fatalf("the album does not show its cover file: %q", shown)
	}
	second, put := l.secondFolder("Music2")
	put("Other/x.mp3", song{tags: tags("title", "X", "artist", "Other")})
	for i := 0; i < 2; i++ {
		l.scanAll()
		if got := l.album("Album").Art; got != shown {
			t.Fatalf("after the other folder was scanned (%d) the album shows %q, want its cover %q", i+1, got, shown)
		}
		if !l.svc.Art().Has(shown) {
			t.Fatal("the cover's picture was swept away")
		}
	}
	if err := l.st.DeleteMusicFolder(l.ctx, second.ID); err != nil {
		t.Fatal(err)
	}
	if got := l.album("Album").Art; got != shown {
		t.Errorf("after the other folder was removed the album shows %q, want its cover %q", got, shown)
	}
}

// An album with songs in two music folders keeps the cover file found in the one when the
// other, which has none, is scanned.
func TestFolderPictureOfAnAlbumInTwoFolders(t *testing.T) {
	l := newTestLib(t)
	inFile, cover := testPicture(t, 10), testPicture(t, 120)
	l.put("Band/Album/01.mp3", song{tags: tags("title", "One", "artist", "Band", "album", "Album", "track", "1"), picture: inFile})
	l.write("Band/Album/cover.png", cover)
	_, put := l.secondFolder("Music2")
	put("Band/Album/02.mp3", song{tags: tags("title", "Two", "artist", "Band", "album", "Album", "track", "2"), picture: inFile})
	for i := 0; i < 2; i++ {
		l.scanAll()
		if got := l.album("Album"); got.Art == "" || got.Art == l.track("One").Art || got.TrackCount != 2 {
			t.Fatalf("pass %d: the album shows %q (its songs carry %q), %d songs", i+1, got.Art, l.track("One").Art, got.TrackCount)
		}
	}
}

// Pictures of a folder that was taken out of the library go at the next scan. They stayed
// for good: "more than half look unused" was read as a drive that is not mounted.
func TestPicturesOfARemovedFolderGo(t *testing.T) {
	l := newTestLib(t)
	for i := 0; i < 25; i++ {
		l.put(fmt.Sprintf("A/%02d.mp3", i), song{tags: tags("title", fmt.Sprintf("S%d", i), "artist", "A"), picture: testPicture(t, uint8(i+1))})
	}
	l.scan(false)
	count := func() int {
		n := 0
		filepath.Walk(l.svc.Art().Dir(), func(p string, fi os.FileInfo, err error) error {
			if err == nil && !fi.IsDir() {
				n++
			}
			return nil
		})
		return n
	}
	if count() != 25 {
		t.Fatalf("pictures kept: %d", count())
	}
	// Without a reason to think so, a store that looks mostly unused is still left alone.
	if n, err := l.svc.Art().Sweep(map[string]bool{}, false); err == nil || n != 0 {
		t.Fatalf("a sweep with nothing in use and no reason given removed %d (%v)", n, err)
	}
	if err := l.st.DeleteMusicFolder(l.ctx, l.folder.ID); err != nil {
		t.Fatal(err)
	}
	l.svc.FolderRemoved()
	l.scanAll()
	if n := count(); n != 0 {
		t.Errorf("after the folder was removed and a scan: %d pictures still kept", n)
	}
}

// ---- what a file is, when its tags change ----

// Lyrics found online were found for the song the file was then. Put right as another
// song, it is asked about afresh.
func TestOnlineLyricsDoNotOutliveARetag(t *testing.T) {
	l := newTestLib(t)
	l.put("A/x.mp3", song{tags: tags("title", "Wrong Name", "artist", "A")})
	l.put("A/y.mp3", song{tags: tags("title", "Mistyped", "artist", "A")})
	l.put("A/z.mp3", song{tags: tags("title", "Stays", "artist", "A")})
	l.scan(false)
	x, y, z := l.track("Wrong Name"), l.track("Mistyped"), l.track("Stays")
	now := time.Now().Unix()
	for id, text := range map[string]string{x.ID: "[00:01.00]words of Wrong Name", y.ID: "", z.ID: "[00:01.00]words of Stays"} {
		var identity string
		if err := l.st.DB().QueryRowContext(l.ctx, `SELECT identity FROM music_tracks WHERE id = ?`, id).Scan(&identity); err != nil {
			t.Fatal(err)
		}
		if err := l.st.SetMusicOnlineLyrics(l.ctx, id, identity, text, now); err != nil {
			t.Fatal(err)
		}
	}
	l.retag("A/x.mp3", "title", "Right Name", "artist", "A")
	l.retag("A/y.mp3", "title", "Spelled Right", "artist", "A")
	l.retag("A/z.mp3", "title", "Stays", "artist", "A", "genre", "Rock") // the same song, with one more tag
	l.scan(false)
	byID := func(id string) *model.MusicTrack {
		t.Helper()
		got, err := l.st.GetMusicTrack(l.ctx, l.scope, id)
		if err != nil || got == nil {
			t.Fatalf("song %s: %v", id, err)
		}
		return got
	}
	if got := byID(x.ID); got.Title != "Right Name" || got.Lyrics != "" || got.LyricsOnline != "" {
		t.Errorf("a file put right as another song kept the first one's words: lyrics %q, %q", got.Lyrics, got.LyricsOnline)
	}
	if got := byID(z.ID); got.Lyrics != "online" || got.LyricsOnline == "" {
		t.Errorf("a song that is still the same song lost the lyrics found for it: %q", got.Lyrics)
	}
	wanting, err := l.st.MusicTracksWantingLyrics(l.ctx, time.Now().Add(-30*24*time.Hour).Unix())
	if err != nil {
		t.Fatal(err)
	}
	asked := map[string]bool{}
	for _, w := range wanting {
		asked[w.ID] = true
	}
	if !asked[x.ID] || !asked[y.ID] || asked[z.ID] {
		t.Errorf("asked about again: the renamed one %v, the one nothing was found for under its old name %v, the unchanged one %v", asked[x.ID], asked[y.ID], asked[z.ID])
	}
}

// The album artist a file names comes before its compilation flag.
func TestAlbumArtistBeforeCompilationFlag(t *testing.T) {
	l := newTestLib(t)
	l.put("Daft Punk/Tron/01.mp3", song{tags: tags("title", "One", "artist", "Daft Punk", "album", "Tron", "album_artist", "Daft Punk", "compilation", "1")})
	l.put("Daft Punk/Tron/02.mp3", song{tags: tags("title", "Two", "artist", "Daft Punk", "album", "Tron", "album_artist", "Daft Punk", "compilation", "1")})
	l.put("Mix/Hits/01.mp3", song{tags: tags("title", "Three", "artist", "Ann", "album", "Hits", "compilation", "1")})
	l.put("Mix/Hits/02.mp3", song{tags: tags("title", "Four", "artist", "Bob", "album", "Hits", "compilation", "1")})
	l.put("Mix/Best/01.mp3", song{tags: tags("title", "Five", "artist", "Ann", "album", "Best", "album_artist", "Various")})
	l.put("Mix/Best/02.mp3", song{tags: tags("title", "Six", "artist", "Bob", "album", "Best", "album_artist", "Various")})
	l.scan(false)
	if got := l.album("Tron").Artist; got != "Daft Punk" {
		t.Errorf("an album that names its artist and is flagged a compilation is filed under %q", got)
	}
	if got := l.album("Hits").Artist; got != VariousArtists {
		t.Errorf("a compilation that names no album artist is filed under %q", got)
	}
	if got := l.album("Best").Artist; got != VariousArtists {
		t.Errorf("an album whose artist is given as \"Various\" is filed under %q", got)
	}
}

// Tags put right in their spelling ("the beatles" to "The Beatles": the same artist and
// album to the library) change the album and the artist too, not only the songs.
func TestNamesAreSpelledAsTheFilesSpellThemNow(t *testing.T) {
	l := newTestLib(t)
	l.put("x/01.mp3", song{tags: tags("title", "One", "artist", "the beatles", "album", "abbey road")})
	l.put("x/02.mp3", song{tags: tags("title", "Two", "artist", "the beatles", "album", "abbey road")})
	l.scan(false)
	first := l.album("abbey road")
	l.retag("x/01.mp3", "title", "One", "artist", "The Beatles", "album", "Abbey Road")
	l.retag("x/02.mp3", "title", "Two", "artist", "The Beatles", "album", "Abbey Road")
	l.scan(false)
	got := l.album("Abbey Road")
	if got.ID != first.ID || got.Artist != "The Beatles" {
		t.Errorf("the album after its tags were put right: %q by %q (the same album: %v)", got.Title, got.Artist, got.ID == first.ID)
	}
	artists, _, _ := l.st.ListMusicArtists(l.ctx, l.scope, store.MusicArtistQuery{})
	if names := artistNames(artists); len(names) != 1 || names[0] != "The Beatles" {
		t.Errorf("the artists: %v", names)
	}
	if tr := l.track("One"); len(tr.Artists) != 1 || tr.Artists[0].Name != "The Beatles" {
		t.Errorf("the song's artists: %+v", tr.Artists)
	}
	// And a scan that finds nothing new leaves the spelling, and the version, alone.
	v := l.version()
	l.scan(false)
	if l.version() != v || l.album("Abbey Road").ID != first.ID {
		t.Errorf("a scan that found nothing changed something: version %d, was %d", l.version(), v)
	}
}

// Who is credited on a song does not depend on the order the files arrived in: an artist
// tag left whole once ("Alpha & Beta", before any song of Alpha's was there) is taken
// apart when Alpha is known.
func TestCreditsDoNotDependOnWhatArrivedFirst(t *testing.T) {
	credits := func(l *testLib) string {
		var out []string
		for _, a := range l.track("Duet").Artists {
			out = append(out, a.Name)
		}
		return strings.Join(out, " + ")
	}
	together := newTestLib(t)
	together.put("Misc/duet.mp3", song{tags: tags("title", "Duet", "artist", "Alpha & Beta")})
	together.put("Alpha/solo.mp3", song{tags: tags("title", "Solo", "artist", "Alpha")})
	together.scan(false)
	want := credits(together)
	if want != "Alpha + Beta" {
		t.Fatalf("read together: %q", want)
	}
	l := newTestLib(t)
	l.put("Misc/duet.mp3", song{tags: tags("title", "Duet", "artist", "Alpha & Beta")})
	l.scan(false)
	if got := credits(l); got != "Alpha & Beta" {
		t.Fatalf("with nothing else known the tag is one name: %q", got)
	}
	l.put("Alpha/solo.mp3", song{tags: tags("title", "Solo", "artist", "Alpha")})
	l.scan(false)
	l.scan(true) // everything read again
	if got := credits(l); got != want {
		t.Errorf("the duet first, the solo artist later, then everything read again: %q, want %q", got, want)
	}
	// A duo that is one artist by its own folder stays one.
	duo := newTestLib(t)
	duo.put("Simon & Garfunkel/a.mp3", song{tags: tags("title", "Duet", "artist", "Simon & Garfunkel")})
	duo.put("Simon/b.mp3", song{tags: tags("title", "Solo", "artist", "Simon")})
	duo.scan(false)
	duo.scan(true)
	if got := credits(duo); got != "Simon & Garfunkel" {
		t.Errorf("a duo with a folder of its own: %q", got)
	}
}

// A file put right as another song, in the same pass in which a file of the old song
// went: the old song's plays are not handed to it.
func TestARetaggedFileIsNotTheOldSongsHeir(t *testing.T) {
	l := newTestLib(t)
	l.put("A/one.mp3", song{tags: tags("title", "Song", "artist", "A")})
	l.put("A/two.mp3", song{tags: tags("title", "Song", "artist", "A")}) // mistagged: really another song
	l.scan(false)
	var one, two model.MusicTrack
	for _, tr := range l.tracks() {
		if filepath.Base(tr.Path) == "one.mp3" {
			one = tr
		} else {
			two = tr
		}
	}
	l.markHeard(one.ID, 4)
	l.retag("A/two.mp3", "title", "Another Song", "artist", "A")
	l.remove("A/one.mp3")
	l.scan(false)
	got := l.tracks()
	if len(got) != 1 || got[0].ID != two.ID || got[0].Title != "Another Song" {
		t.Fatalf("left: %v", titles(got))
	}
	if got[0].PlayCount != 0 || got[0].Favorite {
		t.Errorf("another song was given the plays (%d) and the favourite (%v) of the one that went", got[0].PlayCount, got[0].Favorite)
	}
	var hidden int
	if err := l.st.DB().QueryRowContext(l.ctx, `SELECT COUNT(*) FROM music_tracks WHERE id = ? AND missing_since IS NOT NULL`, one.ID).Scan(&hidden); err != nil || hidden != 1 {
		t.Errorf("the song whose file went is kept, hidden, with its history: %d rows (%v)", hidden, err)
	}
}

// ---- files that move ----

// A moved file keeps its song when the song is told by its place: a file with no title
// tag is named for its file, and of two artists in a tag the folder's leads.
func TestMovedFileWhoseSongIsToldByItsPlace(t *testing.T) {
	l := newTestLib(t)
	l.put("A/first name.mp3", song{tags: tags("artist", "A"), contents: "the very same bytes 1"})
	l.put("A/keep.mp3", song{tags: tags("title", "Keep", "artist", "A")})
	l.put("A/collab.mp3", song{tags: tags("title", "Collab", "artist", "A & B"), contents: "the very same bytes 22"})
	l.put("B/own.mp3", song{tags: tags("title", "Own", "artist", "B")})
	l.scan(false)
	untagged, collab := l.track("first name"), l.track("Collab")
	l.markHeard(untagged.ID, 2)
	l.markHeard(collab.ID, 3)
	l.move("A/first name.mp3", "A/second name.mp3")
	l.move("A/collab.mp3", "B/collab.mp3")
	res := l.scan(false)
	if res.Added != 0 || res.Missing != 0 || res.Moved != 2 {
		t.Errorf("two files moved: %+v", res)
	}
	if got := l.track("second name"); got.ID != untagged.ID || got.PlayCount != 2 || !got.Favorite {
		t.Errorf("the renamed file with no title tag: the same song %v, %d plays, favourite %v", got.ID == untagged.ID, got.PlayCount, got.Favorite)
	}
	if got := l.track("Collab"); got.ID != collab.ID || got.PlayCount != 3 || got.Artists[0].Name != "B" {
		t.Errorf("the file moved to the other artist's folder: the same song %v, %d plays, led by %q", got.ID == collab.ID, got.PlayCount, got.Artists[0].Name)
	}
	if n := len(l.tracks()); n != 4 {
		t.Errorf("songs listed: %d, want 4", n)
	}
}

// A file moved from one music folder to another is the same song, in either direction.
func TestMovedBetweenMusicFolders(t *testing.T) {
	for _, toSecond := range []bool{true, false} {
		l := newTestLib(t)
		second, put := l.secondFolder("Music2")
		l.put("A/keep.mp3", song{tags: tags("title", "Keep", "artist", "A")})
		put("A/stay.mp3", song{tags: tags("title", "Stay", "artist", "A")})
		from, to := l.root, second.Root
		if toSecond {
			l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), contents: "same bytes"})
		} else {
			put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), contents: "same bytes"})
			from, to = second.Root, l.root
		}
		l.scanAll()
		before := l.track("One")
		l.markHeard(before.ID, 5)
		for _, ext := range []string{"", ".probe"} {
			if err := os.Rename(filepath.Join(from, "A", "one.mp3"+ext), filepath.Join(to, "A", "one.mp3"+ext)); err != nil {
				t.Fatal(err)
			}
		}
		l.scanAll()
		after := l.track("One")
		if after.ID != before.ID || after.PlayCount != 5 || !after.Favorite {
			t.Errorf("moved to the second folder %v: the same song %v, %d plays, favourite %v", toSecond, after.ID == before.ID, after.PlayCount, after.Favorite)
		}
		if !strings.HasPrefix(after.Path, to) {
			t.Errorf("the song's file is at %q", after.Path)
		}
		var rows int
		if err := l.st.DB().QueryRowContext(l.ctx, `SELECT COUNT(*) FROM music_tracks`).Scan(&rows); err != nil || rows != 3 {
			t.Errorf("rows kept: %d (%v), want 3 (no hidden twin left behind)", rows, err)
		}
		// A copy (the first file still where it was) is another file of the song, not a move.
		data, _ := os.ReadFile(filepath.Join(to, "A", "one.mp3"))
		probe, _ := os.ReadFile(filepath.Join(to, "A", "one.mp3.probe"))
		os.WriteFile(filepath.Join(from, "A", "copy.mp3"), data, 0o644)
		os.WriteFile(filepath.Join(from, "A", "copy.mp3.probe"), probe, 0o644)
		l.scanAll()
		kept, err := l.st.GetMusicTrack(l.ctx, l.scope, before.ID)
		if err != nil || kept == nil || kept.PlayCount != 5 || !strings.HasPrefix(kept.Path, to) {
			t.Errorf("after a copy was made the song lost its row or its plays: %+v (%v)", kept, err)
		}
	}
}

// A sub-folder that cannot be read is not a folder of deleted songs.
func TestUnreadableSubfolderKeepsItsSongs(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads everything")
	}
	l := newTestLib(t)
	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A")})
	l.put("B/two.mp3", song{tags: tags("title", "Two", "artist", "B")})
	l.put("B/deep/three.mp3", song{tags: tags("title", "Three", "artist", "B")})
	l.scan(false)
	dir := filepath.Join(l.root, "B")
	if err := os.Chmod(dir, 0); err != nil {
		t.Fatal(err)
	}
	defer os.Chmod(dir, 0o755)
	v := l.version()
	res := l.scan(false)
	if res.Missing != 0 || len(l.tracks()) != 3 || l.version() != v {
		t.Errorf("with a folder that cannot be read: %+v; listed %v; version moved by %d", res, titles(l.tracks()), l.version()-v)
	}
	if len(res.Problems) != 1 || !strings.Contains(res.Problems[0], "B cannot be read") || !strings.Contains(res.Problems[0], "2 songs") {
		t.Errorf("what the scan says of it: %v", res.Problems)
	}
	// Readable again, with one file really gone: that one is missed.
	os.Chmod(dir, 0o755)
	l.remove("B/two.mp3")
	if res := l.scan(false); res.Missing != 1 || len(l.tracks()) != 2 {
		t.Errorf("after the folder could be read again: %+v; listed %v", res, titles(l.tracks()))
	}
}

// ---- the rest ----

// What a scan changed is acted on once, also when another pass ran after it and found
// nothing: asked for while a scan runs, a second pass wrote its empty result over the first.
func TestWhatAScanChangedIsRememberedUntilActedOn(t *testing.T) {
	l := newTestLib(t)
	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A", "album", "Alb")})
	l.put("A/two.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "Alb")})
	l.scan(false)
	if !l.svc.takeChanged() {
		t.Fatal("the first scan of a library changed nothing?")
	}
	if l.svc.takeChanged() {
		t.Fatal("told twice of one change")
	}
	l.retag("A/two.mp3", "title", "Two", "artist", "A", "album", "Other")
	l.scan(false) // the pass that sees the change
	l.scan(false) // the pass asked for meanwhile: it finds nothing
	if !l.svc.takeChanged() {
		t.Error("a change seen by the pass before the last was forgotten")
	}
	l.scan(false)
	if l.svc.takeChanged() {
		t.Error("a scan that found nothing counts as a change")
	}
}

// Two albums whose titles differ only by a sign at their head are two albums.
func TestAlbumsThatDifferByASign(t *testing.T) {
	l := newTestLib(t)
	l.put("Ed/Divide/1.mp3", song{tags: tags("title", "Eraser", "artist", "Ed", "album", "÷ (Deluxe)")})
	l.put("Ed/Divide/2.mp3", song{tags: tags("title", "Dive", "artist", "Ed", "album", "÷ (Deluxe)")})
	l.put("Ed/Plus/1.mp3", song{tags: tags("title", "The A Team", "artist", "Ed", "album", "+ (Deluxe)")})
	l.put("Ed/Plus/2.mp3", song{tags: tags("title", "Drunk", "artist", "Ed", "album", "+ (Deluxe)")})
	l.scan(false)
	if a, b := l.album("÷ (Deluxe)"), l.album("+ (Deluxe)"); a.ID == b.ID || a.TrackCount != 2 || b.TrackCount != 2 {
		t.Errorf("÷ has %d songs, + has %d, the same album: %v", a.TrackCount, b.TrackCount, a.ID == b.ID)
	}
	// Every other title is found as before: the same album however it is cased, spaced or accented.
	for _, same := range [][2]string{{"Abbey Road", "abbey  road"}, {"Beyoncé", "BEYONCE"}, {"÷", "÷"}, {"(Deluxe) ÷", "(deluxe) ÷"}, {"1989", "1989"}} {
		if AlbumKey("Ed", same[0]) != AlbumKey("ed", same[1]) {
			t.Errorf("%q and %q are two albums", same[0], same[1])
		}
	}
	if AlbumKey("Ed", "Abbey Road") != Fold("Ed")+keySep+Fold("Abbey Road") {
		t.Error("the key of an ordinary title changed: every album of the library would get a new id")
	}
	if AlbumKey("Ed", "÷ (Deluxe)") == AlbumKey("Ed", "(Deluxe)") {
		t.Error("a title with a sign at its head is the same album as the title without it")
	}
}

// ROXY_MUSIC_ROOTS naming a folder and one inside it makes one music folder, not two that
// read the same files.
func TestConfiguredRootsThatLieInEachOther(t *testing.T) {
	l := newTestLib(t)
	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A")})
	l.put("Sub/B/two.mp3", song{tags: tags("title", "Two", "artist", "B")})
	beside := filepath.Join(filepath.Dir(l.root), "Beside")
	os.MkdirAll(beside, 0o755)
	if err := EnsureFolders(l.ctx, l.st, []string{l.root, filepath.Join(l.root, "Sub"), filepath.Dir(l.root), beside, l.root + "2"}); err != nil {
		t.Fatal(err)
	}
	fs, _ := l.st.MusicFolders(l.ctx)
	var roots []string
	for _, f := range fs {
		roots = append(roots, filepath.Base(f.Root))
	}
	// The one inside it and the one around it are left out; a folder beside it, and one
	// whose name only begins the same, are folders of their own.
	if got := strings.Join(roots, " "); got != "Music Beside Music2" {
		t.Errorf("music folders: %q", got)
	}
	for i := 0; i < 2; i++ {
		if err := l.svc.Scan(l.ctx, false); err != nil || l.svc.Status().Error != "" {
			t.Errorf("scan %d: %v, %q", i+1, err, l.svc.Status().Error)
		}
	}
	if n := len(l.tracks()); n != 2 {
		t.Errorf("songs: %d", n)
	}
}

// A favourite album renamed by retagging the songs it still has keeps its mark, also when
// one of its songs went last week and is kept hidden.
func TestRenamedAlbumWithAHiddenSongKeepsItsMark(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Alb/1.mp3", song{tags: tags("title", "One", "artist", "A", "album", "Albm")})
	l.put("A/Alb/2.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "Albm")})
	l.put("A/Alb/3.mp3", song{tags: tags("title", "Three", "artist", "A", "album", "Albm")})
	l.scan(false)
	l.like("album", l.track("One").AlbumID)
	l.remove("A/Alb/3.mp3")
	l.scan(false)
	if got := l.liked(); got != "album Albm" {
		t.Fatalf("before the rename: %q", got)
	}
	l.retag("A/Alb/1.mp3", "title", "One", "artist", "A", "album", "Album")
	l.retag("A/Alb/2.mp3", "title", "Two", "artist", "A", "album", "Album")
	l.scan(false)
	if got := l.liked(); got != "album Album" {
		t.Errorf("after the rename: %q", got)
	}
}
