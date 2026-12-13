//go:build linux

package music

import (
	"os"
	"syscall"
	"testing"
	"time"
)

// A song's file that is a named pipe by the time it is measured (it was a file when the
// scan listed it) is not opened: opening a pipe waits for somebody to write into it, and
// the pass stood there, with "measuring" set, until the server was restarted.
func TestAPipeDoesNotHoldTheLoudnessPass(t *testing.T) {
	l := newTestLib(t)
	p := l.put("A/one.mp3", song{tags: tags("title", "One", "artist", "A")})
	l.scan(false)
	os.Remove(p)
	if err := syscall.Mkfifo(p, 0o644); err != nil {
		t.Skip(err)
	}
	done := make(chan struct{})
	go func() {
		l.svc.MeasureLoudness(l.ctx)
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		// Let it go, so that the test ends.
		if w, _ := os.OpenFile(p, os.O_WRONLY|syscall.O_NONBLOCK, 0); w != nil {
			w.Close()
		}
		<-done
		t.Fatal("the pass waited on the pipe")
	}
	var tries int
	if err := l.st.DB().QueryRowContext(l.ctx, `SELECT loudness_tries FROM music_tracks WHERE title = 'One'`).Scan(&tries); err != nil || tries != 1 {
		t.Errorf("what is no file is a song that cannot be measured: tries %d (%v), want 1", tries, err)
	}
}
