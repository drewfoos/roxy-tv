package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// during gives one of the store's variables a value for the length of a test. Called
// BEFORE the test opens its store: it is put back after the store has closed (what was
// asked for last is done first), when nothing of the store reads it any more. Put back
// with a defer, it was written while the store's look at the log still read it.
func during[T any](t *testing.T, at *T, v T) {
	t.Helper()
	was := *at
	*at = v
	t.Cleanup(func() { *at = was })
}

// withReaders opens a store with n read-only connections beside the one that writes.
func withReaders(t *testing.T, n int) (*Store, context.Context) {
	t.Helper()
	t.Setenv("ROXY_DB_READERS", fmt.Sprint(n))
	st, _, ctx := openTest(t)
	if n > 0 && (st.rd == nil || st.rd.n != n) {
		t.Fatalf("ROXY_DB_READERS=%d opened no read-only connections", n)
	}
	return st, ctx
}

// Left unsaid there are four of them; a word that is no number says nothing either.
func TestThereAreReadersUnlessTheyAreTurnedOff(t *testing.T) {
	for _, set := range []string{"", " ", "four"} {
		t.Setenv("ROXY_DB_READERS", set)
		st, _, ctx := openTest(t)
		if st.rd == nil || st.rd.n != readersByDefault {
			t.Fatalf("ROXY_DB_READERS=%q did not open the %d read-only connections there are by default", set, readersByDefault)
		}
		if info, err := st.DatabaseInfo(ctx); err != nil || info.Readers.Readers != readersByDefault {
			t.Fatalf("ROXY_DB_READERS=%q: the store says it has %d readers (%v)", set, info.Readers.Readers, err)
		}
	}
}

// Turned off there are none: the store is the one connection it was.
func TestThereAreNoReadersWhenTurnedOff(t *testing.T) {
	for _, set := range []string{"0", "-3", " 0 "} {
		t.Setenv("ROXY_DB_READERS", set)
		st, _, ctx := openTest(t)
		if st.rd != nil {
			t.Fatalf("ROXY_DB_READERS=%q opened read-only connections", set)
		}
		if info, err := st.DatabaseInfo(ctx); err != nil || info.Readers.Readers != 0 || info.Connections != 1 {
			t.Fatalf("ROXY_DB_READERS=%q: the store says it has %d readers (%v)", set, info.Readers.Readers, err)
		}
		// (A view, a checkpoint and the statistics go on as they were.)
		if err := st.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
			_, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM items`)
			return err
		}); err != nil {
			t.Fatal(err)
		}
		if _, err := st.Checkpoint(ctx); err != nil {
			t.Fatal(err)
		}
		if err := st.Analyze(ctx); err != nil {
			t.Fatal(err)
		}
	}
	t.Setenv("ROXY_DB_READERS", "1000")
	st, _, _ := openTest(t)
	if st.rd == nil || st.rd.n != readersAtMost {
		t.Fatalf("ROXY_DB_READERS=1000 was not held to %d", readersAtMost)
	}
}

// What only asks may go to a read-only connection; everything else stays on the writer.
func TestWhichStatementsOnlyRead(t *testing.T) {
	for q, want := range map[SQL]bool{
		`SELECT 1`:                               true,
		`SELECT*FROM items`:                      true,
		`SELECT(1)`:                              true,
		"\n\t\tSELECT id FROM items":             true,
		`select id from items`:                   true,
		`WITH x AS (SELECT 1) SELECT * FROM x`:   true,
		"WITH\n x AS (SELECT 1) SELECT * FROM x": true,
		`WITH gone AS (SELECT id FROM items) DELETE FROM items WHERE id IN (SELECT id FROM gone)`: false,
		`WITH x AS (SELECT 1) INSERT INTO settings (key, value) SELECT 'a', 'b' FROM x`:           false,
		`WITH x AS (SELECT 1) UPDATE settings SET value = 'c'`:                                    false,
		`with x as (select 1) update settings set value = 'c'`:                                    false,
		`INSERT INTO settings (key, value) VALUES (?, ?)`:                                         false,
		`INSERT INTO settings (key, value) VALUES (?, ?) RETURNING key`:                           false,
		`UPDATE settings SET value = ?`:                                                           false,
		`DELETE FROM settings`:                                                                    false,
		`REPLACE INTO settings (key, value) VALUES (?, ?)`:                                        false,
		`PRAGMA wal_checkpoint(TRUNCATE)`:                                                         false,
		`PRAGMA table_info(items)`:                                                                false,
		`ANALYZE "items"`:                                                                         false,
		`EXPLAIN QUERY PLAN SELECT 1`:                                                             false,
		`CREATE TABLE t (id)`:                                                                     false,
		`VACUUM`:                                                                                  false,
		`WITHOUT`:                                                                                 false,
		``:                                                                                        false,
		`SEL`:                                                                                     false,
	} {
		if got := readsOnly(q); got != want {
			t.Errorf("readsOnly(%q) = %v, want %v", q, got, want)
		}
	}
	// The telling apart is by the words of the text, and errs to one side only: what it
	// is not sure of stays on the connection that writes, where every statement is
	// right. So these, which do only read, are not sent to a reader, and no harm is done:
	for _, q := range []SQL{
		"-- a comment first\nSELECT 1",
		"/* a comment first */ SELECT 1",
		`WITH t AS (SELECT key, updated_at FROM settings) SELECT key FROM t`, // ("updated_at" holds the word UPDATE)
		`WITH t AS (SELECT 'DELETE' AS word) SELECT word FROM t`,
		`VALUES (1), (2)`,
		`(SELECT 1)`,
	} {
		if readsOnly(q) {
			t.Errorf("readsOnly(%q): a text it cannot be sure of was called a read", q)
		}
	}
	// And nothing that writes is ever called a read, however it is written out.
	for _, q := range []SQL{
		"WITH\tgone AS (SELECT id FROM items)\nDELETE\nFROM items",
		"with gone as (select 1)\n\tdelete from items",
		`WITH x AS (SELECT 1) INSERT OR REPLACE INTO settings (key, value) VALUES ('a', 'b')`,
		`WITH x AS (SELECT 1) REPLACE INTO settings (key, value) VALUES ('a', 'b')`,
		`  UPDATE settings SET value = (SELECT 1)`,
		`INSERT INTO t SELECT * FROM u`,
		`DELETE FROM t WHERE id IN (SELECT id FROM u)`,
		`ALTER TABLE t ADD COLUMN c`,
		`DROP TABLE t`,
		`REINDEX`,
		`ATTACH 'x' AS y`,
		`PRAGMA journal_mode = DELETE`,
		`BEGIN IMMEDIATE`,
		`SELECTED`,
	} {
		if readsOnly(q) {
			t.Errorf("readsOnly(%q): a statement that writes was called a read", q)
		}
	}
	// What a view may run besides: the PRAGMAs that only look, given no value.
	for q, want := range map[SQL]bool{
		`PRAGMA quick_check`:              true,
		`pragma integrity_check`:          true,
		`PRAGMA foreign_key_check`:        true,
		`PRAGMA table_info(items)`:        true,
		" PRAGMA\tpage_count":             false, // (written as nothing in the store writes it: not known)
		`PRAGMA page_count`:               true,
		`PRAGMA user_version = 7`:         false,
		`PRAGMA quick_check = 1`:          false,
		`PRAGMA wal_checkpoint`:           false,
		`PRAGMA wal_checkpoint(TRUNCATE)`: false,
		`PRAGMA optimize`:                 false,
		`PRAGMA journal_mode`:             false,
		`PRAGMA writable_schema = ON`:     false,
		`SELECT 1`:                        true,
		`DELETE FROM settings`:            false,
		`PRAGMA`:                          false,
	} {
		if got := viewMayRun(q); got != want {
			t.Errorf("viewMayRun(%q) = %v, want %v", q, got, want)
		}
	}
}

// What is called a read can still be a text of two statements, the second a write
// ("SELECT 1; DELETE ..."). Nothing in the store is written so; if something were, the
// reader it is sent to refuses the write, and nothing is written.
func TestAReadWithAWriteBehindItWritesNothing(t *testing.T) {
	st, ctx := withReaders(t, 1)
	fillTable(t, st, ctx)
	if _, err := execSQL(ctx, st.db, `INSERT INTO fill_t (k, v) VALUES ('kept', '1')`); err != nil {
		t.Fatal(err)
	}
	rows, err := querySQL(ctx, st.db, `SELECT k FROM fill_t; DELETE FROM fill_t`)
	if err == nil {
		for rows.Next() {
		}
		err = endRows(rows)
	}
	if n, _, cerr := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM fill_t`); cerr != nil || n != 1 {
		t.Fatalf("a write hidden behind a read was run: %d rows left (%v; the read answered %v)", n, cerr, err)
	}
}

// A read does not wait for a write that is under way, and a write not for a read: the
// reason for the readers. (With the one connection either would wait for the other.)
func TestAReadDoesNotWaitForAWrite(t *testing.T) {
	st, ctx := withReaders(t, 2)
	if err := st.SetSetting(ctx, "k", "before"); err != nil {
		t.Fatal(err)
	}

	// A write transaction is open, with a change of its own not yet committed.
	wctx, tx, err := st.begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := execSQL(wctx, tx, `UPDATE settings SET value = '"during"' WHERE key = 'k'`); err != nil {
		t.Fatal(err)
	}
	soon, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	var got string
	if _, err := st.GetSetting(soon, "k", &got); err != nil {
		t.Fatalf("a read while a write was under way: %v (it waited for the connection that writes)", err)
	}
	if got != "before" {
		t.Fatalf("a read saw %q: a change that was not committed", got)
	}
	// The transaction itself sees what it wrote.
	if v, _, err := one(wctx, tx, value[string], `SELECT value FROM settings WHERE key = 'k'`); err != nil || v != `"during"` {
		t.Fatalf("the transaction read %q, %v: not its own write", v, err)
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	if _, err := st.GetSetting(ctx, "k", &got); err != nil || got != "during" {
		t.Fatalf("after the commit a read saw %q, %v", got, err)
	}

	// A read is under way (its rows are open): a write does not wait for it.
	rows, err := querySQL(ctx, st.db, `SELECT key FROM settings`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	if !rows.Next() {
		t.Fatal("no rows")
	}
	soon2, cancel2 := context.WithTimeout(ctx, 2*time.Second)
	defer cancel2()
	if err := st.SetSetting(soon2, "k", "after"); err != nil {
		t.Fatalf("a write while a read was under way: %v", err)
	}
}

// What was written is seen by the read that follows it, whichever connection reads.
func TestAWriteIsSeenByTheNextRead(t *testing.T) {
	st, ctx := withReaders(t, 4)
	var wg sync.WaitGroup
	failed := make(chan string, 8)
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			key := fmt.Sprintf("k%d", g)
			for i := 0; i < 300; i++ {
				// (in turn: a single statement, and a transaction)
				if i%2 == 0 {
					if err := st.SetSetting(ctx, key, i); err != nil {
						failed <- err.Error()
						return
					}
				} else if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
					_, err := execSQL(ctx, tx, `UPDATE settings SET value = ? WHERE key = ?`, fmt.Sprint(i), key)
					return err
				}); err != nil {
					failed <- err.Error()
					return
				}
				var got int
				if _, err := st.GetSetting(ctx, key, &got); err != nil || got != i {
					failed <- fmt.Sprintf("after %s was set to %d a read saw %d (%v)", key, i, got, err)
					return
				}
			}
		}(g)
	}
	wg.Wait()
	select {
	case msg := <-failed:
		t.Fatal(msg)
	default:
	}
	if info := st.readersInfo(); info.Open < 1 {
		t.Fatalf("no read-only connection was ever opened: the reads did not go to them (%+v)", info)
	}
}

// A statement that writes, sent to a read-only connection by mistake, fails; it writes
// nothing.
func TestAReaderCannotWrite(t *testing.T) {
	st, ctx := withReaders(t, 1)
	for _, q := range []SQL{
		`INSERT INTO settings (key, value) VALUES ('x', '1')`,
		`UPDATE settings SET value = '2'`,
		`DELETE FROM settings`,
		`CREATE TABLE made_here (id)`,
		`PRAGMA user_version = 99`,
	} {
		if _, err := execSQL(ctx, st.rd.db, q); err == nil {
			t.Errorf("%q was run on a read-only connection", q)
		}
	}
	if n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings WHERE key = 'x'`); err != nil || n != 0 {
		t.Fatalf("a read-only connection wrote: %d rows, %v", n, err)
	}
	// A write that answers rows is a write all the same: it is run where rows are asked
	// for, and stays on the connection that writes.
	fillTable(t, st, ctx)
	var k string
	if err := queryRowSQL(ctx, st.db, `INSERT INTO fill_t (k, v) VALUES ('answered', '1') RETURNING k`).Scan(&k); err != nil || k != "answered" {
		t.Fatalf("a write that answers its row: %q, %v", k, err)
	}
	ks, err := all(ctx, st.db, value[string], `WITH new(k) AS (VALUES ('with')) INSERT INTO fill_t (k, v) SELECT k, '2' FROM new RETURNING k`)
	if err != nil || len(ks) != 1 || ks[0] != "with" {
		t.Fatalf("a WITH that writes and answers its rows: %v, %v", ks, err)
	}
	if n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM fill_t`); err != nil || n != 2 {
		t.Fatalf("after two writes that answer rows: %d rows, %v", n, err)
	}
	// And a statement on the database from inside a transaction is refused as it was:
	// a read sent to a reader from there would not see what the transaction wrote.
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings`)
		return err
	}); err == nil {
		t.Fatal("a read on the database from inside a transaction was let through")
	}
}

// A view is one moment of the database on a read-only connection: it does not see a
// write committed after it began, and that write does not wait for it.
func TestAViewIsOneMomentAndHoldsNoWriteBack(t *testing.T) {
	st, ctx := withReaders(t, 2)
	if err := st.SetSetting(ctx, "k", 1); err != nil {
		t.Fatal(err)
	}
	if err := st.view(ctx, func(vctx context.Context, tx *sql.Tx) error {
		first, _, err := one(vctx, tx, value[string], `SELECT value FROM settings WHERE key = 'k'`)
		if err != nil {
			return err
		}
		soon, cancel := context.WithTimeout(ctx, 2*time.Second)
		defer cancel()
		if err := st.SetSetting(soon, "k", 2); err != nil {
			return fmt.Errorf("a write while a view was open: %w", err)
		}
		again, _, err := one(vctx, tx, value[string], `SELECT value FROM settings WHERE key = 'k'`)
		if err != nil {
			return err
		}
		if first != "1" || again != "1" {
			return fmt.Errorf("the view read %s and then %s: not one moment", first, again)
		}
		// (A view cannot write.)
		if _, err := execSQL(vctx, tx, `UPDATE settings SET value = '3'`); err == nil {
			return fmt.Errorf("a view wrote")
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	var got int
	if _, err := st.GetSetting(ctx, "k", &got); err != nil || got != 2 {
		t.Fatalf("after the view: %d, %v", got, err)
	}
}

// The statements run again are kept prepared on the read-only side too, and a view,
// which is a transaction on a reader, runs them through the ones kept there.
func TestReadersKeepTheirStatementsPrepared(t *testing.T) {
	st, ctx := withReaders(t, 2)
	if st.rd.stmts == nil {
		t.Fatal("the read-only side keeps no statements")
	}
	const q = `SELECT COUNT(*) FROM settings WHERE key = ? AND value <> 'kept for the readers'`
	for i := 0; i < 3; i++ {
		if _, _, err := one(ctx, st.db, value[int], q, "nothing"); err != nil {
			t.Fatal(err)
		}
	}
	settle(t, st)
	before, writers := st.rd.stmts.counts(), st.stmts.counts()
	if before.Kept < 1 {
		t.Fatalf("nothing is kept for the readers after three runs: %+v", before)
	}
	for i := 0; i < 5; i++ {
		if _, _, err := one(ctx, st.db, value[int], q, "nothing"); err != nil {
			t.Fatal(err)
		}
	}
	after := st.rd.stmts.counts()
	if after.Reused != before.Reused+5 {
		t.Fatalf("five more runs reused the readers' kept statement %d times: %+v, was %+v", after.Reused-before.Reused, after, before)
	}
	if got := st.stmts.counts(); got != writers {
		t.Fatalf("a read was looked up among the statements kept for the connection that writes: %+v, was %+v", got, writers)
	}
	// In a view: asked for once among the readers' kept statements, however often it runs.
	if err := st.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for i := 0; i < 3; i++ {
			if _, _, err := one(ctx, tx, value[int], q, "nothing"); err != nil {
				return err
			}
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if got := st.rd.stmts.counts(); got.Reused != after.Reused+1 {
		t.Fatalf("a view asked for the readers' kept statement %d times in three runs, want once: %+v, was %+v", got.Reused-after.Reused, got, after)
	}
	// The whole store's figures are those of both sides.
	mine := st.stmts.counts()
	if info, err := st.DatabaseInfo(ctx); err != nil || info.Prepared.Kept != mine.Kept+st.rd.stmts.counts().Kept || info.Readers.Readers != 2 {
		t.Fatalf("the store counts %d statements kept and %d readers (%v): the writer keeps %d, the readers %d", info.Prepared.Kept, info.Readers.Readers, err, mine.Kept, st.rd.stmts.counts().Kept)
	}
}

// The write-ahead log is emptied on purpose: every reader is taken, the log moved into
// the database, the readers let go. While a read is under way it gives up and says so.
func TestTheLogIsEmptiedOnPurpose(t *testing.T) {
	during(t, &logEmptiedWithin, logEmptiedWithin)
	st, ctx := withReaders(t, 2)
	fillTable(t, st, ctx)
	fill := func() {
		t.Helper()
		if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for i := 0; i < 400; i++ {
				if _, err := execSQL(ctx, tx, `INSERT OR REPLACE INTO fill_t (k, v) VALUES (?, ?)`, fmt.Sprintf("fill%d", i), strings.Repeat("x", 2000)); err != nil {
					return err
				}
			}
			return nil
		}); err != nil {
			t.Fatal(err)
		}
	}
	fill()
	if sizeOfFile(st.path+"-wal") == 0 {
		t.Fatal("the log is empty after a write: the test would prove nothing")
	}

	// A read is under way on one of the two readers.
	rows, err := querySQL(ctx, st.db, `SELECT k FROM fill_t`)
	if err != nil {
		t.Fatal(err)
	}
	if !rows.Next() {
		t.Fatal("no rows")
	}
	logEmptiedWithin = 100 * time.Millisecond
	if _, err := st.Checkpoint(ctx); err == nil {
		t.Fatal("the log was called emptied while a read was under way on it")
	}
	if info := st.readersInfo(); info.GaveUp != 1 || info.Emptied != 0 {
		t.Fatalf("after giving up once: %+v", info)
	}
	// (Giving up left the readers usable.)
	if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM fill_t`); err != nil {
		t.Fatal(err)
	}
	// (Giving up let go of the connection that writes as well.)
	soon, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	if _, err := execSQL(soon, st.db, `INSERT OR REPLACE INTO fill_t (k, v) VALUES ('after', 'giving up')`); err != nil {
		t.Fatalf("a write after an emptying that gave up: %v", err)
	}
	rows.Close()

	logEmptiedWithin = 5 * time.Second
	done, err := st.Checkpoint(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if size := sizeOfFile(st.path + "-wal"); size != 0 {
		t.Fatalf("after the emptying the log is %d bytes", size)
	}
	if done.Bytes < 400*2000 {
		t.Fatalf("the emptying says the log was %d bytes", done.Bytes)
	}
	if info := st.readersInfo(); info.Emptied != 1 || info.EmptiedAt.IsZero() || info.LastBytes != done.Bytes {
		t.Fatalf("after one emptying: %+v", info)
	}
	// Nothing was lost, and the readers read on.
	if n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM fill_t WHERE k LIKE 'fill%'`); err != nil || n != 400 {
		t.Fatalf("after the emptying: %d rows, %v", n, err)
	}
	// From inside a transaction it is refused: it would wait for the connection the
	// transaction holds.
	short, stop := context.WithTimeout(ctx, 3*time.Second)
	defer stop()
	if err := st.write(short, func(ctx context.Context, tx *sql.Tx) error {
		_, err := st.Checkpoint(ctx)
		return err
	}); err == nil || errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("an emptying of the log from inside a transaction was not refused at once: %v", err)
	}
}

// fillTable makes a table of the tests' own to write to.
func fillTable(t *testing.T, st *Store, ctx context.Context) {
	t.Helper()
	if _, err := st.db.ExecContext(ctx, `CREATE TABLE fill_t (k TEXT PRIMARY KEY, v TEXT)`); err != nil {
		t.Fatal(err)
	}
}

// Past its size the log is emptied by the store itself, with reads and writes going on.
func TestTheLogIsEmptiedWhenItIsLarge(t *testing.T) {
	during(t, &walEmptiedPast, 256<<10)
	during(t, &walLookedAtEvery, 20*time.Millisecond)
	st, ctx := withReaders(t, 2)

	stop := make(chan struct{})
	var wg sync.WaitGroup
	// Readers that never leave the log alone: without the emptying it only grows.
	for g := 0; g < 2; g++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings`); err != nil {
					t.Errorf("a read during the emptying: %v", err)
					return
				}
			}
		}()
	}
	largest := int64(0)
	deadline := time.Now().Add(20 * time.Second)
	for i := 0; st.readersInfo().Emptied < 3 && time.Now().Before(deadline); i++ {
		if err := st.SetSetting(ctx, fmt.Sprintf("k%d", i%50), strings.Repeat("y", 4000)); err != nil {
			t.Fatal(err)
		}
		largest = max(largest, sizeOfFile(st.path+"-wal"))
	}
	close(stop)
	wg.Wait()
	info := st.readersInfo()
	if info.Emptied < 3 {
		t.Fatalf("the log was emptied %d times in 20 s of writing past its size (gave up %d times)", info.Emptied, info.GaveUp)
	}
	// It was looked at every 20 ms: it never got far past the 256 KB it is emptied at.
	if largest > 16<<20 {
		t.Fatalf("the log grew to %d bytes", largest)
	}
}

// With the one connection (no readers: the default) the log is cut back too when it starts
// over. Only the readers set journal_size_limit, and without it SQLite never shrinks the
// log's file while the database is open: a VACUUM or a large first scan left a log the size
// of the database on the disk until the server stopped.
func TestTheLogIsCutBackWithoutReaders(t *testing.T) {
	during(t, &walEmptiedPast, 256<<10)
	st, ctx := withReaders(t, 0)
	fillTable(t, st, ctx)
	// 5 MB in one write: past SQLite's own emptying (1000 pages), done at its commit.
	if _, err := st.db.ExecContext(ctx, `INSERT INTO fill_t (k, v) VALUES ('large', hex(randomblob(2500000)))`); err != nil {
		t.Fatal(err)
	}
	if size := sizeOfFile(st.path + "-wal"); size < 4<<20 {
		t.Fatalf("the log is %d bytes after a write of 5 MB: the test wrote too little", size)
	}
	// The writes after it begin the log anew.
	for i := 0; i < 3; i++ {
		if err := st.SetSetting(ctx, fmt.Sprintf("k%d", i), "small"); err != nil {
			t.Fatal(err)
		}
	}
	if size := sizeOfFile(st.path + "-wal"); size > 1<<20 {
		t.Fatalf("the log is still %d bytes once it began anew (its limit is %d)", size, walEmptiedPast)
	}
}

// When the store closes the log is gone: the read-only side closes first, so the
// connection that writes is the last and SQLite empties the log with it.
func TestClosingWithReadersLeavesNoLog(t *testing.T) {
	t.Setenv("ROXY_DB_READERS", "3")
	path := t.TempDir() + "/c.db"
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := st.SetSetting(ctx, "k", strings.Repeat("z", 50000)); err != nil {
		t.Fatal(err)
	}
	var got string
	for i := 0; i < 8; i++ { // (every reader has been used)
		if _, err := st.GetSetting(ctx, "k", &got); err != nil {
			t.Fatal(err)
		}
	}
	if sizeOfFile(path+"-wal") == 0 {
		t.Fatal("the log is empty before the close: the test would prove nothing")
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	if size := sizeOfFile(path + "-wal"); size != 0 {
		t.Fatalf("after the close the log is %d bytes", size)
	}
	// And it opens again, with what was written.
	st, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.GetSetting(ctx, "k", &got); err != nil || len(got) != 50000 {
		t.Fatalf("after opening again: %d bytes, %v", len(got), err)
	}
}

// A store that is closed while reads are still coming leaves nothing beside its
// database: no read opens a connection after the one that writes has closed and taken
// the log's files with it.
func TestNothingAppearsBesideAClosedStore(t *testing.T) {
	t.Setenv("ROXY_DB_READERS", "4")
	ctx := context.Background()
	for round := 0; round < 40; round++ {
		dir := t.TempDir()
		st, err := Open(filepath.Join(dir, "c.db"))
		if err != nil {
			t.Fatal(err)
		}
		if err := st.SetSetting(ctx, "k", strings.Repeat("z", 20000)); err != nil {
			t.Fatal(err)
		}
		var wg sync.WaitGroup
		for g := 0; g < 8; g++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for {
					// (Until the store is closed under it: then every read is refused.)
					if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings`); err != nil {
						return
					}
				}
			}()
		}
		time.Sleep(time.Duration(round%5) * time.Millisecond)
		if err := st.Close(); err != nil {
			t.Fatal(err)
		}
		wg.Wait()
		files, err := os.ReadDir(dir)
		if err != nil {
			t.Fatal(err)
		}
		if len(files) != 1 || files[0].Name() != "c.db" {
			var names []string
			for _, f := range files {
				names = append(names, f.Name())
			}
			t.Fatalf("round %d: beside the closed database there is %v", round, names)
		}
	}
}

// readerPlans is how each of the read-only connections would run q (all of them are
// taken at once, so each is asked).
func readerPlans(t *testing.T, st *Store, ctx context.Context, q string) []string {
	t.Helper()
	var plans []string
	var held []*sql.Conn
	defer func() {
		for _, c := range held {
			c.Close()
		}
	}()
	for i := 0; i < st.rd.n; i++ {
		c, err := st.rd.db.Conn(ctx)
		if err != nil {
			t.Fatal(err)
		}
		held = append(held, c)
		rows, err := c.QueryContext(ctx, `EXPLAIN QUERY PLAN `+q)
		if err != nil {
			t.Fatal(err)
		}
		var lines []string
		for rows.Next() {
			var id, parent, unused int
			var detail string
			if err := rows.Scan(&id, &parent, &unused, &detail); err != nil {
				t.Fatal(err)
			}
			lines = append(lines, detail)
		}
		rows.Close()
		plans = append(plans, strings.Join(lines, " / "))
	}
	return plans
}

// every: each of plans names the index.
func every(plans []string, index string) bool {
	for _, p := range plans {
		if !strings.Contains(p, index) {
			return false
		}
	}
	return len(plans) > 0
}

// The statistics gathered on the writer are the ones every reader plans by: a
// connection reads them once, and would go on by the old ones.
func TestReadersPlanByTheNewStatistics(t *testing.T) {
	st, ctx := withReaders(t, 3)
	for _, q := range []string{
		`CREATE TABLE plan_t (id INTEGER PRIMARY KEY, a TEXT, b TEXT)`,
		`CREATE INDEX plan_a ON plan_t (a)`,
		`CREATE INDEX plan_b ON plan_t (b)`,
		// a tells 3,000 rows apart, b tells nothing apart.
		`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 3000)
			INSERT INTO plan_t (a, b) SELECT 'a' || i, 'same' FROM n`,
	} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	const q = `SELECT id FROM plan_t WHERE a = 'a7' AND b = 'same'`
	if plans := readerPlans(t, st, ctx, q); len(plans) != 3 || !every(plans, "plan_a") {
		t.Fatalf("with a telling the rows apart the readers plan %q", plans)
	}
	// The other way round now: a tells nothing apart, b everything.
	if _, err := st.db.ExecContext(ctx, `UPDATE plan_t SET a = 'same', b = 'b' || id`); err != nil {
		t.Fatal(err)
	}
	// (The same statement throughout: the planner goes by the value asked for as well.)
	if plans := readerPlans(t, st, ctx, q); !every(plans, "plan_a") {
		t.Fatalf("before the statistics were gathered again the readers plan %q: the test would prove nothing", plans)
	}
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	if plans := readerPlans(t, st, ctx, q); !every(plans, "plan_b") {
		t.Fatalf("after the statistics were gathered on the writer the readers still plan %q", plans)
	}
	// A statement kept prepared for the readers answers rightly across it.
	for i := 0; i < 4; i++ {
		n, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM plan_t WHERE a = 'same' AND b = ?`, "b7")
		if err != nil || n != 1 {
			t.Fatalf("run %d: %d rows, %v", i, n, err)
		}
		if i == 1 {
			settle(t, st)
			if err := st.Analyze(ctx); err != nil {
				t.Fatal(err)
			}
		}
	}
}

// New statistics wait for no read and hold none back: a read that is under way when they
// are gathered goes on, the gathering does not wait for it, and from the next statement
// on every reader plans by the new figures (the one that was busy too, once it is free).
func TestNewStatisticsWaitForNoRead(t *testing.T) {
	st, ctx := withReaders(t, 3)
	for _, q := range []string{
		`CREATE TABLE plan_t (id INTEGER PRIMARY KEY, a TEXT, b TEXT)`,
		`CREATE INDEX plan_a ON plan_t (a)`,
		`CREATE INDEX plan_b ON plan_t (b)`,
		`WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 3000)
			INSERT INTO plan_t (a, b) SELECT 'a' || i, 'same' FROM n`,
	} {
		if _, err := st.db.ExecContext(ctx, q); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	const q = `SELECT id FROM plan_t WHERE a = 'a7' AND b = 'same'`
	if plans := readerPlans(t, st, ctx, q); !every(plans, "plan_a") {
		t.Fatalf("to begin with the readers plan %q", plans)
	}
	if _, err := st.db.ExecContext(ctx, `UPDATE plan_t SET a = 'same', b = 'b' || id`); err != nil {
		t.Fatal(err)
	}
	// A read is under way on one reader, and stays so.
	rows, err := querySQL(ctx, st.db, `SELECT id FROM plan_t ORDER BY id`)
	if err != nil {
		t.Fatal(err)
	}
	if !rows.Next() {
		t.Fatal("no rows")
	}
	began := time.Now()
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	if took := time.Since(began); took > 3*time.Second {
		t.Fatalf("the statistics waited %v for a read that was under way", took)
	}
	// The read that was under way reads on to its end.
	n := 1
	for rows.Next() {
		n++
	}
	if err := endRows(rows); err != nil || n != 3000 {
		t.Fatalf("the read that was under way: %d rows, %v", n, err)
	}
	if plans := readerPlans(t, st, ctx, q); len(plans) != 3 || !every(plans, "plan_b") {
		t.Fatalf("after the statistics were gathered with a read under way the readers plan %q", plans)
	}
}

// A log that cannot be emptied (a read that does not end keeps it) is tried again later
// and later: each try holds every write back for as long as it waits for that read, so
// trying at every look would hold them back most of the time, for nothing.
func TestALogThatCannotBeEmptiedIsTriedLessAndLess(t *testing.T) {
	during(t, &walEmptiedPast, 64<<10)
	during(t, &walLookedAtEvery, 5*time.Millisecond)
	during(t, &logEmptiedWithin, 20*time.Millisecond)
	during(t, &emptiedAgainAtMost, 400*time.Millisecond)
	st, ctx := withReaders(t, 2)
	fillTable(t, st, ctx)
	// The read that does not end.
	if _, err := execSQL(ctx, st.db, `INSERT INTO fill_t (k, v) VALUES ('first', 'x')`); err != nil {
		t.Fatal(err)
	}
	rows, err := querySQL(ctx, st.db, `SELECT k FROM fill_t`)
	if err != nil {
		t.Fatal(err)
	}
	if !rows.Next() {
		t.Fatal("no rows")
	}
	write := func(i int) time.Duration {
		t.Helper()
		began := time.Now()
		if _, err := execSQL(ctx, st.db, `INSERT OR REPLACE INTO fill_t (k, v) VALUES (?, ?)`, fmt.Sprintf("k%d", i%40), strings.Repeat("w", 4000)); err != nil {
			t.Fatal(err)
		}
		return time.Since(began)
	}
	var slowest, held time.Duration
	until := time.Now().Add(1500 * time.Millisecond)
	for i := 0; time.Now().Before(until); i++ {
		took := write(i)
		slowest = max(slowest, took)
		if took > 10*time.Millisecond {
			held += took
		}
		time.Sleep(time.Millisecond)
	}
	info := st.readersInfo()
	if info.Emptied != 0 || info.GaveUp < 2 {
		t.Fatalf("with a read that does not end: emptied %d times, given up %d times (the test would prove nothing)", info.Emptied, info.GaveUp)
	}
	// Tried at every look it would have given up some fifty times in that second and a
	// half (a look every 5 ms, 20 ms waited each time); tried less and less: 10, 20, 40,
	// 80, 160, 320, 400 ms apart, some eight times.
	if info.GaveUp > 20 {
		t.Fatalf("the emptying gave up %d times in a second and a half: it is tried at every look", info.GaveUp)
	}
	if held > 750*time.Millisecond {
		t.Fatalf("writes were held back for %v of a second and a half (the slowest %v)", held, slowest)
	}
	if got := st.readersInfo().TriesAgain; got < 100*time.Millisecond {
		t.Fatalf("after %d tries that gave up the next is %v away: it is not tried later and later", info.GaveUp, got)
	}
	// The read ends: the log is emptied soon, and the waiting starts over. The next
	// time one gives up it is tried again as soon as the first time, not as late as the
	// last.
	rows.Close()
	for waited := 0; st.readersInfo().Emptied == 0; waited++ {
		if waited > 600 {
			t.Fatalf("the log was not emptied within three seconds of the read's end: %+v", st.readersInfo())
		}
		write(waited)
		time.Sleep(5 * time.Millisecond)
	}
	if got := st.readersInfo().TriesAgain; got != 0 {
		t.Fatalf("after an emptying that went through the next try is said to be %v away", got)
	}
	rows, err = querySQL(ctx, st.db, `SELECT k FROM fill_t`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	if !rows.Next() {
		t.Fatal("no rows")
	}
	gaveUp := st.readersInfo().GaveUp
	for waited := 0; st.readersInfo().GaveUp == gaveUp; waited++ {
		if waited > 600 {
			t.Fatalf("with a read that does not end again, the emptying never gave up: %+v", st.readersInfo())
		}
		write(waited)
		time.Sleep(2 * time.Millisecond)
	}
	if got := st.readersInfo().TriesAgain; got == 0 || got > 100*time.Millisecond {
		t.Fatalf("the first try to give up after one that went through waits %v for the next: the waiting did not start over", got)
	}
}

// A store whose reader is busy with a read that does not end still closes: it waits for
// it only so long, says so, and refuses what comes after.
func TestClosingDoesNotWaitForEverForAReadThatDoesNotEnd(t *testing.T) {
	during(t, &readersTakenWithin, 150*time.Millisecond)
	t.Setenv("ROXY_DB_READERS", "2")
	ctx := context.Background()
	st, err := Open(filepath.Join(t.TempDir(), "c.db"))
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting(ctx, "k", 1); err != nil {
		t.Fatal(err)
	}
	rows, err := querySQL(ctx, st.db, `SELECT key FROM settings`)
	if err != nil {
		t.Fatal(err)
	}
	if !rows.Next() {
		t.Fatal("no rows")
	}
	closed := make(chan error, 1)
	began := time.Now()
	go func() { closed <- st.Close() }()
	select {
	case err := <-closed:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("closing the store is still waiting for a read that does not end")
	}
	if took := time.Since(began); took < 100*time.Millisecond {
		t.Fatalf("closing took %v: it did not wait for the read at all", took)
	}
	// Nothing new is begun on a store that is closed, on either side.
	if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings`); err == nil {
		t.Fatal("a read was begun on a store that is closed")
	}
	if err := st.SetSetting(ctx, "k", 2); err == nil {
		t.Fatal("a write was begun on a store that is closed")
	}
	if got := st.readersInfo(); got.Open > 1 {
		t.Fatalf("after closing, %d read-only connections are open (the one that was busy may be)", got.Open)
	}
	// The read that was under way ends without harm, and its connection goes with it.
	for rows.Next() {
	}
	rows.Close()
	if got := st.readersInfo(); got.Open != 0 {
		t.Fatalf("after the last read ended %d read-only connections are still open", got.Open)
	}
}

// Many readers and writers at once, the log emptied and the statistics gathered while
// they run: no statement fails, and nothing waits for ever. (Run with -race.)
func TestReadersAndWritersTogether(t *testing.T) {
	during(t, &walEmptiedPast, 128<<10)
	during(t, &walLookedAtEvery, 10*time.Millisecond)
	st, ctx := withReaders(t, 4)
	fillTable(t, st, ctx)
	ctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	var wg sync.WaitGroup
	errs := make(chan error, 64)
	for g := 0; g < 12; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			key := fmt.Sprintf("k%d", g)
			for i := 0; i < 150; i++ {
				var err error
				switch (g + i) % 5 {
				case 0:
					err = st.SetSetting(ctx, key, strings.Repeat("v", 1500))
				case 1:
					err = st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
						if _, err := execSQL(ctx, tx, `INSERT OR REPLACE INTO fill_t (k, v) VALUES (?, ?)`, key, strings.Repeat("w", 3000)); err != nil {
							return err
						}
						_, _, err := one(ctx, tx, value[int], `SELECT COUNT(*) FROM fill_t`)
						return err
					})
				case 2:
					err = st.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
						_, err := all(ctx, tx, value[string], `SELECT key FROM settings ORDER BY key`)
						return err
					})
				case 3:
					if i%50 == 3 {
						err = st.Analyze(ctx)
					} else {
						_, err = all(ctx, st.db, value[string], `SELECT key FROM settings WHERE key LIKE ?`, "k%")
					}
				default:
					var got string
					_, err = st.GetSetting(ctx, key, &got)
				}
				if err != nil {
					errs <- fmt.Errorf("goroutine %d, step %d: %w", g, i, err)
					return
				}
			}
		}(g)
	}
	wg.Wait()
	select {
	case err := <-errs:
		t.Fatal(err)
	default:
	}
	if info := st.readersInfo(); info.Emptied < 1 {
		t.Fatalf("the log was never emptied while they ran: %+v", info)
	}
}
