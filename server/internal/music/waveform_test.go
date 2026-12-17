package music

import (
	"context"
	"errors"
	"math"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

func TestWaveBucket(t *testing.T) {
	// A song is read whole in WaveBuckets stretches, whatever its length.
	// A length past a day is the file's own word, not a song's: read as a day.
	for _, c := range []struct{ ms, want int64 }{{258000, 5160}, {1000, 20}, {10, 1}, {0, 4800}, {-5, 4800}, {3600000, 72000},
		{24 * 3600000, 1728000}, {365 * 24 * 3600000, 1728000}, {math.MaxInt64, 1728000}} {
		if got := waveBucket(c.ms); int64(got) != c.want {
			t.Errorf("a song of %d ms: stretches of %d samples, want %d", c.ms, got, c.want)
		}
	}
}

func TestParseWaveLevel(t *testing.T) {
	for line, want := range map[string]float64{
		"lavfi.astats.Overall.RMS_level=-27.199645":    -27.199645,
		"lavfi.astats.Overall.RMS_level=-inf":          math.Inf(-1),
		"lavfi.astats.Overall.RMS_level=nan":           math.Inf(-1),
		"[x] lavfi.astats.Overall.RMS_level=0.000000 ": 0,
	} {
		if got, ok := parseWaveLevel([]byte(line)); !ok || got != want {
			t.Errorf("%q: %v %v, want %v", line, got, ok, want)
		}
	}
	for _, line := range []string{"frame:0    pts:0       pts_time:0", "", "lavfi.astats.Overall.RMS_level=loud", "lavfi.astats.1.RMS_level=-3"} {
		if _, ok := parseWaveLevel([]byte(line)); ok {
			t.Errorf("%q was read as a level", line)
		}
	}
}

func TestShapeWave(t *testing.T) {
	inf := math.Inf(-1)
	// The loudest step is 255, silence is nothing, and the song's quiet level is drawn
	// at a quarter of the height.
	got := shapeWave([]float64{inf, -6, -26, -6}, 4)
	if string(got) != string([]byte{0, 255, 64, 255}) {
		t.Fatalf("the shape: %v", got)
	}
	// More stretches than steps: each step is the mean of the ones it covers.
	got = shapeWave([]float64{0, 0, inf, inf, 0, inf}, 3)
	if got[0] != 255 || got[1] != 0 || got[2] != 64 {
		t.Fatalf("means: %v", got)
	}
	// Fewer than steps: stretched over them, none left empty. One level throughout is a block.
	got = shapeWave([]float64{-6, -6}, 5)
	for i, v := range got {
		if v != 255 {
			t.Fatalf("stretched: step %d is %d", i, v)
		}
	}
	// A song mastered within a few dB: its verses (2 dB under its choruses) are told
	// from them (in proportion they would be four fifths as tall), and its quiet
	// opening, quieter than the verses, is lower still but there.
	song := []float64{-12, -8}
	for i := 0; i < 20; i++ {
		song = append(song, -2, -2, 0, 0)
	}
	got = shapeWave(song, len(song))
	intro, verse, chorus := got[0], got[2], got[4]
	if chorus != 255 || verse > 100 || verse < 40 || intro >= verse || intro == 0 {
		t.Fatalf("a compressed song: opening %d, verse %d, chorus %d", intro, verse, chorus)
	}
	// Silent throughout, or nothing read: all nothing, of the length asked.
	for _, in := range [][]float64{{inf, inf}, {}, nil} {
		got = shapeWave(in, 6)
		if len(got) != 6 || string(got) != string(make([]byte, 6)) {
			t.Fatalf("silence %v: %v", in, got)
		}
	}
}

func TestWavesAreReadOnceAndKept(t *testing.T) {
	data := t.TempDir()
	safefs.Init(data)
	dir := filepath.Join(data, "cache", "music", "wave")
	var reads atomic.Int32
	hold := make(chan struct{})
	levels := func(ctx context.Context, path string, bucket int) ([]float64, error) {
		reads.Add(1)
		<-hold
		if path == "/m/broken.mp3" {
			return nil, errors.New("not a sound file")
		}
		if bucket != waveBucket(200000) {
			t.Errorf("stretches of %d samples", bucket)
		}
		return []float64{-6, -26}, nil
	}
	w := NewWavesWith(dir, levels)
	ctx := context.Background()

	// Many ask at once (the page, and the page again): the file is read once.
	var wg sync.WaitGroup
	got := make([][]byte, 5)
	for i := range got {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			b, err := w.Of(ctx, "song-1", "/m/a.mp3", 100, 7, 200000)
			if err != nil {
				t.Error(err)
			}
			got[i] = b
		}(i)
	}
	// One of them leaves before the reading is done: the reading goes on for the others.
	gone, leave := context.WithCancel(ctx)
	left := make(chan error, 1)
	go func() { _, err := w.Of(gone, "song-1", "/m/a.mp3", 100, 7, 200000); left <- err }()
	time.Sleep(30 * time.Millisecond)
	leave()
	if err := <-left; !errors.Is(err, context.Canceled) {
		t.Fatalf("the one who left: %v", err)
	}
	close(hold)
	wg.Wait()
	if n := reads.Load(); n != 1 {
		t.Fatalf("the file was read %d times", n)
	}
	for _, b := range got {
		if len(b) != WaveBuckets || b[0] != 255 || b[WaveBuckets-1] != 64 {
			t.Fatalf("a shape: %d levels, %v ... %v", len(b), b[:1], b[len(b)-1:])
		}
	}
	// Kept on disk: asked again, also after a restart, nothing is read.
	if _, err := w.Of(ctx, "song-1", "/m/a.mp3", 100, 7, 200000); err != nil {
		t.Fatal(err)
	}
	if _, err := NewWavesWith(dir, levels).Of(ctx, "song-1", "/m/a.mp3", 100, 7, 200000); err != nil {
		t.Fatal(err)
	}
	if n := reads.Load(); n != 1 {
		t.Fatalf("a kept shape was read again (%d readings)", n)
	}
	// The file was replaced (another size or time): read again, and the old shape is gone.
	if _, err := w.Of(ctx, "song-1", "/m/a.mp3", 222, 9, 200000); err != nil {
		t.Fatal(err)
	}
	if n := reads.Load(); n != 2 {
		t.Fatalf("a replaced file: %d readings, want 2", n)
	}
	kept, _ := filepath.Glob(filepath.Join(dir, "song-1-*.u8"))
	if len(kept) != 1 || filepath.Base(kept[0]) != "song-1-222-9-r2.u8" {
		t.Fatalf("kept: %v", kept)
	}
	// A shape made by an earlier rule (its name says which) is not used: made again, and removed.
	older := filepath.Join(dir, "song-9-5-5-r1.u8")
	if err := os.WriteFile(older, make([]byte, WaveBuckets), 0o644); err != nil {
		t.Fatal(err)
	}
	before := reads.Load()
	if b, err := w.Of(ctx, "song-9", "/m/a.mp3", 5, 5, 200000); err != nil || b[0] != 255 {
		t.Fatalf("after a rule change: %v %v", b[:1], err)
	}
	if _, err := os.Stat(older); !os.IsNotExist(err) || reads.Load() != before+1 {
		t.Fatalf("the older rule's shape: kept (%v), readings %d", err, reads.Load()-before)
	}
	// Another song's shape is its own, and is left alone.
	if _, err := w.Of(ctx, "song-2", "/m/b.mp3", 100, 7, 200000); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(kept[0]); err != nil {
		t.Fatalf("song-1's shape went with song-2's: %v", err)
	}
	// A file that cannot be read: an error, nothing kept; asked again it is not read
	// again (see TestAFileWithNoShapeIsNotReadAgain).
	for i := 0; i < 2; i++ {
		if _, err := w.Of(ctx, "song-3", "/m/broken.mp3", 1, 1, 200000); !errors.Is(err, ErrNoWave) {
			t.Fatalf("a broken file: %v", err)
		}
	}
	if n := reads.Load(); n != 5 {
		t.Fatalf("%d readings, want 5 (the broken file once)", n)
	}
	if none, _ := filepath.Glob(filepath.Join(dir, "song-3-*")); len(none) != 0 {
		t.Fatalf("kept for a broken file: %v", none)
	}
	// A name that is no song's id never becomes a file's name.
	for _, id := range []string{"", "../x", "a/b", "a b"} {
		if _, err := w.Of(ctx, id, "/m/a.mp3", 1, 1, 1000); !errors.Is(err, ErrNoWave) {
			t.Errorf("id %q: %v", id, err)
		}
	}
}

// With the real ffmpeg: a file that is silent, then loud, then quieter has that shape.
func TestRealWaveform(t *testing.T) {
	ff := needFFmpeg(t)
	data := t.TempDir()
	safefs.Init(data)
	file := filepath.Join(data, "shape.flac")
	makeAudio(t, ff, file, "", "-filter_complex", "anullsrc=r=44100:cl=stereo:d=2[a];sine=frequency=440:duration=2,volume=0.8[b0];[b0]aformat=channel_layouts=stereo[b];sine=frequency=440:duration=2,volume=0.2[c0];[c0]aformat=channel_layouts=stereo[c];[a][b][c]concat=n=3:v=0:a=1[out]", "-map", "[out]", "-c:a", "flac")
	w := NewWaves(ff, filepath.Join(data, "cache", "music", "wave"))
	st, err := os.Stat(file)
	if err != nil {
		t.Fatal(err)
	}
	got, err := w.Of(context.Background(), "real-1", file, st.Size(), st.ModTime().Unix(), 6000)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != WaveBuckets {
		t.Fatalf("%d levels", len(got))
	}
	silent, loud, quiet := got[WaveBuckets/6], got[WaveBuckets/2], got[5*WaveBuckets/6]
	// (A stretch here is 15 ms of a 440 Hz tone: not a whole number of waves, so the
	// loud stretches differ by a hair and the loudest of them, not each, is 255.)
	if silent != 0 || loud < 245 || quiet < 58 || quiet > 70 {
		t.Fatalf("silence %d, the loud part %d, the quiet part %d (the file's quiet level: about 64)", silent, loud, quiet)
	}
	// A file that is no sound gives none.
	junk := filepath.Join(data, "junk.mp3")
	if err := os.WriteFile(junk, []byte("not sound"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := w.Of(context.Background(), "real-2", junk, 9, 1, 1000); !errors.Is(err, ErrNoWave) {
		t.Fatalf("junk: %v", err)
	}
}

// The reading's time starts when its turn has come; running out of it is not "the file
// gives nothing" (that is remembered for hours); a file longer than it says is drawn whole.
func TestWaveTimeAndLongFiles(t *testing.T) {
	old := WaveLimit
	WaveLimit = 150 * time.Millisecond
	defer func() { WaveLimit = old }()
	slow := true
	reads := 0
	w := NewWavesWith(t.TempDir(), func(ctx context.Context, path string, bucket int) ([]float64, error) {
		reads++
		if slow {
			<-ctx.Done()
			return nil, ctx.Err()
		}
		return []float64{-10, -20, -30}, nil
	})
	at := time.Now()
	w.slow.now = func() time.Time { return at }
	// Both places taken for most of the limit: the next song's own reading still has all of it.
	w.sem <- struct{}{}
	w.sem <- struct{}{}
	go func() {
		time.Sleep(100 * time.Millisecond)
		<-w.sem
	}()
	start := time.Now()
	// Out of time is "not now", not "this song has no shape".
	if _, err := w.Of(context.Background(), "s1", "/f", 1, 1, 1000); !errors.Is(err, ErrWaveBusy) {
		t.Fatalf("a reading that ran out of time: %v, want ErrWaveBusy", err)
	}
	if took := time.Since(start); took < 240*time.Millisecond {
		t.Errorf("the reading had %v in all: its own time began before its turn", took)
	}
	<-w.sem
	// It is left alone for a while (it cost its two minutes again at every look at the
	// song), and that while is not the hours of a file that gave nothing.
	slow = false
	if _, err := w.Of(context.Background(), "s1", "/f", 1, 1, 1000); !errors.Is(err, ErrWaveBusy) || reads != 1 {
		t.Errorf("the look right after a reading that ran out of time: %v, %d readings (want ErrWaveBusy, and 1)", err, reads)
	}
	at = at.Add(rememberSlowWaves + time.Minute)
	if out, err := w.Of(context.Background(), "s1", "/f", 1, 1, 1000); err != nil || len(out) != WaveBuckets || reads != 2 {
		t.Errorf("half an hour after a reading that ran out of time: %v, %d levels, %d readings", err, len(out), reads)
	}

	// A wait for a turn that never comes is "not now" too, and nothing is remembered of
	// it: the file was not read at all.
	w.sem <- struct{}{}
	w.sem <- struct{}{}
	if _, err := w.Of(context.Background(), "s2", "/g", 1, 1, 1000); !errors.Is(err, ErrWaveBusy) || reads != 2 {
		t.Errorf("no turn within the limit: %v, %d readings", err, reads)
	}
	<-w.sem
	<-w.sem
	if out, err := w.Of(context.Background(), "s2", "/g", 1, 1, 1000); err != nil || len(out) != WaveBuckets || reads != 3 {
		t.Errorf("the look after a wait that ran out: %v, %d levels, %d readings", err, len(out), reads)
	}
}

// A file far longer than it says gives more levels than were reckoned: they are brought
// together two by two as the reading goes on. The readings after that went in one each
// beside levels of two and four, and a shape made by spreading the levels evenly had its
// time bent: the loud last third of a file was drawn from a quarter of the way along.
func TestALongFilesShapeKeepsItsTime(t *testing.T) {
	var run levelRun
	total := levelRunMax * 3
	for i := 0; i < total; i++ {
		v := -40.0
		if i >= total*2/3 {
			v = -6 // the loud last third
		}
		run.add(v)
	}
	levels := run.done()
	if len(levels) >= levelRunMax || len(levels) < levelRunMax/4 {
		t.Fatalf("%d levels kept of %d readings (at most %d are)", len(levels), total, levelRunMax)
	}
	shape := shapeWave(levels, WaveBuckets)
	loudFrom := -1
	for i, v := range shape {
		if v > 200 {
			loudFrom = i
			break
		}
	}
	want := WaveBuckets * 2 / 3
	if loudFrom < want-WaveBuckets/50 || loudFrom > want+WaveBuckets/50 {
		t.Errorf("the loud last third is drawn from %d of %d along the bar, want about %d", loudFrom, WaveBuckets, want)
	}
	// A last level of fewer readings than the others is still there.
	var short levelRun
	for i := 0; i < levelRunMax+3; i++ {
		short.add(-10)
	}
	if got := short.done(); len(got) != levelRunMax/2+2 {
		t.Errorf("%d levels of %d readings, want %d (two readings each after the halving, and one of one)", len(got), levelRunMax+3, levelRunMax/2+2)
	}
}

func TestPairUp(t *testing.T) {
	inf := math.Inf(-1)
	got := pairUp([]float64{-10, -10, -20, inf, inf, inf, -5})
	if len(got) != 4 || math.Abs(got[0]+10) > 1e-9 || math.Abs(got[1]-(-23.0103)) > 1e-3 || !math.IsInf(got[2], -1) || got[3] != -5 {
		t.Errorf("pairUp: %v", got)
	}
	// A file that gives far more levels than reckoned keeps all of them, halved in turn.
	levels := make([]float64, 0)
	for i := 0; i < 64*WaveBuckets*3; i++ {
		v := -40.0
		if i >= 64*WaveBuckets*2 {
			v = -6 // the loud last third
		}
		levels = append(levels, v)
		if len(levels) >= 64*WaveBuckets {
			levels = pairUp(levels)
		}
	}
	shape := shapeWave(levels, WaveBuckets)
	if shape[len(shape)-1] < 200 || shape[0] > 100 {
		t.Errorf("the loud end of a long file is not in its shape: first %d, last %d", shape[0], shape[len(shape)-1])
	}
}
