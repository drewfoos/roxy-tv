package music

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Loudness: how loud each song is, measured from the audio itself (EBU R 128 / ITU-R
// BS.1770, the measure ReplayGain 2 and the streaming services use), so that a player
// can bring a quiet song and a loud one to the same level without anyone having tagged
// the files. It is measured in the background after a scan, a few songs at a time;
// nothing is written to the files.
//
// A song's loudness is not enough to give an album's. The standard measures in blocks of
// 400 ms and leaves out the ones more than 10 LU under the level of the whole (a fade, a
// spoken interlude): which blocks those are depends on what the whole is. So beside its
// loudness each song keeps how loud its blocks are (Blocks), and an album's loudness is
// measured from all its songs' blocks together, as if the album were one file.

// Loudness is one song's measurement.
type Loudness struct {
	LUFS float64 // integrated loudness
	// Peak is the highest the song's sound reaches: its true peak, dBTP (0 = full
	// scale), without what is damage in the file (see songPeak).
	Peak   float64
	Blocks Blocks // how loud its 400 ms blocks are
	// Frames is how many readings the meter gave: one for every 100 ms of sound that
	// came out of the file, silence included. It is the file's real length, counted
	// while decoding it, where its header only states one (see Milliseconds).
	Frames int
}

// Milliseconds is how long the measured sound was: what the file holds, whatever its
// header says, to the tenth of a second (the meter reads every 100 ms; an end shorter
// than that gets no reading). Readings are counted, not the meter's own clock read: that
// clock follows the file's time stamps, which jump where a frame is damaged, and what a
// player needs is how much sound comes out.
func (l Loudness) Milliseconds() int64 { return int64(l.Frames) * 100 }

// silentLUFS: at or under this a "song" is silence, and there is nothing to level. It is
// also the standard's absolute gate: blocks under it count for nothing.
const silentLUFS = -70

// Blocks counts a song's measuring blocks (400 ms long, one starting every 100 ms) by how
// loud each is, in steps of a tenth of a LU from -70 LUFS up: Counts[i] blocks were at
// -70 + (First+i)/10 LUFS. Blocks under -70 LUFS are not kept (the standard never counts
// them). A tenth of a LU is what the measurement is reported in.
type Blocks struct {
	First  int
	Counts []uint32
}

// blocksTop is the last step kept: +10 LUFS, louder than digital sound can be.
const blocksTop = 800

// Add counts one block of m LUFS.
func (b *Blocks) Add(m float64) {
	if math.IsNaN(m) {
		return
	}
	// A block under -70 LUFS is a step under the first, which add does not keep.
	b.add(int(math.Round((m-silentLUFS)*10)), 1)
}

func (b *Blocks) add(step int, n uint32) {
	if n == 0 || step < 0 {
		return
	}
	if step > blocksTop {
		step = blocksTop
	}
	switch {
	case len(b.Counts) == 0:
		b.First, b.Counts = step, []uint32{0}
	case step < b.First:
		b.Counts = append(make([]uint32, b.First-step, b.First-step+len(b.Counts)), b.Counts...)
		b.First = step
	case step >= b.First+len(b.Counts):
		b.Counts = append(b.Counts, make([]uint32, step-b.First-len(b.Counts)+1)...)
	}
	b.Counts[step-b.First] += n
}

// Merge adds another song's blocks: the two played one after the other.
func (b *Blocks) Merge(o Blocks) {
	for i, n := range o.Counts {
		b.add(o.First+i, n)
	}
}

// Total is how many blocks there are.
func (b Blocks) Total() int {
	t := 0
	for _, n := range b.Counts {
		t += int(n)
	}
	return t
}

// Integrated is the loudness of the blocks together, as BS.1770 gates it: the mean
// energy of the blocks that are not more than 10 LU under the mean energy of all of
// them. ok is false when there are none.
func (b Blocks) Integrated() (lufs float64, ok bool) {
	mean := func(from int) (float64, bool) {
		var energy float64
		var n uint64
		for i, c := range b.Counts {
			if c == 0 || b.First+i < from {
				continue
			}
			energy += float64(c) * math.Pow(10, (silentLUFS+float64(b.First+i)/10)/10)
			n += uint64(c)
		}
		if n == 0 {
			return 0, false
		}
		return 10 * math.Log10(energy/float64(n)), true
	}
	all, ok := mean(0)
	if !ok {
		return 0, false
	}
	// The gate, as a step: blocks at or over it count.
	gate := int(math.Ceil((all-10-silentLUFS)*10 - 1e-9))
	l, ok := mean(gate)
	if !ok {
		return 0, false
	}
	return math.Round(l*10) / 10, true
}

// Encode packs the blocks for the database: a version, the first step, how many steps,
// then each count, all as varints. A song takes a few hundred bytes.
func (b Blocks) Encode() []byte {
	out := make([]byte, 0, 8+len(b.Counts)*2)
	out = binary.AppendUvarint(out, 1)
	out = binary.AppendUvarint(out, uint64(b.First))
	out = binary.AppendUvarint(out, uint64(len(b.Counts)))
	for _, n := range b.Counts {
		out = binary.AppendUvarint(out, uint64(n))
	}
	return out
}

// DecodeBlocks reads what Encode wrote. Nothing at all is a song with no blocks.
func DecodeBlocks(p []byte) (Blocks, error) {
	if len(p) == 0 {
		return Blocks{}, nil
	}
	bad := errors.New("loudness blocks: not readable")
	next := func() (uint64, bool) {
		v, n := binary.Uvarint(p)
		if n <= 0 {
			return 0, false
		}
		p = p[n:]
		return v, true
	}
	version, ok := next()
	if !ok || version != 1 {
		return Blocks{}, bad
	}
	first, ok1 := next()
	count, ok2 := next()
	if !ok1 || !ok2 || first > blocksTop || count > blocksTop+1 || first+count > blocksTop+1 {
		return Blocks{}, bad
	}
	b := Blocks{First: int(first), Counts: make([]uint32, count)}
	for i := range b.Counts {
		v, ok := next()
		if !ok || v > math.MaxUint32 {
			return Blocks{}, bad
		}
		b.Counts[i] = uint32(v)
	}
	if len(p) != 0 {
		return Blocks{}, bad
	}
	return b, nil
}

// loudnessReader reads what ffmpeg's ebur128 filter prints: a line for every 100 ms with
// the loudness of the 400 ms block that ends there ("M:"), then a summary.
type loudnessReader struct {
	l       Loudness
	summary bool // past the "Summary:" line
	sawI    bool
	// The highest peaks of single readings (100 ms each), highest first: peakFrames of
	// them at most. What the song's peak is told from (songPeak).
	top []float64
}

// A song's peak says how far it can be turned up before it clips, and how far it has to
// be turned down not to. One reading far over full scale that the rest of the song comes
// nowhere near is not sound to protect: it is a damaged frame decoding to a spike (an MP3
// with one bad frame peaked at +10.5 dBTP in one tenth of a second and at +1.6 in the
// other 2864), and going by it the whole song, and its album, played 5 dB under
// everything else. So: a reading more than damageOver over full scale (no master
// reaches that) and more than damageApart over the song's tenth-highest reading (what it
// reaches for a second in all) is left out. A file that is over full scale throughout is
// not damage, and keeps its peak.
const (
	peakFrames  = 10
	damageOver  = 4.0 // dBTP
	damageApart = 3.0 // dB
	// peakCeiling is the highest peak kept: a sample that is not a number at all (a
	// float file's infinity) reads as an infinite peak.
	peakCeiling = 30.0
)

// frame notes one reading's peak.
func (r *loudnessReader) frame(peak float64) {
	i := sort.Search(len(r.top), func(i int) bool { return r.top[i] < peak })
	if i >= peakFrames {
		return
	}
	r.top = append(r.top, 0)
	copy(r.top[i+1:], r.top[i:])
	r.top[i] = peak
	if len(r.top) > peakFrames {
		r.top = r.top[:peakFrames]
	}
}

// songPeak is the song's peak from its readings' peaks; ok is false when the meter gave
// none (the summary's own figure is then all there is).
func (r *loudnessReader) songPeak() (peak float64, ok bool) {
	if len(r.top) == 0 {
		return 0, false
	}
	if len(r.top) < peakFrames {
		return r.top[0], true // under a second of sound: nothing to tell damage from
	}
	reached := r.top[peakFrames-1]
	for _, p := range r.top {
		if p > damageOver && p > reached+damageApart {
			continue
		}
		return p, true
	}
	return reached, true
}

// framePeak reads a reading's own peak, the highest of its channels ("FTPK: -3.8 -7.1
// dBFS"); ok is false when the line has none.
func framePeak(b []byte) (peak float64, ok bool) {
	i := bytes.Index(b, markFTPK)
	if i < 0 {
		return 0, false
	}
	peak = math.Inf(-1)
	for _, f := range bytes.Fields(b[i+len(markFTPK):]) {
		v, isLevel := peakLevel(string(f))
		if !isLevel {
			break // "dBFS", and what follows is the running peak
		}
		ok = true
		peak = math.Max(peak, v)
	}
	return peak, ok
}

// peakLevel reads one peak figure: a number, "-inf" for digital silence, "inf" for a
// sample that is no number.
func peakLevel(s string) (float64, bool) {
	switch s {
	case "-inf":
		return silentLUFS, true
	case "inf":
		return math.Inf(1), true
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil || math.IsNaN(v) {
		return 0, false
	}
	return v, true
}

var (
	markM       = []byte(" M:")
	markSummary = []byte("Summary:")
	markI       = []byte("I:")
	markPeak    = []byte("Peak:")
	markFTPK    = []byte(" FTPK:")
)

// The meter's lines begin with its name ("[Parsed_ebur128_0 @ 0x...]"), and so does the
// line that opens its summary; the summary's own lines are indented under it. Nothing
// else is read: ffmpeg also prints the file's tags here, a tag of several lines on lines
// of its own, and a tag that said " M: 0.0 TARGET:-23 LUFS" or "Summary:" was taken for
// the meter's (a song could change the level of the album it was tagged into).
var markMeter = []byte("[Parsed_ebur128_")

func (r *loudnessReader) line(b []byte) {
	if !r.summary {
		// At the line's very start: a tag is printed indented, its name first, and a
		// name may be made to read like the meter's.
		if !bytes.HasPrefix(b, markMeter) {
			return
		}
		if i := bytes.Index(b, markM); i >= 0 && bytes.Contains(b, []byte("TARGET:")) {
			r.l.Frames++ // every reading is 100 ms more of sound, however quiet
			if m, ok := leadingLevel(b[i+len(markM):]); ok {
				r.l.Blocks.Add(m)
			}
			if p, ok := framePeak(b); ok {
				r.frame(p)
			}
			return
		}
		if bytes.Contains(b, markSummary) {
			r.summary = true
		}
		return
	}
	// In the summary: its lines are indented; a line that is not is something else's.
	if len(b) == 0 || (b[0] != ' ' && b[0] != '\t') {
		return
	}
	t := bytes.TrimSpace(b)
	switch {
	case bytes.HasPrefix(t, markI):
		if v, ok := leadingLevel(t[len(markI):]); ok {
			r.l.LUFS, r.sawI = v, true
		}
	case bytes.HasPrefix(t, markPeak):
		if f := bytes.Fields(t[len(markPeak):]); len(f) > 0 {
			if v, ok := peakLevel(string(f[0])); ok {
				r.l.Peak = v
			}
		}
	}
}

// leadingLevel reads the level a field starts with ("  -12.3 S:..."). "-inf" (digital
// silence) is as low as levels go here.
func leadingLevel(b []byte) (float64, bool) {
	b = bytes.TrimLeft(b, " \t")
	end := 0
	for end < len(b) && b[end] != ' ' && b[end] != '\t' {
		end++
	}
	s := string(b[:end])
	if s == "-inf" || s == "inf" || s == "nan" || s == "-nan" {
		return silentLUFS, s != "nan" && s != "-nan"
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil || math.IsNaN(v) {
		return 0, false
	}
	return v, true
}

func (r *loudnessReader) result() (Loudness, error) {
	if !r.sawI {
		return Loudness{}, errors.New("no loudness in ffmpeg's output")
	}
	if r.l.LUFS < silentLUFS {
		r.l.LUFS = silentLUFS
	}
	// The readings' own peaks, when they account for the summary's figure (it is the
	// highest of them; were readings lost, the summary is all that can be gone by).
	if p, ok := r.songPeak(); ok && r.top[0] >= r.l.Peak-0.15 {
		r.l.Peak = p
	}
	r.l.Peak = math.Min(math.Max(r.l.Peak, silentLUFS), peakCeiling)
	return r.l, nil
}

// parseLoudness reads a whole run's output (tests; MeasureFile reads it as it comes).
func parseLoudness(out []byte) (Loudness, error) {
	var r loudnessReader
	for _, line := range bytes.Split(out, []byte("\n")) {
		r.line(line)
	}
	return r.result()
}

// MeasureFile measures one audio file.
func MeasureFile(ctx context.Context, ff *ffmpeg.FFmpeg, path string) (Loudness, error) {
	var r loudnessReader
	// framelog=info: a line for every block, read as it comes and not kept (an hour of
	// sound prints five megabytes of them).
	// dualmono: a file of one channel is played on two speakers, which is 3 LU louder than
	// one speaker; measured as one, mono songs were turned up 3 dB more than they should.
	err := ff.RunLinesLow(ctx, r.line, append(append([]string{"-hide_banner", "-nostats", "-v", "info"}, songInput(path)...), "-map", "0:a:0",
		"-af", "ebur128=peak=true:dualmono=true:framelog=info", "-f", "null", "-")...)
	if err != nil {
		return Loudness{}, fmt.Errorf("measuring %s: %w", filepath.Base(path), err)
	}
	return r.result()
}

// loudnessWorkers is how many songs are measured at a time: a quarter of the processors,
// four at most. It is background work on a box that is also playing and converting.
func loudnessWorkers() int {
	n := runtime.NumCPU() / 4
	if n < 1 {
		return 1
	}
	if n > 4 {
		return 4
	}
	return n
}

// unreachableLimit: this many files of one music folder in a row that cannot be opened is
// a drive that is gone, not that many broken files, and the pass leaves that folder.
const unreachableLimit = 20

// failingLimit: this many songs in a row whose measuring failed, with none measured between,
// may be ffmpeg that cannot measure anything (it cannot start, it is killed) and not that
// many bad files. Every failure was charged to its song, and three such passes (half an
// hour) gave up a whole backlog for good. So the meter is tried on a tone it makes itself
// (meterWorks). It fails there too: the pass stops and the tries are given back. It
// measures the tone: the files are at fault, they stay charged, and the pass goes on.
// (Without that question the pass stopped either way, and a folder of twenty files that
// cannot be decoded, anywhere in the list, ended every pass at the same place for good:
// nothing behind it was ever measured.)
const failingLimit = 20

// meterTone is what the meter is tried on: a second of a tone ffmpeg makes itself.
var meterTone = "sine=frequency=997:sample_rate=48000:duration=1"

// meterWorks reports whether ffmpeg measures anything at all here and now.
func meterWorks(ctx context.Context, ff *ffmpeg.FFmpeg) bool {
	var r loudnessReader
	err := ff.RunLinesLow(ctx, r.line, append(append([]string{"-hide_banner", "-nostats", "-v", "info"}, toneInput(meterTone)...),
		"-af", "ebur128=peak=true:dualmono=true:framelog=info", "-f", "null", "-")...)
	if err != nil {
		return false
	}
	_, err = r.result()
	return err == nil
}

// busyPoll is how often a pass that is waiting for the server to be free looks again.
var busyPoll = 2 * time.Second

// folderReach is what a pass knows of one music folder's files: how many in a row could
// not be opened, and whether the folder was given up on for this pass.
type folderReach struct {
	root   string
	missed atomic.Int32
	gone   atomic.Bool
}

// reachOf finds the folder a file is in (the longest root it lies under); a file under
// no folder still listed gets one of its own kind, so it is counted somewhere.
func reachOf(folders []*folderReach, loose *folderReach, path string) *folderReach {
	var best *folderReach
	for _, f := range folders {
		if (path == f.root || strings.HasPrefix(path, f.root+string(filepath.Separator))) && (best == nil || len(f.root) > len(best.root)) {
			best = f
		}
	}
	if best == nil {
		return loose
	}
	return best
}

// waitWhileBusy holds a pass back while the server converts a film for somebody; false
// when ctx ended meanwhile.
func (s *Service) waitWhileBusy(ctx context.Context) bool {
	for s.Busy != nil && s.Busy() {
		select {
		case <-ctx.Done():
			return false
		case <-time.After(busyPoll):
		}
	}
	return ctx.Err() == nil
}

// albumRefreshEvery: during a long pass albums get their loudness as their songs are
// done, this often.
const albumRefreshEvery = 30 * time.Second

// MeasureLoudness measures every song not yet measured as its file is now, a few at a
// time, until there are none left or ctx ends, and gives the albums they belong to their
// loudness as they are completed. It returns how many songs it measured. A call while
// another runs returns at once.
//
// A file that cannot be opened is not a file that cannot be measured: it is skipped
// without a mark against it (an unmounted drive would otherwise use up every song's
// tries), and a run of them in one music folder leaves that folder for the next pass.
// Each folder is judged by itself: one drive away does not stop the songs on another
// from being measured, and songs that open on one do not hide that the other is gone.
//
// Nobody waits for a measurement, so the pass gives way: its ffmpeg runs at a low
// priority, and no new file is begun while the server says it is Busy (a film being
// converted for a player), which on a small machine would otherwise share its
// processors with up to four measurements.
func (s *Service) MeasureLoudness(ctx context.Context) (int, error) {
	s.mu.Lock()
	if s.measuring {
		s.mu.Unlock()
		return 0, nil
	}
	s.measuring = true
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		s.measuring = false
		s.mu.Unlock()
	}()

	list, err := s.store.MusicTracksToMeasure(ctx)
	if err != nil || len(list) == 0 {
		return 0, err
	}
	started := time.Now()
	asked := ctx // what the caller may end; the pass also ends itself (below)
	ctx, stop := context.WithCancel(ctx)
	defer stop()

	var (
		mu          sync.Mutex
		done        int
		failed      int
		skipped     int
		firstErr    error
		touched     = map[string]bool{} // albums with a song measured since they were last worked out
		lastRefresh = time.Now()
		waited      atomic.Bool
		streak      []string // the songs charged a try since the last success
		broken      bool     // failingLimit was reached and the meter measures nothing: nothing is charged any more
		works       bool     // failingLimit was reached and the meter does measure: the files are at fault
	)
	var folders []*folderReach
	if roots, ferr := s.store.MusicFolders(ctx); ferr == nil {
		for _, f := range roots {
			folders = append(folders, &folderReach{root: filepath.Clean(f.Root)})
		}
	}
	loose := &folderReach{}
	fail := func(err error) {
		mu.Lock()
		if firstErr == nil {
			firstErr = err
		}
		mu.Unlock()
		stop()
	}
	// flush works out the albums touched so far. Called with mu held.
	flush := func(force bool) {
		if len(touched) == 0 || (!force && time.Since(lastRefresh) < albumRefreshEvery) {
			return
		}
		ids := make([]string, 0, len(touched))
		for id := range touched {
			ids = append(ids, id)
		}
		touched = map[string]bool{}
		lastRefresh = time.Now()
		if err := s.RefreshAlbumLoudness(context.WithoutCancel(ctx), ids); err != nil && firstErr == nil {
			firstErr = err
		}
	}

	jobs := make(chan store.MusicUnmeasured)
	var wg sync.WaitGroup
	for w := 0; w < loudnessWorkers(); w++ {
		wg.Add(1)
		safe.Go("music: loudness", func() {
			defer wg.Done()
			for t := range jobs {
				if ctx.Err() != nil {
					continue
				}
				reach := reachOf(folders, loose, t.Path)
				if reach.gone.Load() {
					mu.Lock()
					skipped++
					mu.Unlock()
					continue
				}
				if s.Busy != nil && s.Busy() {
					waited.Store(true)
					if !s.waitWhileBusy(ctx) {
						continue
					}
				}
				// Asked about, not opened: where the song's file was there is, by now, perhaps
				// a pipe, and opening one waits for somebody to write into it, for good. The
				// pass stood there, and "measuring" with it, until the server was restarted.
				fi, err := os.Stat(t.Path)
				if err != nil {
					mu.Lock()
					skipped++
					mu.Unlock()
					if reach.missed.Add(1) >= unreachableLimit && !reach.gone.Swap(true) {
						slog.Warn("music: loudness left for later in one folder: its files cannot be opened (a drive that is not there?)", "folder", reach.root)
					}
					continue
				}
				reach.missed.Store(0)
				var l Loudness
				if !fi.Mode().IsRegular() {
					err = fmt.Errorf("%s is not a file", filepath.Base(t.Path))
				} else {
					// A panic is the file's failure: noted below, not met again at every pass.
					err = safe.DoErr("music: loudness", t.Path, func() (err error) { l, err = MeasureFile(ctx, s.ff, t.Path); return err })
				}
				if err != nil {
					if ctx.Err() != nil {
						continue // stopped, not failed: the file is measured next time
					}
					slog.Debug("music: loudness not measured", "file", t.Path, "err", err)
					mu.Lock()
					if broken {
						mu.Unlock()
						continue
					}
					streak = append(streak, t.ID)
					if len(streak) >= failingLimit && !works {
						given := streak
						streak = nil
						// The meter itself is asked (once a pass: when it works, it works).
						if meterWorks(ctx, s.ff) {
							works = true
							slog.Warn("music: many songs in a row could not be measured; ffmpeg measures, so it is the files", "songs", len(given), "err", err)
						} else {
							broken = true
							mu.Unlock()
							slog.Warn("music: loudness measuring stopped: every song failed, and ffmpeg does not measure a tone of its own making either; nothing was given up on", "songs", len(given), "err", err)
							if ferr := s.store.MusicLoudnessForgiven(context.WithoutCancel(ctx), given[:len(given)-1]); ferr != nil {
								fail(ferr)
								continue
							}
							stop()
							continue
						}
					}
					mu.Unlock()
					if err := s.store.MusicLoudnessFailed(ctx, t.ID); err != nil {
						fail(err)
						continue
					}
					mu.Lock()
					failed++
					// A song given up on no longer holds its album back.
					if t.AlbumID != "" {
						touched[t.AlbumID] = true
					}
					mu.Unlock()
					continue
				}
				if err := s.store.SetMusicLoudness(ctx, t.ID, t.Mtime, l.LUFS, l.Peak, l.Blocks.Encode(), l.Milliseconds()); err != nil {
					fail(err)
					continue
				}
				mu.Lock()
				done++
				streak = nil
				if t.AlbumID != "" {
					touched[t.AlbumID] = true
				}
				flush(false)
				mu.Unlock()
			}
		})
	}
feed:
	for _, t := range list {
		select {
		case jobs <- t:
		case <-ctx.Done():
			break feed
		}
	}
	close(jobs)
	wg.Wait()

	mu.Lock()
	flush(true)
	err = firstErr
	mu.Unlock()
	if done > 0 || failed > 0 || skipped > 0 {
		slog.Info("music: loudness measured", "songs", done, "failed", failed, "notOpened", skipped, "gaveWayToConversions", waited.Load(), "took", time.Since(started).Round(time.Millisecond))
	}
	if err != nil {
		return done, err
	}
	// (The caller's own ending, not the pass's: a pass that stopped itself has said why,
	// and was then also reported as "failed: context canceled".)
	return done, asked.Err()
}

// Measuring reports whether a loudness pass is running.
func (s *Service) Measuring() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.measuring
}

// albumMeasure gathers one album's songs.
type albumMeasure struct {
	blocks  Blocks
	peak    float64
	songs   int  // measured, and counted in
	pending bool // a song is still to be measured: the album's figure would be a guess
}

// loudness is the album's figure, when it has one.
func (a *albumMeasure) loudness() (lufs, peak float64, ok bool) {
	if a.pending || a.songs == 0 {
		return 0, 0, false
	}
	l, ok := a.blocks.Integrated()
	if !ok || l <= silentLUFS {
		return 0, 0, false
	}
	return l, a.peak, true
}

// RefreshAlbumLoudness works out the loudness and the true peak of the albums named (all
// of them when none are): from the blocks of all an album's songs together, once every
// song of it that is there is measured as its file is now. A song that cannot be measured
// (given up on) is left out and does not hold the album back.
func (s *Service) RefreshAlbumLoudness(ctx context.Context, albumIDs []string) error {
	// One at a time, from reading what the songs measure to writing the albums' figures.
	// A scan that found something works them out for every album while a measuring pass
	// does so for the albums it has just finished: the first read "this album has a song
	// to measure yet", the pass measured it and wrote the album's figure, and the first
	// then wrote "none" over it, which stayed until something else changed.
	s.albumMu.Lock()
	defer s.albumMu.Unlock()
	out := map[string]store.MusicAlbumLevel{}
	var cur *albumMeasure
	curID := ""
	var unreadable []string
	finish := func() {
		if cur == nil {
			return
		}
		level := store.MusicAlbumLevel{}
		if l, p, ok := cur.loudness(); ok {
			level.Loudness, level.Peak = &l, &p
		}
		out[curID] = level
	}
	err := s.store.MusicAlbumLoudnessInputs(ctx, albumIDs, func(r store.MusicAlbumTrackLoudness) error {
		if r.AlbumID != curID {
			finish()
			cur, curID = &albumMeasure{peak: math.Inf(-1)}, r.AlbumID
		}
		switch {
		case r.Measured:
			b, err := DecodeBlocks(r.Blocks)
			if err != nil {
				// Measured again by the next pass: the kept blocks are dropped, which puts it
				// on the list (it was not on it, and its album waited for good).
				cur.pending = true
				unreadable = append(unreadable, r.ID) // (written after the reading: one connection)
				return nil
			}
			cur.blocks.Merge(b)
			cur.peak = math.Max(cur.peak, r.Peak)
			cur.songs++
		case !r.GivenUp:
			cur.pending = true
		}
		return nil
	})
	if err != nil {
		return err
	}
	finish()
	if s.albumsRead != nil {
		s.albumsRead()
	}
	for _, id := range unreadable {
		if err := s.store.MusicLoudnessUnreadable(ctx, id); err != nil {
			return err
		}
	}
	return s.store.SetMusicAlbumLoudness(ctx, out, len(albumIDs) == 0)
}
