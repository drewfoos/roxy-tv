package store

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

func check(t *testing.T, e Examination, name string) Check {
	t.Helper()
	for _, c := range e.Checks {
		if c.Name == name {
			return c
		}
	}
	t.Fatalf("nothing named %q was looked at: %+v", name, e.Checks)
	return Check{}
}

var looksAt = []string{"The database's pages", "Rows that point at other rows", "Migrations", "The schema", "The search index's structure", "The library's rows"}

// A database that is whole is found whole, by the quick look and the deep one, with one
// connection and with readers; and every check is there.
func TestAWholeDatabaseIsFoundWhole(t *testing.T) {
	for _, readers := range []int{0, 3} {
		st, ctx := withReaders(t, readers)
		bigMusicInto(t, st, ctx, 300, 0, 0)
		for _, deep := range []bool{false, true} {
			e, err := st.Examine(ctx, deep)
			if err != nil {
				t.Fatal(err)
			}
			if !e.OK() || len(e.Checks) != len(looksAt) || e.Took <= 0 {
				t.Fatalf("%d readers, deep %v: %+v", readers, deep, e)
			}
			for i, name := range looksAt {
				if e.Checks[i].Name != name || e.Checks[i].Detail == "" {
					t.Errorf("check %d is %+v, want %q with what it found", i, e.Checks[i], name)
				}
			}
			if c := check(t, e, "Migrations"); !strings.HasPrefix(c.Detail, "all ") {
				t.Errorf("the migrations of a database made today: %q", c.Detail)
			}
			if c := check(t, e, "The search index's structure"); c.Detail != "nothing wrong" || c.Skipped {
				t.Errorf("the search index: %+v", c)
			}
		}
		// It wrote nothing, and held no write back for good.
		if err := st.SetSetting(ctx, "after", "the look"); err != nil {
			t.Fatal(err)
		}
	}
}

// What is wrong is found, each by the check it belongs to, and the others stay clean.
func TestTheExaminationFindsWhatIsWrong(t *testing.T) {
	ctx := context.Background()
	wrongOnly := func(e Examination, name string) Check {
		t.Helper()
		for _, c := range e.Checks {
			if c.Name != name && !c.OK {
				t.Errorf("%q is called wrong too: %s", c.Name, c.Detail)
			}
		}
		c := check(t, e, name)
		if c.OK || e.OK() {
			t.Fatalf("%q was not found wrong: %q", name, c.Detail)
		}
		return c
	}

	// A row that points at a row that is not there.
	st, lib, _ := openTest(t)
	for _, q := range []string{
		`PRAGMA foreign_keys = OFF`,
		`INSERT INTO media_streams (source_id, stream_index, type, codec) VALUES ('no-such-source', 0, 'video', 'h264'), ('nor-this', 0, 'audio', 'aac')`,
		`PRAGMA foreign_keys = ON`,
	} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	e, err := st.Examine(ctx, false)
	if err != nil {
		t.Fatal(err)
	}
	if c := wrongOnly(e, "Rows that point at other rows"); !strings.Contains(c.Detail, "2 rows point at a row that is not there") || !strings.Contains(c.Detail, "media_streams (to media_sources)") {
		t.Errorf("the rows that point at nothing: %q", c.Detail)
	}

	// A schema that is not what the migrations make.
	st, _, _ = openTest(t)
	if _, err := st.db.ExecContext(ctx, `CREATE INDEX made_by_hand ON items (title)`); err != nil {
		t.Fatal(err)
	}
	if e, err = st.Examine(ctx, false); err != nil {
		t.Fatal(err)
	}
	if c := wrongOnly(e, "The schema"); !strings.Contains(c.Detail, "made_by_hand") || !strings.Contains(c.Detail, "first at line") {
		t.Errorf("the schema: %q", c.Detail)
	}

	// Rows of the library that cannot be: a film with no file, a source with none.
	st, lib, _ = openTest(t)
	for _, q := range []string{
		`INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES ('m1', 'g:m1', ` + sqlIntText(lib.ID) + `, 'movie', 'Film', 'x', 'x'), ('m2', 'g:m2', ` + sqlIntText(lib.ID) + `, 'movie', 'Other', 'x', 'x')`,
		`INSERT INTO media_sources (id, item_id, name, is_primary) VALUES ('s2', 'm2', 'Other.mkv', 1)`,
	} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	if e, err = st.Examine(ctx, false); err != nil {
		t.Fatal(err)
	}
	if c := wrongOnly(e, "The library's rows"); !strings.Contains(c.Detail, "1 films, episodes or extras with no file") || !strings.Contains(c.Detail, "1 sources with no file") {
		t.Errorf("the library's rows: %q", c.Detail)
	}
	// (Watch history no item shows is kept on purpose in a real library: not counted.)
	st, _, _ = openTest(t)
	if _, err := st.db.ExecContext(ctx, `INSERT INTO users (id, name, created_at) VALUES ('u1', 'drew', 'x')`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.db.ExecContext(ctx, `INSERT INTO profiles (id, user_id, name, created_at) VALUES ('p1', 'u1', 'drew', 'x')`); err != nil {
		t.Fatal(err)
	}
	if _, err := st.db.ExecContext(ctx, `INSERT INTO user_item_data (scope_id, item_guid, played) VALUES ('p1', 'g:of-a-file-deleted-for-good', 1)`); err != nil {
		t.Fatal(err)
	}
	if e, err = st.Examine(ctx, false); err != nil || !e.OK() {
		t.Fatalf("a library with history of a file deleted for good: %+v, %v", e, err)
	}
	if problems, err := st.CheckIntegrity(ctx); err != nil || len(problems) != 1 {
		t.Fatalf("the tests' own check counts that history still: %v, %v", problems, err)
	}

	// Pages that are not a database's any more.
	path := filepath.Join(t.TempDir(), "broken.db")
	made := newDatabase(t, path)
	bigMusicInto(t, made, ctx, 400, 0, 0)
	// (A page of rows, and none of the pages that hold the schema: the database opens.)
	var page int64
	if err := made.db.QueryRowContext(ctx, `SELECT MAX(pageno) FROM dbstat WHERE name = 'music_tracks'`).Scan(&page); err != nil {
		t.Fatal(err)
	}
	made.Close()
	f, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		t.Fatal(err)
	}
	junk := []byte(strings.Repeat("not a page ", 4096/11+1))[:4096]
	if _, err := f.WriteAt(junk, (page-1)*4096); err != nil {
		t.Fatal(err)
	}
	f.Close()
	broken, err := OpenToExamine(path)
	if err != nil {
		t.Fatal(err)
	}
	defer broken.Close()
	for _, deep := range []bool{false, true} {
		if e, err = broken.Examine(ctx, deep); err != nil {
			t.Fatal(err)
		}
		if c := check(t, e, "The database's pages"); c.OK || e.OK() || c.Detail == "" {
			t.Fatalf("a database with a page written over was found whole (deep %v): %+v", deep, e.Checks)
		}
		// Every check was still made, and said what it could.
		if len(e.Checks) != len(looksAt) {
			t.Fatalf("the look stopped at what it found: %d of %d checks", len(e.Checks), len(looksAt))
		}
	}

	// What SQLite's check answers as a list of what it found (not as a refusal to read
	// on) is said as that: here a row that holds nothing where its table says it must.
	listed := filepath.Join(t.TempDir(), "listed.db")
	made = newDatabase(t, listed)
	for _, q := range []string{
		`CREATE TABLE holds_nothing (a TEXT)`,
		`INSERT INTO holds_nothing (a) VALUES (NULL), (NULL)`,
		`PRAGMA writable_schema = ON`,
		`UPDATE sqlite_schema SET sql = 'CREATE TABLE holds_nothing (a TEXT NOT NULL)' WHERE name = 'holds_nothing'`,
		`PRAGMA writable_schema = OFF`,
	} {
		if _, err := made.db.ExecContext(ctx, q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	made.Close()
	list, err := OpenToExamine(listed)
	if err != nil {
		t.Fatal(err)
	}
	defer list.Close()
	if e, err = list.Examine(ctx, false); err != nil {
		t.Fatal(err)
	}
	if c := check(t, e, "The database's pages"); c.OK || !strings.Contains(c.Detail, "NULL value in holds_nothing.a") || strings.HasPrefix(c.Detail, "could not be looked at") {
		t.Fatalf("rows that hold nothing where they must hold something: %+v", c)
	}

	// A file that is no database at all is not opened as one.
	notOne := filepath.Join(t.TempDir(), "not.db")
	if err := os.WriteFile(notOne, []byte(strings.Repeat("this is not a database\n", 400)), 0o600); err != nil {
		t.Fatal(err)
	}
	if st, err := OpenToExamine(notOne); err == nil {
		st.Close()
		t.Fatal("a file that is no database was opened to be looked at")
	}
}

func sqlIntText(n int64) string { return string(sqlInt(n)) }

// With connections that only read, the look at every page is asked of one of them: it
// goes ahead while a write is open, and holds no write back. (The one check that is a
// statement that writes waits its turn, as any write does.)
func TestALookAtEveryPageHoldsNoWriteBack(t *testing.T) {
	st, ctx := withReaders(t, 2)
	wctx, tx, err := st.begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := execSQL(wctx, tx, `INSERT INTO settings (key, value, updated_at) VALUES ('held', '"open"', 'x')`); err != nil {
		t.Fatal(err)
	}
	st.watch.Reset()
	type answer struct {
		e   Examination
		err error
	}
	done := make(chan answer, 1)
	go func() {
		e, err := st.Examine(ctx, true)
		done <- answer{e, err}
	}()
	// The pages were read while the write was still open.
	read := func() bool {
		for _, s := range st.watch.Snapshot().Stats {
			if strings.HasPrefix(s.Text, "PRAGMA integrity_check") && s.Count > 0 {
				return true
			}
		}
		return false
	}
	for waited := 0; !read(); waited++ {
		if waited > 300 {
			tx.Rollback()
			t.Fatal("the look at every page waited for the write that was open: it was asked of the connection that writes")
		}
		time.Sleep(10 * time.Millisecond)
	}
	if err := tx.Rollback(); err != nil {
		t.Fatal(err)
	}
	select {
	case got := <-done:
		if got.err != nil || !got.e.OK() {
			t.Fatalf("the look, once the write was over: %+v, %v", got.e, got.err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the look did not end after the write was over")
	}
}

// The checks that read see one moment of the database: a write made while they run is
// in none of them or (were it made before) in all, never in some.
func TestTheChecksSeeOneMoment(t *testing.T) {
	for _, readers := range []int{0, 2} {
		st, ctx := withReaders(t, readers)
		lib := &model.Library{Name: "Films", Kind: "movies", Root: t.TempDir()}
		if err := st.CreateLibrary(ctx, lib); err != nil {
			t.Fatal(err)
		}
		// Between two of the checks a film is written that has no file, which the last
		// check would call wrong. (With the one connection the write waits for the look
		// to end; with readers it is made while the look runs.)
		wrote := make(chan error, 1)
		was := betweenChecks
		betweenChecks = func(after string) {
			if after != "Migrations" {
				return
			}
			go func() {
				_, err := st.db.ExecContext(ctx, `INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES ('late', 'g:late', `+sqlIntText(lib.ID)+`, 'movie', 'Late', 'x', 'x')`)
				wrote <- err
			}()
			if readers > 0 {
				if err := <-wrote; err != nil {
					t.Error(err)
				}
				wrote <- nil
			}
		}
		e, err := st.Examine(ctx, false)
		betweenChecks = was
		if err != nil {
			t.Fatal(err)
		}
		if err := <-wrote; err != nil {
			t.Fatal(err)
		}
		if !e.OK() {
			t.Fatalf("%d readers: a write made while the look ran is in one of its checks and not the others: %+v", readers, e.Checks)
		}
		// The next look sees it.
		if e, err = st.Examine(ctx, false); err != nil || e.OK() {
			t.Fatalf("%d readers: the look after: %+v, %v", readers, e.Checks, err)
		}
		st.Close()
	}
}

// A check that cannot be made at all is a finding, not a clean answer and not the end
// of the look: each of them is still made and says why it could not be.
func TestAStoreThatCannotBeAskedIsNotCalledWhole(t *testing.T) {
	st, _, ctx := openTest(t)
	st.Close()
	e, err := st.Examine(ctx, false)
	if err != nil {
		t.Fatal(err)
	}
	if e.OK() || len(e.Checks) != len(looksAt) {
		t.Fatalf("a store that is closed: %+v", e)
	}
	for _, c := range e.Checks {
		// (The search index's check says what the database answered it, as it is.)
		if c.OK || c.Skipped || !(strings.HasPrefix(c.Detail, "could not be looked at: ") || c.Name == "The search index's structure") {
			t.Errorf("%q of a store that is closed: %+v", c.Name, c)
		}
	}
	// A caller who has left is not answered with half a look.
	gone, cancel := context.WithCancel(context.Background())
	cancel()
	live, _, _ := openTest(t)
	if e, err := live.Examine(gone, false); err == nil {
		t.Fatalf("a look for a caller who has left: %+v", e)
	}
}

// A database that is not at this build's migrations is said to be so, and is not called
// wrong for it: an older one is what a backup is, a newer one what a build put back on
// a newer database finds.
func TestADatabaseOfAnotherBuildIsSaidToBeOne(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "older.db")
	old, err := openUpTo(path, "0058_music_audit.sql")
	if err != nil {
		t.Fatal(err)
	}
	old.Close()
	st, err := OpenToExamine(path)
	if err != nil {
		t.Fatal(err)
	}
	e, err := st.Examine(ctx, true)
	st.Close()
	if err != nil || !e.OK() {
		t.Fatalf("an older database: %+v, %v", e, err)
	}
	if c := check(t, e, "Migrations"); !strings.Contains(c.Detail, "58 of "+strconv.Itoa(migrationCount(t))+" applied") || !strings.Contains(c.Detail, "0059_music_moves_and_folder_art.sql, 0060_music_shape.sql") {
		t.Errorf("an older database's migrations: %q", c.Detail)
	}
	if e.Build != "older" {
		t.Errorf("an older database is said to be of %q build", e.Build)
	}
	if c := check(t, e, "The schema"); !c.Skipped || !c.OK || !strings.HasPrefix(c.Detail, "not looked at") {
		t.Errorf("an older database's schema: %+v", c)
	}
	if c := check(t, e, "Migrations"); c.Skipped {
		t.Errorf("the migrations were looked at: %+v", c)
	}

	newer, _, _ := openTest(t)
	if _, err := newer.db.ExecContext(ctx, `INSERT INTO schema_migrations (version, applied_at) VALUES ('0099_of_a_later_build.sql', 'x')`); err != nil {
		t.Fatal(err)
	}
	if e, err = newer.Examine(ctx, false); err != nil || !e.OK() {
		t.Fatalf("a newer database: %+v, %v", e, err)
	}
	if c := check(t, e, "Migrations"); !strings.Contains(c.Detail, "1 this build does not know") || !strings.Contains(c.Detail, "0099_of_a_later_build.sql") {
		t.Errorf("a newer database's migrations: %q", c.Detail)
	}
	if e.Build != "newer" {
		t.Errorf("a newer database is said to be of %q build", e.Build)
	}
	mine, _, _ := openTest(t)
	if e, err := mine.Examine(ctx, false); err != nil || e.Build != "" {
		t.Errorf("this build's own database is said to be of %q build (%v)", e.Build, err)
	}
}

// Opened to be looked at, a database is not changed by a byte, nothing is made beside
// one that stands alone, and nothing can be written through it; a database a server has
// open is read with what that server wrote last.
func TestALookChangesNothing(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "alone.db")
	made := newDatabase(t, path)
	bigMusicInto(t, made, ctx, 200, 0, 0)
	made.Close()
	was := sumOf(t, path)
	st, err := OpenToExamine(path)
	if err != nil {
		t.Fatal(err)
	}
	e, err := st.Examine(ctx, true)
	if err != nil || !e.OK() {
		t.Fatalf("%+v, %v", e, err)
	}
	if c := check(t, e, "The search index's structure"); !c.Skipped || !strings.HasPrefix(c.Detail, "not looked at") {
		t.Errorf("the search index of a database opened for reading: %+v", c)
	}
	if err := st.SetSetting(ctx, "written", "through a look"); err == nil {
		t.Fatal("a database opened to be looked at was written to")
	}
	st.Close()
	if got := sumOf(t, path); got != was {
		t.Fatal("a look changed the database's file")
	}
	if got := beside(t, path); len(got) != 0 {
		t.Fatalf("a look left files beside a database that stood alone: %v", got)
	}

	// One a server has open: the look reads what was written a moment ago, and the
	// server goes on.
	live, _, _ := openTest(t)
	if err := live.SetSetting(ctx, "just", "written"); err != nil {
		t.Fatal(err)
	}
	look, err := OpenToExamine(live.path)
	if err != nil {
		t.Fatal(err)
	}
	var just string
	if ok, err := look.GetSetting(ctx, "just", &just); err != nil || !ok || just != "written" {
		t.Fatalf("a look at a database in use read %q, %v, %v", just, ok, err)
	}
	if e, err := look.Examine(ctx, false); err != nil || !e.OK() {
		t.Fatalf("a look at a database in use: %+v, %v", e, err)
	}
	if err := look.SetSetting(ctx, "written", "through a look"); err == nil {
		t.Fatal("a database in use, opened to be looked at, was written to")
	}
	look.Close()

	// Right after the server has emptied its log the log is there and empty: the
	// database is in use all the same, and is read with what the server writes next.
	// (Taken for a file that stands alone, it was read without its log and without the
	// locks that make reading a file in use safe.)
	if _, err := live.Checkpoint(ctx); err != nil {
		t.Fatal(err)
	}
	if size := sizeOfFile(live.path + "-wal"); size != 0 || standsAlone(live.path) {
		t.Fatalf("after its log was emptied: the log is %d bytes, stands alone: %v (the test would prove nothing)", size, standsAlone(live.path))
	}
	look, err = OpenToExamine(live.path)
	if err != nil {
		t.Fatal(err)
	}
	if err := live.SetSetting(ctx, "after", "the look was opened"); err != nil {
		t.Fatal(err)
	}
	var after string
	if ok, err := look.GetSetting(ctx, "after", &after); err != nil || !ok || after != "the look was opened" {
		t.Fatalf("a look opened right after the server emptied its log does not read what the server wrote next: %q, %v, %v", after, ok, err)
	}
	if e, err := look.Examine(ctx, true); err != nil || !e.OK() {
		t.Fatalf("a look at a database in use, its log just emptied: %+v, %v", e, err)
	}
	look.Close()
	if err := live.SetSetting(ctx, "and", "on"); err != nil {
		t.Fatalf("the server after a look at its database: %v", err)
	}

	if _, err := OpenToExamine(filepath.Join(t.TempDir(), "nothing.db")); err == nil {
		t.Fatal("a database that is not there was opened to be looked at")
	}
	if got := beside(t, filepath.Join(t.TempDir(), "x")); len(got) != 0 {
		t.Fatal("asking for a database that is not there made one")
	}
}

// A copy of a real server's database, looked at as the doctor would:
// ROXY_LIVE_COPY=<a copy of roxy.db> go test ./internal/store -run LiveExamination -v
func TestLiveExamination(t *testing.T) {
	src := os.Getenv("ROXY_LIVE_COPY")
	if src == "" {
		t.Skip("set ROXY_LIVE_COPY to a copy of a database")
	}
	st, err := OpenToExamine(src)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	e, err := st.Examine(context.Background(), true)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range e.Checks {
		state := "fine "
		if !c.OK {
			state = "WRONG"
		}
		t.Logf("%s %-30s %6.0f ms  %s", state, c.Name, float64(c.Took.Microseconds())/1000, c.Detail)
	}
	if !e.OK() {
		t.Errorf("the database has something wrong (in %v)", e.Took)
	}
}
