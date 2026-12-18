package store

import (
	"errors"
	"fmt"
	"path/filepath"
	"syscall"

	"modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"
)

// sqliteCode is the primary result code of the SQLite error an error holds (0: none).
func sqliteCode(err error) int {
	var e *sqlite.Error
	if errors.As(err, &e) {
		return e.Code() & 0xff
	}
	return 0
}

// Unreadable: what SQLite answered says the file is no database it can read, damaged
// or not a database at all.
func Unreadable(err error) bool {
	c := sqliteCode(err)
	return c == sqlite3.SQLITE_CORRUPT || c == sqlite3.SQLITE_NOTADB
}

// ErrDiskFull: what failed, failed for want of room on the database's disk.
var ErrDiskFull = errors.New("the data disk is full")

// nearlyFull is how little room on the database's disk makes an error of the disk's
// one of a full disk.
const nearlyFull = 64 << 20

// diskTrouble names a full disk where SQLite's error does not: it answers "database or
// disk is full" only for its own writes, and for its log's index, which a start makes
// before anything else, "disk I/O error (4874)" (the index could not grow). The owner
// was told of an I/O error and went looking for a failing disk.
func diskTrouble(path string, err error) error {
	if err == nil || errors.Is(err, ErrDiskFull) {
		return err
	}
	switch sqliteCode(err) {
	case sqlite3.SQLITE_FULL, sqlite3.SQLITE_IOERR, sqlite3.SQLITE_CANTOPEN:
	default:
		if !errors.Is(err, syscall.ENOSPC) {
			return err
		}
	}
	dir := filepath.Dir(path)
	if free, known := freeSpace(dir); known && free < nearlyFull {
		return fmt.Errorf("%w (%d MB free in %s): %w", ErrDiskFull, free>>20, dir, err)
	}
	return err
}
