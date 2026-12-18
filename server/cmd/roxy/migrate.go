package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"strings"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/store"
)

// roxy migrate
//
// Applies this build's migrations to the database in ROXY_DATA_DIR and ends: status 0
// when they went in (or there were none to apply), 1 with the reason when not. Nothing
// else is started: no ffmpeg, no scan, no server. It is the deploy's rehearsal: run on
// an online copy of the live database (ROXY_DATA_DIR pointing at the copy's folder)
// before the running server is replaced, it finds a migration that fails on the real
// data in seconds, while yesterday's server still runs, instead of at the new server's
// start. Run on the server's own folder (the server stopped) it upgrades the database
// on purpose, as a start would, with the same copy made first and put back on failure.
//
// A database the migrations broke is refused too: the doctor's quick look before and
// after, and a check that was fine before and is wrong after fails the rehearsal (what
// was already wrong is said, and is not the migration's doing).
func migrate(cfg *config.Config, out io.Writer) error {
	path := cfg.DBPath()
	release, err := holdData(cfg, "migrate")
	if err != nil {
		return err
	}
	defer release()
	// Never a new database: Open would make one, and the rehearsal would pass on nothing.
	if n, err := store.MigrationHistory(path); err != nil {
		return fmt.Errorf("the database at %s cannot be migrated: %w", path, err)
	} else if n == 0 {
		return fmt.Errorf("%s holds no database Roxy made (no migration was ever applied to it): nothing to migrate", path)
	}
	before, err := quickLook(path)
	if err != nil {
		return fmt.Errorf("the database at %s could not be looked at before migrating it: %w", path, err)
	}
	st, err := store.Open(path)
	if err != nil {
		return err
	}
	applied := st.MigratedAtOpen()
	if err := st.Close(); err != nil {
		return err
	}
	after, err := quickLook(path)
	if err != nil {
		return fmt.Errorf("the database at %s could not be looked at after migrating it: %w", path, err)
	}
	var broke, was []string
	for name, detail := range after {
		if _, wrongBefore := before[name]; wrongBefore {
			was = append(was, name+": "+detail)
		} else {
			broke = append(broke, name+": "+detail)
		}
	}
	if len(applied) == 0 {
		fmt.Fprintf(out, "%s: nothing to apply, every migration of this build is in.\n", path)
	} else {
		fmt.Fprintf(out, "%s: %d applied (%s).\n", path, len(applied), strings.Join(applied, ", "))
	}
	for _, w := range was {
		fmt.Fprintf(out, "  already wrong before migrating: %s\n", w)
	}
	if len(broke) > 0 {
		return fmt.Errorf("after migrating, the database has what it did not have before: %s", strings.Join(broke, "; "))
	}
	return nil
}

// quickLook is the doctor's quick look at a database (store.Examine, not deep): the
// checks found wrong, by name.
func quickLook(path string) (map[string]string, error) {
	st, err := store.OpenToExamine(path)
	if err != nil {
		return nil, err
	}
	defer st.Close()
	found, err := st.Examine(context.Background(), false)
	if err != nil {
		return nil, err
	}
	wrong := map[string]string{}
	for _, c := range found.Checks {
		if !c.OK {
			wrong[c.Name] = c.Detail
		}
	}
	return wrong, nil
}

// errMigrateUsage: roxy migrate takes nothing.
var errMigrateUsage = errors.New("usage: roxy migrate (the database is ROXY_DATA_DIR's)")
