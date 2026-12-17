package music

import (
	"strings"
	"testing"
)

// aProgram is the start of a Windows program: "MZ", its own header's place at 0x3C, and
// that header ("PE") at 0x40.
var aProgram = "MZ\x90\x00" + strings.Repeat("\x00", 0x3c-4) + "\x40\x00\x00\x00" +
	"PE\x00\x00\x4c\x01 This program cannot be run in DOS mode."

// A program or an archive given a song's name (a fake download) is never a song, even when
// the prober would have read tags out of it: the scan counts it as a file it could not read,
// names it among its problems, and adds the songs beside it.
func TestAFakeNamedAsASongIsNeverASong(t *testing.T) {
	l := newTestLib(t)
	l.put("A/good.mp3", song{tags: tags("title", "Good", "artist", "A")})
	l.put("A/fake.mp3", song{tags: tags("title", "Fake", "artist", "A"), contents: aProgram})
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

// A song whose file is replaced by a program under the same name is a song whose file is
// gone: hidden (it is not offered, and its file is not sent), and back as the same song,
// plays and heart and all, when a real file is. Before, a file the library knew that could
// not be read again kept its song, and the song played the program.
func TestASongReplacedByAFakeIsHiddenAndComesBack(t *testing.T) {
	l := newTestLib(t)
	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), contents: "the one"})
	l.put("A/two.mp3", song{tags: tags("title", "Two", "artist", "A")})
	l.scan(false)
	one := l.track("One")
	l.markHeard(one.ID, 2)

	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), contents: aProgram})
	res := l.scan(false)
	if res.Missing != 1 || res.Failed != 1 || len(res.Problems) != 1 || !strings.Contains(res.Problems[0], "one.mp3: not media: it is a Windows program") {
		t.Fatalf("a song's file replaced by a program: %+v", res)
	}
	if got := titles(l.tracks()); len(got) != 1 || got[0] != "Two" {
		t.Errorf("listed: %v", got)
	}
	if tr, _ := l.st.GetMusicTrack(l.ctx, l.scope, one.ID); tr != nil {
		t.Error("the song can still be opened with a program in its place")
	}

	l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A"), contents: "the one again"})
	if res := l.scan(false); res.Moved != 1 || res.Added != 0 {
		t.Fatalf("a real file is back: %+v", res)
	}
	if got := l.track("One"); got.ID != one.ID || got.PlayCount != 2 || !got.Favorite {
		t.Errorf("back, but not the same song: %+v", got)
	}
}
