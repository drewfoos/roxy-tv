// Package room says whether a disk has room for more of what the server makes by itself:
// previews, fonts and subtitles extracted from files, stills, converted songs. The cache
// they go to shares its disk with the database and, on a home server, with everything
// else the machine runs; nothing held all of it to a size, and a library's worth of
// previews and fonts could fill the disk until the database could not write.
package room

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// Floor is how much of a disk is left alone: below it, nothing more is made.
var Floor int64 = 5 << 30

// WaitedFloor is how much is left alone when somebody waits for what is made: a subtitle
// or a font a player asked for (a few kilobytes to a few megabytes). The 5 GB of Floor are
// for the library's worth the server makes by itself; held to them, a player on a disk
// with 4 GB free had no subtitles at all, while the database still had room for years.
var WaitedFloor int64 = 256 << 20

type byItselfKey struct{}

// ByItself marks ctx as the server's own work, which nobody waits for (an import's
// extraction): For holds it to Floor.
func ByItself(ctx context.Context) context.Context {
	return context.WithValue(ctx, byItselfKey{}, true)
}

// For is Check with the floor of what ctx is for: Floor for the server's own work
// (ByItself), WaitedFloor for what somebody is waiting for. Only the places that serve
// a player's request use it; everything else calls Check.
func For(ctx context.Context, dir string) error {
	if mine, _ := ctx.Value(byItselfKey{}).(bool); mine {
		return check(dir, Floor)
	}
	return check(dir, WaitedFloor)
}

// ErrFull is a refusal to make something with less than Floor left on its disk. It is
// not the file's doing: whatever was refused is made once there is room again.
var ErrFull = errors.New("the disk is nearly full")

// Check says whether the disk of dir (or of the nearest folder above it that is there)
// has Floor free. A disk whose room cannot be told is not refused.
func Check(dir string) error { return check(dir, Floor) }

func check(dir string, floor int64) error {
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
	if known && free < floor {
		return fmt.Errorf("%w: %d MB free where %s is, %d MB are left alone", ErrFull, free>>20, dir, floor>>20)
	}
	return nil
}
