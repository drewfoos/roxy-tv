package ffmpeg

import "testing"

// A machine with no GPU device (no /dev/dri at all: a kernel that did not load the driver,
// a container given an empty folder for it) runs ffmpeg inside the fence as any other: a
// device the fence would let in that is not there lets nothing in, and is no error.
// (Docker refused to create the container when the device it was told to map was
// missing; the compose file maps the folder now, and the server must start without it.)
func TestAMachineWithoutAGPUDeviceRunsFencedPrograms(t *testing.T) {
	needFence(t)
	oldFiles, oldGlobs := deviceFiles, deviceGlobs
	deviceFiles = []string{"/dev/null", "/dev/roxy-no-such-dri", "/dev/roxy-no-such-dri/renderD128"}
	deviceGlobs = []string{"/dev/roxy-no-such-nvidia*"}
	t.Cleanup(func() { deviceFiles, deviceGlobs = oldFiles, oldGlobs })
	if out, err := run(t, tool(t, "true")); err != nil {
		t.Fatalf("a fenced program did not run with no GPU device there: %v %s", err, out)
	}
}
