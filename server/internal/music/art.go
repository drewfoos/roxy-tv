package music

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"time"
	// The formats a cover comes in: without these here, a picture is only recognised when
	// some other package happens to have loaded its decoder.
	_ "image/jpeg"
	_ "image/png"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	_ "golang.org/x/image/webp"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// maxArtBytes: a cover is at most a few megabytes; a larger "picture" is not kept.
const maxArtBytes = 24 << 20

// ArtStore keeps cover pictures in the cache folder, each under the hash of its bytes.
// An album's forty tracks carry the same picture forty times: it is kept once, and a
// picture's address never changes what it shows, so clients may keep it for good.
type ArtStore struct {
	dir string
}

// NewArtStore keeps pictures under dir (inside Roxy's data folder).
func NewArtStore(dir string) *ArtStore { return &ArtStore{dir: dir} }

// Dir is the folder the pictures are kept in.
func (a *ArtStore) Dir() string { return a.dir }

// ValidArtHash reports whether s is a hash an ArtStore hands out (it is used as a file
// name, so nothing else may be passed on).
func ValidArtHash(s string) bool {
	if len(s) != 40 {
		return false
	}
	for _, c := range s {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
			return false
		}
	}
	return true
}

// Path is where the picture with this hash is kept.
func (a *ArtStore) Path(hash string) string {
	return filepath.Join(a.dir, hash[:2], hash)
}

// CopyPath is where the copy of a picture at one of the server's widths is.
func CopyPath(path string, width int) string { return fmt.Sprintf("%s.w%d.jpg", path, width) }

// Has reports whether the picture with this hash is in the store. An empty file is not a
// picture (a power cut can leave one where a picture was being written): it was "in the
// store" for good, and the song showed no cover.
func (a *ArtStore) Has(hash string) bool {
	if !ValidArtHash(hash) {
		return false
	}
	fi, err := os.Stat(a.Path(hash))
	return err == nil && fi.Size() > 0
}

// ErrNotAPicture: the bytes are not an image Roxy can show (or one too large to decode).
var ErrNotAPicture = errors.New("not a picture")

// Put keeps a picture and returns its hash. Bytes that are not an image are refused. A
// square cover padded to a wider picture is kept as the square (padded.go): the hash is
// the square's.
func (a *ArtStore) Put(data []byte) (string, error) {
	if len(data) == 0 || len(data) > maxArtBytes {
		return "", ErrNotAPicture
	}
	if _, _, err := imaging.CheckConfig(data); err != nil {
		return "", fmt.Errorf("%w: %v", ErrNotAPicture, err)
	}
	if square, ok := squareOfPadded(data); ok {
		data = square
	}
	sum := sha256.Sum256(data)
	hash := hex.EncodeToString(sum[:20])
	path := a.Path(hash)
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
		return hash, nil // (an empty one is written again)
	}
	if err := safefs.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return "", err
	}
	if err := safefs.WriteFileAtomic(path, data, 0o644); err != nil {
		return "", err
	}
	return hash, nil
}

// Sweep removes the pictures (and their resized copies) that keep says nothing uses any
// more, and returns how many files went. A store whose pictures are mostly unused is left
// alone and reported, as a guard against a list of what is in use that came back short.
// sure says the caller knows why so many are unused (a music folder was taken out of the
// library, songs that had been gone a month were purged): then they go. Without it nothing
// ever got past the guard after a folder was removed, and its pictures stayed for good.
func (a *ArtStore) Sweep(keep map[string]bool, sure bool) (removed int, err error) {
	type file struct{ path, hash string }
	var all, unused []file
	shards, err := os.ReadDir(a.dir)
	if err != nil {
		if os.IsNotExist(err) {
			return 0, nil
		}
		return 0, err
	}
	hashes := map[string]bool{}
	for _, sh := range shards {
		if !sh.IsDir() {
			continue
		}
		entries, err := os.ReadDir(filepath.Join(a.dir, sh.Name()))
		if err != nil {
			continue
		}
		for _, e := range entries {
			name := e.Name()
			hash := name
			if i := strings.IndexByte(name, '.'); i >= 0 {
				hash = name[:i] // a resized copy: "<hash>.w320.jpg"
			}
			if !ValidArtHash(hash) {
				continue
			}
			f := file{filepath.Join(a.dir, sh.Name(), name), hash}
			all = append(all, f)
			hashes[hash] = true
			if !keep[hash] {
				unused = append(unused, f)
			}
		}
	}
	gone := 0
	for h := range hashes {
		if !keep[h] {
			gone++
		}
	}
	waits := filepath.Join(a.dir, sweepWaits)
	if !sure && len(hashes) >= 20 && gone*2 > len(hashes) {
		// Since when it has looked so is written down. Held back at every pass for as
		// long as most pictures looked unused, it held back for good where they really
		// were (covers put anew into most files; a newer ffmpeg that copies a picture out
		// as other bytes), with a warning every ten minutes. What has looked unused for a
		// day is unused; and were it not, a picture is copied out of its file again.
		held := &SweepHeld{Unused: gone, Of: len(hashes)}
		if fi, err := os.Stat(waits); err != nil {
			held.First, held.Since = true, time.Now()
			_ = safefs.WriteFileAtomic(waits, nil, 0o644)
			return 0, held
		} else if held.Since = fi.ModTime(); time.Since(held.Since) < sweepWaitsFor {
			return 0, held
		}
	}
	for _, f := range unused {
		if safefs.Remove(f.path) == nil {
			removed++
		}
	}
	_ = safefs.Remove(waits)
	return removed, nil
}

// sweepWaits is the file, among the pictures, whose time is when the sweep first held
// back; sweepWaitsFor is for how long it does.
const (
	sweepWaits    = ".sweep-waits"
	sweepWaitsFor = 24 * time.Hour
)

// SweepHeld is the sweep's answer when most pictures look unused and nothing said that
// they should: it has left them alone since Since (First: this is the first time).
type SweepHeld struct {
	Unused, Of int
	Since      time.Time
	First      bool
}

func (e *SweepHeld) Error() string {
	return fmt.Sprintf("%d of %d pictures look unused: left alone", e.Unused, e.Of)
}

// EmbeddedPicture copies the cover picture out of an audio file (stream is the index of
// the picture stream ffprobe reported).
func EmbeddedPicture(ctx context.Context, ff *ffmpeg.FFmpeg, path string, stream int) ([]byte, error) {
	// No more of it is read than a cover may be: the whole of whatever the file holds as
	// its "picture" was read into memory before its size was looked at.
	out, err := ff.RunMax(ctx, maxArtBytes+1, append(append([]string{"-v", "error"}, songInput(path)...), "-map", "0:"+strconv.Itoa(stream), "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "-")...)
	if errors.Is(err, ffmpeg.ErrTooMuchOutput) {
		return nil, ErrNotAPicture
	}
	if err != nil {
		return nil, err
	}
	if len(out) == 0 {
		return nil, ErrNotAPicture
	}
	return out, nil
}

// folderArtNames are the pictures a folder may hold of the album in it, best first
// ("jacket" is what Japanese CD rips call it, "albumart" what Windows wrote). The last
// three are what other servers write and read: "poster" and "default" Jellyfin (and Plex
// takes both), "thumb" Kodi; an album kept so had no cover here.
var folderArtNames = []string{"cover", "folder", "front", "album", "jacket", "albumart", "poster", "default", "thumb"}

var artExts = map[string]bool{".jpg": true, ".jpeg": true, ".png": true, ".webp": true}

// pickFolderArt chooses a folder's album picture among its file names: "cover.jpg" before
// "folder.jpg" before "front.png" ... ("" for none). base names an artist's own picture
// instead when it is "artist".
func pickFolderArt(names []string, bases ...string) string {
	if len(bases) == 0 {
		bases = folderArtNames
	}
	for _, base := range bases {
		for _, n := range names {
			ext := strings.ToLower(filepath.Ext(n))
			if artExts[ext] && strings.EqualFold(strings.TrimSuffix(n, filepath.Ext(n)), base) {
				return n
			}
		}
	}
	return ""
}

// readPicture reads a picture file from a music folder, refusing one that is too large.
// A pipe or a device with a picture's name is not one either (opening a pipe would
// hold the scan for good).
func readPicture(path, root string) ([]byte, error) {
	// What is opened is inside the music folder the scan found it in. The scan looks at
	// the name first (a link is no cover) and the name was then opened as it stood, a
	// link followed: swapped in between, whatever picture the server can read was kept
	// and shown as the album's cover.
	b, err := safefs.ReadUnder(path, maxArtBytes, root)
	if errors.Is(err, safefs.ErrNotAFile) || errors.Is(err, safefs.ErrTooLarge) || errors.Is(err, safefs.ErrEscapes) {
		return nil, ErrNotAPicture
	}
	return b, err
}
