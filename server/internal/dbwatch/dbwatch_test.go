package dbwatch

import (
	"context"
	"database/sql"
	"database/sql/driver"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"modernc.org/sqlite"
)

// open is a database of the product's driver with a watch around it.
func open(t *testing.T, maxTexts int) (*sql.DB, *Watch) {
	t.Helper()
	c, err := sqlite.NewConnector("file:" + filepath.Join(t.TempDir(), "w.db") + "?_pragma=journal_mode(WAL)")
	if err != nil {
		t.Fatal(err)
	}
	w := New(maxTexts)
	db := sql.OpenDB(w.Connector(c))
	db.SetMaxOpenConns(1)
	t.Cleanup(func() { db.Close() })
	if _, err := db.Exec(`CREATE TABLE t (id TEXT PRIMARY KEY, n INTEGER, note TEXT)`); err != nil {
		t.Fatal(err)
	}
	return db, w
}

// of is the record kept for a statement's text, nil for none.
func of(w *Watch, text string) *Stat {
	for _, s := range w.Snapshot().Stats {
		if s.Text == text {
			return &s
		}
	}
	return nil
}

func TestAListOfAnyLengthIsOneText(t *testing.T) {
	for _, c := range []struct{ in, want string }{
		{`SELECT x FROM t WHERE id IN (?,?,?)`, `SELECT x FROM t WHERE id IN (?…)`},
		{`SELECT x FROM t WHERE id IN (?, ?, ?, ?) AND n = ?`, `SELECT x FROM t WHERE id IN (?…) AND n = ?`},
		{`SELECT x FROM t WHERE id IN (?)`, `SELECT x FROM t WHERE id IN (?)`},
		{`INSERT INTO t VALUES (?,?,?), (?,?,?)`, `INSERT INTO t VALUES (?…), (?…)`},
		{`UPDATE t SET n = ?, note = ? WHERE id = ?`, `UPDATE t SET n = ?, note = ? WHERE id = ?`},
		{`SELECT COALESCE(?, n) FROM t`, `SELECT COALESCE(?, n) FROM t`},
		{`SELECT 1`, `SELECT 1`},
	} {
		if got := Shape(c.in); got != c.want {
			t.Errorf("Shape(%q)\n got %q\nwant %q", c.in, got, c.want)
		}
	}
	if Shape(`x IN (?,?)`) != Shape(`x IN (?,?,?,?,?,?,?,?,?)`) {
		t.Error("two lengths of one list are two texts")
	}
}

// Every way database/sql runs a statement is counted, under the statement's own text.
func TestEveryStatementIsCounted(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	before := w.Statements()

	const ins = `INSERT INTO t (id, n, note) VALUES (?, ?, ?)`
	for i := 0; i < 3; i++ {
		if _, err := db.ExecContext(ctx, ins, fmt.Sprint("a", i), i, "x"); err != nil {
			t.Fatal(err)
		}
	}
	const sel = `SELECT id, n FROM t WHERE n >= ? ORDER BY id`
	rows, err := db.QueryContext(ctx, sel, 0)
	if err != nil {
		t.Fatal(err)
	}
	n := 0
	for rows.Next() {
		n++
	}
	if err := rows.Err(); err != nil || n != 3 {
		t.Fatalf("read %d rows, err %v", n, err)
	}
	rows.Close()
	const one = `SELECT n FROM t WHERE id = ?`
	var got int
	if err := db.QueryRowContext(ctx, one, "a2").Scan(&got); err != nil || got != 2 {
		t.Fatalf("got %d, err %v", got, err)
	}
	// A prepared statement, used twice, and once more inside a transaction.
	const prep = `UPDATE t SET n = n + ? WHERE id = ?`
	st, err := db.PrepareContext(ctx, prep)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	for i := 0; i < 2; i++ {
		if _, err := st.ExecContext(ctx, 10, "a0"); err != nil {
			t.Fatal(err)
		}
	}
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := tx.StmtContext(ctx, st).ExecContext(ctx, 10, "a0"); err != nil {
		t.Fatal(err)
	}
	const prepSel = `SELECT n FROM t WHERE id = ? AND note = ?`
	pq, err := tx.PrepareContext(ctx, prepSel)
	if err != nil {
		t.Fatal(err)
	}
	if err := pq.QueryRowContext(ctx, "a0", "x").Scan(&got); err != nil || got != 30 {
		t.Fatalf("got %d, err %v", got, err)
	}
	pq.Close()
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}

	for text, want := range map[string]int64{ins: 3, sel: 1, one: 1, prep: 3, prepSel: 1} {
		s := of(w, Shape(text))
		if s == nil || s.Count != want {
			t.Errorf("%q: counted %+v, want %d", text, s, want)
			continue
		}
		var inHist int64
		for _, h := range s.Hist {
			inHist += h
		}
		if inHist != want || s.Total <= 0 || s.Max <= 0 || s.Max > s.Total {
			t.Errorf("%q: its times do not add up: %+v", text, s)
		}
	}
	if got := w.Statements() - before; got != 9 {
		t.Errorf("%d statements counted in all, want 9", got)
	}
}

// What is bound to a statement never reaches the watch: its texts hold no value.
func TestNoValueIsKept(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	const secret = "s3cret-value-7731"
	if _, err := db.ExecContext(ctx, `INSERT INTO t (id, n, note) VALUES (?, ?, ?)`, secret, 4242421, secret); err != nil {
		t.Fatal(err)
	}
	var note string
	if err := db.QueryRowContext(ctx, `SELECT note FROM t WHERE id = ? AND n = ?`, secret, 4242421).Scan(&note); err != nil || note != secret {
		t.Fatalf("got %q, err %v", note, err)
	}
	if _, err := db.ExecContext(ctx, `UPDATE nothing SET x = ? WHERE id = ?`, secret, secret); err == nil {
		t.Fatal("a statement on a table that is not there went through")
	}
	var slow []string
	w.OnSlow(time.Nanosecond, func(text string, _ time.Duration, _ int) { slow = append(slow, text) })
	if _, err := db.ExecContext(ctx, `DELETE FROM t WHERE id = ?`, secret); err != nil {
		t.Fatal(err)
	}
	snap := w.Snapshot()
	for _, text := range append(slow, fmt.Sprintf("%+v", snap)) {
		if strings.Contains(text, secret) || strings.Contains(text, "4242421") {
			t.Fatalf("a bound value is in what the watch keeps or says: %s", text)
		}
	}
	if len(slow) == 0 {
		t.Fatal("the slow statement was not told")
	}
}

// A statement that fails is counted as one that failed; a query with no row is not.
func TestErrorsAreCounted(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	const bad = `INSERT INTO t (id) VALUES (?)`
	for i := 0; i < 2; i++ {
		_, err := db.ExecContext(ctx, bad, "same")
		if (err != nil) != (i == 1) {
			t.Fatalf("insert %d: %v", i, err)
		}
	}
	const none = `SELECT n FROM t WHERE id = ?`
	var n int
	if err := db.QueryRowContext(ctx, none, "nobody").Scan(&n); !errors.Is(err, sql.ErrNoRows) {
		t.Fatalf("err %v", err)
	}
	if s := of(w, bad); s == nil || s.Count != 2 || s.Errors != 1 {
		t.Errorf("the failed insert: %+v", s)
	}
	if s := of(w, none); s == nil || s.Count != 1 || s.Errors != 0 {
		t.Errorf("the empty read: %+v", s)
	}
	if got := w.Snapshot().Errors; got != 1 {
		t.Errorf("%d errors in all, want 1", got)
	}
}

// A question is timed to its last row, not to its first.
func TestAReadIsTimedToItsLastRow(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	for i := 0; i < 3; i++ {
		if _, err := db.ExecContext(ctx, `INSERT INTO t (id, n) VALUES (?, ?)`, fmt.Sprint(i), i); err != nil {
			t.Fatal(err)
		}
	}
	const q = `SELECT id FROM t ORDER BY id`
	rows, err := db.QueryContext(ctx, q)
	if err != nil {
		t.Fatal(err)
	}
	if of(w, q) != nil {
		t.Fatal("the read was noted before its rows were read")
	}
	for rows.Next() {
		time.Sleep(15 * time.Millisecond)
	}
	rows.Close()
	if s := of(w, q); s == nil || s.Total < 40*time.Millisecond {
		t.Fatalf("the read's time is not to its last row: %+v", s)
	}
}

// The texts kept are bounded: past the bound everything is counted under one name.
func TestTheTextsKeptAreBounded(t *testing.T) {
	db, w := open(t, 8)
	ctx := context.Background()
	for i := 0; i < 40; i++ {
		var n int
		if err := db.QueryRowContext(ctx, fmt.Sprintf(`SELECT %d + ?`, i), 1).Scan(&n); err != nil || n != i+1 {
			t.Fatalf("got %d, err %v", n, err)
		}
	}
	snap := w.Snapshot()
	if snap.Texts > 9 || len(snap.Stats) != snap.Texts {
		t.Fatalf("%d texts kept with a bound of 8 (+ the one for the rest)", snap.Texts)
	}
	other := of(w, Other)
	if other == nil || other.Count < 30 {
		t.Fatalf("the rest was not counted under %q: %+v", Other, other)
	}
	var counted int64
	for _, s := range snap.Stats {
		counted += s.Count
	}
	if counted != snap.Statements {
		t.Errorf("the texts' counts add up to %d, the total says %d", counted, snap.Statements)
	}
}

// Transactions are counted when they end, either way, with how long they were open.
func TestTransactionsAreTimed(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	if w.Snapshot().Tx != 0 {
		t.Fatal("a transaction still open is counted as ended")
	}
	time.Sleep(20 * time.Millisecond)
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	tx, err = db.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := tx.Rollback(); err != nil {
		t.Fatal(err)
	}
	snap := w.Snapshot()
	if snap.Tx != 2 || snap.TxMax < 20*time.Millisecond || snap.TxTotal < snap.TxMax {
		t.Fatalf("transactions: %d ended, longest %v, in all %v", snap.Tx, snap.TxMax, snap.TxTotal)
	}
}

// Reset starts the counting over.
func TestResetStartsOver(t *testing.T) {
	db, w := open(t, 64)
	tx, err := db.Begin()
	if err != nil {
		t.Fatal(err)
	}
	tx.Rollback()
	if snap := w.Snapshot(); snap.Statements == 0 || snap.Tx != 1 || snap.Texts == 0 {
		t.Fatalf("nothing counted before the reset: %+v", snap)
	}
	before := w.Snapshot().Since
	time.Sleep(2 * time.Millisecond)
	w.Reset()
	snap := w.Snapshot()
	if snap.Statements != 0 || snap.Errors != 0 || snap.Tx != 0 || snap.TxMax != 0 || snap.TxTotal != 0 || snap.Texts != 0 || len(snap.Stats) != 0 || !snap.Since.After(before) {
		t.Fatalf("after the reset: %+v", snap)
	}
	if _, err := db.Exec(`DELETE FROM t`); err != nil {
		t.Fatal(err)
	}
	if got := w.Snapshot(); got.Statements != 1 || got.Texts != 1 {
		t.Fatalf("one statement after the reset is counted as %d in %d texts", got.Statements, got.Texts)
	}
}

// One slow statement is said once a minute at most; the runs between are counted and
// told with the next.
func TestASlowStatementIsNotSaidAtEveryRun(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	clock := time.Now()
	w.now = func() time.Time { return clock }
	type told struct {
		text   string
		unsaid int
	}
	var mu sync.Mutex
	var heard []told
	w.OnSlow(time.Nanosecond, func(text string, took time.Duration, unsaid int) {
		mu.Lock()
		heard = append(heard, told{text, unsaid})
		mu.Unlock()
		if took <= 0 {
			t.Errorf("told of a slow statement that took %v", took)
		}
	})
	const q = `SELECT n FROM t WHERE id IN (?,?)`
	run := func() {
		rows, err := db.QueryContext(ctx, q, "a", "b")
		if err != nil {
			t.Fatal(err)
		}
		rows.Close()
	}
	for i := 0; i < 5; i++ {
		run()
	}
	if len(heard) != 1 || heard[0].text != Shape(q) || heard[0].unsaid != 0 {
		t.Fatalf("after five slow runs: %+v", heard)
	}
	clock = clock.Add(slowSaidEvery + time.Second)
	run()
	if len(heard) != 2 || heard[1].unsaid != 4 {
		t.Fatalf("a minute later: %+v", heard)
	}
	// Nothing is said of a statement quicker than the mark.
	heard = nil
	w.OnSlow(time.Hour, func(string, time.Duration, int) { t.Error("told of a quick statement") })
	run()
}

// What a driver's rows say of their columns still reaches the caller.
func TestColumnTypesPassThrough(t *testing.T) {
	db, _ := open(t, 64)
	rows, err := db.Query(`SELECT id, n FROM t`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	types, err := rows.ColumnTypes()
	if err != nil || len(types) != 2 {
		t.Fatalf("%d column types, err %v", len(types), err)
	}
	if types[0].DatabaseTypeName() != "TEXT" || types[1].DatabaseTypeName() != "INTEGER" {
		t.Errorf("the columns' types are %q and %q", types[0].DatabaseTypeName(), types[1].DatabaseTypeName())
	}
}

// The driver's own connection can still be reached (for what it offers beside
// database/sql), and a cancelled context still stops a statement.
func TestTheDriverBelowIsStillThere(t *testing.T) {
	db, w := open(t, 64)
	ctx := context.Background()
	conn, err := db.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	err = conn.Raw(func(dc any) error {
		if _, ok := dc.(*watched); !ok {
			return fmt.Errorf("the connection is a %T", dc)
		}
		if _, ok := Unwrap(dc).(interface{ Serialize() ([]byte, error) }); !ok {
			return fmt.Errorf("under it is a %T, which is not the driver's connection", Unwrap(dc))
		}
		return nil
	})
	conn.Close()
	if err != nil {
		t.Fatal(err)
	}
	gone, cancel := context.WithCancel(ctx)
	cancel()
	if _, err := db.ExecContext(gone, `INSERT INTO t (id) VALUES (?)`, "late"); !errors.Is(err, context.Canceled) {
		t.Fatalf("a statement for a caller who left: %v", err)
	}
	var n int
	if err := db.QueryRowContext(ctx, `SELECT COUNT(*) FROM t WHERE id = ?`, "late").Scan(&n); err != nil || n != 0 {
		t.Fatalf("%d rows written for a caller who left, err %v", n, err)
	}
	_ = w
}

// Many callers at once (run with the race detector).
func TestManyCallersAtOnce(t *testing.T) {
	db, w := open(t, 16)
	db.SetMaxOpenConns(4)
	ctx := context.Background()
	w.OnSlow(time.Nanosecond, func(string, time.Duration, int) {})
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for i := 0; i < 50; i++ {
				var n int
				if err := db.QueryRowContext(ctx, fmt.Sprintf(`SELECT %d + ?`, i%20), g).Scan(&n); err != nil {
					t.Error(err)
					return
				}
				_ = w.Snapshot()
			}
		}(g)
	}
	wg.Wait()
	if got := w.Snapshot().Statements; got < 400 {
		t.Errorf("%d statements counted of 400 and more", got)
	}
}

// counting counts the connections a connector opens.
type counting struct {
	driver.Connector
	opened *atomic.Int64
}

func (c counting) Connect(ctx context.Context) (driver.Conn, error) {
	c.opened.Add(1)
	return c.Connector.Connect(ctx)
}

// A pool's connections that were told they are old are not used for another statement:
// each is closed when it is next taken out or put back, and another opened. A statement
// under way on one runs to its end; nothing waits and nothing is held.
func TestConnectionsToldTheyAreOldAreNotUsedAgain(t *testing.T) {
	c, err := sqlite.NewConnector("file:" + filepath.Join(t.TempDir(), "age.db") + "?_pragma=journal_mode(WAL)")
	if err != nil {
		t.Fatal(err)
	}
	var opened atomic.Int64
	var age Age
	w := New(64)
	db := sql.OpenDB(w.AgingConnector(counting{c, &opened}, &age))
	db.SetMaxOpenConns(3)
	db.SetMaxIdleConns(3)
	defer db.Close()
	ctx := context.Background()
	if _, err := db.Exec(`CREATE TABLE t (n INTEGER)`); err != nil {
		t.Fatal(err)
	}
	// all takes every connection of the pool at once and runs a statement on each.
	all := func() {
		t.Helper()
		var held []*sql.Conn
		for i := 0; i < 3; i++ {
			conn, err := db.Conn(ctx)
			if err != nil {
				t.Fatal(err)
			}
			held = append(held, conn)
			var n int
			if err := conn.QueryRowContext(ctx, `SELECT COUNT(*) FROM t`).Scan(&n); err != nil {
				t.Fatal(err)
			}
		}
		for _, conn := range held {
			conn.Close()
		}
	}
	all()
	all()
	if got := opened.Load(); got != 3 {
		t.Fatalf("three connections used twice were opened %d times", got)
	}

	// One has a statement under way when they are told.
	busy, err := db.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	rows, err := busy.QueryContext(ctx, `SELECT 1 UNION ALL SELECT 2`)
	if err != nil {
		t.Fatal(err)
	}
	age.Old()
	n := 0
	for rows.Next() {
		n++
	}
	if err := rows.Err(); err != nil || n != 2 {
		t.Fatalf("the statement that was under way when its connection was made old: %d rows, %v", n, err)
	}
	rows.Close()
	busy.Close() // (put back: closed, being old)
	if got := db.Stats().OpenConnections; got != 2 {
		t.Fatalf("after an old connection was put back the pool holds %d", got)
	}
	all()
	if got := opened.Load(); got != 6 {
		t.Fatalf("after being told they are old, %d connections were opened in all, want the three again (6)", got)
	}
	// From then on they are kept as before.
	all()
	if got := opened.Load(); got != 6 {
		t.Fatalf("connections that are not old were opened again: %d in all", got)
	}
	// A pool that was given no age is never old.
	plain := sql.OpenDB(w.Connector(counting{c, &opened}))
	plain.SetMaxOpenConns(1)
	defer plain.Close()
	before := opened.Load()
	for i := 0; i < 3; i++ {
		if _, err := plain.Exec(`INSERT INTO t (n) VALUES (1)`); err != nil {
			t.Fatal(err)
		}
		age.Old()
	}
	if got := opened.Load(); got != before+1 {
		t.Fatalf("a pool with no age opened %d connections for three statements", got-before)
	}
}
