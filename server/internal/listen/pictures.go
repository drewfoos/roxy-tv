package listen

import (
	"bytes"
	"context"
	"errors"
	"image/jpeg"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	// The kinds a cover comes in.
	_ "image/gif"
	_ "image/png"

	_ "golang.org/x/image/webp"

	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// The covers. No client ever loads one from a stranger's server: this one asks for it once,
// decodes it, and keeps and serves a JPEG of its own making.

// ErrNoPicture: there is no such picture, or it could not be had.
var ErrNoPicture = errors.New("listen: no such picture")

const (
	pictureMost  = 20 << 20 // bytes: covers of 10 MB are met
	pictureSide  = 8192
	pictureWidth = 1200
)

type pictures struct {
	s     *Service
	dir   string
	slots chan struct{}

	mu     sync.Mutex
	flying map[string]chan struct{}
	failed map[string]time.Time
}

func (p *pictures) init(s *Service, dir string) {
	p.s, p.dir, p.slots, p.flying, p.failed = s, dir, make(chan struct{}, 6), map[string]chan struct{}{}, map[string]time.Time{}
}

// ValidPicture reports whether key can be a picture's.
func ValidPicture(key string) bool {
	return len(key) == 40 && strings.Trim(key, "0123456789abcdef") == ""
}

// Picture is the file of a picture, asked for the first time it is wanted.
func (s *Service) Picture(ctx context.Context, key string) (string, error) {
	p := &s.pics
	if !ValidPicture(key) {
		return "", ErrNoPicture
	}
	path := filepath.Join(p.dir, key[:2], key)
	here := func() bool {
		fi, err := os.Stat(path)
		if err != nil || fi.Size() == 0 {
			return false
		}
		if s.Now().Sub(fi.ModTime()) > 7*24*time.Hour { // still wanted: kept longer (sweep)
			_ = os.Chtimes(path, s.Now(), s.Now())
		}
		return true
	}
	if here() {
		return path, nil
	}
	p.mu.Lock()
	if at, ok := p.failed[key]; ok && s.Now().Sub(at) < 10*time.Minute {
		p.mu.Unlock()
		return "", ErrNoPicture
	}
	wait, busy := p.flying[key]
	if !busy {
		wait = make(chan struct{})
		p.flying[key] = wait
		s.cuts.mu.Lock()
		life := s.cuts.life
		s.cuts.mu.Unlock()
		// (To its end, even when whoever asked first has left: the others wait for it.)
		safe.Work("podcasts: a picture", func() {
			err := safe.DoErr("podcasts: a picture", key, func() error { return p.fetch(life, key, path) })
			p.mu.Lock()
			if delete(p.failed, key); err != nil {
				if len(p.failed) > 10000 {
					clear(p.failed)
				}
				p.failed[key] = s.Now()
			}
			delete(p.flying, key)
			p.mu.Unlock()
			if err != nil && life.Err() == nil {
				slog.Debug("podcasts: a picture was not kept", "picture", key, "err", err)
			}
			close(wait)
		})
	}
	p.mu.Unlock()
	select {
	case <-wait:
	case <-ctx.Done():
		return "", ctx.Err()
	}
	if here() {
		return path, nil
	}
	return "", ErrNoPicture
}

func (p *pictures) fetch(ctx context.Context, key, path string) error {
	if err := room.Check(p.dir); err != nil {
		return err
	}
	at, err := p.s.store.ListenPicture(ctx, key)
	if err != nil {
		return err
	}
	if at == "" {
		return ErrNoPicture
	}
	select {
	case p.slots <- struct{}{}:
		defer func() { <-p.slots }()
	case <-ctx.Done():
		return ctx.Err()
	}
	data, own, err := p.s.readOwnPicture(ctx, at)
	if !own {
		data, err = p.s.read(ctx, at, pictureMost)
	}
	if err != nil {
		return err
	}
	cfg, _, err := imaging.CheckConfig(data) // the header alone: refuses decompression bombs
	if err != nil {
		return err
	}
	if cfg.Width > pictureSide || cfg.Height > pictureSide {
		return imaging.ErrTooLarge
	}
	img, _, err := imaging.Decode(data)
	if err != nil {
		return err
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, imaging.Resize(img, pictureWidth), &jpeg.Options{Quality: 88}); err != nil {
		return err
	}
	if err := safefs.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return safefs.WriteFileAtomic(path, buf.Bytes(), 0o644)
}

// sweep removes the pictures nothing has asked for since `before`, with their smaller copies
// (which are named after them), and what a stopped server left half written.
func (p *pictures) sweep(before time.Time) {
	shards, _ := filepath.Glob(filepath.Join(p.dir, "??"))
	for _, dir := range shards {
		files, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		old := map[string]bool{}
		for _, f := range files {
			fi, err := f.Info()
			if err != nil {
				continue
			}
			if gone := fi.ModTime().Before(before); gone && (ValidPicture(f.Name()) || strings.HasPrefix(f.Name(), ".")) {
				old[f.Name()] = true
			}
		}
		for _, f := range files {
			name, _, _ := strings.Cut(f.Name(), ".")
			if old[name] || old[f.Name()] {
				_ = safefs.Remove(filepath.Join(dir, f.Name()))
			}
		}
	}
}
