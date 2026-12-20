package music

import (
	"bytes"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf8"
)

// What a song's file carries (its tags, its lyrics) and what a listening history brings in
// are read whatever they hold: no panic, and the promises their readers make.

func FuzzParseLyrics(f *testing.F) {
	f.Add("[00:12.34]Hello\n[00:15.00]World\n")
	f.Add("[ar:Artist]\n[offset:-500]\n[01:02]x\n")
	f.Add("plain words\nand more")
	f.Fuzz(func(t *testing.T, text string) {
		for _, src := range []string{"lrc", "txt", "embedded", "online"} {
			l := ParseLyrics(text, src)
			for _, line := range l.Lines {
				if line.Ms < 0 {
					t.Fatalf("%s: a line at %d ms", src, line.Ms)
				}
			}
		}
	})
}

// A name folded is what songs and artists are known by: folded again it is the same.
func FuzzFold(f *testing.F) {
	for _, s := range []string{"Beyoncé", "AC/DC", "  The Beatles ", "米津玄師", "Ｆｕｌｌ", "ǅ", "ß"} {
		f.Add(s)
	}
	f.Fuzz(func(t *testing.T, s string) {
		once := Fold(s)
		if twice := Fold(once); twice != once {
			t.Fatalf("Fold(%q) = %q, folded again %q", s, once, twice)
		}
		SortName(s)
		ArtistID(s)
	})
}

func FuzzCredits(f *testing.F) {
	f.Add("A feat. B & C", "A")
	f.Add("Simon & Garfunkel", "")
	f.Add("The Beatles;Billy Preston", "We;Na")
	f.Fuzz(func(t *testing.T, tag, hint string) {
		for _, n := range Credits(tag, hint, func(string) bool { return false }) {
			if strings.TrimSpace(n) == "" {
				t.Fatalf("an empty name credited from %q", tag)
			}
		}
		// How a tag is shown: never empty where the tag was not, never a longer list of
		// what it was not (each name between the ";" at most once more than it was).
		if shown := shownArtist(tag, wellKnown); strings.TrimSpace(tag) != "" && strings.TrimSpace(shown) == "" {
			t.Fatalf("%q shown as nothing", tag)
		} else if len(shown) > 3*len(tag)+8 {
			t.Fatalf("%q shown as %q", tag, shown)
		}
		if parts := slashedArtists(tag, func(k string) bool { return k == Fold(hint) || len(k)%2 == 0 }); parts != nil {
			for _, p := range parts {
				if p == "" || strings.Contains(p, "/") {
					t.Fatalf("%q split into %q", tag, parts)
				}
			}
		}
	})
}

func FuzzReadTakeoutPage(f *testing.F) {
	f.Add(`<div class="content-cell">Listened to <a href="https://music.youtube.com/watch?v=x">Song</a><br><a href="https://www.youtube.com/channel/y">Artist - Topic</a><br>Dec 1, 2026, 10:00:00 PM PST<br></div>`)
	f.Fuzz(func(t *testing.T, entry string) {
		e, _ := readTakeoutPage(entry)
		if len(e.Title) > len(entry) || len(e.Time) > len(entry) {
			t.Fatalf("an entry of %d bytes read as more", len(entry))
		}
	})
}

func FuzzParseProbe(f *testing.F) {
	f.Add([]byte(`{"format":{"format_name":"mp3","duration":"200.5","tags":{"title":"T","artist":"A","track":"3/12","date":"2020-01-01"}},"streams":[{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100"}]}`))
	f.Fuzz(func(t *testing.T, out []byte) {
		fi, err := parseProbe(out, "/music/A/x.mp3")
		if err != nil || fi == nil {
			return
		}
		if fi.DurationMs < 0 {
			t.Fatalf("a length of %d ms", fi.DurationMs)
		}
	})
}

func FuzzSquareOfPadded(f *testing.F) {
	f.Add(pngOf(f, image160x90()))
	f.Fuzz(func(t *testing.T, data []byte) {
		sq, ok := squareOfPadded(data)
		if !ok {
			return
		}
		cfg, err := decodeConfig(sq)
		if err != nil || cfg.Width != cfg.Height {
			t.Fatalf("not a square: %+v %v", cfg, err)
		}
	})
}

func FuzzTagHelpers(f *testing.F) {
	f.Add("3/12", "2020-05-01", "Rock; Pop", "-6.5 dB", "/music/A/01 - Song.flac")
	f.Add("1", "1999", "Pop", "0", "Artist/Album (1999)/CD2/07. Song.mp3")
	f.Fuzz(func(t *testing.T, a, b, c, d, path string) {
		leadingNumber(a)
		yearOf(b)
		genresOf(c)
		decibels(d, true)
		decibels(d, false)
		TitleFromName(path)
		if n := numberOfName(path); n < 0 || n > 200 {
			t.Fatalf("%q: track %d", path, n)
		}
		// An untagged file's album, from the folders it is in.
		dirs := strings.Split(filepath.Dir(path), "/")
		if album, year, disc, ok := albumOfFolder(diskFile{path: path, nested: dirs, songsBeside: 2}); ok {
			if album == "" || strings.TrimSpace(album) != album || year < 0 || disc < 0 || disc > 99 {
				t.Fatalf("%q: album %q, year %d, disc %d", path, album, year, disc)
			}
		}
	})
}

// A song's own tag (ID3v2, APEv2, an MP4's item list) is read whatever the file holds: no
// panic, and only names and values that are text, within their bounds.
func FuzzOwnTags(f *testing.F) {
	f.Add(id3Tag(4, id3Frame(4, "TPE1", id3Text("A", "B")), id3Frame(4, "TXXX", id3UTF16("ARTISTS", "A", "B"))))
	f.Add(id3Tag(3, id3Frame(3, "TPE1", id3UTF16("A", "B")), id3Frame(3, "UFID", []byte("http://musicbrainz.org\x00x"))))
	f.Add(append([]byte("audio"), apeTag([2]string{"Artist", "A\x00B"})...))
	f.Add(append(mp4BoxOf("ftyp", []byte("M4A ")), mp4BoxOf("moov", mp4BoxOf("udta", mp4Meta(mp4Ilst(map[string][]string{"aART": {"A"}}, map[string][]string{"ARTISTS": {"A", "B"}}))))...))
	f.Add(id3Tag(4, id3Frame(4, "SYLT", []byte("\x03eng\x02\x01\x00First line\x00\x00\x00\x01\xf4\nSec\x00\x00\x00\x05\xdcond\x00\x00\x00\x09\xc4"))))
	f.Add(id3Tag(3, id3Frame(3, "SYLT", append([]byte{1, 'e', 'n', 'g', 1, 1, 0, 0}, append(id3UTF16("One")[1:], 0, 0, 0, 0, 0, 125)...))))
	f.Add(append(id3Tag(4, id3Frame(4, "RVA2", rva2("track", -3.5, 0.3))), apeTag([2]string{"REPLAYGAIN_ALBUM_GAIN", "-4.25 dB"})...))
	f.Add(id3Tag(3, id3Frame(3, "TXXX", id3UTF16("ARTISTS", "A/B")), id3Frame(3, "TXXX", id3UTF16("MusicBrainz Artist Id", "0d1f2c3e-4a5b-4c6d-8e7f-90a1b2c3d4e5/1e2f3a4b-5c6d-4e7f-8a9b-0c1d2e3f4a5b"))))
	f.Fuzz(func(t *testing.T, file []byte) {
		got := ownTagsOf(bytes.NewReader(file), int64(len(file)))
		for k, v := range got.fill {
			if !utf8.ValidString(k) || !utf8.ValidString(v) || len(v) > maxTagLen {
				t.Fatalf("a value to fill in that is no text: %q %q", k, v)
			}
		}
		for k, vals := range got.values {
			if !utf8.ValidString(k) || len(vals) > maxOwnValues {
				t.Fatalf("name %q with %d values", k, len(vals))
			}
			for _, v := range vals {
				if !utf8.ValidString(v) {
					t.Fatalf("%s: a value that is no text: %q", k, v)
				}
			}
		}
		if l := got.synced; l != nil {
			words := 0
			for _, text := range l.text {
				words += len(text)
				if !utf8.ValidString(text) || strings.ContainsAny(text, "\r\n") {
					t.Fatalf("a synced line that is not one line of text: %q", text)
				}
			}
			if len(l.at) != len(l.text) || len(l.text) > maxLyricLines || words > maxLyricsText {
				t.Fatalf("%d times, %d lines, %d bytes of words", len(l.at), len(l.text), words)
			}
			for _, rate := range []int{0, 22050, 48000} {
				if lrc := l.lrc("mp3", rate); len(lrc) > maxLyricsFile {
					t.Fatalf("%d bytes of LRC", len(lrc))
				}
			}
		}
	})
}

// The lyrics files beside a song are found among any names: no panic, and only names
// that are there, each once.
func FuzzLyricsSidecars(f *testing.F) {
	f.Add("Song.mp3", "Song.lrc\x00Song.en.lrc\x00Song.elrc\x00song.TXT\x00Song.en.mp3\x00Song.pt-BR.lrc")
	f.Add("01. Billie Jean.flac", "01. Billie Jean.lrc\x0001. Billie Jean.zh_Hans.txt")
	f.Fuzz(func(t *testing.T, audio, joined string) {
		names := strings.Split(joined, "\x00")
		got := lyricsSidecars(audio, names)
		seen := map[string]int{}
		for _, n := range names {
			seen[n]++
		}
		for _, n := range got {
			if seen[n] == 0 {
				t.Fatalf("%q is not among the names", n)
			}
			seen[n]--
		}
	})
}
