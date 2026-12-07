package api

import "syscall"

// kernelFilesystem names the kind of filesystem path is on when that is one the kernel
// makes up (a view of the running system, not files on a disk), wherever it is mounted:
// /proc is where it usually is, not the only place it can be. "" for a real one.
func kernelFilesystem(path string) string {
	var st syscall.Statfs_t
	if err := syscall.Statfs(path, &st); err != nil {
		return ""
	}
	// Magic numbers from linux/magic.h.
	switch uint32(st.Type) {
	case 0x9fa0:
		return "proc"
	case 0x62656572:
		return "sysfs"
	case 0x1cd1:
		return "devpts"
	case 0x27e0eb, 0x63677270:
		return "cgroup"
	case 0x64626720:
		return "debugfs"
	case 0x74726163:
		return "tracefs"
	case 0x73636673:
		return "securityfs"
	case 0xcafe4a11:
		return "bpf"
	case 0x6165676c:
		return "pstore"
	case 0x62656570:
		return "configfs"
	case 0x42494e4d:
		return "binfmt_misc"
	case 0x19800202:
		return "mqueue"
	case 0xde5e81e4:
		return "efivarfs"
	}
	return ""
}
