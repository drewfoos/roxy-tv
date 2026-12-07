//go:build linux && arm

package ffmpeg

import "golang.org/x/sys/unix"

// 32-bit ARM has a second call that truncates a file by its name.
var moreRefused = []uintptr{unix.SYS_TRUNCATE64}
