package ffmpeg

import (
	"fmt"
	"os"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"unsafe"

	"golang.org/x/sys/unix"
)

// landlockABI is the version of Landlock this kernel speaks (1 and up), or an error when
// it has none or the container keeps it out.
func landlockABI() (int, error) {
	v, _, errno := unix.Syscall(unix.SYS_LANDLOCK_CREATE_RULESET, 0, 0, unix.LANDLOCK_CREATE_RULESET_VERSION)
	if errno != 0 {
		return 0, errno
	}
	return int(v), nil
}

// What a rule may allow, by what Landlock calls it.
const (
	fsRead    = unix.LANDLOCK_ACCESS_FS_READ_FILE | unix.LANDLOCK_ACCESS_FS_READ_DIR
	fsRun     = fsRead | unix.LANDLOCK_ACCESS_FS_EXECUTE
	fsWrite   = fsRead | unix.LANDLOCK_ACCESS_FS_WRITE_FILE | unix.LANDLOCK_ACCESS_FS_REMOVE_FILE | unix.LANDLOCK_ACCESS_FS_REMOVE_DIR | unix.LANDLOCK_ACCESS_FS_MAKE_REG | unix.LANDLOCK_ACCESS_FS_MAKE_DIR | unix.LANDLOCK_ACCESS_FS_REFER | unix.LANDLOCK_ACCESS_FS_TRUNCATE
	fsDevices = fsRead | unix.LANDLOCK_ACCESS_FS_WRITE_FILE | unix.LANDLOCK_ACCESS_FS_TRUNCATE
)

// fsHandled is every kind of access to files the fence decides about, for a kernel that
// speaks version abi: what is not allowed by a rule is refused. Later versions know more
// kinds; what a kernel does not know it cannot be asked to handle. (Device ioctls, known
// from version 5, are left alone: a GPU is driven through them, and which device files
// can be opened at all is already decided.)
func fsHandled(abi int) uint64 {
	h := uint64(unix.LANDLOCK_ACCESS_FS_EXECUTE | unix.LANDLOCK_ACCESS_FS_WRITE_FILE | unix.LANDLOCK_ACCESS_FS_READ_FILE | unix.LANDLOCK_ACCESS_FS_READ_DIR |
		unix.LANDLOCK_ACCESS_FS_REMOVE_DIR | unix.LANDLOCK_ACCESS_FS_REMOVE_FILE | unix.LANDLOCK_ACCESS_FS_MAKE_CHAR | unix.LANDLOCK_ACCESS_FS_MAKE_DIR |
		unix.LANDLOCK_ACCESS_FS_MAKE_REG | unix.LANDLOCK_ACCESS_FS_MAKE_SOCK | unix.LANDLOCK_ACCESS_FS_MAKE_FIFO | unix.LANDLOCK_ACCESS_FS_MAKE_BLOCK | unix.LANDLOCK_ACCESS_FS_MAKE_SYM)
	if abi >= 2 {
		h |= unix.LANDLOCK_ACCESS_FS_REFER
	}
	if abi >= 3 {
		h |= unix.LANDLOCK_ACCESS_FS_TRUNCATE
	}
	return h
}

// RunFenced is the first thing the server's program does. Started as a fence helper
// (fenceWord, the rules, "--", a program and its arguments) it confines itself and
// becomes that program; it does not return. Started as the server, it returns at once.
func RunFenced() {
	if len(os.Args) < 2 || os.Args[1] != fenceWord {
		return
	}
	sep := -1
	for i, a := range os.Args {
		if a == "--" {
			sep = i
			break
		}
	}
	if sep < 0 || sep+1 >= len(os.Args) {
		fenceFail("no program to run")
	}
	// When the machine runs out of memory, the kernel ends an ffmpeg first: never the
	// server it works for, nor anything else on the machine (a game server, by size alone,
	// would be the kernel's first pick). One's own score may always be raised. A system
	// without it is not stopped for it.
	_ = os.WriteFile("/proc/self/oom_score_adj", []byte(strconv.Itoa(OOMScore)), 0)
	// The fence is put on this thread, and the program this thread becomes keeps it.
	runtime.LockOSThread()
	if err := confine(os.Args[2:sep]); err != nil {
		fenceFail(err.Error())
	}
	prog := os.Args[sep+1]
	err := syscall.Exec(prog, os.Args[sep+1:], os.Environ())
	fenceFail(fmt.Sprintf("starting %s: %v", prog, err))
}

// OOMScore is what a fenced ffmpeg adds to its badness in the kernel's eyes (of -1000 to
// 1000; everything else here is at 0).
const OOMScore = 500

// fenceFail ends the helper: nothing runs outside a fence that was asked for.
func fenceFail(why string) {
	fmt.Fprintln(os.Stderr, "roxy fence: "+why)
	os.Exit(126)
}

// confine puts the rules in spec on the calling thread, for good.
func confine(spec []string) error {
	abi, err := landlockABI()
	if err != nil {
		return fmt.Errorf("no Landlock here: %w", err)
	}
	handled := fsHandled(abi)
	attr := unix.LandlockRulesetAttr{Handled_access_fs: handled}
	// These two say again, where the kernel can, what the system-call layer says on every
	// kernel (filterSyscalls): the fence does not rest on them.
	if abi >= 4 && layers.landlockNet {
		// No rule allows any: no TCP connection out, no port opened.
		attr.Handled_access_net = unix.LANDLOCK_ACCESS_NET_BIND_TCP | unix.LANDLOCK_ACCESS_NET_CONNECT_TCP
	}
	if abi >= 6 && layers.landlockScope {
		// No signal to, and no abstract socket of, anything outside the fence.
		attr.Scoped = unix.LANDLOCK_SCOPE_ABSTRACT_UNIX_SOCKET | unix.LANDLOCK_SCOPE_SIGNAL
	}
	// The size as this kernel knows the structure: a later field it has not heard of
	// must not be handed to it.
	size := unsafe.Offsetof(attr.Handled_access_net)
	if abi >= 4 {
		size = unsafe.Offsetof(attr.Scoped)
	}
	if abi >= 6 {
		size = unsafe.Offsetof(attr.Quiet_access_fs)
	}
	fd, _, errno := unix.Syscall(unix.SYS_LANDLOCK_CREATE_RULESET, uintptr(unsafe.Pointer(&attr)), size, 0)
	if errno != 0 {
		return fmt.Errorf("making the rules: %w", errno)
	}
	rules := int(fd)
	defer unix.Close(rules)
	for _, s := range spec {
		kind, path, ok := strings.Cut(s, "=")
		if !ok || path == "" {
			return fmt.Errorf("a rule that says nothing: %q", s)
		}
		var allow uint64
		switch kind {
		case "fsize":
			// The most one file may hold, for the helper and the program it becomes.
			n, err := strconv.ParseUint(path, 10, 64)
			if err != nil || n == 0 {
				return fmt.Errorf("a file size limit that says nothing: %q", s)
			}
			if err := unix.Setrlimit(unix.RLIMIT_FSIZE, &unix.Rlimit{Cur: n, Max: n}); err != nil {
				return fmt.Errorf("the file size limit: %w", err)
			}
			continue
		case "rx":
			allow = fsRun
		case "ro":
			allow = fsRead
		case "rw":
			allow = fsWrite
		case "dev":
			allow = fsDevices
		default:
			return fmt.Errorf("a rule of no known kind: %q", s)
		}
		if err := allowBeneath(rules, path, allow&handled); err != nil {
			return err
		}
	}
	if err := unix.Prctl(unix.PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0); err != nil {
		return fmt.Errorf("no_new_privs: %w", err)
	}
	if layers.files {
		if _, _, errno := unix.Syscall(unix.SYS_LANDLOCK_RESTRICT_SELF, uintptr(rules), 0, 0); errno != 0 {
			return fmt.Errorf("putting the rules on: %w", errno)
		}
	}
	// The second layer: what no version of the first one is needed for.
	if layers.syscalls && syscallLayer() {
		if err := filterSyscalls(); err != nil {
			return fmt.Errorf("the system-call filter: %w", err)
		}
	}
	return nil
}

// layers says which parts of the fence are put on. All of them; a test takes one off to
// see that another holds without it.
var layers = struct{ files, landlockNet, landlockScope, syscalls bool }{true, true, true, true}

// allowBeneath adds "this much is allowed at path and below". A path that is not there
// (a system folder this system does not have, a media folder whose drive is away) allows
// nothing, which is no error; a single file gets the kinds of access a file can have.
func allowBeneath(rules int, path string, allow uint64) error {
	fd, err := unix.Open(path, unix.O_PATH|unix.O_CLOEXEC, 0)
	if err != nil {
		if err == unix.ENOENT || err == unix.ENOTDIR || err == unix.EACCES || err == unix.ELOOP {
			return nil
		}
		return fmt.Errorf("opening %s: %w", path, err)
	}
	defer unix.Close(fd)
	var st unix.Stat_t
	if err := unix.Fstat(fd, &st); err == nil && st.Mode&unix.S_IFMT != unix.S_IFDIR {
		allow &= unix.LANDLOCK_ACCESS_FS_EXECUTE | unix.LANDLOCK_ACCESS_FS_READ_FILE | unix.LANDLOCK_ACCESS_FS_WRITE_FILE | unix.LANDLOCK_ACCESS_FS_TRUNCATE
	}
	if allow == 0 {
		return nil
	}
	rule := unix.LandlockPathBeneathAttr{Allowed_access: allow, Parent_fd: int32(fd)}
	if _, _, errno := unix.Syscall6(unix.SYS_LANDLOCK_ADD_RULE, uintptr(rules), unix.LANDLOCK_RULE_PATH_BENEATH, uintptr(unsafe.Pointer(&rule)), 0, 0, 0); errno != 0 {
		return fmt.Errorf("allowing %s: %w", path, errno)
	}
	return nil
}
