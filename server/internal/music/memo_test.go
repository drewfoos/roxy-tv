package music

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

// memoPaths is every path the scan's memos hold, folder pictures and lyrics files.
func (s *Service) memoPaths() []string {
	var out []string
	s.picMu.Lock()
	for p := range s.pics {
		out = append(out, p)
	}
	s.picMu.Unlock()
	s.lyrMu.Lock()
	for p := range s.lyricFiles {
		out = append(out, p)
	}
	s.lyrMu.Unlock()
	return out
}

// The scan's memos of folder pictures and lyrics files forget a path the next walk does
// not find: they lived as long as the server and were only ever added to, so every file
// renamed or removed in the music folder stayed in them for good.
func TestScanMemosForgetWhatIsGone(t *testing.T) {
	l := newTestLib(t)
	l.put("Joost/Kleinkunst/01 - Intro.mp3", song{tags: tags("title", "Intro", "artist", "Joost", "album", "Kleinkunst", "track", "1")})
	l.put("Other/Album/01.mp3", song{tags: tags("title", "Stays", "artist", "Other", "album", "Album", "track", "1")})
	album := filepath.Join(l.root, "Joost", "Kleinkunst")
	for name, data := range map[string][]byte{
		"cover.png":                   testPicture(t, 120),
		"01 - Intro.lrc":              []byte("[00:01.00]Hallo"),
		"../../Other/Album/cover.png": testPicture(t, 30),
	} {
		if err := os.WriteFile(filepath.Join(album, name), data, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	l.scan(false)
	holds := func(under string) int {
		n := 0
		for _, p := range l.svc.memoPaths() {
			if strings.HasPrefix(p, under+string(filepath.Separator)) {
				n++
			}
		}
		return n
	}
	if holds(album) != 2 {
		t.Fatalf("after the first scan the memos hold %d of the album's two files: %v", holds(album), l.svc.memoPaths())
	}
	if err := os.RemoveAll(filepath.Join(l.root, "Joost")); err != nil {
		t.Fatal(err)
	}
	l.scan(false)
	if n := holds(album); n != 0 {
		t.Errorf("the memos still hold %d paths of a folder that is gone: %v", n, l.svc.memoPaths())
	}
	if holds(filepath.Join(l.root, "Other")) != 1 {
		t.Errorf("the picture of a folder that is still there was forgotten: %v", l.svc.memoPaths())
	}
}

// However much there is, a memo holds at most maxMemo entries.
func TestScanMemosAreBounded(t *testing.T) {
	l := newTestLib(t)
	l.svc.lyricFiles = map[string]lyricsFileSeen{}
	for i := 0; i < maxMemo; i++ {
		l.svc.lyricFiles["/elsewhere/"+strconv.Itoa(i)+".lrc"] = lyricsFileSeen{}
	}
	lrc := filepath.Join(l.root, "song.lrc")
	if err := os.WriteFile(lrc, []byte("[00:01.00]Hallo"), 0o644); err != nil {
		t.Fatal(err)
	}
	l.svc.holdsLyrics(lrc, 15, 1, "lrc")
	if n := len(l.svc.lyricFiles); n > maxMemo {
		t.Errorf("the lyrics memo holds %d entries, past its %d", n, maxMemo)
	}
	l.svc.padded = map[string]bool{}
	for i := 0; i < maxMemo; i++ {
		l.svc.padded[strconv.Itoa(i)] = false
	}
	l.svc.coverPadded(strings.Repeat("ab", 20))
	if n := len(l.svc.padded); n > maxMemo {
		t.Errorf("the padded-cover memo holds %d entries, past its %d", n, maxMemo)
	}
}
