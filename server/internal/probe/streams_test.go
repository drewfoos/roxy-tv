package probe

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
)

// probeOf runs File on a file whose ffprobe says out, and frames when it is asked for a
// stream's frames ("" for none). calls, when not nil, hears each run's arguments.
func probeOf(t *testing.T, name, out, frames string, calls *[]string) *Result {
	t.Helper()
	dir := t.TempDir()
	media := filepath.Join(dir, name)
	if err := os.WriteFile(media, []byte("not really media"), 0o644); err != nil {
		t.Fatal(err)
	}
	outFile, framesFile, argsFile := filepath.Join(dir, "out.json"), filepath.Join(dir, "frames.json"), filepath.Join(dir, "args")
	if frames == "" {
		frames = `{"frames": []}`
	}
	if err := os.WriteFile(outFile, []byte(out), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(framesFile, []byte(frames), 0o644); err != nil {
		t.Fatal(err)
	}
	script := filepath.Join(dir, "ffprobe")
	src := "#!/bin/sh\necho \"$*\" >> '" + argsFile + "'\nfor a; do if [ \"$a\" = -show_frames ]; then cat '" + framesFile + "'; exit 0; fi; done\ncat '" + outFile + "'\n"
	if err := os.WriteFile(script, []byte(src), 0o755); err != nil {
		t.Fatal(err)
	}
	res, err := File(context.Background(), &ffmpeg.FFmpeg{FFprobe: script}, media)
	if err != nil {
		t.Fatal(err)
	}
	if calls != nil {
		b, _ := os.ReadFile(argsFile)
		*calls = strings.Split(strings.TrimSpace(string(b)), "\n")
	}
	return res
}

func streamAt(t *testing.T, res *Result, index int) model.MediaStream {
	t.Helper()
	for _, st := range res.Streams {
		if st.Index == index {
			return st
		}
	}
	t.Fatalf("no stream %d in %+v", index, res.Streams)
	return model.MediaStream{}
}

// A Matroska file gives no rate for its streams in ffprobe's own field: every MKV video
// stream of the library had none, so the web guessed 8 Mbps for it and the conversion took
// a 320 kbps audio track for a small one. mkvmerge's statistics tags say it: "BPS" (older
// mkvmerge "BPS-eng"), or the bytes over the duration.
func TestMatroskaStreamRatesFromStatistics(t *testing.T) {
	const out = `{"format": {"format_name": "matroska,webm", "duration": "3322.3", "bit_rate": "1800000"},
	"streams": [
	  {"index": 0, "codec_type": "video", "codec_name": "hevc", "width": 1920, "height": 1080,
	   "tags": {"BPS": "1465290", "DURATION": "00:55:22.319000000", "NUMBER_OF_BYTES": "608520221"}},
	  {"index": 1, "codec_type": "audio", "codec_name": "eac3", "channels": 6, "bit_rate": "256000",
	   "tags": {"BPS": "250000"}},
	  {"index": 2, "codec_type": "audio", "codec_name": "opus", "channels": 2,
	   "tags": {"BPS-eng": "76731", "DURATION-eng": "00:23:40.040000000"}},
	  {"index": 3, "codec_type": "audio", "codec_name": "aac", "channels": 2,
	   "tags": {"NUMBER_OF_BYTES": "1000000", "DURATION": "00:01:40.000000000"}},
	  {"index": 4, "codec_type": "subtitle", "codec_name": "ass",
	   "tags": {"NUMBER_OF_BYTES": "265", "DURATION": "00:00:00.500000000"}}
	]}`
	res := probeOf(t, "ep.mkv", out, "", nil)
	for _, c := range []struct {
		index int
		want  int64
		why   string
	}{
		{0, 1465290, "BPS"},
		{1, 256000, "ffprobe's own rate comes first"},
		{2, 76731, "BPS-eng"},
		{3, 80000, "bytes over the duration"},
		{4, 0, "under a second says nothing of a rate"},
	} {
		if got := streamAt(t, res, c.index).Bitrate; got != c.want {
			t.Errorf("stream %d (%s): bitrate %d, want %d", c.index, c.why, got, c.want)
		}
	}

	// Figures that come to more than the whole file are another file's: a stream encoded
	// again by another program kept the statistics of the one it replaced.
	stale := strings.Replace(out, `"bit_rate": "1800000"`, `"bit_rate": "900000"`, 1)
	res = probeOf(t, "ep.mkv", stale, "", nil)
	if got := streamAt(t, res, 0).Bitrate; got != 0 {
		t.Errorf("stale statistics: video bitrate %d, want none", got)
	}
	if got := streamAt(t, res, 1).Bitrate; got != 256000 {
		t.Errorf("stale statistics: ffprobe's own rate %d was dropped with them", got)
	}
}

// An MP4 has no title tag of its own: a track's name is in its "name" tag or its handler's
// name, unless that is only the muxer's word for the kind of track.
func TestMP4TrackNames(t *testing.T) {
	const out = `{"format": {"format_name": "mov,mp4,m4a,3gp,3g2,mj2", "duration": "1300"},
	"streams": [
	  {"index": 0, "codec_type": "video", "codec_name": "hevc", "width": 1440, "height": 1080, "tags": {"handler_name": "SEPH1"}},
	  {"index": 1, "codec_type": "audio", "codec_name": "aac", "tags": {"handler_name": "Stereo AAC"}},
	  {"index": 2, "codec_type": "audio", "codec_name": "aac", "tags": {"handler_name": "SoundHandler"}},
	  {"index": 3, "codec_type": "audio", "codec_name": "aac", "tags": {"handler_name": "GPAC ISO Audio Handler"}},
	  {"index": 4, "codec_type": "audio", "codec_name": "ac3", "tags": {"name": "Surround 6.1", "handler_name": "SoundHandler"}},
	  {"index": 5, "codec_type": "audio", "codec_name": "aac", "tags": {"title": "Commentary", "handler_name": "Stereo"}},
	  {"index": 6, "codec_type": "subtitle", "codec_name": "mov_text", "tags": {"handler_name": "SDH"}},
	  {"index": 7, "codec_type": "subtitle", "codec_name": "mov_text", "tags": {"handler_name": "SubtitleHandler"}},
	  {"index": 8, "codec_type": "audio", "codec_name": "aac", "tags": {"handler_name": "Core Media Audio"}}
	]}`
	res := probeOf(t, "film.mp4", out, "", nil)
	for index, want := range map[int]string{0: "", 1: "Stereo AAC", 2: "", 3: "", 4: "Surround 6.1", 5: "Commentary", 6: "SDH", 7: "", 8: ""} {
		if got := streamAt(t, res, index).Title; got != want {
			t.Errorf("stream %d: title %q, want %q", index, got, want)
		}
	}
}

// The picture's shape as it is shown: a DVD's pixels are not square, and a phone's video
// may be turned. The phone's player box took the stored size (Avatar's 720x480 at 10:11,
// shown 15:11, boxed 3:2).
func TestDisplayShape(t *testing.T) {
	const out = `{"format": {"format_name": "matroska,webm", "duration": "1300"},
	"streams": [
	  {"index": 0, "codec_type": "video", "codec_name": "mpeg2video", "width": 720, "height": 480, "sample_aspect_ratio": "10:11"},
	  {"index": 1, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080, "sample_aspect_ratio": "1:1"},
	  {"index": 2, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080, "sample_aspect_ratio": "0:1"},
	  {"index": 3, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080,
	   "side_data_list": [{"side_data_type": "Display Matrix", "displaymatrix": "x", "rotation": -90}]},
	  {"index": 4, "codec_type": "video", "codec_name": "h264", "width": 720, "height": 480, "sample_aspect_ratio": "1000:1"},
	  {"index": 5, "codec_type": "video", "codec_name": "h264", "width": 1440, "height": 1080, "sample_aspect_ratio": "4:3"},
	  {"index": 6, "codec_type": "video", "codec_name": "h264", "width": 720, "height": 576, "sample_aspect_ratio": "64:45", "tags": {"rotate": "180"}}
	]}`
	res := probeOf(t, "a.mkv", out, "", nil)
	for index, want := range map[int][2]int{
		0: {655, 480},   // 15:11
		1: {1920, 1080}, // square
		2: {1920, 1080}, // not known
		3: {1080, 1920}, // turned a quarter
		4: {720, 480},   // not believed
		5: {1920, 1080}, // HDV
		6: {1024, 576},  // PAL 16:9, upside down
	} {
		st := streamAt(t, res, index)
		if st.DisplayWidth != want[0] || st.DisplayHeight != want[1] {
			t.Errorf("stream %d: shown %dx%d, want %dx%d", index, st.DisplayWidth, st.DisplayHeight, want[0], want[1])
		}
	}
}

// Dolby Vision with no picture underneath that a player without it shows right: profile 5,
// or a record that names no compatible base layer (but profile 7, whose base is HDR10).
func TestDolbyVisionOnly(t *testing.T) {
	dv := func(index, profile, compat int, transfer string) string {
		return `{"index": ` + strconv.Itoa(index) + `, "codec_type": "video", "codec_name": "hevc", "width": 3840, "height": 2160, "color_transfer": "` + transfer + `",
		  "side_data_list": [{"side_data_type": "DOVI configuration record", "dv_version_major": 1, "dv_profile": ` + strconv.Itoa(profile) +
			`, "dv_level": 6, "rpu_present_flag": 1, "el_present_flag": 0, "bl_present_flag": 1, "dv_bl_signal_compatibility_id": ` + strconv.Itoa(compat) + `}]}`
	}
	out := `{"format": {"format_name": "matroska,webm", "duration": "6000"}, "streams": [` +
		dv(0, 5, 0, "") + "," + dv(1, 8, 1, "smpte2084") + "," + dv(2, 8, 0, "") + "," + dv(3, 7, 6, "smpte2084") + "," + dv(4, 8, 4, "arib-std-b67") + `]}`
	res := probeOf(t, "film.mkv", out, "", nil)
	for index, want := range map[int]bool{0: true, 1: false, 2: true, 3: false, 4: false} {
		st := streamAt(t, res, index)
		if st.RangeType != model.RangeDV || st.DVOnly != want {
			t.Errorf("stream %d (profile %d): range %s, Dolby Vision only %v, want DV and %v", index, st.DVProfile, st.RangeType, st.DVOnly, want)
		}
	}
}

// HDR10+ is carried with the frames, never in the stream's side data where it used to be
// looked for: the first frame of an HDR10 stream is read for it. Not for other streams.
func TestHDR10PlusFromTheFirstFrame(t *testing.T) {
	const out = `{"format": {"format_name": "matroska,webm", "duration": "6000"},
	"streams": [
	  {"index": 0, "codec_type": "video", "codec_name": "hevc", "width": 3840, "height": 2160, "color_transfer": "smpte2084",
	   "side_data_list": [{"side_data_type": "Mastering display metadata"}]},
	  {"index": 1, "codec_type": "audio", "codec_name": "eac3"}
	]}`
	const plus = `{"frames": [{"media_type": "video", "stream_index": 0, "side_data_list": [
	  {"side_data_type": "Mastering display metadata"},
	  {"side_data_type": "HDR Dynamic Metadata SMPTE2094-40 (HDR10+)", "application version": 1}]}]}`
	var calls []string
	res := probeOf(t, "film.mkv", out, plus, &calls)
	if got := streamAt(t, res, 0).RangeType; got != model.RangeHDR10Plus {
		t.Errorf("range %s, want HDR10+", got)
	}
	if len(calls) != 2 || !strings.Contains(calls[1], "-select_streams 0") || !strings.Contains(calls[1], "-read_intervals %+#1") {
		t.Errorf("ffprobe was asked %q, want the probe and then the first frame of stream 0", calls)
	}

	// China's HDR Vivid is "HDR Dynamic Metadata" too, and not HDR10+.
	const vivid = `{"frames": [{"side_data_list": [{"side_data_type": "HDR Dynamic Metadata CUVA 005.1 2021 (Vivid)"}]}]}`
	if got := streamAt(t, probeOf(t, "film.mkv", out, vivid, nil), 0).RangeType; got != model.RangeHDR10 {
		t.Errorf("HDR Vivid: range %s, want HDR10", got)
	}

	// An SDR file is not read a second time.
	sdr := strings.Replace(out, `"color_transfer": "smpte2084"`, `"color_transfer": "bt709"`, 1)
	calls = nil
	if got := streamAt(t, probeOf(t, "film.mkv", sdr, plus, &calls), 0).RangeType; got != model.RangeSDR || len(calls) != 1 {
		t.Errorf("SDR: range %s after %d runs, want SDR after one", got, len(calls))
	}
}

// HDR said only in the bitstream: a 10-bit HEVC whose stream names no transfer (the
// container's colour record has the matrix alone) while its frames are PQ (or HLG) with
// their mastering metadata. It was taken for SDR and its conversion was not tone-mapped;
// its first frame is read and its colours are the frame's. A frame that says nothing, or
// BT.709, changes nothing, and an 8-bit stream is not read again.
func TestHDRFromTheFirstFrameWhenTheStreamSaysNothing(t *testing.T) {
	const out = `{"format": {"format_name": "matroska,webm", "duration": "6"},
	"streams": [
	  {"index": 0, "codec_type": "video", "codec_name": "hevc", "pix_fmt": "yuv420p10le", "width": 640, "height": 360, "color_space": "bt2020nc"},
	  {"index": 1, "codec_type": "audio", "codec_name": "aac"}
	]}`
	frame := func(trc, extra string) string {
		return `{"frames": [{"media_type": "video", "stream_index": 0, "color_space": "bt2020nc", "color_primaries": "bt2020", "color_transfer": "` + trc +
			`", "side_data_list": [{"side_data_type": "Mastering display metadata"}, {"side_data_type": "Content light level metadata"}` + extra + `]}]}`
	}
	var calls []string
	st := streamAt(t, probeOf(t, "film.mkv", out, frame("smpte2084", ""), &calls), 0)
	if st.RangeType != model.RangeHDR10 || st.ColorTransfer != "smpte2084" || st.ColorPrimaries != "bt2020" || st.ColorSpace != "bt2020nc" || !st.NeedsToneMapping() {
		t.Errorf("PQ in the frames: %s %q/%q/%q, want HDR10 smpte2084/bt2020/bt2020nc", st.RangeType, st.ColorTransfer, st.ColorPrimaries, st.ColorSpace)
	}
	if len(calls) != 2 || !strings.Contains(calls[1], "-select_streams 0") || !strings.Contains(calls[1], "-read_intervals %+#1") {
		t.Errorf("ffprobe was asked %q, want the probe and then the first frame of stream 0", calls)
	}
	plus := `, {"side_data_type": "HDR Dynamic Metadata SMPTE2094-40 (HDR10+)"}`
	if got := streamAt(t, probeOf(t, "film.mkv", out, frame("smpte2084", plus), nil), 0).RangeType; got != model.RangeHDR10Plus {
		t.Errorf("PQ and HDR10+ in the frames: %s, want HDR10+", got)
	}
	if got := streamAt(t, probeOf(t, "film.mkv", out, frame("arib-std-b67", ""), nil), 0).RangeType; got != model.RangeHLG {
		t.Errorf("HLG in the frames: %s, want HLG", got)
	}
	for _, trc := range []string{"bt709", "unknown", ""} {
		st := streamAt(t, probeOf(t, "film.mkv", out, frame(trc, ""), nil), 0)
		if st.RangeType != model.RangeSDR || st.ColorTransfer != "" || st.ColorPrimaries != "" {
			t.Errorf("a frame saying %q: %s %q/%q, want SDR and the stream as it was", trc, st.RangeType, st.ColorTransfer, st.ColorPrimaries)
		}
	}
	calls = nil
	eight := strings.Replace(out, "yuv420p10le", "yuv420p", 1)
	if got := streamAt(t, probeOf(t, "film.mkv", eight, frame("smpte2084", ""), &calls), 0).RangeType; got != model.RangeSDR || len(calls) != 1 {
		t.Errorf("8 bits: %s after %d runs, want SDR after one", got, len(calls))
	}
	calls = nil
	tagged := strings.Replace(out, `"color_space": "bt2020nc"`, `"color_space": "bt709", "color_transfer": "bt709"`, 1)
	if got := streamAt(t, probeOf(t, "film.mkv", tagged, frame("smpte2084", ""), &calls), 0).RangeType; got != model.RangeSDR || len(calls) != 1 {
		t.Errorf("a stream that says BT.709: %s after %d runs, want SDR after one", got, len(calls))
	}
}
