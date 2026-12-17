// Package room says whether a disk has room for more of what the server makes by itself:
// previews, fonts and subtitles extracted from files, stills, converted songs. The cache
// they go to shares its disk with the database and, on a home server, with everything
// else the machine runs; nothing held all of it to a size, and a library's worth of
// previews and fonts could fill the disk until the database could not write.
package room

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// Floor is how much of a disk is left alone: below it, nothing more is made.
var Floor int64 = 5 << 30

// ErrFull is a refusal to make something with less than Floor left on its disk. It is
// not the file's doing: whatever was refused is made once there is room again.
var ErrFull = errors.New("the disk is nearly full")

// Check says whether the disk of dir (or of the nearest folder above it that is there)
// has Floor free. A disk whose room cannot be told is not refused.
func Check(dir string) error {
	for {
		if _, err := os.Stat(dir); err == nil {
			break
		}
		up := filepath.Dir(dir)
		if up == dir {
			return nil
		}
		dir = up
	}
	free, known := freeIn(dir)
	if known && free < Floor {
		return fmt.Errorf("%w: %d MB free where %s is, %d MB are left alone", ErrFull, free>>20, dir, Floor>>20)
	}
	return nil
}
