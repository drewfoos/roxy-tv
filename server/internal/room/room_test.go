package room

import (
	"errors"
	"path/filepath"
	"testing"
)

func TestCheckLeavesTheFloorAlone(t *testing.T) {
	dir := t.TempDir()
	old := Floor
	t.Cleanup(func() { Floor = old })

	Floor = 1
	if err := Check(dir); err != nil {
		t.Errorf("a disk with room: %v", err)
	}
	Floor = 1 << 62
	if err := Check(dir); !errors.Is(err, ErrFull) {
		t.Errorf("a disk with less than the floor: %v", err)
	}
	// A folder not made yet is on the disk of the nearest one above it.
	if err := Check(filepath.Join(dir, "not", "yet")); !errors.Is(err, ErrFull) {
		t.Errorf("a folder not made yet: %v", err)
	}
	if free, known := freeIn(dir); !known || free <= 0 {
		t.Errorf("the room of a temporary folder: %d %v", free, known)
	}
}
