// Package rootid tells a directory by what it is, not by its path: a library or music
// folder whose drive is not mounted is another directory at the same path (the empty
// folder Docker makes for a missing bind mount), and a drive mounted again, or at another
// path, is the same one.
package rootid

import (
	"fmt"
	"os"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// Of names the directory at path, not the path: its device, inode and (where the
// filesystem keeps it) creation time. A drive mounted again shows the same directory; a
// different drive, or the empty folder Docker makes for a missing bind mount, does not,
// even with the same inode number on a fresh drive (the creation time differs). "" when
// it cannot be told.
func Of(path string) (string, error) {
	var st unix.Statx_t
	if err := unix.Statx(unix.AT_FDCWD, path, 0, unix.STATX_INO|unix.STATX_BTIME, &st); err != nil {
		return "", err
	}
	// Without a creation time the inode alone is not trusted: FUSE pools (mergerfs,
	// Unraid's shfs) number inodes by path, so another, empty folder at the same path can
	// carry the same device and inode. "" then: the emptied library waits for an admin.
	if st.Mask&unix.STATX_INO == 0 || st.Mask&unix.STATX_BTIME == 0 {
		return "", nil
	}
	return fmt.Sprintf("%d:%d:%d:%d.%09d", st.Dev_major, st.Dev_minor, st.Ino, st.Btime.Sec, st.Btime.Nsec), nil
}

// Device is the drive (the device) a folder is on, where the system says.
func Device(path string) (uint64, bool) {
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

// Arrived is when a file came to this disk: its creation time where the file system keeps
// one, else its modified time (false when neither can be read). A file moved within a
// disk, or found again after its drive was away, keeps its creation time; a download
// client that sets a file's modified time to the release's own does not move it.
func Arrived(path string) (time.Time, bool) {
	var st unix.Statx_t
	if err := unix.Statx(unix.AT_FDCWD, path, 0, unix.STATX_BTIME|unix.STATX_MTIME, &st); err != nil {
		return time.Time{}, false
	}
	if st.Mask&unix.STATX_BTIME != 0 && st.Btime.Sec > 0 {
		return time.Unix(st.Btime.Sec, int64(st.Btime.Nsec)), true
	}
	if st.Mask&unix.STATX_MTIME != 0 {
		return time.Unix(st.Mtime.Sec, int64(st.Mtime.Nsec)), true
	}
	return time.Time{}, false
}
