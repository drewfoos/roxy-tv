//go:build !linux

package rootid

import (
	"os"
	"time"
)

// Of is not known off Linux (the server runs on Linux): an emptied library's records are
// then only removed once an admin confirms it (library.Library.AcceptEmpty).
func Of(path string) (string, error) { return "", nil }

// Device is not known off Linux: no drive mounted inside a folder is told apart.
func Device(path string) (uint64, bool) { return 0, false }

// Arrived is when a file came to this disk: off Linux, its modified time.
func Arrived(path string) (time.Time, bool) {
	fi, err := os.Stat(path)
	if err != nil {
		return time.Time{}, false
	}
	return fi.ModTime(), true
}
