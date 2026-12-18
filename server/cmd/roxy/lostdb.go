package main

import (
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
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
func databaseNotLost(path string) error {
	if _, err := os.Stat(path); !errors.Is(err, fs.ErrNotExist) {
		return nil // there (or what is wrong with it is for the opening to say)
	}
	dir, base := filepath.Split(path)
	if dir == "" {
		dir = "."
	}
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
	if len(copies) == 0 {
		return nil
	}
	return fmt.Errorf("there is no %s in %s, but a database stood there: the server copied it before upgrading it (%s). "+
		"Put the database back (from a backup, or one of those copies, as %s); to start a new server in this folder on purpose, move the copies away",
		base, dir, strings.Join(copies, ", "), base)
}
