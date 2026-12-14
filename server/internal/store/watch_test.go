package store

import (
	"bytes"
	"context"
	"log/slog"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// The store counts its own statements, and what it says of the database adds up.
func TestDatabaseInfo(t *testing.T) {
	st, err := Open(filepath.Join(t.TempDir(), "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	before := st.Statements()
	if before != 0 {
		t.Fatalf("%d statements counted before anything was asked: the migrations' are not the running server's", before)
	}
	const secret = "a-name-nobody-should-see-4471"
	if err := st.SetSetting(ctx, "watch.test", map[string]string{"k": secret}); err != nil {
		t.Fatal(err)
	}
	var back map[string]string
	if ok, err := st.GetSetting(ctx, "watch.test", &back); err != nil || !ok || back["k"] != secret {
		t.Fatalf("the setting read back: %v %v %v", ok, err, back)
	}
	if got := st.Statements() - before; got != 2 {
		t.Errorf("a setting saved and read is %d statements, want 2", got)
	}
	info, err := st.DatabaseInfo(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if info.PageBytes <= 0 || info.Pages < 50 || info.FreePages < 0 || info.FileBytes <= 0 || info.LogBytes <= 0 {
		t.Errorf("the sizes: %d pages of %d, %d free, a file of %d and a log of %d", info.Pages, info.PageBytes, info.FreePages, info.FileBytes, info.LogBytes)
	}
	if info.Connections != 1 || info.ConnectionsOpen != 1 {
		t.Errorf("the connections: %d may open, %d open", info.Connections, info.ConnectionsOpen)
	}
	if n := len(info.Watch.Stats); n < 2 || n > 8 {
		t.Errorf("%d statement texts kept after a setting saved and read, and the sizes asked", n)
	}
	var all strings.Builder
	sawSetting := false
	for _, s := range info.Watch.Stats {
		all.WriteString(s.Text)
		sawSetting = sawSetting || strings.Contains(s.Text, "settings")
	}
	if !sawSetting {
		t.Error("the statements on the settings are not among those kept")
	}
	if strings.Contains(all.String(), secret) {
		t.Error("a value that was bound to a statement is in the texts kept")
	}
}

// A statement slower than the mark is written to the log: its text on one line and its
// time, nothing of what was bound to it.
func TestASlowStatementIsLogged(t *testing.T) {
	var out bytes.Buffer
	old, mark := slog.Default(), slowStatement
	slog.SetDefault(slog.New(slog.NewTextHandler(&out, nil)))
	slowStatement = 20 * time.Millisecond
	defer func() { slog.SetDefault(old); slowStatement = mark }()

	st, err := Open(filepath.Join(t.TempDir(), "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	out.Reset()
	const secret = 31337421
	var n int
	// A statement that takes its time whatever the machine: counting to a few million
	// (0.9 s where 20 ms is slow). Under the race detector that was 45 s: a twentieth of
	// the count is as slow there.
	upTo := 3000000
	if underRace {
		upTo = 150000
	}
	err = st.db.QueryRowContext(context.Background(), `WITH RECURSIVE c(x) AS (
			SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < ?
		)
		SELECT COUNT(*) + ? - ? FROM c`, upTo, secret, secret).Scan(&n)
	if err != nil || n != upTo {
		t.Fatalf("counted %d, err %v", n, err)
	}
	said := out.String()
	if !strings.Contains(said, "a slow statement") || !strings.Contains(said, "WITH RECURSIVE c(x) AS ( SELECT 1 UNION ALL") {
		t.Fatalf("the slow statement is not in the log as one line:\n%s", said)
	}
	if strings.Contains(said, "31337421") {
		t.Fatalf("a bound value is in the log:\n%s", said)
	}
	if strings.Count(said, "a slow statement") != 1 {
		t.Fatalf("said more than once:\n%s", said)
	}
}

func TestOneLine(t *testing.T) {
	if got := OneLine("SELECT a,\n\t\tb\n\tFROM t  WHERE x = ?", 100); got != "SELECT a, b FROM t WHERE x = ?" {
		t.Errorf("got %q", got)
	}
	if got := OneLine("SELECT 'héllo wörld'", 10); got != "SELECT 'h…" || !strings.HasSuffix(got, "…") {
		t.Errorf("cut inside a character or not at all: %q", got)
	}
}
