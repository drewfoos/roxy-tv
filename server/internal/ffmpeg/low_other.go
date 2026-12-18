//go:build !linux

package ffmpeg

import "os/exec"

func lowPriority(int) {}

// endsWithServer: only Linux ends a program with the process that started it.
func endsWithServer(*exec.Cmd) {}
