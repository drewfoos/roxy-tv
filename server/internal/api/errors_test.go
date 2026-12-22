package api

import (
	"bytes"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"testing"

	_ "modernc.org/sqlite"
)

// logText is what was logged, read by a test while the server it started goes on: a router's
// own work (the encoder looked for at a start) logs from goroutines of its own, and a plain
// buffer read under one of them was a data race, seen on CI.
type logText struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *logText) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func (l *logText) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.String()
}

func (l *logText) Reset() {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.b.Reset()
}

// captureLog collects what is logged while a test runs.
func captureLog(t *testing.T) *logText {
	t.Helper()
	var buf logText
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&buf, &slog.HandlerOptions{Level: slog.LevelDebug})))
	t.Cleanup(func() { slog.SetDefault(old) })
	return &buf
}

func dbFailure(t *testing.T) error {
	t.Helper()
	db, err := sql.Open("sqlite", ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	_, err = db.Exec(`SELECT secret_column FROM secret_table`)
	if err == nil {
		t.Fatal("the database did not refuse the query")
	}
	return err
}

// A failure of the server's own is answered with a reference, and what failed is in the
// log under that reference. The error's text was the answer: a query the database
// refused, with its table's name; a path on the server's disk.
func TestServerErrorsGoToTheLogNotTheAnswer(t *testing.T) {
	log := captureLog(t)
	for name, err := range map[string]error{
		"the database's": dbFailure(t),
		"the disk's":     &fs.PathError{Op: "open", Path: "/config/roxy.db", Err: syscall.EACCES},
		"a wrapped one":  fmt.Errorf("could not note this library's files: %w", dbFailure(t)),
	} {
		log.Reset()
		rec := httptest.NewRecorder()
		serverError(rec, httptest.NewRequest(http.MethodGet, "/v1/items", nil), err)
		var answer struct{ Error, Ref string }
		if e := json.Unmarshal(rec.Body.Bytes(), &answer); e != nil || rec.Code != 500 || answer.Ref == "" || !strings.Contains(answer.Error, answer.Ref) {
			t.Fatalf("%s: %d %s", name, rec.Code, rec.Body.String())
		}
		for _, inside := range []string{"secret_table", "secret_column", "SQL", "/config", "roxy.db", "permission denied", err.Error()} {
			if strings.Contains(rec.Body.String(), inside) {
				t.Errorf("%s: the answer says %q: %s", name, inside, rec.Body.String())
			}
		}
		if !strings.Contains(log.String(), "ref="+answer.Ref) || !strings.Contains(log.String(), "level=ERROR") {
			t.Errorf("%s: not in the log under its reference %s: %s", name, answer.Ref, log.String())
		}
	}
	// Two failures, two references.
	a, b := errorRef(), errorRef()
	if a == b || len(a) < 8 {
		t.Errorf("references: %q %q", a, b)
	}
}

// What a caller got wrong is said in the error's own words; the same branch answering an
// error that is really the database's or the disk's does not pass its text on.
func TestRefuseDoesNotPassOnTheServersOwnErrors(t *testing.T) {
	captureLog(t)
	for name, c := range map[string]struct {
		err  error
		code int
		says string
	}{
		"a name that is taken":     {errors.New("someone already has that name"), 400, "someone already has that name"},
		"a limit":                  {fmt.Errorf("at most %d profiles per account", 5), 400, "at most 5 profiles per account"},
		"another service's answer": {errors.New("Sonarr did not answer: connection refused"), 409, "Sonarr did not answer"},
		"the database's":           {dbFailure(t), 500, ""},
		"the database's, wrapped":  {fmt.Errorf("saving the profile: %w", dbFailure(t)), 500, ""},
		"a row that is not there":  {fmt.Errorf("profile: %w", sql.ErrNoRows), 500, ""},
		"the disk's":               {&fs.PathError{Op: "open", Path: "/config/avatars/x.png", Err: syscall.ENOSPC}, 500, ""},
		"the disk's, wrapped":      {fmt.Errorf("avatar: %w", &os.LinkError{Op: "rename", Old: "/config/a", New: "/config/b", Err: syscall.EXDEV}), 500, ""},
		"a system call's":          {os.NewSyscallError("fsync", syscall.EIO), 500, ""},
	} {
		rec := httptest.NewRecorder()
		asked := c.code
		if asked == 500 {
			asked = 400 // the branch thought it was the caller's mistake
		}
		refuse(rec, httptest.NewRequest(http.MethodPost, "/v1/me/profiles", nil), asked, c.err)
		if rec.Code != c.code {
			t.Errorf("%s: %d, want %d: %s", name, rec.Code, c.code, rec.Body.String())
		}
		if c.says != "" && !strings.Contains(rec.Body.String(), c.says) {
			t.Errorf("%s: the caller is not told %q: %s", name, c.says, rec.Body.String())
		}
		if c.code == 500 && (strings.Contains(rec.Body.String(), "/config") || strings.Contains(rec.Body.String(), "secret") || strings.Contains(rec.Body.String(), "no rows")) {
			t.Errorf("%s: its text went out: %s", name, rec.Body.String())
		}
	}
}

// Through the router: a table the handler needs is gone, and the answer does not name it.
func TestABrokenDatabaseIsNotDescribedToTheCaller(t *testing.T) {
	w := newMusicWorld(t)
	log := captureLog(t)
	if _, err := w.st.DB().Exec(`ALTER TABLE music_playlists RENAME TO music_playlists_gone`); err != nil {
		t.Fatal(err)
	}
	rec := w.do("GET", "/v1/music/playlists", w.aliceTok, nil)
	if rec.Code != 500 || strings.Contains(rec.Body.String(), "music_playlists") || strings.Contains(rec.Body.String(), "SQL") || strings.Contains(rec.Body.String(), "no such table") {
		t.Fatalf("a list from a broken database: %d %s", rec.Code, rec.Body.String())
	}
	if !strings.Contains(log.String(), "music_playlists") {
		t.Errorf("the log does not say what broke: %s", log.String())
	}
}

// No handler writes an error's own text as a server error, and none passes one on as the
// caller's mistake without refuse looking at it first.
func TestNoHandlerAnswersWithAnErrorsOwnText(t *testing.T) {
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	server := regexp.MustCompile(`writeError\(w, (5\d\d|http\.StatusInternalServerError|http\.StatusBadGateway|http\.StatusServiceUnavailable)[^\n]*\.Error\(\)`)
	callers := regexp.MustCompile(`writeError\(w, (4\d\d|http\.Status[A-Za-z]+), [A-Za-z_][A-Za-z0-9_]*\.Error\(\)\)`)
	for _, f := range files {
		if strings.HasSuffix(f, "_test.go") {
			continue
		}
		src, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		for i, line := range strings.Split(string(src), "\n") {
			if m := server.FindString(line); m != "" {
				t.Errorf("%s:%d answers a server error with the error's text (use serverError): %s", f, i+1, strings.TrimSpace(line))
			}
			if callers.MatchString(line) {
				t.Errorf("%s:%d passes an error's text on without looking at it (use refuse): %s", f, i+1, strings.TrimSpace(line))
			}
		}
	}
}

// Nothing of Roxy's is for another origin's page to show, another port of this host
// included: its <img> would be sent the media cookie with the request.
func TestAnswersAreForThisOriginOnly(t *testing.T) {
	w := newAuthWorld(t)
	for _, p := range []string{"/healthz", "/v1/system/info", "/v1/items/item1/images/poster", "/", "/v1/no/such"} {
		rec := w.do(http.MethodGet, p, bearer(w.aliceTok))
		if got := rec.Header().Get("Cross-Origin-Resource-Policy"); got != "same-origin" {
			t.Errorf("GET %s: Cross-Origin-Resource-Policy %q", p, got)
		}
	}
}
