package music

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/imaging"
)

// The covers of a real library, read only: how many are wider than tall, how many of
// those squareOfPadded takes for padded squares, and the others by name (to be looked at).
//
//	ROXY_PADDED_DIR=~/roxy/config/cache/music/art [ROXY_PADDED_OUT=<folder>] go test ./internal/music -run PaddedCoversOfARealLibrary -v
func TestPaddedCoversOfARealLibrary(t *testing.T) {
	dir := os.Getenv("ROXY_PADDED_DIR")
	if dir == "" {
		t.Skip("ROXY_PADDED_DIR names a folder of covers (the server's cache/music/art)")
	}
	var all, wide, padded int
	var left []string
	err := filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() || strings.Contains(d.Name(), ".") {
			return err
		}
		data, err := os.ReadFile(p)
		if err != nil {
			return err
		}
		all++
		cfg, _, err := imaging.CheckConfig(data)
		if err != nil || cfg.Width <= cfg.Height {
			return nil
		}
		wide++
		if sq, ok := squareOfPadded(data); ok {
			padded++
			// ROXY_PADDED_OUT: every 33rd square written there, to be looked at.
			if out := os.Getenv("ROXY_PADDED_OUT"); out != "" && padded%33 == 1 {
				_ = os.WriteFile(filepath.Join(out, d.Name()+".jpg"), sq, 0o644)
			}
		} else {
			left = append(left, d.Name())
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("%d covers, %d wider than tall, %d of them padded squares", all, wide, padded)
	for _, n := range left {
		t.Logf("wide, not taken for a padded square: %s", n)
	}
}
