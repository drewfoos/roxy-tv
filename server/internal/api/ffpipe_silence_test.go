package api

import (
	"bytes"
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

// headOnlyGPUScript makes the fake ffmpeg's VAAPI encoder one that gives a stream's head
// and never a picture, for the film alone (its test encode passes): the driver never came
// to the end of that stream's header.
const headOnlyGPUScript = `case "$*" in *testsrc2*) exit 0;; esac
case "$*" in *Film.mkv*h264_vaapi*)
  echo "$*" >> 'ARGS'; echo $$ >> 'BASE/pids'; head -c 711 /dev/zero | tr '\0' 'H'; exec sleep 600;;
esac
`

// A stream's head is not a picture: a GPU that gives that and nothing more gives way to
// the CPU in the same answer, as one that gives nothing does, and that film is the CPU's
// from then on. The head went out at once and counted as part of the stream, so the
// silence was a minute long, the answer ended there, and the next one was the same: the
// GPU's own test passes.
func TestAGPUThatGivesOnlyTheHeadOfAStreamGivesWayToTheCPU(t *testing.T) {
	shortenSilence(t, 300*time.Millisecond, time.Minute)
	w := newPipeWorldWith(t, "vaapi", headOnlyGPUScript)
	const path = "/v1/sources/src/transcode?height=120&bitrate=300"
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "GET", w.srv.URL+path, nil)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	got := make([]byte, 64<<10)
	if _, err := io.ReadFull(resp.Body, got); err != nil {
		t.Fatalf("no stream after the GPU's head: %v", err)
	}
	cancel()
	resp.Body.Close()
	if bytes.ContainsRune(got, 'H') {
		t.Error("the head of the GPU's stream stands ahead of the CPU's")
	}
	if lines := w.allArgs(t); len(lines) != 2 || !strings.Contains(lines[0], "h264_vaapi") || !strings.Contains(lines[1], "libx264") {
		t.Fatalf("want the GPU tried, then the CPU, in one answer; ffmpeg was run with:\n%s", strings.Join(lines, "\n"))
	}
	waitUntil(t, "both to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })

	w.getWithin(t, path+"&start=1", 10*time.Second, true).Body.Close()
	if lines := w.allArgs(t); len(lines) != 3 || !strings.Contains(lines[2], "libx264") {
		t.Errorf("the film the GPU gave no picture of was asked of it again:\n%s", strings.Join(lines[2:], "\n"))
	}
	w.getWithin(t, "/v1/sources/wide/transcode?height=480&bitrate=1500", 10*time.Second, true).Body.Close()
	if got := w.lastArgs(t); !strings.Contains(got, "h264_vaapi") {
		t.Errorf("another film is no longer the GPU's: %s", got)
	}
}

// A player that waited long for a first picture and asks again (a browser does after 15 s)
// is not sent to the same encoder: its going away hid the encoder's silence.
func TestAPlayerThatAsksAgainForItsFirstPictureGetsItFromTheCPU(t *testing.T) {
	shortenSilence(t, time.Minute, time.Minute)
	late := pipeLate
	pipeLate = 200 * time.Millisecond
	t.Cleanup(func() { pipeLate = late })
	w := newPipeWorldWith(t, "vaapi", headOnlyGPUScript)
	const path = "/v1/sources/src/transcode?height=120&bitrate=300"
	ask := func(wait time.Duration) {
		ctx, cancel := context.WithTimeout(context.Background(), wait)
		defer cancel()
		req, _ := http.NewRequestWithContext(ctx, "GET", w.srv.URL+path, nil)
		if resp, err := http.DefaultClient.Do(req); err == nil {
			_, _ = io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
		}
		waitUntil(t, "its ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
	ask(50 * time.Millisecond) // gone at once (a seek): says nothing of the encoder
	ask(600 * time.Millisecond)
	w.getWithin(t, path, 10*time.Second, true).Body.Close()
	lines := w.allArgs(t)
	if len(lines) < 2 || !strings.Contains(lines[len(lines)-2], "h264_vaapi") {
		t.Fatalf("a player gone at once was taken for a silent encoder:\n%s", strings.Join(lines, "\n"))
	}
	if !strings.Contains(lines[len(lines)-1], "libx264") {
		t.Errorf("the encoder that gave no picture was asked again:\n%s", strings.Join(lines, "\n"))
	}
}

// What came of a stream that ended well is sent, be it one piece: a head held back is not lost.
func TestAStreamOfOnePieceIsSent(t *testing.T) {
	w := newPipeWorldWith(t, "software", `case "$*" in *Film.mkv*) printf HEAD; exit 0;; esac
`)
	resp, err := http.Get(w.srv.URL + "/v1/sources/src/transcode?height=120")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if got, err := io.ReadAll(resp.Body); err != nil || string(got) != "HEAD" {
		t.Errorf("%q, %v", got, err)
	}
}

// What is held back is the head alone: a piece with the first pictures in it goes out at
// once, and so does a head with a film's fonts in it (megabytes).
func TestOnlyTheHeadOfAStreamIsHeldBack(t *testing.T) {
	for _, c := range []struct {
		what  string
		begin string
		held  bool
	}{
		{"Matroska's head", "\x1a\x45\xdf\xa3 tracks", true},
		{"its head and first cluster", "\x1a\x45\xdf\xa3 tracks \x1f\x43\xb6\x75 pictures", false},
		{"an MP4's head", "\x00\x00\x00\x1cftypiso5 moov", true},
		{"its head and first fragment", "\x00\x00\x00\x1cftypiso5 moov \x00\x00\x01\x00moof", false},
		{"a head with fonts", strings.Repeat("font", 20<<10), false},
	} {
		if got := headOnly([]byte(c.begin)); got != c.held {
			t.Errorf("%s: held %v, want %v", c.what, got, c.held)
		}
	}
}

// A film the GPU stood still in the middle of is the CPU's when the player asks again from
// there: the GPU's own test passes, and it would stand still at the same place.
func TestAFilmTheGPUStoodStillInIsTheCPUsNext(t *testing.T) {
	shortenSilence(t, 10*time.Second, 300*time.Millisecond)
	w := newPipeWorldWith(t, "vaapi", strings.Replace(headOnlyGPUScript, "head -c 711", "head -c 200000", 1))
	const path = "/v1/sources/src/transcode?height=120&bitrate=300"
	w.getWithin(t, path, 10*time.Second, false).Body.Close() // read to its end: the server's, after the silence
	if lines := w.allArgs(t); len(lines) != 1 || !strings.Contains(lines[0], "h264_vaapi") {
		t.Fatalf("want the GPU alone in the answer it had begun:\n%s", strings.Join(lines, "\n"))
	}
	w.getWithin(t, path+"&start=100", 10*time.Second, true).Body.Close()
	if got := w.lastArgs(t); !strings.Contains(got, "libx264") {
		t.Errorf("asked of the GPU again: %s", got)
	}
	if e := w.s.transcoder.Encoder(); e != transcode.VAAPI {
		t.Errorf("one film cost the server its GPU: encoder is now %s", e)
	}
}
