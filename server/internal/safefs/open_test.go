//go:build linux

package safefs

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

// within fails the test if fn has not returned in a second: the thing guarded against is
// an open that never returns.
func within(t *testing.T, what string, fn func()) {
	t.Helper()
	done := make(chan struct{})
	go func() { fn(); close(done) }()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatalf("%s did not return", what)
	}
}

// A named pipe, a device, a folder or a socket with a file's name is not opened as a
// file. A pipe that nobody writes to held the open for good: every request for "the
// lyrics" of the song beside it waited with a thread of its own.
func TestOpenRegularOpensOnlyRegularFiles(t *testing.T) {
	dir := t.TempDir()
	file := filepath.Join(dir, "song.lrc")
	if err := os.WriteFile(file, []byte("[00:01.00]la"), 0o644); err != nil {
		t.Fatal(err)
	}
	pipe := filepath.Join(dir, "pipe.lrc")
	if err := syscall.Mkfifo(pipe, 0o644); err != nil {
		t.Skip("no named pipes here:", err)
	}
	within(t, "opening a pipe nobody writes to", func() {
		if f, _, err := OpenRegular(pipe); !errors.Is(err, ErrNotAFile) {
			if f != nil {
				f.Close()
			}
			t.Errorf("a pipe was opened as a file: %v", err)
		}
		if _, err := ReadRegular(pipe, 1<<20); !errors.Is(err, ErrNotAFile) {
			t.Errorf("a pipe was read as a file: %v", err)
		}
	})
	for name, path := range map[string]string{"a folder": dir, "a device": "/dev/zero", "a link to a device": func() string {
		l := filepath.Join(dir, "zero.flac")
		_ = os.Symlink("/dev/zero", l)
		return l
	}()} {
		within(t, "opening "+name, func() {
			if _, err := ReadRegular(path, 1<<20); !errors.Is(err, ErrNotAFile) {
				t.Errorf("%s was read as a file: %v", name, err)
			}
		})
	}
	b, err := ReadRegular(file, 1<<20)
	if err != nil || string(b) != "[00:01.00]la" {
		t.Errorf("a file: %q %v", b, err)
	}
	// No larger than asked: by its size, and by what is read whatever its size said.
	if _, err := ReadRegular(file, 5); !errors.Is(err, ErrTooLarge) {
		t.Errorf("a file larger than allowed: %v", err)
	}
	if b, err := ReadRegular(file, 12); err != nil || len(b) != 12 {
		t.Errorf("a file exactly as large as allowed: %d bytes, %v", len(b), err)
	}
	if _, err := ReadRegular(filepath.Join(dir, "none"), 10); !os.IsNotExist(err) {
		t.Errorf("a file that is not there: %v", err)
	}
}

// OpenMedia checks the file it opened, not the name it was opened by. A name that passed
// the check and is then made a link out of the media folders (by somebody who can write
// in one) is not followed: the server's database was sent as a song that way.
func TestOpenMediaChecksWhatItOpened(t *testing.T) {
	base := t.TempDir()
	media, config := filepath.Join(base, "media"), filepath.Join(base, "config")
	for _, d := range []string{filepath.Join(media, "Album"), config} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	secret := filepath.Join(config, "roxy.db")
	song := filepath.Join(media, "Album", "song.mp3")
	if err := os.WriteFile(secret, []byte("SECRET"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(song, []byte("audio"), 0o644); err != nil {
		t.Fatal(err)
	}
	old := mediaDirs
	SetMediaRoots([]string{media})
	t.Cleanup(func() { mu.Lock(); mediaDirs = old; mu.Unlock() })

	f, fi, err := OpenMedia(song)
	if err != nil || fi.Size() != 5 {
		t.Fatalf("a song: %v", err)
	}
	f.Close()
	if b, err := ReadMedia(song, 100); err != nil || string(b) != "audio" {
		t.Errorf("a song read whole: %q %v", b, err)
	}
	// A link out, from the start: refused by the name already.
	link := filepath.Join(media, "Album", "song.lrc")
	if err := os.Symlink(secret, link); err != nil {
		t.Fatal(err)
	}
	if _, err := ReadMedia(link, 100); !errors.Is(err, ErrEscapes) {
		t.Errorf("a link out of the media folders was read: %v", err)
	}
	// The swap: the name is checked (a file inside), then made a link out, then opened.
	real, err := MediaPath(song)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(song); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(secret, song); err != nil {
		t.Fatal(err)
	}
	if f, _, err := openChecked(real); !errors.Is(err, ErrEscapes) {
		got := ""
		if f != nil {
			b := make([]byte, 16)
			n, _ := f.Read(b)
			got = string(b[:n])
			f.Close()
		}
		t.Errorf("a name swapped for a link out after its check was opened: err %v, read %q", err, got)
	}
	// A folder on the way swapped, the same.
	if err := os.Remove(song); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(song, []byte("audio"), 0o644); err != nil {
		t.Fatal(err)
	}
	real, _ = MediaPath(song)
	if err := os.Rename(filepath.Join(media, "Album"), filepath.Join(media, "Album.was")); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(config, "song.mp3"), []byte("SECRET2"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(config, filepath.Join(media, "Album")); err != nil {
		t.Fatal(err)
	}
	if f, _, err := openChecked(real); !errors.Is(err, ErrEscapes) {
		if f != nil {
			f.Close()
		}
		t.Errorf("a folder swapped for a link out after the check was followed: %v", err)
	}
	// A pipe inside a media folder is refused there too, at once.
	pipe := filepath.Join(media, "Album.was", "pipe.lrc")
	if err := syscall.Mkfifo(pipe, 0o644); err == nil {
		within(t, "reading a pipe among the media", func() {
			if _, err := ReadMedia(pipe, 100); !errors.Is(err, ErrNotAFile) {
				t.Errorf("a pipe among the media was read: %v", err)
			}
		})
	}
	if !strings.HasPrefix(real, media) {
		t.Fatalf("test set up wrongly: %s", real)
	}
}
