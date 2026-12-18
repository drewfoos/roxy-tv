package store

import (
	"context"
	"database/sql"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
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
	// prepareTries is how often a statement that could not be prepared is tried in all.
	// The first failure may have been the moment's (the connection held for the half
	// minute the preparing waits); one that fails three times is left to be run as text,
	// which says itself what is wrong with it.
	prepareTries = 3
)

type statements struct {
	db *sql.DB

	mu      sync.Mutex
	kept    map[SQL]*keptStatement
	seen    map[SQL]struct{} // run once, not yet asked for
	waiting map[SQL]struct{} // asked for, not yet prepared (or could not be)
	tried   map[SQL]int      // times it could not be prepared, while it may still be tried again
	inLine  int              // put in line and not yet out of the worker's hands (settled)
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
	// users is the runs of it that are under way (take, release). A statement is never
	// closed under one: when it has to go (gone: it made room for another, or the store
	// is closing) while a run has it, it is closed when its last run lets it go. Without
	// that a run could find the statement closed between looking it up and running it,
	// and a write would fail with "statement is closed" that had nothing wrong with it.
	users int
	gone  bool
}

func newStatements(db *sql.DB) *statements {
	ctx, stop := context.WithCancel(context.Background())
	p := &statements{db: db, kept: map[SQL]*keptStatement{}, seen: map[SQL]struct{}{}, waiting: map[SQL]struct{}{}, tried: map[SQL]int{},
		want: make(chan SQL, statementsWaiting), stop: stop}
	p.worker.Add(1)
	safe.Go("store: preparing statements", func() { p.prepare(ctx) })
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

// take answers q's prepared form with a hold on it, or nil when it has none (yet): the
// caller then hands its text over as before. A statement asked for a second time is put
// in line to be prepared; nothing here waits for the database. What is taken is given
// back with release when its run is over.
func (p *statements) take(q SQL) *keptStatement {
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
		k.users++
		p.reused++
		return k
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
		p.inLine++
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
		var stmt *sql.Stmt
		err := safe.DoErr("store: preparing a statement", nil, func() (err error) {
			stmt, err = p.db.PrepareContext(one, string(q))
			return err
		})
		cancel()
		p.mu.Lock()
		p.inLine--
		if err != nil || p.closed {
			// Could not be prepared (or the store is closing). It stays among the
			// "asked for", so it is not asked for at every run: it goes on being run
			// as text, which says itself what is wrong with it.
			if err != nil {
				p.failed++
				// Tried again at a later run, a few times in all: the text is no longer
				// among the "asked for", so its next two runs put it in line again.
				if p.tried[q]++; p.tried[q] < prepareTries {
					delete(p.waiting, q)
				} else {
					delete(p.tried, q)
				}
				if len(p.tried) > statementsSeen {
					p.tried = map[SQL]int{}
				}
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
			old := p.kept[oldest]
			delete(p.kept, oldest)
			p.evicted++
			// Closed here only when no run has it; otherwise by the last run that does.
			if old.gone = true; old.users == 0 {
				out = old.stmt
			}
		}
		delete(p.waiting, q)
		delete(p.tried, q)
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

// release gives back what take answered: the run that held it is over.
func (p *statements) release(k *keptStatement) {
	p.mu.Lock()
	k.users--
	last := k.gone && k.users == 0
	p.mu.Unlock()
	if last {
		k.stmt.Close() // (with the lock let go: see prepare)
	}
}

// close stops the preparing and closes every statement kept (one that a run still has,
// when that run is over).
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
	var now []*sql.Stmt
	for _, k := range p.kept {
		if k.gone = true; k.users == 0 {
			now = append(now, k.stmt)
		}
	}
	p.kept = map[SQL]*keptStatement{}
	p.mu.Unlock()
	for _, stmt := range now { // (with the lock let go: see prepare)
		stmt.Close()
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
		inLine := p.inLine
		p.mu.Unlock()
		if inLine == 0 {
			return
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

	onlyReads bool // a view: a statement that would write is refused (sqltext.go)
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
	kept := t.kept.take(q)
	if kept == nil {
		return nil
	}
	// (Held while it is bound: from then on the transaction's own statement keeps what
	// it needs of it alive, whatever becomes of the kept one.)
	s := t.tx.StmtContext(ctx, kept.stmt)
	t.kept.release(kept)
	if t.bound == nil {
		t.bound = map[SQL]*sql.Stmt{}
	}
	t.bound[q] = s
	return s
}

// statementsOf: the statements kept for each database a store has open.
var statementsOf sync.Map // *sql.DB -> *statements

// nothingHeld is the "done" of a statement that needed no hold (a transaction's own).
func nothingHeld() {}

// keptStmt is q's prepared form for a runner, nil when it has none: the store's own for
// its database, the transaction's for a transaction. done is called when the statement
// has been run.
func keptStmt(ctx context.Context, r runner, q SQL) (stmt *sql.Stmt, done func()) {
	switch x := r.(type) {
	case *sql.DB:
		if p, ok := statementsOf.Load(x); ok {
			kept := p.(*statements)
			if k := kept.take(q); k != nil {
				return k.stmt, func() { kept.release(k) }
			}
		}
	case *sql.Tx:
		if t, ok := ctx.Value(inTx{}).(*inTransaction); ok && t.tx == x {
			if s := t.stmt(ctx, q); s != nil {
				return s, nothingHeld
			}
		}
	}
	return nil, nil
}
