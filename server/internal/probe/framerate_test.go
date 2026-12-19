package probe

import (
	"math"
	"testing"
)

const ntsc = 24000.0 / 1001

// What a file says of its rate decides its display rate when it can: the statistics
// mkvmerge writes, else the declared rate; a whole-millisecond rate with nothing to check
// it by is left to the frames' times.
func TestWholeMillisecondRatesAreSnappedByTheirStatistics(t *testing.T) {
	stats := func(frames, dur string) map[string]string {
		return map[string]string{"NUMBER_OF_FRAMES": frames, "DURATION": dur}
	}
	for _, c := range []struct {
		name     string
		s        ffStream
		matroska bool
		display  float64
		variable bool
		decided  bool
	}{
		{"42 ms with statistics at 23.976", ffStream{AvgFrameRate: "500/21", Tags: stats("34047", "00:23:40.045000000")}, true, ntsc, false, true},
		{"33 ms with statistics at 29.97", ffStream{AvgFrameRate: "1000/33", Tags: stats("42571", "00:23:40.452000000")}, true, 30000.0 / 1001, false, true},
		{"17 ms with statistics at 59.94", ffStream{AvgFrameRate: "1000/17", Tags: stats("85142", "00:23:40.452000000")}, true, 60000.0 / 1001, false, true},
		{"older mkvmerge's statistics names", ffStream{AvgFrameRate: "500/21", Tags: map[string]string{"NUMBER_OF_FRAMES-eng": "34047", "DURATION-eng": "00:23:40.045000000"}}, true, ntsc, false, true},
		{"25", ffStream{AvgFrameRate: "25/1"}, true, 25, false, true},
		{"an MP4 at 23.976", ffStream{AvgFrameRate: "24000/1001", RFrameRate: "24000/1001"}, false, ntsc, false, true},
		{"an MP4's average a hair off", ffStream{AvgFrameRate: "2877120/120000"}, false, ntsc, false, true},
		{"no average, the estimated rate", ffStream{AvgFrameRate: "0/0", RFrameRate: "24000/1001"}, true, ntsc, false, true},
		{"42 ms with no statistics: measured", ffStream{AvgFrameRate: "500/21"}, true, 0, false, false},
		{"statistics of no one rate", ffStream{AvgFrameRate: "500/21", Tags: stats("37000", "00:23:40.045000000")}, true, 0, false, false},
		{"an MP4 of 26.118: measured", ffStream{AvgFrameRate: "26118/1000", RFrameRate: "48000/1001"}, false, 0, false, false},
		{"no rate at all", ffStream{AvgFrameRate: "0/0", RFrameRate: "0/0"}, true, 0, false, true},
		{"23.976 declared, 26 over the file", ffStream{AvgFrameRate: "24000/1001", Tags: stats("37098", "00:23:40.045000000")}, true, 0, true, true},
	} {
		display, variable, decided := declaredRate(c.s, c.matroska)
		if math.Abs(display-c.display) > 1e-9 || variable != c.variable || decided != c.decided {
			t.Errorf("%s: %v %v %v, want %v %v %v", c.name, display, variable, decided, c.display, c.variable, c.decided)
		}
	}
}

// The frames' own times: a rate rounded to milliseconds (as Matroska keeps them) is the
// rate it rounds; frames cut out leave gaps that are not a rate; frames at two spacings,
// or a file whose average over its whole length is another rate, are variable.
func TestAStreamWithoutStatisticsIsMeasured(t *testing.T) {
	frames := func(n int, rate float64, from float64) []float64 {
		var out []float64
		for i := 0; i < n; i++ {
			out = append(out, from+math.Round(float64(i)/rate*1000)/1000)
		}
		return out
	}
	reordered := frames(480, ntsc, 0)
	for i := 1; i+2 < len(reordered); i += 3 { // a B-frame's place: stored after the frame it comes before
		reordered[i], reordered[i+1] = reordered[i+1], reordered[i]
	}
	gaps := frames(480, ntsc, 0)
	gaps = append(gaps[:100], gaps[103:]...) // a cut: three frames gone
	mixed := append(frames(240, ntsc, 0), frames(240, 30000.0/1001, 10.02)...)
	uneven := make([]float64, 480) // a frame a 41.84 ms, the times at 1 ms
	for i := range uneven {
		uneven[i] = math.Round(float64(i)/23.90*1000) / 1000
	}
	exact42 := make([]float64, 480)
	for i := range exact42 {
		exact42[i] = float64(i) * 0.042
	}
	for _, c := range []struct {
		name     string
		pts      []float64
		whole    float64
		display  float64
		variable bool
	}{
		{"23.976 in whole milliseconds", frames(480, ntsc, 0), 0, ntsc, false},
		{"the same, reordered", reordered, 0, ntsc, false},
		{"with a cut", gaps, 23.83, ntsc, false},
		{"two spacings", mixed, 0, 0, true},
		{"23.976 here, 26.12 over the file", frames(480, ntsc, 0), 26.118, 0, true},
		{"truly 42 ms apart", exact42, 23.8095, 23.81, false},
		{"uneven times, 23.90", uneven, 23.835, ntsc, false},
		{"24, not 23.976", frames(480, 24, 0), 0, 24, false},
		{"too few frames", frames(10, 25, 0), 0, 0, false},
	} {
		display, variable := cadenceRate(c.pts, c.whole)
		if math.Abs(display-c.display) > 1e-9 || variable != c.variable {
			t.Errorf("%s: %v %v, want %v %v", c.name, display, variable, c.display, c.variable)
		}
	}
}
