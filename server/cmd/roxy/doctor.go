package main

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/roxy-media/roxy/server/internal/store"
)

// roxy doctor [file]
//
// A look at a database's health without the server: the server's own (no argument), a
// copy of one, or a backup archive (.tar.gz, .tgz: the roxy.db inside it is looked at).
// The Database page of a running server asks the same questions; this is for when
// there is no running server to ask: one that will not start, a backup before it is put
// back, the copy a failed upgrade left behind.
//
// It opens the database for reading only and changes nothing: nothing is migrated,
// nothing written, and a file that stands alone gets no log beside it. A database the
// server has open can be looked at while the server runs.
//
// It ends with status 1 when something is wrong, 0 when nothing is.

// errUnwell: the doctor found something wrong (and has said what).
var errUnwell = errors.New("the database has something wrong")

// errNoRoom: a database could not be unpacked for want of room.
var errNoRoom = errors.New("no room")

func doctor(defaultPath string, args []string, out io.Writer) error {
	path, archive := defaultPath, false
	if len(args) > 1 {
		return errors.New("usage: roxy doctor [database file or backup archive]")
	}
	if len(args) == 1 {
		path = args[0]
	}
	title := path
	if isArchive(path) {
		dir, err := os.MkdirTemp("", "roxy-doctor")
		if err != nil {
			return err
		}
		defer os.RemoveAll(dir)
		inside := filepath.Join(dir, "roxy.db")
		if err := databaseOutOf(path, inside); err != nil {
			hint := ""
			if errors.Is(err, errNoRoom) {
				hint = ": set TMPDIR to a folder with more"
			}
			fmt.Fprintf(out, "%s\n  WRONG  %v%s\n", path, err, hint)
			return errUnwell
		}
		title, path, archive = path+" (the roxy.db inside it)", inside, true
	}
	ok, err := examine(title, path, archive, !archive, out)
	if err != nil {
		return err
	}
	if !ok {
		return errUnwell
	}
	return nil
}

// isArchive: the name is a backup archive's (.tar.gz, .tgz).
func isArchive(path string) bool {
	lower := strings.ToLower(path)
	return strings.HasSuffix(lower, ".tar.gz") || strings.HasSuffix(lower, ".tgz")
}

// examine says what a look at the database at path finds, under title (every page and
// every index), and whether nothing is wrong. archive: the file was unpacked from a
// backup archive (nothing else of it was looked at). withLog: the file is where it
// belongs, and the log beside it is looked at too.
func examine(title, path string, archive, withLog bool, out io.Writer) (ok bool, err error) {
	fmt.Fprintln(out, title)
	// The log beside it, read before anything opens the database (store/logbeside.go):
	// when no Roxy holds the database it is what the next open lays over the file.
	var log store.LogLook
	held := false
	if withLog {
		if log, err = store.LogBeside(path); err != nil {
			log = store.LogLook{}
		}
		_, held = store.DatabaseHeldBy(path)
	}
	st, err := store.OpenToExamine(path)
	if err != nil {
		fmt.Fprintf(out, "  WRONG  it cannot be opened as a database: %v\n", err)
		return false, nil
	}
	defer st.Close()
	found, err := st.Examine(context.Background(), true)
	if err != nil {
		return false, err
	}
	checks := found.Checks
	if log.NotItsOwn != "" && !held {
		checks = append(checks, store.Check{Name: "The log beside it", Detail: fmt.Sprintf(
			"it is not this database's: %s. The next open lays it over the file, and the checks above read it so: move it away (or put the database back with `roxy restore`, which does)", log.NotItsOwn)})
	}
	wrong, skipped := 0, 0
	for _, c := range checks {
		state := "fine "
		switch {
		case !c.OK:
			state = "WRONG"
			wrong++
		case c.Skipped:
			state = "  -  "
			skipped++
		}
		fmt.Fprintf(out, "  %s  %-30s %s\n", state, c.Name, c.Detail)
	}
	// What this look could not say is said beside what it found: a database of another
	// build, a check that could not be made here, the rest of an archive, a log beside it.
	switch found.Build {
	case "older":
		fmt.Fprintln(out, "This database is of an older build than this program: the server brings it up to date at its next start, and its schema was not compared.")
	case "newer":
		fmt.Fprintln(out, "This database was migrated by a newer build than this program: only what this program knows of was looked at.")
	}
	if archive {
		fmt.Fprintln(out, "Only the database in the archive was looked at, not the other files in it.")
	}
	if log.Frames > 0 && log.NotItsOwn == "" && !held {
		fmt.Fprintf(out, "A write-ahead log of %s lies beside the database, and no Roxy has it open: the server was stopped without closing it "+
			"(a kill, a crash, a power cut), or the file was put in place without its log being taken away. The checks above read the file with the log laid over it, "+
			"as the next open does. If the file was just put back from a backup or a copy, the log is the replaced database's, and the next start undoes the "+
			"restore with it (or damages the database): put it back with `roxy restore` instead. If the server was only stopped hard, the log holds its last writes and is its own.\n",
			sizeOf(log.Bytes))
	}
	if wrong > 0 {
		fmt.Fprintf(out, "%d of %d wrong (looked at in %v).\n", wrong, len(checks), found.Took.Round(1e6))
		return false, nil
	}
	if skipped > 0 {
		fmt.Fprintf(out, "Nothing is wrong in what was looked at (in %v); %d of %d could not be looked at here, marked \"-\" above.\n", found.Took.Round(1e6), skipped, len(checks))
		return true, nil
	}
	fmt.Fprintf(out, "Nothing is wrong (looked at in %v).\n", found.Took.Round(1e6))
	return true, nil
}

// sizeOf is a size as a person reads it.
func sizeOf(n int64) string {
	if n < 1<<20 {
		return fmt.Sprintf("%d KB", (n+1023)>>10)
	}
	return fmt.Sprintf("%.1f MB", float64(n)/(1<<20))
}

// databaseOutOf writes the roxy.db inside a backup archive to the file to (made anew,
// and put on the disk). Nothing else in the archive is read.
func databaseOutOf(archive, to string) error {
	f, err := os.Open(archive)
	if err != nil {
		return err
	}
	defer f.Close()
	gz, err := gzip.NewReader(f)
	if err != nil {
		return fmt.Errorf("it is not an archive that can be read: %w", err)
	}
	tr := tar.NewReader(gz)
	for {
		h, err := tr.Next()
		if errors.Is(err, io.EOF) {
			return errors.New("there is no roxy.db in it")
		}
		if err != nil {
			return fmt.Errorf("it is not an archive that can be read: %w", err)
		}
		if filepath.Clean(h.Name) != "roxy.db" || h.Typeflag != tar.TypeReg {
			continue
		}
		// Not written out blind: an archive can say its database is of any size.
		if h.Size <= 0 {
			return errors.New("the roxy.db in it is empty")
		}
		dir := filepath.Dir(to)
		if free, known := roomIn(dir); known && h.Size > free {
			return fmt.Errorf("%w: the roxy.db in it is %d MB, and the folder it is unpacked to (%s) has room for %d MB", errNoRoom, h.Size>>20, dir, free>>20)
		}
		// (No more than it said it is, whatever follows.)
		if err := writeNew(to, io.LimitReader(tr, h.Size), h.Size); err != nil {
			return fmt.Errorf("the roxy.db in it could not be read to its end: %w", err)
		}
		return nil
	}
}

// writeNew writes a new file of size bytes from r, put on the disk; a file that could
// not be written whole is not left.
func writeNew(to string, r io.Reader, size int64) (err error) {
	w, err := os.OpenFile(to, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	defer func() {
		if err != nil {
			w.Close()
			os.Remove(to)
		}
	}()
	n, err := io.Copy(w, r)
	if err == nil && n != size {
		err = io.ErrUnexpectedEOF
	}
	if err != nil {
		return err
	}
	if err := w.Sync(); err != nil {
		return err
	}
	return w.Close()
}
