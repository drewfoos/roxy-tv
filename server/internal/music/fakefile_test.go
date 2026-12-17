package music

import (
	"strings"
	"testing"
)

// A program or an archive given a song's name (a fake download) is never a song, even when
// the prober would have read tags out of it: the scan counts it as a file it could not read,
// names it among its problems, and adds the songs beside it.
func TestAFakeNamedAsASongIsNeverASong(t *testing.T) {
	l := newTestLib(t)
	l.put("A/good.mp3", song{tags: tags("title", "Good", "artist", "A")})
	l.put("A/fake.mp3", song{tags: tags("title", "Fake", "artist", "A"), contents: "MZ\x90\x00 This program cannot be run in DOS mode."})
	l.put("A/packed.flac", song{tags: tags("title", "Packed", "artist", "A"), codec: "flac", contents: "PK\x03\x04 an archive"})
	res := l.scan(false)
	if res.Added != 1 || res.Failed != 2 || len(res.Problems) != 2 {
		t.Fatalf("%+v", res)
	}
	all := strings.Join(res.Problems, "\n")
	for _, want := range []string{"fake.mp3", "a Windows program", "packed.flac", "a zip archive"} {
		if !strings.Contains(all, want) {
			t.Errorf("the problems do not say %q:\n%s", want, all)
		}
	}
	if got := titles(l.tracks()); len(got) != 1 || got[0] != "Good" {
		t.Errorf("songs %v, want only Good", got)
	}
}
