package music

import (
	"strings"
	"testing"
	"unicode/utf16"
)

// What an audit found in the reading of lyrics (2026-12-13).

func lyricLines(l Lyrics) string {
	out := make([]string, len(l.Lines))
	for i, line := range l.Lines {
		out[i] = line.Text
	}
	return strings.Join(out, " | ")
}

// A line in brackets with a colon is about the file only when it is one of LRC's own
// ("[ar: …]", "[offset: …]"). Any such line was taken for one, and the section lines
// people write into plain lyrics went out with them.
func TestSectionLinesAreLyrics(t *testing.T) {
	got := ParseLyrics("[ar: Somebody]\n[Verse 1: Eminem]\nFirst words\n[Chorus: Rihanna]\nSung words\n[Outro: both]\nLast words\n[length: 03:20]\n[by: a tool]", "txt")
	if want := "[Verse 1: Eminem] | First words | [Chorus: Rihanna] | Sung words | [Outro: both] | Last words"; lyricLines(got) != want {
		t.Errorf("plain lyrics with section lines:\n got  %s\n want %s", lyricLines(got), want)
	}
	// The file's own offset is still read (and is no line).
	synced := ParseLyrics("[offset: +500]\n[00:10.00]Words", "lrc")
	if len(synced.Lines) != 1 || synced.Lines[0].Ms != 9500 {
		t.Errorf("the offset: %+v", synced.Lines)
	}
}

// A time mark may have hours (a mix, a concert): told from "[mm:ss:xx]" by its dot.
func TestTimeMarksWithHours(t *testing.T) {
	got := ParseLyrics("[00:59.50]before\n[1:02:03.45]an hour in\n[01:02:03]a minute in, hundredths after a colon", "lrc")
	if !got.Synced || len(got.Lines) != 3 {
		t.Fatalf("%+v", got)
	}
	at := map[string]int64{}
	for _, l := range got.Lines {
		at[l.Text] = l.Ms
	}
	if at["an hour in"] != 3723450 {
		t.Errorf("[1:02:03.45] is at %d ms, want 3723450 (the line was not taken for timed at all)", at["an hour in"])
	}
	if at["a minute in, hundredths after a colon"] != 62030 {
		t.Errorf("[01:02:03] is at %d ms, want 62030", at["a minute in, hundredths after a colon"])
	}
}

// An address where words should be is left out; a sentence that ends in "me" and runs
// into the next one is no address.
func TestASentenceIsNoAddress(t *testing.T) {
	got := ParseLyrics("Come back to me.To the place we knew\nIt is up to me.to you it is not\nwww.t.me/somebody\nlyrics by example.com\nsee name.me/page", "txt")
	if want := "Come back to me.To the place we knew | It is up to me.to you it is not"; lyricLines(got) != want {
		t.Errorf("\n got  %s\n want %s", lyricLines(got), want)
	}
}

// Text as lyrics tools write it: Windows-1252 with its curly quotes, UTF-16 with a
// character outside the basic plane, UTF-16 without its mark, a mark left at the head.
func TestLyricsTextIsReadAsWritten(t *testing.T) {
	// "don’t – stop" in Windows-1252: 0x92 is the apostrophe, 0x96 the dash.
	text, ok := decodeText([]byte("don\x92t \x96 stop caf\xe9"))
	if !ok || text != "don’t – stop café" {
		t.Errorf("Windows-1252: %q %v", text, ok)
	}
	utf16le := func(s string, mark bool) []byte {
		var b []byte
		if mark {
			b = []byte{0xFF, 0xFE}
		}
		for _, u := range utf16.Encode([]rune(s)) {
			b = append(b, byte(u), byte(u>>8))
		}
		return b
	}
	const sung = "[00:01.00]la la 🎵 la\n[00:02.00]second line"
	for name, raw := range map[string][]byte{"UTF-16 with its mark": utf16le(sung, true), "UTF-16 without its mark": utf16le(sung, false)} {
		text, ok := decodeText(raw)
		if !ok || text != sung {
			t.Errorf("%s: %q %v", name, text, ok)
		}
	}
	// Binary is still not text.
	if _, ok := decodeText([]byte{0x00, 0x01, 0x02, 0x00, 0x00, 0xFF, 0x10, 0x00, 0x7F, 0x00}); ok {
		t.Error("bytes that are no text were read as text")
	}
	// A byte-order mark at the head of a tag's text does not hide the first time mark.
	got := ParseLyrics("\uFEFF[00:01.00]first\n[00:02.00]second", "embedded")
	if !got.Synced || len(got.Lines) != 2 || got.Lines[0].Text != "first" {
		t.Errorf("a mark at the head: %+v", got)
	}
}
