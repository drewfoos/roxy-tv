package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"
)

// otherHandle is a second way into the same database file, as another process (or, one
// day, another connection of this one) has: it does not wait when the database is busy.
func otherHandle(t *testing.T, st *Store) *sql.DB {
	t.Helper()
	db, err := sql.Open("sqlite", "file:"+st.path+"?_pragma=busy_timeout(0)")
	if err != nil {
		t.Fatal(err)
	}
	db.SetMaxOpenConns(1)
	t.Cleanup(func() { db.Close() })
	return db
}

func settingsCount(t *testing.T, ctx context.Context, r runner) int {
	t.Helper()
	n, _, err := one(ctx, r, value[int], `SELECT COUNT(*) FROM settings WHERE key LIKE 'tx.%'`)
	if err != nil {
		t.Fatal(err)
	}
	return n
}

// write: everything or nothing.
func TestWriteIsAllOrNothing(t *testing.T) {
	st, _, ctx := openTest(t)
	put := func(ctx context.Context, tx *sql.Tx, key string) error {
		_, err := execSQL(ctx, tx, `INSERT INTO settings (key, value, updated_at) VALUES (?, '1', 'now')`, key)
		return err
	}
	// Returned nil: both rows are there.
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := put(ctx, tx, "tx.a"); err != nil {
			return err
		}
		return put(ctx, tx, "tx.b")
	}); err != nil {
		t.Fatal(err)
	}
	if n := settingsCount(t, ctx, st.db); n != 2 {
		t.Fatalf("%d rows after a write that returned nil, want 2", n)
	}
	// Returned an error after its first statement: nothing of it stays, and the error is
	// the one it returned.
	boom := errors.New("the second step failed")
	err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := put(ctx, tx, "tx.c"); err != nil {
			return err
		}
		return boom
	})
	if !errors.Is(err, boom) {
		t.Fatalf("the write's error is %v", err)
	}
	if n := settingsCount(t, ctx, st.db); n != 2 {
		t.Fatalf("%d rows after a write that failed half-way, want the 2 from before", n)
	}
	// A statement of its own that fails (the same key twice): nothing stays either.
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := put(ctx, tx, "tx.d"); err != nil {
			return err
		}
		return put(ctx, tx, "tx.d")
	}); err == nil {
		t.Fatal("a write whose statement failed returned nil")
	}
	// Panicked: nothing stays, the panic goes on up, and the connection is free again.
	func() {
		defer func() {
			if r := recover(); r != "gone wrong" {
				t.Fatalf("the panic that came out of the write: %v", r)
			}
		}()
		_ = st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			if err := put(ctx, tx, "tx.e"); err != nil {
				return err
			}
			panic("gone wrong")
		})
	}()
	// The caller left half-way: nothing stays.
	gone, cancel := context.WithCancel(ctx)
	if err := st.write(gone, func(ctx context.Context, tx *sql.Tx) error {
		if err := put(ctx, tx, "tx.f"); err != nil {
			return err
		}
		cancel()
		return nil
	}); err == nil {
		t.Fatal("a write whose caller left before the end returned nil")
	}
	if n := settingsCount(t, ctx, st.db); n != 2 {
		t.Fatalf("%d rows after writes that failed, panicked and were abandoned, want 2", n)
	}
}

// write holds the database for writing from its first moment; view does not, and sees
// one state of it however long it looks.
func TestWriteBeginsAsAWriterAndViewLooksAtOneMoment(t *testing.T) {
	st, _, ctx := openTest(t)
	other := otherHandle(t, st)
	busy := func() bool {
		t.Helper()
		_, err := other.ExecContext(ctx, `INSERT INTO settings (key, value, updated_at) VALUES (?, '1', 'now')`, fmt.Sprintf("tx.other.%d", time.Now().UnixNano()))
		if err == nil {
			return false
		}
		if !strings.Contains(err.Error(), "locked") && !strings.Contains(strings.ToLower(err.Error()), "busy") {
			t.Fatalf("the other handle's write failed otherwise: %v", err)
		}
		return true
	}
	if busy() {
		t.Fatal("the database is busy with nothing going on")
	}
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// Nothing written yet, and already nobody else can write.
		if !busy() {
			t.Error("another writer got in while a write was open and had not written yet: it did not begin as a writer")
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if err := st.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		before := settingsCount(t, ctx, tx)
		if busy() {
			t.Error("a view kept another writer out")
		}
		if after := settingsCount(t, ctx, tx); after != before {
			t.Errorf("a view saw %d rows, then %d: it is not looking at one moment", before, after)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if n := settingsCount(t, ctx, st.db); n != 2 {
		t.Fatalf("%d rows written by the other handle are seen afterwards, want 2", n)
	}
}

// A statement run on the database from inside a transaction would wait for ever for the
// one connection, which the transaction holds. It is refused at once instead.
func TestAStatementOutsideItsTransactionIsRefused(t *testing.T) {
	st, _, ctx := openTest(t)
	done := make(chan error, 1)
	go func() {
		done <- st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			if _, err := execSQL(ctx, st.db, `DELETE FROM settings`); !errors.Is(err, errOutsideTx) {
				return fmt.Errorf("a write on the database inside the transaction: %v", err)
			}
			if _, err := querySQL(ctx, st.db, `SELECT key FROM settings`); !errors.Is(err, errOutsideTx) {
				return fmt.Errorf("a read on the database inside the transaction: %v", err)
			}
			var n int
			if err := queryRowSQL(ctx, st.db, `SELECT COUNT(*) FROM settings`).Scan(&n); err == nil {
				return errors.New("a one-row read on the database inside the transaction went through")
			}
			if err := st.write(ctx, func(context.Context, *sql.Tx) error { return nil }); err == nil {
				return errors.New("a transaction inside a transaction went through")
			}
			// On the transaction itself everything works.
			return queryRowSQL(ctx, tx, `SELECT COUNT(*) FROM settings`).Scan(&n)
		})
	}()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("a statement on the database from inside a transaction is still waiting for the connection")
	}
	// Outside a transaction the same context-free calls are fine.
	if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM settings`); err != nil {
		t.Fatal(err)
	}
}

// all and one: the rows, "none" told from an error, and a read cut short never taken
// for a whole answer.
func TestReadingRows(t *testing.T) {
	st, _, ctx := openTest(t)
	for i := 0; i < 500; i++ {
		if err := st.SetSetting(ctx, fmt.Sprintf("tx.%03d", i), i); err != nil {
			t.Fatal(err)
		}
	}
	keys, err := all(ctx, st.db, value[string], `SELECT key FROM settings WHERE key LIKE 'tx.%' ORDER BY key`)
	if err != nil || len(keys) != 500 || keys[0] != "tx.000" || keys[499] != "tx.499" {
		t.Fatalf("%d keys (%v), err %v", len(keys), keys[:min(len(keys), 2)], err)
	}
	if none, err := all(ctx, st.db, value[string], `SELECT key FROM settings WHERE key = ?`, "nobody"); err != nil || len(none) != 0 {
		t.Fatalf("no rows: %v, %v", none, err)
	}
	if v, found, err := one(ctx, st.db, value[string], `SELECT value FROM settings WHERE key = ?`, "tx.007"); err != nil || !found || v != "7" {
		t.Fatalf("one row: %q %v %v", v, found, err)
	}
	if v, found, err := one(ctx, st.db, value[string], `SELECT value FROM settings WHERE key = ?`, "nobody"); err != nil || found || v != "" {
		t.Fatalf("no row: %q %v %v", v, found, err)
	}
	if _, found, err := one(ctx, st.db, value[string], `SELECT value FROM no_such_table`); err == nil || found {
		t.Fatalf("a statement that fails: found %v, err %v", found, err)
	}
	// A row that cannot be read stops the reading with its error.
	bad := errors.New("this row is not what was expected")
	if got, err := all(ctx, st.db, func(row) (string, error) { return "", bad }, `SELECT key FROM settings`); !errors.Is(err, bad) || got != nil {
		t.Fatalf("a row that could not be read: %v, %v", got, err)
	}
	// The caller leaves while the rows are read: an error, never the rows read so far.
	gone, cancel := context.WithCancel(ctx)
	read := 0
	got, err := all(gone, st.db, func(r row) (string, error) {
		if read++; read == 3 {
			cancel()
		}
		return value[string](r)
	}, `SELECT key FROM settings WHERE key LIKE 'tx.%' ORDER BY key`)
	if err == nil || got != nil {
		t.Fatalf("a read cut short after %d rows answered %d rows and err %v", read, len(got), err)
	}
	// each: every row in order; an error of the row's stops it and is its answer; a read
	// cut short is an error; errEnough stops it with none.
	var seen []string
	note := func(r row) error {
		k, err := value[string](r)
		seen = append(seen, k)
		return err
	}
	if err := each(ctx, st.db, note, `SELECT key FROM settings WHERE key LIKE 'tx.%' ORDER BY key`); err != nil || len(seen) != 500 || seen[499] != "tx.499" {
		t.Fatalf("each read %d rows, err %v", len(seen), err)
	}
	if err := each(ctx, st.db, func(row) error { return bad }, `SELECT key FROM settings`); !errors.Is(err, bad) {
		t.Fatalf("each with a row that could not be read: %v", err)
	}
	seen = nil
	if err := each(ctx, st.db, func(r row) error {
		if err := note(r); err != nil {
			return err
		}
		if len(seen) == 3 {
			return errEnough
		}
		return nil
	}, `SELECT key FROM settings WHERE key LIKE 'tx.%' ORDER BY key`); err != nil || len(seen) != 3 {
		t.Fatalf("each told it had enough after 3 rows read %d and answered %v", len(seen), err)
	}
	gone, cancel = context.WithCancel(ctx)
	seen = nil
	// The caller leaves after a row was read whole: the row's function has no error to
	// give, and only the look at how the reading ended can say that it was cut short.
	if err := each(gone, st.db, func(r row) error {
		if err := note(r); err != nil {
			return err
		}
		if len(seen) == 2 {
			cancel()
			time.Sleep(50 * time.Millisecond) // (the rows are closed for the caller who left)
		}
		return nil
	}, `SELECT key FROM settings WHERE key LIKE 'tx.%' ORDER BY key`); err == nil || len(seen) != 2 {
		t.Fatalf("each answered %v for a read cut short after %d rows", err, len(seen))
	}
}

// What the helpers cost: a one-row read through one() against the same read written out.
func BenchmarkOneRow(b *testing.B) {
	st, err := Open(b.TempDir() + "/b.db")
	if err != nil {
		b.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	if err := st.SetSetting(ctx, "bench", "x"); err != nil {
		b.Fatal(err)
	}
	const q = `SELECT value FROM settings WHERE key = ?`
	b.Run("written out", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			var v string
			if err := st.db.QueryRowContext(ctx, q, "bench").Scan(&v); err != nil {
				b.Fatal(err)
			}
		}
	})
	b.Run("one", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if _, found, err := one(ctx, st.db, value[string], q, "bench"); err != nil || !found {
				b.Fatal(err)
			}
		}
	})
	b.Run("all", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if got, err := all(ctx, st.db, value[string], q, "bench"); err != nil || len(got) != 1 {
				b.Fatal(err)
			}
		}
	})
}

// The older form of a transaction (begin, a deferred Rollback, Commit) refuses a
// statement sent to the database from inside it just the same.
func TestAnOlderTransactionRefusesAStatementOutsideIt(t *testing.T) {
	st, _, ctx := openTest(t)
	done := make(chan error, 1)
	go func() {
		txCtx, tx, err := st.begin(ctx)
		if err != nil {
			done <- err
			return
		}
		defer tx.Rollback()
		if _, err := execSQL(txCtx, st.db, `DELETE FROM settings`); !errors.Is(err, errOutsideTx) {
			done <- fmt.Errorf("a statement on the database inside the transaction: %v", err)
			return
		}
		if _, _, err := st.begin(txCtx); err == nil {
			done <- errors.New("a transaction inside a transaction went through")
			return
		}
		if _, err := execSQL(txCtx, tx, `INSERT INTO settings (key, value, updated_at) VALUES ('tx.old', '1', 'now')`); err != nil {
			done <- err
			return
		}
		done <- tx.Commit()
	}()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("a statement on the database from inside a transaction is still waiting for the connection")
	}
	if n := settingsCount(t, ctx, st.db); n != 1 {
		t.Fatalf("%d rows after the transaction, want the 1 it wrote", n)
	}
}
