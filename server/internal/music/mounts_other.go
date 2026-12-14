//go:build !linux

package music

// deviceOf is the drive a folder is on: not known here, so a drive mounted inside a music
// folder is not told from a folder (see mountsAway).
func deviceOf(path string) (uint64, bool) { return 0, false }
