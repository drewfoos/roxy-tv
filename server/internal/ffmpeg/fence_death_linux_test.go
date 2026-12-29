package ffmpeg

import (
	"bufio"
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// serveARun stands for the server (TestMain starts it): it starts one program the way the
// server starts ffmpeg, fenced when told to, says the program's pid and waits to be killed.
func serveARun(fenced string, prog []string) {
	if home, ok := strings.CutPrefix(fenced, "fenced="); ok {
		self, _ := os.Executable()
		cache := filepath.Join(home, "data", "cache")
		_ = os.MkdirAll(cache, 0o755)
		fenceMu.Lock()
		fence = &Fence{Helper: self, Data: filepath.Join(home, "data"), Cache: cache}
		fenceMu.Unlock()
	}
	cmd := Command(context.Background(), prog[0], prog[1:]...)
	if err := cmd.Start(); err != nil {
		fmt.Println("error", err)
		os.Exit(1)
	}
	fmt.Println("pid", cmd.Process.Pid)
	time.Sleep(time.Hour) // until the test kills it
}

// A server that dies (SIGKILL, a crash, the out-of-memory killer) takes its ffmpeg with it.
// A preview's ffmpeg went on writing into the cache with no time limit once the server
// was killed outside a container (where it is not the first process, whose end ends
// everything), beside the ffmpeg of the server's next start.
func TestAFencedProgramEndsWithItsServer(t *testing.T) {
	sleep := tool(t, "sleep")
	kinds := []string{"unfenced"}
	if abi, err := landlockABI(); err == nil && abi >= 1 {
		kinds = append(kinds, "fenced")
	}
	home := t.TempDir()
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	for _, kind := range kinds {
		t.Run(kind, func(t *testing.T) {
			how := kind
			if kind == "fenced" {
				how = "fenced=" + home
			}
			server := exec.Command(self, "serve-a-run", how, sleep, "60")
			server.Stderr = os.Stderr
			out, err := server.StdoutPipe()
			if err != nil {
				t.Fatal(err)
			}
			if err := server.Start(); err != nil {
				t.Fatal(err)
			}
			defer func() { _ = server.Process.Kill(); _ = server.Wait() }()
			said, err := bufio.NewReader(out).ReadString('\n')
			if err != nil {
				t.Fatalf("the stand-in server said nothing: %v", err)
			}
			pid, err := strconv.Atoi(strings.TrimSpace(strings.TrimPrefix(said, "pid ")))
			if err != nil {
				t.Fatalf("the stand-in server said %q", said)
			}
			// Gone or a zombie waiting for whoever took it over: either way it runs no more.
			running := func() bool {
				b, err := os.ReadFile("/proc/" + strconv.Itoa(pid) + "/stat")
				if err != nil {
					return false
				}
				f := strings.Fields(string(b[strings.LastIndexByte(string(b), ')')+1:]))
				return len(f) > 0 && f[0] != "Z" && f[0] != "X"
			}
			for began := time.Now(); ; time.Sleep(10 * time.Millisecond) {
				if b, _ := os.ReadFile("/proc/" + strconv.Itoa(pid) + "/comm"); strings.TrimSpace(string(b)) == "sleep" {
					break // (fenced: the helper has become the program)
				}
				if time.Since(began) > 10*time.Second {
					t.Fatal("the program never started")
				}
			}
			defer func() { _ = syscall.Kill(pid, syscall.SIGKILL) }()
			if err := server.Process.Signal(syscall.SIGKILL); err != nil {
				t.Fatal(err)
			}
			_ = server.Wait()
			for began := time.Now(); running(); time.Sleep(10 * time.Millisecond) {
				// (It is told at once, but on a machine short of memory it may need seconds to go; one not told sleeps for 60.)
				if time.Since(began) > 10*time.Second {
					t.Fatal("the program runs on after its server was killed")
				}
			}
		})
	}
}
