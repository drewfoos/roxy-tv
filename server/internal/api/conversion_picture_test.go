package api

import (
	"context"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
	"github.com/roxy-media/roxy/server/internal/transcode"
)

// What a conversion SHOWS, measured against the file it is made of: the picture's stored
// size and its shape as it is shown, its colours as a player reads them, its edges (what a
// hardware encoder stores beside the picture was a green line at the right of 480p on a
// phone, 2026-12-26, that nothing had ever looked at), every picture there once and at its
// own time, the first one at the point asked for, and the sound with it.
//
// Short films of the kinds a library holds are made for it. Real files too, on a machine
// that has some, with the encoder named:
//
//	ROXY_CONVERT_FILES=<a list of files, one a line> [ROXY_CONVERT_ENCODER=vaapi]
//	[ROXY_CONVERT_HEIGHTS=1080,480] [ROXY_CONVERT_AT=<seconds,...; below 0: before the end>] [ROXY_CONVERT_KEEP=<folder>]
//	go test ./internal/api -run TestAConversionShowsTheFile -v
func TestAConversionShowsTheFile(t *testing.T) {
	ff := needFFmpeg(t)
	dir := t.TempDir()
	encoder := "none"
	if e := os.Getenv("ROXY_CONVERT_ENCODER"); e != "" {
		encoder = e
	}
	var files []string
	starts, made := []float64{0, 2.51}, true
	if list := os.Getenv("ROXY_CONVERT_FILES"); list != "" {
		b, err := os.ReadFile(list)
		if err != nil {
			t.Fatal(err)
		}
		files = strings.Split(strings.TrimSpace(string(b)), "\n")
		starts, made = []float64{0, 301.77}, false
	} else {
		for _, k := range filmKinds {
			files = append(files, k.make(t, ff, dir))
		}
	}
	if at := os.Getenv("ROXY_CONVERT_AT"); at != "" {
		starts = nil
		for _, f := range strings.Split(at, ",") {
			v, err := strconv.ParseFloat(f, 64)
			if err != nil {
				t.Fatal(err)
			}
			starts = append(starts, v)
		}
	}
	heights := []int{480}
	if h := os.Getenv("ROXY_CONVERT_HEIGHTS"); h != "" {
		heights = nil
		for _, f := range strings.Split(h, ",") {
			n, err := strconv.Atoi(f)
			if err != nil {
				t.Fatal(err)
			}
			heights = append(heights, n)
		}
	}
	w := newConversionWorld(t, ff, encoder, files)
	if made {
		w.seconds = 60 // to the film's end
	}
	for i, file := range files {
		for _, height := range heights {
			for _, start := range starts {
				if made && start == 0 && i > 0 {
					continue // one film from its beginning says it
				}
				for _, web := range []bool{false, true} {
					name := fmt.Sprintf("%s/%dp from %g%s", strings.TrimSuffix(filepath.Base(file), filepath.Ext(file)), height, start, map[bool]string{true: ", a browser's", false: ""}[web])
					t.Run(name, func(t *testing.T) { w.measure(t, i, height, start, web) })
				}
			}
		}
	}
}

// filmKind is one kind of film: what makes its picture and how it is encoded.
type filmKind struct {
	name string
	size string
	rate string
	args []string // the encoder's
	tag  string   // setparams' words for its colours, "" for none
	vf   string   // more filters
	pix  string   // its pixel format, "" for yuv420p
	snd  []string // the sound's encoder, nil for stereo AAC
	by   []string // the colours the container names, over what the picture says itself
}

// make writes the film: eight seconds of colour bars with a moving box on them (every
// picture another than the one before) and noise for the sound (which lines up with itself
// at one place only).
func (k filmKind) make(t *testing.T, ff *ffmpeg.FFmpeg, dir string) string {
	t.Helper()
	path := filepath.Join(dir, k.name+".mkv")
	tag := k.tag
	if tag == "" {
		tag = "colorspace=unknown:color_primaries=unknown:color_trc=unknown"
	}
	graph := "smptehdbars=s=" + k.size + ":r=" + k.rate + "[bars];color=white:s=40x40:r=" + k.rate + "[box];[bars][box]overlay=x='mod(n*8\\,W-40)':y=H/2,"
	if k.vf != "" {
		graph += k.vf + ","
	}
	pix := k.pix
	if pix == "" {
		pix = "yuv420p"
	}
	graph += "format=" + pix
	args := []string{"-v", "error", "-y", "-f", "lavfi", "-i", graph,
		"-f", "lavfi", "-i", "anoisesrc=sample_rate=48000:seed=7:color=pink:amplitude=0.4", "-t", "8"}
	args = append(args, "-vf", "setparams="+tag) // (not in the graph: ffmpeg 5 loses it there)
	args = append(args, k.args...)
	if k.snd == nil {
		args = append(args, "-c:a", "aac", "-ac", "2")
	}
	args = append(args, k.snd...)
	args = append(args, "-fps_mode", "passthrough", "-avoid_negative_ts", "disabled", path)
	if out, err := exec.Command(ff.FFmpeg, args...).CombinedOutput(); err != nil {
		t.Fatalf("making %s: %v %s", k.name, err, out)
	}
	if k.by != nil {
		bare := path + ".bare.mkv"
		if err := os.Rename(path, bare); err != nil {
			t.Fatal(err)
		}
		args := append([]string{"-v", "error", "-y", "-i", bare, "-c", "copy", "-avoid_negative_ts", "disabled"}, k.by...)
		if out, err := exec.Command(ff.FFmpeg, append(args, path)...).CombinedOutput(); err != nil {
			t.Fatalf("making %s: %v %s", k.name, err, out)
		}
	}
	return path
}

var x264 = []string{"-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-bf", "2", "-g", "72"}

var x265 = []string{"-c:v", "libx265", "-preset", "ultrafast", "-crf", "12", "-x265-params", "log-level=error:keyint=72"}

const film = "24000/1001"

// filmKinds: the kinds of picture a library holds.
var filmKinds = []filmKind{
	{name: "HD that names its colours", size: "1920x1080", rate: film, args: x264, tag: "colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
	{name: "HD that names no colours", size: "1920x1080", rate: film, args: x264},
	// (HEVC: its decoder forgets the container's word where the picture says nothing.)
	{name: "HD whose container alone names them", size: "1280x694", rate: film, args: x265, by: []string{"-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709"}},
	{name: "720p that names its matrix alone", size: "1280x720", rate: film, args: x264, tag: "colorspace=bt709:color_primaries=unknown:color_trc=unknown"},
	{name: "a DVD that names no colours", size: "640x480", rate: "30000/1001", args: x264},
	{name: "a wide film of an odd size", size: "1438x802", rate: film, args: x264},
	{name: "HEVC of 10 bits, 5.1", size: "1920x1080", rate: film, args: x265, pix: "yuv420p10le", snd: []string{"-c:a", "ac3", "-ac", "6"}},
	// Every third picture left out, and a stretch of a second with one alone.
	{name: "a rate that changes", size: "1280x720", rate: film, args: x264, vf: `select=mod(n\,3)*not(between(n\,80\,103))`},
	{name: "a DVD of wide pixels", size: "720x480", rate: "30000/1001", args: []string{"-c:v", "mpeg2video", "-q:v", "2", "-g", "15", "-bf", "2"}, tag: "colorspace=smpte170m:color_primaries=smpte170m:color_trc=smpte170m", vf: "setsar=32/27", snd: []string{"-c:a", "ac3", "-ac", "6"}},
	{name: "a film of the full range", size: "1920x1080", rate: film, args: x264, pix: "yuvj420p", tag: "colorspace=bt709:color_primaries=bt709:color_trc=bt709:range=pc"},
	{name: "an old film by its shape", size: "1438x1080", rate: film, args: x264},
}

// playersMatrix is the matrix a player reads a picture's colours with: the one it names,
// else a guess from its size (mpv's rule; browsers and Android's decoders go by its size
// too): HD is BT.709, anything smaller BT.601.
func playersMatrix(named string, w, h int) string {
	switch named {
	case "bt709":
		return "bt709"
	case "smpte170m", "bt470bg", "fcc", "bt601":
		return "bt601"
	case "bt2020nc", "bt2020c":
		return "bt2020"
	}
	if w >= 1280 || h > 576 {
		return "bt709"
	}
	return "bt601"
}

// conversionWorld serves the conversions of some files through the real handler and the
// machine's own ffmpeg, cut after a few seconds (a real film's would run to its end).
type conversionWorld struct {
	ff    *ffmpeg.FFmpeg
	dir   string
	s     *Server
	srv   *httptest.Server
	srcs  []*model.MediaSource
	paths []string
	cut   string // a file: the words put before the output
	// seconds is how much of a conversion is made and measured.
	seconds float64
}

func newConversionWorld(t *testing.T, ff *ffmpeg.FFmpeg, encoder string, files []string) *conversionWorld {
	t.Helper()
	ctx := context.Background()
	dir := t.TempDir()
	data := filepath.Join(dir, "config")
	if err := os.MkdirAll(data, 0o755); err != nil {
		t.Fatal(err)
	}
	roots := map[string]bool{}
	for _, f := range files {
		roots[filepath.Dir(f)] = true
	}
	var list []string
	for r := range roots {
		list = append(list, r)
	}
	safefs.Init(data)
	safefs.SetMediaRoots(list)
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	st, err := store.Open(filepath.Join(data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	lib := &model.Library{Name: "Movies", Kind: model.KindMovies, Root: list[0]}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	w := &conversionWorld{ff: ff, dir: dir, paths: files, cut: filepath.Join(dir, "cut"), seconds: 4}
	for i, f := range files {
		p, err := probe.File(ctx, ff, f)
		if err != nil {
			t.Fatal(err)
		}
		id := fmt.Sprintf("film%d", i)
		src := &model.MediaSource{ID: id, ItemID: id, Container: p.Container, IsPrimary: true, DurationMs: p.DurationMs, Bitrate: p.Bitrate,
			Streams: p.Streams, Parts: []model.MediaPart{{ID: id, SourceID: id, Path: f, DurationMs: p.DurationMs}}}
		for j := range src.Streams {
			src.Streams[j].SourceID = id
		}
		if err := st.UpsertItem(ctx, &model.Item{ID: id, GUID: id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
		if err := st.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
		w.srcs = append(w.srcs, src)
	}
	// The ffmpeg the server runs: the machine's, with the output cut where w.cut says.
	wrapped := filepath.Join(dir, "ffmpeg")
	script := `#!/bin/bash
last="${!#}"
if [ "$last" = "pipe:1" ] && [ -s "` + w.cut + `" ]; then
  exec "` + ff.FFmpeg + `" "${@:1:$#-1}" $(cat "` + w.cut + `") "$last"
fi
exec "` + ff.FFmpeg + `" "$@"
`
	if err := os.WriteFile(wrapped, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	s := &Server{cfg: &config.Config{DataDir: data}, store: st, ff: &ffmpeg.FFmpeg{FFmpeg: wrapped, FFprobe: ff.FFprobe},
		transcoder: transcode.NewDetector(wrapped, encoder, "/dev/dri/renderD128"), conv: newConversions()}
	if want := os.Getenv("ROXY_CONVERT_ENCODER"); want != "" && string(s.transcoder.Encoder()) != want {
		t.Fatalf("the encoder is %s, asked for %s", s.transcoder.Encoder(), want)
	}
	s.conv.starts = newRateLimiter(1e6, 1e6) // one after the other, as no player does
	r := chi.NewRouter()
	r.Get("/v1/sources/{id}/transcode", s.transcodeStream)
	r.Get("/v1/sources/{id}/remux", s.remuxStream)
	r.Get("/v1/sources/{id}/remux/start", s.remuxStart)
	w.s, w.srv = s, httptest.NewServer(r)
	t.Cleanup(w.srv.Close)
	return w
}

func (w *conversionWorld) video(i int) model.MediaStream {
	for _, s := range w.srcs[i].Streams {
		if s.Type == model.StreamVideo {
			return s
		}
	}
	return model.MediaStream{}
}

// convert asks for a conversion as a player does and keeps the first seconds of it.
func (w *conversionWorld) convert(t *testing.T, i, height int, start float64, web bool) string {
	t.Helper()
	// The app's stream keeps the file's clock, a browser's begins at zero.
	cut, query := fmt.Sprintf("-to %.3f", start+w.seconds), "&attachments=apart"
	if web {
		cut, query = fmt.Sprintf("-t %.3f", w.seconds), "&web=1"
	}
	if err := os.WriteFile(w.cut, []byte(cut), 0o644); err != nil {
		t.Fatal(err)
	}
	rate := map[bool]int{true: 1500, false: 8000}[height <= 480]
	resp, err := http.Get(fmt.Sprintf("%s/v1/sources/%s/transcode?height=%d&bitrate=%d&start=%g%s", w.srv.URL, w.srcs[i].ID, height, rate, start, query))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	if err != nil || resp.StatusCode != 200 || len(b) == 0 {
		t.Fatalf("the conversion: %d, %d bytes, %v", resp.StatusCode, len(b), err)
	}
	dir := w.dir
	if keep := os.Getenv("ROXY_CONVERT_KEEP"); keep != "" {
		dir = keep
	}
	out := filepath.Join(dir, fmt.Sprintf("conv-%d-%d-%g-%v.mkv", i, height, start, web))
	if err := os.WriteFile(out, b, 0o644); err != nil {
		t.Fatal(err)
	}
	return out
}

// storedVideo is a video's stored picture and what the stream says of it.
type storedVideo struct {
	codedW, codedH, w, h int
	sar                  float64
	space, prim, trc     string
	colourRange          string
}

func (w *conversionWorld) stored(t *testing.T, file string) storedVideo {
	t.Helper()
	out, err := w.ff.Probe(context.Background(), "-v", "error", "-select_streams", "V:0", "-show_entries",
		"stream=width,height,coded_width,coded_height,sample_aspect_ratio,color_range,color_space,color_primaries,color_transfer", "-of", "default=nw=1", file)
	if err != nil {
		t.Fatal(err)
	}
	v := storedVideo{sar: 1}
	for _, line := range strings.Split(string(out), "\n") {
		k, val, _ := strings.Cut(strings.TrimSpace(line), "=")
		n, _ := strconv.Atoi(val)
		if val == "unknown" {
			val = ""
		}
		switch k {
		case "width":
			v.w = n
		case "height":
			v.h = n
		case "coded_width":
			v.codedW = n
		case "coded_height":
			v.codedH = n
		case "sample_aspect_ratio":
			a, b, _ := strings.Cut(val, ":")
			x, _ := strconv.ParseFloat(a, 64)
			y, _ := strconv.ParseFloat(b, 64)
			if x > 0 && y > 0 {
				v.sar = x / y
			}
		case "color_range":
			v.colourRange = val
		case "color_space":
			v.space = val
		case "color_primaries":
			v.prim = val
		case "color_transfer":
			v.trc = val
		}
	}
	return v
}

// began is where the file's own clock begins, in seconds.
func (w *conversionWorld) began(t *testing.T, file string) float64 {
	t.Helper()
	out, err := w.ff.Probe(context.Background(), "-v", "error", "-show_entries", "format=start_time", "-of", "csv=p=0", file)
	if err != nil {
		t.Fatal(err)
	}
	at, _ := strconv.ParseFloat(strings.TrimSpace(string(out)), 64)
	return at
}

// times is when each picture of [file] between from and to is shown, lowest first.
func (w *conversionWorld) times(t *testing.T, file string, from, to float64) []float64 {
	t.Helper()
	args := []string{"-v", "error", "-select_streams", "V:0", "-show_entries", "packet=pts_time"}
	args = append(args, "-read_intervals", fmt.Sprintf("%.3f%%%.3f", max(0, from-15), to+2), "-of", "csv=p=0", file)
	out, err := w.ff.Probe(context.Background(), args...)
	if err != nil {
		t.Fatal(err)
	}
	var at []float64
	for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
		v, err := strconv.ParseFloat(strings.TrimSpace(strings.SplitN(line, ",", 2)[0]), 64)
		if err != nil {
			continue // a packet with no time of its own (an MPEG-2 stream's B-frames)
		}
		if v >= from-0.0006 && v < to-0.0006 {
			at = append(at, v)
		}
	}
	sort.Float64s(at)
	return at
}

// picture is the picture shown at [at] of the file, as RGB of w x h, its colours read as a
// player reads them. whole: a conversion's few seconds, read through instead of sought.
func (w *conversionWorld) picture(t *testing.T, file string, v storedVideo, at float64, width, height int, hdr, whole bool) []byte {
	t.Helper()
	vf := fmt.Sprintf("scale=%d:%d:flags=area+accurate_rnd+full_chroma_int:in_color_matrix=%s,format=rgb24", width, height, playersMatrix(v.space, v.w, v.h))
	if hdr {
		vf = transcode.ToneMap + "," + strings.Replace(vf, "bt2020", "bt709", 1)
	}
	args := []string{"-v", "error", "-nostdin"}
	switch {
	case whole:
		// A few seconds of a stream: read from its beginning, on its own clock.
		args = append(args, "-copyts")
		vf = fmt.Sprintf("select=gte(t\\,%.4f),", at) + vf
	case at > 0:
		args = append(args, "-ss", strconv.FormatFloat(at, 'f', 4, 64))
	}
	out, err := w.ff.Run(context.Background(), "", append(args, "-i", file, "-map", "0:V:0", "-frames:v", "1", "-fps_mode", "passthrough", "-vf", vf, "-f", "rawvideo", "pipe:1")...)
	if err != nil || len(out) != width*height*3 {
		t.Fatalf("the picture at %.3f of %s: %d bytes, %v", at, filepath.Base(file), len(out), err)
	}
	return out
}

// sound is the sound of the file from [at] on, mono at 8 kHz.
func (w *conversionWorld) sound(t *testing.T, file, stream string, at, seconds float64, whole bool) []int16 {
	t.Helper()
	args, af := []string{"-v", "error", "-nostdin"}, "aresample=8000:async=1:first_pts=0"
	if whole {
		args = append(args, "-copyts")
		af = fmt.Sprintf("aresample=8000:async=1:first_pts=%d,atrim=start=%.4f:duration=%.3f", int64(at*8000)/8000*8000, at, seconds)
	} else if at > 0 {
		args = append(args, "-ss", strconv.FormatFloat(at, 'f', 4, 64))
	}
	args = append(args, "-i", file, "-map", stream, "-vn")
	if !whole {
		args = append(args, "-t", strconv.FormatFloat(seconds, 'f', 3, 64))
	}
	out, err := w.ff.Run(context.Background(), "", append(args, "-af", af, "-ac", "1", "-f", "s16le", "pipe:1")...)
	if err != nil {
		t.Fatalf("the sound at %.3f of %s: %v", at, filepath.Base(file), err)
	}
	s := make([]int16, len(out)/2)
	for i := range s {
		s[i] = int16(uint16(out[2*i]) | uint16(out[2*i+1])<<8)
	}
	return s
}

// lagMs is how much later b's sound is than a's, in milliseconds, and how alike the two are
// there (1: the same) and where they are with nothing moved.
func lagMs(a, b []int16) (lag, alike, unmoved float64) {
	const most = 1600 // 200 ms at 8 kHz
	n := min(len(a), len(b)) - 2*most
	if n < 8000 {
		return 0, 0, 0
	}
	best, at := 0.0, 0
	for lag := -most; lag <= most; lag++ {
		var ab, aa, bb float64
		for i := most; i < most+n; i += 2 {
			x, y := float64(a[i]), float64(b[i+lag])
			ab, aa, bb = ab+x*y, aa+x*x, bb+y*y
		}
		if aa == 0 || bb == 0 {
			continue
		}
		c := ab / math.Sqrt(aa*bb)
		if lag == 0 {
			unmoved = c
		}
		if c > best {
			best, at = c, lag
		}
	}
	return float64(at) / 8, best, unmoved
}

// measure makes one conversion and holds it against its file.
func (w *conversionWorld) measure(t *testing.T, i, height int, start float64, web bool) {
	file, src := w.paths[i], w.video(i)
	d := float64(w.srcs[i].DurationMs) / 1000
	if start < 0 {
		start = math.Floor((d+start)*100) / 100 // before the file's end
	}
	if start > d-lastStart {
		t.Skip("past the file's end")
	}
	out := w.convert(t, i, height, start, web)
	was, is := w.stored(t, file), w.stored(t, out)
	report := []string{fmt.Sprintf("%dx%d stored %dx%d, %s/%s/%s %s", is.w, is.h, is.codedW, is.codedH, is.space, is.prim, is.trc, is.colourRange)}

	// Its shape: as wide for its height as the file's picture is shown.
	want, got := float64(was.w)*was.sar/float64(was.h), float64(is.w)*is.sar/float64(is.h)
	if math.Abs(got/want-1) > 0.005 {
		t.Errorf("the picture is shown %.4f times as wide as high, the file's %.4f", got, want)
	}
	// (A picture the encoder is too slow for is the CPU's, of the exact size.)
	v := w.video(i)
	encoder := w.s.transcoder.EncoderFor(transcode.Request{SrcWidth: v.Width, SrcHeight: v.Height, SrcFPS: v.FPS, MaxHeight: height})
	if encoder != transcode.Software && (is.w%16 != 0 || is.h%16 != 0) {
		t.Errorf("a hardware encoder's picture is %dx%d: it stores whole blocks of 16, and a player may show the rest", is.w, is.h)
	}

	// Its pictures: every one of the file's, once, at its own time.
	end, slack := start+w.seconds, 1 // where a stream is cut, a picture more or less
	if last := float64(w.srcs[i].DurationMs)/1000 + 0.1; end > last {
		end, slack = last, 0
	}
	zero := 0.0
	if web {
		zero = start
	}
	// (The file's own clock may begin elsewhere than at zero; a player's, and a seek,
	// begin with the file.)
	began := w.began(t, file)
	files, sent := w.times(t, file, start+began, end+began), w.times(t, out, start-zero, end-zero)
	for n := range files {
		files[n] -= began
	}
	if len(files) == 0 || len(sent) == 0 {
		t.Fatalf("%d pictures in the file, %d in the conversion", len(files), len(sent))
	}
	if d := sent[0] + zero - files[0]; math.Abs(d) > 0.0021 {
		t.Errorf("the first picture is at %.3f, in the file at %.3f", sent[0]+zero, files[0])
	}
	if d := len(files) - len(sent); d > slack || d < -slack {
		t.Errorf("%d pictures from %.3f s to %.3f s, the file has %d", len(sent), start, end, len(files))
	}
	worst := 0.0
	for n := range min(len(files), len(sent)) {
		worst = max(worst, math.Abs(sent[n]+zero-files[n]))
	}
	if worst > 0.0021 {
		t.Errorf("a picture is %.1f ms off its own time", worst*1000)
	}
	report = append(report, fmt.Sprintf("%d of %d pictures, %.1f ms off at most", len(sent), len(files), worst*1000))

	// What the pictures look like, edges apart: compared at the conversion's own size, two
	// pictures of it (half way between two times, so both sides give the same one).
	const edge = 4
	for _, n := range []int{0, min(len(files), len(sent)) / 2} {
		at := files[n] - 0.004
		a := w.picture(t, file, was, at, is.w, is.h, src.NeedsToneMapping(), false)
		b := w.picture(t, out, is, sent[n]-0.004, is.w, is.h, false, true)
		whole, tint := difference(a, b, is.w, is.h, 0, is.w, 0, is.h)
		edges := map[string]float64{}
		edges["left"], _ = difference(a, b, is.w, is.h, 0, edge, 0, is.h)
		edges["right"], _ = difference(a, b, is.w, is.h, is.w-edge, is.w, 0, is.h)
		edges["top"], _ = difference(a, b, is.w, is.h, 0, is.w, 0, edge)
		edges["bottom"], _ = difference(a, b, is.w, is.h, 0, is.w, is.h-edge, is.h)
		if whole > 6 {
			t.Errorf("the picture at %.3f differs from the file's by %.1f of 255 on average", files[n], whole)
		}
		for c, v := range tint {
			if math.Abs(v) > 3 {
				t.Errorf("the picture at %.3f has %+.1f of 255 of %s against the file's", files[n], v, []string{"red", "green", "blue"}[c])
			}
		}
		for side, v := range edges {
			if v > whole+12 {
				t.Errorf("the %s edge at %.3f differs by %.1f, the whole picture by %.1f: something that is not the picture is shown there", side, files[n], v, whole)
			}
		}
		report = append(report, fmt.Sprintf("off by %.2f (r%+.2f g%+.2f b%+.2f; edges l%.1f r%.1f t%.1f b%.1f)", whole, tint[0], tint[1], tint[2], edges["left"], edges["right"], edges["top"], edges["bottom"]))
	}

	// The sound: where the picture is.
	audio := -1
	for _, s := range w.srcs[i].Streams {
		if s.Type == model.StreamAudio {
			audio = s.Index
			break
		}
	}
	if audio >= 0 {
		// Both from a second into the stream, each found by its own picture's clock.
		a := w.sound(t, file, "0:"+strconv.Itoa(audio), start+1, 2.6, false)
		b := w.sound(t, out, "0:a:0", start-zero+1, 2.6, true)
		lag, alike, unmoved := lagMs(a, b)
		// (A steady tone is as like itself a wave further on.)
		if alike > 0.5 && math.Abs(lag) > 12 && unmoved < 0.9*alike {
			t.Errorf("the sound is %+.1f ms off the picture (alike %.2f, and %.2f where it is)", lag, alike, unmoved)
		}
		report = append(report, fmt.Sprintf("sound %+.1f ms (alike %.2f, %.2f)", lag, alike, unmoved))
	}
	t.Log(strings.Join(report, "; "))
}

// difference is how far two RGB pictures of w x h are apart in the part from x0,y0 to x1,y1:
// on average, and for each colour with its sign (b's less a's).
func difference(a, b []byte, w, _, x0, x1, y0, y1 int) (float64, [3]float64) {
	var sum float64
	var tint [3]float64
	for y := y0; y < y1; y++ {
		for x := x0; x < x1; x++ {
			for c := range 3 {
				d := float64(b[(y*w+x)*3+c]) - float64(a[(y*w+x)*3+c])
				sum += math.Abs(d)
				tint[c] += d
			}
		}
	}
	n := float64((x1 - x0) * (y1 - y0))
	for c := range tint {
		tint[c] /= n
	}
	return sum / n / 3, tint
}
