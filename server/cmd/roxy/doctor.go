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
	path := defaultPath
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
		path = inside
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
	wrong := 0
	for _, c := range found.Checks {
		state := "fine "
		switch {
		case !c.OK:
			state = "WRONG"
			wrong++
		case c.Skipped:
			state = "  -  "
		}
		fmt.Fprintf(out, "  %s  %-30s %s\n", state, c.Name, c.Detail)
	}
	if wrong > 0 {
		fmt.Fprintf(out, "%d of %d wrong (looked at in %v).\n", wrong, len(found.Checks), found.Took.Round(1e6))
		return errUnwell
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
		to := filepath.Join(dir, "roxy.db")
		w, err := os.OpenFile(to, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
		if err != nil {
			return "", err
		}
		if _, err := io.Copy(w, tr); err != nil {
			w.Close()
			return "", fmt.Errorf("the roxy.db in it could not be read to its end: %w", err)
		}
		if err := w.Close(); err != nil {
			return "", err
		}
		return to, nil
	}
}
