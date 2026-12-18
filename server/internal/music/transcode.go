package music

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// Conversion: a song in another format, for a player that cannot play the file as it is
// or a connection that should not carry it (a 100 MB FLAC over a phone's data plan).
// The whole song is converted once into the cache folder and then served like any file,
// so a player can seek in it and ask for parts of it; the next request for the same
// song in the same format is the cached file. The cache has a size, and the files
// longest unused go first.

// AudioFormat is what a song is converted to.
type AudioFormat struct {
	Codec    string // "opus", "mp3", "aac" or "flac"
	BitrateK int    // kbit/s; 0 for flac (lossless: 16 bits, 48 kHz at most)
}

// audioBitrates are the only bitrates converted to: a request snaps to the nearest, so
// that the cache cannot be filled with a copy per kilobit.
var audioBitrates = []int{64, 96, 128, 160, 192, 256, 320}

var defaultBitrate = map[string]int{"opus": 128, "mp3": 192, "aac": 192}

// ErrBadAudioFormat: the format asked for is not one a song is converted to.
var ErrBadAudioFormat = errors.New("unknown audio format (opus, mp3, aac or flac)")

// ParseAudioFormat reads a request's format and bitrate ("opus", "160").
func ParseAudioFormat(format, bitrate string) (AudioFormat, error) {
	f := AudioFormat{Codec: strings.ToLower(strings.TrimSpace(format))}
	switch f.Codec {
	case "flac":
		return f, nil
	case "opus", "mp3", "aac":
	default:
		return f, ErrBadAudioFormat
	}
	want := defaultBitrate[f.Codec]
	if b := strings.TrimSpace(bitrate); b != "" {
		n, err := strconv.Atoi(b)
		if err != nil || n <= 0 {
			return f, errors.New("the bitrate must be a number of kbit/s")
		}
		want = n
	}
	f.BitrateK = audioBitrates[0]
	for _, b := range audioBitrates {
		if abs(b-want) < abs(f.BitrateK-want) {
			f.BitrateK = b
		}
	}
	if f.Codec == "opus" && f.BitrateK > 256 {
		f.BitrateK = 256 // past this Opus is as good as it gets
	}
	return f, nil
}

func abs(n int) int {
	if n < 0 {
		return -n
	}
	return n
}

// Ext is the converted file's extension.
func (f AudioFormat) Ext() string {
	switch f.Codec {
	case "opus":
		return "ogg"
	case "aac":
		return "m4a"
	}
	return f.Codec
}

// Mime is the converted file's type.
func (f AudioFormat) Mime() string {
	switch f.Codec {
	case "opus":
		return "audio/ogg"
	case "mp3":
		return "audio/mpeg"
	case "aac":
		return "audio/mp4"
	}
	return "audio/flac"
}

// args is the ffmpeg command that converts in to out. Sound with more than two channels
// is mixed down to stereo; a sample rate the format cannot carry is brought down.
func (f AudioFormat) args(in, out string, sampleRate, channels int) []string {
	a := append(append([]string{"-v", "error", "-y"}, songInput(in)...), "-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "-1")
	switch {
	case channels > 2:
		a = append(a, "-ac", "2")
	case channels <= 0:
		// How many channels the file has is not known (its row says none): one or two
		// stay as they are, anything else becomes stereo. Nothing was said then, and a
		// file of six channels came out with six.
		a = append(a, "-af", "aformat=channel_layouts=mono|stereo")
	}
	rate := func(max int) {
		if sampleRate > max {
			a = append(a, "-ar", strconv.Itoa(max))
		}
	}
	bitrate := strconv.Itoa(f.BitrateK) + "k"
	switch f.Codec {
	case "opus":
		// bitexact: the Ogg muxer draws its stream serial at random, so the same song made
		// again was other bytes under the same name (and ETag): a player holding part of
		// the first copy asked for the rest and was given the rest of another stream.
		a = append(a, "-c:a", "libopus", "-b:a", bitrate, "-vbr", "on", "-fflags", "+bitexact", "-f", "ogg")
	case "mp3":
		rate(48000)
		a = append(a, "-c:a", "libmp3lame", "-b:a", bitrate, "-f", "mp3")
	case "aac":
		rate(48000)
		a = append(a, "-c:a", "aac", "-b:a", bitrate, "-movflags", "+faststart", "-f", "mp4")
	default: // flac: CD-like, whatever the file was (88.2 and 176.4 kHz come down to 44.1, the rest to 48)
		switch {
		case sampleRate > 48000 && sampleRate%44100 == 0:
			a = append(a, "-ar", "44100")
		case sampleRate > 48000:
			a = append(a, "-ar", "48000")
		}
		a = append(a, "-c:a", "flac", "-sample_fmt", "s16", "-f", "flac")
	}
	// No larger than everything kept of converted songs together: a file that decodes
	// without end stops there, not at the disk's.
	return append(a, "-fs", strconv.FormatInt(MaxConvertedFile, 10), out)
}

// MaxConvertedFile is how large one converted song may be. (A variable for the tests' sake.)
var MaxConvertedFile int64 = 2 << 30

// Transcoder converts songs and keeps the results.
type Transcoder struct {
	ff       *ffmpeg.FFmpeg
	dir      string
	maxBytes int64
	// Limit is how long one conversion may take.
	Limit time.Duration

	// MaxPending is how many conversions may be waiting or running at once, and
	// PerClient how many of those one client may have asked for. Past either a new
	// conversion is refused with ErrBusy (a request for one already on its way always
	// joins it). Without them the queue had no end: every song in every format could be
	// asked for in one go, each conversion ran to its end though nobody waited for it,
	// and everybody else's song stood behind them.
	MaxPending int
	PerClient  int

	mu     sync.Mutex
	calls  map[string]*conversion
	slots  chan struct{} // conversions running at once
	failed *failures     // conversions that failed: not run again for a while
}

type conversion struct {
	done    chan struct{}
	err     error
	client  string // who asked for it first: it counts against them until it is done
	waiters int    // requests waiting for it now
	started bool   // ffmpeg runs: it is finished whoever is left
	dropped bool   // nobody waited any more before its turn came: it never ran
	// gone is closed when it is dropped: what waits for its turn stops waiting. (It
	// waited on, out of the count of what is pending: a client asking for conversions
	// and leaving at once left one more waiter behind each time, with nothing to bound
	// how many while the slots were held.)
	gone chan struct{}
}

// ErrCannotConvert: this file, as it is, was tried a while ago and could not be converted.
var ErrCannotConvert = errors.New("this song could not be converted")

// ErrBusy: too many conversions are waiting; the caller asks again in a moment.
var ErrBusy = errors.New("too many songs are being converted")

// errFFmpegFailed marks a conversion ffmpeg ran and could not make (as against one that
// never ran, or a cache folder that could not be written): what is remembered of a file.
var errFFmpegFailed = errors.New("ffmpeg failed")

// errDropped ends a conversion that never ran; nobody is left to see it.
var errDropped = errors.New("conversion dropped: nobody waited for it")

// NewTranscoder keeps converted songs under dir (inside the data folder), up to
// maxBytes of them, converting at most two at a time.
func NewTranscoder(ff *ffmpeg.FFmpeg, dir string, maxBytes int64) *Transcoder {
	return &Transcoder{ff: ff, dir: dir, maxBytes: maxBytes, Limit: 10 * time.Minute, MaxPending: 32, PerClient: 6, calls: map[string]*conversion{}, slots: make(chan struct{}, 2),
		failed: newFailures(rememberFailures, 4096)}
}

// Source is the file to convert, and what tells one version of it from another.
type Source struct {
	TrackID    string
	Path       string
	Size       int64
	Mtime      int64
	SampleRate int
	Channels   int
}

// File returns the converted song's path, converting it first when it is not in the
// cache. Requests for the same song in the same format while it is being converted wait
// for that one conversion. A conversion that has begun goes on when the request that
// started it leaves (the next one finds it done); one still waiting for its turn with
// nobody waiting for it any more is dropped. ctx only ends this caller's wait. client
// names who asks (a device, a login or an address), for PerClient.
func (t *Transcoder) File(ctx context.Context, client string, src Source, f AudioFormat) (string, error) {
	sum := sha256.Sum256([]byte(fmt.Sprintf("%s|%d|%d|%s|%d", src.TrackID, src.Size, src.Mtime, f.Codec, f.BitrateK)))
	key := hex.EncodeToString(sum[:16])
	path := filepath.Join(t.dir, key[:2], key+"."+f.Ext())
	if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
		now := time.Now()
		_ = os.Chtimes(path, now, now) // used: it is not the next to go
		return path, nil
	}
	// A file ffmpeg could not convert cannot be converted the next time either: each try
	// is a run of up to Limit, in one of two places, and it was made for every request.
	if t.failed.has(key) {
		return "", ErrCannotConvert
	}
	// Nothing new is made on a disk that is nearly full (its own budget holds the cache's
	// size, not what else is on the disk).
	if err := room.Check(t.dir); err != nil {
		return "", err
	}
	t.mu.Lock()
	c := t.calls[key]
	// Made between the look above and now (a conversion that ended in that moment): it
	// was made again, over the copy.
	if c == nil {
		if fi, err := os.Stat(path); err == nil && fi.Size() > 0 {
			t.mu.Unlock()
			return path, nil
		}
	}
	if c == nil {
		mine := 0
		for _, other := range t.calls {
			if other.client == client {
				mine++
			}
		}
		if (t.MaxPending > 0 && len(t.calls) >= t.MaxPending) || (t.PerClient > 0 && mine >= t.PerClient) {
			t.mu.Unlock()
			return "", ErrBusy
		}
		c = &conversion{done: make(chan struct{}), gone: make(chan struct{}), client: client}
		t.calls[key] = c
		safe.Go("music: a conversion", func() {
			c.err = safe.DoErr("music: a conversion", src.Path, func() error { return t.convert(c, src, f, path) })
			if errors.Is(c.err, errFFmpegFailed) || errors.Is(c.err, safe.ErrPanicked) {
				t.failed.add(key)
			}
			t.mu.Lock()
			if t.calls[key] == c {
				delete(t.calls, key)
			}
			t.mu.Unlock()
			close(c.done)
		})
	}
	c.waiters++
	t.mu.Unlock()
	select {
	case <-c.done:
		if c.err != nil {
			return "", c.err
		}
		return path, nil
	case <-ctx.Done():
		t.mu.Lock()
		c.waiters--
		if c.waiters == 0 && !c.started {
			// Its turn has not come and nobody wants it: it is not converted, and it
			// leaves the queue now (the next request for the song starts afresh).
			c.dropped = true
			close(c.gone)
			if t.calls[key] == c {
				delete(t.calls, key)
			}
		}
		t.mu.Unlock()
		return "", ctx.Err()
	}
}

// Pending is how many conversions are waiting or running.
func (t *Transcoder) Pending() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return len(t.calls)
}

func (t *Transcoder) convert(c *conversion, src Source, f AudioFormat, path string) error {
	select {
	case t.slots <- struct{}{}:
	case <-c.gone:
		return errDropped
	}
	defer func() { <-t.slots }()
	t.mu.Lock()
	if c.dropped {
		t.mu.Unlock()
		return errDropped
	}
	c.started = true
	t.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), t.Limit)
	defer cancel()
	if err := safefs.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	tmp := path + ".part"
	started := time.Now()
	if _, err := t.ff.Run(ctx, "", f.args(src.Path, tmp, src.SampleRate, src.Channels)...); err != nil {
		_ = safefs.Remove(tmp)
		return fmt.Errorf("converting to %s: %w: %w", f.Codec, errFFmpegFailed, err)
	}
	if fi, err := os.Stat(tmp); err != nil || fi.Size() == 0 {
		_ = safefs.Remove(tmp)
		return fmt.Errorf("converting to %s: %w: it wrote nothing", f.Codec, errFFmpegFailed)
	} else if fi.Size() >= MaxConvertedFile {
		// Stopped at the size limit (-fs ends ffmpeg with success): a part of the song, not
		// the song. It was kept and served as the whole song.
		_ = safefs.Remove(tmp)
		return fmt.Errorf("converting to %s: %w: it would be larger than %d bytes", f.Codec, errFFmpegFailed, MaxConvertedFile)
	}
	if err := safefs.Rename(tmp, path); err != nil {
		_ = safefs.Remove(tmp)
		return err
	}
	slog.Debug("music: converted", "file", filepath.Base(src.Path), "to", f.Codec, "kbps", f.BitrateK, "took", time.Since(started).Round(time.Millisecond))
	t.trim(path)
	return nil
}

// trim removes the converted songs longest unused until the cache is within its size
// (keep, the one just made, stays whatever its age).
func (t *Transcoder) trim(keep string) {
	type file struct {
		path string
		size int64
		used time.Time
	}
	var files []file
	var total int64
	_ = filepath.WalkDir(t.dir, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return nil
		}
		fi, err := d.Info()
		if err != nil {
			return nil
		}
		// A ".part" left by a conversion that was cut off (the server stopped) is rubbish
		// once it is old; one being written now is not touched.
		if strings.HasSuffix(p, ".part") {
			if time.Since(fi.ModTime()) > 2*t.Limit {
				_ = safefs.Remove(p)
			}
			return nil
		}
		files = append(files, file{p, fi.Size(), fi.ModTime()})
		total += fi.Size()
		return nil
	})
	if total <= t.maxBytes {
		return
	}
	sort.Slice(files, func(i, j int) bool { return files[i].used.Before(files[j].used) })
	for _, f := range files {
		if total <= t.maxBytes {
			break
		}
		if f.path == keep {
			continue
		}
		// Used since it was looked at (handed to a player that is about to open it): it
		// stays. Removed, that player was told the song's file is missing.
		if fi, err := os.Stat(f.path); err != nil || fi.ModTime().After(f.used) {
			continue
		}
		if safefs.Remove(f.path) == nil {
			total -= f.size
		}
	}
}
