package music

import (
	"path/filepath"
	"strings"
	"testing"
)

// A song whose reading panics is one that could not be read: the scan reads the others,
// reports one failure, and does not read it again at the next pass. The panic ended the
// server, and the scan right after the next start met the same file again.
func TestASongThatPanicsTheReaderIsSkipped(t *testing.T) {
	l := newTestLib(t)
	l.put("A/01.mp3", song{tags: tags("title", "One", "artist", "A", "album", "X", "track", "1")})
	bad := l.put("A/02.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "X", "track", "2")})
	l.put("A/03.mp3", song{tags: tags("title", "Three", "artist", "A", "album", "X", "track", "3")})
	reads := 0
	testHookRead = func(path string) {
		if path == bad {
			reads++
			panic("slice bounds out of range in a tag")
		}
	}
	t.Cleanup(func() { testHookRead = nil })
	res := l.scan(false)
	if got := titles(l.tracks()); strings.Join(got, ",") != "One,Three" {
		t.Errorf("the library holds %v, want the two songs that read well", got)
	}
	if res.Failed != 1 || len(res.Problems) == 0 || !strings.Contains(res.Problems[0], filepath.Base(bad)) {
		t.Errorf("the scan reports %d failures %v, want the one", res.Failed, res.Problems)
	}
	l.scan(false)
	if reads != 1 {
		t.Errorf("the file that panicked was read %d times in two passes, want once", reads)
	}
}
