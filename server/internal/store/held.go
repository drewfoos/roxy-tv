package store

import (
	"errors"
	"fmt"
	"os"
	"strings"
	"time"
)

// One server to a data folder.
//
// Two servers on one database both ran: both scanned, both converted, both wrote, and
// what each keeps in memory (who a token is for, the turn-taking of additions, when the
// statistics were gathered) was its own and wrong for the other. SQLite kept the file
// whole, and nothing else held the folder.
//
// So what changes the database as its owner (the server, a scan, a migration, a restore)
// holds a lock beside it for as long as it runs: "<database>.lock", taken with flock,
// which the system lets go of when the process ends however it ends (a kill -9, a power
// cut): a lock is never left behind to refuse the next start. The file stays; what is
// written in it says who holds it, for the refusal to name. A look (the doctor) and a
// password reset, which are made while a server runs, take nothing.

// lockMark is what the lock's name holds after the database's own.
const lockMark = ".lock"

// ErrHeld is the refusal of a lock another process holds.
var ErrHeld = errors.New("another Roxy has this database")

// HoldDatabase takes the lock of the database at path for as long as the program does
// what it was started for (what: "roxy serve", "roxy restore"); release lets it go. It
// is refused, with who holds it, when another process does.
func HoldDatabase(path, what string) (release func(), err error) {
	f, err := os.OpenFile(path+lockMark, os.O_RDWR|os.O_CREATE, 0o600)
	if err != nil {
		return nil, fmt.Errorf("the lock beside the database could not be made: %w", err)
	}
	if held, err := lockFile(f); err != nil || held {
		f.Close()
		if err != nil {
			return nil, fmt.Errorf("the lock beside the database could not be taken: %w", err)
		}
		return nil, fmt.Errorf("%w: %s. Stop it first (a second server on one database does everything twice, and each keeps what the other changes wrong)", ErrHeld, holderOf(path))
	}
	host, _ := os.Hostname()
	// (Who holds it, for a refusal to name: written after it was taken, so it is the holder's.)
	if err := f.Truncate(0); err == nil {
		fmt.Fprintf(f, "process %d on %s, %s, since %s\n", os.Getpid(), host, what, time.Now().UTC().Format(time.RFC3339))
	}
	return func() {
		unlockFile(f)
		f.Close()
	}, nil
}

// DatabaseHeldBy says whether a process holds the lock of the database at path, and who.
// It makes nothing and takes nothing: the lock is looked at, if there is one.
func DatabaseHeldBy(path string) (who string, held bool) {
	f, err := os.Open(path + lockMark)
	if err != nil {
		return "", false
	}
	defer f.Close()
	if !lockedByAnother(f) {
		return "", false
	}
	return holderOf(path), true
}

// holderOf is what the lock's file says of who holds it.
func holderOf(path string) string {
	body, err := os.ReadFile(path + lockMark)
	who := strings.TrimSpace(string(body))
	if err != nil || who == "" || len(who) > 300 {
		return "another process holds it"
	}
	return "it is held by " + who
}
