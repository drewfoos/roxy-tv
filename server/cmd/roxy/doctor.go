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

func doctor(defaultPath string, args []string, out io.Writer) error {
	path, archive := defaultPath, false
	if len(args) > 1 {
		return errors.New("usage: roxy doctor [database file or backup archive]")
	}
	if len(args) == 1 {
		path = args[0]
	}
	if lower := strings.ToLower(path); strings.HasSuffix(lower, ".tar.gz") || strings.HasSuffix(lower, ".tgz") {
		dir, err := os.MkdirTemp("", "roxy-doctor")
		if err != nil {
			return err
		}
		defer os.RemoveAll(dir)
		inside, err := databaseOutOf(path, dir)
		if err != nil {
			fmt.Fprintf(out, "%s\n  WRONG  %v\n", path, err)
			return errUnwell
		}
		fmt.Fprintf(out, "%s (the roxy.db inside it)\n", path)
		path, archive = inside, true
	} else {
		fmt.Fprintln(out, path)
	}
	st, err := store.OpenToExamine(path)
	if err != nil {
		fmt.Fprintf(out, "  WRONG  it cannot be opened as a database: %v\n", err)
		return errUnwell
	}
	defer st.Close()
	found, err := st.Examine(context.Background(), true)
	if err != nil {
		return err
	}
	wrong, skipped := 0, 0
	for _, c := range found.Checks {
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
	// build, a check that could not be made here, the rest of an archive.
	switch found.Build {
	case "older":
		fmt.Fprintln(out, "This database is of an older build than this program: the server brings it up to date at its next start, and its schema was not compared.")
	case "newer":
		fmt.Fprintln(out, "This database was migrated by a newer build than this program: only what this program knows of was looked at.")
	}
	if archive {
		fmt.Fprintln(out, "Only the database in the archive was looked at, not the other files in it.")
	}
	if wrong > 0 {
		fmt.Fprintf(out, "%d of %d wrong (looked at in %v).\n", wrong, len(found.Checks), found.Took.Round(1e6))
		return errUnwell
	}
	if skipped > 0 {
		fmt.Fprintf(out, "Nothing is wrong in what was looked at (in %v); %d of %d could not be looked at here, marked \"-\" above.\n", found.Took.Round(1e6), skipped, len(found.Checks))
		return nil
	}
	fmt.Fprintf(out, "Nothing is wrong (looked at in %v).\n", found.Took.Round(1e6))
	return nil
}

// databaseOutOf writes the roxy.db inside a backup archive into dir and says where.
// Nothing else in the archive is read.
func databaseOutOf(archive, dir string) (string, error) {
	f, err := os.Open(archive)
	if err != nil {
		return "", err
	}
	defer f.Close()
	gz, err := gzip.NewReader(f)
	if err != nil {
		return "", fmt.Errorf("it is not an archive that can be read: %w", err)
	}
	tr := tar.NewReader(gz)
	for {
		h, err := tr.Next()
		if errors.Is(err, io.EOF) {
			return "", errors.New("there is no roxy.db in it")
		}
		if err != nil {
			return "", fmt.Errorf("it is not an archive that can be read: %w", err)
		}
		if filepath.Clean(h.Name) != "roxy.db" || h.Typeflag != tar.TypeReg {
			continue
		}
		// Not written out blind: an archive can say its database is of any size.
		if h.Size <= 0 {
			return "", errors.New("the roxy.db in it is empty")
		}
		if free, known := roomIn(dir); known && h.Size > free {
			return "", fmt.Errorf("the roxy.db in it is %d MB, and the folder it is unpacked to (%s) has room for %d MB: set TMPDIR to a folder with more", h.Size>>20, dir, free>>20)
		}
		to := filepath.Join(dir, "roxy.db")
		w, err := os.OpenFile(to, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
		if err != nil {
			return "", err
		}
		// (No more than it said it is, whatever follows.)
		if n, err := io.Copy(w, io.LimitReader(tr, h.Size)); err != nil || n != h.Size {
			w.Close()
			if err == nil {
				err = io.ErrUnexpectedEOF
			}
			return "", fmt.Errorf("the roxy.db in it could not be read to its end: %w", err)
		}
		if err := w.Close(); err != nil {
			return "", err
		}
		return to, nil
	}
}
