package music

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// A song's shape: how loud it is from its start to its end, in WaveBuckets steps, for a
// seek bar drawn as the song itself (the quiet intro, the loud chorus, the break) rather
// than a plain line. It is worked out the first time a song's shape is asked for (a
// fraction of a second: ffmpeg reads the file once at a low sample rate and reports the
// level of each stretch) and kept on disk under the file's size and time, so a replaced
// file gets a new one.

// WaveBuckets is how many levels a shape has.
const WaveBuckets = 400

// waveRate: the sample rate the file is read at. Levels need no more.
const waveRate = 8000

// waveLimit: how long the reading of one file may take.
var waveLimit = 2 * time.Minute // (a variable for the tests' sake)

// Waves makes and keeps songs' shapes.
type Waves struct {
	dir string
	// levels reads a file and gives the level (RMS, in dB; -Inf for silence) of each
	// stretch of bucket samples at waveRate. The ffmpeg run; another in tests.
	levels func(ctx context.Context, path string, bucket int) ([]float64, error)

	sem     chan struct{} // files read at once
	mu      sync.Mutex
	running map[string]*waveRun
	failed  *failures // files whose shape could not be made: not read again for a while
}

type waveRun struct {
	done chan struct{}
	out  []byte
	err  error
}

// NewWaves keeps shapes in dir.
func NewWaves(ff *ffmpeg.FFmpeg, dir string) *Waves {
	w := &Waves{dir: dir, sem: make(chan struct{}, 2), running: map[string]*waveRun{}, failed: newFailures(rememberFailures, 4096)}
	w.levels = func(ctx context.Context, path string, bucket int) ([]float64, error) {
		return waveLevels(ctx, ff, path, bucket)
	}
	return w
}

// NewWavesWith is NewWaves with the reading of a file replaced (for tests).
func NewWavesWith(dir string, levels func(ctx context.Context, path string, bucket int) ([]float64, error)) *Waves {
	return &Waves{dir: dir, sem: make(chan struct{}, 2), running: map[string]*waveRun{}, levels: levels, failed: newFailures(rememberFailures, 4096)}
}

var reWaveID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// waveBucket is how many samples (at waveRate) one level covers, for a song of this
// length: the whole of it in WaveBuckets levels. A song of unknown length is read as if
// it were four minutes long (its shape is brought to WaveBuckets afterwards either way).
func waveBucket(durationMs int64) int {
	if durationMs <= 0 {
		durationMs = 4 * 60 * 1000
	}
	n := int(math.Ceil(float64(durationMs) / 1000 * waveRate / WaveBuckets))
	if n < 1 {
		n = 1
	}
	return n
}

const waveLine = "lavfi.astats.Overall.RMS_level="

// parseWaveLevel reads one line ffmpeg prints for a stretch: its level in dB.
func parseWaveLevel(line []byte) (float64, bool) {
	i := bytes.Index(line, []byte(waveLine))
	if i < 0 {
		return 0, false
	}
	text := strings.TrimSpace(string(line[i+len(waveLine):]))
	if text == "-inf" || text == "nan" {
		return math.Inf(-1), true
	}
	v, err := strconv.ParseFloat(text, 64)
	if err != nil {
		return 0, false
	}
	return v, true
}

func waveLevels(ctx context.Context, ff *ffmpeg.FFmpeg, path string, bucket int) ([]float64, error) {
	var out []float64
	filter := fmt.Sprintf("aresample=%d,aformat=channel_layouts=mono,asetnsamples=n=%d:p=0,astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:key=lavfi.astats.Overall.RMS_level:file=-", waveRate, bucket)
	err := ff.RunLines(ctx, func(line []byte) {
		if v, ok := parseWaveLevel(line); ok {
			out = append(out, v)
			// A file far longer than it says gives more levels than were reckoned: they
			// are brought together two by two and the reading goes on (the levels after a
			// cap were dropped, and the bar showed the song's first minutes as the whole).
			if len(out) >= 64*WaveBuckets {
				out = pairUp(out)
			}
		}
	}, append(append([]string{"-hide_banner", "-nostats", "-v", "error"}, songInput(path)...), "-map", "0:a:0", "-af", filter, "-f", "null", "-")...)
	if err != nil {
		return nil, err
	}
	return out, nil
}

// pairUp halves a list of levels (dB): each pair becomes the level of the two together
// (the mean of their power), an odd last one is kept as it is.
func pairUp(db []float64) []float64 {
	out := db[:0]
	for i := 0; i < len(db); i += 2 {
		if i+1 == len(db) {
			out = append(out, db[i])
			break
		}
		a, b := db[i], db[i+1]
		switch {
		case math.IsInf(a, -1) && math.IsInf(b, -1):
			out = append(out, a)
		default:
			out = append(out, 10*math.Log10((math.Pow(10, a/10)+math.Pow(10, b/10))/2))
		}
	}
	return out
}

// waveLow is how tall the quiet parts of a song are drawn (of 1): what lies between them
// and the loudest part is spread over the rest. See shapeWave.
const waveLow = 0.25

// shapeWave brings a file's levels (dB) to n steps from 0 to 255: each step the mean of
// the stretches it covers, the loudest step 255, silence 0.
//
// Between those the song's own range is spread out. Most music is mastered within a few
// dB from its quiet parts to its loud ones: drawn in proportion its shape is a block
// with a ragged edge, and a verse cannot be told from a chorus. So the song's quiet
// level (the tenth of its sounding steps that are quietest end there) is drawn at
// waveLow, what is quieter than that in proportion below it, and what is louder between
// it and the top. A song of one level throughout is a block, which is what it is.
func shapeWave(db []float64, n int) []byte {
	out := make([]byte, n)
	if len(db) == 0 || n <= 0 {
		return out
	}
	lin := make([]float64, len(db))
	for i, v := range db {
		if !math.IsInf(v, -1) && !math.IsNaN(v) {
			lin[i] = math.Pow(10, v/20)
		}
	}
	steps := make([]float64, n)
	var sounding []float64
	top := 0.0
	for i := range steps {
		from := i * len(lin) / n
		to := (i + 1) * len(lin) / n
		if to <= from {
			to = from + 1
		}
		if to > len(lin) {
			to = len(lin)
		}
		sum := 0.0
		for _, v := range lin[from:to] {
			sum += v
		}
		steps[i] = sum / float64(to-from)
		if steps[i] > top {
			top = steps[i]
		}
		if steps[i] > 0 {
			sounding = append(sounding, steps[i])
		}
	}
	if top == 0 {
		return out
	}
	sort.Float64s(sounding)
	low := sounding[len(sounding)/10]
	for i, v := range steps {
		h := 0.0
		switch {
		case v <= 0:
		case top-low < top*1e-6:
			h = 1
		case v <= low:
			h = waveLow * v / low
		default:
			h = waveLow + (1-waveLow)*(v-low)/(top-low)
		}
		out[i] = byte(math.Round(255 * h))
	}
	return out
}

// ErrNoWave: the file's shape could not be made (it holds no sound that can be read).
var ErrNoWave = errors.New("the song's shape could not be read")

// waveRule numbers the way a shape is made from a file's levels. A kept shape carries it
// in its name: raised here, the shapes made before are made again (and removed).
const waveRule = 2

func (w *Waves) file(id string, size, mtime int64) string {
	return filepath.Join(w.dir, fmt.Sprintf("%s-%d-%d-r%d.u8", id, size, mtime, waveRule))
}

// Of is a song's shape: WaveBuckets levels from 0 to 255. id names the song, path is
// its file with this size and time (a file that changed gets a new shape). The first
// call for a file reads it (others wait for that reading, which is finished even when
// its caller leaves, and kept); later calls read the kept shape.
func (w *Waves) Of(ctx context.Context, id, path string, size, mtime, durationMs int64) ([]byte, error) {
	if !reWaveID.MatchString(id) {
		return nil, ErrNoWave
	}
	file := w.file(id, size, mtime)
	if b, err := os.ReadFile(file); err == nil && len(b) == WaveBuckets {
		return b, nil
	}
	if w.failed.has(file) {
		return nil, ErrNoWave // it could not be read a while ago, and it is the same file
	}
	w.mu.Lock()
	run := w.running[file]
	if run == nil {
		run = &waveRun{done: make(chan struct{})}
		w.running[file] = run
		go func() {
			run.out, run.err = w.make(id, path, file, durationMs)
			w.mu.Lock()
			delete(w.running, file)
			w.mu.Unlock()
			close(run.done)
		}()
	}
	w.mu.Unlock()
	select {
	case <-run.done:
		return run.out, run.err
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (w *Waves) make(id, path, file string, durationMs int64) ([]byte, error) {
	wait, stopWait := context.WithTimeout(context.Background(), waveLimit)
	defer stopWait()
	select {
	case w.sem <- struct{}{}:
		defer func() { <-w.sem }()
	case <-wait.Done():
		return nil, ErrNoWave
	}
	// The file's own time starts when its turn has come: one whose turn came late had
	// what was left of the limit, failed, and was remembered as unreadable for hours.
	ctx, cancel := context.WithTimeout(context.Background(), waveLimit)
	defer cancel()
	db, err := w.levels(ctx, path, waveBucket(durationMs))
	if err != nil && ctx.Err() != nil {
		return nil, ErrNoWave // out of time, which says nothing about the file: not remembered
	}
	if err != nil || len(db) == 0 {
		// The file was read and gave nothing: the same file gives nothing the next time
		// either, and is not read again at every look at the song. (A wait for a turn
		// that ran out, above, is nothing the file did.)
		w.failed.add(file)
		return nil, ErrNoWave
	}
	out := shapeWave(db, WaveBuckets)
	// Kept; not being able to keep it only means it is read again next time.
	if safefs.MkdirAll(w.dir, 0o755) == nil && safefs.WriteFileAtomic(file, out, 0o644) == nil {
		// The shapes of this song's earlier files (it was replaced) are not needed again.
		if old, _ := filepath.Glob(filepath.Join(w.dir, id+"-*.u8")); len(old) > 1 {
			for _, o := range old {
				if o != file {
					_ = safefs.Remove(o)
				}
			}
		}
	}
	return out, nil
}
