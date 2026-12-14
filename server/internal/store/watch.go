package store

import (
	"context"
	"log/slog"
	"os"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/dbwatch"
)

// What the server knows of its own database while it runs: every statement and
// transaction is timed where it passes the driver (package dbwatch), and the admin's
// Database page shows it. Nothing here reads a value bound to a statement.

// statementTextsKept bounds what the watch remembers: the store has a few hundred
// statements, and the lists whose text is put together at run time a few dozen shapes
// each. Past it the rest is counted under one name.
const statementTextsKept = 512

// slowStatement is from where a statement is written to the log (its text and its time,
// once a minute a statement at most). A variable for the tests' sake only.
var slowStatement = 250 * time.Millisecond

// SlowStatement is from how long a statement counts as slow.
func SlowStatement() time.Duration { return slowStatement }

func newWatch() *dbwatch.Watch {
	w := dbwatch.New(statementTextsKept)
	w.OnSlow(slowStatement, func(text string, took time.Duration, untold int) {
		slog.Warn("store: a slow statement", "took", took.Round(time.Millisecond).String(),
			"more_since_last_said", untold, "statement", OneLine(text, 400))
	})
	return w
}

// OneLine is a statement's text on one line (the store writes its statements over
// several, indented), cut to at most max bytes.
func OneLine(text string, max int) string {
	text = strings.Join(strings.Fields(text), " ")
	if len(text) > max {
		cut := max
		for cut > 0 && text[cut]&0xC0 == 0x80 { // (not inside a character)
			cut--
		}
		text = text[:cut] + "…"
	}
	return text
}

// DatabaseInfo is the database as it stands and what passed through it since the server
// started.
type DatabaseInfo struct {
	// The database is Pages of PageBytes each. Its file on disk can be smaller than that:
	// what was written lately is in the write-ahead log until SQLite moves it over.
	PageBytes int64
	Pages     int64
	FreePages int64 // pages that hold nothing (a VACUUM would give them back)
	FileBytes int64 // the database's file on disk
	LogBytes  int64 // its write-ahead log on disk

	Connections     int           // how many the store may open
	ConnectionsOpen int           //
	ConnectionsBusy int           // in use this moment
	Waits           int64         // times a caller had to wait for a connection
	Waited          time.Duration // and for how long, in all

	StatisticsAt time.Time // when the planner's statistics were last gathered in full (statistics.go)

	Prepared   StatementsKept // the statements kept prepared (prepared.go), on both sides
	PreparedOn bool           // false when ROXY_DB_PREPARED=0 turned them off

	// The read-only connections beside the one above (readers.go); Readers.Readers is 0
	// when there are none.
	Readers ReadersInfo

	Watch dbwatch.Snapshot
}

// DatabaseInfo reads the database's sizes and what the watch has counted.
func (s *Store) DatabaseInfo(ctx context.Context) (DatabaseInfo, error) {
	var info DatabaseInfo
	for q, at := range map[SQL]*int64{
		`PRAGMA page_size`:      &info.PageBytes,
		`PRAGMA page_count`:     &info.Pages,
		`PRAGMA freelist_count`: &info.FreePages,
	} {
		if err := queryRowSQL(ctx, s.db, q).Scan(at); err != nil {
			return info, err
		}
	}
	info.FileBytes = sizeOfFile(s.path)
	info.LogBytes = sizeOfFile(s.path + "-wal")
	pool := s.db.Stats()
	info.Connections = pool.MaxOpenConnections
	info.ConnectionsOpen = pool.OpenConnections
	info.ConnectionsBusy = pool.InUse
	info.Waits = pool.WaitCount
	info.Waited = pool.WaitDuration
	info.StatisticsAt = s.StatisticsAt()
	info.Prepared, info.PreparedOn = s.stmts.counts(), s.stmts != nil
	info.Readers = s.readersInfo()
	if r := s.rd; r != nil {
		theirs := r.stmts.counts()
		info.Prepared.Kept += theirs.Kept
		info.Prepared.Prepared += theirs.Prepared
		info.Prepared.Reused += theirs.Reused
		info.Prepared.Evicted += theirs.Evicted
		info.Prepared.Failed += theirs.Failed
	}
	info.Watch = s.watch.Snapshot()
	return info, nil
}

// Statements is how many statements the store has run: tests count what a request costs
// by it.
func (s *Store) Statements() int64 { return s.watch.Statements() }

// sizeOfFile is a file's size, 0 for one that is not there.
func sizeOfFile(path string) int64 {
	fi, err := os.Stat(path)
	if err != nil {
		return 0
	}
	return fi.Size()
}
