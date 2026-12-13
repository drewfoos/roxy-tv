package music

import (
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// What an audit of the music's audio processing found (2026-12-13).

// meterRun is what ffmpeg's meter prints for a song whose readings peak as given (one a
// tenth of a second, both channels alike), each reading a tenth of a second after the last.
func meterRun(peaks []float64, step float64) string {
	var b strings.Builder
	top := math.Inf(-1)
	level := func(v float64) string {
		switch {
		case math.IsInf(v, 1):
			return "inf"
		case math.IsInf(v, -1):
			return "-inf"
		}
		return fmt.Sprintf("%.1f", v)
	}
	for i, p := range peaks {
		top = math.Max(top, p)
		fmt.Fprintf(&b, "[Parsed_ebur128_0 @ 0x1] t: %g  TARGET:-23 LUFS    M: -9.0 S: -9.0     I:  -9.0 LUFS       LRA:   0.0 LU  FTPK: %5s %5s dBFS  TPK: %5s %5s dBFS\n",
			float64(i+1)*step, level(p), level(p-0.2), level(top), level(top))
	}
	fmt.Fprintf(&b, "[Parsed_ebur128_0 @ 0x1] Summary:\n\n  Integrated loudness:\n    I:          -9.0 LUFS\n    Threshold: -19.0 LUFS\n\n  True peak:\n    Peak:       %5s dBFS\n", level(top))
	return b.String()
}

// A song's peak is how far it can be turned up, and has to be turned down, not to clip.
// A damaged frame decodes to one reading far over full scale: gone by, the whole song
// (and its album) was played 5 dB under everything else.
func TestADamagedFrameIsNotTheSongsPeak(t *testing.T) {
	song := func(base float64, n int) []float64 {
		p := make([]float64, n)
		for i := range p {
			p[i] = base - float64(i%7)/10
		}
		return p
	}
	peakOf := func(peaks []float64) float64 {
		t.Helper()
		l, err := parseLoudness([]byte(meterRun(peaks, 0.1)))
		if err != nil {
			t.Fatal(err)
		}
		return l.Peak
	}
	// The file this was found on: +10.5 once, +1.6 at most otherwise.
	damaged := song(1.6, 600)
	damaged[300] = 10.5
	if got := peakOf(damaged); got != 1.6 {
		t.Errorf("one reading at +10.5 in a song that reaches +1.6: peak %.1f, want 1.6", got)
	}
	// Several damaged frames, and one that is no number at all.
	damaged[10], damaged[500], damaged[550] = 12, 8.1, math.Inf(1)
	if got := peakOf(damaged); got != 1.6 {
		t.Errorf("four damaged readings: peak %.1f, want 1.6", got)
	}
	// What is not damage keeps its peak:
	for name, c := range map[string]struct {
		peaks []float64
		want  float64
	}{
		"a loud master's overs, near what the rest reaches": {append(song(2.1, 600), 3.7), 3.7},
		"one hit that stands out, under full scale":         {append(song(-12, 600), -0.5), -0.5},
		"one hit that stands out, just over full scale":     {append(song(-8, 600), 1.5), 1.5},
		"a file over full scale throughout":                 {append(song(5, 600), 5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 5.7, 5.8, 5.9, 6), 6},
		"under a second of sound":                           {[]float64{-3, 9, -3}, 9},
		"silence":                                           {[]float64{math.Inf(-1), math.Inf(-1)}, silentLUFS},
	} {
		if got := peakOf(c.peaks); got != c.want {
			t.Errorf("%s: peak %.1f, want %.1f", name, got, c.want)
		}
	}
	// A peak that is no number throughout is a high one, not the lowest there is (it
	// read as -70: "turn it up as far as you like").
	if got := peakOf([]float64{math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1), math.Inf(1)}); got != peakCeiling {
		t.Errorf("an infinite peak throughout: %.1f, want %.1f", got, peakCeiling)
	}
}

// ROXY_METER_OUT=<files of the real ffmpeg's output, ":" between them> prints what the
// reader makes of each (a check against the server's own ffmpeg; not run otherwise).
func TestLiveMeterOutput(t *testing.T) {
	files := os.Getenv("ROXY_METER_OUT")
	if files == "" {
		t.Skip("ROXY_METER_OUT is not set")
	}
	for _, f := range strings.Split(files, ":") {
		out, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		l, err := parseLoudness(out)
		t.Logf("%s: %.1f LUFS, peak %.1f dBTP, %d ms, %d readings, %v", filepath.Base(f), l.LUFS, l.Peak, l.Milliseconds(), l.Frames, err)
	}
}
