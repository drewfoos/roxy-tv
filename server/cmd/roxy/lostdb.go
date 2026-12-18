package main

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/roxy-media/roxy/server/internal/store"
)

// databaseNotLost refuses to start a server anew where its database went missing.
//
// A start with no database makes a new, empty one: right for a new server, and wrong for
// one whose database was deleted, misnamed or not put back (a restore done half-way, a
// data folder mounted from the wrong place): the library's state is not there, the setup
// is open again, and the next backups are of the empty one. The sign that a database
// stood here is a copy the server made of it before an upgrade ("roxy.db.before-0061":
// made only of a database that held something, store/premigrate.go). Then the start is
// refused, with the way out: put the database back, or move the copies away to start a
// new server here on purpose.
//
// A file that is there and holds no database Roxy made is as good as missing: one of 0
// bytes (a copy onto a full disk, "> roxy.db", a restore cut short), which SQLite takes
// for a new database, and one with no record of migrations. One SQLite cannot read at
// all is refused by the opening anyway; with the copies beside it the refusal says where
// they are and what to look at it with.
func databaseNotLost(path string) error {
	dir, base := filepath.Split(path)
	if dir == "" {
		dir = "."
	}
	what := ""
	info, err := os.Stat(path)
	switch {
	case errors.Is(err, fs.ErrNotExist):
		what = fmt.Sprintf("there is no %s in %s", base, dir)
	case err != nil || !info.Mode().IsRegular():
		return nil // (what is wrong with it is for the opening to say)
	case info.Size() == 0:
		what = fmt.Sprintf("%s in %s is empty (0 bytes)", base, dir)
	}
	copies := copiesBeside(dir, base)
	if len(copies) == 0 {
		return nil // a new server
	}
	if what == "" {
		n, err := store.MigrationHistory(path)
		switch {
		case err != nil && store.Unreadable(err):
			return fmt.Errorf("%s cannot be read as a database (%v), and the server's copies of its database are beside it (%s). "+
				"Look at it with `roxy doctor`; put a backup back with `roxy restore <archive>` (or one of those copies)",
				path, err, strings.Join(copies, ", "))
		case err != nil:
			return nil // (for the opening to say)
		case n == 0:
			what = fmt.Sprintf("%s in %s holds no database Roxy made (no migration was ever applied to it)", base, dir)
		default:
			return nil
		}
	}
	return fmt.Errorf("%s, but a database stood there: the server copied it before upgrading it (%s). "+
		"Put the database back (from a backup with `roxy restore <archive>`, or one of those copies); to start a new server in this folder on purpose, move the copies away",
		what, strings.Join(copies, ", "))
}

// copiesBeside is the names of the copies the server made of its database before
// upgrades, in its folder.
func copiesBeside(dir, base string) []string {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil // (no folder yet: a new server)
	}
	var copies []string
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), base+".before-") && e.Type().IsRegular() {
			copies = append(copies, e.Name())
		}
	}
	return copies
}
