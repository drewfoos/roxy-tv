//go:build !linux

package music

import "os"

// changeTime is a file's change time: not read here (0), so only a file's size and
// modification time say it changed.
func changeTime(os.FileInfo) int64 { return 0 }
