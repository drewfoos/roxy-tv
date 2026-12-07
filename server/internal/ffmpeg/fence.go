package ffmpeg

import (
	"context"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
)

// The fence.
//
// ffmpeg reads whatever is in the library, and what is in the library came from wherever
// its owner got it. It is a very large parser, in which holes are found every year, and
// it can also simply be told things by a file: a two-line script with a film's name had
// it read another file and show it as the picture. Naming the formats a file may be
// (LocalInputs) closes that door; this is the wall behind the door. With the fence up,
// every ffmpeg and ffprobe the server starts is confined by the kernel (Linux's
// Landlock) before it reads a byte:
//
//   - it can read the media folders, and the system's own files it needs to run;
//   - it can write in the server's cache folder, where its results go, and nowhere else;
//   - it cannot read the rest of the server's data folder: the database, the keys;
//   - it cannot open a TCP connection, signal another process or look into one.
//
// A file that takes ffmpeg over, or talks it into opening something, gets what a media
// file could already get. The rules are put on by the server's own program, started
// again as a small helper that confines itself and then becomes ffmpeg (there is no
// other moment between "a new process" and "ffmpeg runs" to do it in).
//
// ffmpeg is also not given the server's settings: every ROXY_ variable (the keys of the
// other services are among them) is taken out of its environment, fence or no fence.

// Fence says how the server's ffmpeg runs are confined.
type Fence struct {
	// Helper is the server's own program (os.Executable): it is started with fenceWord
	// and puts the fence up before it becomes ffmpeg.
	Helper string
	// Cache is the one folder ffmpeg may write in (the data folder's cache).
	Cache string
	// Roots gives the media folders as they are now (libraries come and go).
	Roots func() []string
}

// fenceWord is the first argument that makes the server's program a fence helper.
const fenceWord = "__roxy_fenced_exec__"

var (
	fenceMu sync.RWMutex
	fence   *Fence
)

// EnableFence puts the fence up for every run from now on, when this system can (Linux
// with Landlock, which the kernel must have and the container must allow). It tries it
// once, with ffmpeg itself: where that does not work the server runs as it did, and says
// so. It returns whether the fence is up.
func EnableFence(f Fence, ffmpegPath string) bool {
	if f.Helper == "" || f.Cache == "" {
		return false
	}
	abi, err := landlockABI()
	if err != nil || abi < 1 {
		slog.Warn("ffmpeg is not fenced in: this system has no Landlock (a Linux kernel from 5.13 on, with it switched on, and a container that lets it through)", "err", err)
		return false
	}
	if err := os.MkdirAll(filepath.Join(f.Cache, "ffmpeg"), 0o755); err != nil {
		slog.Warn("ffmpeg is not fenced in: its cache folder could not be made", "err", err)
		return false
	}
	fenceMu.Lock()
	fence = &f
	fenceMu.Unlock()
	// The proof: ffmpeg, started through the fence, says its version.
	out, err := Command(context.Background(), ffmpegPath, "-version").CombinedOutput()
	if err != nil || !strings.Contains(string(out), "ffmpeg version") {
		fenceMu.Lock()
		fence = nil
		fenceMu.Unlock()
		slog.Warn("ffmpeg is not fenced in: it did not start inside the fence, so it runs without one", "err", err, "said", tail(string(out), 300))
		return false
	}
	slog.Info("ffmpeg is fenced in: it reads the media folders and writes in the cache, and nothing else of the server's", "landlock", abi)
	return true
}

// DisableFence takes it down again (tests).
func DisableFence() {
	fenceMu.Lock()
	fence = nil
	fenceMu.Unlock()
}

// Fenced reports whether runs are confined.
func Fenced() bool {
	fenceMu.RLock()
	defer fenceMu.RUnlock()
	return fence != nil
}

// Command is how the server starts ffmpeg or ffprobe, every time: without the server's
// own settings in its environment, and inside the fence when it is up.
func Command(ctx context.Context, bin string, args ...string) *exec.Cmd {
	fenceMu.RLock()
	f := fence
	fenceMu.RUnlock()
	if f == nil {
		cmd := exec.CommandContext(ctx, bin, args...)
		cmd.Env = childEnv(os.Environ(), "")
		return cmd
	}
	spec := fenceSpec(f, bin)
	cmd := exec.CommandContext(ctx, f.Helper, append(append([]string{fenceWord}, spec...), append([]string{"--", bin}, args...)...)...)
	cmd.Env = childEnv(os.Environ(), filepath.Join(f.Cache, "ffmpeg"))
	return cmd
}

// fenceSpec is what the helper is told: "rx=" folders to read and run programs from,
// "ro=" to read, "rw=" to read and write, "dev=" devices.
func fenceSpec(f *Fence, bin string) []string {
	var spec []string
	for _, p := range systemFolders {
		spec = append(spec, "rx="+p)
	}
	// An ffmpeg that is not installed in the system's folders (ROXY_FFMPEG_PATH).
	if dir := filepath.Dir(bin); filepath.IsAbs(dir) {
		spec = append(spec, "rx="+dir)
	}
	spec = append(spec, "ro=/sys", "ro=/proc", "rw="+f.Cache)
	for _, d := range devices() {
		spec = append(spec, "dev="+d)
	}
	if f.Roots != nil {
		for _, r := range f.Roots() {
			if filepath.IsAbs(r) {
				spec = append(spec, "ro="+r)
			}
		}
	}
	return spec
}

// deviceFiles are the devices ffmpeg may open: the ones every program uses, and the
// ones a GPU is driven through (the render nodes of Intel and AMD, NVIDIA's own, the
// video devices of a Raspberry Pi's encoder). Not the rest of /dev: a disk is a device
// too, and /dev/shm is a folder anybody can write in.
var deviceFiles = []string{"/dev/null", "/dev/zero", "/dev/full", "/dev/random", "/dev/urandom", "/dev/dri", "/dev/dma_heap", "/dev/vchiq", "/dev/vcsm-cma"}

// deviceGlobs: the same, where their names are numbered.
var deviceGlobs = []string{"/dev/nvidia*", "/dev/video[0-9]*", "/dev/media[0-9]*", "/dev/v4l"}

func devices() []string {
	out := append([]string{}, deviceFiles...)
	for _, g := range deviceGlobs {
		if found, err := filepath.Glob(g); err == nil {
			out = append(out, found...)
		}
	}
	return out
}

// systemFolders hold the programs and libraries ffmpeg is made of and the settings they
// read (fonts, the GPU's drivers). Nothing of the server's own is in them.
var systemFolders = []string{"/usr", "/lib", "/lib32", "/lib64", "/libx32", "/bin", "/sbin", "/etc", "/opt", "/nix", "/run/opengl-driver", "/snap"}

// childEnv is ffmpeg's environment: the server's without its own settings. ROXY_ names
// its keys for other services and its admin password; none of it is ffmpeg's business,
// and a process's environment is the first thing read out of it. cache, when given, is
// the folder inside the fence where ffmpeg and the GPU's libraries may keep what they
// keep and put what they put aside (they would use the home folder and /tmp, which the
// fence closes: nothing of the server's is there, and nothing of anybody else's should
// be within its reach).
func childEnv(env []string, cache string) []string {
	out := make([]string, 0, len(env)+2)
	for _, kv := range env {
		if strings.HasPrefix(kv, "ROXY_") || (cache != "" && (strings.HasPrefix(kv, "XDG_CACHE_HOME=") || strings.HasPrefix(kv, "TMPDIR="))) {
			continue
		}
		out = append(out, kv)
	}
	if cache != "" {
		out = append(out, "XDG_CACHE_HOME="+cache, "TMPDIR="+cache)
	}
	return out
}
