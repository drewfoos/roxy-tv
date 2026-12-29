package discover

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"image/jpeg"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// A Discover title page's vertical banner, the picture the phone's banners take (Drew
// 2026-12-21: "on the phone all banners should be vertical while the others shouldn't
// be"; the TV and the web keep the backdrop): TMDB's best poster with no words on it (the
// page draws the title's logo over it; a poster with the title on it is none, and the
// page keeps the backdrop).
//
// Drew, the same day: "I'd ensure the server caches the selected portrait artwork and
// avoids making additional TMDB requests on every page load". So:
//   - it is chosen from the posters that come with the title's details (asked with
//     append_to_response=images anyway): no call of its own;
//   - the choice is kept longer than the details (heroPicksLife), and kept while TMDB
//     still has that picture with no words on it, so its address stays the same;
//   - the picture is read from TMDB once, kept as the server's own copy (a JPEG encoded
//     here) and served at the server's widths like every other picture: no client loads
//     it from TMDB.

const (
	// heroPicksLife: how long a title's choice is kept (its details are kept detailsLife).
	heroPicksLife = 30 * 24 * time.Hour
	heroPicksMax  = 5000
	// heroesKept: how long a picture nothing asked for is kept on disk.
	heroesKept = 30 * 24 * time.Hour
	// heroWidest: the widest copy kept (a phone draws its banner 1080 to 1440 px wide).
	heroWidest = 2560
	// heroMaxBytes: the most a picture from TMDB may hold (its originals are a few MB).
	heroMaxBytes = 20 << 20
	// heroFailedFor: how long a picture that could not be read is not asked for again.
	heroFailedFor = 10 * time.Minute
	// heroesAtOnce: how many pictures are read from TMDB at a time.
	heroesAtOnce = 2
)

// ErrNoHero: the title has no vertical banner (or it could not be read or kept).
var ErrNoHero = errors.New("no vertical banner")

type heroPictures struct {
	mu     sync.Mutex
	flying map[string]chan struct{} // being read now, by file
	failed map[string]time.Time     // could not be read, and when
	slots  chan struct{}
	swept  time.Time
}

func newHeroPictures() *heroPictures {
	return &heroPictures{flying: map[string]chan struct{}{}, failed: map[string]time.Time{}, slots: make(chan struct{}, heroesAtOnce)}
}

// pickHero is a title's vertical banner among its posters (TMDB's order: best-voted
// first): the one chosen before while TMDB still has it with no words on it (chosen since
// the server started, else the one whose copy the server keeps), else the best with none;
// "" for none. The choice is kept (heroPicks).
func (s *Service) pickHero(kind string, tmdbID int, posters []tmdbArt) string {
	key := fmt.Sprintf("%s:%d", kind, tmdbID)
	pick := pickArt(posters, "")
	prev, known := s.heroPicks.get(key)
	dir := s.heroDir()
	for _, a := range posters {
		if pick == "" || !metadata.Textless(a.Lang) || a.FilePath == pick {
			continue
		}
		if known && a.FilePath == prev {
			pick = prev
			break
		}
		if !known && dir != "" {
			if fi, err := os.Stat(filepath.Join(dir, heroFile(kind, tmdbID, a.FilePath))); err == nil && fi.Size() > 0 {
				pick = a.FilePath
				break
			}
		}
	}
	s.heroPicks.put(key, pick)
	return pick
}

// heroFile is the name of the server's copy of a title's vertical banner.
func heroFile(kind string, tmdbID int, path string) string {
	return fmt.Sprintf("%s-%d-%s", kind, tmdbID, heroTag(path))
}

// heroTag names one picture TMDB has (its path): the ?v= of its address and part of its
// file's name, so another choice is another address and another file.
func heroTag(path string) string {
	sum := sha256.Sum256([]byte(path))
	return hex.EncodeToString(sum[:6])
}

// heroAddress is the address the apps load a title's vertical banner from ("" for none).
func heroAddress(kind string, tmdbID int, path string) string {
	if path == "" {
		return ""
	}
	return fmt.Sprintf("/v1/discover/%s/%d/images/hero?v=%s", kind, tmdbID, heroTag(path))
}

func (s *Service) heroDir() string {
	if s.cfg == nil || s.cfg.DataDir == "" {
		return ""
	}
	return filepath.Join(s.cfg.CacheDir(), "discover")
}

// HeroPicture is the file of a title's vertical banner, read from TMDB the first time,
// and its tag (the ?v= of its address). The choice is the one its details made; a title
// whose details are not kept any more has them read again (the one call its page makes
// too), never a call for the picture's sake alone.
func (s *Service) HeroPicture(ctx context.Context, kind string, tmdbID int) (string, string, error) {
	dir := s.heroDir()
	if dir == "" || (kind != "tv" && kind != "movie") || tmdbID <= 0 {
		return "", "", ErrNoHero
	}
	key := fmt.Sprintf("%s:%d", kind, tmdbID)
	pick, ok := s.heroPicks.get(key)
	if !ok {
		d, _, there := s.baseAtHand(ctx, kind, tmdbID)
		if !there {
			var err error
			if d, err = s.detailBase(ctx, kind, tmdbID); err != nil {
				return "", "", err
			}
		}
		if d.Hero == "" {
			return "", "", ErrNoHero
		}
		pick, _ = s.heroPicks.get(key)
	}
	if pick == "" {
		return "", "", ErrNoHero
	}
	tag := heroTag(pick)
	path := filepath.Join(dir, heroFile(kind, tmdbID, pick))
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
		// Still asked for: kept a while longer (see sweepHeroes).
		if time.Since(fi.ModTime()) > 7*24*time.Hour {
			_ = os.Chtimes(path, time.Now(), time.Now())
		}
		return path, tag, nil
	}
	p := s.heroes
	for {
		p.mu.Lock()
		if at, ok := p.failed[path]; ok && time.Since(at) < heroFailedFor {
			p.mu.Unlock()
			return "", "", ErrNoHero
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
				return path, tag, nil
			}
			return "", "", ErrNoHero
		case <-ctx.Done():
			return "", "", ctx.Err()
		}
	}
	err := s.readHero(ctx, pick, path)
	p.mu.Lock()
	if err != nil {
		if len(p.failed) > 10000 {
			p.failed = map[string]time.Time{}
		}
		p.failed[path] = time.Now()
	} else {
		delete(p.failed, path)
	}
	close(p.flying[path])
	delete(p.flying, path)
	p.mu.Unlock()
	if err != nil {
		if metadata.PictureGone(err) {
			// TMDB took it away: the next details choose again.
			s.heroPicks.put(key, "")
			s.forget(context.WithoutCancel(ctx), key)
		}
		if ctx.Err() == nil {
			slog.Debug("discover: a vertical banner was not kept", "title", key, "err", err)
		}
		return "", "", ErrNoHero
	}
	return path, tag, nil
}

// readHero reads one picture from TMDB and keeps the server's own copy of it.
func (s *Service) readHero(ctx context.Context, pick, path string) error {
	// Nothing more is kept on a disk that is nearly full (internal/room).
	if err := room.Check(filepath.Dir(path)); err != nil {
		return err
	}
	select {
	case s.heroes.slots <- struct{}{}:
		defer func() { <-s.heroes.slots }()
	case <-ctx.Done():
		return ctx.Err()
	}
	// Read to its end even if whoever asked first has left: the others wait for it.
	s.mu.Lock()
	life := s.life
	s.mu.Unlock()
	data, err := s.tmdb.Picture(life, "original", pick, heroMaxBytes)
	if err != nil {
		return err
	}
	out, err := heroCopy(data)
	if err != nil {
		return err
	}
	if err := safefs.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return safefs.WriteFileAtomic(path, out, 0o644)
}

// heroCopy decodes a picture from TMDB, within bounds, and encodes it again as a JPEG no
// wider than heroWidest: what is kept and served is this encoder's output.
func heroCopy(data []byte) ([]byte, error) {
	img, _, err := imaging.Decode(data) // the header first: refuses decompression bombs
	if err != nil {
		return nil, err
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, imaging.Resize(img, heroWidest), &jpeg.Options{Quality: 88}); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// sweepHeroes removes the pictures (and their smaller copies) nothing asked for in
// heroesKept, at most once a day. A picture still asked for is touched now and then
// (HeroPicture), so what goes is what nothing showed in a long while.
func (s *Service) sweepHeroes(now time.Time) (removed int) {
	dir := s.heroDir()
	if dir == "" {
		return 0
	}
	p := s.heroes
	p.mu.Lock()
	if now.Sub(p.swept) < 24*time.Hour {
		p.mu.Unlock()
		return 0
	}
	p.swept = now
	p.mu.Unlock()
	files, err := os.ReadDir(dir)
	if err != nil {
		return 0
	}
	before := now.Add(-heroesKept)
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
		if safefs.Remove(filepath.Join(dir, f.Name())) == nil {
			removed++
		}
	}
	if removed > 0 {
		slog.Info("discover: vertical banners nothing asked for in a while removed", "files", removed)
	}
	return removed
}
