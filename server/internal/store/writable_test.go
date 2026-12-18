package store

import (
	"context"
	"errors"
	"strings"
	"testing"
)

// The deep health check asks whether the database takes a write: a database that cannot
// be written answers with its error, and is fine again when it can.
func TestWritableSaysWhenTheDatabaseCannotTakeAWrite(t *testing.T) {
	s, _, ctx := openTest(t)
	if err := s.Writable(ctx); err != nil {
		t.Fatalf("a database that takes writes: %v", err)
	}
	if _, err := s.db.ExecContext(ctx, `PRAGMA query_only = ON`); err != nil {
		t.Fatal(err)
	}
	err := s.Writable(ctx)
	if err == nil || !strings.Contains(err.Error(), "readonly") {
		t.Fatalf("a database that cannot be written: %v", err)
	}
	if errors.Is(err, ErrDiskFull) {
		t.Fatalf("a database that cannot be written is not a full disk: %v", err)
	}
	if _, err := s.db.ExecContext(ctx, `PRAGMA query_only = OFF`); err != nil {
		t.Fatal(err)
	}
	if err := s.Writable(context.Background()); err != nil {
		t.Fatalf("writable again: %v", err)
	}
}
