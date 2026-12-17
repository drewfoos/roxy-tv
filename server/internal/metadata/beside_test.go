package metadata

import (
	"bytes"
	"image"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// within runs f and fails the test when it has not returned after a while: a file opened
// by its name may be a pipe that never answers.
func within(t *testing.T, what string, f func()) {
	t.Helper()
	done := make(chan struct{})
	go func() { f(); close(done) }()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatalf("%s: not done after 5 s (held by a pipe in a file's place)", what)
	}
}

// Only a picture in a library's own folders is read from disk: an address a provider
// answered with ("file://" and a path anywhere on the server) is not, and neither is a
// pipe named as a picture (it was opened by its name and waited for ever).
func TestOnlyPicturesInTheLibraryAreReadFromDisk(t *testing.T) {
	f := newFixture(t, false)
	data := t.TempDir()
	safefs.Init(data)
	f.svc.cfg = &config.Config{DataDir: data}
	var buf bytes.Buffer
	if err := png.Encode(&buf, image.NewRGBA(image.Rect(0, 0, 8, 4))); err != nil {
		t.Fatal(err)
	}
	outside := filepath.Join(t.TempDir(), "secret.png")
	if err := os.WriteFile(outside, buf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	f.svc.fetchImage(f.ctx, f.series.ID, "poster", "file://"+outside)
	if img, _ := f.st.GetItemImage(f.ctx, f.series.ID, "poster"); img != nil {
		t.Errorf("a picture outside the libraries was read: %+v", img)
	}

	pipe := filepath.Join(f.lib.Root, "poster.png")
	if err := syscall.Mkfifo(pipe, 0o644); err != nil {
		t.Skip("no named pipes here:", err)
	}
	within(t, "a pipe named as a poster", func() { f.svc.fetchImage(f.ctx, f.series.ID, "poster", "file://"+pipe) })
	if img, _ := f.st.GetItemImage(f.ctx, f.series.ID, "poster"); img != nil {
		t.Errorf("a pipe was read as a poster: %+v", img)
	}

	inside := filepath.Join(f.lib.Root, "folder.png")
	if err := os.WriteFile(inside, buf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	f.svc.fetchImage(f.ctx, f.series.ID, "poster", "file://"+inside)
	if img, _ := f.st.GetItemImage(f.ctx, f.series.ID, "poster"); img == nil {
		t.Error("the library's own picture was not read")
	}
}

// An .nfo is read only as a regular file of a sane size: a pipe in its place is refused at
// once (it held the metadata pass for good) and one of more than maxNFO is not read whole.
func TestAnNFOIsReadOnlyAsASmallFile(t *testing.T) {
	dir := t.TempDir()
	pipe := filepath.Join(dir, "tvshow.nfo")
	if err := syscall.Mkfifo(pipe, 0o644); err != nil {
		t.Skip("no named pipes here:", err)
	}
	within(t, "a pipe named as an .nfo", func() {
		if doc, err := readNFO(pipe); err == nil || doc != nil {
			t.Errorf("a pipe read as an .nfo: %+v %v", doc, err)
		}
	})
	within(t, "a pipe named as an episode's .nfo", func() {
		if docs, err := readNFOAll(pipe); err == nil || docs != nil {
			t.Errorf("a pipe read as an .nfo: %+v %v", docs, err)
		}
	})

	big := filepath.Join(dir, "movie.nfo")
	body := "<movie><title>Big</title></movie>\n<!-- " + strings.Repeat("x", maxNFO) + " -->"
	if err := os.WriteFile(big, []byte(body), 0o644); err != nil {
		t.Fatal(err)
	}
	if doc, err := readNFO(big); err == nil || doc != nil {
		t.Errorf("an .nfo larger than %d bytes was read: %+v %v", maxNFO, doc, err)
	}
	small := filepath.Join(dir, "small.nfo")
	if err := os.WriteFile(small, []byte("<movie><title>Small</title></movie>"), 0o644); err != nil {
		t.Fatal(err)
	}
	if doc, err := readNFO(small); err != nil || doc == nil || doc.Title != "Small" {
		t.Errorf("a small .nfo: %+v %v", doc, err)
	}
	if doc, err := readNFO(filepath.Join(dir, "none.nfo")); err != nil || doc != nil {
		t.Errorf("no .nfo: %+v %v", doc, err)
	}
}
