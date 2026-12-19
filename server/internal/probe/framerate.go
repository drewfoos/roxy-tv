package probe

import (
	"context"
	"encoding/json"
	"log/slog"
	"math"
	"path/filepath"
	"sort"
	"strconv"
	"strings"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
)

// A video's display rate: the rate a display is set to for it (the app's hint to a
// television or a phone that switches modes), worked out here once, where the file's
// own figures are, and kept with the stream (DisplayFPS, VariableRate).
//
// The rate a player reads at the start can be wrong:
//   - mkvmerge writes a track's frame duration in whole milliseconds when its source gave
//     no exact rate: 23.976 is written as 42 ms, read back as 23.810 (29.97 as 33 ms,
//     30.303; 59.94 as 17 ms, 58.824). 15 of the library's Matroska files say so: all 11
//     of Gachiakuta and One-Punch Man S02E11-12 among them. A display set to 23.81 is set
//     again seconds later, or never to the right one;
//   - a file of several rates (One Pace's Fishman Island, 23.976 and 29.97 cut together)
//     has an average of no rate at all (26.12), and no mode fits it.
// Kodi snaps a whole-millisecond rate by the file's statistics (NUMBER_OF_FRAMES over
// DURATION, when they agree within 0.02%: adf885682b, 321c3309f5) and measures the rest
// as it plays. Here: the statistics, then the declared rate, then the packets' own times
// over the first 20 seconds.

// standardRates are the rates displays are made for.
var standardRates = []float64{
	24000.0 / 1001, 24, 25, 30000.0 / 1001, 30, 48000.0 / 1001, 48, 50, 60000.0 / 1001, 60, 100, 120000.0 / 1001, 120,
}

// snapRate is the standard rate within tol (a share of it) of rate; 0 for none.
func snapRate(rate, tol float64) float64 {
	if rate <= 0 || math.IsNaN(rate) || math.IsInf(rate, 0) {
		return 0
	}
	for _, std := range standardRates {
		if math.Abs(rate-std) <= std*tol {
			return std
		}
	}
	return 0
}

// statisticsRate is a Matroska stream's frames over its duration from the statistics
// mkvmerge writes (NUMBER_OF_FRAMES, DURATION); 0 when there are none.
func statisticsRate(tags map[string]string) float64 {
	frames, err := strconv.ParseInt(statisticsTag(tags, "NUMBER_OF_FRAMES"), 10, 64)
	if err != nil || frames <= 0 {
		return 0
	}
	secs := clockSeconds(statisticsTag(tags, "DURATION"))
	if secs < 1 {
		return 0
	}
	return float64(frames) / secs
}

// declaredRate decides a video's display rate from what the file says of itself; decided
// is false when its packets are to be measured (cadenceRate): a rate that is no standard
// one. matroska: the declared rate
// is the frame duration of the track's header, not an average over the file.
func declaredRate(s ffStream, matroska bool) (display float64, variable, decided bool) {
	avg, r := parseRate(s.AvgFrameRate), parseRate(s.RFrameRate)
	stats := statisticsRate(s.Tags)
	whole := stats // the rate over the whole file, when it is known
	if whole == 0 && !matroska {
		whole = avg // an MP4's average is its frames over its length
	}
	// The statistics count every frame: one of a standard rate is the rate.
	if std := snapRate(stats, 0.0002); std > 0 {
		return std, false, true
	}
	declared := avg
	if declared == 0 {
		declared = r
	}
	if declared == 0 {
		return 0, false, true // a stream that says no rate (a picture): nothing to measure
	}
	if std := snapRate(declared, 0.0005); std > 0 {
		if whole > 0 && math.Abs(whole-std) > std*0.01 {
			return 0, true, true // a rate of one part, and another over the whole
		}
		return std, false, true
	}
	return 0, false, false
}

// cadenceRate decides a video's display rate from the times of its first frames (pts:
// presentation times in seconds, every frame up to some point, in any order) and the
// rate over the whole file (whole; 0 not known). The frames' spacing is taken where most
// of them are (a jitter of a millisecond either way, as Matroska rounds them, is kept;
// a gap where frames were cut is not); spacings of another rate among them, or a whole
// file at another rate, make it variable. Too few frames: nothing is said.
func cadenceRate(pts []float64, whole float64) (display float64, variable bool) {
	if len(pts) < 24 {
		return 0, false
	}
	sort.Float64s(pts)
	var deltas []float64
	for i := 1; i < len(pts); i++ {
		if d := pts[i] - pts[i-1]; d > 0 {
			deltas = append(deltas, d)
		}
	}
	if len(deltas) < 23 {
		return 0, false
	}
	sorted := append([]float64(nil), deltas...)
	sort.Float64s(sorted)
	median := sorted[len(sorted)/2]
	near := math.Max(0.0025, median*0.05)
	var sum float64
	kept := 0
	for _, d := range deltas {
		if math.Abs(d-median) <= near {
			sum += d
			kept++
		}
	}
	if kept*5 < len(deltas)*4 {
		return 0, true // frames at more than one spacing
	}
	rate := float64(kept) / sum
	if whole > 0 && math.Abs(whole-rate) > rate*0.01 {
		return 0, true
	}
	if std := snapRate(rate, 0.001); std > 0 {
		return std, false
	}
	// Frames whose times are not even (a re-edit's: One Pace's Whole Cake Island 36
	// measures 23.90) come at the standard rate nearest within 0.5%: a display set to it
	// shows them as well as any. (Not first: 24 and 23.976 are 0.1% apart.)
	if std := nearestRate(rate, 0.005); std > 0 {
		return std, false
	}
	return math.Round(rate*1000) / 1000, false
}

// nearestRate is the standard rate nearest to rate, when it is within tol (a share of it);
// 0 for none.
func nearestRate(rate, tol float64) float64 {
	best, off := 0.0, math.Inf(1)
	for _, std := range standardRates {
		if d := math.Abs(rate-std) / std; d <= tol && d < off {
			best, off = std, d
		}
	}
	return best
}

// cadenceSeconds is how much of a video's start is read to measure its frames' spacing.
const cadenceSeconds = 20

// displayRates fills in each video stream's display rate: by what the file says
// (declaredRate), or else by measuring the times of its first frames. A measurement that
// fails leaves the rate not known.
func displayRates(ctx context.Context, ff *ffmpeg.FFmpeg, path string, res *Result, streams []ffStream) {
	matroska := res.Container == "mkv" || res.Container == "webm"
	byIndex := map[int]ffStream{}
	for _, s := range streams {
		byIndex[s.Index] = s
	}
	for i := range res.Streams {
		st := &res.Streams[i]
		if st.Type != model.StreamVideo {
			continue
		}
		s := byIndex[st.Index]
		display, variable, decided := declaredRate(s, matroska)
		if !decided {
			pts, err := framePTS(ctx, ff, path, st.Index)
			if err != nil {
				slog.Warn("probe: could not read the first frames' times for the display rate", "file", filepath.Base(path), "stream", st.Index, "err", err)
				continue
			}
			whole := statisticsRate(s.Tags)
			if whole == 0 && !matroska {
				whole = parseRate(s.AvgFrameRate)
			}
			display, variable = cadenceRate(pts, whole)
		}
		st.DisplayFPS, st.VariableRate = display, variable
	}
}

// framePTS reads the presentation times of a video stream's frames over its first
// cadenceSeconds: every frame whose time is at most the latest decoding time read, so
// that none of the frames a reordered stream puts later is missing from the end.
func framePTS(ctx context.Context, ff *ffmpeg.FFmpeg, path string, index int) ([]float64, error) {
	out, err := ff.Probe(ctx, "-v", "error", "-print_format", "json", "-select_streams", strconv.Itoa(index),
		"-read_intervals", "%+"+strconv.Itoa(cadenceSeconds), "-show_entries", "packet=pts_time,dts_time", "-i", path)
	if err != nil {
		return nil, err
	}
	var raw struct {
		Packets []struct {
			PTS string `json:"pts_time"`
			DTS string `json:"dts_time"`
		} `json:"packets"`
	}
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, err
	}
	var pts []float64
	lastDTS := math.Inf(-1)
	for _, p := range raw.Packets {
		if v, err := strconv.ParseFloat(strings.TrimSpace(p.PTS), 64); err == nil && !math.IsNaN(v) && !math.IsInf(v, 0) {
			pts = append(pts, v)
		}
		if v, err := strconv.ParseFloat(strings.TrimSpace(p.DTS), 64); err == nil && v > lastDTS {
			lastDTS = v
		}
	}
	if !math.IsInf(lastDTS, -1) {
		kept := pts[:0]
		for _, v := range pts {
			if v <= lastDTS {
				kept = append(kept, v)
			}
		}
		pts = kept
	}
	return pts, nil
}
