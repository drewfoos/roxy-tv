package dbwatch

import (
	"errors"
	"fmt"
	"testing"
	"time"
)

// coded is an error as the SQLite driver gives one: a result code beside the words.
type coded int

func (c coded) Error() string { return fmt.Sprintf("sqlite error %d", int(c)) }
func (c coded) Code() int     { return int(c) }

// An error that says the database itself is in trouble is kept, by its kind, until the
// statement it came from goes through again or a while has passed. Anything else (a
// statement that was wrong, a caller that left, a busy database) is not trouble.
func TestTroubleIsKeptUntilItsStatementGoesThrough(t *testing.T) {
	w := New(10)
	now := time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC)
	w.now = func() time.Time { return now }
	for code, kind := range map[int]string{11: "corrupt", 26: "corrupt", 13: "full", 4874: "io", 10: "io", 8: "readonly", 14: "readonly",
		1: "", 5: "", 9: "", 19: "", 2067: ""} {
		w.Reset()
		w.note("UPDATE t SET a = ?", time.Millisecond, fmt.Errorf("saving: %w", coded(code)))
		if got, _ := w.Trouble(time.Minute); got != kind {
			t.Errorf("result code %d: trouble %q, want %q", code, got, kind)
		}
	}
	w.Reset()
	w.note("UPDATE t SET a = ?", time.Millisecond, coded(13))
	w.note("SELECT a FROM t", time.Millisecond, nil) // another statement going through says nothing of it
	w.note("SELECT a FROM t", time.Millisecond, errors.New("no such column"))
	if got, _ := w.Trouble(time.Minute); got != "full" {
		t.Fatalf("after other statements: %q, want full", got)
	}
	w.note("UPDATE t SET a = ?", time.Millisecond, nil)
	if got, _ := w.Trouble(time.Minute); got != "" {
		t.Errorf("the statement went through again and the trouble stays: %q", got)
	}
	w.note("UPDATE t SET a = ?", time.Millisecond, coded(11))
	now = now.Add(2 * time.Minute)
	if got, _ := w.Trouble(time.Minute); got != "" {
		t.Errorf("trouble older than asked about is still said: %q", got)
	}
	if got, _ := w.Trouble(time.Hour); got != "corrupt" {
		t.Errorf("trouble within the time asked about: %q", got)
	}
}
