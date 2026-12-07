//go:build !linux

package safefs

import "os"

// nonblock: nothing here; the regular-file check after the open still holds.
const nonblock = 0

// openedPath: this system does not say where an open file is.
func openedPath(*os.File) (string, bool) { return "", false }
