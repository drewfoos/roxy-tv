package library

import (
	"os"
	"path/filepath"
	"testing"
)

func TestSkipFileReason(t *testing.T) {
	skip := []string{"sample.mkv", "Sample.mp4", "show.s01e01-sample.mkv", "movie.sample.mkv", "x_sample.avi", "sample-group.mkv", ".hidden.mkv"}
	keep := []string{"Shomin Sample - S01E01.mkv", "Shomin Sample (2015).mkv", "Samples of Life - 01.mkv", "Frieren - S01E01.mkv"}
	for _, n := range skip {
		if SkipFileReason(n) == "" {
			t.Errorf("%q should be skipped", n)
		}
	}
	for _, n := range keep {
		if r := SkipFileReason(n); r != "" {
			t.Errorf("%q should be scanned, got %q", n, r)
		}
	}
}

func TestSkipDirReason(t *testing.T) {
	root := t.TempDir()
	mk := func(name string) string {
		p := filepath.Join(root, name)
		if err := os.MkdirAll(p, 0o755); err != nil {
			t.Fatal(err)
		}
		return p
	}
	for _, n := range []string{"downloads", "Incomplete", "Samples", "@eaDir", "#recycle", "_UNPACK_Frieren", ".grab"} {
		if SkipDirReason(mk(n)) == "" {
			t.Errorf("%q should be skipped", n)
		}
	}
	// Extras folders are scanned: their videos become extras of the title (extras.go).
	for _, n := range []string{"Frieren (2023)", "Season 01", "Specials", "Shomin Sample (2015)", "Downloaded Memories (2020)", "Featurettes", "Trailers"} {
		if r := SkipDirReason(mk(n)); r != "" {
			t.Errorf("%q should be scanned, got %q", n, r)
		}
	}
	marked := mk("Private")
	if err := os.WriteFile(filepath.Join(marked, ".ignore"), nil, 0o644); err != nil {
		t.Fatal(err)
	}
	if SkipDirReason(marked) == "" {
		t.Error("a folder with .ignore should be skipped")
	}
}

// A Blu-ray or DVD copied as its folders: every stream of it was a title ("00001",
// "VTS_01_1"), hundreds of junk films from one disc. Playing a disc structure is not
// supported, so it is left out, and the folder browser says why (Jellyfin reads BDMV and
// VIDEO_TS folders as one film each).
func TestDiscStructuresAreSkipped(t *testing.T) {
	root := t.TempDir()
	for _, name := range []string{"BDMV", "VIDEO_TS", "AUDIO_TS", "CERTIFICATE", "bdmv"} {
		p := filepath.Join(root, "Film (2020)", name)
		if err := os.MkdirAll(p, 0o755); err != nil {
			t.Fatal(err)
		}
		if r := SkipDirReason(p); r != "Disc structure (not supported)" {
			t.Errorf("%s: %q", name, r)
		}
	}
	for _, name := range []string{"VTS_01_1.VOB", "vts_02_0.vob", "VIDEO_TS.VOB"} {
		if r := SkipFileReason(name); r != "Disc structure (not supported)" {
			t.Errorf("%s: %q", name, r)
		}
	}
	for _, name := range []string{"Film (2020).vob", "VTS Story.mkv", "Film (2020) - VTS_01_1.mkv"} {
		if r := SkipFileReason(name); r != "" {
			t.Errorf("%s should be scanned, got %q", name, r)
		}
	}
}
