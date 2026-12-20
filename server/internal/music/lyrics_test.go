package music

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"slices"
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

// The lyrics files other servers read beside a song: Jellyfin's ".elrc", and a language
// before the extension ("Song.en.lrc", read by Jellyfin and Plex). The song's own name
// comes first, the synced kinds before the plain, a name with a language after the one
// without; a part that is no language, or a name that is another song's, is not the
// song's (interop audit MUS-5).
func TestLyricsSidecarsOfOtherServers(t *testing.T) {
	for _, c := range []struct {
		audio string
		names []string
		want  []string
	}{
		{"01 Elrc.flac", []string{"01 Elrc.flac", "01 Elrc.elrc"}, []string{"01 Elrc.elrc"}},
		{"02 LangLrc.mp3", []string{"02 LangLrc.mp3", "02 LangLrc.en.lrc"}, []string{"02 LangLrc.en.lrc"}},
		{"Song.mp3", []string{"Song.en.txt", "song.ja.lrc", "Song.txt", "Song.en.lrc", "Song.elrc", "SONG.LRC", "Song.mp3"},
			[]string{"SONG.LRC", "Song.elrc", "Song.en.lrc", "song.ja.lrc", "Song.txt", "Song.en.txt"}},
		{"Song.mp3", []string{"Song.eng.lrc", "Song.pt-BR.lrc", "Song.zh_Hans.lrc"}, []string{"Song.eng.lrc", "Song.pt-BR.lrc", "Song.zh_Hans.lrc"}},
		// Not languages: a word, a three-letter code ISO 639 has no two-letter one for
		// ("mix"), two parts.
		{"Song.mp3", []string{"Song.Live.lrc", "Song.mix.lrc", "Song.Remix.en.lrc", "Song.xx.lrc"}, nil},
		// Another song's lyrics: "Song.en.mp3" is a song of its own.
		{"Song.mp3", []string{"Song.mp3", "Song.en.mp3", "Song.en.lrc"}, nil},
		{"Song.en.mp3", []string{"Song.mp3", "Song.en.mp3", "Song.en.lrc"}, []string{"Song.en.lrc"}},
		{"Other.mp3", []string{"Song.lrc", "Other song.lrc", "Others.lrc"}, nil},
	} {
		if got := lyricsSidecars(c.audio, c.names); !slices.Equal(got, c.want) {
			t.Errorf("%s among %q: %q, want %q", c.audio, c.names, got, c.want)
		}
	}
	present := map[string]bool{"song.elrc": true, "other.de.txt": true}
	if k := SidecarKind("Song.mp3", present); k != "lrc" {
		t.Errorf("an .elrc is LRC: %q", k)
	}
	if k := SidecarKind("Other.mp3", present); k != "txt" {
		t.Errorf("a .de.txt is plain text: %q", k)
	}
}

// An ID3 SYLT frame (Jellyfin reads it; ffprobe does not) gives synced lyrics: each piece
// at its time, in milliseconds or in MPEG frames, and a writer's line breaks joining the
// syllables between them.
func TestOwnTagsReadSYLT(t *testing.T) {
	sylt := func(enc, format byte, pieces ...any) []byte {
		b := []byte{enc, 'e', 'n', 'g', format, 1}
		term := []byte{0}
		text := func(s string) []byte { return []byte(s) }
		if enc == 1 {
			term = []byte{0, 0}
			text = func(s string) []byte { return id3UTF16(s)[1:] }
		}
		b = append(append(b, text("desc")...), term...)
		for i := 0; i+1 < len(pieces); i += 2 {
			b = append(append(b, text(pieces[i].(string))...), term...)
			b = binary.BigEndian.AppendUint32(b, uint32(pieces[i+1].(int)))
		}
		return b
	}
	read := func(frame []byte, codec string, rate int) Lyrics {
		t.Helper()
		tag := id3Tag(4, id3Frame(4, "TIT2", id3Text("Sylt")), id3Frame(4, "SYLT", frame))
		probe := fmt.Sprintf(`{"format": {"format_name": %q, "duration": "4"}, "streams": [{"index": 0, "codec_name": %q, "codec_type": "audio", "sample_rate": "%d"}]}`, codec, codec, rate)
		info, err := parseProbeOwn([]byte(probe), "/m/s."+codec, ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
		if err != nil {
			t.Fatal(err)
		}
		return ParseLyrics(info.Lyrics, "embedded")
	}
	want := []LyricLine{{500, "First line"}, {1500, "Second line"}, {2500, "Third line"}}
	if got := read(sylt(3, 2, "First line", 500, "Second line", 1500, "Third line", 2500), "mp3", 44100); !got.Synced || !slices.Equal(got.Lines, want) {
		t.Errorf("milliseconds, UTF-8: %+v", got)
	}
	if got := read(sylt(1, 2, "First line", 500, "Second line", 1500, "Third line", 2500), "mp3", 44100); !got.Synced || !slices.Equal(got.Lines, want) {
		t.Errorf("milliseconds, UTF-16: %+v", got)
	}
	// MPEG frames: 1152 samples at 48 kHz are 24 ms a frame.
	if got := read(sylt(3, 1, "One", 125, "Two", 250), "mp3", 48000); !slices.Equal(got.Lines, []LyricLine{{3000, "One"}, {6000, "Two"}}) {
		t.Errorf("frames: %+v", got)
	}
	// Syllables, with the writer's breaks where lines begin.
	if got := read(sylt(3, 2, "Hel", 100, "lo ", 300, "world", 400, "\nSec", 2000, "ond", 2200), "mp3", 44100); !slices.Equal(got.Lines, []LyricLine{{100, "Hello world"}, {2000, "Second"}}) {
		t.Errorf("syllables: %+v", got)
	}
	// Frames in a file that is no MP3 cannot be timed; an event list (type 5) is no lyrics.
	if got := read(sylt(3, 1, "One", 125), "flac", 48000); len(got.Lines) != 0 {
		t.Errorf("frames of a FLAC: %+v", got)
	}
	events := sylt(3, 2, "One", 125)
	events[5] = 5
	if got := read(events, "mp3", 44100); len(got.Lines) != 0 {
		t.Errorf("events: %+v", got)
	}
	// Synced words in the file's own lyrics tag stay before the frame's.
	tag := id3Tag(4, id3Frame(4, "SYLT", sylt(3, 2, "From SYLT", 500)))
	probe := `{"format": {"format_name": "mp3", "duration": "4", "tags": {"lyrics-eng": "[00:01.00]From USLT"}}, "streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "44100"}]}`
	info, _ := parseProbeOwn([]byte(probe), "/m/s.mp3", ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
	if got := ParseLyrics(info.Lyrics, "embedded"); len(got.Lines) != 1 || got.Lines[0].Text != "From USLT" {
		t.Errorf("synced USLT and a SYLT: %+v", got)
	}
	// Unsynced words give way to the frame's.
	probe = strings.Replace(probe, "[00:01.00]From USLT", "From USLT", 1)
	info, _ = parseProbeOwn([]byte(probe), "/m/s.mp3", ownTagsOf(bytes.NewReader(tag), int64(len(tag))))
	if got := ParseLyrics(info.Lyrics, "embedded"); !got.Synced || got.Lines[0].Text != "From SYLT" {
		t.Errorf("plain USLT and a SYLT: %+v", got)
	}
}
