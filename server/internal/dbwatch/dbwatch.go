// Package dbwatch times what goes through a database/sql driver: every statement and
// every transaction, with no change where they are made. It is a driver around the
// driver.
//
// What it keeps is bounded and holds no values: one small record a statement's text (the
// text as written in the program; the values bound to it are handed to the driver beside
// the text and are never read here), and totals. A list of placeholders of any length is
// one text, so a page of 37 ids and a page of 500 are the same statement.
package dbwatch

import (
	"context"
	"database/sql/driver"
	"errors"
	"io"
	"reflect"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Buckets are the upper bounds of the latency histogram; a last, unnamed bucket takes
// everything slower.
var Buckets = []time.Duration{
	100 * time.Microsecond, time.Millisecond, 5 * time.Millisecond, 25 * time.Millisecond,
	100 * time.Millisecond, 500 * time.Millisecond, 2 * time.Second,
}

// Other is the text everything is counted under once the watch holds as many texts as it
// may.
const Other = "(other statements)"

// slowSaidEvery is how often one statement's slowness is said: a list that is slow in a
// large library is slow at every look, and one line a look would bury the log.
const slowSaidEvery = time.Minute

// Stat is what is known of one statement's text.
type Stat struct {
	Text   string
	Count  int64
	Errors int64
	Total  time.Duration
	Max    time.Duration
	Hist   [8]int64 // by Buckets, the last for everything slower
}

// Snapshot is everything a Watch knows at one moment.
type Snapshot struct {
	Since      time.Time
	Statements int64
	Errors     int64
	Texts      int           // statement texts kept (Other among them)
	Tx         int64         // transactions ended
	TxTotal    time.Duration // time transactions were open, in all
	TxMax      time.Duration // the longest
	Stats      []Stat        // by total time, the most first
}

// Watch collects. The zero value is not usable: see New.
type Watch struct {
	mu    sync.Mutex
	stats map[string]*Stat
	max   int // texts kept; past it everything goes to Other
	since time.Time

	slowAt   time.Duration
	slow     func(text string, took time.Duration, unsaid int)
	slowSaid map[string]*said

	trouble trouble // the last error that said the database itself is in trouble (trouble.go)

	statements atomic.Int64
	errs       atomic.Int64
	txCount    atomic.Int64
	txTotal    atomic.Int64 // nanoseconds
	txMax      atomic.Int64

	now func() time.Time // (tests move it)
}

// said is when a statement's slowness was last told, and how many slow runs since were
// not.
type said struct {
	at     time.Time
	unsaid int
}

// New makes a watch that keeps at most maxTexts statement texts.
func New(maxTexts int) *Watch {
	if maxTexts < 1 {
		maxTexts = 1
	}
	return &Watch{stats: map[string]*Stat{}, max: maxTexts, since: time.Now(), slowSaid: map[string]*said{}, now: time.Now}
}

// OnSlow has f told of a statement that took at least at: its text (never its values),
// how long it took, and how many slow runs of the same text went untold since it was last
// said (one statement is said once a minute at most). Set it before the watch is used.
func (w *Watch) OnSlow(at time.Duration, f func(text string, took time.Duration, unsaid int)) {
	w.slowAt, w.slow = at, f
}

// Shape is a statement's text as it is counted: a list of placeholders of any length
// ("?,?,?" or "?, ?, ?") made one ("?…").
func Shape(q string) string {
	if !strings.Contains(q, "?,") {
		return q
	}
	var b strings.Builder
	b.Grow(len(q))
	for i := 0; i < len(q); i++ {
		if q[i] == '?' {
			j, n := i+1, 1
			for j < len(q) && (q[j] == ',' || q[j] == '?' || q[j] == ' ') {
				if q[j] == '?' {
					n++
				}
				j++
			}
			if n > 1 {
				// The list ends at its last "?": what follows it (a space, a comma before
				// something that is not a placeholder) is the statement's.
				for j > i && q[j-1] != '?' {
					j--
				}
				b.WriteString("?…")
				i = j - 1
				continue
			}
		}
		b.WriteByte(q[i])
	}
	return b.String()
}

func (w *Watch) note(q string, took time.Duration, err error) {
	w.statements.Add(1)
	failed := err != nil && !errors.Is(err, driver.ErrSkip)
	if failed {
		w.errs.Add(1)
	}
	key := Shape(q)
	bucket := len(Buckets)
	for i, top := range Buckets {
		if took <= top {
			bucket = i
			break
		}
	}
	isSlow := w.slow != nil && w.slowAt > 0 && took >= w.slowAt
	var tell bool
	var unsaid int

	w.mu.Lock()
	s := w.stats[key]
	if s == nil {
		if len(w.stats) >= w.max {
			key = Other
			s = w.stats[key]
		}
		if s == nil {
			s = &Stat{Text: key}
			w.stats[key] = s
		}
	}
	s.Count++
	s.Total += took
	if took > s.Max {
		s.Max = took
	}
	if failed {
		s.Errors++
	}
	s.Hist[bucket]++
	w.seen(key, err)
	if isSlow {
		now := w.now()
		last := w.slowSaid[key]
		switch {
		case last == nil:
			w.slowSaid[key] = &said{at: now}
			tell = true
		case now.Sub(last.at) >= slowSaidEvery:
			unsaid, last.unsaid, last.at = last.unsaid, 0, now
			tell = true
		default:
			last.unsaid++
		}
	}
	w.mu.Unlock()

	if tell {
		w.slow(key, took, unsaid)
	}
}

// Snapshot is what the watch knows now, the statements that took the most time first.
func (w *Watch) Snapshot() Snapshot {
	w.mu.Lock()
	out := Snapshot{Since: w.since, Texts: len(w.stats), Stats: make([]Stat, 0, len(w.stats))}
	for _, s := range w.stats {
		out.Stats = append(out.Stats, *s)
	}
	w.mu.Unlock()
	sort.Slice(out.Stats, func(i, j int) bool {
		if out.Stats[i].Total != out.Stats[j].Total {
			return out.Stats[i].Total > out.Stats[j].Total
		}
		return out.Stats[i].Text < out.Stats[j].Text
	})
	out.Statements = w.statements.Load()
	out.Errors = w.errs.Load()
	out.Tx = w.txCount.Load()
	out.TxTotal = time.Duration(w.txTotal.Load())
	out.TxMax = time.Duration(w.txMax.Load())
	return out
}

// Reset forgets everything counted so far: what follows is counted from now. (The store
// does it once its migrations have run: their files are statements too, each a text of
// its own, and they are not what the running server does.)
func (w *Watch) Reset() {
	w.mu.Lock()
	w.stats = map[string]*Stat{}
	w.slowSaid = map[string]*said{}
	w.since = w.now()
	w.trouble = trouble{}
	w.mu.Unlock()
	w.statements.Store(0)
	w.errs.Store(0)
	w.txCount.Store(0)
	w.txTotal.Store(0)
	w.txMax.Store(0)
}

// Statements is how many statements were run so far.
func (w *Watch) Statements() int64 { return w.statements.Load() }

// ---- the driver around the driver ----

// Connector wraps a connector so that every connection it opens is watched.
func (w *Watch) Connector(c driver.Connector) driver.Connector { return &connector{c, w, nil} }

// Age lets the connections of a pool be told that they are old. After Old, a connection
// opened before it is not used for another statement: database/sql asks a connection
// whether it is still good each time it takes one out of the pool and each time it puts
// one back, and an old one answers no, is closed, and another is opened in its place.
// Nothing waits for it and nothing is held: a statement under way on an old connection
// runs to its end.
//
// For what a connection reads once, when it is opened, and would go on by for good: the
// store's read-only connections and the planner's statistics.
type Age struct{ n atomic.Uint64 }

// Old makes every connection opened so far an old one.
func (a *Age) Old() { a.n.Add(1) }

// AgingConnector is Connector for a pool whose connections can be told they are old.
func (w *Watch) AgingConnector(c driver.Connector, age *Age) driver.Connector {
	return &connector{c, w, age}
}

type connector struct {
	driver.Connector
	w   *Watch
	age *Age
}

func (c *connector) Connect(ctx context.Context) (driver.Conn, error) {
	// (Its age is read before it is opened: one that was being opened when the others
	// were made old counts as old, and is opened again after its first use.)
	var born uint64
	if c.age != nil {
		born = c.age.n.Load()
	}
	conn, err := c.Connector.Connect(ctx)
	if err != nil {
		return nil, err
	}
	return &watched{Conn: conn, w: c.w, age: c.age, born: born}, nil
}

// Unwrap is the driver's own connection under a watched one (what sql.Conn.Raw hands
// out), for the things a driver offers beside database/sql, or c itself.
func Unwrap(c any) any {
	if w, ok := c.(*watched); ok {
		return w.Conn
	}
	return c
}

// watched forwards everything database/sql asks of a connection, timing the statements
// and the transactions. What the driver below does not answer in its context form is
// passed on as "not here" (driver.ErrSkip), and database/sql takes its own way round,
// through a prepared statement, which is watched too.
type watched struct {
	driver.Conn
	w    *Watch
	age  *Age   // nil: a connection that is never old
	born uint64 // its pool's age when it was opened
}

// old: the connections of its pool were made old after it was opened.
func (c *watched) old() bool { return c.age != nil && c.age.n.Load() != c.born }

func (c *watched) ExecContext(ctx context.Context, q string, args []driver.NamedValue) (driver.Result, error) {
	e, ok := c.Conn.(driver.ExecerContext)
	if !ok {
		return nil, driver.ErrSkip
	}
	start := time.Now()
	r, err := e.ExecContext(ctx, q, args)
	c.w.note(q, time.Since(start), err)
	return r, err
}

func (c *watched) QueryContext(ctx context.Context, q string, args []driver.NamedValue) (driver.Rows, error) {
	e, ok := c.Conn.(driver.QueryerContext)
	if !ok {
		return nil, driver.ErrSkip
	}
	start := time.Now()
	r, err := e.QueryContext(ctx, q, args)
	if err != nil {
		c.w.note(q, time.Since(start), err)
		return nil, err
	}
	// Timed to the last row read: a question is not answered when its first row is.
	return &rows{Rows: r, w: c.w, q: q, start: start}, nil
}

func (c *watched) PrepareContext(ctx context.Context, q string) (driver.Stmt, error) {
	var s driver.Stmt
	var err error
	if p, ok := c.Conn.(driver.ConnPrepareContext); ok {
		s, err = p.PrepareContext(ctx, q)
	} else {
		s, err = c.Conn.Prepare(q)
	}
	if err != nil {
		return nil, err
	}
	return &stmt{Stmt: s, w: c.w, q: q}, nil
}

func (c *watched) Prepare(q string) (driver.Stmt, error) {
	return c.PrepareContext(context.Background(), q)
}

func (c *watched) BeginTx(ctx context.Context, opts driver.TxOptions) (driver.Tx, error) {
	var t driver.Tx
	var err error
	if b, ok := c.Conn.(driver.ConnBeginTx); ok {
		t, err = b.BeginTx(ctx, opts)
	} else if opts.Isolation != 0 || opts.ReadOnly {
		return nil, errors.New("dbwatch: the driver cannot begin a transaction with options")
	} else {
		t, err = c.Conn.Begin() //nolint:staticcheck // (the only form such a driver has)
	}
	if err != nil {
		return nil, err
	}
	return &tx{Tx: t, w: c.w, start: time.Now()}, nil
}

func (c *watched) Ping(ctx context.Context) error {
	if p, ok := c.Conn.(driver.Pinger); ok {
		return p.Ping(ctx)
	}
	return nil
}

func (c *watched) ResetSession(ctx context.Context) error {
	// (Asked when a connection is taken out of the pool to be used again: an old one is
	// handed back as bad, which closes it and has another opened.)
	if c.old() {
		return driver.ErrBadConn
	}
	if r, ok := c.Conn.(driver.SessionResetter); ok {
		return r.ResetSession(ctx)
	}
	return nil
}

func (c *watched) IsValid() bool {
	// (Asked when a connection is put back into the pool: an old one is closed instead.)
	if c.old() {
		return false
	}
	if v, ok := c.Conn.(driver.Validator); ok {
		return v.IsValid()
	}
	return true
}

// stmt is a prepared statement, timed at each use under the text it was prepared from.
type stmt struct {
	driver.Stmt
	w *Watch
	q string
}

func (s *stmt) ExecContext(ctx context.Context, args []driver.NamedValue) (driver.Result, error) {
	start := time.Now()
	var r driver.Result
	var err error
	if e, ok := s.Stmt.(driver.StmtExecContext); ok {
		r, err = e.ExecContext(ctx, args)
	} else {
		var plain []driver.Value
		if plain, err = unnamed(args); err == nil {
			r, err = s.Stmt.Exec(plain) //nolint:staticcheck // (the only form such a driver has)
		}
	}
	s.w.note(s.q, time.Since(start), err)
	return r, err
}

func (s *stmt) QueryContext(ctx context.Context, args []driver.NamedValue) (driver.Rows, error) {
	start := time.Now()
	var r driver.Rows
	var err error
	if e, ok := s.Stmt.(driver.StmtQueryContext); ok {
		r, err = e.QueryContext(ctx, args)
	} else {
		var plain []driver.Value
		if plain, err = unnamed(args); err == nil {
			r, err = s.Stmt.Query(plain) //nolint:staticcheck // (the only form such a driver has)
		}
	}
	if err != nil {
		s.w.note(s.q, time.Since(start), err)
		return nil, err
	}
	return &rows{Rows: r, w: s.w, q: s.q, start: start}, nil
}

// unnamed is the values of args for a driver that takes them by place only.
func unnamed(args []driver.NamedValue) ([]driver.Value, error) {
	out := make([]driver.Value, len(args))
	for i, a := range args {
		if a.Name != "" {
			return nil, errors.New("dbwatch: the driver does not take values by name")
		}
		out[i] = a.Value
	}
	return out, nil
}

// rows are a statement's rows; the statement is noted when they are closed, which
// database/sql does when the last was read, on an error, and when the caller stops.
type rows struct {
	driver.Rows
	w     *Watch
	q     string
	start time.Time
	err   error // what stopped the reading, if something other than the end did
	done  bool
}

func (r *rows) Next(dest []driver.Value) error {
	err := r.Rows.Next(dest)
	if err != nil && err != io.EOF {
		r.err = err
	}
	return err
}

func (r *rows) Close() error {
	err := r.Rows.Close()
	if !r.done {
		r.done = true
		said := r.err
		if said == nil {
			said = err
		}
		r.w.note(r.q, time.Since(r.start), said)
	}
	return err
}

// What a driver's rows may say of their columns is passed on (sql.Rows.ColumnTypes).

func (r *rows) ColumnTypeDatabaseTypeName(i int) string {
	if t, ok := r.Rows.(driver.RowsColumnTypeDatabaseTypeName); ok {
		return t.ColumnTypeDatabaseTypeName(i)
	}
	return ""
}

func (r *rows) ColumnTypeLength(i int) (int64, bool) {
	if t, ok := r.Rows.(driver.RowsColumnTypeLength); ok {
		return t.ColumnTypeLength(i)
	}
	return 0, false
}

func (r *rows) ColumnTypeNullable(i int) (nullable, ok bool) {
	if t, has := r.Rows.(driver.RowsColumnTypeNullable); has {
		return t.ColumnTypeNullable(i)
	}
	return false, false
}

func (r *rows) ColumnTypePrecisionScale(i int) (precision, scale int64, ok bool) {
	if t, has := r.Rows.(driver.RowsColumnTypePrecisionScale); has {
		return t.ColumnTypePrecisionScale(i)
	}
	return 0, 0, false
}

func (r *rows) ColumnTypeScanType(i int) reflect.Type {
	if t, ok := r.Rows.(driver.RowsColumnTypeScanType); ok {
		return t.ColumnTypeScanType(i)
	}
	return reflect.TypeOf(new(any)).Elem()
}

func (r *rows) HasNextResultSet() bool {
	if t, ok := r.Rows.(driver.RowsNextResultSet); ok {
		return t.HasNextResultSet()
	}
	return false
}

func (r *rows) NextResultSet() error {
	if t, ok := r.Rows.(driver.RowsNextResultSet); ok {
		return t.NextResultSet()
	}
	return io.EOF
}

type tx struct {
	driver.Tx
	w     *Watch
	start time.Time
}

func (t *tx) end() {
	d := int64(time.Since(t.start))
	t.w.txCount.Add(1)
	t.w.txTotal.Add(d)
	for {
		max := t.w.txMax.Load()
		if d <= max || t.w.txMax.CompareAndSwap(max, d) {
			return
		}
	}
}

func (t *tx) Commit() error {
	err := t.Tx.Commit()
	t.end()
	// A write that fails for a full disk fails at its commit when it is in a transaction.
	t.w.mu.Lock()
	t.w.seen("COMMIT", err)
	t.w.mu.Unlock()
	return err
}
func (t *tx) Rollback() error { err := t.Tx.Rollback(); t.end(); return err }
