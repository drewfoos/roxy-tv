package store

import (
	"bufio"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"syscall"
	"testing"
	"time"
)

// Two servers on one database both ran, each doing everything twice and each keeping in
// memory what the other changed. The second is refused now, and told who holds it; a
// look at the database (which takes nothing) is not.
func TestASecondHolderOfADatabaseIsRefused(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("no lock is taken there")
	}
	path := filepath.Join(t.TempDir(), "roxy.db")
	release, err := HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatal(err)
	}
	if who, held := DatabaseHeldBy(path); !held || !strings.Contains(who, fmt.Sprintf("process %d", os.Getpid())) || !strings.Contains(who, "roxy serve") {
		t.Fatalf("held, and by whom: %q %v", who, held)
	}
	_, err = HoldDatabase(path, "roxy scan")
	if !errors.Is(err, ErrHeld) || !strings.Contains(err.Error(), fmt.Sprintf("process %d", os.Getpid())) || !strings.Contains(err.Error(), "roxy serve") || !strings.Contains(err.Error(), "Stop it first") {
		t.Fatalf("a second holder: %v", err)
	}
	// What the first wrote is still what the lock says.
	if who, _ := DatabaseHeldBy(path); !strings.Contains(who, "roxy serve") {
		t.Fatalf("after a refused second holder the lock says %q", who)
	}
	release()
	if _, held := DatabaseHeldBy(path); held {
		t.Fatal("let go, the lock is still held")
	}
	again, err := HoldDatabase(path, "roxy scan")
	if err != nil {
		t.Fatalf("taken again once let go: %v", err)
	}
	again()
	// No lock file at all: nobody holds it, and the look makes none.
	other := filepath.Join(t.TempDir(), "roxy.db")
	if _, held := DatabaseHeldBy(other); held {
		t.Fatal("a database nobody ever held is held")
	}
	if _, err := os.Stat(other + ".lock"); !os.IsNotExist(err) {
		t.Fatalf("a look at the lock made one: %v", err)
	}
}

// The lock is the system's, held by a process: one that is killed (kill -9, the OOM
// killer) lets go of it with its end, so no lock is left behind to refuse the next start.
func TestALockDoesNotOutliveAKilledProcess(t *testing.T) {
	if path := os.Getenv("ROXY_TEST_HOLD_DATABASE"); path != "" {
		// (The process that holds it, run by the test below.)
		if _, err := HoldDatabase(path, "roxy serve"); err != nil {
			fmt.Println("refused:", err)
			os.Exit(2)
		}
		fmt.Println("held")
		time.Sleep(time.Minute)
		os.Exit(0)
	}
	if runtime.GOOS == "windows" {
		t.Skip("no lock is taken there")
	}
	path := filepath.Join(t.TempDir(), "roxy.db")
	child := exec.Command(os.Args[0], "-test.run=^TestALockDoesNotOutliveAKilledProcess$")
	child.Env = append(os.Environ(), "ROXY_TEST_HOLD_DATABASE="+path)
	out, err := child.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err := child.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { child.Process.Kill(); child.Wait() })
	line, _ := bufio.NewReader(out).ReadString('\n')
	if strings.TrimSpace(line) != "held" {
		t.Fatalf("the other process: %q", line)
	}
	_, err = HoldDatabase(path, "roxy serve")
	if !errors.Is(err, ErrHeld) || !strings.Contains(err.Error(), fmt.Sprintf("process %d", child.Process.Pid)) {
		t.Fatalf("while the other process holds it: %v", err)
	}
	if err := child.Process.Signal(syscall.SIGKILL); err != nil {
		t.Fatal(err)
	}
	child.Wait()
	release, err := HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatalf("after the holder was killed: %v", err)
	}
	release()
}
