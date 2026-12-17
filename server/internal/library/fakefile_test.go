package library

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/fakefile"
)

// A program given a film's name (a fake download) is never a film, even when a prober
// would have taken it for one; the scan names it among its problems and adds the rest.
func TestAFakeNamedAsVideoIsNeverAFilm(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	fake := filepath.Join(root, "Fake (2026)", "Fake (2026).mkv")
	if err := os.MkdirAll(filepath.Dir(fake), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(fake, []byte("MZ\x90\x00 This program cannot be run in DOS mode."), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, fake, fakeStream{"video", "h264", ""})

	err := l.AddFile(ctx, lib, fake)
	if !errors.Is(err, fakefile.ErrNotMedia) {
		t.Fatalf("added a program named as a film: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatalf("the program has a record: %+v", part)
	}

	err = l.Scan(ctx, lib)
	if err == nil || !strings.Contains(err.Error(), "Fake (2026).mkv (not media: it is a Windows program)") {
		t.Fatalf("the scan's problems: %v", err)
	}
	if part, _ := st.GetPartByPath(ctx, fake); part != nil {
		t.Fatal("the scan added the program")
	}
	other := filepath.Join(root, "Other (2001)", "Other (2001).mkv")
	if part, _ := st.GetPartByPath(ctx, other); part == nil {
		t.Fatal("the real film beside it was not added")
	}
}
