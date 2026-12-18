package main

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A server that cannot start ends slowly.
//
// Docker starts a server that ended again: at once when it had run ten seconds, and
// otherwise after a wait that doubles up to a minute. A start refused for its database
// (a migration that fails, a full disk, a database gone) therefore came round again and
// again, each logging the same refusal, and before a refusal was remembered each copied
// the database and put it back (store/refused.go). So `roxy serve`, refused at its start
// for its database or its folder, waits a minute before it ends, and while it waits it
// answers every request on its port with 503 and the kind of trouble it is, in the
// words of the deep health check ({"status":"failing","problems":["migration"]}: never a
// path or the error's text). Kuma, the deploy and a browser see why the server is down
// instead of a refused connection. A stop (SIGTERM, Ctrl-C) ends the wait at once.

// startFailureWait is how long a refused start of the server waits before it ends.
// (A variable for the tests' sake.)
var startFailureWait = time.Minute

// startFailed ends a command that could not begin: the server slowly, anything else
// at once.
func startFailed(cfg *config.Config, cmd string, err error) error {
	if cmd != "serve" || startFailureWait <= 0 {
		return err
	}
	slog.Error("the server cannot start; it ends in a minute, answering 503 meanwhile", "err", err)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, lerr := net.Listen("tcp", cfg.Listen)
	if lerr != nil {
		ln = nil // (the port is someone else's: the wait is still made)
	}
	return waitFailing(ctx, ln, err, startFailureWait)
}

// waitFailing waits (until ctx ends, at the most) answering every request on ln, if
// there is one, with 503 and the kind of trouble err is; it answers err.
func waitFailing(ctx context.Context, ln net.Listener, err error, wait time.Duration) error {
	if ln != nil {
		body, _ := json.Marshal(map[string]any{"status": "failing", "problems": []string{troubleOf(err)}})
		srv := &http.Server{
			Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Header().Set("Content-Type", "application/json")
				w.Header().Set("Cache-Control", "no-store")
				w.WriteHeader(http.StatusServiceUnavailable)
				w.Write(body)
			}),
			ReadHeaderTimeout: 5 * time.Second,
		}
		safe.Go("answering while the start failed", func() { _ = srv.Serve(ln) })
		defer srv.Close()
	}
	select {
	case <-ctx.Done():
	case <-time.After(wait):
	}
	return err
}

// troubleOf is the deep health check's word for what kept the server from starting.
func troubleOf(err error) string {
	switch {
	case errors.Is(err, store.ErrDiskFull):
		return "disk"
	case errors.Is(err, store.ErrMigration):
		return "migration"
	}
	return "database"
}
