package store

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"time"
)

// Putting a database back (roxy restore, cmd/roxy/restore.go).
//
// A restore was a hand step: stop the server, copy the backup's roxy.db over the
// database, "delete -wal/-shm", start. A log left beside the file (the server stopped
// hard, killed, restarting) and not deleted is the replaced database's, and SQLite lays
// it over whatever file has the database's name at the next open: the restore was
// undone without a word (the writes after the backup were all back), or, when the log
// had been emptied into the old file in between, the database was malformed and the
// server started on it. Nothing told the owner.
//
// PutInPlace does the swap the way the store's own put-back does: the old database's
// log is folded into the old file by SQLite itself, which does so only when nothing
// else has the database open (so a restore under a running program is refused), the
// old file is moved aside whole under a name of its own, and the new one is moved into
// its place, with no log beside it.

// replacedMark is what the name of a database a restore replaced holds after the
// database's own, before the time of the restore.
const replacedMark = ".replaced-"

// Restored is what PutInPlace did.
type Restored struct {
	// Replaced is where the database that was in place is kept ("": there was none).
	Replaced string
	// LogBeside: the replaced database's log could not be folded into it (it is
	// damaged, or the disk is full), and lies beside it under the same new name.
	LogBeside bool
	// LogAlone: a log stood beside no database, and was moved aside on its own.
	LogAlone string
	// Notes is the server's notes of the replaced database (an upgrade under way, a
	// refused one) that were taken away: they were not of the database put back.
	Notes []string
}

// PutInPlace makes the database file at from the database at path. from must be a
// whole database standing alone (no log beside it) in path's folder; it is moved, not
// copied. The database must not be open, here or anywhere: when anything else has it
// open nothing is changed and the answer says so.
func PutInPlace(path, from string) (Restored, error) {
	var done Restored
	if filepath.Dir(from) != filepath.Dir(path) {
		return done, fmt.Errorf("%s is not in the database's folder", from)
	}
	if !standsAlone(from) {
		return done, fmt.Errorf("a write-ahead log lies beside %s: the file alone is not all of that database", from)
	}
	if sizeOfFile(from) == 0 {
		return done, fmt.Errorf("%s is empty", from)
	}
	aside := path + replacedMark + time.Now().UTC().Format("20060102-150405")
	for n := 2; exists(aside); n++ {
		aside = path + replacedMark + time.Now().UTC().Format("20060102-150405") + fmt.Sprintf("-%d", n)
	}
	if info, err := os.Lstat(path); err == nil {
		if !info.Mode().IsRegular() {
			return done, fmt.Errorf("%s is not a file", path)
		}
		// The old log into the old file, by SQLite, which refuses while anything has it open.
		if err := retireLog(path); err != nil {
			if errors.Is(err, errInUse) {
				return done, fmt.Errorf("nothing was changed: %w", err)
			}
			// (A log that cannot be folded in, the file damaged or the disk full: it goes
			// aside with its database, under the same name, so they are still a pair.)
			done.LogBeside = true
		}
		if err := os.Rename(path, aside); err != nil {
			return done, fmt.Errorf("nothing was changed: the database in place could not be moved aside: %w", err)
		}
		done.Replaced = aside
		if done.LogBeside {
			for _, end := range []string{"-wal", "-shm"} {
				if err := os.Rename(path+end, aside+end); err != nil && !errors.Is(err, fs.ErrNotExist) {
					// (Put back as it was: a log of the old database must not lie beside the new one.)
					os.Rename(aside, path)
					return Restored{}, fmt.Errorf("nothing was changed: the log of the database in place could not be moved aside with it: %w", err)
				}
			}
		}
	} else if !errors.Is(err, fs.ErrNotExist) {
		return done, err
	} else if exists(path + "-wal") {
		// A log of a database that is not there: it would be laid over the one put back.
		if err := os.Rename(path+"-wal", aside+"-wal"); err != nil {
			return done, fmt.Errorf("nothing was changed: a log that lies beside no database could not be moved aside: %w", err)
		}
		done.LogAlone = aside + "-wal"
	}
	forget(path + "-shm")
	if exists(path+"-wal") || exists(path+"-shm") {
		return done, fmt.Errorf("a log still lies beside %s: nothing was put in its place", path)
	}
	if err := os.Rename(from, path); err != nil {
		return done, fmt.Errorf("the database could not be put in place (the one it replaces is at %s): %w", done.Replaced, err)
	}
	if err := syncFolder(filepath.Dir(path)); err != nil {
		return done, err
	}
	// The server's notes of the database that was replaced.
	for _, note := range []string{upgradingMark, resumingMark, refusedMark} {
		if exists(path + note) {
			forget(path + note)
			done.Notes = append(done.Notes, filepath.Base(path+note))
		}
	}
	return done, nil
}

func exists(name string) bool {
	_, err := os.Lstat(name)
	return err == nil
}
