package ffmpeg

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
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
// every ffmpeg and ffprobe the server starts is confined by the kernel before it reads a
// byte, in two layers that do not lean on each other:
//
// Files (Linux's Landlock):
//   - it can read the media folders, and the programs and libraries it is made of;
//   - it can write in the server's cache folder, where its results go, and nowhere else;
//   - it cannot read the rest of the server's data folder (the database, the keys),
//     wherever that folder is: a folder that would otherwise be let in is let in piece
//     by piece around it;
//   - of /proc it has its own process and a few facts about the machine, and no other
//     process; of /etc the settings libraries read, not the folder; of /dev a few devices.
//
// System calls (seccomp), the same on every kernel that has the first layer:
//   - no socket of any kind that reaches a network (nor a local one to another program);
//   - no signal to, and no look into, another process;
//   - nothing of the kernel's that a media program has no use for (keyrings, tracing).
//
// A file that takes ffmpeg over, or talks it into opening something, gets what a media
// file could already get. The rules are put on by the server's own program, started
// again as a small helper that confines itself and then becomes ffmpeg (there is no
// other moment between "a new process" and "ffmpeg runs" to do it in).
//
// ffmpeg is also not given the server's environment: it gets the few variables a media
// program and a GPU's libraries read, by name, and none of the rest (see childEnv).
//
// And the fence is not something that quietly is not there: by default the server does
// not start without it (FenceRequire).

// The three settings of ROXY_FFMPEG_FENCE.
const (
	// FenceRequire: no fence, no server. A wall that is silently missing protects nothing,
	// and its owner believes it does.
	FenceRequire = "require"
	// FenceAuto: the fence where the system can do it; where it cannot, the server says so
	// (in its log at every start, and on the admin's transcoding page) and runs without.
	FenceAuto = "auto"
	// FenceOff: no fence, by the owner's own word.
	FenceOff = "off"
)

// Fence says how the server's ffmpeg runs are confined.
type Fence struct {
	// Helper is the server's own program (os.Executable): it is started with fenceWord
	// and puts the fence up before it becomes ffmpeg.
	Helper string
	// Data is the server's data folder. Nothing of it but Cache is ever within ffmpeg's
	// reach, whatever else is let in.
	Data string
	// Cache is the one folder ffmpeg may write in (the data folder's cache).
	Cache string
	// Roots gives the media folders as they are now (libraries come and go).
	Roots func() []string
	// Env names more environment variables to hand to ffmpeg (ROXY_FFMPEG_ENV), for a
	// GPU whose libraries read one this program does not know of.
	Env []string
	// FileLimit is the most one file ffmpeg writes may hold (0: fileLimit). What it writes
	// has caps of its own (a song's conversion 2 GB, a subtitle 32 MB; video goes out
	// through a pipe, which no limit of a file's size touches), but not all of it: an
	// attachment is written as large as the file says it is.
	FileLimit int64
}

// fileLimit is the size past which ffmpeg may not write a file: twice the largest cap of
// its own (a song's conversion).
const fileLimit = 4 << 30

// FenceState is how things stand, for the log and for the admin's page.
type FenceState struct {
	Policy   string `json:"policy"`             // require | auto | off
	Up       bool   `json:"up"`                 // every ffmpeg run is confined
	Landlock int    `json:"landlock,omitempty"` // the kernel's Landlock version
	Syscalls bool   `json:"syscalls"`           // the system-call layer is on as well
	Why      string `json:"why,omitempty"`      // why it is not up
}

// fenceWord is the first argument that makes the server's program a fence helper.
const fenceWord = "__roxy_fenced_exec__"

var (
	fenceMu    sync.RWMutex
	fence      *Fence
	fenceState = FenceState{Policy: FenceAuto}
	// fenceRequired: a run that would go outside the fence is not started at all.
	fenceRequired bool
)

// ErrNoFence: the fence is required and is not up, so nothing is run.
var ErrNoFence = errors.New("ffmpeg is not run: the fence around it is required (ROXY_FFMPEG_FENCE=require) and is not up")

// SetFence puts the fence up for every run from now on, as policy says. It tries it once
// with ffmpeg itself. With FenceRequire a fence that cannot be put up is an error (the
// server does not start); with FenceAuto it is said loudly and the server goes on.
func SetFence(policy string, f Fence, ffmpegPath string) (FenceState, error) {
	state := FenceState{Policy: policy}
	set := func(up *Fence, st FenceState) {
		fenceMu.Lock()
		fence, fenceState, fenceRequired = up, st, st.Policy == FenceRequire
		fenceMu.Unlock()
	}
	switch policy {
	case FenceOff:
		state.Why = "switched off (ROXY_FFMPEG_FENCE=off)"
		set(nil, state)
		slog.Warn("ffmpeg is NOT fenced in: switched off (ROXY_FFMPEG_FENCE=off). It can read whatever the server can.")
		return state, nil
	case FenceRequire, FenceAuto:
	default:
		return state, fmt.Errorf("ROXY_FFMPEG_FENCE is %q: it is require, auto or off", policy)
	}
	why := ""
	abi, err := landlockABI()
	switch {
	case f.Helper == "" || f.Cache == "" || f.Data == "":
		why = "the server does not know its own program or folders"
	case err != nil || abi < 1:
		why = fmt.Sprintf("this system has no Landlock (a Linux kernel from 5.13 on, with it switched on, and a container that lets it through): %v", err)
	default:
		if err := os.MkdirAll(filepath.Join(f.Cache, "ffmpeg"), 0o755); err != nil {
			why = "its cache folder could not be made: " + err.Error()
		}
	}
	if why == "" {
		state.Up, state.Landlock, state.Syscalls = true, abi, syscallLayer()
		set(&f, state)
		// The proof: ffmpeg, started through the fence, says its version.
		out, err := Command(context.Background(), ffmpegPath, "-version").CombinedOutput()
		if err != nil || !strings.Contains(string(out), "ffmpeg version") {
			why = fmt.Sprintf("ffmpeg did not start inside it (%v): %s", err, tail(string(out), 300))
		}
	}
	if why != "" {
		state = FenceState{Policy: policy, Why: why}
		set(nil, state)
		if policy == FenceRequire {
			return state, fmt.Errorf("ffmpeg cannot be fenced in: %s. The server does not run it unfenced unless told to: ROXY_FFMPEG_FENCE=auto runs without the fence where there cannot be one, ROXY_FFMPEG_FENCE=off never puts one up", why)
		}
		slog.Error("ffmpeg is NOT fenced in, and runs with everything the server can read within its reach: "+why, "policy", policy)
		return state, nil
	}
	attrs := []any{"landlock", abi, "syscalls", state.Syscalls}
	if !state.Syscalls {
		slog.Warn("ffmpeg is fenced in for files only: this kind of machine has no system-call layer here, so what it may do on the network and to other processes is what this kernel's Landlock stops", attrs...)
	}
	slog.Info("ffmpeg is fenced in: it reads the media folders and writes in the cache, and nothing else of the server's", attrs...)
	return state, nil
}

// DisableFence takes it down again (tests).
func DisableFence() {
	fenceMu.Lock()
	fence, fenceRequired, fenceState = nil, false, FenceState{Policy: FenceAuto}
	fenceMu.Unlock()
}

// Fenced reports whether runs are confined.
func Fenced() bool {
	fenceMu.RLock()
	defer fenceMu.RUnlock()
	return fence != nil
}

// FenceStatus is how things stand.
func FenceStatus() FenceState {
	fenceMu.RLock()
	defer fenceMu.RUnlock()
	return fenceState
}

// Command is how the server starts ffmpeg or ffprobe, every time: with an environment
// of its own (childEnv), and inside the fence. Where the fence is required and is not
// up, the command it gives back does not start.
func Command(ctx context.Context, bin string, args ...string) *exec.Cmd {
	fenceMu.RLock()
	f, required := fence, fenceRequired
	fenceMu.RUnlock()
	if f == nil {
		cmd := exec.CommandContext(ctx, bin, args...)
		cmd.Env = childEnv(os.Environ(), "", nil)
		endsWithServer(cmd)
		if required {
			cmd.Err = ErrNoFence
		}
		return cmd
	}
	spec := fenceSpec(f, bin)
	cmd := exec.CommandContext(ctx, f.Helper, append(append([]string{fenceWord}, spec...), append([]string{"--", bin}, args...)...)...)
	cmd.Env = childEnv(os.Environ(), filepath.Join(f.Cache, "ffmpeg"), f.Env)
	endsWithServer(cmd) // the helper becomes ffmpeg in the same process, which keeps it
	return cmd
}

// CommandUnfenced starts ffmpeg outside the fence, with the same environment of its
// own. It is for one thing: asking whether a GPU's encoder that does not work inside
// the fence works outside it, with a picture ffmpeg draws itself. It is never handed a
// file of anybody's.
func CommandUnfenced(ctx context.Context, bin string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Env = childEnv(os.Environ(), "", nil)
	endsWithServer(cmd)
	return cmd
}

// ---- what the helper is told ----

// programFolders hold the programs and libraries ffmpeg is made of, and what those read
// that is not anybody's settings (fonts, the GPU drivers' tables, time zones). They are
// named one by one: not /usr and /opt as a whole, where other programs keep things.
var programFolders = []string{
	"/lib", "/lib32", "/lib64", "/libx32", "/bin", "/sbin",
	"/usr/lib", "/usr/lib32", "/usr/lib64", "/usr/libx32", "/usr/libexec", "/usr/bin", "/usr/sbin", "/usr/share",
	"/usr/local/lib", "/usr/local/lib64", "/usr/local/bin", "/usr/local/share", "/usr/local/nvidia",
	"/nix/store", "/run/opengl-driver", "/opt/vc", "/opt/intel",
}

// systemSettings are the files and folders of /etc a program's libraries read to find
// each other and to draw text: the linker's cache, the fonts' and the GPU drivers'
// settings, the time zone. Not /etc: the rest of it is the machine's own business.
var systemSettings = []string{
	"/etc/ld.so.cache", "/etc/ld.so.conf", "/etc/ld.so.conf.d", "/etc/alternatives", "/etc/fonts", "/etc/localtime", "/etc/timezone",
	"/etc/drirc", "/etc/OpenCL", "/etc/vulkan", "/etc/glvnd", "/etc/nvidia", "/etc/libva.conf",
}

// procFacts are the parts of /proc that say something about the machine and nothing
// about a process, and the process's own entry. No other process's: its command line
// and its files are there, and its environment for whoever may read it.
var procFacts = []string{
	"/proc/self", "/proc/cpuinfo", "/proc/meminfo", "/proc/stat", "/proc/loadavg", "/proc/uptime", "/proc/version",
	"/proc/devices", "/proc/modules", "/proc/filesystems", "/proc/sys", "/proc/driver", "/proc/bus",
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

// broadFolders are no program's own folder: an ffmpeg that sits directly in one of them
// is let in as a file, not its folder with it.
var broadFolders = map[string]bool{"/": true, "/home": true, "/root": true, "/tmp": true, "/var": true, "/var/tmp": true, "/srv": true, "/mnt": true, "/media": true, "/opt": true, "/etc": true, "/data": true, "/usr": true, "/usr/local": true}

// maxRules is how many rules one run may be given. Letting a folder in around the data
// folder takes a rule for each of its neighbours on the way down; a folder with more of
// them than this is not let in at all.
const maxRules = 400

// fenceSpec is what the helper is told: "rx=" folders (or files) to read and run
// programs from, "ro=" to read, "rw=" to read and write, "dev=" devices. The data
// folder is in none of them, whatever they are (see around).
func fenceSpec(f *Fence, bin string) []string {
	data := realPath(f.Data)
	cache := realPath(f.Cache)
	var spec []string
	add := func(kind string, paths ...string) {
		for _, p := range paths {
			for _, part := range around(realPath(p), data, kind) {
				spec = append(spec, kind+"="+part)
			}
		}
	}
	add("rx", programFolders...)
	add("ro", systemSettings...)
	add("rx", programOwn(bin)...)
	add("ro", "/sys")
	spec = append(spec, "rw="+cache)
	limit := f.FileLimit
	if limit <= 0 {
		limit = fileLimit
	}
	spec = append(spec, "fsize="+strconv.FormatInt(limit, 10))
	for _, p := range procFacts {
		spec = append(spec, "ro="+p) // /proc/self is the helper's own, as it stands when it reads this
	}
	for _, d := range devices() {
		spec = append(spec, "dev="+d)
	}
	if f.Roots != nil {
		for _, r := range f.Roots() {
			if filepath.IsAbs(r) {
				add("ro", r)
			}
		}
	}
	return spec
}

// programOwn is what an ffmpeg outside the system's folders (ROXY_FFMPEG_PATH) needs let
// in for itself: its folder, where that is a folder of its own (libraries may lie beside
// it), or the program file alone where it sits in somebody's home, in /tmp, or in
// another folder that is not a program's.
func programOwn(bin string) []string {
	real := realPath(bin)
	dir := filepath.Dir(real)
	if !filepath.IsAbs(dir) {
		return nil
	}
	for _, sys := range programFolders {
		if dir == sys || strings.HasPrefix(dir, sys+string(filepath.Separator)) {
			return nil // already in
		}
	}
	home, _ := os.UserHomeDir()
	home = realPath(home)
	if broadFolders[dir] || (home != "" && (dir == home || strings.HasPrefix(home, dir+string(filepath.Separator)))) {
		return []string{real}
	}
	return []string{dir}
}

// around is path as it may be let in when the data folder must stay out: path itself
// when the data folder is not in it; nothing when path is in the data folder (or is
// it); and when the data folder lies somewhere inside path, everything in path but the
// way down to it, one neighbour at a time. Landlock can only let folders in, not keep
// one out of a folder that is in: this is how "all of /usr/local but the server's own
// folder there" is said. A folder with too many neighbours on the way is not let in.
func around(path, data, kind string) []string {
	switch {
	case path == "":
		return nil
	case data == "":
		return []string{path}
	case path == data || within(path, data):
		slog.Error("the fence keeps ffmpeg out of a folder that is the server's data folder, or inside it", "folder", path, "for", kind)
		return nil
	case !within(data, path):
		return []string{path}
	}
	// The data folder lies somewhere inside path.
	var out []string
	dir := path
	for dir != data {
		entries, err := os.ReadDir(dir)
		if err != nil {
			slog.Error("the fence keeps ffmpeg out of a folder it cannot be let into around the data folder", "folder", path, "err", err)
			return nil
		}
		next := ""
		for _, e := range entries {
			child := filepath.Join(dir, e.Name())
			if child == data || within(data, child) {
				next = child
				continue
			}
			out = append(out, child)
		}
		if len(out) > maxRules {
			slog.Error("the fence keeps ffmpeg out of a folder that holds the server's data folder among too many others", "folder", path, "holds", len(out))
			return nil
		}
		if next == "" {
			break // the data folder is not where it was said to be: nothing more to keep out
		}
		dir = next
	}
	sort.Strings(out)
	return out
}

// within reports whether child is below parent.
func within(child, parent string) bool {
	rel, err := filepath.Rel(parent, child)
	return err == nil && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}

// realPath is path with its links followed, as far as it exists.
func realPath(path string) string {
	if path == "" {
		return ""
	}
	if r, err := filepath.EvalSymlinks(path); err == nil {
		path = r
	}
	if abs, err := filepath.Abs(path); err == nil {
		path = abs
	}
	return filepath.Clean(path)
}

// ---- its environment ----

// envNames and envPrefixes are the environment a media program is given: where programs
// and libraries are, the language and the time zone, and what a GPU's libraries read to
// find their driver. By name: a process's environment is where keys are kept (the
// server's own settings, and whatever else the machine's owner put there for something
// else), and it is the first thing read out of a program that has been taken over.
// Taking the server's own variables out, as this did first, leaves everybody else's in.
var envNames = map[string]bool{"PATH": true, "LANG": true, "LANGUAGE": true, "TZ": true, "LD_LIBRARY_PATH": true, "DRI_PRIME": true, "VDPAU_DRIVER": true}

var envPrefixes = []string{"LC_", "LIBVA_", "MESA_", "GALLIUM_", "RADV_", "AMD_", "INTEL_", "NVIDIA_", "CUDA_", "__NV_", "__GL", "__EGL_", "VK_", "OCL_", "OPENCL_", "FONTCONFIG_"}

// childEnv is ffmpeg's environment, made from the server's: the variables named above
// and in extra (ROXY_FFMPEG_ENV), and no other. The server's own settings are never
// among them, whoever names them. own, when given, is the folder inside the fence where
// ffmpeg and the GPU's libraries keep what they keep and put what they put aside: its
// home, its cache and its temporary files are all there (the real ones are outside the
// fence). Without a fence the home folder is handed on as it is.
func childEnv(env []string, own string, extra []string) []string {
	more := map[string]bool{}
	for _, n := range extra {
		if n = strings.TrimSpace(n); n != "" {
			more[n] = true
		}
	}
	out := make([]string, 0, 16)
	for _, kv := range env {
		name, _, ok := strings.Cut(kv, "=")
		if !ok || strings.HasPrefix(name, "ROXY_") {
			continue
		}
		if own != "" && (name == "HOME" || name == "XDG_CACHE_HOME" || name == "TMPDIR") {
			continue
		}
		keep := envNames[name] || more[name] || (own == "" && name == "HOME")
		for _, p := range envPrefixes {
			keep = keep || strings.HasPrefix(name, p)
		}
		if keep {
			out = append(out, kv)
		}
	}
	if own != "" {
		out = append(out, "HOME="+own, "XDG_CACHE_HOME="+own, "TMPDIR="+own)
	}
	return out
}
