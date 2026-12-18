package main

import (
	"bytes"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
)

// Two servers on one data folder both started and did everything twice. The second
// is refused now, naming who holds the folder; the doctor still looks while it runs.
func TestASecondServerOnTheSameFolderIsRefused(t *testing.T) {
	path := aDatabase(t)
	dir := filepath.Dir(path)
	t.Setenv("ROXY_DATA_DIR", dir)
	t.Setenv("ROXY_FFMPEG_PATH", filepath.Join(t.TempDir(), "no-ffmpeg-here"))
	was := slog.Default()
	t.Cleanup(func() { slog.SetDefault(was) })
	release, err := store.HoldDatabase(path, "roxy serve")
	if err != nil {
		t.Fatal(err)
	}
	for _, cmd := range []string{"serve", "scan"} {
		err := run([]string{cmd})
		if !errors.Is(err, store.ErrHeld) || !strings.Contains(err.Error(), fmt.Sprintf("process %d", os.Getpid())) || !strings.Contains(err.Error(), "roxy serve") {
			t.Errorf("roxy %s beside a running server: %v", cmd, err)
		}
	}
	var out bytes.Buffer
	if err := doctor(path, nil, &out); err != nil {
		t.Errorf("the doctor beside a running server: %v\n%s", err, out.String())
	}
	release()
	// Let go, the folder is a server's to take: the start goes on to the next thing it
	// needs (here, an ffmpeg that is not there).
	if err := run([]string{"serve"}); err == nil || errors.Is(err, store.ErrHeld) {
		t.Errorf("roxy serve with the folder free: %v", err)
	}
}
