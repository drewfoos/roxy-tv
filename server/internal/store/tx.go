package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"log/slog"
	"runtime"
)

// The store's ways of running several statements as one, and of reading rows
// (docs/DATABASE.md). They are helpers, not a builder: the statement is always written
// out by the caller, as SQL.

// inTx marks a context that was handed to a function running inside a transaction of
// the store's. Its value is an *inTransaction (prepared.go): the store's kept statements
// as that transaction uses them.
type inTx struct{}

// errOutsideTx is what a statement answers when it is run on the database from inside a
// transaction of the store's (see outsideTx).
var errOutsideTx = errors.New("store: a statement was run on the database from inside a transaction; it must be run on the transaction")

// outsideTx reports a statement that is about to be run on the database itself while a
// transaction of this store is open in the same call chain. The store has one
// connection and the transaction holds it, so that statement would wait for the
// connection for ever, and everything else behind it: the whole server stops answering.
// It is refused instead, and said in the log with the place it was made.
func outsideTx(ctx context.Context, r runner) bool {
	if _, isDB := r.(*sql.DB); !isDB || ctx.Value(inTx{}) == nil {
		return false
	}
	_, file, line, _ := runtime.Caller(2)
	slog.Error("store: a statement on the database from inside a transaction (it would wait for ever for the connection the transaction holds): run it on the transaction",
		"at", fmt.Sprintf("%s:%d", file, line))
	return true
}

// write runs fn in one writing transaction: everything fn writes is there afterwards, or
// nothing of it is. fn runs its statements on tx (execSQL(ctx, tx, …)) with the ctx it is
// handed, and returns an error to take everything back.
//
// The transaction begins as a writing one (BEGIN IMMEDIATE: the connections are opened
// with _txlock=immediate), so it never has to turn from reading to writing half-way,
// which is where SQLite gives up at once instead of waiting. The wait for another writer
// is SQLite's own (busy_timeout) and happens before fn runs: fn is never run twice.
// A panic in fn takes everything back too, and goes on up.
func (s *Store) write(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) error {
	return s.inTx(ctx, nil, fn)
}

// view runs fn in one reading transaction: every statement fn runs on tx sees the
// database as it was at one moment, whatever is written meanwhile. For reads that must
// agree with each other (the ids of a page and then its rows; a counter and the list it
// describes). fn must not write.
func (s *Store) view(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) error {
	if r := s.rd; r != nil {
		// One moment of the database, on a read-only connection: no write waits for it.
		return inTxOn(ctx, r.db, r.stmts, &sql.TxOptions{ReadOnly: true}, fn)
	}
	return s.inTx(ctx, &sql.TxOptions{ReadOnly: true}, fn)
}

// begin opens a writing transaction for a function that ends it itself (defer
// tx.Rollback(), then tx.Commit()): the form the store's older transactions have. New
// code uses write. The context it answers is the one to run the transaction's statements
// with: it marks them as inside it, so that one sent to the database by mistake is
// refused instead of waiting for ever (outsideTx). A function that goes on after its
// Commit keeps its own context for what follows.
func (s *Store) begin(ctx context.Context) (context.Context, *sql.Tx, error) {
	if ctx.Value(inTx{}) != nil {
		return ctx, nil, errors.New("store: a transaction was begun inside another; hand the open one down instead")
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return ctx, nil, err
	}
	return context.WithValue(ctx, inTx{}, &inTransaction{kept: s.stmts, tx: tx}), tx, nil
}

func (s *Store) inTx(ctx context.Context, opts *sql.TxOptions, fn func(ctx context.Context, tx *sql.Tx) error) error {
	return inTxOn(ctx, s.db, s.stmts, opts, fn)
}

// inTxOn is a transaction on db, whose kept statements are kept.
func inTxOn(ctx context.Context, db *sql.DB, kept *statements, opts *sql.TxOptions, fn func(ctx context.Context, tx *sql.Tx) error) (err error) {
	if ctx.Value(inTx{}) != nil {
		// A transaction inside a transaction would wait for the one connection as well.
		return errors.New("store: a transaction was begun inside another; hand the open one down instead")
	}
	tx, err := db.BeginTx(ctx, opts)
	if err != nil {
		return err
	}
	done := false
	defer func() {
		if !done {
			// fn returned an error or panicked: nothing of it stays.
			_ = tx.Rollback()
		}
	}()
	onlyReads := opts != nil && opts.ReadOnly
	if err := fn(context.WithValue(ctx, inTx{}, &inTransaction{kept: kept, tx: tx, onlyReads: onlyReads}), tx); err != nil {
		return err
	}
	done = true
	return tx.Commit()
}

// row is one row of an answer: what a scan function reads from (*sql.Rows or *sql.Row).
type row interface{ Scan(dest ...any) error }

// errViewWrites is what a statement that would write answers inside a view. A view is
// held to reading by the store itself, the same with one connection and with readers:
// on the one connection SQLite would let the write through (the transaction would turn
// into a writing one), on a reader it would refuse it.
var errViewWrites = errors.New("store: a statement that writes was run inside a view; a view only reads (use s.write)")

// errEnough is what a row function returns to stop the reading because it has what it
// was looking for: each then answers nil.
var errEnough = errors.New("store: enough rows were read")

// each runs a statement and calls fn for every row of its answer, in order. fn reads the
// row (rows.Scan, or a scan function) and does with it what it will; an error it returns
// stops the reading and is each's answer (errEnough stops it with no error). How the
// reading ended is looked at here, once, for every caller: a read cut short is an error,
// never a shorter answer.
func each(ctx context.Context, r runner, fn func(rows row) error, q SQL, args ...any) error {
	rows, err := querySQL(ctx, r, q, args...)
	if err != nil {
		return err
	}
	// Whatever happens: a row function that panics would otherwise leave the rows open,
	// and with them the connection they are read on, which with one connection is the
	// whole server waiting for ever behind a request that was long given up.
	defer rows.Close()
	for rows.Next() {
		if err := fn(rows); err != nil {
			rows.Close()
			if errors.Is(err, errEnough) {
				return nil
			}
			return err
		}
	}
	if err := endRows(rows); err != nil {
		return err
	}
	return readerLeft(ctx)
}

// readerLeft is the error of a caller that left while its rows were read. The database
// package notices a cancelled context on a goroutine of its own and closes the rows from
// there: a read faster than that goroutine reads every row and ends with no error, as if
// the caller were still there (TestReadingRows failed 3 times in 8 on a busy box). The
// rule is a read cut short is an error, never an answer, so the context is looked at
// once more when the rows are done.
func readerLeft(ctx context.Context) error { return ctx.Err() }

// all runs a statement and reads every row of its answer with scan. How the reading
// ended is looked at here, once, for every caller (a read cut short is an error, never
// a shorter answer). The mapping of a row stays written out, in scan.
func all[T any](ctx context.Context, r runner, scan func(row) (T, error), q SQL, args ...any) ([]T, error) {
	rows, err := querySQL(ctx, r, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close() // (also when scan panics: see each)
	var out []T
	for rows.Next() {
		v, err := scan(rows)
		if err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, v)
	}
	if err := endRows(rows); err != nil {
		return nil, err
	}
	if err := readerLeft(ctx); err != nil {
		return nil, err
	}
	return out, nil
}

// one runs a statement of at most one row and reads it with scan; found is false, and
// err nil, when there is none.
func one[T any](ctx context.Context, r runner, scan func(row) (T, error), q SQL, args ...any) (v T, found bool, err error) {
	// Read as rows, of which the first is taken, and not as the database's "one row"
	// (QueryRow): that one is only closed by being scanned, so a scan function that
	// panicked or left before it scanned kept its connection for good.
	rows, err := querySQL(ctx, r, q, args...)
	if err != nil {
		return v, false, err
	}
	defer rows.Close() // (also when scan panics: see each)
	if !rows.Next() {
		var none T
		return none, false, endRows(rows)
	}
	if v, err = scan(rows); err != nil {
		return v, false, err
	}
	return v, true, endRows(rows)
}

// value is the scan function of an answer with a single column.
func value[T any](r row) (v T, err error) { return v, r.Scan(&v) }
