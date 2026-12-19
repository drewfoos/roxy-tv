//go:build linux

package music

import (
	"os"
	"syscall"
)

// changeTime is a file's change time (ns): it moves at any write to the file, and no
// program can set it back as it can the modification time. 0 when not known.
func changeTime(fi os.FileInfo) int64 {
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		return st.Ctim.Sec*1e9 + st.Ctim.Nsec
	}
	return 0
}
