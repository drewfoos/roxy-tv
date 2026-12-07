package music

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func TestParseLyricsSynced(t *testing.T) {
	got := ParseLyrics("[ar:Joost]\r\n[ti:Song]\r\n[00:12.50]First line\r\n[00:05.1]Before it\r\n[01:02.345][00:20.00]Sung twice\r\n[00:30.00]\r\n", "lrc")
	want := []LyricLine{{5100, "Before it"}, {12500, "First line"}, {20000, "Sung twice"}, {30000, ""}, {62345, "Sung twice"}}
	if !got.Synced || got.Source != "lrc" {
		t.Errorf("synced %v source %q", got.Synced, got.Source)
	}
	if !reflect.DeepEqual(got.Lines, want) {
		t.Errorf("lines:\n got %v\nwant %v", got.Lines, want)
	}
}

// "[offset:+500]" moves every line half a second earlier; a line cannot start before 0.
func TestParseLyricsOffset(t *testing.T) {
	got := ParseLyrics("[offset:+500]\n[00:00.20]a\n[00:02.00]b", "lrc")
	if want := []LyricLine{{0, "a"}, {1500, "b"}}; !reflect.DeepEqual(got.Lines, want) {
		t.Errorf("got %v, want %v", got.Lines, want)
	}
}

// Word-by-word times inside a line are dropped: the line is shown whole.
func TestParseLyricsWordTimes(t *testing.T) {
	got := ParseLyrics("[00:10.00]<00:10.00>Hello <00:10.50>there", "lrc")
	if len(got.Lines) != 1 || got.Lines[0].Text != "Hello there" {
		t.Errorf("got %v", got.Lines)
	}
}

func TestParseLyricsPlain(t *testing.T) {
	got := ParseLyrics("\n\nLine one\nLine two\n\nSecond verse\n\n", "txt")
	if got.Synced {
		t.Error("plain words came back synced")
	}
	want := []LyricLine{{0, "Line one"}, {0, "Line two"}, {0, ""}, {0, "Second verse"}}
	if !reflect.DeepEqual(got.Lines, want) {
		t.Errorf("got %v, want %v", got.Lines, want)
	}
	if empty := ParseLyrics("  \n\n", "txt"); len(empty.Lines) != 0 {
		t.Errorf("blank text gave lines: %v", empty.Lines)
	}
}

func TestSidecarKind(t *testing.T) {
	present := map[string]bool{"song.lrc": true, "song.txt": true, "other.txt": true, "song.mp3": true}
	if k := SidecarKind("Song.mp3", present); k != "lrc" {
		t.Errorf("a synced file beside the song is preferred: %q", k)
	}
	if k := SidecarKind("Other.flac", present); k != "txt" {
		t.Errorf("%q", k)
	}
	if k := SidecarKind("None.mp3", present); k != "" {
		t.Errorf("%q", k)
	}
}

func TestReadLyricsFile(t *testing.T) {
	dir := t.TempDir()
	write := func(name string, b []byte) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, b, 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	if s, ok := ReadLyricsFile(write("utf8.lrc", []byte("\xEF\xBB\xBF[00:01.00]Fryslân"))); !ok || s != "[00:01.00]Fryslân" {
		t.Errorf("UTF-8 with a mark: %q %v", s, ok)
	}
	if s, ok := ReadLyricsFile(write("utf16.lrc", []byte{0xFF, 0xFE, 'h', 0, 'i', 0})); !ok || s != "hi" {
		t.Errorf("UTF-16: %q %v", s, ok)
	}
	if s, ok := ReadLyricsFile(write("latin1.lrc", []byte{'c', 'a', 'f', 0xE9})); !ok || s != "café" {
		t.Errorf("Latin-1: %q %v", s, ok)
	}
	if _, ok := ReadLyricsFile(write("binary.txt", []byte{0, 1, 2, 0xFF, 0})); ok {
		t.Error("a binary file was read as lyrics")
	}
	if _, ok := ReadLyricsFile(write("huge.txt", make([]byte, maxLyricsFile+1))); ok {
		t.Error("a file far too large was read as lyrics")
	}
	if p, ok := SidecarPath(write("Song.mp3", nil), "lrc"); ok {
		t.Errorf("found a lyrics file that is not there: %s", p)
	}
	write("SONG.LRC", []byte("x"))
	if p, ok := SidecarPath(filepath.Join(dir, "Song.mp3"), "lrc"); !ok || filepath.Base(p) != "SONG.LRC" {
		t.Errorf("a lyrics file named in another case was not found: %q %v", p, ok)
	}
}

// What ParseLyrics gives back is bounded, whatever it is given. A line comes back once
// for each time mark in front of it, so a file well inside the size a lyrics file may be
// (one line: a hundred thousand marks, then half a megabyte of words) was fifty gigabytes
// once read, built in memory for one request.
func TestParseLyricsIsBounded(t *testing.T) {
	size := func(l Lyrics) int {
		b, err := json.Marshal(l)
		if err != nil {
			t.Fatal(err)
		}
		return len(b)
	}
	hostile := map[string]string{
		"one line sung a hundred thousand times": strings.Repeat("[0:0]", 100_000) + strings.Repeat("la ", 170_000),
		"a thousand such lines":                  strings.Repeat(strings.Repeat("[1:1]", 200)+"words words words\n", 1000),
		"eighty thousand short lines":            strings.Repeat("[00:01.00]la\n", 80_000),
		"a hundred thousand plain lines":         strings.Repeat("la\n", 100_000),
		"a megabyte in forty lines":              strings.Repeat("[00:02.00]"+strings.Repeat("x", 26_000)+"\n", 40),
		"a megabyte in forty plain lines":        strings.Repeat(strings.Repeat("x", 26_000)+"\n", 40),
	}
	for name, text := range hostile {
		if len(text) > maxLyricsFile {
			t.Fatalf("%s: the test's own text is larger than a lyrics file may be (%d)", name, len(text))
		}
		l := ParseLyrics(text, "lrc")
		words := 0
		for _, line := range l.Lines {
			words += len(line.Text)
		}
		if len(l.Lines) > maxLyricLines || words > maxLyricsText || size(l) > 2*maxLyricsText {
			t.Errorf("%s: %d lines, %d bytes of words, %d bytes as JSON", name, len(l.Lines), words, size(l))
		}
	}
	// A line sung more often than any chorus is: at its first marks only.
	many := ParseLyrics(strings.Repeat("[00:05.00]", 500)+"again", "lrc")
	if len(many.Lines) != maxLineMarks {
		t.Errorf("a line with 500 marks came back %d times, want %d", len(many.Lines), maxLineMarks)
	}
	// What fits is kept, from the start: the first lines of a text too long, in order.
	long := ParseLyrics(strings.Repeat("[00:01.00]la\n", 100_000), "lrc")
	if len(long.Lines) != maxLyricLines || !long.Synced || long.Lines[0].Text != "la" {
		t.Errorf("a text of too many lines: %d kept, synced %v", len(long.Lines), long.Synced)
	}
	// An ordinary song is untouched: a chorus at three places, eighty lines.
	var song strings.Builder
	for i := 0; i < 80; i++ {
		fmt.Fprintf(&song, "[%02d:%02d.00]line %d of the song\n", i/20, (i%20)*3, i)
	}
	song.WriteString("[00:30.00][01:30.00][02:30.00]the chorus\n")
	if got := ParseLyrics(song.String(), "lrc"); len(got.Lines) != 83 {
		t.Errorf("an ordinary song: %d lines, want 83", len(got.Lines))
	}
}
