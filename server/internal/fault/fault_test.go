package fault

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"io/fs"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"syscall"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
	_ "modernc.org/sqlite"
)

// fullDatabase is the error SQLite gives when its disk is full: a database held to two
// pages, written past them.
func fullDatabase(t *testing.T) error {
	t.Helper()
	db, err := sql.Open("sqlite", filepath.Join(t.TempDir(), "full.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	for _, q := range []string{`PRAGMA page_size = 512`, `CREATE TABLE t (v TEXT)`, `PRAGMA max_page_count = 3`} {
		if _, err := db.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	for i := 0; i < 100; i++ {
		if _, err = db.Exec(`INSERT INTO t VALUES (?)`, strings.Repeat("x", 400)); err != nil {
			return fmt.Errorf("saving a progress report: %w", err)
		}
	}
	t.Fatal("the database never filled")
	return nil
}

// busyDatabase is the error SQLite gives when another connection holds the database for
// longer than this one waits.
func busyDatabase(t *testing.T) error {
	t.Helper()
	path := filepath.Join(t.TempDir(), "busy.db")
	holder, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer holder.Close()
	if _, err := holder.Exec(`CREATE TABLE t (v INTEGER)`); err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	conn, err := holder.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if _, err := conn.ExecContext(ctx, `BEGIN EXCLUSIVE`); err != nil {
		t.Fatal(err)
	}
	defer conn.ExecContext(ctx, `ROLLBACK`)
	other, err := sql.Open("sqlite", "file:"+path+"?_pragma=busy_timeout(10)")
	if err != nil {
		t.Fatal(err)
	}
	defer other.Close()
	_, err = other.Exec(`INSERT INTO t VALUES (1)`)
	if err == nil {
		t.Fatal("the held database took a write")
	}
	return err
}

func TestFailuresAreToldApart(t *testing.T) {
	full, busy := fullDatabase(t), busyDatabase(t)
	for _, c := range []struct {
		name string
		err  error
		code string
		wait int
	}{
		{"SQLite's disk full", full, CodeDiskFull, 0},
		{"a write the system refused for room", &fs.PathError{Op: "write", Path: "/config/cache/x", Err: syscall.ENOSPC}, CodeDiskFull, 0},
		{"over the quota", fmt.Errorf("saving: %w", &fs.PathError{Op: "write", Path: "/x", Err: syscall.EDQUOT}), CodeDiskFull, 0},
		{"what the store names a full disk", fmt.Errorf("%w (3 MB free in /config): disk I/O error (4874)", store.ErrDiskFull), CodeDiskFull, 0},
		{"a database something else holds", busy, CodeBusy, BusyRetryAfter},
		{"anything else", &fs.PathError{Op: "open", Path: "/config/roxy.db", Err: syscall.EACCES}, CodeServer, 0},
	} {
		code, words, wait := Kind(c.err, "r3f")
		if code != c.code || wait != c.wait || !strings.Contains(words, "reference r3f") {
			t.Errorf("%s (%v): %s %q %d", c.name, c.err, code, words, wait)
		}
	}
}

func TestTheAnswerCarriesItsReferenceAndTheLogTheCause(t *testing.T) {
	var log bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&log, nil)))
	defer slog.SetDefault(old)

	rec := httptest.NewRecorder()
	ref := Answer(rec, httptest.NewRequest(http.MethodHead, "/v1/stream/x", nil), "auth: the profile could not be read", fullDatabase(t), "route", "HEAD /v1/stream/{id}")
	var body struct{ Error, Code, Ref string }
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || rec.Code != 500 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	if body.Ref != ref || body.Code != CodeDiskFull || !strings.Contains(body.Error, ref) || strings.Contains(body.Error, "(13)") {
		t.Errorf("answer: %+v", body)
	}
	if rec.Header().Get(RefHeader) != ref || rec.Header().Get(CodeHeader) != CodeDiskFull {
		t.Errorf("headers: %v", rec.Header())
	}
	for _, want := range []string{"ref=" + ref, "level=ERROR", "database or disk is full", "route=", "auth: the profile could not be read"} {
		if !strings.Contains(log.String(), want) {
			t.Errorf("the log has no %q: %s", want, log.String())
		}
	}
	// Busy: asked to wait.
	rec = httptest.NewRecorder()
	Answer(rec, httptest.NewRequest(http.MethodGet, "/v1/home", nil), "request failed", busyDatabase(t))
	if rec.Header().Get("Retry-After") != "5" || rec.Header().Get(CodeHeader) != CodeBusy {
		t.Errorf("busy: %v %s", rec.Header(), rec.Body.String())
	}
}
