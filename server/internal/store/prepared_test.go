package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"
)

// keptOn is the statements kept prepared, on the connection that writes and on the
// read-only ones together: these tests hold whichever side a statement goes to (the
// suite is run with ROXY_DB_READERS set as well).
func keptOn(st *Store) StatementsKept {
	n := st.stmts.counts()
	if st.rd != nil {
		r := st.rd.stmts.counts()
		n.Kept, n.Prepared, n.Reused, n.Evicted, n.Failed = n.Kept+r.Kept, n.Prepared+r.Prepared, n.Reused+r.Reused, n.Evicted+r.Evicted, n.Failed+r.Failed
	}
	return n
}

// reads is the statements kept on the side a read goes to.
func reads(st *Store) *statements {
	if st.rd != nil {
		return st.rd.stmts
	}
	return st.stmts
}

// settle waits for the statements in line to be prepared.
func settle(t testing.TB, st *Store) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	st.stmts.settled(ctx)
	if st.rd != nil {
		st.rd.stmts.settled(ctx)
	}
	if ctx.Err() != nil {
		t.Fatal("statements are still waiting to be prepared after ten seconds")
	}
}

// A statement that is run again is prepared once and then only run; one that is run
// once is not, and neither is anything but a read or a write of rows.
func TestAStatementRunAgainIsKeptPrepared(t *testing.T) {
	st, _, ctx := openTest(t)
	settle(t, st)
	start := keptOn(st)
	const q = `SELECT COUNT(*) FROM settings WHERE key = ?`
	count := func(key string) int {
		t.Helper()
		n, _, err := one(ctx, st.db, value[int], q, key)
		if err != nil {
			t.Fatal(err)
		}
		return n
	}
	count("a") // seen once: nothing is prepared for it
	settle(t, st)
	if got := keptOn(st); got.Prepared != start.Prepared {
		t.Fatalf("a statement run once was prepared (%+v, was %+v)", got, start)
	}
	count("a") // run again: put in line, prepared behind this run
	settle(t, st)
	after := keptOn(st)
	if after.Prepared != start.Prepared+1 || after.Kept != start.Kept+1 {
		t.Fatalf("a statement run twice: %+v, was %+v", after, start)
	}
	for i := 0; i < 5; i++ {
		if count("a") != 0 {
			t.Fatal("the kept statement answers wrongly")
		}
	}
	if err := st.SetSetting(ctx, "a", 1); err != nil {
		t.Fatal(err)
	}
	if count("a") != 1 || count("b") != 0 {
		t.Fatal("the kept statement does not see what was written, or does not take its value")
	}
	if got := keptOn(st); got.Reused < after.Reused+7 || got.Prepared != after.Prepared+0 && got.Prepared > after.Prepared+2 {
		t.Fatalf("seven more runs reused the statement %d times (%+v)", got.Reused-after.Reused, got)
	}
	// Not kept, however often they are run: what is not a read or a write of rows.
	before := keptOn(st)
	for i := 0; i < 5; i++ {
		var n int
		if err := queryRowSQL(ctx, st.db, `PRAGMA page_count`).Scan(&n); err != nil || n == 0 {
			t.Fatalf("the page count: %d (%v)", n, err)
		}
		if _, err := execSQL(ctx, st.db, `ANALYZE settings`); err != nil {
			t.Fatal(err)
		}
		settle(t, st)
	}
	if got := keptOn(st); got.Prepared != before.Prepared || got.Kept != before.Kept {
		t.Fatalf("a PRAGMA or an ANALYZE run five times was kept prepared: %+v, was %+v", got, before)
	}
	for _, q := range []SQL{`PRAGMA page_count`, `ANALYZE settings`, `  pragma freelist_count`, ``, `VACUUM`} {
		if keepable(q) {
			t.Errorf("%q would be kept prepared", q)
		}
	}
	for _, q := range []SQL{`SELECT 1`, "\n\t\tselect 1", `INSERT INTO t VALUES (1)`, `UPDATE t SET a = 1`, `DELETE FROM t`, "WITH RECURSIVE c(x) AS (SELECT 1) SELECT x FROM c", "with\nc AS (SELECT 1) SELECT * FROM c"} {
		if !keepable(q) {
			t.Errorf("%q would not be kept prepared", q)
		}
	}
	if keepable(`WITHOUT`) || keepable(`SELEC`) {
		t.Error("a word that only begins like one of them is taken for it")
	}
}

// A statement is never prepared on the path of the caller that runs it: inside a
// transaction that caller holds the store's one connection, and preparing would wait for
// it for ever. It is prepared behind the transaction, and the next transaction uses it,
// bound to itself; what a transaction that failed wrote through it is taken back.
func TestStatementsAreKeptAcrossTransactionsAndNeverPreparedInsideOne(t *testing.T) {
	st, _, ctx := openTest(t)
	settle(t, st)
	const put = `INSERT INTO settings (key, value, updated_at) VALUES (?, 'v', 'now')`
	const have = `SELECT COUNT(*) FROM settings WHERE key LIKE 'kept.%'`
	done := make(chan error, 1)
	go func() {
		done <- st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
			for i := 0; i < 50; i++ { // (run again and again while the transaction holds the connection)
				if _, err := execSQL(ctx, tx, put, fmt.Sprintf("kept.a%d", i)); err != nil {
					return err
				}
				if n, _, err := one(ctx, tx, value[int], have); err != nil || n != i+1 {
					return fmt.Errorf("after %d rows the transaction counts %d (%v)", i+1, n, err)
				}
			}
			return nil
		})
	}()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("a transaction that ran a statement twice is still waiting: the statement was prepared on its own path")
	}
	settle(t, st)
	kept := keptOn(st)
	if kept.Prepared < 2 {
		t.Fatalf("the two statements the transaction ran again and again were not prepared behind it: %+v", kept)
	}
	// The next transaction runs them prepared, bound to itself once each.
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for i := 0; i < 20; i++ {
			if _, err := execSQL(ctx, tx, put, fmt.Sprintf("kept.b%d", i)); err != nil {
				return err
			}
		}
		n, _, err := one(ctx, tx, value[int], have)
		if err != nil || n != 70 {
			return fmt.Errorf("the second transaction counts %d (%v)", n, err)
		}
		if in, _ := ctx.Value(inTx{}).(*inTransaction); in == nil || len(in.bound) != 2 {
			return fmt.Errorf("the transaction bound %d statements to itself, want the 2 it ran", len(in.bound))
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	// Each of the two was asked of the store once for the whole transaction, however
	// often it ran in it.
	if got := keptOn(st); got.Reused != kept.Reused+2 {
		t.Fatalf("the second transaction asked for the kept statements %d times, want once each of the 2: %+v, was %+v", got.Reused-kept.Reused, got, kept)
	}
	// A transaction that fails takes back what it wrote through a kept statement.
	boom := errors.New("no")
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, put, "kept.c"); err != nil {
			return err
		}
		return boom
	}); !errors.Is(err, boom) {
		t.Fatal(err)
	}
	if n, _, err := one(ctx, st.db, value[int], have); err != nil || n != 70 {
		t.Fatalf("%d rows after a transaction that failed, want 70 (%v)", n, err)
	}
	// And the older form of a transaction uses them the same way.
	txCtx, tx, err := st.begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := execSQL(txCtx, tx, put, "kept.d"); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	if n, _, _ := one(ctx, st.db, value[int], have); n != 71 {
		t.Fatalf("%d rows after the older form of a transaction, want 71", n)
	}
}

// What is kept is bounded: the statement used longest ago makes room, and still runs.
func TestTheStatementsKeptAreBounded(t *testing.T) {
	during(t, &statementsKept, 8)
	st, _, ctx := openTest(t)
	settle(t, st)
	run := func(i int) {
		t.Helper()
		n, _, err := one(ctx, st.db, value[int], `SELECT `+sqlInt(int64(i))+` + COUNT(*) FROM settings WHERE key = ?`, "nobody")
		if err != nil || n != i {
			t.Fatalf("statement %d answered %d (%v)", i, n, err)
		}
	}
	for round := 0; round < 3; round++ {
		for i := 0; i < 30; i++ {
			run(i)
			run(i)
			settle(t, st)
		}
	}
	got := keptOn(st)
	if got.Kept > 8 || got.Evicted == 0 || got.Prepared < 30 {
		t.Fatalf("with room for 8: %+v", got)
	}
}

// A statement that cannot be prepared goes on being run as text, says what is wrong with
// it each time, and is not asked for again and again.
func TestAStatementThatCannotBePreparedIsStillRun(t *testing.T) {
	st, _, ctx := openTest(t)
	settle(t, st)
	start := keptOn(st)
	for i := 0; i < 20; i++ {
		if _, _, err := one(ctx, st.db, value[int], `SELECT COUNT(*) FROM no_such_table WHERE x = ?`, 1); err == nil {
			t.Fatal("a statement on a table that is not there went through")
		}
		settle(t, st)
	}
	if got := keptOn(st); got.Prepared != start.Prepared || got.Kept != start.Kept {
		t.Fatalf("a statement that cannot be prepared was kept: %+v, was %+v", got, start)
	}
	// Tried a few times (the first failure may have been the moment's), then left alone
	// however often it is run.
	if got := keptOn(st); len(reads(st).waiting) != 1 || got.Failed != start.Failed+prepareTries || len(reads(st).tried) != 0 {
		t.Fatalf("a statement that cannot be prepared was tried %d times in twenty runs, want %d (%d noted as asked for, %d as to be tried again)",
			got.Failed-start.Failed, prepareTries, len(reads(st).waiting), len(reads(st).tried))
	}
}

// A statement that could not be prepared once (the connection was held for longer than
// the preparing waits, say) is prepared at a later run, and kept from then on.
func TestAStatementThatCouldNotBePreparedOnceIsTriedAgain(t *testing.T) {
	st, _, ctx := openTest(t)
	settle(t, st)
	const q = `SELECT COUNT(*) FROM made_later WHERE x = ?`
	run := func() error {
		_, _, err := one(ctx, st.db, value[int], q, 1)
		settle(t, st)
		return err
	}
	start := keptOn(st)
	for i := 0; i < 2; i++ { // (seen, then put in line: its table is not there yet)
		if run() == nil {
			t.Fatal("a statement on a table that is not there went through")
		}
	}
	if got := keptOn(st); got.Failed != start.Failed+1 {
		t.Fatalf("after two runs it was tried %d times", got.Failed-start.Failed)
	}
	if _, err := st.db.ExecContext(ctx, `CREATE TABLE made_later (x)`); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		if err := run(); err != nil {
			t.Fatal(err)
		}
	}
	got := keptOn(st)
	if got.Prepared != start.Prepared+1 || got.Kept != start.Kept+1 {
		t.Fatalf("what could not be prepared once was not prepared at a later run: %+v, was %+v", got, start)
	}
	if err := run(); err != nil || keptOn(st).Reused != got.Reused+1 {
		t.Fatalf("and is not run as the kept one after: %v, %+v", err, keptOn(st))
	}
}

// A statement is not closed under a run that has it. Between a run's looking a statement
// up and running it, the statement may have to make room for another: the run then found
// it closed, and a write that had nothing wrong with it failed. It is closed when the
// run that has it lets it go.
func TestAStatementIsNotClosedUnderARunThatHasIt(t *testing.T) {
	during(t, &statementsKept, 2)
	st, _, ctx := openTest(t)
	settle(t, st)
	run := func(q SQL) {
		t.Helper()
		for i := 0; i < 2; i++ {
			if _, _, err := one(ctx, st.db, value[int], q, "a"); err != nil {
				t.Fatal(err)
			}
			settle(t, st)
		}
	}
	const q = `SELECT COUNT(*) FROM settings WHERE key = ? AND value <> 'held by a run'`
	run(q)
	p := reads(st)
	// A run has looked it up and not yet run it.
	held := p.take(q)
	if held == nil {
		t.Fatal("a statement run twice is not kept")
	}
	before := p.counts()
	run(`SELECT COUNT(*) FROM settings WHERE key = ? AND value <> 'second'`)
	run(`SELECT COUNT(*) FROM settings WHERE key = ? AND value <> 'third'`)
	if got := p.counts(); got.Evicted != before.Evicted+1 || got.Kept != 2 {
		t.Fatalf("two more statements in a room for two: %+v, was %+v", got, before)
	}
	if p.take(q) != nil {
		t.Fatal("the statement that made room is still handed out")
	}
	var n int
	if err := held.stmt.QueryRowContext(ctx, "a").Scan(&n); err != nil {
		t.Fatalf("the statement was closed under the run that had it: %v", err)
	}
	p.release(held)
	// The run is over: now it is closed (it is not left open for good).
	if err := held.stmt.QueryRowContext(ctx, "a").Scan(&n); err == nil {
		t.Fatal("the statement that made room was never closed")
	}
	// The same when the store closes with a run under way: closed when that run is over.
	run(q)
	held = p.take(q)
	if held == nil {
		t.Fatal("not kept again")
	}
	p.close()
	if held.users != 1 || !held.gone {
		t.Fatalf("a statement a run has, at the store's closing: %+v", held)
	}
	if err := held.stmt.QueryRowContext(ctx, "a").Scan(&n); err != nil {
		t.Fatalf("the statement was closed under the run that had it when the store's statements were closed: %v", err)
	}
	p.release(held)
	if err := held.stmt.QueryRowContext(ctx, "a").Scan(&n); err == nil {
		t.Fatal("after the store closed and its run was over the statement is still open")
	}
}

// A kept statement goes on answering rightly when the schema changes under it and when
// the planner's statistics are gathered: SQLite plans it again by itself.
func TestAKeptStatementFollowsTheSchemaAndTheStatistics(t *testing.T) {
	st, _, ctx := openTest(t)
	if _, err := st.db.ExecContext(ctx, `CREATE TABLE kept_t (id INTEGER PRIMARY KEY, kind TEXT, who TEXT)`); err != nil {
		t.Fatal(err)
	}
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for i := 0; i < 3000; i++ {
			if _, err := execSQL(ctx, tx, `INSERT INTO kept_t (kind, who) VALUES ('same', ?)`, fmt.Sprintf("w%d", i%300)); err != nil {
				return err
			}
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	const q = `SELECT COUNT(*) FROM kept_t WHERE kind = 'same' AND who = ?`
	count := func() int {
		t.Helper()
		n, _, err := one(ctx, st.db, value[int], q, "w7")
		if err != nil {
			t.Fatal(err)
		}
		return n
	}
	count()
	count()
	settle(t, st)
	kept := keptOn(st)
	if count() != 10 {
		t.Fatal("the kept statement answers wrongly")
	}
	for _, change := range []string{`CREATE INDEX kept_kind ON kept_t (kind)`, `CREATE INDEX kept_who ON kept_t (who)`, `ALTER TABLE kept_t ADD COLUMN more TEXT`} {
		if _, err := st.db.ExecContext(ctx, change); err != nil {
			t.Fatal(err)
		}
		if count() != 10 {
			t.Fatalf("after %q the kept statement answers wrongly", change)
		}
	}
	if err := st.Analyze(ctx); err != nil {
		t.Fatal(err)
	}
	if count() != 10 {
		t.Fatal("after the statistics were gathered the kept statement answers wrongly")
	}
	if got := keptOn(st); got.Reused < kept.Reused+5 {
		t.Fatalf("the statement was not the kept one through the changes: %+v, was %+v", got, kept)
	}
}

// Many callers and transactions at once, with little room (run with the race detector);
// and closing the store stops the preparing.
func TestKeptStatementsUnderManyCallers(t *testing.T) {
	during(t, &statementsKept, 6)
	st, err := Open(t.TempDir() + "/k.db")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for i := 0; i < 60; i++ {
				q := `SELECT ` + sqlInt(int64(i%12)) + ` + COUNT(*) FROM settings WHERE key = ?`
				if g%2 == 0 {
					if n, _, err := one(ctx, st.db, value[int], q, "x"); err != nil || n != i%12 {
						t.Errorf("answered %d (%v)", n, err)
						return
					}
					continue
				}
				if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
					n, _, err := one(ctx, tx, value[int], q, "x")
					if err == nil && n != i%12 {
						err = fmt.Errorf("answered %d", n)
					}
					return err
				}); err != nil {
					t.Error(err)
					return
				}
			}
		}(g)
	}
	wg.Wait()
	closed := make(chan error, 1)
	go func() { closed <- st.Close() }()
	select {
	case err := <-closed:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("closing the store is still waiting for the statements' goroutine")
	}
	// After it, nothing is prepared and a statement is refused by the closed database.
	if st.stmts.take(`SELECT 1 + ?`) != nil {
		t.Fatal("a closed store hands out a prepared statement")
	}
}

// ROXY_DB_PREPARED=0 turns the keeping off: every statement is handed over as text, and
// answers the same.
func TestKeptStatementsCanBeTurnedOff(t *testing.T) {
	t.Setenv("ROXY_DB_PREPARED", "0")
	st, err := Open(t.TempDir() + "/off.db")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	for i := 0; i < 5; i++ {
		if err := st.SetSetting(ctx, "k", i); err != nil {
			t.Fatal(err)
		}
		var v int
		if ok, err := st.GetSetting(ctx, "k", &v); err != nil || !ok || v != i {
			t.Fatalf("read back %d (%v, %v), want %d", v, ok, err, i)
		}
	}
	if err := st.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := execSQL(ctx, tx, `DELETE FROM settings WHERE key = ?`, "k")
		return err
	}); err != nil {
		t.Fatal(err)
	}
	info, err := st.DatabaseInfo(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if st.stmts != nil || info.PreparedOn || info.Prepared != (StatementsKept{}) {
		t.Fatalf("with the switch off: %+v, on=%v", info.Prepared, info.PreparedOn)
	}
}
