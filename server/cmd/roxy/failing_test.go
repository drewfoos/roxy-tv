package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// (The other tests' refused starts end at once.)
func init() { startFailureWait = 0 }

// A start refused for its database ended at once, and Docker started it again a minute
// later at the most, over and over (each, before refusals were remembered, copying the
// database and putting it back). It now waits before it ends, answers 503 with the kind
// of trouble meanwhile, and a stop ends the wait at once.
func TestAFailedStartWaitsBeforeItEnds(t *testing.T) {
	refused := fmt.Errorf("the upgrade: %w", store.ErrMigration)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	began := time.Now()
	done := make(chan error, 1)
	go func() { done <- waitFailing(context.Background(), ln, refused, 600*time.Millisecond) }()
	for _, path := range []string{"/healthz", "/healthz?deep=1", "/v1/system/info", "/"} {
		resp, err := http.Get("http://" + ln.Addr().String() + path)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		if resp.StatusCode != http.StatusServiceUnavailable || string(body) != `{"problems":["migration"],"status":"failing"}` {
			t.Errorf("%s while the start waits: %d %s", path, resp.StatusCode, body)
		}
	}
	select {
	case err := <-done:
		t.Fatalf("the wait ended after %v: %v", time.Since(began), err)
	case <-time.After(200 * time.Millisecond):
	}
	if err := <-done; err != refused {
		t.Fatalf("the wait ended with %v", err)
	}
	if took := time.Since(began); took < 600*time.Millisecond {
		t.Fatalf("the wait ended after %v", took)
	}
	if _, err := http.Get("http://" + ln.Addr().String() + "/healthz"); err == nil {
		t.Error("the port still answers once the start has ended")
	}

	// A stop ends the wait at once.
	ctx, stop := context.WithCancel(context.Background())
	go func() { time.Sleep(50 * time.Millisecond); stop() }()
	began = time.Now()
	if err := waitFailing(ctx, nil, refused, time.Minute); err != refused || time.Since(began) > 5*time.Second {
		t.Fatalf("stopped while it waits: %v after %v", err, time.Since(began))
	}
	for err, want := range map[error]string{store.ErrDiskFull: "disk", fmt.Errorf("x: %w", store.ErrMigration): "migration", errors.New("malformed"): "database"} {
		if got := troubleOf(err); got != want {
			t.Errorf("the trouble of %v: %s, want %s", err, got, want)
		}
	}

	// The server's own start: refused for a database that went missing, it waits.
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "roxy.db.before-0061"), []byte("a database's copy"), 0o600); err != nil {
		t.Fatal(err)
	}
	t.Setenv("ROXY_DATA_DIR", dir)
	t.Setenv("ROXY_LISTEN", "127.0.0.1:0")
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	startFailureWait = 400 * time.Millisecond
	t.Cleanup(func() { startFailureWait = 0 })
	began = time.Now()
	err = run([]string{"serve"})
	if err == nil || !strings.Contains(err.Error(), "Put the database back") || time.Since(began) < 400*time.Millisecond {
		t.Fatalf("a refused start ended after %v: %v", time.Since(began), err)
	}
	// Anything but the server ends at once.
	began = time.Now()
	if err := run([]string{"scan"}); err == nil || time.Since(began) > 300*time.Millisecond {
		t.Fatalf("a refused scan ended after %v: %v", time.Since(began), err)
	}
}
