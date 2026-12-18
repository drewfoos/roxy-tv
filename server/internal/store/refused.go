package store

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"sort"
	"strings"
	"sync"
	"time"

	sqlite3 "modernc.org/sqlite/lib"
)

// A refused upgrade is remembered.
//
// A start whose migration fails on the database's data puts the database back and is
// refused (premigrate.go). Under a restart policy the same build starts again, a minute
// later at the most, copies the database again, fails the same migration again and puts
// the copy back again: some 300 MB written a start for as long as nobody looks (seen:
// twelve starts in three minutes; on the order of 400 GB a day), and nothing new learnt.
//
// So a refusal of a migration's own (what its statements met in the data, not a full
// disk, a lock or an I/O error, which change by themselves) is written beside the
// database ("<file>.refused"): the build, the migration, the reason, and the database's
// file as it was left. A later start of the same build on the same database is refused
// at once with that reason, before anything is opened, copied or written. Another build
// (its migrations or its program changed), or the database changed (a restore, the
// older build run on it), is tried again, and the note goes; so does removing the note.

// refusedMark is the name of the note of a refused upgrade.
const refusedMark = ".refused"

// ErrMigration: a migration failed, or a start was refused for one that did.
var ErrMigration = errors.New("a migration failed")

// ErrRefusedBefore: this build's upgrade of this database was refused before, and
// neither has changed since; nothing was done at this start.
var ErrRefusedBefore = errors.New("this build's upgrade of this database was refused before")

// migrationError is a migration's own statements failing.
type migrationError struct {
	name string
	err  error
}

func (e *migrationError) Error() string        { return "migration " + e.name + ": " + e.err.Error() }
func (e *migrationError) Unwrap() error        { return e.err }
func (e *migrationError) Is(target error) bool { return target == ErrMigration }

// refusedNote is what the note of a refused upgrade says.
type refusedNote struct {
	Build     string    `json:"build"`     // the build's mark (buildMark)
	Migration string    `json:"migration"` // the migration that failed
	Reason    string    `json:"reason"`    // the refusal, as it was given
	Database  fileState `json:"database"`  // the database's file as that start left it
	At        string    `json:"at"`
}

// fileState is what tells a database's file from itself changed: its size and time, and
// whether a log lies beside it.
type fileState struct {
	Size    int64 `json:"size"`
	ModTime int64 `json:"mtime"`
	Log     int64 `json:"log"`
}

func stateOf(path string) fileState {
	st := fileState{Log: sizeOfFile(path + "-wal")}
	if info, err := os.Stat(path); err == nil {
		st.Size, st.ModTime = info.Size(), info.ModTime().UnixNano()
	}
	return st
}

// buildMark tells one build from another: its migrations (up to last, "" for all),
// every byte of them, and its program's file. (A build with the same migrations and
// other code can fail otherwise, or not at all.)
func buildMark(last string) string {
	h := sha256.New()
	if entries, err := fs.ReadDir(migrations, "migrations"); err == nil {
		names := make([]string, 0, len(entries))
		for _, e := range entries {
			if last == "" || e.Name() <= last {
				names = append(names, e.Name())
			}
		}
		sort.Strings(names)
		for _, name := range names {
			body, _ := fs.ReadFile(migrations, "migrations/"+name)
			fmt.Fprintf(h, "%s\x00%d\x00", name, len(body))
			h.Write(body)
		}
	}
	h.Write([]byte(programMark()))
	return hex.EncodeToString(h.Sum(nil))[:32]
}

// programMark is the program's own file, by its contents.
var programMark = sync.OnceValue(func() string {
	self, err := os.Executable()
	if err != nil {
		return ""
	}
	f, err := os.Open(self)
	if err != nil {
		return ""
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return ""
	}
	return hex.EncodeToString(h.Sum(nil))
})

// refusedBefore answers a start with the refusal it was given before, when the build and
// the database are the ones refused then; otherwise the note (if there is one) goes.
func refusedBefore(path, last string) error {
	body, err := os.ReadFile(path + refusedMark)
	if err != nil {
		return nil
	}
	var note refusedNote
	if json.Unmarshal(body, &note) == nil && note.Build == buildMark(last) && note.Database == stateOf(path) {
		return fmt.Errorf("%w (%s, at %s), and neither the build nor the database has changed since: it is not tried again, and the database is not copied again. "+
			"The database is as it was before that start: run the build from before on it, or a build whose migration is put right. To try this one again anyway, remove %s. "+
			"What it was refused with: %s: %w", ErrRefusedBefore, note.Migration, note.At, path+refusedMark, note.Reason, ErrMigration)
	}
	forget(path + refusedMark)
	return nil
}

// rememberRefusal writes the note of a refused upgrade when the refusal is one the same
// build would meet again on the same database: a migration's own statements failed, and
// the database is as it was before the start (put back, or nothing of it applied).
func (s *Store) rememberRefusal(err error, last string) {
	var failed *migrationError
	if s.up == nil || s.up.back == "" || !s.up.whole || !errors.As(err, &failed) || passing(failed.err) {
		return
	}
	reason := OneLine(err.Error(), 2000)
	note, jerr := json.Marshal(refusedNote{Build: buildMark(last), Migration: failed.name, Reason: reason, Database: stateOf(s.path), At: time.Now().UTC().Format(time.RFC3339)})
	if jerr != nil {
		return
	}
	if werr := writeWhole(s.path+refusedMark, note); werr != nil {
		forget(s.path + refusedMark + ".part")
	}
}

// passing: what SQLite answered can change by itself (the disk, a lock, memory, a file
// that could not be opened), so a refusal for it is not one to remember.
func passing(err error) bool {
	switch sqliteCode(err) {
	case 0, sqlite3.SQLITE_PERM, sqlite3.SQLITE_ABORT, sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED, sqlite3.SQLITE_NOMEM,
		sqlite3.SQLITE_READONLY, sqlite3.SQLITE_INTERRUPT, sqlite3.SQLITE_IOERR, sqlite3.SQLITE_FULL,
		sqlite3.SQLITE_CANTOPEN, sqlite3.SQLITE_PROTOCOL, sqlite3.SQLITE_NOLFS, sqlite3.SQLITE_AUTH:
		return true
	}
	return strings.Contains(err.Error(), "no space left")
}
