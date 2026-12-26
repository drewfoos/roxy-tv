package api

import (
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What a remux SHOWS, measured against the file: every picture at the place where the
// player's clock (the stream's, and the zero /remux/start told it) says it is, and the
// sound with it. From the start, inside the first group of pictures (where the zero told
// was the file's, and the page's subtitles ran two frames early), and further on.
// ROXY_CONVERT_FILES measures real files (see TestAConversionShowsTheFile).
func TestARemuxShowsTheFile(t *testing.T) {
	ff := needFFmpeg(t)
	dir := t.TempDir()
	var files []string
	starts := []float64{0, 1.3, 4.4}
	if list := os.Getenv("ROXY_CONVERT_FILES"); list != "" {
		b, err := os.ReadFile(list)
		if err != nil {
			t.Fatal(err)
		}
		files = strings.Split(strings.TrimSpace(string(b)), "\n")
		starts = []float64{0, 3.3, 301.77}
	} else {
		for _, k := range filmKinds {
			switch k.name {
			case "HD that names no colours", "HEVC of 10 bits, 5.1", "a rate that changes":
				path := k.make(t, ff, dir)
				files = append(files, path)
				if k.name != "a rate that changes" {
					// The same in MP4, where a seek goes by the decoding times.
					mp4 := strings.TrimSuffix(path, ".mkv") + ", in MP4.mp4"
					if out, err := ff.Run(t.Context(), "", "-v", "error", "-y", "-i", path, "-c", "copy", mp4); err != nil {
						t.Fatalf("%v %s", err, out)
					}
					files = append(files, mp4)
				}
			}
		}
	}
	w := newConversionWorld(t, ff, "none", files)
	for i, file := range files {
		for _, start := range starts {
			for _, container := range []string{"mkv", "mp4"} {
				t.Run(fmt.Sprintf("%s/from %g as %s", filepath.Base(file), start, container), func(t *testing.T) {
					w.measureRemux(t, i, start, container)
				})
			}
		}
	}
}

func (w *conversionWorld) measureRemux(t *testing.T, i int, start float64, container string) {
	file := w.paths[i]
	if start > float64(w.srcs[i].DurationMs)/1000-3.5 {
		t.Skip("past the file's end")
	}
	zero := 0.0
	if err := os.WriteFile(w.cut, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	if start > 0 { // as the player asks
		resp, err := http.Get(fmt.Sprintf("%s/v1/sources/%s/remux/start?start=%g", w.srv.URL, w.srcs[i].ID, start))
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		var at struct {
			StartSec float64 `json:"startSec"`
		}
		if err := json.NewDecoder(resp.Body).Decode(&at); err != nil {
			t.Fatal(err)
		}
		zero = at.StartSec
	}
	// To four seconds past the point asked for.
	length := start - zero + 4
	if err := os.WriteFile(w.cut, []byte(fmt.Sprintf("-t %.3f", length)), 0o644); err != nil {
		t.Fatal(err)
	}
	resp, err := http.Get(fmt.Sprintf("%s/v1/sources/%s/remux?start=%g&container=%s", w.srv.URL, w.srcs[i].ID, start, container))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	if err != nil || resp.StatusCode != 200 || len(b) == 0 {
		t.Fatalf("the remux: %d, %d bytes, %v", resp.StatusCode, len(b), err)
	}
	out := filepath.Join(w.dir, fmt.Sprintf("remux-%d-%g.%s", i, start, container))
	if err := os.WriteFile(out, b, 0o644); err != nil {
		t.Fatal(err)
	}

	began := w.began(t, file)
	end := min(start+3.5, float64(w.srcs[i].DurationMs)/1000)
	files, sent := w.times(t, file, start+began, end+began), w.times(t, out, start-zero, end-zero)
	for n := range files {
		files[n] -= began
	}
	if len(files) == 0 || len(sent) == 0 {
		t.Fatalf("%d pictures in the file, %d in the remux", len(files), len(sent))
	}
	if d := len(files) - len(sent); d > 1 || d < -1 {
		t.Errorf("%d pictures from %.3f s to %.3f s, the file has %d", len(sent), start, end, len(files))
	}
	// (A picture at the very edge may fall on either side of it.)
	worst, first := 0.0, math.Inf(1)
	for n, f := range files {
		near := math.Inf(1)
		for _, at := range sent {
			if d := at + zero - f; math.Abs(d) < math.Abs(near) {
				near = d
			}
		}
		if n == 0 {
			first = near
		}
		if n < len(files)-1 && math.Abs(near) > math.Abs(worst) {
			worst = near
		}
	}
	report := fmt.Sprintf("zero at %.3f; %d of %d pictures, the first %+.1f ms, %.1f ms off at most", zero, len(sent), len(files), first*1000, worst*1000)
	// (An MP4 is sought in each track by itself, and copied sound may then begin up to a
	// packet before the picture does, which is the stream's zero then and not told: the
	// page's clock is that much late, 24 ms at most.)
	limit := 0.0021
	if strings.Contains(w.srcs[i].Container, "mp4") && start > 0 {
		limit = 0.024
	}
	if math.Abs(worst) > limit || math.Abs(first) > limit {
		t.Errorf("the pictures are not where the player's clock says: the first %+.1f ms, %.1f ms at most", first*1000, worst*1000)
	}
	for _, s := range w.srcs[i].Streams {
		if s.Type != model.StreamAudio {
			continue
		}
		a := w.sound(t, file, fmt.Sprintf("0:%d", s.Index), start+1, 2.4, false)
		b := w.sound(t, out, "0:a:0", start-zero+1, 2.4, true)
		lag, alike, unmoved := lagMs(a, b)
		// (A steady tone is as like itself a wave further on.)
		if alike > 0.5 && math.Abs(lag-worst*1000) > 12 && unmoved < 0.9*alike {
			t.Errorf("the sound is %+.1f ms off the picture (alike %.2f, and %.2f where it is)", lag, alike, unmoved)
		}
		report += fmt.Sprintf("; sound %+.1f ms (alike %.2f, %.2f)", lag, alike, unmoved)
		break
	}
	t.Log(report)
}
