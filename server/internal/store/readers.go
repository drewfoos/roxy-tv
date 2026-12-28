package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"modernc.org/sqlite"

	"github.com/roxy-media/roxy/server/internal/dbwatch"
	"github.com/roxy-media/roxy/server/internal/safe"
)

// One writer and a few read-only connections (docs/DATABASE.md, stage 7).
//
// SQLite in WAL mode lets any number of connections read while one writes. With the one
// connection the store has had, a read waits for every other read and every write, and
// the other way round. So there are readersByDefault more connections that only read:
// what asks goes to them, what changes things stays on the one that writes.
// ROXY_DB_READERS=n makes them n, and 0 is the store with its one connection.
//
// On by default since 2026-12-28: they had been run on slow storage and on a small
// machine, and for two weeks on a real server where no statement found the database
// locked and no emptying of the log was given up.
//
// Which connection a statement uses is decided here and nowhere else, by what the
// statement is: a SELECT (or a WITH that only reads) run on the store's database goes to
// a reader. Everything run on a transaction stays on that transaction, its reads too (it
// has to see what it wrote). The readers are opened read-only and with query_only: a
// statement that writes, sent to one by mistake, fails with an error; it cannot write.
//
// A write is seen by every read that begins after it was committed, on any connection:
// a function that writes and then reads sees its write.
//
// The cost is the write-ahead log. SQLite starts the log over when nobody is reading
// from it, and with readers always at work that moment may not come: the log grows.
// The store empties it on purpose when it is past walEmptiedPast (Checkpoint says how,
// and what waits for it); if a reader cannot be had in time it gives up and tries again
// later, and later still each time it gives up. That size is where the emptying begins,
// not a ceiling: while a read that does not end keeps the log from being emptied, it
// grows, and the server's log says so. When the store closes the readers close first, and SQLite empties the
// log with the last connection.
//
// The planner's statistics are read by a connection once, with the schema. After they
// are gathered on the writer, the readers' connections are told they are old and are
// not used again (syncStatistics): each would go on planning by the old ones. (SQLite's own way to have a connection read
// them again, "ANALYZE sqlite_schema", asks for a write and is refused on a read-only
// connection: tried.)

// (Variables for the tests' sake only.)
var (
	// walEmptiedPast is from what size the write-ahead log is emptied on purpose.
	walEmptiedPast int64 = 32 << 20
	// walLookedAtEvery is how often its size is looked at.
	walLookedAtEvery = 5 * time.Second
	// readersTakenWithin is how long the closing of the store, and the statistics, wait
	// to have every reader.
	readersTakenWithin = 10 * time.Second
	// logEmptiedWithin is how long an emptying of the log waits for them: short, the
	// connection that writes being held meanwhile (every write waits that long when a
	// read does not end in it).
	logEmptiedWithin = time.Second
	// emptiedAgainAtMost is the longest an emptying that keeps giving up waits before
	// its next try.
	emptiedAgainAtMost = 5 * time.Minute
)

const (
	// readersByDefault is how many there are when ROXY_DB_READERS is not set.
	readersByDefault = 4
	// readersAtMost bounds ROXY_DB_READERS.
	readersAtMost = 16
)

// readers is the store's read-only side.
type readers struct {
	db    *sql.DB
	n     int
	stmts *statements
	age   *dbwatch.Age // made old when the planner's statistics were gathered anew

	stop    context.CancelFunc
	watcher sync.WaitGroup

	mu         sync.Mutex
	closed     bool
	emptied    int       // times the log was emptied on purpose
	emptiedAt  time.Time // when it last was
	gaveUp     int       // times a reader could not be had in time
	lastMoved  int64     // how large the log was when it last was
	lastPaused time.Duration
	again      time.Duration // how long an emptying that gave up waits for its next try (0: it did not)
}

// readersOf: the read-only side of each database a store has open with readers.
var readersOf sync.Map // *sql.DB (the writer's) -> *readers

// readersWanted is how many read-only connections to open, 0 for none: ROXY_DB_READERS,
// or readersByDefault where that is not set or is no number.
func readersWanted() int {
	set := strings.TrimSpace(os.Getenv("ROXY_DB_READERS"))
	if set == "" {
		return readersByDefault
	}
	n, err := strconv.Atoi(set)
	if err != nil {
		slog.Warn("store: ROXY_DB_READERS is not a number; the default is used", "set", set, "readers", readersByDefault)
		return readersByDefault
	}
	return min(max(n, 0), readersAtMost)
}

// openReaders opens n read-only connections to the store's database, after the
// migrations and the first statistics were done on the writer.
func (s *Store) openReaders(n int) error {
	// mode=ro and query_only: nothing sent to these can change the database. No
	// journal_mode here: a read-only connection cannot set it, and finds the WAL it is in.
	dsn := fmt.Sprintf("file:%s?mode=ro&_pragma=query_only(ON)&_pragma=foreign_keys(ON)&_pragma=busy_timeout(5000)", s.path)
	connector, err := sqlite.NewConnector(dsn)
	if err != nil {
		return err
	}
	// (Their connections can be told they are old: syncStatistics.)
	age := &dbwatch.Age{}
	db := sql.OpenDB(s.watch.AgingConnector(connector, age))
	db.SetMaxOpenConns(n)
	db.SetMaxIdleConns(n)
	if err := db.Ping(); err != nil {
		db.Close()
		return fmt.Errorf("opening the read-only connections: %w", err)
	}
	ctx, stop := context.WithCancel(context.Background())
	r := &readers{db: db, n: n, stop: stop, age: age}
	if s.stmts != nil {
		r.stmts = newStatements(db)
		statementsOf.Store(db, r.stmts)
	}
	s.rd = r
	readersOf.Store(s.db, r)
	// The log is looked at now and then. (Its file is cut back to walEmptiedPast each time
	// it starts over: journal_size_limit, set on the connection that writes, openUpTo.)
	r.watcher.Add(1)
	safe.Go("store: the log's watch", func() {
		defer r.watcher.Done()
		tick := time.NewTicker(walLookedAtEvery)
		defer tick.Stop()
		// An emptying that gave up is tried again later and later (twice the wait each
		// time, up to emptiedAgainAtMost): while a read that does not end keeps it from
		// succeeding, each try holds the writes back for nothing.
		var wait time.Duration
		var notBefore time.Time
		tries := 0
		for {
			select {
			case <-ctx.Done():
				return
			case now := <-tick.C:
				size := sizeOfFile(s.path + "-wal")
				if size <= walEmptiedPast || now.Before(notBefore) {
					continue
				}
				if err := safe.DoErr("store: emptying the log", nil, func() error { _, err := s.Checkpoint(ctx); return err }); err == nil {
					wait, tries, notBefore = 0, 0, time.Time{}
					r.mu.Lock()
					r.again = 0
					r.mu.Unlock()
				} else if ctx.Err() == nil {
					tries++
					wait = min(max(2*wait, 2*walLookedAtEvery), emptiedAgainAtMost)
					notBefore = time.Now().Add(wait)
					r.mu.Lock()
					r.again = wait
					r.mu.Unlock()
					// Said at the first failure, and from then on only at the longest
					// wait: once every five minutes for as long as it lasts. The log goes
					// on growing meanwhile: the size it is emptied at is not a ceiling.
					if tries == 1 || wait == emptiedAgainAtMost {
						slog.Warn("store: the write-ahead log was not emptied and goes on growing", "err", err,
							"megabytes", size>>20, "tries", tries, "again in", wait.String())
					}
				}
			}
		}
	})
	slog.Info("store: read-only connections opened", "readers", n)
	return nil
}

// closeReaders stops the look at the log and closes the read-only side.
//
// Every reader is taken first, as for an emptying of the log: when they are closed no
// read is under way on one and none can begin. Closed without that, a read that had
// just been given a connection not opened yet would open it AFTER the connection that
// writes had closed and taken the log's files with it, and make them again: a store
// that was closed, with files appearing beside its database (found by the API's suite
// run with readers on, one run in six: a test's folder could not be removed).
func (s *Store) closeReaders() {
	r := s.rd
	if r == nil {
		return
	}
	r.mu.Lock()
	again := r.closed
	r.closed = true
	r.mu.Unlock()
	if again {
		return
	}
	r.stop()
	r.watcher.Wait()
	took, cancel := context.WithTimeout(context.Background(), readersTakenWithin)
	defer cancel()
	held := make([]*sql.Conn, 0, r.n)
	for i := 0; i < r.n; i++ {
		c, err := r.db.Conn(took)
		if err != nil {
			// A read that does not end in time: closed when it does (it is not waited for).
			slog.Warn("store: a read was still under way when the store closed", "err", err)
			break
		}
		held = append(held, c)
	}
	readersOf.Delete(s.db)
	statementsOf.Delete(r.db)
	// The database first: the reads that wait for a connection are refused by it and
	// go. The statements kept are closed after that and not before: closing one waits
	// for the runs of it that are under way, and those wait for the connections held
	// here (the test of a store closed under reads hung on exactly that).
	if err := r.db.Close(); err != nil {
		slog.Warn("store: closing the read-only connections", "err", err)
	}
	for _, c := range held {
		// (Given back to a database that is closed: closed for good.)
		if err := c.Close(); err != nil {
			slog.Warn("store: closing a read-only connection", "err", err)
		}
	}
	r.stmts.close()
	// (s.rd stays: what still asks for a reader is answered "the database is closed".)
}

// readsOnly: q asks and changes nothing, so it may go to a read-only connection. A
// SELECT; or a WITH in which no word that writes stands at all (a WITH can end in an
// INSERT, an UPDATE or a DELETE: told apart by not finding those words anywhere in it,
// which sends a WITH that merely mentions one to the writer, where it is as right).
func readsOnly(q SQL) bool {
	s := strings.TrimLeft(string(q), " \t\r\n")
	if len(s) < 7 {
		return false
	}
	head := strings.ToUpper(s[:6])
	if head == "SELECT" {
		// (The word itself, not the beginning of a longer one.)
		c := s[6]
		return !(c == '_' || c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')
	}
	if !strings.HasPrefix(head, "WITH") || !(s[4] == ' ' || s[4] == '\n' || s[4] == '\t' || s[4] == '\r') {
		return false
	}
	up := strings.ToUpper(s)
	for _, word := range []string{"INSERT", "UPDATE", "DELETE", "REPLACE"} {
		if strings.Contains(up, word) {
			return false
		}
	}
	return true
}

// readingPragmas are the PRAGMAs that only look: the ones a view may run.
var readingPragmas = map[string]bool{"quick_check": true, "integrity_check": true, "foreign_key_check": true,
	"table_info": true, "index_list": true, "page_count": true, "page_size": true, "freelist_count": true}

// viewMayRun: q only reads, by what a view is held to: what readsOnly lets through, and
// a PRAGMA that only looks (named above, and given no value).
func viewMayRun(q SQL) bool {
	if readsOnly(q) {
		return true
	}
	s := strings.TrimLeft(string(q), " \t\r\n")
	if len(s) < 8 || !strings.EqualFold(s[:7], "PRAGMA ") || strings.Contains(s, "=") {
		return false
	}
	name := strings.ToLower(strings.TrimSpace(s[7:]))
	if i := strings.IndexAny(name, "( ;"); i >= 0 {
		name = name[:i]
	}
	return readingPragmas[name]
}

// forReading is where a long look that only reads is run: on the read-only connections
// when there are some (so it holds no write back), on the store's one connection
// otherwise. For what the three statement functions would not send there themselves (a
// PRAGMA that checks the database).
func (s *Store) forReading() runner {
	if r := s.rd; r != nil {
		return r.db
	}
	return s.db
}

// readerFor is the runner a statement goes to: a read-only connection for a read sent to
// a store's database that has them, the runner it was given otherwise.
func readerFor(r runner, q SQL) runner {
	db, ok := r.(*sql.DB)
	if !ok {
		return r
	}
	rd, ok := readersOf.Load(db)
	if !ok || !readsOnly(q) {
		return r
	}
	return rd.(*readers).db
}

// Checkpointed is what an emptying of the write-ahead log did.
type Checkpointed struct {
	Bytes  int64         // how large the log was
	Paused time.Duration // how long new reads were held back
}

// Checkpoint moves the write-ahead log into the database and starts the log over.
// Without read-only connections it is SQLite's own checkpoint on the one connection.
//
// With them it goes in an order that holds reads back for as short a moment as there is:
//
//  1. The connection that writes is taken, waiting its turn among the writes. No reader
//     is held while that wait lasts (a write can take seconds on a slow disk).
//  2. The log is moved into the database as far as it goes with reads still under way
//     (PASSIVE). That is the writing to disk, and no read waits for it.
//  3. Every reader is taken: the reads under way finish, new ones wait. When that takes
//     longer than logEmptiedWithin it gives up, to try again at the next look.
//  4. What is left is moved and the log's file cut to nothing (TRUNCATE): nothing was
//     written since step 2, the writer being held, so this is short.
//
// Writes wait for all of it, as they wait for any checkpoint.
func (s *Store) Checkpoint(ctx context.Context) (Checkpointed, error) {
	var out Checkpointed
	if ctx.Value(inTx{}) != nil {
		return out, errors.New("store: the log cannot be emptied from inside a transaction (it holds the connection that writes)")
	}
	out.Bytes = sizeOfFile(s.path + "-wal")
	checkpoint := func(on runner, how SQL) error {
		var busy, log, moved int64
		// (Its two counts are 0 after a log that was emptied: its size says how much.)
		if err := queryRowSQL(ctx, on, `PRAGMA wal_checkpoint(`+how+`)`).Scan(&busy, &log, &moved); err != nil {
			return err
		}
		if busy != 0 && how == `TRUNCATE` {
			return errors.New("the write-ahead log could not be emptied: something is still reading from it")
		}
		return nil
	}
	r := s.rd
	if r == nil {
		return out, checkpoint(s.db, `TRUNCATE`)
	}
	writer, err := s.db.Conn(ctx)
	if err != nil {
		return out, err
	}
	defer writer.Close()
	if err := checkpoint(writer, `PASSIVE`); err != nil {
		return out, err
	}
	took, cancel := context.WithTimeout(ctx, logEmptiedWithin)
	defer cancel()
	start := time.Now()
	held := make([]*sql.Conn, 0, r.n)
	defer func() {
		for _, c := range held {
			c.Close()
		}
	}()
	for i := 0; i < r.n; i++ {
		c, err := r.db.Conn(took)
		if err != nil {
			r.mu.Lock()
			r.gaveUp++
			r.mu.Unlock()
			return out, fmt.Errorf("a read was still under way after %v: the write-ahead log is emptied at the next look (%w)", logEmptiedWithin, err)
		}
		held = append(held, c)
	}
	err = checkpoint(writer, `TRUNCATE`)
	out.Paused = time.Since(start)
	r.mu.Lock()
	if err == nil {
		r.emptied++
		r.emptiedAt = time.Now()
		r.lastMoved, r.lastPaused = out.Bytes, out.Paused
	}
	r.mu.Unlock()
	return out, err
}

// syncStatistics has every read-only connection plan by the statistics just gathered on
// the writer. A connection reads them once, when it is opened, so the connections that
// are open are told they are old: none of them is used for another statement, and the
// ones opened in their place read the new figures. Nothing is waited for and nothing is
// held (the statements kept prepared for the readers are prepared again on the new
// connections by themselves).
//
// (It first took every reader and closed it: that could run out of time with a read
// under way, leaving some on the old figures, and it held the other reads back while it
// waited.)
func (s *Store) syncStatistics() {
	if r := s.rd; r != nil {
		r.age.Old()
	}
}

// ReadersInfo is how the read-only side stands.
type ReadersInfo struct {
	Readers    int // 0: there are none (the store has its one connection)
	Open, Busy int
	Waits      int64
	Waited     time.Duration
	Emptied    int // times the write-ahead log was emptied on purpose
	EmptiedAt  time.Time
	GaveUp     int
	TriesAgain time.Duration // how long an emptying that gave up waits before its next try (0: the last one went through)
	LastBytes  int64         // how large the log was at the last emptying
	LastPaused time.Duration
}

func (s *Store) readersInfo() ReadersInfo {
	r := s.rd
	if r == nil {
		return ReadersInfo{}
	}
	pool := r.db.Stats()
	r.mu.Lock()
	defer r.mu.Unlock()
	return ReadersInfo{Readers: r.n, Open: pool.OpenConnections, Busy: pool.InUse, Waits: pool.WaitCount, Waited: pool.WaitDuration,
		Emptied: r.emptied, EmptiedAt: r.emptiedAt, GaveUp: r.gaveUp, TriesAgain: r.again, LastBytes: r.lastMoved, LastPaused: r.lastPaused}
}
