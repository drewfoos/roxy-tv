//go:build linux

package ffmpeg

import (
	"os/exec"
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
