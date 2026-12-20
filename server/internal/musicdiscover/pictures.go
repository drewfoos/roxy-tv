package musicdiscover

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"image/jpeg"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	// The formats a source's picture may come in.
	_ "image/png"

	_ "golang.org/x/image/webp"

	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The pictures of what Discover shows. The apps never load a picture from the source, and
// never from wherever the source has it from: the server asks the source for it once,
// decodes it, keeps its own copy of it (a JPEG, encoded here: not the bytes that came),
// and serves that. Only a picture the source itself named is ever asked for.

// ErrNoPicture: there is no such picture (or it may not be asked for, or could not be kept).
var ErrNoPicture = errors.New("no such picture")

const (
	// pictureSide: the most a source's picture may measure, either way, to be decoded.
	pictureSide = 4096
	// pictureFailedFor: how long a picture that could not be read is not asked for again.
	pictureFailedFor = 10 * time.Minute
	// picturesAtOnce: how many pictures are read from the source at a time.
	picturesAtOnce = 4
)

type pictures struct {
	mu     sync.Mutex
	flying map[string]chan struct{} // the pictures being read now, by their file
	failed map[string]time.Time     // the ones that could not be read, and when
	slots  chan struct{}
}

func (p *pictures) init() {
	p.flying, p.failed, p.slots = map[string]chan struct{}{}, map[string]time.Time{}, make(chan struct{}, picturesAtOnce)
}

// picturePath is where the picture a source calls key is kept. The source's address is
// part of its name: another source's key of the same letters is another picture.
func (s *Service) picturePath(address, key string) string {
	sum := sha256.Sum256([]byte(strings.ToLower(address) + "\x1f" + key))
	name := hex.EncodeToString(sum[:20])
	return filepath.Join(s.cacheDir, name[:2], name)
}

// Picture is the file of the picture the source calls key, read from the source the
// first time it is asked for. Only a key the source named in an answer since the server
// started is asked of it: any other is ErrNoPicture unless its picture is kept already.
func (s *Service) Picture(ctx context.Context, key string) (string, error) {
	if !musicsource.ValidRef(key) {
		return "", ErrNoPicture
	}
	c, _, gen := s.source()
	path := s.picturePath(s.Settings().URL, key)
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
		// Still asked for: kept a while longer (see sweep).
		if s.Now().Sub(fi.ModTime()) > 7*24*time.Hour {
			_ = os.Chtimes(path, s.Now(), s.Now())
		}
		return path, nil
	}
	s.mu.Lock()
	named := s.keys[key]
	s.mu.Unlock()
	if c == nil || !named {
		return "", ErrNoPicture
	}
	p := &s.pics
	for {
		p.mu.Lock()
		if at, ok := p.failed[path]; ok && s.Now().Sub(at) < pictureFailedFor {
			p.mu.Unlock()
			return "", ErrNoPicture
		}
		wait, busy := p.flying[path]
		if !busy {
			wait = make(chan struct{})
			p.flying[path] = wait
			p.mu.Unlock()
			break
		}
		p.mu.Unlock()
		select { // somebody is reading this very picture: theirs is waited for
		case <-wait:
			if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
				return path, nil
			}
		case <-ctx.Done():
			return "", ctx.Err()
		}
	}
	err := s.readPicture(ctx, c, gen, key, path)
	p.mu.Lock()
	if err != nil {
		if len(p.failed) > 10000 {
			p.failed = map[string]time.Time{}
		}
		p.failed[path] = s.Now()
	} else {
		delete(p.failed, path)
	}
	close(p.flying[path])
	delete(p.flying, path)
	p.mu.Unlock()
	if err != nil {
		if ctx.Err() == nil && !errors.Is(err, musicsource.ErrNotFound) {
			slog.Debug("music discover: a picture was not kept", "err", err)
		}
		return "", ErrNoPicture
	}
	return path, nil
}

// readPicture reads one picture from the source and keeps Roxy's own copy of it.
func (s *Service) readPicture(ctx context.Context, c *musicsource.Client, gen int, key, path string) error {
	// Nothing more is kept on a disk that is nearly full (internal/room).
	if err := room.Check(s.cacheDir); err != nil {
		return err
	}
	select {
	case s.pics.slots <- struct{}{}:
		defer func() { <-s.pics.slots }()
	case <-ctx.Done():
		return ctx.Err()
	}
	// Read to its end even if whoever asked first has left: the others wait for it.
	s.mu.Lock()
	life := s.life
	s.mu.Unlock()
	data, err := c.Picture(life, key)
	s.heard(gen, err)
	if err != nil {
		return err
	}
	out, err := ownCopy(data)
	if err != nil {
		return err
	}
	if err := safefs.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return safefs.WriteFileAtomic(path, out, 0o644)
}

// ownCopy decodes a picture from outside, within bounds, and encodes it again as a JPEG
// no wider than the source is asked for: what is kept and served is this encoder's
// output, whatever the bytes that came were.
func ownCopy(data []byte) ([]byte, error) {
	cfg, _, err := imaging.CheckConfig(data) // the header alone: refuses decompression bombs
	if err != nil {
		return nil, err
	}
	if cfg.Width > pictureSide || cfg.Height > pictureSide {
		return nil, imaging.ErrTooLarge
	}
	img, _, err := imaging.Decode(data)
	if err != nil {
		return nil, err
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, imaging.Resize(img, musicsource.PictureWidth), &jpeg.Options{Quality: 88}); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// sweep removes the pictures (and their smaller copies) written before `before`, and
// says how many files went. A picture still asked for is written anew now and then
// (Picture), so what goes is what nothing showed in a long while.
func (p *pictures) sweep(dir string, before time.Time) (removed int) {
	shards, err := os.ReadDir(dir)
	if err != nil {
		return 0
	}
	for _, sh := range shards {
		if !sh.IsDir() {
			continue
		}
		files, err := os.ReadDir(filepath.Join(dir, sh.Name()))
		if err != nil {
			continue
		}
		// A picture's own age decides for its copies too (their names begin with its own).
		old := map[string]bool{}
		for _, f := range files {
			if strings.Contains(f.Name(), ".") {
				continue
			}
			if fi, err := f.Info(); err == nil && fi.ModTime().Before(before) {
				old[f.Name()] = true
			}
		}
		for _, f := range files {
			name, _, _ := strings.Cut(f.Name(), ".")
			if strings.HasPrefix(f.Name(), ".") {
				// A temporary file a write left behind (the server was stopped in it).
				if fi, err := f.Info(); err != nil || !fi.ModTime().Before(before) {
					continue
				}
			} else if !old[name] {
				continue
			}
			if safefs.Remove(filepath.Join(dir, sh.Name(), f.Name())) == nil {
				removed++
			}
		}
	}
	return removed
}
