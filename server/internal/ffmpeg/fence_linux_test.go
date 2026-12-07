package ffmpeg

import (
	"context"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The test program is its own fence helper (as the server's program is), and a second
// stand-in: started with "dial" it tries a TCP connection and says how that went, which
// no small system tool does the same way everywhere.
func TestMain(m *testing.M) {
	RunFenced()
	if len(os.Args) == 3 && os.Args[1] == "dial" {
		c, err := net.DialTimeout("tcp", os.Args[2], 3*time.Second)
		if err != nil {
			fmt.Println("refused:", err)
			os.Exit(1)
		}
		c.Close()
		fmt.Println("connected")
		os.Exit(0)
	}
	os.Exit(m.Run())
}

// needFence puts the fence up around this test's own folders, or skips where the system
// has no Landlock (a failure where ROXY_REQUIRE_FENCE says there must be one: CI).
func needFence(t *testing.T) (media, cache, outside string, abi int) {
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
	media, cache, outside = filepath.Join(home, "media"), filepath.Join(home, "data", "cache"), filepath.Join(home, "data")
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
	fence = &Fence{Helper: self, Cache: cache, Roots: func() []string { return []string{media, filepath.Join(home, "no-such-drive")} }}
	fenceMu.Unlock()
	t.Cleanup(DisableFence)
	return media, cache, outside, abi
}

func isDir(p string) bool {
	fi, err := os.Stat(p)
	return err == nil && fi.IsDir()
}

func write(t *testing.T, path, text string) {
	t.Helper()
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

// What a program started through the fence can and cannot do. It stands for ffmpeg: the
// rules are the kernel's, on the process, whatever the program is and whatever it has
// been talked into.
func TestTheFenceKeepsAProgramToTheMediaAndTheCache(t *testing.T) {
	media, cache, data, abi := needFence(t)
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

	// The server's own process, which holds its settings: not looked into.
	t.Setenv("ROXY_SONARR_API_KEY", "THE-SECRET-SETTING")
	if out, err := run(t, cat, fmt.Sprintf("/proc/%d/environ", os.Getpid())); err == nil || strings.Contains(out, "THE-SECRET") {
		t.Errorf("the server's environment was read from inside the fence: %v", err)
	}
	// Nor signalled (a kernel that knows how to stop that).
	if abi >= 6 {
		if out, err := run(t, sh, "-c", fmt.Sprintf("kill -0 %d", os.Getpid())); err == nil {
			t.Errorf("the server could be signalled from inside the fence: %q", out)
		}
	}
	// No connection out (likewise).
	if abi >= 4 {
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		defer ln.Close()
		self, _ := os.Executable()
		if out, err := run(t, self, "dial", ln.Addr().String()); err == nil || !strings.Contains(out, "refused") {
			t.Errorf("a TCP connection was made from inside the fence: %q %v", out, err)
		}
		// The same program outside the fence does connect: it is the fence that refused.
		DisableFence()
		if out, err := run(t, self, "dial", ln.Addr().String()); err != nil || !strings.Contains(out, "connected") {
			t.Errorf("outside the fence the connection is not made either (the check says nothing): %q %v", out, err)
		}
	}
}

// ffmpeg is not handed the server's settings, fence or no fence; inside the fence it is
// told where it may keep what it keeps.
func TestTheServersSettingsAreNotInFFmpegsEnvironment(t *testing.T) {
	t.Setenv("ROXY_SONARR_API_KEY", "THE-SECRET-SETTING")
	t.Setenv("ROXY_ADMIN_PASSWORD", "THE-SECRET-PASSWORD")
	t.Setenv("LIBVA_DRIVER_NAME", "radeonsi")
	env := tool(t, "env")
	out, err := run(t, env)
	if err != nil || strings.Contains(out, "ROXY_") || strings.Contains(out, "THE-SECRET") || !strings.Contains(out, "LIBVA_DRIVER_NAME=radeonsi") || !strings.Contains(out, "PATH=") {
		t.Fatalf("outside the fence: %v\n%s", err, out)
	}
	_, cache, _, _ := needFence(t)
	out, err = run(t, env)
	if err != nil || strings.Contains(out, "ROXY_") || strings.Contains(out, "THE-SECRET") || !strings.Contains(out, "LIBVA_DRIVER_NAME=radeonsi") {
		t.Fatalf("inside the fence: %v\n%s", err, out)
	}
	own := filepath.Join(cache, "ffmpeg")
	if !strings.Contains(out, "XDG_CACHE_HOME="+own+"\n") || !strings.Contains(out, "TMPDIR="+own+"\n") {
		t.Errorf("no place of its own to keep things: %s", out)
	}
	// childEnv itself: a place given by the system is replaced, not doubled.
	got := childEnv([]string{"A=1", "ROXY_X=2", "XDG_CACHE_HOME=/home/x/.cache", "TMPDIR=/tmp", "ROXYISH=3"}, "/c")
	if strings.Join(got, " ") != "A=1 ROXYISH=3 XDG_CACHE_HOME=/c TMPDIR=/c" {
		t.Errorf("childEnv: %v", got)
	}
	// Outside the fence the system's own places are left as they are.
	if got := childEnv([]string{"TMPDIR=/tmp", "ROXY_X=2"}, ""); strings.Join(got, " ") != "TMPDIR=/tmp" {
		t.Errorf("childEnv without a fence: %v", got)
	}
}

// A fence that was asked for and cannot be put up runs nothing: no program is started
// outside it.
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
