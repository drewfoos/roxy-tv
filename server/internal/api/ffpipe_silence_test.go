package api

import (
	"context"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/transcode"
)

// hungGPUScript makes the fake ffmpeg's VAAPI encoder a GPU that hangs once the file
// "hung" exists: a conversion on it starts and never sends a byte (as an encode stuck in
// the driver does), and its test encode fails.
const hungGPUScript = `case "$*" in *h264_vaapi*)
  if [ -f 'BASE/hung' ]; then
    case "$*" in *testsrc2*) exit 1;; esac
    echo "$*" >> 'ARGS'; echo $$ >> 'BASE/pids'; exec sleep 600
  fi;;
esac
case "$*" in *testsrc2*) exit 0;; esac
`

// getWithin asks for path and fails the test when the answer has not begun within d (an
// ffmpeg that sends nothing used to hold it for good), or when stream is said and the
// answer has no stream.
func (w *pipeWorld) getWithin(t *testing.T, path string, d time.Duration, stream bool) *http.Response {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	req, err := http.NewRequestWithContext(ctx, "GET", w.srv.URL+path, nil)
	if err != nil {
		t.Fatal(err)
	}
	timer := time.AfterFunc(d, cancel)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("no answer within %v: %v", d, err)
	}
	t.Cleanup(func() { resp.Body.Close() })
	if stream {
		if _, err := io.ReadFull(resp.Body, make([]byte, 64<<10)); err != nil {
			t.Fatalf("no stream within %v: %v", d, err)
		}
	} else if _, err := io.Copy(io.Discard, resp.Body); err != nil {
		t.Fatalf("the answer did not end within %v: %v", d, err)
	}
	timer.Stop()
	return resp
}

func shortenSilence(t *testing.T, first, later time.Duration) {
	t.Helper()
	oldFirst, oldLater := pipeSilenceFirst, pipeSilence
	pipeSilenceFirst, pipeSilence = first, later
	t.Cleanup(func() { pipeSilenceFirst, pipeSilence = oldFirst, oldLater })
}

// An ffmpeg that sends nothing is ended, and that counts as its encoder failing: the
// encoder is tested again, and the CPU answers in the same response. A stalled GPU held
// every conversion until each player gave up (150 s, 0 bytes, logged as an ordinary end),
// and nothing was tested or tried on the CPU.
func TestAConversionThatSendsNothingIsEndedAndTheEncoderTested(t *testing.T) {
	shortenSilence(t, 300*time.Millisecond, 300*time.Millisecond)
	w := newPipeWorldWith(t, "vaapi", hungGPUScript)
	if e := w.s.transcoder.Encoder(); e != transcode.VAAPI {
		t.Fatalf("at start the encoder is %s, want vaapi", e)
	}
	w.mark(t, "hung")
	const path = "/v1/sources/src/transcode?height=120&bitrate=300"
	resp := w.getWithin(t, path, 10*time.Second, true) // 200 and bytes: the CPU's
	resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatalf("%d", resp.StatusCode)
	}
	lines := w.allArgs(t)
	if len(lines) != 2 || !strings.Contains(lines[0], "h264_vaapi") || !strings.Contains(lines[1], "libx264") || strings.Contains(lines[1], "vaapi") {
		t.Fatalf("want the GPU tried, then the CPU, in one answer; ffmpeg was run with:\n%s", strings.Join(lines, "\n"))
	}
	waitUntil(t, "the silent ffmpeg and the CPU's to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	if e := w.s.transcoder.Encoder(); e != transcode.Software {
		t.Errorf("the encoder that hung is still the server's: %s", e)
	}
}

// A remux whose ffmpeg sends nothing is ended too (there is no other way to try).
func TestARemuxThatSendsNothingIsEnded(t *testing.T) {
	shortenSilence(t, 300*time.Millisecond, 300*time.Millisecond)
	w := newPipeWorldWith(t, "software", `case "$*" in *-c:v\ copy*) echo $$ >> 'BASE/pids'; exec sleep 600;; esac
`)
	resp := w.getWithin(t, "/v1/sources/src/remux", 10*time.Second, false) // an empty answer
	resp.Body.Close()
	waitUntil(t, "the silent ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	waitUntil(t, "its place to be free", 5*time.Second, func() bool { return len(remuxSlots) == 0 })
}

// Time spent waiting for the player is not silence: a player that reads nothing for a
// while (paused with its buffer full) is cut only by pipeStall.
func TestASlowPlayerIsNotTakenForASilentFFmpeg(t *testing.T) {
	shortenSilence(t, 200*time.Millisecond, 200*time.Millisecond)
	w := newPipeWorld(t)
	resp := w.open(t, "/v1/sources/src/transcode")
	defer resp.Body.Close()
	time.Sleep(time.Second) // paused: nothing read, ffmpeg blocked behind it
	if _, err := io.ReadFull(resp.Body, make([]byte, 4<<20)); err != nil {
		t.Fatalf("the stream was cut while its player was only slow: %v", err)
	}
	if n := len(w.allArgs(t)); n != 1 {
		t.Errorf("%d ffmpeg runs for one stream", n)
	}
	if n := len(w.running()); n != 1 {
		t.Errorf("%d ffmpeg running, want the one", n)
	}
}
