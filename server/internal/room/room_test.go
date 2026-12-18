package room

import (
	"context"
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

// What somebody waits for has a floor of its own, far below the one for the server's own
// work (ByItself).
func TestWhatAPlayerWaitsForHasASmallerFloor(t *testing.T) {
	dir := t.TempDir()
	oldFloor, oldWaited := Floor, WaitedFloor
	t.Cleanup(func() { Floor, WaitedFloor = oldFloor, oldWaited })
	Floor, WaitedFloor = 1<<62, 1
	ctx := context.Background()
	if err := For(ctx, dir); err != nil {
		t.Errorf("waited for, with room above the small floor: %v", err)
	}
	if err := For(ByItself(ctx), dir); !errors.Is(err, ErrFull) {
		t.Errorf("the server's own work below the floor: %v", err)
	}
	if err := Check(dir); !errors.Is(err, ErrFull) {
		t.Errorf("Check below the floor: %v", err)
	}
	WaitedFloor = 1 << 62
	if err := For(ctx, dir); !errors.Is(err, ErrFull) {
		t.Errorf("waited for, below the small floor: %v", err)
	}
}
