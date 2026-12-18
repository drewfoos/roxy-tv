//go:build !linux

package ffmpeg

import "os/exec"

func lowPriority(int) {}

// endsWithServer: only Linux ends a program with the process that started it.
func endsWithServer(*exec.Cmd) {}

// cpuTime: only Linux says, here, how much processor time a process used.
func cpuTime(int) (int64, bool) { return 0, false }
