package music

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

// What an audit found in the loudness pass (2026-12-13).

// Twenty files in a row that cannot be measured stopped the pass ("ffmpeg measures
// nothing") and gave their tries back. When it is the files, the next pass met the same
// twenty at the head of its list, and nothing behind them was ever measured. The meter is
// asked now: it measures a tone of its own making, so the files are charged and the pass
// goes on.
func TestBadFilesDoNotStopThePassForGood(t *testing.T) {
	tone := filepath.Join(t.TempDir(), "tone")
	if err := os.WriteFile(tone+".loud", loud("-20.0", "-3.0"), 0o644); err != nil {
		t.Fatal(err)
	}
	was := meterTone
	meterTone = tone // (the stand-in ffmpeg "measures" what has a .loud beside it)
	t.Cleanup(func() { meterTone = was })

	l := newTestLib(t)
	for i := 0; i < 10; i++ {
		p := l.put(fmt.Sprintf("Good/%02d.mp3", i), song{tags: tags("title", fmt.Sprintf("Good %d", i), "artist", "G")})
		os.WriteFile(p+".loud", loud("-12.0", "-1.0"), 0o644)
	}
	l.scan(false)
	// Then a folder of files nothing can decode: they came in last, so they are first in line.
	for i := 0; i < failingLimit+10; i++ {
		l.put(fmt.Sprintf("Bad/%02d.mp3", i), song{tags: tags("title", fmt.Sprintf("Bad %d", i), "artist", "B")})
	}
	l.scan(false)
	count := func(where string) (n int) {
		t.Helper()
		if err := l.st.DB().QueryRowContext(l.ctx, `SELECT COUNT(*) FROM music_tracks WHERE `+where).Scan(&n); err != nil {
			t.Fatal(err)
		}
		return n
	}
	if _, err := l.svc.MeasureLoudness(l.ctx); err != nil {
		t.Errorf("the pass: %v", err)
	}
	if got := count(`loudness IS NOT NULL`); got != 10 {
		t.Errorf("after one pass: %d of the 10 good songs measured (the bad ones stood in front of them)", got)
	}
	if got := count(`title LIKE 'Bad %' AND loudness_tries = 1`); got != failingLimit+10 {
		t.Errorf("after one pass: %d of %d bad files charged a try", got, failingLimit+10)
	}
	// And they are given up on in the end, as any file that cannot be measured.
	for i := 0; i < 2; i++ {
		l.svc.MeasureLoudness(l.ctx)
	}
	if left, _ := l.st.MusicTracksToMeasure(l.ctx); len(left) != 0 {
		t.Errorf("after three passes %d songs are still to be measured", len(left))
	}
}

// A pass that stops itself (the meter measures nothing) has said why: it is not also
// reported as having failed with "context canceled".
func TestAPassThatStopsItselfDoesNotFail(t *testing.T) {
	l := newTestLib(t)
	for i := 0; i < failingLimit+5; i++ {
		l.put(fmt.Sprintf("A/%02d.mp3", i), song{tags: tags("title", fmt.Sprintf("S%d", i), "artist", "A")})
	}
	l.scan(false)
	if _, err := l.svc.MeasureLoudness(l.ctx); err != nil {
		t.Errorf("a pass that stopped itself: %v", err)
	}
}
