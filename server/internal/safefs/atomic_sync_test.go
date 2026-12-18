package safefs

import (
	"os"
	"path/filepath"
	"testing"
)

// What WriteFileAtomic puts in place is on the disk before it is renamed there: unsynced,
// a power cut could leave the new name with nothing in it, kept for good by caches named
// by their content. (A power cut cannot be made in a test: the order is what is seen.)
func TestWriteFileAtomicSyncsBeforeTheRename(t *testing.T) {
	dir := t.TempDir()
	Init(dir)
	path := filepath.Join(dir, "cache", "x.jpg")
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	synced := false
	was := syncFile
	syncFile = func(f *os.File) error {
		if _, err := os.Stat(path); err == nil {
			t.Error("synced after the file was in place")
		}
		if fi, err := f.Stat(); err != nil || fi.Size() != 5 {
			t.Errorf("synced before its data was written: %v %v", fi, err)
		}
		synced = true
		return was(f)
	}
	t.Cleanup(func() { syncFile = was })
	if err := WriteFileAtomic(path, []byte("bytes"), 0o644); err != nil {
		t.Fatal(err)
	}
	if !synced {
		t.Error("the data was not synced")
	}
}
