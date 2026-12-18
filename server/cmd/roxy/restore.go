package main

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/store"
)

// roxy restore <backup archive | database file> [--anyway]
//
// Puts a backup in the database's place (docs/DATABASE.md, "Putting a backup back"):
// the roxy.db inside a backup archive (.tar.gz, .tgz), or a database file (a copy the
// server made before an upgrade, a file taken out of a backup by hand).
//
//  1. Refused while a Roxy server, scan or migration holds the data folder
//     (store/held.go): stop the server first.
//  2. The database to put back is written into the data folder under a name of its
//     own (it is moved into place, so the room for it is checked first), and the
//     doctor looks at it, every page. Something wrong with it and nothing is put back,
//     unless --anyway says to.
//  3. The database in place goes aside whole under "roxy.db.replaced-<time>", its
//     write-ahead log folded into it by SQLite, which does that only when nothing else
//     has it open (a restore under a program that has it open is refused, nothing
//     changed). That log, left beside the file put back, is what undid a restore made
//     by hand, or damaged the database. Then the backup takes its place, with no log
//     beside it.
//  4. The doctor looks at the database in place, and the command says what it did.
//
// The server's notes of the database replaced (an upgrade under way, one refused) go;
// the copies it made before upgrades stay. A database of an older build is brought up
// to date by the server's next start (with a copy first, as any upgrade).

const restoreUsage = "usage: roxy restore <backup archive (.tar.gz) or database file> [--anyway]"

func restore(cfg *config.Config, args []string, out io.Writer) error {
	from, anyway := "", false
	for _, a := range args {
		switch {
		case a == "--anyway":
			anyway = true
		case strings.HasPrefix(a, "-") || from != "":
			return errors.New(restoreUsage)
		default:
			from = a
		}
	}
	if from == "" {
		return errors.New(restoreUsage)
	}
	path := cfg.DBPath()
	release, err := holdData(cfg, "restore")
	if err != nil {
		return fmt.Errorf("nothing was put back: %w", err)
	}
	defer release()

	// The database to put back, beside the database, whole and on the disk.
	incoming := path + ".restoring"
	if err := os.Remove(incoming); err != nil && !os.IsNotExist(err) {
		return err
	}
	defer os.Remove(incoming) // (gone once it is in place; left of a refused restore otherwise)
	title := from
	if isArchive(from) {
		if err := databaseOutOf(from, incoming); err != nil {
			return fmt.Errorf("nothing was put back: %s: %w", from, err)
		}
		title = from + " (the roxy.db inside it)"
	} else if err := copyIn(from, path, incoming); err != nil {
		return fmt.Errorf("nothing was put back: %w", err)
	}

	fmt.Fprintln(out, "The database to put back:")
	ok, err := examine(title, incoming, isArchive(from), false, out)
	if err != nil {
		return fmt.Errorf("nothing was put back: %w", err)
	}
	if !ok && !anyway {
		return errors.New("nothing was put back: the database to put back has something wrong (above). To put it back all the same, add --anyway")
	}

	done, err := store.PutInPlace(path, incoming)
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "\nPut back as %s.\n", path)
	switch {
	case done.Replaced != "" && done.LogBeside:
		fmt.Fprintf(out, "The database it replaced is kept at %s, with its write-ahead log beside it under the same name (it could not be folded into it).\n", done.Replaced)
	case done.Replaced != "":
		fmt.Fprintf(out, "The database it replaced is kept at %s, its write-ahead log folded into it.\n", done.Replaced)
	default:
		fmt.Fprintln(out, "There was no database in its place.")
	}
	if done.LogAlone != "" {
		fmt.Fprintf(out, "A write-ahead log lay beside no database there; it was moved aside to %s.\n", done.LogAlone)
	}
	if len(done.Notes) > 0 {
		fmt.Fprintf(out, "The server's notes of the database replaced were taken away: %s.\n", strings.Join(done.Notes, ", "))
	}

	fmt.Fprintln(out, "\nThe database in place now:")
	ok, err = examine(path, path, false, true, out)
	if err != nil {
		return err
	}
	if !ok {
		return fmt.Errorf("the database was put back and has something wrong (above): %w", errUnwell)
	}
	if done.Replaced != "" {
		fmt.Fprintf(out, "\nStart the server. Delete %s once the restore has held.\n", done.Replaced)
	} else {
		fmt.Fprintln(out, "\nStart the server.")
	}
	return nil
}

// copyIn copies a database file to the file to, beside the database at path: whole and
// put on the disk. A file with a write-ahead log beside it is not all of its database,
// and is refused, as is the database itself.
func copyIn(from, path, to string) error {
	in, err := os.Open(from)
	if err != nil {
		return err
	}
	defer in.Close()
	info, err := in.Stat()
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() == 0 {
		return fmt.Errorf("%s is not a database file (empty, or not a file)", from)
	}
	if now, err := os.Stat(path); err == nil && os.SameFile(info, now) {
		return fmt.Errorf("%s is the database in place itself", from)
	}
	if log, err := os.Stat(from + "-wal"); err == nil && log.Size() > 0 {
		return fmt.Errorf("a write-ahead log lies beside %s: the file alone is not all of that database. Open it once with the program that wrote it (it folds its log in when it closes), or give a copy that stands alone", from)
	}
	dir := filepath.Dir(to)
	if free, known := roomIn(dir); known && info.Size() > free {
		return fmt.Errorf("%s is %d MB, and the data folder (%s) has room for %d MB", from, info.Size()>>20, dir, free>>20)
	}
	return writeNew(to, in, info.Size())
}
