package transcode

import (
	"bytes"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// This test program is the fence's helper, as the server's own program is.
func TestMain(m *testing.M) {
	ffmpeg.RunFenced()
	os.Exit(m.Run())
}

// fenceWorld is a detector over a stand-in ffmpeg, with the fence up around it. The
// stand-in's "vaapi encoder" needs a file that lies outside the fence (as a GPU's driver
// might need one the fence does not let in): it works outside and not inside.
func fenceWorld(t *testing.T, needs string) *Detector {
	t.Helper()
	base := t.TempDir()
	data := filepath.Join(base, "data")
	if err := os.MkdirAll(filepath.Join(data, "cache"), 0o755); err != nil {
		t.Fatal(err)
	}
	fake := filepath.Join(base, "bin", "ffmpeg")
	script := "#!/bin/sh\ncase \"$*\" in *-version*) echo 'ffmpeg version stand-in'; exit 0;; *-filters*) exit 0;; esac\n" +
		// This machine has one GPU encoder, VAAPI's; the others are not there.
		"case \"$*\" in *h264_vaapi*) " + needs + ";; *_nvenc*|*_qsv*|*_amf*) echo 'no such encoder here' >&2; exit 1;; esac\nexit 0\n"
	if err := os.MkdirAll(filepath.Dir(fake), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(fake, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	st, err := ffmpeg.SetFence(ffmpeg.FenceAuto, ffmpeg.Fence{Helper: self, Data: data, Cache: filepath.Join(data, "cache")}, fake)
	if err != nil {
		t.Fatal(err)
	}
	if !st.Up {
		if os.Getenv("ROXY_REQUIRE_FENCE") != "" {
			t.Fatalf("ROXY_REQUIRE_FENCE is set and the fence is not up: %s", st.Why)
		}
		t.Skipf("no fence here: %s", st.Why)
	}
	t.Cleanup(ffmpeg.DisableFence)
	d := NewDetector(fake, "auto", "")
	d.measures = false
	return d
}

func logged(t *testing.T) *bytes.Buffer {
	t.Helper()
	var buf bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&buf, &slog.HandlerOptions{Level: slog.LevelDebug})))
	t.Cleanup(func() { slog.SetDefault(old) })
	return &buf
}

// "No hardware encoding" is never a guess between a GPU that is not there and a fence
// that keeps it out. An encoder that fails its test inside the fence is tried once more
// outside it (with the picture ffmpeg draws itself, never a file): one that works out
// there is not used, the fence stays, and the log and the admin's page say which it is.
func TestAnEncoderTheFenceKeepsOutIsSaidNotGuessed(t *testing.T) {
	// The driver "needs" a file the fence does not let in.
	outside := filepath.Join(t.TempDir(), "driver-needs-this")
	if err := os.WriteFile(outside, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	log := logged(t)
	d := fenceWorld(t, "cat '"+outside+"' >/dev/null 2>&1 || exit 1")
	if got := d.Encoder(); got != Software {
		t.Fatalf("an encoder that does not work inside the fence was chosen: %s", got)
	}
	if got := d.BlockedByFence(); len(got) != 1 || got[0] != VAAPI {
		t.Fatalf("kept out by the fence: %v, want vaapi", got)
	}
	if !strings.Contains(log.String(), "level=ERROR") || !strings.Contains(log.String(), "NOT inside the fence") || !strings.Contains(log.String(), "encoder=vaapi") {
		t.Errorf("not said in the log:\n%s", log.String())
	}
	if d.Available()[VAAPI] {
		t.Error("it is offered as available")
	}
}

// An encoder that is simply not there fails outside the fence too: nothing is laid at
// the fence's door.
func TestAnEncoderThatIsNotThereIsNotBlamedOnTheFence(t *testing.T) {
	log := logged(t)
	d := fenceWorld(t, "echo 'No VA display found for device' >&2; exit 1")
	if got := d.Encoder(); got != Software {
		t.Fatalf("chosen: %s", got)
	}
	if got := d.BlockedByFence(); len(got) != 0 {
		t.Fatalf("laid at the fence's door: %v", got)
	}
	if strings.Contains(log.String(), "NOT inside the fence") {
		t.Errorf("the log blames the fence:\n%s", log.String())
	}
}

// And one that works inside the fence is used, and said to.
func TestAnEncoderThatWorksInsideTheFenceIsUsed(t *testing.T) {
	log := logged(t)
	d := fenceWorld(t, "true")
	if got := d.Encoder(); got != VAAPI {
		t.Fatalf("chosen: %s, want vaapi", got)
	}
	if got := d.BlockedByFence(); len(got) != 0 {
		t.Fatalf("kept out by the fence: %v", got)
	}
	if !strings.Contains(log.String(), "encoder works inside the fence") {
		t.Errorf("not said:\n%s", log.String())
	}
}
