package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"syscall"

	"modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"

	"github.com/roxy-media/roxy/server/internal/room"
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
// A start that cannot make its copy does not migrate: it is refused, with the reason.
// What keeps a copy from being made (no room, a disk that answers with errors) is what
// makes a migration fail half-way, and that is when the copy is needed.
// ROXY_MIGRATE_WITHOUT_COPY=1 is the owner saying to go on without one.
//
// An upgrade can also be stopped with no error at all: the machine loses power, the
// process is killed. The migrations before that moment are in, and the next start
// would take that half-upgraded database for the one to keep a copy of. So a start
// that begins an upgrade writes a note beside the database ("<file>.upgrading") that
// names the copy from before the upgrade, and takes the note away when the upgrade is
// done. A start that finds the note goes on with the upgrade and keeps that copy as it
// is: it copies the database as it found it under another name, puts THAT back if a
// migration fails (it knows nothing was written since it made it; of the first copy it
// cannot know that, an older build may have run on the database in between), and says
// where the copy from before the upgrade is.
//
// Nothing is put back while anything else has the database open, or over a log that
// could not be retired: SQLite would lay that log's pages over the copy. Then nothing
// is touched and the refusal says where the copy is.

// copiesKept is how many copies made before a migration stay beside the database.
const copiesKept = 2

const (
	// beforeMark is what a copy's name holds after the database's own.
	beforeMark = ".before-"
	// upgradingMark is the name of the note of an upgrade under way.
	upgradingMark = ".upgrading"
	// resumingMark is the name of the copy a start makes that goes on with an upgrade
	// an earlier start was stopped in.
	resumingMark = ".resuming"
)

// withoutCopy is the owner's word that a database may be migrated though no copy of it
// could be made.
const withoutCopy = "ROXY_MIGRATE_WITHOUT_COPY"

// (Variables for the tests' sake only: what stands between a copy and the disk, and a
// look at an upgrade between two of its migrations.)
var (
	removeFile     = os.Remove
	copyWhole      = copyFileSynced
	syncFolder     = syncDir
	freeSpace      = room.Free
	afterMigration func(name string)
)

// upgrade is what a start that has migrations to apply holds on to.
type upgrade struct {
	back     string // the copy this start puts back if a migration fails; "": none (the owner said to go on without)
	original string // the copy from before the upgrade began: the same, unless an earlier start was stopped in the middle of it
	resumed  bool   // an earlier start was stopped in the middle of this upgrade
	had      int    // how many migrations the database had when this start copied it
	until    string // the migration the upgrade is done with (the note's; "": this start's last)
	whole    bool   // after a failed migration: the database is as it was before this start
}

// upgradeNote is what the note of an upgrade under way says.
type upgradeNote struct {
	Copy    string `json:"copy"`         // the copy from before the upgrade, by its name beside the database
	From    string `json:"from"`         // the last migration the database had then
	To      string `json:"to,omitempty"` // the newest migration of the build that began it: the upgrade is done when the database has it
	Started string `json:"started"`      // when the upgrade began
}

// copyNameFor is where the copy made before the migration named first goes:
// "0061_x.sql" gives "<path>.before-0061".
func copyNameFor(path, first string) string {
	number, _, _ := strings.Cut(first, "_")
	return path + beforeMark + number
}

// noteOf reads the note of an upgrade under way, and says whether there is one whose
// copy is there.
func noteOf(path string) (upgradeNote, bool) {
	var note upgradeNote
	body, err := os.ReadFile(path + upgradingMark)
	if err != nil || json.Unmarshal(body, &note) != nil || note.Copy == "" || note.Copy != filepath.Base(note.Copy) {
		return note, false
	}
	return note, sizeOfFile(filepath.Join(filepath.Dir(path), note.Copy)) > 0
}

// beginUpgrade is called before the first migration of a start is applied to a database
// that holds something (first: that migration; last: the newest one the database has;
// target: the newest one this build has).
func (s *Store) beginUpgrade(ctx context.Context, first, last, target string, had int) (*upgrade, error) {
	if note, there := noteOf(s.path); there {
		original := filepath.Join(filepath.Dir(s.path), note.Copy)
		slog.Warn("store: an earlier start was stopped in the middle of an upgrade; going on with it. The database from before the upgrade is kept",
			"copy", original, "it was at", note.From, "begun", note.Started)
		to := s.path + resumingMark
		if err := s.copyAsItStands(ctx, to); err != nil {
			return nil, err
		}
		return &upgrade{back: to, original: original, resumed: true, had: had, until: note.To}, nil
	}
	to := copyNameFor(s.path, first)
	if err := s.copyAsItStands(ctx, to); err != nil {
		return nil, err
	}
	note, err := json.Marshal(upgradeNote{Copy: filepath.Base(to), From: last, To: target, Started: Now()})
	if err != nil {
		return nil, err
	}
	if err := writeWhole(s.path+upgradingMark, note); err != nil {
		return nil, fmt.Errorf("the note of the upgrade could not be written: %w", err)
	}
	slog.Info("store: the database was copied before migrating it", "copy", to, "first", first)
	return &upgrade{back: to, original: to, had: had}, nil
}

// upgradeDone is called, with the database open, when every migration of a start went
// through.
//
// An upgrade is done when the database has the newest migration of the build that began
// it, which its note names. An older build (one run on the database meanwhile: a
// rollback) applies nothing, or only what it knows of, and its migrations being in says
// nothing of the newer build's: it called the newer build's upgrade complete and took
// the note away, and the newer build's next start then copied the half-upgraded database
// as the one "from before the upgrade". So a note is closed only by a start whose
// database has what it names; one written before notes named it is of a build no newer
// than this one, and closed as it always was.
func (s *Store) upgradeDone() {
	if s.up == nil {
		// Nothing was applied at this start. A note that is still there is of an upgrade
		// that was stopped after its last migration (done), or of a newer build's.
		if _, err := os.Stat(s.path + upgradingMark); err == nil {
			note, _ := noteOf(s.path)
			if !s.holds(note.To) {
				slog.Warn("store: the database is in the middle of an upgrade a newer build began; this build runs on it as it is, and the note of that upgrade is left for that build",
					"to", note.To, "copy from before it", note.Copy)
				return
			}
			slog.Info("store: an upgrade that an earlier start was stopped in is complete")
			forget(s.path+upgradingMark, s.path+resumingMark)
		}
		return
	}
	if !s.holds(s.up.until) {
		// (This start went on with a newer build's upgrade as far as it knows how: the
		// upgrade is not done, and its note stays.)
		slog.Warn("store: the database is in the middle of an upgrade a newer build began; this build applied what it knows of, and the note of that upgrade is left for that build",
			"to", s.up.until, "copy from before it", s.up.original)
		forget(s.path + resumingMark)
		return
	}
	forget(s.path+upgradingMark, s.path+resumingMark)
	if s.up.back != "" {
		forgetOldCopies(s.path)
	}
}

// holds says whether the database has the migration named ("": yes, nothing is asked).
// When it cannot be asked, it is taken that it does: the note goes, as it always did.
func (s *Store) holds(migration string) bool {
	if migration == "" {
		return true
	}
	n, _, err := one(context.Background(), s.db, value[int], `SELECT COUNT(*) FROM schema_migrations WHERE version = ?`, migration)
	return err != nil || n > 0
}

// upgradeFailed is called, with the database closed, when a migration failed: what the
// start did is undone, and the answer is the error the start is refused with. applied
// says whether a migration of this start went in (or that it cannot be told).
//
// When none did, the database is as this start found it (each migration is a transaction
// of its own, and the one that failed was rolled back): nothing is put back, which on a
// full disk needed room for another copy, could not be made, and refused every later
// start though nothing had changed. The copy this start made is that same database, and
// it goes: on a full disk it is the room the next start needs.
//
// When one did, the copy is moved into the database's place (no room is needed for
// that), and copied back to its own name only if there is room for it.
func (s *Store) upgradeFailed(err error, applied bool) error {
	if s.up == nil || s.up.back == "" {
		return err
	}
	stopped := fmt.Sprintf("An earlier start was stopped in the middle of this upgrade: the database from before the upgrade is kept at %s (to run the older build, put that file in the database's place)", s.up.original)
	if !applied {
		s.up.whole = true
		forget(s.up.back)
		if s.up.resumed {
			// (The note stays: the upgrade is still not done.)
			return fmt.Errorf("%w; nothing of this start was applied, and the database is as this start found it. %s", err, stopped)
		}
		forget(s.path + upgradingMark)
		return fmt.Errorf("%w; nothing of this start was applied: the database is as it was before this start", err)
	}
	kept, back := putBack(s.path, s.up.back, !s.up.resumed)
	if back != nil {
		return fmt.Errorf("%w; and the database could NOT be put back as it was before this start (%v): the copy from before the upgrade is %s", err, back, s.up.original)
	}
	s.up.whole = true
	if s.up.resumed {
		// (The note stays: the upgrade is still not done.)
		forget(s.path + resumingMark)
		return fmt.Errorf("%w; the database was put back as it was when this start began. %s", err, stopped)
	}
	forget(s.path + upgradingMark)
	if kept != nil {
		return fmt.Errorf("%w; the database was put back as it was before this start, but no copy of it could be kept beside it (%v): it is the only copy of itself now. Make room for one before the next upgrade", err, kept)
	}
	return fmt.Errorf("%w; the database was put back as it was before this start (the copy made before migrating is kept at %s)", err, s.up.back)
}

// forget removes files that may or may not be there.
func forget(names ...string) {
	for _, name := range names {
		if err := removeFile(name); err != nil && !errors.Is(err, fs.ErrNotExist) {
			slog.Warn("store: a file of an upgrade could not be removed", "file", name, "err", err)
		}
	}
}

// copyAsItStands copies the database's file as it stands to to.
func (s *Store) copyAsItStands(ctx context.Context, to string) error {
	// The log into the file, and the log's file cut to nothing.
	var busy, log, moved int64
	if err := queryRowSQL(ctx, s.db, `PRAGMA wal_checkpoint(TRUNCATE)`).Scan(&busy, &log, &moved); err != nil {
		return err
	}
	if busy != 0 {
		return errors.New("the write-ahead log could not be emptied (something else has the database open)")
	}
	// Held for writing while it is copied: nothing can be added to it meanwhile, by this
	// program or another.
	_, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if size := sizeOfFile(s.path + "-wal"); size != 0 {
		return fmt.Errorf("the write-ahead log holds %d bytes again: the file alone is not all of the database", size)
	}
	if err := roomFor(s.path, filepath.Dir(to)); err != nil {
		return err
	}
	return copyWhole(s.path, to)
}

// roomFor says, before anything is written, that a copy of the file at path cannot fit
// in dir: a copy that would not fit wrote until the disk was full, at every start.
func roomFor(path, dir string) error {
	size := sizeOfFile(path)
	if free, known := freeSpace(dir); known && free < size {
		return fmt.Errorf("%w: there is no room for a copy of it (%d MB free, the database is %d MB)", ErrDiskFull, free>>20, (size+1<<20-1)>>20)
	}
	return nil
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
	return syncFolder(filepath.Dir(to))
}

// writeWhole writes a small file so that it is either all there or not there.
func writeWhole(name string, body []byte) (err error) {
	part := name + ".part"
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
	if _, err = out.Write(body); err != nil {
		return err
	}
	if err = out.Sync(); err != nil {
		return err
	}
	if err = out.Close(); err != nil {
		return err
	}
	if err = os.Rename(part, name); err != nil {
		return err
	}
	return syncFolder(filepath.Dir(name))
}

// syncDir puts a folder's list of names on the disk: a file given its name is only as
// safe as that. A disk that fails at it is failing, and the error is the caller's. A
// file system that has no such thing to offer says so, and that is not an error.
func syncDir(dir string) error {
	if runtime.GOOS == "windows" {
		return nil // (a folder cannot be opened to be synced there)
	}
	d, err := os.Open(dir)
	if err != nil {
		return err
	}
	defer d.Close()
	if err := d.Sync(); err != nil && !noSuchThing(err) {
		return fmt.Errorf("the folder %s could not be made safe on the disk: %w", dir, err)
	}
	return nil
}

// noSuchThing: the file system does not sync folders at all (some network and FUSE ones).
func noSuchThing(err error) bool {
	return errors.Is(err, syscall.EINVAL) || errors.Is(err, syscall.ENOTSUP) || errors.Is(err, errors.ErrUnsupported)
}

// errInUse: something else has the database open.
var errInUse = errors.New("the database is in use")

// retireLog has SQLite fold a closed database's write-ahead log into its file and take
// the log away, which it does only when nothing else, of this program or another, has
// the database open: that is how it is known that the file may be changed for another.
// (A variable for the tests' sake.)
var retireLog = func(path string) error {
	connector, err := sqlite.NewConnector("file:" + path + "?_pragma=busy_timeout(2000)")
	if err != nil {
		return err
	}
	db := sql.OpenDB(connector)
	db.SetMaxOpenConns(1)
	var mode string
	err = queryRowSQL(context.Background(), db, `PRAGMA journal_mode = DELETE`).Scan(&mode)
	if cerr := db.Close(); err == nil {
		err = cerr
	}
	if err != nil || !strings.EqualFold(mode, "delete") {
		// (SQLite answers "locked", or leaves the log as it is, when another connection
		// is there.)
		switch {
		case err == nil:
			err = fmt.Errorf("its write-ahead log is in use: %w", errInUse)
		case sqliteCode(err) == sqlite3.SQLITE_BUSY || sqliteCode(err) == sqlite3.SQLITE_LOCKED:
			err = fmt.Errorf("%w: %w", errInUse, err)
		}
		return fmt.Errorf("something else has the database open, or its write-ahead log cannot be retired: %w", err)
	}
	for _, name := range []string{path + "-wal", path + "-shm"} {
		if _, err := os.Stat(name); err != nil {
			continue
		}
		if err := removeFile(name); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return fmt.Errorf("the write-ahead log could not be removed: %w", err)
		}
	}
	return nil
}

// putBack makes the database at path what the copy holds again: the copy is moved into
// its place, which needs no room on the disk. The database must be closed. With keep,
// the copy is then made again under its own name, if there is room for it; kept is why
// it could not be (nil: it was). err is why nothing was put back.
func putBack(path, copied string, keep bool) (kept, err error) {
	if sizeOfFile(copied) == 0 {
		return nil, fmt.Errorf("the copy %s is not there", copied)
	}
	if err := retireLog(path); err != nil {
		return nil, fmt.Errorf("nothing was put back: %w", err)
	}
	if err := os.Rename(copied, path); err != nil {
		return nil, err
	}
	if err := syncFolder(filepath.Dir(path)); err != nil {
		slog.Warn("store: the database was put back, and its folder could not be made safe on the disk", "err", err)
	}
	if !keep {
		return nil, nil
	}
	if err := roomFor(path, filepath.Dir(copied)); err != nil {
		return err, nil
	}
	return copyWhole(path, copied), nil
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

// appliedThisStart says, after a migration failed and before the database is closed,
// whether a migration of this start went in: the database says how many it holds, and
// this start knows how many it found. When the database cannot be asked, it is taken
// that one did (the copy is then put back, as it always was).
func (s *Store) appliedThisStart() bool {
	if s.up == nil {
		return false
	}
	n, _, err := one(context.Background(), s.db, value[int], `SELECT COUNT(*) FROM schema_migrations`)
	return err != nil || n != s.up.had
}
