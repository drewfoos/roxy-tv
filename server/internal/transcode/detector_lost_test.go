package transcode

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// lostWorld is a detector over a fake ffmpeg whose VAAPI encoder works until the file
// "gone" exists (a GPU that left while the server ran). Every test encode is counted.
type lostWorld struct {
	d     *Detector
	gone  string
	tests string
}

func newLostWorld(t *testing.T) *lostWorld {
	t.Helper()
	base := t.TempDir()
	w := &lostWorld{gone: filepath.Join(base, "gone"), tests: filepath.Join(base, "tests")}
	fake := filepath.Join(base, "ffmpeg")
	script := "#!/bin/sh\ncase \"$*\" in *-filters*) exit 0;; esac\n" +
		"case \"$*\" in *h264_vaapi*) echo x >> '" + w.tests + "'; if [ -f '" + w.gone + "' ]; then echo 'No VA display found for device' >&2; exit 1; fi;; esac\nexit 0\n"
	if err := os.WriteFile(fake, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	// A device of the world's own: the machine's (/dev/dri/renderD128) is not there in a
	// container or on CI, where a hardware encoder is (rightly) never tried again, and the
	// tests that it is failed there while passing on the box.
	device := filepath.Join(base, "renderD128")
	if err := os.WriteFile(device, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	w.d = NewDetector(fake, "vaapi", device)
	w.d.measures = false
	return w
}

func (w *lostWorld) tested() int {
	b, _ := os.ReadFile(w.tests)
	return strings.Count(string(b), "x")
}

func (w *lostWorld) leave(t *testing.T) {
	t.Helper()
	if err := os.WriteFile(w.gone, nil, 0o644); err != nil {
		t.Fatal(err)
	}
}

func shorten(t *testing.T, v *time.Duration, to time.Duration) {
	t.Helper()
	old := *v
	*v = to
	t.Cleanup(func() { *v = old })
}

// A GPU can stop working while the server runs (seen with an RX 550 on Linux: the kernel
// failed to power the card down in the middle of an encode, and the device was gone until
// a reset). The
// test result from the start was kept for good, so every conversion failed at once.
func TestAHardwareEncoderThatStopsWorkingIsLeft(t *testing.T) {
	w := newLostWorld(t)
	if e := w.d.Encoder(); e != VAAPI {
		t.Fatalf("at start: %s, want vaapi", e)
	}
	w.leave(t)
	if e := w.d.Encoder(); e != VAAPI {
		t.Fatalf("nothing has failed yet: %s", e)
	}
	if e := w.d.Failed(VAAPI); e != Software {
		t.Fatalf("after a failed conversion on a GPU that is gone: %s, want software", e)
	}
	if e := w.d.Encoder(); e != Software {
		t.Errorf("Encoder() = %s, want software", e)
	}
	if e := w.d.EncoderFor(Request{SrcWidth: 1920, SrcHeight: 1080, MaxHeight: 720}); e != Software {
		t.Errorf("EncoderFor() = %s, want software", e)
	}
	if w.d.Available()[VAAPI] {
		t.Error("the settings page would still offer the encoder that is gone")
	}
	if args := strings.Join(w.d.Args(Request{Path: "/m/a.mkv", MaxHeight: 720, BitrateK: 2000}), " "); strings.Contains(args, "vaapi") {
		t.Errorf("a new conversion still asks for the GPU: %s", args)
	}
}

// One file the encoder cannot take is not the encoder: its test passes, it stays, and
// the test is not run again for every such failure.
func TestAFailedConversionDoesNotCondemnAWorkingEncoder(t *testing.T) {
	w := newLostWorld(t)
	w.d.Encoder()
	before := w.tested()
	for i := 0; i < 5; i++ {
		if e := w.d.Failed(VAAPI); e != VAAPI {
			t.Fatalf("failure %d: %s, want vaapi kept", i, e)
		}
	}
	if ran := w.tested() - before; ran != 1 {
		t.Errorf("the encoder was tested %d times for five failures in a row, want 1", ran)
	}
	if e := w.d.Failed(Software); e != VAAPI {
		t.Errorf("a failed software conversion changed the choice to %s", e)
	}
}

// The encoder that left is tried again from time to time, and used again when it is back.
func TestALostEncoderIsTriedAgainAndReturns(t *testing.T) {
	shorten(t, &lostRetry, 200*time.Millisecond)
	w := newLostWorld(t)
	w.d.Encoder()
	w.leave(t)
	if e := w.d.Failed(VAAPI); e != Software {
		t.Fatalf("%s, want software", e)
	}
	// Still gone: asked again and again, it is tested once per interval, not once per
	// ask (nor once per ask that finds no test running: a test found it still gone, and
	// the wait starts over). Twenty asks over about half an interval: one test, or two on
	// a machine so slow that the asks ran into the next interval.
	before := w.tested()
	time.Sleep(250 * time.Millisecond)
	for i := 0; i < 20; i++ {
		if e := w.d.Encoder(); e != Software {
			t.Fatalf("still gone, yet %s", e)
		}
		time.Sleep(5 * time.Millisecond)
	}
	if ran := w.tested() - before; ran < 1 || ran > 2 {
		t.Errorf("%d tests for twenty asks within one interval, want 1", ran)
	}
	// Back.
	if err := os.Remove(w.gone); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for w.d.Encoder() != VAAPI {
		if time.Now().After(deadline) {
			t.Fatal("the encoder came back and was never used again")
		}
		time.Sleep(20 * time.Millisecond)
	}
	// And is not doubted any more: no further tests.
	settled := w.tested()
	time.Sleep(300 * time.Millisecond)
	w.d.Encoder()
	time.Sleep(50 * time.Millisecond)
	if w.tested() != settled {
		t.Error("an encoder that is back is still being tested")
	}
}

// A GPU missing at start (a driver loaded after the server started, a container started
// before its device, no /dev/dri at all): the server starts on the CPU, and the hardware
// encoder is tried again every lostRetry, as one lost later is, and used once it works.
// It was never tried again: the server ran on the CPU until it was restarted by hand.
func TestAHardwareEncoderMissingAtStartIsTriedAgain(t *testing.T) {
	shorten(t, &lostRetry, 200*time.Millisecond)
	base := t.TempDir()
	device := filepath.Join(base, "dri", "renderD128") // not there at start
	tests := filepath.Join(base, "tests")
	fake := filepath.Join(base, "ffmpeg")
	script := "#!/bin/sh\ncase \"$*\" in *-filters*) exit 0;; esac\n" +
		"case \"$*\" in *h264_vaapi*) echo x >> '" + tests + "'; [ -e '" + device + "' ] && exit 0; echo 'No VA display found for device' >&2; exit 1;; esac\n" +
		"case \"$*\" in *testsrc2*) exit 1;; esac\nexit 0\n"
	if err := os.WriteFile(fake, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	old := renderNodes
	renderNodes = filepath.Join(base, "none", "renderD*")
	t.Cleanup(func() { renderNodes = old })
	d := NewDetector(fake, "auto", device)
	d.measures = false
	if e := d.Encoder(); e != Software {
		t.Fatalf("at start with no device: %s, want software", e)
	}
	tested := func() int {
		b, _ := os.ReadFile(tests)
		return strings.Count(string(b), "x")
	}
	// While the device is not there, it is not tested for nothing.
	atStart := tested()
	time.Sleep(300 * time.Millisecond)
	for i := 0; i < 5; i++ {
		if e := d.Encoder(); e != Software {
			t.Fatalf("still no device, yet %s", e)
		}
		time.Sleep(50 * time.Millisecond)
	}
	if n := tested() - atStart; n != 0 {
		t.Errorf("the encoder was tested %d times while its device was not there", n)
	}
	// The device comes.
	if err := os.MkdirAll(filepath.Dir(device), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(device, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for d.Encoder() != VAAPI {
		if time.Now().After(deadline) {
			t.Fatal("the GPU came and was never used")
		}
		time.Sleep(20 * time.Millisecond)
	}
	// Found: no more tests.
	settled := tested()
	time.Sleep(300 * time.Millisecond)
	d.Encoder()
	time.Sleep(50 * time.Millisecond)
	if tested() != settled {
		t.Error("an encoder that works is still being tested")
	}
}

// One named in the setting (ROXY_HWACCEL=vaapi) that fails at start is tried again too.
func TestANamedEncoderThatFailedAtStartIsTriedAgain(t *testing.T) {
	shorten(t, &lostRetry, 200*time.Millisecond)
	w := newLostWorld(t)
	w.leave(t) // gone before the start
	if e := w.d.Encoder(); e != Software {
		t.Fatalf("at start: %s, want software", e)
	}
	if err := os.Remove(w.gone); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for w.d.Encoder() != VAAPI {
		if time.Now().After(deadline) {
			t.Fatal("the GPU came back and was never used")
		}
		time.Sleep(20 * time.Millisecond)
	}
}
