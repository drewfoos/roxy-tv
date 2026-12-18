//go:build linux

package ffmpeg

import (
	"bytes"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"syscall"
)

// lowPriority makes a started process give way to everything else on the machine (nice
// 10). Its threads are made after this, by a thread that already has the value, and take
// it with them.
func lowPriority(pid int) {
	_ = syscall.Setpriority(syscall.PRIO_PROCESS, pid, 10)
}

// endsWithServer has the kernel end a started program when the server's process ends,
// however it ends. Every ffmpeg is otherwise ended by its context, which a server killed
// (SIGKILL, a crash, the out-of-memory killer) never cancels: in a container the kernel
// ends everything with the server, its first process, but run anywhere else a preview's
// ffmpeg went on writing into the cache with no time limit, beside the next start's.
// (The signal comes when the thread that started the program ends. The Go runtime ends
// a thread only under a goroutine that locked itself to it and left without unlocking,
// which nothing in the server does: the fence's helper locks its thread, in the started
// process, and becomes ffmpeg on it. Go also looks, before the program runs, whether the
// server ended meanwhile.)
func endsWithServer(cmd *exec.Cmd) {
	if cmd.SysProcAttr == nil {
		cmd.SysProcAttr = &syscall.SysProcAttr{}
	}
	cmd.SysProcAttr.Pdeathsig = syscall.SIGKILL
}

// cpuTime is the processor time the process has used so far, in the kernel's clock ticks
// (its threads' together), from /proc; false when it cannot be read (the process is gone).
func cpuTime(pid int) (int64, bool) {
	b, err := os.ReadFile("/proc/" + strconv.Itoa(pid) + "/stat")
	if err != nil {
		return 0, false
	}
	// The name in brackets may hold anything: the fields are counted after its end.
	i := bytes.LastIndexByte(b, ')')
	if i < 0 {
		return 0, false
	}
	f := strings.Fields(string(b[i+1:]))
	// state is the 3rd field of the line; utime and stime the 14th and 15th.
	if len(f) < 13 {
		return 0, false
	}
	if f[0] == "Z" || f[0] == "X" {
		return 0, false
	}
	utime, err1 := strconv.ParseInt(f[11], 10, 64)
	stime, err2 := strconv.ParseInt(f[12], 10, 64)
	if err1 != nil || err2 != nil {
		return 0, false
	}
	return utime + stime, true
}
