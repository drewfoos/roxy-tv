//go:build linux && (amd64 || arm64 || arm)

package ffmpeg

import (
	"fmt"
	"os"
	"runtime"
	"unsafe"

	"golang.org/x/sys/unix"
)

// The second layer of the fence: a filter on the system calls ffmpeg may make (seccomp).
//
// Landlock decides about files on every kernel that has it. What it decides about the
// network and about other processes depends on how new the kernel is (TCP from version
// 4, signals from 6, UDP not at all on most): on an older kernel a fenced ffmpeg could
// still open a connection or signal the server. This layer does not depend on the
// kernel's age. It is the same on every kernel that has Landlock at all:
//
//   - no socket except a netlink one (which asks the kernel about the machine and
//     reaches nothing): no TCP, no UDP, no raw socket, and no local socket either (that
//     is how a program talks to another one on the same machine);
//   - a signal only to itself;
//   - no reading or tracing of another process's memory, no handle on another process,
//     no comparing itself with one;
//   - none of the kernel's keyrings, no tracing or profiling, no io_uring (which opens
//     sockets by another door), no truncating a file by its name (which Landlock only
//     decides about from version 3);
//   - no namespaces of its own, no mounting, no files by handle, no kernel modules.
//
// A refused call fails with an error, as it would on a machine without a network; it
// does not kill ffmpeg.

func syscallLayer() bool { return true }

// nativeArch is how the kernel names this program's kind of system call. Calls of another
// kind (32-bit ones on a 64-bit machine) have other numbers: none of them is let through.
var nativeArch = map[string]uint32{"amd64": unix.AUDIT_ARCH_X86_64, "arm64": unix.AUDIT_ARCH_AARCH64, "arm": unix.AUDIT_ARCH_ARM}[runtime.GOARCH]

// Offsets into what the filter is shown of a call (struct seccomp_data): its number, its
// kind, and the low half of each argument (these machines are little-endian).
const (
	offNr   = 0
	offArch = 4
	offArg0 = 16
)

const (
	retAllow = unix.SECCOMP_RET_ALLOW
	retErrno = unix.SECCOMP_RET_ERRNO
)

// refused are the calls that are never made by a media program and are how one process
// gets at another, or at the kernel.
var refused = []uintptr{
	unix.SYS_PTRACE, unix.SYS_PROCESS_VM_READV, unix.SYS_PROCESS_VM_WRITEV,
	unix.SYS_PIDFD_OPEN, unix.SYS_PIDFD_GETFD, unix.SYS_PIDFD_SEND_SIGNAL,
	unix.SYS_KEYCTL, unix.SYS_ADD_KEY, unix.SYS_REQUEST_KEY,
	unix.SYS_BPF, unix.SYS_PERF_EVENT_OPEN, unix.SYS_USERFAULTFD, unix.SYS_IO_URING_SETUP,
	unix.SYS_TRUNCATE,
	// Namespaces of its own (a user namespace is where most of the kernel's attack surface
	// opens up to somebody without privileges), and what a namespace is for: mounting,
	// changing its root, files opened by a handle instead of a path (the classic way out
	// of a container), the kernel's modules and its replacement. Docker refuses them as
	// well, but the fence does not lean on what runs around it.
	unix.SYS_UNSHARE, unix.SYS_SETNS, unix.SYS_MOUNT, unix.SYS_UMOUNT2, unix.SYS_PIVOT_ROOT, unix.SYS_CHROOT,
	unix.SYS_OPEN_BY_HANDLE_AT, unix.SYS_NAME_TO_HANDLE_AT,
	unix.SYS_INIT_MODULE, unix.SYS_FINIT_MODULE, unix.SYS_DELETE_MODULE, unix.SYS_KEXEC_LOAD,
}

// namespaceFlags are clone's flags that make a namespace (CLONE_NEWNS, NEWCGROUP, NEWUTS,
// NEWIPC, NEWUSER, NEWPID, NEWNET): a clone with any of them is refused, a thread is not.
const namespaceFlags = unix.CLONE_NEWNS | unix.CLONE_NEWCGROUP | unix.CLONE_NEWUTS | unix.CLONE_NEWIPC |
	unix.CLONE_NEWUSER | unix.CLONE_NEWPID | unix.CLONE_NEWNET

// onlyToItself are the calls that send a signal: allowed when their first argument is
// this process, refused for any other (and for "everybody" and "my group").
var onlyToItself = []uintptr{unix.SYS_KILL, unix.SYS_TGKILL, unix.SYS_TKILL, unix.SYS_RT_SIGQUEUEINFO, unix.SYS_RT_TGSIGQUEUEINFO}

// syscallFilterFor is the filter for a process whose id is pid.
func syscallFilterFor(pid int) []unix.SockFilter {
	const (
		load = unix.BPF_LD | unix.BPF_W | unix.BPF_ABS
		jeq  = unix.BPF_JMP | unix.BPF_JEQ | unix.BPF_K
		jge  = unix.BPF_JMP | unix.BPF_JGE | unix.BPF_K
		jset = unix.BPF_JMP | unix.BPF_JSET | unix.BPF_K
		ret  = unix.BPF_RET | unix.BPF_K
	)
	stmt := func(code uint16, k uint32) unix.SockFilter { return unix.SockFilter{Code: code, K: k} }
	jump := func(code uint16, k uint32, t, f uint8) unix.SockFilter {
		return unix.SockFilter{Code: code, Jt: t, Jf: f, K: k}
	}
	deny := func(errno unix.Errno) unix.SockFilter { return stmt(ret, retErrno|uint32(errno)) }
	allow := stmt(ret, retAllow)

	p := []unix.SockFilter{
		stmt(load, offArch),
		jump(jeq, nativeArch, 1, 0),
		deny(unix.ENOSYS), // a call of another kind than this program's own
		stmt(load, offNr),
	}
	if runtime.GOARCH == "amd64" {
		// The x32 calls of a 64-bit machine: the same kind, other numbers.
		p = append(p, jump(jge, 0x40000000, 0, 1), deny(unix.ENOSYS))
	}
	for _, nr := range append(append([]uintptr{}, refused...), moreRefused...) {
		p = append(p, jump(jeq, uint32(nr), 0, 1), deny(unix.EPERM))
	}
	// clone3 hands its flags over in memory, where the filter cannot look: it is "not
	// there", and the C library falls back to clone, whose flags it can.
	p = append(p, jump(jeq, uint32(unix.SYS_CLONE3), 0, 1), deny(unix.ENOSYS))
	p = append(p,
		jump(jeq, uint32(unix.SYS_CLONE), 0, 4),
		stmt(load, offArg0),
		jump(jset, namespaceFlags, 0, 1),
		deny(unix.EPERM),
		allow,
	)
	// A socket: a netlink one or none.
	p = append(p,
		jump(jeq, uint32(unix.SYS_SOCKET), 0, 4),
		stmt(load, offArg0),
		jump(jeq, unix.AF_NETLINK, 1, 0),
		deny(unix.EAFNOSUPPORT),
		allow,
	)
	// Comparing two of a process's files or its memory with another's (kcmp): its own
	// with its own, or not at all. A GPU's driver asks this of two of its own file
	// handles; of another process it is a way of looking into it.
	p = append(p,
		jump(jeq, uint32(unix.SYS_KCMP), 0, 6),
		stmt(load, offArg0),
		jump(jeq, uint32(pid), 0, 2),
		stmt(load, offArg0+8),
		jump(jeq, uint32(pid), 1, 0),
		deny(unix.EPERM),
		allow,
	)
	// A signal: to itself or not at all.
	for _, nr := range onlyToItself {
		p = append(p,
			jump(jeq, uint32(nr), 0, 4),
			stmt(load, offArg0),
			jump(jeq, uint32(pid), 1, 0),
			deny(unix.EPERM),
			allow,
		)
	}
	return append(p, allow)
}

// filterSyscalls puts the filter on the calling thread, and so on the program it becomes
// (which keeps the process's id). The process must already be unable to gain
// privileges (confine has seen to that), or the kernel refuses.
func filterSyscalls() error {
	if nativeArch == 0 {
		return fmt.Errorf("no filter for %s", runtime.GOARCH)
	}
	filter := syscallFilterFor(os.Getpid())
	prog := unix.SockFprog{Len: uint16(len(filter)), Filter: &filter[0]}
	if _, _, errno := unix.Syscall(unix.SYS_SECCOMP, unix.SECCOMP_SET_MODE_FILTER, 0, uintptr(unsafe.Pointer(&prog))); errno != 0 {
		return errno
	}
	runtime.KeepAlive(filter)
	return nil
}
