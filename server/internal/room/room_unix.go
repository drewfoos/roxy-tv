//go:build unix

package room

import "syscall"

// freeIn is how many bytes a folder's disk has free for this user; known is false when
// it cannot be told.
func freeIn(dir string) (free int64, known bool) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return 0, false
	}
	return int64(st.Bavail) * int64(st.Bsize), true
}
