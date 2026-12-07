//go:build linux

package safefs

import (
	"os"
	"strconv"
	"syscall"
)

// nonblock: an open that does not wait for a pipe's other end.
const nonblock = syscall.O_NONBLOCK

// openedPath is where the file f refers to really is, as the system knows it (not as
// the name it was opened by reads now).
func openedPath(f *os.File) (string, bool) {
	p, err := os.Readlink("/proc/self/fd/" + strconv.Itoa(int(f.Fd())))
	if err != nil || p == "" || p[0] != '/' {
		return "", false
	}
	return p, true
}
