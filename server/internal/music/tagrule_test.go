package music

import (
	"os"
	"path/filepath"
	"testing"
)

// A file is read again only when it changes, so a better reading of tags (every artist
// of a list, a year from a compact date, the original date, a release group) would
// reach only the songs changed since. A library read by an older reading is read again
// whole, once.
func TestANewReadingOfTagsReadsEverySongOnce(t *testing.T) {
	l := newTestLib(t)
	path := l.put("A/B/01 Song.mp3", song{tags: tags("title", "Read Before", "artist", "A", "album", "B")})
	l.scan(false)
	// What the file says is read another way (the stand-in ffprobe's answer changes); the
	// file itself is not touched.
	reprobe := func(title string) {
		tmp := l.put("zz/tmp.mp3", song{tags: tags("title", title, "artist", "A", "album", "B")})
		if err := os.Rename(tmp+".probe", path+".probe"); err != nil {
			t.Fatal(err)
		}
		os.RemoveAll(filepath.Dir(tmp))
	}
	reprobe("Read Now")
	l.scan(false)
	if ts := l.tracks(); len(ts) != 1 || ts[0].Title != "Read Before" {
		t.Fatalf("a file that did not change was read again: %v", titles(ts))
	}
	if err := l.st.SetSetting(l.ctx, tagRuleSetting, "1"); err != nil {
		t.Fatal(err)
	}
	l.scan(false)
	if ts := l.tracks(); len(ts) != 1 || ts[0].Title != "Read Now" {
		t.Fatalf("a library read by an older reading: %v, want every song read again", titles(ts))
	}
	var rule string
	if _, err := l.st.GetSetting(l.ctx, tagRuleSetting, &rule); err != nil || rule != tagRule {
		t.Fatalf("the reading the library was read by: %q (%v), want %q", rule, err, tagRule)
	}
	// Once: the next pass reads nothing that did not change.
	reprobe("Read Later")
	l.scan(false)
	if ts := l.tracks(); len(ts) != 1 || ts[0].Title != "Read Now" {
		t.Errorf("read again at the pass after: %v", titles(ts))
	}
	// A library read before any reading was named (this server's, before this) is read
	// again too; one never read has nothing to read again.
	if _, err := l.st.DB().ExecContext(l.ctx, `DELETE FROM settings WHERE key = ?`, tagRuleSetting); err != nil {
		t.Fatal(err)
	}
	l.scan(false)
	if ts := l.tracks(); len(ts) != 1 || ts[0].Title != "Read Later" {
		t.Errorf("a library read before the reading was named: %v, want it read again", titles(ts))
	}
}
