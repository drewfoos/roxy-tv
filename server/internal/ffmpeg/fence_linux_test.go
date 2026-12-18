package ffmpeg

import (
	"context"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"
)

// The test program is its own fence helper (as the server's program is), and a second
// stand-in: started with "try" it attempts one thing a fenced program must not be able
// to do and says how that went, which no small system tool does the same way everywhere.
func TestMain(m *testing.M) {
	// A test takes a layer of the fence off, to see that the other holds without it (the
	// system-call layer alone is what a kernel too old for Landlock's own network and
	// signal rules is left with).
	switch os.Getenv("FENCE_TEST_LAYERS") {
	case "syscalls-only":
		layers.landlockNet, layers.landlockScope = false, false
	case "syscalls-alone":
		// No Landlock at all: what is refused now is refused by the system-call layer and
		// by nothing else (Landlock by itself keeps a fenced process from looking into one
		// outside, whatever its version).
		layers.files, layers.landlockNet, layers.landlockScope = false, false, false
	case "landlock-only":
		layers.syscalls = false
	}
	RunFenced()
	if len(os.Args) >= 3 && os.Args[1] == "try" {
		os.Exit(try(os.Args[2], os.Args[3:]))
	}
	if len(os.Args) >= 3 && os.Args[1] == "serve-a-run" {
		serveARun(os.Args[2], os.Args[3:])
	}
	os.Exit(m.Run())
}

// try does one thing and prints "done" or "refused: why".
func try(what string, args []string) int {
	var err error
	switch what {
	case "tcp":
		var c net.Conn
		if c, err = net.DialTimeout("tcp", args[0], 3*time.Second); err == nil {
			c.Close()
		}
	case "udp":
		var c net.Conn
		if c, err = net.DialTimeout("udp", args[0], 3*time.Second); err == nil {
			_, err = c.Write([]byte("out"))
			c.Close()
		}
	case "unix":
		var c net.Conn
		if c, err = net.DialTimeout("unix", args[0], 3*time.Second); err == nil {
			c.Close()
		}
	case "signal":
		pid, _ := strconv.Atoi(args[0])
		err = syscall.Kill(pid, 0)
	case "signal-self":
		err = syscall.Kill(os.Getpid(), 0)
	case "readmem":
		pid, _ := strconv.Atoi(args[0])
		buf := make([]byte, 8)
		local := unix.Iovec{Base: &buf[0]}
		local.SetLen(len(buf))
		remote := unix.RemoteIovec{Base: uintptr(unsafe.Pointer(&buf[0])), Len: len(buf)} // any address: the call is refused before it is looked at
		_, err = unix.ProcessVMReadv(pid, []unix.Iovec{local}, []unix.RemoteIovec{remote}, 0)
		if errors.Is(err, unix.EFAULT) {
			err = nil // it got as far as reading: not refused
		}
	case "trace":
		pid, _ := strconv.Atoi(args[0])
		if err = unix.PtraceSeize(pid); err == nil {
			_ = unix.PtraceDetach(pid)
		}
	case "compare":
		// kcmp: is this the same open file? Of its own two (a GPU's driver asks this), or
		// of its own and another process's.
		pid, _ := strconv.Atoi(args[0])
		if args[0] == "self" {
			pid = os.Getpid()
		}
		_, _, errno := unix.Syscall6(unix.SYS_KCMP, uintptr(os.Getpid()), uintptr(pid), 0 /* KCMP_FILE */, 1, 2, 0)
		if errno != 0 {
			err = errno
		}
	case "truncate":
		err = unix.Truncate(args[0], 0)
	case "keyring":
		_, err = unix.KeyctlGetKeyringID(unix.KEY_SPEC_SESSION_KEYRING, true)
	case "userns":
		// In a thread of its own: unshare changes the thread that asks.
		runtime.LockOSThread()
		err = unix.Unshare(unix.CLONE_NEWUSER)
	case "clone-userns":
		// clone itself with a namespace flag; the child (if any) leaves at once.
		r, _, errno := unix.RawSyscall6(unix.SYS_CLONE, uintptr(unix.CLONE_NEWUSER|unix.SIGCHLD), 0, 0, 0, 0, 0)
		if errno != 0 {
			err = errno
		} else if r == 0 {
			unix.RawSyscall(unix.SYS_EXIT_GROUP, 0, 0, 0)
		} else {
			var ws unix.WaitStatus
			_, _ = unix.Wait4(int(r), &ws, 0, nil)
		}
	case "clone3":
		// An empty request: the kernel answers EINVAL, the fence that it is not there.
		_, _, errno := unix.Syscall(unix.SYS_CLONE3, 0, 0, 0)
		if errno == unix.ENOSYS {
			err = errno
		}
	case "mount":
		err = unix.Mount("none", args[0], "tmpfs", 0, "")
	case "threads":
		// A program's threads are clones without namespace flags: Go makes some.
		done := make(chan struct{})
		for range 8 {
			go func() { runtime.LockOSThread(); time.Sleep(20 * time.Millisecond); done <- struct{}{} }()
		}
		for range 8 {
			<-done
		}
	default:
		fmt.Println("refused: no such thing to try")
		return 2
	}
	if err != nil {
		fmt.Println("refused:", err)
		return 1
	}
	fmt.Println("done")
	return 0
}

// needFence puts the fence up around this test's own folders, or skips where the system
// has no Landlock (a failure where ROXY_REQUIRE_FENCE says there must be one: CI).
func needFence(t *testing.T) (media, cache, data string, abi int) {
	t.Helper()
	abi, err := landlockABI()
	if err != nil || abi < 1 {
		if os.Getenv("ROXY_REQUIRE_FENCE") != "" {
			t.Fatalf("ROXY_REQUIRE_FENCE is set and there is no Landlock here: %v", err)
		}
		t.Skipf("no Landlock here: %v", err)
	}
	// Under /tmp, like any test's folders: the fence allows nothing there that it is
	// not told to (the first version of it left /tmp and all of /dev open, and a server
	// whose data happened to be in one of them was not behind it at all).
	home := t.TempDir()
	media, data = filepath.Join(home, "media"), filepath.Join(home, "data")
	cache = filepath.Join(data, "cache")
	for _, d := range []string{media, cache} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	fenceMu.Lock()
	fence = &Fence{Helper: self, Data: data, Cache: cache, Roots: func() []string { return []string{media, filepath.Join(home, "no-such-drive")} },
		Env: []string{"FENCE_TEST_LAYERS"}}
	fenceMu.Unlock()
	t.Cleanup(DisableFence)
	return media, cache, data, abi
}

func isDir(p string) bool {
	fi, err := os.Stat(p)
	return err == nil && fi.IsDir()
}

func write(t *testing.T, path, text string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(text), 0o644); err != nil {
		t.Fatal(err)
	}
}

func run(t *testing.T, bin string, args ...string) (string, error) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	out, err := Command(ctx, bin, args...).CombinedOutput()
	return string(out), err
}

func tool(t *testing.T, names ...string) string {
	t.Helper()
	for _, n := range names {
		if p, err := exec.LookPath(n); err == nil {
			return p
		}
	}
	t.Skipf("none of %v on this system", names)
	return ""
}

// What a program started through the fence can and cannot do with files. It stands for
// ffmpeg: the rules are the kernel's, on the process, whatever the program is and
// whatever it has been talked into.
func TestTheFenceKeepsAProgramToTheMediaAndTheCache(t *testing.T) {
	media, cache, data, _ := needFence(t)
	cat, sh := tool(t, "cat"), tool(t, "sh")
	write(t, filepath.Join(media, "film.mkv"), "the film")
	write(t, filepath.Join(data, "roxy.db"), "THE-DATABASE")
	write(t, filepath.Join(data, "tmdb.key"), "THE-KEY")
	if err := os.Symlink(filepath.Join(data, "roxy.db"), filepath.Join(media, "data.ub")); err != nil {
		t.Fatal(err)
	}

	// The media folders: read.
	if out, err := run(t, cat, filepath.Join(media, "film.mkv")); err != nil || out != "the film" {
		t.Fatalf("a media file inside the fence: %q %v", out, err)
	}
	// The server's own files: not read. By their name, or through a link in the media
	// folder (what the script with a film's name had ffmpeg follow).
	for name, path := range map[string]string{
		"the database":                     filepath.Join(data, "roxy.db"),
		"a key":                            filepath.Join(data, "tmdb.key"),
		"the database, by a link in media": filepath.Join(media, "data.ub"),
	} {
		out, err := run(t, cat, path)
		if err == nil || strings.Contains(out, "THE-") {
			t.Errorf("%s was read inside the fence: %q %v", name, out, err)
		}
	}
	// Nor listed.
	if out, err := run(t, tool(t, "ls"), data); err == nil {
		t.Errorf("the data folder was listed: %q", out)
	}

	// Written: the cache, and only the cache.
	if out, err := run(t, sh, "-c", "echo made > "+filepath.Join(cache, "out.jpg")); err != nil {
		t.Errorf("writing in the cache: %q %v", out, err)
	}
	if b, _ := os.ReadFile(filepath.Join(cache, "out.jpg")); string(b) != "made\n" {
		t.Errorf("the cache file: %q", b)
	}
	for name, path := range map[string]string{
		"in a media folder":          filepath.Join(media, "new.mkv"),
		"over a media file":          filepath.Join(media, "film.mkv"),
		"in the data folder":         filepath.Join(data, "new.txt"),
		"over the database":          filepath.Join(data, "roxy.db"),
		"over the database, by link": filepath.Join(media, "data.ub"),
	} {
		if out, err := run(t, sh, "-c", "echo x > '"+path+"'"); err == nil {
			t.Errorf("a write %s went through: %q", name, out)
		}
	}
	// Adding to a file that is there is writing too (it empties nothing and makes nothing).
	for _, path := range []string{filepath.Join(media, "film.mkv"), filepath.Join(data, "roxy.db")} {
		if out, err := run(t, sh, "-c", "echo more >> '"+path+"'"); err == nil {
			t.Errorf("%s was added to from inside the fence: %q", path, out)
		}
	}
	if b, _ := os.ReadFile(filepath.Join(data, "roxy.db")); string(b) != "THE-DATABASE" {
		t.Errorf("the database after all that: %q", b)
	}
	if b, _ := os.ReadFile(filepath.Join(media, "film.mkv")); string(b) != "the film" {
		t.Errorf("the film after all that: %q", b)
	}
	// The places every program can write in are not open either: somebody else's files
	// are there, and a server's own may be.
	for _, dir := range []string{os.TempDir(), "/dev/shm", "/var/tmp"} {
		if !isDir(dir) {
			continue
		}
		f, err := os.CreateTemp(dir, "roxy-fence-test-*")
		if err != nil {
			continue
		}
		f.WriteString("SOMEBODY-ELSES")
		f.Close()
		name := f.Name()
		t.Cleanup(func() { os.Remove(name) })
		if out, err := run(t, cat, name); err == nil || strings.Contains(out, "SOMEBODY") {
			t.Errorf("a file in %s was read inside the fence: %q", dir, out)
		}
		if out, err := run(t, sh, "-c", "echo x > '"+name+".new'"); err == nil {
			os.Remove(name + ".new")
			t.Errorf("a file was written in %s from inside the fence: %q", dir, out)
		}
	}
	// What every program needs of /dev is there.
	if out, err := run(t, sh, "-c", "echo x > /dev/null && head -c 4 /dev/urandom | wc -c"); err != nil || strings.TrimSpace(out) != "4" {
		t.Errorf("/dev/null and /dev/urandom inside the fence: %q %v", out, err)
	}
	// Removing is writing.
	if out, err := run(t, tool(t, "rm"), filepath.Join(media, "film.mkv")); err == nil {
		t.Errorf("a media file was removed: %q", out)
	}
}

// Of the system's own folders ffmpeg has the programs and libraries it is made of and
// the few settings they read. Not /etc as a folder, not /usr and /opt as wholes, and of
// /proc its own entry and facts about the machine: no other process's command line,
// files or environment. (The first version let in all of /etc, /opt, /usr and /proc.)
func TestTheFenceOpensTheSystemByName(t *testing.T) {
	needFence(t)
	cat, ls := tool(t, "cat"), tool(t, "ls")
	me := strconv.Itoa(os.Getpid())
	t.Setenv("FENCE_TEST_SECRET", "THE-SECRET-SETTING")
	for _, path := range []string{
		"/etc/passwd", "/etc/hostname", "/etc/hosts", "/etc/resolv.conf", "/etc/group", "/etc/environment",
		"/proc/" + me + "/environ", "/proc/" + me + "/cmdline", "/proc/" + me + "/status", "/proc/" + me + "/maps", "/proc/" + me + "/mountinfo",
		"/proc/1/cmdline", "/proc/1/status", "/proc/1/environ", "/proc/kallsyms",
	} {
		if _, err := os.Stat(path); err != nil {
			continue
		}
		if out, err := run(t, cat, path); err == nil {
			t.Errorf("%s was read inside the fence (%d bytes)", path, len(out))
		} else if strings.Contains(out, "THE-SECRET") {
			t.Errorf("%s: the server's environment came out", path)
		}
	}
	for _, dir := range []string{"/etc", "/proc", "/opt", "/usr", "/usr/local", "/var", "/home", "/root", "/"} {
		if !isDir(dir) {
			continue
		}
		if out, err := run(t, ls, dir); err == nil {
			t.Errorf("%s was listed inside the fence: %q", dir, strings.ReplaceAll(out, "\n", " "))
		}
	}
	// What it does have: its own entry in /proc, and what the machine is.
	for _, path := range []string{"/proc/self/status", "/proc/cpuinfo", "/proc/meminfo"} {
		if out, err := run(t, cat, path); err != nil || len(out) == 0 {
			t.Errorf("%s inside the fence: %v", path, err)
		}
	}
	if out, err := run(t, tool(t, "sh"), "-c", "ls /usr/bin >/dev/null && ls /usr/lib >/dev/null && echo ok"); err != nil || strings.TrimSpace(out) != "ok" {
		t.Errorf("the programs' own folders inside the fence: %q %v", out, err)
	}

	// The rules themselves: nothing let in as a whole that holds more than programs.
	f := &Fence{Helper: "/x", Data: "/srv/roxy/data", Cache: "/srv/roxy/data/cache", Roots: func() []string { return []string{"/mnt/media"} }}
	spec := fenceSpec(f, "/usr/lib/jellyfin-ffmpeg/ffmpeg")
	has := map[string]bool{}
	for _, s := range spec {
		has[s] = true
		_, path, _ := strings.Cut(s, "=")
		for _, whole := range []string{"/", "/etc", "/opt", "/usr", "/usr/local", "/proc", "/dev", "/tmp", "/var", "/home", "/root", "/srv", "/srv/roxy", "/srv/roxy/data"} {
			if path == whole {
				t.Errorf("the fence lets in %s as a whole (%s)", whole, s)
			}
		}
	}
	for _, want := range []string{"ro=/proc/self", "ro=/proc/cpuinfo", "rw=/srv/roxy/data/cache", "ro=/mnt/media", "dev=/dev/null", "dev=/dev/dri", "ro=/sys"} {
		if !has[want] {
			t.Errorf("the fence lacks %s", want)
		}
	}
}

// The data folder stays out wherever it is. Landlock can only let folders in: a folder
// that is let in and holds the data folder would bring it along (a server whose data
// is under /usr/local or /opt, or inside a media folder). Such a folder is let in piece
// by piece around the way down to the data folder; the cache inside it is still written.
func TestTheDataFolderStaysOutWhereverItIs(t *testing.T) {
	media, cache, data, _ := needFence(t)
	home := filepath.Dir(media) // holds "media" and "data": let in as a media folder
	write(t, filepath.Join(home, "beside", "film.mkv"), "a film beside the data folder")
	write(t, filepath.Join(home, "top.mkv"), "a film at the top")
	write(t, filepath.Join(data, "roxy.db"), "THE-DATABASE")
	write(t, filepath.Join(data, "keys", "tmdb.key"), "THE-KEY")
	write(t, filepath.Join(cache, "made.jpg"), "a result")
	fenceMu.Lock()
	fence.Roots = func() []string { return []string{home} }
	fenceMu.Unlock()
	cat := tool(t, "cat")
	for _, path := range []string{filepath.Join(home, "beside", "film.mkv"), filepath.Join(home, "top.mkv"), filepath.Join(cache, "made.jpg")} {
		if out, err := run(t, cat, path); err != nil || out == "" {
			t.Errorf("%s inside the fence: %q %v", path, out, err)
		}
	}
	for _, path := range []string{filepath.Join(data, "roxy.db"), filepath.Join(data, "keys", "tmdb.key")} {
		if out, err := run(t, cat, path); err == nil || strings.Contains(out, "THE-") {
			t.Errorf("%s was read: the folder around the data folder brought it in", path)
		}
	}

	// around itself.
	got := around(home, data, "ro")
	want := []string{filepath.Join(home, "beside"), filepath.Join(home, "media"), filepath.Join(home, "top.mkv")}
	if strings.Join(got, " ") != strings.Join(want, " ") {
		t.Errorf("a folder around the data folder is let in as %v, want %v", got, want)
	}
	if got := around(filepath.Join(home, "media"), data, "ro"); len(got) != 1 || got[0] != filepath.Join(home, "media") {
		t.Errorf("a folder beside the data folder: %v", got)
	}
	for _, inside := range []string{data, filepath.Join(data, "keys"), cache} {
		if got := around(inside, data, "ro"); len(got) != 0 {
			t.Errorf("%s, in the data folder, is let in for reading: %v", inside, got)
		}
	}
	// Two levels down: every neighbour on the way, none of the way itself.
	deep := filepath.Join(home, "beside", "srv", "roxy")
	write(t, filepath.Join(deep, "roxy.db"), "x")
	write(t, filepath.Join(home, "beside", "srv", "other", "f"), "x")
	got = around(home, deep, "ro")
	for _, g := range got {
		if g == deep || within(deep, g) || g == home {
			t.Errorf("the way down to the data folder is let in: %s", g)
		}
	}
	if !contains(got, filepath.Join(home, "beside", "srv", "other")) || !contains(got, filepath.Join(home, "beside", "film.mkv")) || !contains(got, filepath.Join(home, "media")) {
		t.Errorf("the neighbours on the way are not all let in: %v", got)
	}
	// A folder with more neighbours than a run may be given rules for is not let in.
	crowd := filepath.Join(home, "crowd")
	for i := 0; i <= maxRules; i++ {
		write(t, filepath.Join(crowd, fmt.Sprintf("f%04d", i)), "")
	}
	write(t, filepath.Join(crowd, "data", "roxy.db"), "x")
	if got := around(crowd, filepath.Join(crowd, "data"), "ro"); len(got) != 0 {
		t.Errorf("a crowded folder around the data folder: %d rules", len(got))
	}
}

// kcmpWorksHere: whether a process may compare two of its own files at all on this system.
func kcmpWorksHere() bool {
	_, _, errno := unix.Syscall6(unix.SYS_KCMP, uintptr(os.Getpid()), uintptr(os.Getpid()), 0, 1, 2, 0)
	return errno == 0 || errno == unix.EBADF
}

func contains(list []string, s string) bool {
	for _, l := range list {
		if l == s {
			return true
		}
	}
	return false
}

// An ffmpeg that is not in the system's folders brings its own folder in, when that is
// a folder of its own; one that sits in somebody's home, in /tmp or in another folder
// that is not a program's brings only itself (the first version let its whole folder
// in: the home folder, for an ffmpeg kept there).
func TestAnFFmpegOutsideTheSystemBringsOnlyItself(t *testing.T) {
	home, _ := os.UserHomeDir()
	for bin, want := range map[string]string{
		"/usr/lib/jellyfin-ffmpeg/ffmpeg":      "",
		"/usr/bin/ffmpeg":                      "",
		"/opt/ffmpeg-7/bin/ffmpeg":             "/opt/ffmpeg-7/bin",
		"/opt/ffmpeg":                          "/opt/ffmpeg",
		"/tmp/ffmpeg":                          "/tmp/ffmpeg",
		"/ffmpeg":                              "/ffmpeg",
		filepath.Join(home, "ffmpeg"):          filepath.Join(home, "ffmpeg"),
		filepath.Join(home, "tools/ff/ffmpeg"): filepath.Join(home, "tools/ff"),
		filepath.Dir(home) + "/ffmpeg":         filepath.Dir(home) + "/ffmpeg",
	} {
		got := strings.Join(programOwn(bin), " ")
		if got != realPathOrSame(want) && got != want {
			t.Errorf("%s brings in %q, want %q", bin, got, want)
		}
	}
}

func realPathOrSame(p string) string {
	if p == "" {
		return ""
	}
	return realPath(p)
}

// What a fenced program may do on the network and to other processes does not depend on
// how new the kernel is. Landlock stops TCP from its fourth version and signals from
// its sixth, and UDP on few kernels at all; the system-call layer stops all of it on
// every kernel that has Landlock. Here Landlock's own network and signal rules are
// taken off, which is what an older kernel is: everything is still refused.
func TestTheFenceDoesNotRestOnHowNewTheKernelIs(t *testing.T) {
	_, cache, _, abi := needFence(t)
	if !syscallLayer() {
		t.Skip("no system-call layer on this kind of machine")
	}
	self, _ := os.Executable()
	me := strconv.Itoa(os.Getpid())
	tcp, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer tcp.Close()
	udp, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer udp.Close()
	// A local socket in the cache, the one place the fence lets a program write: reaching
	// another program through it is refused all the same.
	sock := filepath.Join(cache, "s")
	ux, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	defer ux.Close()
	write(t, filepath.Join(cache, "made.mkv"), "a result")
	attempts := [][]string{
		{"tcp", tcp.Addr().String()}, {"udp", udp.LocalAddr().String()}, {"unix", sock},
		{"signal", me}, {"readmem", me}, {"trace", me}, {"compare", me}, {"keyring"}, {"truncate", filepath.Join(cache, "made.mkv")},
	}
	for _, layer := range []string{"syscalls-only", "syscalls-alone", ""} {
		t.Setenv("FENCE_TEST_LAYERS", layer)
		name := map[string]string{"": "both layers", "syscalls-only": "without Landlock's network and signal rules (an older kernel)", "syscalls-alone": "the system-call layer with no Landlock at all"}[layer]
		for _, a := range attempts {
			out, err := run(t, self, append([]string{"try"}, a...)...)
			if err == nil || !strings.Contains(out, "refused") {
				t.Errorf("%s: %s was not refused: %q %v", name, a[0], out, err)
			}
		}
		// What a program does to itself is its own business: Go's own runtime, which
		// signals its threads, ran each of those, and a signal to itself goes through.
		if out, err := run(t, self, "try", "signal-self"); err != nil || !strings.Contains(out, "done") {
			t.Errorf("%s: a signal to itself: %q %v", name, out, err)
		}
		// Comparing two of its own open files is its own business too. (Where the system
		// around this test already refuses the call for everybody, as a container does,
		// it is refused here as well, and there is nothing to tell apart.)
		if out, err := run(t, self, "try", "compare", "self"); (err != nil || !strings.Contains(out, "done")) && kcmpWorksHere() {
			t.Errorf("%s: comparing two of its own files: %q %v", name, out, err)
		}
	}
	if b, _ := os.ReadFile(filepath.Join(cache, "made.mkv")); string(b) != "a result" {
		t.Errorf("the file after the truncations: %q", b)
	}
	// Landlock alone, on this kernel, for what this kernel's version of it knows: the two
	// layers each say it, neither leans on the other.
	t.Setenv("FENCE_TEST_LAYERS", "landlock-only")
	if abi >= 4 {
		if out, err := run(t, self, "try", "tcp", tcp.Addr().String()); err == nil {
			t.Errorf("Landlock alone (version %d): TCP was not refused: %q", abi, out)
		}
	}
	if abi >= 6 {
		if out, err := run(t, self, "try", "signal", me); err == nil {
			t.Errorf("Landlock alone (version %d): a signal out was not refused: %q", abi, out)
		}
	}
	// Outside the fence the same attempts succeed: it is the fence that refuses them.
	DisableFence()
	for _, a := range [][]string{{"tcp", tcp.Addr().String()}, {"udp", udp.LocalAddr().String()}, {"unix", sock}, {"signal", me}, {"compare", me}, {"keyring"}} {
		out, err := run(t, self, append([]string{"try"}, a...)...)
		if err == nil && strings.Contains(out, "done") {
			continue
		}
		// What the system around this test already refuses everybody (a container keeps
		// keyrings and comparisons between processes out) says nothing either way.
		if a[0] == "compare" || a[0] == "keyring" {
			t.Logf("outside the fence %s is refused here too (%s): the fence's refusal of it is not told apart on this system", a[0], strings.TrimSpace(out))
			continue
		}
		t.Errorf("outside the fence %s does not work either (the check says nothing): %q %v", a[0], out, err)
	}
}

// The filter itself: what it is made of.
func TestTheSyscallFilterNamesWhatItRefuses(t *testing.T) {
	if !syscallLayer() {
		t.Skip("no system-call layer on this kind of machine")
	}
	f := syscallFilterFor(4242)
	if len(f) < 40 || len(f) > 4096 {
		t.Fatalf("a filter of %d steps", len(f))
	}
	// It begins by looking at what kind of call this is, and ends by letting through.
	if f[0].K != offArch || f[len(f)-1].K != unix.SECCOMP_RET_ALLOW {
		t.Errorf("first step %+v, last %+v", f[0], f[len(f)-1])
	}
	// A call of another kind than this program's own (the 32-bit calls of a 64-bit
	// machine have other numbers, and would walk past every rule below) is refused
	// before any number is looked at.
	refuses := func(s unix.SockFilter) bool {
		return s.Code == unix.BPF_RET|unix.BPF_K && s.K&0xffff0000 == unix.SECCOMP_RET_ERRNO && s.K&0xffff != 0
	}
	if f[1].K != nativeArch || nativeArch == 0 || f[1].Jt != 1 || f[1].Jf != 0 || !refuses(f[2]) || f[3].K != offNr {
		t.Errorf("the check of the kind of call: %+v %+v %+v", f[1], f[2], f[3])
	}
	if runtime.GOARCH == "amd64" && (f[4].K != 0x40000000 || f[4].Jt != 0 || f[4].Jf != 1 || !refuses(f[5])) {
		t.Errorf("the x32 calls are not refused: %+v %+v", f[4], f[5])
	}
	// Every step that names a call is followed by a refusal or by a look at one of its
	// arguments: none is named and then let through.
	for i, st := range f[:len(f)-1] {
		if st.Code == unix.BPF_JMP|unix.BPF_JEQ|unix.BPF_K && st.Jt == 0 && st.Jf >= 1 && i > 3 {
			next := f[i+1]
			if !refuses(next) && next.K != offArg0 && next.K != offArg0+8 {
				t.Errorf("step %d names a call and then lets it through: %+v then %+v", i, st, next)
			}
		}
	}
	named := map[uint32]bool{}
	for _, s := range f {
		named[s.K] = true
	}
	for name, nr := range map[string]uintptr{"socket": unix.SYS_SOCKET, "ptrace": unix.SYS_PTRACE, "process_vm_readv": unix.SYS_PROCESS_VM_READV,
		"kill": unix.SYS_KILL, "tgkill": unix.SYS_TGKILL, "pidfd_open": unix.SYS_PIDFD_OPEN, "io_uring_setup": unix.SYS_IO_URING_SETUP,
		"keyctl": unix.SYS_KEYCTL, "bpf": unix.SYS_BPF, "truncate": unix.SYS_TRUNCATE, "kcmp": unix.SYS_KCMP,
		"unshare": unix.SYS_UNSHARE, "setns": unix.SYS_SETNS, "mount": unix.SYS_MOUNT, "open_by_handle_at": unix.SYS_OPEN_BY_HANDLE_AT,
		"finit_module": unix.SYS_FINIT_MODULE, "clone": unix.SYS_CLONE, "clone3": unix.SYS_CLONE3} {
		if !named[uint32(nr)] {
			t.Errorf("the filter says nothing about %s", name)
		}
	}
	if !named[4242] {
		t.Error("the filter does not know which process is itself")
	}
}

// ffmpeg's environment is made, not inherited: it is given the few variables a media
// program and a GPU's libraries read, by name. The first version took the server's own
// (ROXY_) out and handed on the rest, whatever the machine's owner keeps there.
func TestFFmpegIsGivenAnEnvironmentOfItsOwn(t *testing.T) {
	for k, v := range map[string]string{
		"ROXY_SONARR_API_KEY": "THE-SECRET-SETTING", "ROXY_ADMIN_PASSWORD": "THE-SECRET-PASSWORD",
		"AWS_SECRET_ACCESS_KEY": "THE-SECRET-CLOUD", "GITHUB_TOKEN": "THE-SECRET-TOKEN", "TMDB_API_KEY": "THE-SECRET-TMDB", "DATABASE_URL": "postgres://u:THE-SECRET-DB@h/d",
		"SSH_AUTH_SOCK": "/run/THE-SECRET-agent", "MY_OWN_SETTING": "THE-SECRET-OWN",
		"LIBVA_DRIVER_NAME": "radeonsi", "NVIDIA_DRIVER_CAPABILITIES": "all", "LC_ALL": "C.UTF-8", "TZ": "America/Chicago", "MESA_LOADER_DRIVER_OVERRIDE": "iris",
		"ONE_THE_OWNER_NAMED": "handed-on",
	} {
		t.Setenv(k, v)
	}
	env := tool(t, "env")
	check := func(where, out string, err error) {
		t.Helper()
		if err != nil || strings.Contains(out, "THE-SECRET") || strings.Contains(out, "ROXY_") {
			t.Fatalf("%s: %v\n%s", where, err, out)
		}
		for _, want := range []string{"LIBVA_DRIVER_NAME=radeonsi", "NVIDIA_DRIVER_CAPABILITIES=all", "LC_ALL=C.UTF-8", "TZ=America/Chicago", "MESA_LOADER_DRIVER_OVERRIDE=iris", "PATH="} {
			if !strings.Contains(out, want) {
				t.Errorf("%s: %s is not handed on:\n%s", where, want, out)
			}
		}
	}
	out, err := run(t, env)
	check("outside the fence", out, err)
	if strings.Contains(out, "ONE_THE_OWNER_NAMED") {
		t.Errorf("a variable nobody named was handed on:\n%s", out)
	}
	_, cache, _, _ := needFence(t)
	fenceMu.Lock()
	fence.Env = []string{"ONE_THE_OWNER_NAMED", " ROXY_SONARR_API_KEY ", "NOT_SET_AT_ALL"}
	fenceMu.Unlock()
	out, err = run(t, env)
	check("inside the fence", out, err)
	// What the owner names (ROXY_FFMPEG_ENV) is handed on; the server's own never is.
	if !strings.Contains(out, "ONE_THE_OWNER_NAMED=handed-on") {
		t.Errorf("a variable the owner named was not handed on:\n%s", out)
	}
	own := filepath.Join(cache, "ffmpeg")
	for _, want := range []string{"HOME=" + own + "\n", "XDG_CACHE_HOME=" + own + "\n", "TMPDIR=" + own + "\n"} {
		if !strings.Contains(out, want) {
			t.Errorf("no place of its own to keep things (%s): %s", strings.TrimSpace(want), out)
		}
	}
	// childEnv itself.
	got := childEnv([]string{"A=1", "ROXY_X=2", "XDG_CACHE_HOME=/home/x/.cache", "TMPDIR=/tmp", "HOME=/home/x", "PATH=/bin", "LC_MESSAGES=C", "ROXYISH=3", "NOEQUALS"}, "/c", []string{"A"})
	if strings.Join(got, " ") != "A=1 PATH=/bin LC_MESSAGES=C HOME=/c XDG_CACHE_HOME=/c TMPDIR=/c" {
		t.Errorf("childEnv: %v", got)
	}
	// Outside a fence the home folder is the user's own (a path, not a secret).
	if got := childEnv([]string{"TMPDIR=/tmp", "ROXY_X=2", "HOME=/home/x", "SECRET=1"}, "", nil); strings.Join(got, " ") != "HOME=/home/x" {
		t.Errorf("childEnv without a fence: %v", got)
	}
}

// A fence that was asked for and cannot be put up runs nothing: no program is started
// outside it. For one run (the helper), and for the server as a whole (the policy).
func TestNothingRunsOutsideAFenceThatWasAskedFor(t *testing.T) {
	if _, err := landlockABI(); err != nil {
		t.Skip("no Landlock here")
	}
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	marker := filepath.Join(t.TempDir(), "ran")
	sh := tool(t, "sh")
	for name, args := range map[string][]string{
		"a rule of no known kind":  {fenceWord, "all=/", "--", sh, "-c", "echo ran > " + marker},
		"a rule that says nothing": {fenceWord, "ro=", "--", sh, "-c", "echo ran > " + marker},
		"no program":               {fenceWord, "ro=/usr"},
	} {
		out, err := exec.Command(self, args...).CombinedOutput()
		if err == nil || !strings.Contains(string(out), "roxy fence:") {
			t.Errorf("%s: %q %v", name, out, err)
		}
		if _, err := os.Stat(marker); err == nil {
			t.Fatalf("%s: the program ran all the same", name)
		}
	}
}

// The server's own rule about a fence that cannot be put up. Required (the default on
// Linux): an error at the start, and should something still ask for a run, the run
// does not start. "auto": said, and run without. "off": the owner's word. The first
// version had only "auto", with a warning.
func TestAFenceThatIsRequiredAndNotUpStopsEverything(t *testing.T) {
	t.Cleanup(DisableFence)
	base := t.TempDir()
	sh := tool(t, "sh")
	marker := filepath.Join(base, "ran")
	// A helper that is not the server's program: nothing started through it is ffmpeg.
	broken := Fence{Helper: tool(t, "false"), Data: filepath.Join(base, "data"), Cache: filepath.Join(base, "data", "cache")}
	if _, err := landlockABI(); err != nil {
		broken.Helper = "" // no Landlock here: any fence is one that cannot be put up
	}

	st, err := SetFence(FenceRequire, broken, sh)
	if err == nil || st.Up || st.Why == "" || !strings.Contains(err.Error(), "ROXY_FFMPEG_FENCE=auto") {
		t.Fatalf("required and impossible: %+v, %v", st, err)
	}
	if Fenced() || FenceStatus().Up || FenceStatus().Policy != FenceRequire {
		t.Fatalf("said to be up: %+v", FenceStatus())
	}
	cmd := Command(context.Background(), sh, "-c", "echo ran > "+marker)
	if out, err := cmd.CombinedOutput(); !errors.Is(err, ErrNoFence) {
		t.Errorf("a run with the required fence down: %q %v", out, err)
	}
	if _, err := os.Stat(marker); err == nil {
		t.Fatal("the program ran outside the fence that was required")
	}

	// "auto": it is said, and the run goes ahead unfenced.
	st, err = SetFence(FenceAuto, broken, sh)
	if err != nil || st.Up || st.Why == "" || st.Policy != FenceAuto {
		t.Fatalf("auto and impossible: %+v, %v", st, err)
	}
	if out, err := Command(context.Background(), sh, "-c", "echo ran > "+marker).CombinedOutput(); err != nil {
		t.Errorf("auto: the run did not go ahead: %q %v", out, err)
	}
	if _, err := os.Stat(marker); err != nil {
		t.Error("auto: nothing ran")
	}
	// "off", and a word that is none of the three.
	if st, err := SetFence(FenceOff, broken, sh); err != nil || st.Up || st.Policy != FenceOff || Fenced() {
		t.Errorf("off: %+v %v", st, err)
	}
	if _, err := SetFence("maybe", broken, sh); err == nil {
		t.Error("a policy that is no policy was taken")
	}
}

// Nothing ffmpeg writes is larger than the fence's file limit: an attachment is written as
// large as the file says it is, and every other output has a cap of its own. Past the
// limit the write is refused (or the program ended); below it, nothing changes.
func TestTheFenceHoldsAFileToItsLimit(t *testing.T) {
	_, cache, _, _ := needFence(t)
	fenceMu.Lock()
	fence.FileLimit = 8192
	fenceMu.Unlock()
	sh := tool(t, "sh")
	big, small := filepath.Join(cache, "big.ttf"), filepath.Join(cache, "small.ttf")
	run(t, sh, "-c", "head -c 100000 /dev/zero > "+big)
	if fi, err := os.Stat(big); err == nil && fi.Size() > 8192 {
		t.Errorf("a file of %d bytes was written past a limit of 8192", fi.Size())
	}
	if out, err := run(t, sh, "-c", "head -c 4000 /dev/zero > "+small); err != nil {
		t.Errorf("a file below the limit: %q %v", out, err)
	}
	if fi, err := os.Stat(small); err != nil || fi.Size() != 4000 {
		t.Errorf("the file below the limit: %v %v", fi, err)
	}
	if spec := fenceSpec(&Fence{Data: t.TempDir(), Cache: cache}, sh); !slices.Contains(spec, "fsize=4294967296") {
		t.Errorf("the limit when none is set: %q", spec)
	}
}

// When the machine runs out of memory the kernel ends a fenced ffmpeg first, never the
// server nor another program on the machine: its score is raised before it starts.
func TestAFencedProgramIsTheFirstToGoWhenMemoryRunsOut(t *testing.T) {
	needFence(t)
	score := func(path string) int {
		t.Helper()
		b, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		n, err := strconv.Atoi(strings.TrimSpace(string(b)))
		if err != nil {
			t.Fatal(err)
		}
		return n
	}
	// (A machine may run the server at a score of its own already: CI's runner runs at 500. A score is only ever
	// raised by a process itself, so the program's is the higher of the two.)
	own := score("/proc/self/oom_score_adj")
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	cmd := Command(ctx, tool(t, "sleep"), "5")
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { _ = cmd.Process.Kill(); _ = cmd.Wait() }()
	proc := "/proc/" + strconv.Itoa(cmd.Process.Pid)
	for began := time.Now(); ; time.Sleep(10 * time.Millisecond) {
		if b, _ := os.ReadFile(proc + "/comm"); strings.TrimSpace(string(b)) == "sleep" {
			break // the helper has become the program
		}
		if time.Since(began) > 10*time.Second {
			t.Fatal("the program never started")
		}
	}
	if got, want := score(proc+"/oom_score_adj"), max(OOMScore, own); got != want {
		t.Errorf("a fenced program's score is %d, want %d (the server's is %d)", got, want, own)
	}
	if after := score("/proc/self/oom_score_adj"); after != own {
		t.Errorf("the server's own score went from %d to %d", own, after)
	}
}

// Nothing inside the fence makes namespaces of its own (the door to most of the kernel for
// somebody without privileges), mounts, or reaches clone3, whose flags the filter cannot
// see; threads are made as before. Outside the fence the same is allowed where the system
// allows it.
func TestTheFenceRefusesNamespacesAndMounts(t *testing.T) {
	_, cache, _, _ := needFence(t)
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	// The fence's own answer, "operation not permitted": a Go program's unshare of a user
	// namespace is refused anyway for having threads ("invalid argument"), which would
	// say nothing about the fence.
	for _, a := range [][]string{{"userns"}, {"clone-userns"}, {"mount", cache}} {
		if out, err := run(t, self, append([]string{"try"}, a...)...); err == nil || !strings.Contains(out, "operation not permitted") {
			t.Errorf("%s inside the fence: %q %v", a[0], out, err)
		}
	}
	if out, err := run(t, self, "try", "clone3"); !strings.Contains(out, "function not implemented") {
		t.Errorf("clone3 inside the fence must look absent (so the C library falls back to clone): %q %v", out, err)
	}
	if out, err := run(t, self, "try", "threads"); err != nil || !strings.Contains(out, "done") {
		t.Errorf("threads inside the fence: %q %v", out, err)
	}
	DisableFence()
	for _, a := range [][]string{{"userns"}, {"clone-userns"}, {"clone3"}} {
		out, err := run(t, self, append([]string{"try"}, a...)...)
		if err != nil {
			// A system that refuses everybody this (a container, a distribution that keeps
			// user namespaces to itself) says nothing either way about the fence.
			t.Logf("outside the fence %s is refused here too (%s)", a[0], strings.TrimSpace(out))
		}
	}
}
