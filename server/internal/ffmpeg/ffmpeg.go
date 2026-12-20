// Package ffmpeg locates and runs the jellyfin-ffmpeg binaries. Roxy never links libav;
// everything goes through subprocesses (ADR-0002).
package ffmpeg

import (
	"bufio"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// Limits for a run whose caller set no deadline: a file that makes ffmpeg or ffprobe hang
// (a damaged file, a stalled disk) used to keep it running for good, and whatever waited
// on it (a scan, the one seek-preview worker) with it. A probe reads headers: minutes is
// already far too long. Anything else (thumbnails of a 3-hour film, an extraction) gets
// half an hour. Variables so tests can shorten them.
var (
	ProbeLimit = 2 * time.Minute
	RunLimit   = 30 * time.Minute
)

// waitDelay bounds the wait for a killed process's output pipes to close.
const waitDelay = 5 * time.Second

// maxStderr is how much of a run's error output is kept: its end, which says what went
// wrong. A damaged file can make ffmpeg report an error per frame for hours.
const maxStderr = 64 << 10

// limited is ctx with limit applied when it has no deadline of its own.
func limited(ctx context.Context, limit time.Duration) (context.Context, context.CancelFunc) {
	if _, ok := ctx.Deadline(); ok {
		return ctx, func() {}
	}
	return context.WithTimeout(ctx, limit)
}

// tailWriter keeps the last max bytes written to it.
type tailWriter struct {
	max int
	buf []byte
}

func (t *tailWriter) Write(p []byte) (int, error) {
	t.buf = append(t.buf, p...)
	if over := len(t.buf) - t.max; over > 0 {
		t.buf = append(t.buf[:0], t.buf[over:]...)
	}
	return len(p), nil
}

func (t *tailWriter) String() string { return string(t.buf) }

type FFmpeg struct {
	FFmpeg  string
	FFprobe string
	Version string
}

// versionLimit is how long "ffmpeg -version" may take at start.
var versionLimit = 30 * time.Second

// New resolves the binaries: explicit paths, then PATH, then well-known install dirs.
func New(ffmpegPath, ffprobePath string) (*FFmpeg, error) {
	ff := &FFmpeg{}
	var err error
	if ff.FFmpeg, err = resolve(ffmpegPath, "ffmpeg"); err != nil {
		return nil, err
	}
	if ff.FFprobe, err = resolve(ffprobePath, "ffprobe"); err != nil {
		return nil, err
	}
	// Asked of the program itself, no file of anybody's: outside the fence (it is not set
	// up yet), but with ffmpeg's own environment (the server's keys are not handed to it)
	// and a time to answer in.
	ctx, cancel := context.WithTimeout(context.Background(), versionLimit)
	defer cancel()
	out, err := CommandUnfenced(ctx, ff.FFmpeg, "-version").Output()
	if err != nil {
		return nil, fmt.Errorf("running %s -version: %w", ff.FFmpeg, err)
	}
	first := strings.SplitN(string(out), "\n", 2)[0]
	ff.Version = strings.TrimSpace(strings.TrimPrefix(first, "ffmpeg version "))
	return ff, nil
}

func resolve(explicit, name string) (string, error) {
	if explicit != "" {
		if _, err := os.Stat(explicit); err != nil {
			return "", fmt.Errorf("%s not found at %s", name, explicit)
		}
		return explicit, nil
	}
	if p, err := exec.LookPath(name); err == nil {
		return p, nil
	}
	exe := name
	if runtime.GOOS == "windows" {
		exe += ".exe"
	}
	home, _ := os.UserHomeDir()
	candidates := []string{
		"/usr/lib/jellyfin-ffmpeg/" + name,
		filepath.Join(home, "tools", "jellyfin-ffmpeg", exe),
	}
	for _, c := range candidates {
		if _, err := os.Stat(c); err == nil {
			return c, nil
		}
	}
	return "", fmt.Errorf("%s not found in PATH or known locations; set ROXY_%s_PATH", name, strings.ToUpper(name))
}

// Run executes ffmpeg with args and returns stdout; stderr is included in the error.
// Without a deadline on ctx it is stopped after RunLimit.
func (f *FFmpeg) Run(ctx context.Context, dir string, args ...string) ([]byte, error) {
	release, err := takeTurn(ctx)
	if err != nil {
		return nil, err
	}
	defer release()
	ctx, cancel := limited(ctx, RunLimit)
	defer cancel()
	return runBin(ctx, f.FFmpeg, dir, LocalInputs(args)...)
}

// RunMax is Run for output that is kept only up to max bytes (a picture copied out of a
// file): past it ffmpeg is stopped and the answer is ErrTooMuchOutput.
func (f *FFmpeg) RunMax(ctx context.Context, max int, args ...string) ([]byte, error) {
	release, err := takeTurn(ctx)
	if err != nil {
		return nil, err
	}
	defer release()
	ctx, cancel := limited(ctx, RunLimit)
	defer cancel()
	return runBinMax(ctx, f.FFmpeg, "", max, LocalInputs(args)...)
}

// localProtocols: what an input may be opened through. A media file is opened from disk
// (pipe for stdin). A crafted file that is really a playlist or concat script must not
// reach http/tcp/subfile and friends: the bundled jellyfin-ffmpeg already refuses the
// known tricks, but a different ffmpeg (ROXY_FFMPEG_PATH) might not.
const localProtocols = "file,pipe"

// MediaFormats is what a library's file, or a subtitle file beside one, may be read as:
// the containers video comes in (the kinds the scan takes, by what ffmpeg calls them),
// and the two kinds of subtitle file that are converted (SAMI, MicroDVD; a .mks is
// Matroska).
//
// Left to itself ffmpeg decides what a file is by looking inside it, whatever it is
// called, and some of what it knows are not media but scripts that name other files to
// read. A two-line "film.mkv" ("ffconcat version 1.0", "file data.nfo") was read as a
// film whose picture is the file data.nfo drawn as a text screen; with data.nfo a link
// out of the library, anybody signed in could play that film and read the file off the
// picture. The script itself is an ordinary file in the library and passes every check
// of its path. Playlists (HLS, DASH), raw samples and text screens are not on the list,
// so none of them is ever what a library's file is read as.
const MediaFormats = "matroska,mov,avi,mpegts,mpeg,mpegvideo,m4v,h264,hevc,asf,asf_o,wtv,flv,live_flv,ogg,rm,nsv,dv,mxf,nuv," +
	"sami,microdvd"

// LocalInputs puts, before every -i in an ffmpeg command, what the input may be opened
// through (-protocol_whitelist file,pipe) and what it may be read as (-format_whitelist
// MediaFormats). An input whose caller says itself what it is keeps the caller's word: a
// list of its own (a song's, in the music code) or a format it names (-f: the test
// pictures ffmpeg draws itself).
func LocalInputs(args []string) []string {
	out := make([]string, 0, len(args)+8)
	named := false  // since the last input: the caller named what the next one is
	opened := false // since the last input: how it may be opened is said (LocalInputs again)
	for i, a := range args {
		switch a {
		case "-format_whitelist", "-f":
			named = true
		case "-protocol_whitelist":
			// Said by LocalInputs before (it is safe to apply twice): kept as it is. Said by
			// anybody else, it is replaced at the input by the local list.
			opened = i+1 < len(args) && args[i+1] == localProtocols
		case "-i":
			if !opened {
				out = append(out, "-protocol_whitelist", localProtocols)
			}
			if !named {
				out = append(out, "-format_whitelist", MediaFormats)
			}
			named, opened = false, false
		}
		out = append(out, a)
	}
	return out
}

// MaxCombined is the most output RunCombined collects. Its callers parse the whole of it
// (silencedetect's report), so it cannot keep just an end the way error output does:
// past this, ffmpeg is stopped and the run fails rather than return a part. Real reports
// are a few KB. A variable so tests can shorten it.
var MaxCombined = 4 << 20

// ErrOutputTooLarge: ffmpeg printed more than MaxCombined.
var ErrOutputTooLarge = errors.New("ffmpeg printed more output than expected; stopped")

// RunCombined executes ffmpeg and returns stdout and stderr together (for filters such
// as silencedetect that report on stderr). It used to collect all of it, so a run that
// printed without end (a damaged file reported frame by frame) grew without bound.
func (f *FFmpeg) RunCombined(ctx context.Context, args ...string) ([]byte, error) {
	release, err := takeTurn(ctx)
	if err != nil {
		return nil, err
	}
	defer release()
	ctx, cancel := limited(ctx, RunLimit)
	defer cancel()
	ctx, stop := context.WithCancel(ctx)
	defer stop()
	cmd := Command(ctx, f.FFmpeg, LocalInputs(args)...)
	cmd.WaitDelay = waitDelay
	out := &capWriter{max: MaxCombined, full: stop}
	cmd.Stdout = out
	cmd.Stderr = out
	err = runAs(ctx, cmd)
	if out.over {
		return nil, ErrOutputTooLarge
	}
	if err != nil {
		return out.buf.Bytes(), fmt.Errorf("ffmpeg: %w: %s", err, tail(out.buf.String(), 2000))
	}
	return out.buf.Bytes(), nil
}

// RunLines executes ffmpeg and hands each line it prints (stdout and stderr together) to
// line as it comes, keeping none of it: for a filter that reports many times a second,
// through a file of any length (RunCombined stops at MaxCombined, which a measurement
// printed ten times a second reaches in under an hour of sound). A line longer than 64
// KiB comes in pieces. The slice handed to line is only good until line returns.
func (f *FFmpeg) RunLines(ctx context.Context, line func([]byte), args ...string) error {
	return f.runLines(ctx, line, args)
}

// RunLinesLow is RunLines for work nobody is waiting for (measuring a library): it is
// RunLines under Background.
func (f *FFmpeg) RunLinesLow(ctx context.Context, line func([]byte), args ...string) error {
	return f.runLines(Background(ctx), line, args)
}

func (f *FFmpeg) runLines(ctx context.Context, line func([]byte), args []string) error {
	release, err := takeTurn(ctx)
	if err != nil {
		return err
	}
	defer release()
	ctx, cancel := limited(ctx, RunLimit)
	defer cancel()
	ctx, stop := context.WithCancel(ctx)
	defer stop()
	cmd := Command(ctx, f.FFmpeg, LocalInputs(args)...)
	cmd.WaitDelay = waitDelay
	pr, pw := io.Pipe()
	cmd.Stdout = pw
	cmd.Stderr = pw
	read := make(chan string, 1)
	var broke error // the caller's line panicked: the run is stopped and fails
	safe.Go("ffmpeg output", func() {
		// The last of what was printed is kept, to say why a run failed.
		var last []byte
		r := bufio.NewReaderSize(pr, 64<<10)
		for {
			b, err := r.ReadSlice('\n')
			if len(b) > 0 {
				b = bytes.TrimRight(b, "\r\n")
				if broke == nil {
					if broke = safe.Do("ffmpeg output", nil, func() { line(b) }); broke != nil {
						stop() // what it prints is read no more
					}
				}
				if len(b) > 0 {
					last = append(append(last, b...), '\n')
					if len(last) > 4000 {
						last = last[len(last)-2000:]
					}
				}
			}
			if err != nil && !errors.Is(err, bufio.ErrBufferFull) {
				_, _ = io.Copy(io.Discard, pr)
				read <- string(last)
				return
			}
		}
	})
	err = runAs(ctx, cmd)
	_ = pw.Close()
	last := <-read
	if broke != nil {
		return fmt.Errorf("ffmpeg: reading what it printed: %w", broke)
	}
	if err != nil {
		return fmt.Errorf("ffmpeg: %w: %s", err, tail(last, 2000))
	}
	return nil
}

// capWriter collects up to max bytes; past that it drops the rest, notes it, and calls
// full (which stops the process).
type capWriter struct {
	max  int
	buf  bytes.Buffer
	over bool
	full func()
}

func (c *capWriter) Write(p []byte) (int, error) {
	if c.over {
		return len(p), nil
	}
	if c.buf.Len()+len(p) > c.max {
		c.over = true
		c.full()
		return len(p), nil
	}
	return c.buf.Write(p)
}

// Probe executes ffprobe with args and returns stdout.
func (f *FFmpeg) Probe(ctx context.Context, args ...string) ([]byte, error) {
	release, err := takeTurn(ctx)
	if err != nil {
		return nil, err
	}
	defer release()
	// ffprobe takes one input; the option applies to it wherever it stands. Without a
	// deadline on ctx it is stopped after ProbeLimit.
	ctx, cancel := limited(ctx, ProbeLimit)
	defer cancel()
	return runBinMax(ctx, f.FFprobe, "", ProbeOutputMax, probeArgs(args)...)
}

// probeArgs is ffprobe's command for one file: opened from disk only, and read only as
// one of MediaFormats unless the caller gave a list of its own (see LocalInputs).
func probeArgs(args []string) []string {
	out := []string{"-protocol_whitelist", localProtocols}
	named := false
	for _, a := range args {
		if a == "-format_whitelist" || a == "-f" {
			named = true
		}
	}
	if !named {
		out = append(out, "-format_whitelist", MediaFormats)
	}
	return append(out, args...)
}

// ProbeOutputMax is how much ffprobe may say about one file. What it says is the file's
// streams and its tags, a few kilobytes; a tag can be made hundreds of megabytes long,
// and all of it was read into memory (and then kept: a song's title). Past this the
// file is not read at all.
const ProbeOutputMax = 8 << 20

// ErrTooMuchOutput: a program printed more than it was allowed to.
var ErrTooMuchOutput = errors.New("printed more than is read")

func runBin(ctx context.Context, bin, dir string, args ...string) ([]byte, error) {
	return runBinMax(ctx, bin, dir, 0, args...)
}

// runBinMax is runBin that stops the program once it has printed max bytes (0: no limit).
func runBinMax(ctx context.Context, bin, dir string, max int, args ...string) ([]byte, error) {
	ctx, stop := context.WithCancel(ctx)
	defer stop()
	cmd := Command(ctx, bin, args...)
	cmd.WaitDelay = waitDelay
	if dir != "" {
		cmd.Dir = dir
	}
	var stdout bytes.Buffer
	stderr := &tailWriter{max: maxStderr}
	cmd.Stdout = &stdout
	var capped *capWriter
	if max > 0 {
		capped = &capWriter{max: max, full: stop}
		cmd.Stdout = capped
	}
	cmd.Stderr = stderr
	err := runAs(ctx, cmd)
	if capped != nil {
		if capped.over {
			return nil, fmt.Errorf("%s: %w (%d MB)", filepath.Base(bin), ErrTooMuchOutput, max>>20)
		}
		stdout = capped.buf
	}
	if err != nil {
		if ctx.Err() == context.DeadlineExceeded {
			return stdout.Bytes(), stopped{fmt.Errorf("%s: stopped after running too long: %s", filepath.Base(bin), tail(stderr.String(), 2000))}
		}
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			err = fmt.Errorf("%s exited %d: %s", filepath.Base(bin), exitErr.ExitCode(), tail(stderr.String(), 2000))
			if exitErr.ExitCode() < 0 {
				err = stopped{err} // ended by a signal, not by itself
			}
			return stdout.Bytes(), err
		}
		return stdout.Bytes(), stopped{fmt.Errorf("%s: %w: %s", filepath.Base(bin), err, tail(stderr.String(), 2000))}
	}
	return stdout.Bytes(), nil
}

// backgroundKey marks a context as work nobody is waiting for (see Background).
type backgroundKey struct{}

// Background marks ctx as work nobody is waiting for: a library's previews, its intro
// detection, its stills and its loudness. An ffmpeg run under it starts at a low priority,
// so what is played gets the processors first, and all such runs together take turns for
// BackgroundSlots places: each kind had a limit of its own, and nothing held them all at
// once (four measurements, four extractions, two stills, previews and intro detection,
// beside four conversions). What is played, imported or asked for by a player is never
// marked and waits for nothing.
func Background(ctx context.Context) context.Context {
	return context.WithValue(ctx, backgroundKey{}, true)
}

func isBackground(ctx context.Context) bool {
	b, _ := ctx.Value(backgroundKey{}).(bool)
	return b
}

// BackgroundSlots is how many background runs there are at once: a quarter of the
// processors, two at the least.
var BackgroundSlots = max(2, runtime.NumCPU()/4)

var (
	backgroundMu sync.Mutex
	background   chan struct{} // made at the first turn, BackgroundSlots long
)

// takeTurn waits for a background place when ctx is marked (nothing to wait for
// otherwise), and gives back the function that returns it. Taken before a run's own time
// limit starts, so waiting does not use it up. An error: ctx ended while it waited.
func takeTurn(ctx context.Context) (release func(), err error) {
	if !isBackground(ctx) {
		return func() {}, nil
	}
	backgroundMu.Lock()
	if background == nil || cap(background) != BackgroundSlots {
		background = make(chan struct{}, BackgroundSlots)
	}
	slots := background
	backgroundMu.Unlock()
	select {
	case slots <- struct{}{}:
		return func() { <-slots }, nil
	case <-ctx.Done():
		return nil, stopped{fmt.Errorf("waiting for a place among the background runs: %w", ctx.Err())}
	}
}

// runAs starts cmd and waits for it; under Background it is put at a low priority first,
// and stopped when it makes no progress (see QuietLimit).
func runAs(ctx context.Context, cmd *exec.Cmd) error {
	if err := cmd.Start(); err != nil {
		return err
	}
	if !isBackground(ctx) {
		return cmd.Wait()
	}
	lowPriority(cmd.Process.Pid)
	quiet := watchProgress(cmd.Process, QuietLimit)
	err := cmd.Wait()
	if quiet() {
		slog.Warn("ffmpeg: a background run made no progress for "+QuietLimit.String()+" and was stopped", "program", filepath.Base(cmd.Path), "input", inputOf(cmd.Args))
		return stopped{fmt.Errorf("made no progress for %v and was stopped", QuietLimit)}
	}
	return err
}

// QuietLimit is how long a background run (previews, intro detection, loudness, a
// refresh's stills) may go without using any processor time. It is always working while
// it runs (decoding, at a low priority that still gets its share), so a run that uses
// none is stuck: on a drive that stopped answering, in a GPU's driver. Such a run kept
// its place among the background runs (and the preview or season it was for) until
// RunLimit, half an hour; it is now ended, said in the log, and its caller is told it
// was stopped (ErrStopped: not the file's fault, so it is tried again later). A variable
// for tests.
var QuietLimit = 2 * time.Minute

// watchProgress looks at p's processor time every so often until the answer is called,
// and kills p when it has not moved for limit. The answer says whether it did. Where
// the system does not say how much processor time a process used, nothing is watched.
func watchProgress(p *os.Process, limit time.Duration) (stuck func() bool) {
	if _, ok := cpuTime(p.Pid); !ok || limit <= 0 {
		return func() bool { return false }
	}
	done := make(chan struct{})
	var killed atomic.Bool
	safe.Go("ffmpeg progress watch", func() {
		every := max(limit/8, 10*time.Millisecond)
		t := time.NewTicker(every)
		defer t.Stop()
		last, _ := cpuTime(p.Pid)
		moved := time.Now()
		for { // safe: one run's watch: a panic here ends the watch, not the run
			select {
			case <-done:
				return
			case now := <-t.C:
				used, ok := cpuTime(p.Pid)
				if !ok {
					return // gone
				}
				if used != last {
					last, moved = used, now
					continue
				}
				if now.Sub(moved) >= limit {
					killed.Store(true)
					_ = p.Kill()
					return
				}
			}
		}
	})
	return func() bool {
		close(done)
		return killed.Load()
	}
}

// inputOf is the file a command reads (what follows its first -i), for the log.
func inputOf(args []string) string {
	for i, a := range args {
		if a == "-i" && i+1 < len(args) {
			return args[i+1]
		}
	}
	return ""
}

// ErrStopped: the program did not end by itself. It ran too long and was stopped, was
// killed (the machine was out of memory), or could not be started at all. Such a failure
// says nothing certain about the file the program was given: errors.Is(err, ErrStopped)
// tells it from the program's own "I cannot read this".
var ErrStopped = errors.New("the program did not finish by itself")

type stopped struct{ error }

func (stopped) Is(target error) bool { return target == ErrStopped }
func (s stopped) Unwrap() error      { return s.error }

func tail(s string, n int) string {
	s = strings.TrimSpace(s)
	if len(s) > n {
		return "..." + s[len(s)-n:]
	}
	return s
}
