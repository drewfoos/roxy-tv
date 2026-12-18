package api

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"runtime"
	"strings"
	"testing"
)

// The admin sees the server process: its memory, goroutines and open files. Nothing
// showed them, so a server that grew was invisible until something ended it. An ordinary
// user is refused.
func TestTheAdminSeesTheProcess(t *testing.T) {
	w := newAuthWorld(t)
	if rec := w.do(http.MethodGet, "/v1/system/process", bearer(w.aliceTok)); rec.Code != http.StatusForbidden {
		t.Fatalf("an ordinary user: %d, want 403", rec.Code)
	}
	rec := w.do(http.MethodGet, "/v1/system/process", bearer(w.adminTok))
	if rec.Code != http.StatusOK {
		t.Fatalf("the admin: %d %s", rec.Code, rec.Body)
	}
	var got processFigures
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if got.HeapBytes == 0 || got.HeldBytes < got.HeapBytes || got.HeapGoalBytes == 0 {
		t.Errorf("memory: heap %d, held %d, goal %d", got.HeapBytes, got.HeldBytes, got.HeapGoalBytes)
	}
	if got.Goroutines < 2 || got.Procs < 1 || got.GoVersion == "" || got.StartedAt == "" {
		t.Errorf("goroutines %d, procs %d, go %q, started %q", got.Goroutines, got.Procs, got.GoVersion, got.StartedAt)
	}
	if runtime.GOOS == "linux" && (got.RSSBytes == 0 || got.OpenFiles == 0 || got.Threads == 0 || got.OpenFilesLimit == 0) {
		t.Errorf("from /proc: rss %d, open files %d of %d, threads %d", got.RSSBytes, got.OpenFiles, got.OpenFilesLimit, got.Threads)
	}
}

// The log says when the memory the runtime holds passes its mark (80% of GOMEMLIMIT, or
// 1 GB without one), once, and again only after it was back well under.
func TestTheMemoryPassingItsMarkIsLogged(t *testing.T) {
	var logged bytes.Buffer
	old := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&logged, nil)))
	t.Cleanup(func() { slog.SetDefault(old) })
	count := func() int { return strings.Count(logged.String(), "holds more than it should") }

	var m memoryWatch
	m.look(100<<20, 200<<20, 0, 30) // no limit: the mark is 1 GB
	if count() != 0 {
		t.Fatalf("200 MB with no limit was said: %s", logged.String())
	}
	m.look(1<<30, 1100<<20, 0, 30)
	m.look(1<<30, 1200<<20, 0, 30) // still over: said once
	if count() != 1 {
		t.Fatalf("past 1 GB with no limit, said %d times: %s", count(), logged.String())
	}
	m.look(100<<20, 700<<20, 0, 30) // back under three quarters of the mark
	m.look(1<<30, 1100<<20, 0, 30)
	if count() != 2 || !strings.Contains(logged.String(), "back under") {
		t.Fatalf("over, under, over again: said %d times: %s", count(), logged.String())
	}
	var limited memoryWatch
	limited.look(300<<20, 420<<20, 512<<20, 30) // 82% of a 512 MB GOMEMLIMIT
	if count() != 3 {
		t.Errorf("past 80%% of GOMEMLIMIT was not said: %s", logged.String())
	}
}
