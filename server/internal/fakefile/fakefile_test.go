package fakefile

import (
	"bytes"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// windows is the start of a Windows program: "MZ", the place of its own header at 0x3C
// (here 0x80), and that header ("PE\0\0").
func windows(peAt int) string {
	h := []byte("MZ\x90\x00" + strings.Repeat("\x00", 0x3c-4))
	h = append(h, byte(peAt), byte(peAt>>8), 0, 0)
	for len(h) < peAt {
		h = append(h, 0)
	}
	return string(h) + "PE\x00\x00\x4c\x01"
}

// blueRay is the start of a Blu-ray stream (a 4-byte time before each 188-byte packet)
// whose time happens to read as start.
func blueRay(start string) string {
	packet := "\x47" + strings.Repeat("\xff", 187)
	return start + strings.Repeat("\x00", 4-len(start)) + packet + "\x00\x00\x00\x00" + packet
}

func TestWhatAFileIsByItsStart(t *testing.T) {
	for _, c := range []struct{ name, head, want string }{
		{"windows program", windows(0x80), "a Windows program"},
		{"linux program", "\x7fELF\x02\x01", "a Linux program"},
		{"script", "#!/bin/sh\n", "a script"},
		{"script with a space", "#! /usr/bin/env python\n", "a script"},
		{"zip", "PK\x03\x04\x14", "a zip archive"},
		{"rar", "Rar!\x1a\x07\x01", "a rar archive"},
		{"7z", "7z\xbc\xaf\x27\x1c\x00", "a 7z archive"},
		{"java", "\xca\xfe\xba\xbe", "a Java or macOS program"},
		{"macos", "\xcf\xfa\xed\xfe", "a macOS program"},
		{"macos 32", "\xce\xfa\xed\xfe", "a macOS program"},
		{"android", "dex\n035\x00", "an Android program"},

		// Real media begins otherwise: told nothing.
		{"matroska", "\x1a\x45\xdf\xa3\x01", ""},
		{"mp4", "\x00\x00\x00\x20ftypisom", ""},
		{"mp3 tagged", "ID3\x04\x00", ""},
		{"mp3 untagged", "\xff\xfb\x90\x64", ""},
		{"flac", "fLaC\x00", ""},
		{"ogg", "OggS\x00", ""},
		{"avi", "RIFF\x24\x00\x00\x00AVI ", ""},
		{"transport stream", "\x47" + strings.Repeat("\xff", 187) + "\x47", ""},
		{"nothing", "", ""},
		{"one letter", "M", ""},

		// What only looks like a program at its first bytes is not one.
		{"MZ and no program header", "MZ\x90\x00" + strings.Repeat("\x00", 200), ""},
		{"the header named past what is read", windows(0x80)[:0x60], ""},
		{"AMR sound", "#!AMR\n\x3c", ""},
		{"#! and no path", "#!\x00\x01", ""},
		{"rar's word alone", "Rar!\x00", ""},

		// Headers made wrong on purpose: no place is trusted, nothing is read past the end.
		{"its header's place the largest there is", "MZ" + strings.Repeat("\x00", 0x3a) + "\xff\xff\xff\xff" + "PE\x00\x00", ""},
		{"its header's place just past the end", windows(0x80)[:0x3c] + "\x7d\x00\x00\x00" + strings.Repeat("\x00", 0x3d) + "PE\x00", ""},
		{"its header right at the end", windows(0x80)[:0x84], "a Windows program"},
		{"MZ and too short to name a header", "MZ\x90\x00\x03", ""},
		{"its header's place in its own place", "MZ" + strings.Repeat("\x00", 0x3a) + "\x3c\x00\x00\x00", ""},
		// A Blu-ray stream's first bytes are a time, and can be anything: its packets win.
		{"Blu-ray beginning as a script", blueRay("#!/"), ""},
		{"Blu-ray beginning as a zip", blueRay("PK\x03\x04"), ""},
	} {
		if got := What([]byte(c.head)); got != c.want {
			t.Errorf("%s: %q, want %q", c.name, got, c.want)
		}
	}
}

func TestCheckRefusesAFakeAndLetsMediaBe(t *testing.T) {
	dir := t.TempDir()
	write := func(name, content string) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	err := Check(write("episode.mkv", windows(0x80)+" this program cannot be run in DOS mode"))
	if !errors.Is(err, ErrNotMedia) || err.Error() != "not media: it is a Windows program" {
		t.Errorf("a program named as an episode: %v", err)
	}
	if err := Check(write("real.mkv", "\x1a\x45\xdf\xa3 matroska")); err != nil {
		t.Errorf("a real one: %v", err)
	}
	if err := Check(write("tiny.mkv", "")); err != nil {
		t.Errorf("an empty file is not judged here: %v", err)
	}
	if err := Check(filepath.Join(dir, "gone.mkv")); err != nil {
		t.Errorf("a file not there is not judged here: %v", err)
	}
}

// Where a file is sent, it is looked at where it is open, and left at the place it was.
func TestCheckOpenLeavesTheFileWhereItWas(t *testing.T) {
	p := filepath.Join(t.TempDir(), "song.mp3")
	if err := os.WriteFile(p, []byte("PK\x03\x04 an archive named as a song"), 0o644); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(p)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if _, err := f.Seek(5, io.SeekStart); err != nil {
		t.Fatal(err)
	}
	if err := CheckOpen(f); !errors.Is(err, ErrNotMedia) {
		t.Errorf("an open archive: %v", err)
	}
	if at, _ := f.Seek(0, io.SeekCurrent); at != 5 {
		t.Errorf("the file was left at %d, want 5", at)
	}
}

// What is handed whatever comes: it never fails, what begins as media is never a fake, and
// a file is judged by the part of it that is read (CheckOpen, the first headSize bytes).
func FuzzWhat(f *testing.F) {
	for _, seed := range []string{
		windows(0x80), windows(0x40), windows(0xff0), "MZ" + strings.Repeat("\xff", 0x40),
		"#!/bin/sh", "#!AMR\n", "PK\x03\x04", "Rar!\x1a\x07\x00", "\x7fELF", "dex\n035",
		"\x1a\x45\xdf\xa3", "\x00\x00\x00\x20ftypisom", blueRay("#!/"), blueRay("MZ"), "",
	} {
		f.Add([]byte(seed))
	}
	f.Fuzz(func(t *testing.T, head []byte) {
		what := What(head)
		for i, is := range media {
			if is(head) && what != "" {
				t.Fatalf("begins as media (kind %d) and was told %q", i, what)
			}
		}
		if what != "" && !strings.HasPrefix(what, "a") {
			t.Fatalf("an odd answer: %q", what)
		}
		read := head[:min(len(head), headSize)]
		err := CheckOpen(bytes.NewReader(head))
		if want := What(read); (err != nil) != (want != "") {
			t.Fatalf("CheckOpen %v, What of what it reads %q", err, want)
		}
	})
}
