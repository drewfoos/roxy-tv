//go:build linux

package music

import (
	"os"
	"syscall"
)

// deviceOf is the drive (the device) a folder is on, where the system says.
func deviceOf(path string) (uint64, bool) {
	fi, err := os.Stat(path)
	if err != nil {
		return 0, false
	}
	st, ok := fi.Sys().(*syscall.Stat_t)
	if !ok {
		return 0, false
	}
	return uint64(st.Dev), true
}
