package store

import (
	"context"
	"database/sql"
	"strings"
	"sync"
	"time"
)

// Statements kept prepared (docs/DATABASE.md, stage 5).
//
// SQLite parses and plans a statement's text every time it is handed one. For the small
// statements a server runs all day that is most of what they cost: a song for a profile
// took 133 µs of which 94 were the parsing. A statement that is run again is prepared
// once and kept, and from then on only run.
//
// What is kept is bounded (statementsKept texts; the one used longest ago makes room),
// and only reads and writes of rows are (SELECT, INSERT, UPDATE, DELETE, WITH): a PRAGMA,
// an ANALYZE or a change of the schema is always handed over as text. A statement seen
// once is not prepared: the migrations' files, and lists of a length that does not come
// again, would only fill the room.
//
// A statement is NEVER prepared on the path of the caller that runs it. Preparing asks
// the database for a connection, the store has one, and a caller inside a transaction
// holds it: it would wait for itself for ever. The caller runs its text as before and
// the statement is prepared behind it, by one goroutine that waits its turn for the
// connection like anybody else; the runs after that use it.
//
// Lifetimes: a statement is prepared on the store's handle; database/sql prepares it on
// a connection the first time it runs there. Inside a transaction it is used through
// tx.Stmt, on the transaction's connection, bound once a transaction and closed with it.
// SQLite plans a prepared statement again by itself when the schema or the planner's
// statistics change. Close closes them all.

// statementsKept is how many statements are kept prepared. (A variable for the tests'
// sake only.)
var statementsKept = 256

const (
	// statementsSeen is how many texts are remembered as "run once" before any of them
	// is prepared; past it the memory starts over.
	statementsSeen = 2048
	// statementsWaiting is how many statements may wait to be prepared; one more is
	// simply run as text again, and asked for at its next run.
	statementsWaiting = 64
)

type statements struct {
	db *sql.DB

	mu      sync.Mutex
	kept    map[SQL]*keptStatement
	seen    map[SQL]struct{} // run once, not yet asked for
	waiting map[SQL]struct{} // asked for, not yet prepared (or could not be)
	clock   uint64           // counts uses, for "used longest ago"
	closed  bool

	want   chan SQL
	stop   context.CancelFunc
	worker sync.WaitGroup

	prepared, reused, evicted, failed uint64 // (the Database page)
}

type keptStatement struct {
	stmt *sql.Stmt
	used uint64
}

func newStatements(db *sql.DB) *statements {
	ctx, stop := context.WithCancel(context.Background())
	p := &statements{db: db, kept: map[SQL]*keptStatement{}, seen: map[SQL]struct{}{}, waiting: map[SQL]struct{}{},
		want: make(chan SQL, statementsWaiting), stop: stop}
	p.worker.Add(1)
	go p.prepare(ctx)
	return p
}

// keepable: q is a read or a write of rows, the kinds that are kept prepared.
func keepable(q SQL) bool {
	s := strings.TrimLeft(string(q), " \t\r\n")
	if len(s) < 7 {
		return false
	}
	switch strings.ToUpper(s[:6]) {
	case "SELECT", "INSERT", "UPDATE", "DELETE":
		return true
	}
	return strings.EqualFold(s[:4], "WITH") && (s[4] == ' ' || s[4] == '\n' || s[4] == '\t' || s[4] == '\r')
}

// of answers q's prepared form, or nil when it has none (yet): the caller then hands its
// text over as before. A statement asked for a second time is put in line to be
// prepared; nothing here waits for the database.
func (p *statements) of(q SQL) *sql.Stmt {
	if p == nil || !keepable(q) {
		return nil
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.closed {
		return nil
	}
	p.clock++
	if k := p.kept[q]; k != nil {
		k.used = p.clock
		p.reused++
		return k.stmt
	}
	if _, asked := p.waiting[q]; asked {
		return nil
	}
	if _, again := p.seen[q]; !again {
		if len(p.seen) >= statementsSeen {
			p.seen = map[SQL]struct{}{}
		}
		p.seen[q] = struct{}{}
		return nil
	}
	select {
	case p.want <- q:
		delete(p.seen, q)
		p.waiting[q] = struct{}{}
	default: // the line is full: asked for again at its next run
	}
	return nil
}

// prepare is the one goroutine that prepares the statements asked for, each in its turn
// for the connection.
func (p *statements) prepare(ctx context.Context) {
	defer p.worker.Done()
	for {
		var q SQL
		select {
		case <-ctx.Done():
			return
		case q = <-p.want:
		}
		one, cancel := context.WithTimeout(ctx, 30*time.Second)
		stmt, err := p.db.PrepareContext(one, string(q))
		cancel()
		p.mu.Lock()
		if err != nil || p.closed {
			// Could not be prepared (or the store is closing). It stays among the
			// "asked for", so it is not asked for at every run: it goes on being run
			// as text, which says itself what is wrong with it.
			if err != nil {
				p.failed++
			}
			p.mu.Unlock()
			if err == nil {
				stmt.Close()
			}
			continue
		}
		var out *sql.Stmt
		if len(p.kept) >= statementsKept {
			var oldest SQL
			at := ^uint64(0)
			for text, k := range p.kept {
				if k.used < at {
					oldest, at = text, k.used
				}
			}
			out = p.kept[oldest].stmt
			delete(p.kept, oldest)
			p.evicted++
		}
		delete(p.waiting, q)
		p.kept[q] = &keptStatement{stmt: stmt, used: p.clock}
		p.prepared++
		if len(p.waiting) > statementsSeen {
			p.waiting = map[SQL]struct{}{}
		}
		p.mu.Unlock()
		if out != nil {
			// Closed with the lock let go: Close waits for a run of that statement that
			// is under way, which may be waiting for the connection, which a transaction
			// may hold that is waiting for this lock. (It is closed for new uses only;
			// rows still being read from it are read to their end.)
			out.Close()
		}
	}
}

// close stops the preparing and closes every statement kept.
func (p *statements) close() {
	if p == nil {
		return
	}
	p.mu.Lock()
	p.closed = true
	p.mu.Unlock()
	p.stop()
	p.worker.Wait()
	p.mu.Lock()
	kept := p.kept
	p.kept = map[SQL]*keptStatement{}
	p.mu.Unlock()
	for _, k := range kept { // (with the lock let go: see prepare)
		k.stmt.Close()
	}
}

// StatementsKept is how the store stands with its prepared statements.
type StatementsKept struct {
	Kept     int    // prepared and kept now
	Prepared uint64 // times one was prepared
	Reused   uint64 // times one was run without being parsed again
	Evicted  uint64 // times one made room for another
	Failed   uint64 // times one could not be prepared (it goes on being run as text)
}

func (p *statements) counts() StatementsKept {
	if p == nil {
		return StatementsKept{}
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	return StatementsKept{Kept: len(p.kept), Prepared: p.prepared, Reused: p.reused, Evicted: p.evicted, Failed: p.failed}
}

// settled waits until nothing is in line to be prepared (tests, and the measuring tools,
// which want to time the statements as they are once kept).
func (p *statements) settled(ctx context.Context) {
	for ctx.Err() == nil {
		p.mu.Lock()
		waiting := len(p.want)
		p.mu.Unlock()
		if waiting == 0 {
			// (one may be in the worker's hands: give it the connection)
			time.Sleep(2 * time.Millisecond)
			p.mu.Lock()
			waiting = len(p.want)
			p.mu.Unlock()
			if waiting == 0 {
				return
			}
		}
		time.Sleep(time.Millisecond)
	}
}

// inTransaction is what a context carries inside a transaction of the store's: the
// store's kept statements, and the ones this transaction has bound to itself so far
// (tx.Stmt makes a statement of the transaction's own each time it is asked; asked once
// a statement, a long transaction does not pile them up).
type inTransaction struct {
	kept *statements
	tx   *sql.Tx

	mu    sync.Mutex
	bound map[SQL]*sql.Stmt
}

// stmt is q's prepared form bound to this transaction, nil when q is not kept.
func (t *inTransaction) stmt(ctx context.Context, q SQL) *sql.Stmt {
	if t == nil || t.kept == nil {
		return nil
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if s := t.bound[q]; s != nil {
		return s
	}
	kept := t.kept.of(q)
	if kept == nil {
		return nil
	}
	s := t.tx.StmtContext(ctx, kept)
	if t.bound == nil {
		t.bound = map[SQL]*sql.Stmt{}
	}
	t.bound[q] = s
	return s
}

// statementsOf: the statements kept for each database a store has open.
var statementsOf sync.Map // *sql.DB -> *statements

// keptStmt is q's prepared form for a runner, nil when it has none: the store's own for
// its database, the transaction's for a transaction.
func keptStmt(ctx context.Context, r runner, q SQL) *sql.Stmt {
	switch x := r.(type) {
	case *sql.DB:
		if p, ok := statementsOf.Load(x); ok {
			return p.(*statements).of(q)
		}
	case *sql.Tx:
		if t, ok := ctx.Value(inTx{}).(*inTransaction); ok && t.tx == x {
			return t.stmt(ctx, q)
		}
	}
	return nil
}
