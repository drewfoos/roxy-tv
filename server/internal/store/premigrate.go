package store

import (
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

// A copy before migrating, and the way back (docs/DATABASE.md, stage 8).
//
// A migration is a transaction of its own: one that fails leaves nothing of itself. But
// an upgrade is often several, and the ones before the one that failed are in: the
// database is then neither what the old build left nor what the new one wants. And a
// migration can go through and be wrong.
//
// So a start that finds migrations to apply to a database that holds something copies
// the database's file first (beside it, "<file>.before-<number of the first migration>"),
// then migrates. If any migration fails the copy is put back, and the start is refused
// with the reason: the database is exactly what it was before this start, and the build
// that ran on it yesterday runs on it today. The last two copies are kept.
//
// The copy is the file, byte for byte, taken with the write-ahead log emptied into it
// and the database held for writing, so that the file alone is all of the database.
// (Not VACUUM INTO: that writes the database out anew, and "exactly what it was" is the
// point here.)
//
// It is never put back over a log that could not be removed: SQLite would read that
// log's pages into the copy, which is how a database is broken. Then nothing is touched
// and the error says where the copy is.
//
// A copy that cannot be made (no room, a folder that cannot be written) does not stop
// the start: the migrations run without one, as they always did, and the log says so.

// copiesKept is how many copies made before a migration stay beside the database.
const copiesKept = 2

// beforeMark is what a copy's name holds after the database's own.
const beforeMark = ".before-"

// (Variables for the tests' sake only: what stands between a copy and the disk.)
var (
	removeFile = os.Remove
	copyWhole  = copyFileSynced
)

// copyNameFor is where the copy made before the migration named first goes:
// "0061_x.sql" gives "<path>.before-0061".
func copyNameFor(path, first string) string {
	number, _, _ := strings.Cut(first, "_")
	return path + beforeMark + number
}

// copyBeforeMigrating copies the database's file as it stands, before the migration
// named first is applied, and answers where the copy is.
func (s *Store) copyBeforeMigrating(ctx context.Context, first string) (string, error) {
	// The log into the file, and the log's file cut to nothing.
	var busy, log, moved int64
	if err := queryRowSQL(ctx, s.db, `PRAGMA wal_checkpoint(TRUNCATE)`).Scan(&busy, &log, &moved); err != nil {
		return "", err
	}
	if busy != 0 {
		return "", errors.New("the write-ahead log could not be emptied (something else has the database open)")
	}
	// Held for writing while it is copied: nothing can be added to it meanwhile, by this
	// program or another.
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	if size := sizeOfFile(s.path + "-wal"); size != 0 {
		return "", fmt.Errorf("the write-ahead log holds %d bytes again: the file alone is not all of the database", size)
	}
	to := copyNameFor(s.path, first)
	if err := copyWhole(s.path, to); err != nil {
		return "", err
	}
	return to, nil
}

// copyFileSynced copies from to to: written beside it under another name, put on the
// disk, and only then given its name, so a copy that has its name is a whole one.
func copyFileSynced(from, to string) (err error) {
	in, err := os.Open(from)
	if err != nil {
		return err
	}
	defer in.Close()
	part := to + ".part"
	out, err := os.OpenFile(part, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	defer func() {
		if err != nil {
			out.Close()
			os.Remove(part)
		}
	}()
	if _, err = io.Copy(out, in); err != nil {
		return err
	}
	if err = out.Sync(); err != nil {
		return err
	}
	if err = out.Close(); err != nil {
		return err
	}
	if err = os.Rename(part, to); err != nil {
		return err
	}
	syncDir(filepath.Dir(to))
	return nil
}

// syncDir puts a folder's list of names on the disk (a rename is only as safe as that).
// Where a folder cannot be opened or synced nothing is lost by not doing it.
func syncDir(dir string) {
	if d, err := os.Open(dir); err == nil {
		d.Sync()
		d.Close()
	}
}

// putBack makes the database at path what the copy holds again. The database must be
// closed. The copy stays where it is.
func putBack(path, copied string) error {
	// The log first, and nothing else if it will not go: over a log that is still there
	// SQLite would lay that log's pages on the copy.
	for _, name := range []string{path + "-wal", path + "-shm"} {
		if err := removeFile(name); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return fmt.Errorf("the write-ahead log could not be removed, so nothing was put back over it: %w", err)
		}
	}
	if err := copyWhole(copied, path); err != nil {
		return err
	}
	return nil
}

// forgetOldCopies removes all but the newest copiesKept copies made before migrations.
func forgetOldCopies(path string) {
	names, err := filepath.Glob(path + beforeMark + "*")
	if err != nil {
		return
	}
	type copyOf struct {
		name string
		at   int64
	}
	var copies []copyOf
	for _, name := range names {
		// (A copy's own name only: not one half written, not a log beside one that was
		// opened to be looked at.)
		rest := strings.TrimPrefix(name, path+beforeMark)
		if rest == "" || strings.ContainsAny(rest, ".-") {
			continue
		}
		if info, err := os.Stat(name); err == nil && info.Mode().IsRegular() {
			copies = append(copies, copyOf{name, info.ModTime().UnixNano()})
		}
	}
	sort.Slice(copies, func(i, j int) bool {
		if copies[i].at != copies[j].at {
			return copies[i].at > copies[j].at
		}
		return copies[i].name > copies[j].name
	})
	for i, c := range copies {
		if i < copiesKept {
			continue
		}
		if err := removeFile(c.name); err != nil {
			slog.Warn("store: an old copy made before a migration could not be removed", "copy", c.name, "err", err)
			continue
		}
		// (And the log an owner's look at it left beside it, if one did.)
		for _, log := range []string{c.name + "-wal", c.name + "-shm"} {
			if err := removeFile(log); err != nil && !errors.Is(err, fs.ErrNotExist) {
				slog.Warn("store: the log beside an old copy could not be removed", "file", log, "err", err)
			}
		}
	}
}
