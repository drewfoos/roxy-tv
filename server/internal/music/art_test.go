package music

import (
	"errors"
	"os"
	"path/filepath"
	"slices"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

func newArtStore(t *testing.T) *ArtStore {
	t.Helper()
	data := t.TempDir()
	safefs.Init(data)
	return NewArtStore(filepath.Join(data, "cache", "music", "art"))
}

// The same picture is kept once, under an address made from its bytes; what is not a
// picture is refused.
func TestArtStorePut(t *testing.T) {
	a := newArtStore(t)
	pic := testPicture(t, 1)
	h1, err := a.Put(pic)
	if err != nil {
		t.Fatal(err)
	}
	h2, err := a.Put(append([]byte(nil), pic...))
	if err != nil || h1 != h2 {
		t.Fatalf("the same bytes got two addresses: %q %q (%v)", h1, h2, err)
	}
	if !ValidArtHash(h1) || !a.Has(h1) {
		t.Fatalf("hash %q", h1)
	}
	if got, _ := os.ReadFile(a.Path(h1)); string(got) != string(pic) {
		t.Error("the stored picture is not the one given")
	}
	other, _ := a.Put(testPicture(t, 2))
	if other == h1 {
		t.Error("two pictures share an address")
	}
	for name, data := range map[string][]byte{
		"nothing":    nil,
		"text":       []byte("<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>"),
		"half a PNG": pic[:20],
		"too large":  make([]byte, maxArtBytes+1),
	} {
		if _, err := a.Put(data); !errors.Is(err, ErrNotAPicture) {
			t.Errorf("%s was kept as a picture: %v", name, err)
		}
	}
	for _, bad := range []string{"", "abc", "../../etc/passwd", h1 + "0", "ZZ" + h1[2:]} {
		if ValidArtHash(bad) || a.Has(bad) {
			t.Errorf("%q passed as a hash", bad)
		}
	}
}

// Pictures nothing shows any more are removed with their resized copies; a store most of
// which looks unused is left alone (the library's drive is not there).
func TestArtStoreSweep(t *testing.T) {
	a := newArtStore(t)
	var hashes []string
	for i := 0; i < 30; i++ {
		h, err := a.Put(testPicture(t, uint8(i+1)))
		if err != nil {
			t.Fatal(err)
		}
		hashes = append(hashes, h)
		if err := os.WriteFile(a.Path(h)+".w160.jpg", []byte("copy"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	keep := map[string]bool{}
	for _, h := range hashes[:25] {
		keep[h] = true
	}
	n, err := a.Sweep(keep, false)
	if err != nil || n != 10 { // 5 pictures and their 5 copies
		t.Fatalf("swept %d files: %v", n, err)
	}
	for i, h := range hashes {
		_, e1 := os.Stat(a.Path(h))
		_, e2 := os.Stat(a.Path(h) + ".w160.jpg")
		if kept := e1 == nil && e2 == nil; kept != (i < 25) {
			t.Errorf("picture %d: kept=%v", i, kept)
		}
	}
	// Nothing in use at all: not believed.
	if n, err := a.Sweep(map[string]bool{}, false); err == nil || n != 0 {
		t.Errorf("an empty library emptied the store: %d %v", n, err)
	}
	if !a.Has(hashes[0]) {
		t.Error("pictures went although the sweep refused")
	}
	// A store that does not exist yet is nothing to sweep.
	if n, err := NewArtStore(filepath.Join(t.TempDir(), "none")).Sweep(nil, false); n != 0 || err != nil {
		t.Errorf("%d %v", n, err)
	}
}

func TestPickFolderArt(t *testing.T) {
	names := []string{"01 - Song.mp3", "Folder.JPG", "cover.png", "back.jpg", "cover.txt", "artist.webp"}
	if got := pickFolderArt(names); got != "cover.png" {
		t.Errorf("album picture: %q", got)
	}
	if got := pickFolderArt(names, "artist"); got != "artist.webp" {
		t.Errorf("artist picture: %q", got)
	}
	if got := pickFolderArt([]string{"back.jpg", "cover.txt"}); got != "" {
		t.Errorf("%q", got)
	}
	// The names rips use as well: "jacket" in Japanese CD rips, "AlbumArt" from Windows.
	for _, n := range []string{"jacket.jpg", "AlbumArt.jpg"} {
		if got := pickFolderArt([]string{"01 - Song.flac", "back.jpg", n}); got != n {
			t.Errorf("a folder with %s: %q", n, got)
		}
	}
	if got := pickFolderArt([]string{"jacket.jpg", "cover.jpg"}); got != "cover.jpg" {
		t.Errorf("cover.jpg did not come before jacket.jpg: %q", got)
	}
}

// The names other servers keep an album's picture under: "poster" and "default"
// (Jellyfin; Plex took both), "thumb" (Kodi). Each alone is the cover; each comes after
// the names read before, in that order.
func TestAlbumPicturesByOtherServersNames(t *testing.T) {
	for _, n := range []string{"poster.jpg", "Default.PNG", "thumb.jpg"} {
		if got := pickFolderArt([]string{"01 - Song.mp3", "back.jpg", n}); got != n {
			t.Errorf("a folder with %s alone: %q", n, got)
		}
	}
	order := []string{"cover.jpg", "folder.jpg", "front.jpg", "album.jpg", "jacket.jpg", "albumart.jpg", "poster.jpg", "default.jpg", "thumb.jpg"}
	for i := range order {
		names := append([]string{}, order[i:]...)
		slices.Reverse(names)
		if got := pickFolderArt(names); got != order[i] {
			t.Errorf("among %v: %q, want %q", names, got, order[i])
		}
	}
}

// Most pictures looking unused is not believed at once (a drive that is away looks so).
// It was not believed ever: where they really were unused the sweep held back at every
// pass for good, with a warning each time. It holds back for a day, says so once, and
// then takes them; a sweep that runs lets go of the time it had written down.
func TestTheSweepHoldsBackForADayNotForGood(t *testing.T) {
	a := newArtStore(t)
	var hashes []string
	for i := 0; i < 30; i++ {
		h, err := a.Put(testPicture(t, uint8(40+i)))
		if err != nil {
			t.Fatal(err)
		}
		hashes = append(hashes, h)
	}
	keep := map[string]bool{hashes[0]: true}
	var held *SweepHeld
	if n, err := a.Sweep(keep, false); n != 0 || !errors.As(err, &held) || !held.First || held.Unused != 29 || held.Of != 30 {
		t.Fatalf("the first sweep: %d, %v (%+v)", n, err, held)
	}
	if n, err := a.Sweep(keep, false); n != 0 || !errors.As(err, &held) || held.First {
		t.Fatalf("the second sweep held back as if for the first time, or did not: %d, %v (%+v)", n, err, held)
	}
	// A day on, it still looks so.
	waits := filepath.Join(a.dir, sweepWaits)
	long := time.Now().Add(-sweepWaitsFor - time.Minute)
	if err := os.Chtimes(waits, long, long); err != nil {
		t.Fatal(err)
	}
	n, err := a.Sweep(keep, false)
	if err != nil || n != 29 {
		t.Fatalf("after a day: removed %d, %v", n, err)
	}
	if !a.Has(hashes[0]) || a.Has(hashes[1]) {
		t.Error("the picture in use went, or one that is not stayed")
	}
	if _, err := os.Stat(waits); err == nil {
		t.Error("the time the sweep first held back is still written down after it ran")
	}
	// Held back, then right again by itself (the drive is back): the next time it holds
	// back starts a day of its own.
	for i := 1; i < 30; i++ {
		if _, err := a.Put(testPicture(t, uint8(40+i))); err != nil {
			t.Fatal(err)
		}
	}
	a.Sweep(keep, false)
	os.Chtimes(waits, long, long)
	all := map[string]bool{}
	for _, h := range hashes {
		all[h] = true
	}
	if n, err := a.Sweep(all, false); n != 0 || err != nil {
		t.Fatalf("a sweep with everything in use: %d, %v", n, err)
	}
	if n, err := a.Sweep(keep, false); n != 0 || !errors.As(err, &held) || !held.First {
		t.Fatalf("held back anew, it did not start a day of its own: %d, %v (%+v)", n, err, held)
	}
}

// A power cut can leave a picture's file empty (written, renamed into place, not yet on
// the disk). It was "in the store" for good: every song it was the cover of showed none.
// An empty one is not had, and is written again.
func TestAnEmptyCoverIsMadeAgain(t *testing.T) {
	a := newArtStore(t)
	pic := testPicture(t, 3)
	h, err := a.Put(pic)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Truncate(a.Path(h), 0); err != nil {
		t.Fatal(err)
	}
	if a.Has(h) {
		t.Error("an empty file is taken for the picture")
	}
	if again, err := a.Put(pic); err != nil || again != h {
		t.Fatalf("put again: %q %v", again, err)
	}
	if got, _ := os.ReadFile(a.Path(h)); string(got) != string(pic) {
		t.Errorf("the picture was not written again: %d bytes", len(got))
	}
}
