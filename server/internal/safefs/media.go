package safefs

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
)

// ErrEscapes: a media path (video, sidecar subtitle, local artwork) resolves, through a
// symlink, to somewhere outside every media folder. Roxy never reads it: a sidecar
// symlinked to /config/roxy.db would otherwise be served to any signed-in user.
var ErrEscapes = errors.New("refused: the file is outside the media folders")

// ResolveUnder resolves every symlink in path and returns the real path when it lies
// inside one of roots (each root resolved too, so a media folder that is itself a
// symlink still works). Symlinks that stay inside a root are fine.
func ResolveUnder(path string, roots ...string) (string, error) {
	real, err := filepath.EvalSymlinks(path)
	if err != nil {
		return "", err
	}
	if real, err = filepath.Abs(real); err != nil {
		return "", err
	}
	real = filepath.Clean(real)
	for _, root := range roots {
		if root == "" {
			continue
		}
		rr, err := filepath.EvalSymlinks(root)
		if err != nil {
			continue // a root that is missing (unmounted disk) holds nothing
		}
		if rr, err = filepath.Abs(rr); err != nil {
			continue
		}
		if inside(real, filepath.Clean(rr)) {
			return real, nil
		}
	}
	return "", fmt.Errorf("%w: %s", ErrEscapes, path)
}

// MediaPath is ResolveUnder against the media folders given to SetMediaRoots (configured
// roots plus every library). With no media folders known, nothing is allowed.
func MediaPath(path string) (string, error) {
	mu.RLock()
	roots := append([]string(nil), mediaDirs...)
	mu.RUnlock()
	return ResolveUnder(path, roots...)
}

// ErrNotAFile: something among the media that is not a regular file (a pipe, a device, a
// folder) was asked for as one.
var ErrNotAFile = errors.New("refused: not a regular file")

// ErrTooLarge: a file read whole was larger than its reader allows.
var ErrTooLarge = errors.New("refused: the file is too large")

// OpenRegular opens path for reading if it is a regular file, and says what it is.
// Media folders are filled from elsewhere, and what lies in one beside a song or a film
// (a lyrics file, a cover, subtitles) is read on the strength of its name. A named pipe
// with such a name is not a file: opening one that nobody writes to never returns, so
// each request that read "the lyrics" waited for good with a thread of its own, and
// enough of them end the server. The open here does not wait for a pipe's other end,
// and what was opened is looked at before a byte is read.
func OpenRegular(path string) (*os.File, os.FileInfo, error) {
	if nonblock == 0 {
		// A system whose open cannot be told not to wait: looked at first, at least.
		if fi, err := os.Stat(path); err == nil && !fi.Mode().IsRegular() {
			return nil, nil, fmt.Errorf("%w: %s", ErrNotAFile, path)
		}
	}
	f, err := os.OpenFile(path, os.O_RDONLY|nonblock, 0)
	if err != nil {
		return nil, nil, err
	}
	fi, err := f.Stat()
	if err != nil {
		_ = f.Close()
		return nil, nil, err
	}
	if !fi.Mode().IsRegular() {
		_ = f.Close()
		return nil, nil, fmt.Errorf("%w: %s", ErrNotAFile, path)
	}
	return f, fi, nil
}

// ReadRegular reads a regular file whole, when it is no larger than max.
func ReadRegular(path string, max int64) ([]byte, error) {
	f, fi, err := OpenRegular(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return readAll(f, fi, max)
}

func readAll(f *os.File, fi os.FileInfo, max int64) ([]byte, error) {
	if fi.Size() > max {
		return nil, fmt.Errorf("%w: %s", ErrTooLarge, f.Name())
	}
	// The size was the file's when it was looked at; no more than max is read whatever it is now.
	b, err := io.ReadAll(io.LimitReader(f, max+1))
	if err != nil {
		return nil, err
	}
	if int64(len(b)) > max {
		return nil, fmt.Errorf("%w: %s", ErrTooLarge, f.Name())
	}
	return b, nil
}

// OpenMedia opens a file among the media to be sent to somebody: a regular file whose
// real place is inside a media folder. MediaPath alone says so of a NAME, and the name
// is opened a moment later: somebody who can write in a media folder (a share, a
// download's unpacking) and has an account could swap the file for a link to the
// server's database in between, and be sent the database as a song. Here the file is
// opened first and the place of what was opened is checked (where the system can say
// it: Linux), so there is no moment between the two.
func OpenMedia(path string) (*os.File, os.FileInfo, error) {
	real, err := MediaPath(path)
	if err != nil {
		return nil, nil, err
	}
	return openChecked(real)
}

// openChecked opens a path MediaPath has passed and checks what it got.
func openChecked(real string) (*os.File, os.FileInfo, error) {
	f, fi, err := OpenRegular(real)
	if err != nil {
		return nil, nil, err
	}
	if at, ok := openedPath(f); ok {
		mu.RLock()
		roots := append([]string(nil), mediaDirs...)
		mu.RUnlock()
		if !underAny(at, roots) {
			_ = f.Close()
			return nil, nil, fmt.Errorf("%w: %s", ErrEscapes, real)
		}
	}
	return f, fi, nil
}

// ReadMedia is OpenMedia for a small file read whole (a lyrics file): no larger than max.
func ReadMedia(path string, max int64) ([]byte, error) {
	f, fi, err := OpenMedia(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return readAll(f, fi, max)
}

// OpenUnder opens a file that was found by walking one of roots (a cover beside the
// songs): a regular file whose real place is inside one of them. As with OpenMedia the
// file is opened first and what was opened is checked: a name looked at with Lstat and
// opened a moment later can have been swapped for a link in between.
func OpenUnder(path string, roots ...string) (*os.File, os.FileInfo, error) {
	real, err := ResolveUnder(path, roots...)
	if err != nil {
		return nil, nil, err
	}
	f, fi, err := OpenRegular(real)
	if err != nil {
		return nil, nil, err
	}
	if at, ok := openedPath(f); ok && !underAny(at, roots) {
		_ = f.Close()
		return nil, nil, fmt.Errorf("%w: %s", ErrEscapes, real)
	}
	return f, fi, nil
}

// ReadUnder is OpenUnder for a small file read whole: no larger than max.
func ReadUnder(path string, max int64, roots ...string) ([]byte, error) {
	f, fi, err := OpenUnder(path, roots...)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return readAll(f, fi, max)
}

// underAny reports whether real (a path with no symlink left in it) is inside one of roots.
func underAny(real string, roots []string) bool {
	real = filepath.Clean(real)
	for _, root := range roots {
		if root == "" {
			continue
		}
		rr, err := filepath.EvalSymlinks(root)
		if err != nil {
			continue
		}
		if rr, err = filepath.Abs(rr); err != nil {
			continue
		}
		if inside(real, filepath.Clean(rr)) {
			return true
		}
	}
	return false
}

// ReadBeside is NoEscape for a small file read whole (an .nfo), made of the file that was
// opened: a regular file (a pipe in its place is refused, not waited on), no larger than
// max, whose real place is the place it was found at or inside a media folder. A name
// checked and then opened again could be another file by then.
func ReadBeside(path string, max int64) ([]byte, error) {
	if err := NoEscape(path); err != nil {
		return nil, err
	}
	f, fi, err := OpenRegular(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if at, ok := openedPath(f); ok {
		mu.RLock()
		roots := append([]string(nil), mediaDirs...)
		mu.RUnlock()
		abs, err := filepath.Abs(path)
		if err != nil || (filepath.Clean(at) != filepath.Clean(abs) && !underAny(at, roots)) {
			return nil, fmt.Errorf("%w: %s", ErrEscapes, path)
		}
	}
	return readAll(f, fi, max)
}

// NoEscape allows a path that involves no symlink at all (the scanner found it by walking
// a media folder, so it is inside one by construction) and otherwise requires the real
// path to be inside a media folder. Used where a path is read on the strength of having
// been found next to media: .nfo files and local artwork.
func NoEscape(path string) error {
	real, err := filepath.EvalSymlinks(path)
	if err != nil {
		return err
	}
	abs, err := filepath.Abs(path)
	if err != nil {
		return err
	}
	if realAbs, err := filepath.Abs(real); err == nil && filepath.Clean(realAbs) == filepath.Clean(abs) {
		return nil
	}
	_, err = MediaPath(path)
	return err
}
