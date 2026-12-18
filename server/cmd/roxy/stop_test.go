package main

import (
	"bytes"
	"context"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// lockedBuffer is a log the server's goroutines may write to at once.
type lockedBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *lockedBuffer) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func (l *lockedBuffer) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.String()
}

// fakeDB counts the writes made after it was closed.
type fakeDB struct {
	closed atomic.Bool
	late   atomic.Int32
	closes atomic.Int32
	log    *lockedBuffer
	at     int // where the log stood when it was closed
}

func (d *fakeDB) write() {
	if d.closed.Load() {
		d.late.Add(1)
	}
}

func (d *fakeDB) Close() error {
	d.at = len(d.log.String())
	d.closed.Store(true)
	d.closes.Add(1)
	return nil
}

// A stopping server tells its background work (its context ends), waits for it (for a
// while), and closes the database only then; and the log says "stopping" and "stopped".
// It closed the database while scans and lookups were still writing ("sql: database is
// closed" at every stop), and a clean stop looked like a crash in the log.
func TestServeEndsItsWorkersBeforeClosingTheDatabase(t *testing.T) {
	log := &lockedBuffer{}
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(log, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	db := &fakeDB{log: log}

	ctx, cancel := context.WithCancel(context.Background())
	started := make(chan struct{})
	safe.Work("a scan", func() {
		close(started)
		for ctx.Err() == nil {
			db.write()
			time.Sleep(5 * time.Millisecond)
		}
		time.Sleep(300 * time.Millisecond) // the item in hand is finished and saved
		db.write()
	})
	<-started
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	served := make(chan error, 1)
	go func() { served <- serveAndEnd(ctx, ln, http.NotFoundHandler()) }()
	cancel() // SIGTERM
	select {
	case err := <-served:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("serve did not return")
	}
	closeDatabase(db, true)
	time.Sleep(400 * time.Millisecond)
	if n := db.late.Load(); n != 0 {
		t.Errorf("%d writes came after the database was closed", n)
	}
	text := log.String()
	stopping, stopped := strings.Index(text, "msg=stopping"), strings.Index(text, "msg=stopped")
	if stopping < 0 || stopped < 0 || stopping > db.at || stopped < db.at {
		t.Errorf("want \"stopping\" before the database is closed and \"stopped\" after it; the log:\n%s", text)
	}
}

// Work that does not end is not waited for past workersGrace: the server still stops.
func TestServeDoesNotWaitForeverForItsWorkers(t *testing.T) {
	old := workersGrace
	workersGrace = 200 * time.Millisecond
	t.Cleanup(func() { workersGrace = old })
	release := make(chan struct{})
	t.Cleanup(func() { close(release) })
	safe.Work("stuck", func() { <-release })
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	served := make(chan error, 1)
	go func() { served <- serveAndEnd(ctx, ln, http.NotFoundHandler()) }()
	cancel()
	select {
	case <-served:
	case <-time.After(5 * time.Second):
		t.Fatal("serve waited for work that does not end")
	}
}
