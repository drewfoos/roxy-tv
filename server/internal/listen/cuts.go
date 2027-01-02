package listen

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// The copies of what was fetched. An address of an episode is not one file: on half of the
// shows measured two players were sent different ones in the same minute, minutes apart in
// length. So each is fetched once, and that copy is played by everything: it is sent on while
// it still comes in, and kept until the room is needed and nobody is likely to want it.

const (
	cutMost    = 4 << 30 // of one file
	cutsAtOnce = 3
	headBytes  = 4096
)

// CutsMost is how much all of them may take together. Tests make it small.
var CutsMost int64 = 10 << 30

// stallAfter is how long a host may send nothing. Tests make it short.
var stallAfter = 45 * time.Second

var (
	// ErrNoFile: there is no such thing to play.
	ErrNoFile = errors.New("listen: no such file")
	// ErrNotSound: what the address sent is nothing that can be heard.
	ErrNotSound = errors.New("listen: what was sent is no sound")
)

type cuts struct {
	s     *Service
	ff    *ffmpeg.FFmpeg
	dir   string
	slots chan struct{}

	mu      sync.Mutex
	life    context.Context
	flights map[string]*flight
	failed  map[string]failure // what could not be fetched just now
	open    map[string]int     // how many are reading each
}

type failure struct {
	at  time.Time
	err error
}

func (c *cuts) init(s *Service, ff *ffmpeg.FFmpeg, dir string) {
	c.s, c.ff, c.dir, c.life = s, ff, dir, context.Background()
	c.slots, c.flights, c.failed, c.open = make(chan struct{}, cutsAtOnce), map[string]*flight{}, map[string]failure{}, map[string]int{}
}

// begin gives what is fetched the server's life, and clears away what an earlier one left
// half done.
func (c *cuts) begin(ctx context.Context) {
	c.mu.Lock()
	c.life = ctx
	c.mu.Unlock()
	_ = filepath.WalkDir(c.dir, func(path string, d os.DirEntry, err error) error {
		if err == nil && !d.IsDir() && strings.HasSuffix(path, ".partial") {
			c.mu.Lock()
			_, flying := c.flights[strings.TrimSuffix(filepath.Base(path), ".partial")]
			c.mu.Unlock()
			if !flying {
				_ = safefs.Remove(path)
			}
		}
		return nil
	})
}

func (c *cuts) path(id string) string { return filepath.Join(c.dir, id[1:3], id) }

// flight is a file being fetched.
type flight struct {
	id    string
	known chan struct{} // closed when its size and kind are known, or it has failed

	mu      sync.Mutex
	more    chan struct{} // closed, and another put in its place, at every change
	got     int64
	size    int64 // -1: the host does not say
	kind    string
	done    bool
	err     error
	partial string
	isKnown bool
}

func (f *flight) change(fn func()) {
	f.mu.Lock()
	defer f.mu.Unlock()
	fn()
	close(f.more)
	f.more = make(chan struct{})
	if !f.isKnown && (f.size >= 0 || f.done || f.err != nil) {
		f.isKnown = true
		close(f.known)
	}
}

// Cut is a copy to be read, all of it or as far as it has come: a reading past that waits.
type Cut struct {
	Size      int64
	Kind, Tag string

	ctx  context.Context
	file *os.File
	fl   *flight // nil: all there
	at   int64
	end  func()
}

// Close ends the reading.
func (c *Cut) Close() error {
	c.end()
	return c.file.Close()
}

// Seek is io.Seeker.
func (c *Cut) Seek(by int64, from int) (int64, error) {
	switch from {
	case io.SeekCurrent:
		by += c.at
	case io.SeekEnd:
		by += c.Size
	}
	if by < 0 {
		return c.at, errors.New("listen: a place before the start")
	}
	c.at = by
	return by, nil
}

// Read is io.Reader.
func (c *Cut) Read(b []byte) (int, error) {
	n, err := c.ReadAt(b, c.at)
	c.at += int64(n)
	if n > 0 {
		err = nil
	}
	return n, err
}

// ReadAt is io.ReaderAt, as far as it says what it read; less than was asked for is no error.
func (c *Cut) ReadAt(b []byte, at int64) (int, error) {
	if c.fl == nil {
		return c.file.ReadAt(b, at)
	}
	for {
		c.fl.mu.Lock()
		got, done, err, more := c.fl.got, c.fl.done, c.fl.err, c.fl.more
		c.fl.mu.Unlock()
		if at < got {
			return c.file.ReadAt(b[:min(int64(len(b)), got-at)], at)
		}
		if done || at >= c.Size {
			return 0, io.EOF
		}
		if err != nil {
			return 0, err
		}
		select {
		case <-more:
		case <-c.ctx.Done():
			return 0, c.ctx.Err()
		}
	}
}

// Whole reports whether all of it is here.
func (c *Cut) Whole() bool { return c.fl == nil }

// Fetch makes sure a file is here or on its way, and does not wait for it.
func (s *Service) Fetch(ctx context.Context, f *model.ListenFile) {
	if f.URL == "" {
		return
	}
	if c, err := s.cuts.held(ctx, f.ID); err == nil && c != nil {
		_ = c.Close()
		return
	}
	s.cuts.flight(f)
}

// Open is a file that is fetched from elsewhere, to be read while ctx lasts.
func (s *Service) Open(ctx context.Context, f *model.ListenFile) (*Cut, error) {
	if f.URL == "" {
		return nil, ErrNoFile
	}
	c := &s.cuts
	for {
		if cut, err := c.held(ctx, f.ID); err != nil || cut != nil {
			return cut, err
		}
		fl, err := c.flight(f)
		if err != nil {
			return nil, err
		}
		select {
		case <-fl.known:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		fl.mu.Lock()
		size, kind, done, failed, partial, more := fl.size, fl.kind, fl.done, fl.err, fl.partial, fl.more
		fl.mu.Unlock()
		if failed != nil {
			return nil, failed
		}
		if done {
			continue // (all here by now)
		}
		file, err := os.Open(partial)
		if err != nil { // (put in its place in this very moment: a word of that follows)
			select {
			case <-more:
				continue
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		}
		cut := &Cut{Size: size, Kind: kind, ctx: ctx, file: file, fl: fl, end: c.reading(f.ID)}
		if cut.Tag, err = tagOf(cut, size); err != nil {
			_ = cut.Close()
			return nil, err
		}
		return cut, nil
	}
}

// tagOf tells one copy from another of the same episode, the same while it comes in and when
// it is here: by its size and its beginning.
func tagOf(r io.ReaderAt, size int64) (string, error) {
	head := make([]byte, min(size, headBytes))
	for at := 0; at < len(head); {
		n, err := r.ReadAt(head[at:], int64(at))
		if at += n; err != nil && at < len(head) {
			return "", err
		}
	}
	sum := sha256.Sum256(head)
	return strconv.FormatInt(size, 36) + "-" + hex.EncodeToString(sum[:8]), nil
}

func (c *cuts) reading(id string) (end func()) {
	c.mu.Lock()
	c.open[id]++
	c.mu.Unlock()
	return sync.OnceFunc(func() {
		c.mu.Lock()
		if c.open[id]--; c.open[id] == 0 {
			delete(c.open, id)
		}
		c.mu.Unlock()
	})
}

// held is the copy that is here; nil when there is none.
func (c *cuts) held(ctx context.Context, id string) (*Cut, error) {
	if len(id) < 8 {
		return nil, ErrNoFile
	}
	row, err := c.s.store.GetListenCut(ctx, id)
	if err != nil || row == nil {
		return nil, err
	}
	end := c.reading(id)
	file, err := os.Open(c.path(id))
	if err == nil {
		if fi, serr := file.Stat(); serr != nil || fi.Size() != row.Size {
			_ = file.Close()
			err = os.ErrNotExist
		}
	}
	if err != nil {
		end()
		return nil, c.s.store.ForgetListenCut(ctx, id) // (the cache was cleared: fetched again)
	}
	cut := &Cut{Size: row.Size, Kind: row.Kind, ctx: ctx, file: file, end: end}
	if cut.Tag, err = tagOf(file, row.Size); err != nil {
		_ = cut.Close()
		return nil, err
	}
	if c.s.Now().Sub(row.UsedAt) > time.Hour {
		err = c.s.store.ListenCutUsed(ctx, id, c.s.Now())
	}
	return cut, err
}

// flight is the fetching of a file, begun if nobody has.
func (c *cuts) flight(f *model.ListenFile) (*flight, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if fl := c.flights[f.ID]; fl != nil {
		return fl, nil
	}
	if bad, ok := c.failed[f.ID]; ok && c.s.Now().Sub(bad.at) < 20*time.Second {
		return nil, bad.err // (a player asks again at once; the host is asked a little later)
	}
	fl := &flight{id: f.ID, known: make(chan struct{}), more: make(chan struct{}), size: -1}
	c.flights[f.ID] = fl
	life, url := c.life, f.URL
	if more := f.ChaptersURL; more != "" {
		safe.Work("podcasts: chapters", func() {
			_ = safe.Do("podcasts: chapters", fl.id, func() { c.s.chapters(life, fl.id, more) })
		})
	}
	safe.Work("podcasts: fetching", func() {
		err := safe.DoErr("podcasts: fetching", fl.id, func() error { return c.fetch(life, fl, url) })
		if err != nil {
			_ = safefs.Remove(c.path(fl.id) + ".partial")
			if life.Err() == nil {
				slog.Warn("podcasts: something to play was not fetched", "file", fl.id, "err", err)
			}
		}
		// It is off the list before anybody is told how it ended: who asks again after
		// that begins anew, and is not given this one's end.
		c.mu.Lock()
		delete(c.flights, fl.id)
		if delete(c.failed, fl.id); err != nil {
			if len(c.failed) > 1000 {
				clear(c.failed)
			}
			c.failed[fl.id] = failure{c.s.Now(), err}
		}
		c.mu.Unlock()
		fl.change(func() { fl.done, fl.err = err == nil, err })
	})
	return fl, nil
}

// kindOf is a sound's type by how it begins; "" when that does not say.
func kindOf(head []byte) string {
	has := func(at int, s string) bool { return len(head) >= at+len(s) && string(head[at:at+len(s)]) == s }
	switch {
	case has(0, "ID3"):
		return "audio/mpeg"
	case has(4, "ftyp"):
		return "audio/mp4"
	case has(0, "OggS"):
		return "audio/ogg"
	case has(0, "fLaC"):
		return "audio/flac"
	case has(0, "RIFF") && has(8, "WAVE"):
		return "audio/wav"
	case has(0, "\x1aE\xdf\xa3"):
		return "audio/webm"
	case len(head) > 1 && head[0] == 0xff && head[1]&0xf6 == 0xf0:
		return "audio/aac"
	case len(head) > 1 && head[0] == 0xff && head[1]&0xe0 == 0xe0:
		return "audio/mpeg"
	}
	return ""
}

func (c *cuts) fetch(ctx context.Context, fl *flight, url string) error {
	if err := room.For(ctx, c.dir); err != nil {
		return err
	}
	select {
	case c.slots <- struct{}{}:
		defer func() { <-c.slots }()
	case <-ctx.Done():
		return ctx.Err()
	}
	final := c.path(fl.id)
	if err := safefs.MkdirAll(filepath.Dir(final), 0o755); err != nil {
		return err
	}
	partial := final + ".partial"
	if err := safefs.Check(partial); err != nil {
		return err
	}
	out, err := os.OpenFile(partial, os.O_CREATE|os.O_TRUNC|os.O_RDWR, 0o644)
	if err != nil {
		return err
	}
	defer out.Close()
	fl.change(func() { fl.partial = partial })

	pull := &pull{c: c, fl: fl, out: out}
	for try := 0; ; try++ {
		again, err := pull.one(ctx, url)
		if err == nil {
			break
		}
		if !again || try >= 5 || ctx.Err() != nil {
			return err
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(time.Duration(try) * time.Second):
		}
	}
	row, err := c.probe(ctx, partial)
	if err != nil {
		return err
	}
	row.FileID, row.Size, row.UsedAt = fl.id, fl.got, c.s.Now()
	if row.Kind == "" {
		row.Kind = fl.kind
	}
	if err := safefs.Rename(partial, final); err != nil {
		return err
	}
	if err := c.s.store.SaveListenCut(ctx, *row); err != nil {
		return err
	}
	c.makeRoom(ctx, 0, fl.id)
	return nil
}

// pull is one file's bytes coming in, over as many connections as that takes.
type pull struct {
	c    *cuts
	fl   *flight
	out  *os.File
	from string // where the bytes came from, after all it was sent on through: never said
	etag string
}

// one asks for the file, or for the rest of it, and takes what comes. again: it broke off,
// and the rest of the very same file can be asked for.
func (p *pull) one(ctx context.Context, url string) (again bool, err error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stall := time.AfterFunc(stallAfter+headerWait, cancel)
	defer stall.Stop()
	h := http.Header{"Accept-Encoding": {"identity"}, "Accept": {"audio/*, */*;q=0.5"}}
	got := p.fl.got
	if got > 0 {
		url = p.from
		h.Set("Range", "bytes="+strconv.FormatInt(got, 10)+"-")
		if p.etag != "" {
			h.Set("If-Range", p.etag)
		}
	}
	res, err := p.c.s.get(ctx, url, h)
	if err != nil {
		var t *Trouble
		return got > 0 && errors.As(err, &t) && (t.Status == 0 || t.Status >= 500), err
	}
	defer res.Body.Close()
	host := res.Request.URL.Hostname()
	if got > 0 {
		var from, to, all int64
		if _, err := fmt.Sscanf(res.Header.Get("Content-Range"), "bytes %d-%d/%d", &from, &to, &all); res.StatusCode != http.StatusPartialContent || err != nil || from != got || all != p.fl.size {
			return false, &Trouble{Kind: "away", Host: host, why: "sent another file for the rest of one"}
		}
	} else {
		p.from = res.Request.URL.String()
		if p.etag = res.Header.Get("ETag"); strings.HasPrefix(p.etag, "W/") {
			p.etag = ""
		}
		if res.ContentLength > cutMost {
			return false, &Trouble{Kind: "too_large", Host: host, why: "sent more than is kept"}
		}
	}
	buf := make([]byte, 256<<10)
	for {
		stall.Reset(stallAfter)
		n, rerr := io.ReadAtLeast(res.Body, buf, 1)
		if p.fl.got == 0 && n > 0 && n < 512 { // enough of it to say what it is
			more, _ := io.ReadAtLeast(res.Body, buf[n:], 512-n)
			n += more
		}
		if n > 0 {
			if p.fl.got == 0 {
				if err := p.look(res, buf[:n], host); err != nil {
					return false, err
				}
			}
			if p.fl.got+int64(n) > cutMost {
				return false, &Trouble{Kind: "too_large", Host: host, why: "sent more than is kept"}
			}
			if _, err := p.out.WriteAt(buf[:n], p.fl.got); err != nil {
				return false, err
			}
			p.fl.change(func() { p.fl.got += int64(n) })
		}
		switch {
		case rerr == nil:
			continue
		case p.fl.got == 0:
			return false, &Trouble{Kind: "away", Host: host, why: "sent nothing"}
		case errors.Is(rerr, io.EOF) && p.fl.size < 0:
			p.fl.change(func() { p.fl.size = p.fl.got })
			return false, nil
		case errors.Is(rerr, io.EOF) && p.fl.got == p.fl.size:
			return false, nil
		}
		return p.fl.size > 0 && p.fl.got < p.fl.size, &Trouble{Kind: "away", Host: host, why: "stopped in the middle"}
	}
}

// look says what a file is by how it begins, before anybody is sent a byte of it.
func (p *pull) look(res *http.Response, head []byte, host string) error {
	said, _, _ := strings.Cut(strings.ToLower(res.Header.Get("Content-Type")), ";")
	kind := kindOf(head)
	if kind == "" && strings.HasPrefix(http.DetectContentType(head), "text/") || fakefile.What(head) != "" || kind == "" && strings.HasPrefix(said, "image/") {
		return fmt.Errorf("%w (%s)", ErrNotSound, host)
	}
	if kind == "" {
		kind = "application/octet-stream"
		if strings.HasPrefix(said, "audio/") {
			kind = said
		}
	}
	if res.ContentLength > 0 {
		p.c.makeRoom(res.Request.Context(), res.ContentLength, p.fl.id)
	}
	p.fl.change(func() {
		p.fl.kind = kind
		if res.ContentLength > 0 {
			p.fl.size = res.ContentLength
		}
	})
	return nil
}

// probe is what ffprobe says of a file: how long it is, and the chapters in it.
func (c *cuts) probe(ctx context.Context, path string) (*store.ListenCut, error) {
	p, err := c.look(ctx, path)
	if err != nil {
		return nil, err
	}
	return &store.ListenCut{LengthMs: p.length, Chapters: p.chapters}, nil
}

// look has ffprobe read a file.
func (c *cuts) look(ctx context.Context, path string) (*probed, error) {
	out, err := c.ff.Probe(ctx, append([]string{"-v", "error", "-print_format", "json", "-show_format", "-show_streams", "-show_chapters"}, music.Input(path)...)...)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("%w: it cannot be read", ErrNotSound)
	}
	return readProbe(out)
}

// probed is what ffprobe says of a file that can be heard.
type probed struct {
	length   int64
	chapters []Chapter
	tags     map[string]string // their names in small letters
	language string
	picture  int // the number of the picture in it; -1: it has none
}

func readProbe(out []byte) (*probed, error) {
	var p struct {
		Format struct {
			Name     string            `json:"format_name"`
			Duration string            `json:"duration"`
			Tags     map[string]string `json:"tags"`
		} `json:"format"`
		Streams []struct {
			Index       int               `json:"index"`
			Type        string            `json:"codec_type"`
			Tags        map[string]string `json:"tags"`
			Disposition struct {
				Picture int `json:"attached_pic"`
			} `json:"disposition"`
		} `json:"streams"`
		Chapters []struct {
			Start string            `json:"start_time"`
			Tags  map[string]string `json:"tags"`
		} `json:"chapters"`
	}
	if err := json.Unmarshal(out, &p); err != nil || !music.IsAudio(p.Format.Name) {
		return nil, fmt.Errorf("%w: it is another kind of file", ErrNotSound)
	}
	row, heard := &probed{tags: map[string]string{}, picture: -1}, false
	for _, st := range p.Streams {
		switch {
		case st.Type == "audio" && !heard:
			heard = true
			for k, v := range st.Tags { // (Ogg keeps them here)
				row.tags[strings.ToLower(k)] = v
			}
			row.language = row.tags["language"]
			delete(row.tags, "language")
		case st.Type == "video" && st.Disposition.Picture == 1 && row.picture < 0:
			row.picture = st.Index
		}
	}
	for k, v := range p.Format.Tags {
		row.tags[strings.ToLower(k)] = v
	}
	row.length, _ = clock(p.Format.Duration)
	if !heard || row.length < 1000 {
		return nil, fmt.Errorf("%w: there is nothing to hear in it", ErrNotSound)
	}
	for _, ch := range p.Chapters {
		if at, ok := clock(ch.Start); ok {
			title := ch.Tags["title"]
			for k, v := range ch.Tags {
				if title == "" && strings.EqualFold(k, "title") {
					title = v
				}
			}
			row.chapters = append(row.chapters, Chapter{StartMs: at, Title: title})
		}
	}
	row.chapters = TidyChapters(row.chapters, row.length)
	return row, nil
}

// makeRoom drops copies until `more` bytes fit beside the rest: first what everybody has
// finished, then what nobody has begun or lined up, the longest unused first; what somebody
// is in the middle of only when it has to be and was not played for a day. Never one that is
// being read.
func (c *cuts) makeRoom(ctx context.Context, more int64, but string) {
	all, err := c.s.store.ListenCuts(ctx, c.s.Now().Add(-30*24*time.Hour))
	if err != nil {
		return
	}
	sum := more
	for _, one := range all {
		sum += one.Size
	}
	for _, one := range all {
		if sum <= CutsMost {
			return
		}
		c.mu.Lock()
		busy := c.open[one.FileID] > 0
		c.mu.Unlock()
		if busy || one.FileID == but || one.Wanted > 1 && c.s.Now().Sub(one.UsedAt) < 24*time.Hour {
			continue
		}
		if err := safefs.Remove(c.path(one.FileID)); err != nil && !errors.Is(err, os.ErrNotExist) {
			continue
		}
		if c.s.store.ForgetListenCut(ctx, one.FileID) == nil {
			sum -= one.Size
		}
	}
}
