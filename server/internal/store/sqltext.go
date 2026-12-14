package store

import (
	"context"
	"database/sql"
	"errors"
	"log/slog"
	"strconv"
	"strings"
)

// SQL is statement text written in the program.
//
// A string constant converts to it by itself; a string VARIABLE does not. Every statement
// the store runs goes through execSQL, querySQL or queryRowSQL, which take SQL and
// nothing else, so a value that came from a request (a search word, a sort key, an id)
// cannot be passed as statement text by mistake: the compiler refuses it. Such a value
// reaches a statement only as a bound `?`.
//
// Text that is chosen at run time is put together from SQL fragments: an order table is
// a map of SQL (a sort key from a request picks an entry or is refused; it is never
// written into the statement), a filter adds a fixed fragment and binds its value, and
// fragments are joined with + or joinSQL.
//
// The functions in THIS file are the only places where something that is not a constant
// becomes SQL (a count of placeholders, a whole number, a table's name out of the schema
// itself). Each says why its output cannot hold a caller's text. A test reads the
// store's source and fails on a conversion to SQL, or a statement run without these
// functions, anywhere else (TestStatementTextIsTyped, docs/DATABASE.md).
// The idea is Navidrome's (its sqlb package), taken after it had an injection through a
// sort parameter; the builder that came with it there is not taken.
type SQL string

// runner is what runs a statement: the store's database, or a transaction. (A read run
// on the store's database goes to one of its read-only connections when it has some:
// readers.go.)
type runner interface {
	ExecContext(ctx context.Context, query string, args ...any) (sql.Result, error)
	QueryContext(ctx context.Context, query string, args ...any) (*sql.Rows, error)
	QueryRowContext(ctx context.Context, query string, args ...any) *sql.Row
}

// refused is why a statement must not be run where it was asked to be, nil when it may:
// on the database from inside a transaction (it would wait for ever for the connection
// the transaction holds), or a write inside a view.
func refused(ctx context.Context, r runner, q SQL, rows bool) error {
	if outsideTx(ctx, r) {
		return errOutsideTx
	}
	if tx, ok := r.(*sql.Tx); ok {
		if t, ok := ctx.Value(inTx{}).(*inTransaction); ok && t.tx == tx && t.onlyReads && !(rows && viewMayRun(q)) {
			return errViewWrites
		}
	}
	return nil
}

// execSQL runs a statement that answers no rows.
func execSQL(ctx context.Context, r runner, q SQL, args ...any) (sql.Result, error) {
	if err := refused(ctx, r, q, false); err != nil {
		return nil, err
	}
	// (Never sent to a reader: what is run for no rows is a write.)
	if stmt, done := keptStmt(ctx, r, q); stmt != nil {
		defer done()
		return stmt.ExecContext(ctx, args...)
	}
	return r.ExecContext(ctx, string(q), args...)
}

// querySQL runs a statement and answers its rows (end the reading with endRows).
func querySQL(ctx context.Context, r runner, q SQL, args ...any) (*sql.Rows, error) {
	if err := refused(ctx, r, q, true); err != nil {
		return nil, err
	}
	r = readerFor(r, q)
	if stmt, done := keptStmt(ctx, r, q); stmt != nil {
		// (Its hold is let go when the statement has been run: the rows it answered are
		// read to their end whatever becomes of the statement after.)
		defer done()
		return stmt.QueryContext(ctx, args...)
	}
	return r.QueryContext(ctx, string(q), args...)
}

// queryRowSQL runs a statement of one row.
func queryRowSQL(ctx context.Context, r runner, q SQL, args ...any) *sql.Row {
	if err := refused(ctx, r, q, true); err != nil {
		// A row cannot be made to carry an error of our own: it is asked for with a
		// context that is over, and its Scan says so (the log says why).
		if errors.Is(err, errViewWrites) {
			slog.Error("store: a statement that writes was run inside a view (it was not run): use s.write", "statement", OneLine(string(q), 120))
		}
		over, cancel := context.WithCancel(ctx)
		cancel()
		return r.QueryRowContext(over, string(q), args...)
	}
	r = readerFor(r, q)
	if stmt, done := keptStmt(ctx, r, q); stmt != nil {
		defer done()
		return stmt.QueryRowContext(ctx, args...)
	}
	return r.QueryRowContext(ctx, string(q), args...)
}

// placeholders is n question marks with commas between ("?,?,?"), for IN (…) and
// VALUES (…). Its output holds nothing but those two characters.
func placeholders(n int) SQL {
	return SQL(strings.TrimSuffix(strings.Repeat("?,", n), ","))
}

// sqlInt is a whole number written into a statement (a LIMIT the code worked out, a
// schema version): digits and a sign, nothing else. Where a value can be bound, bind it;
// this is for the places SQLite takes no parameter, and for numbers that are part of
// what the statement IS.
func sqlInt(n int64) SQL {
	return SQL(strconv.FormatInt(n, 10))
}

// sqlName is an identifier between double quotes, for the one kind of statement that
// takes a name and cannot have it bound (ANALYZE "table"). The names given to it come
// out of the database's own schema, never from a request; a quote inside one is doubled.
func sqlName(name string) SQL {
	return SQL(`"` + strings.ReplaceAll(name, `"`, `""`) + `"`)
}

// migrationSQL is the text of one of the store's own migrations: a file embedded in the
// program when it was built (store/migrations), pinned by its hash in migrations.lock.
func migrationSQL(body []byte) SQL {
	return SQL(body)
}

// joinSQL is fragments with sep between them: the conditions of a WHERE, the terms of
// an ORDER BY. Every part is SQL already.
func joinSQL(parts []SQL, sep SQL) SQL {
	if len(parts) == 0 {
		return ""
	}
	n := len(sep) * (len(parts) - 1)
	for _, p := range parts {
		n += len(p)
	}
	var b strings.Builder
	b.Grow(n)
	for i, p := range parts {
		if i > 0 {
			b.WriteString(string(sep))
		}
		b.WriteString(string(p))
	}
	return SQL(b.String())
}

// repeatSQL is a fragment n times over (rows of a multi-row VALUES).
func repeatSQL(part SQL, n int) SQL {
	return SQL(strings.Repeat(string(part), n))
}
