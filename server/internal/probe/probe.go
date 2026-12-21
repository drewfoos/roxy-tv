// Package probe runs ffprobe and normalizes the result into Roxy's MediaStream model.
package probe

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
)

// Result is the normalized probe of one file.
type Result struct {
	Path        string              `json:"path"`
	Container   string              `json:"container"`
	Size        int64               `json:"size"`
	DurationMs  int64               `json:"durationMs"`
	Bitrate     int64               `json:"bitrate"`
	ModTime     time.Time           `json:"modTime"`
	Streams     []model.MediaStream `json:"streams"`
	Attachments []model.Attachment  `json:"attachments"`
	Chapters    []Chapter           `json:"chapters,omitempty"`
	Raw         json.RawMessage     `json:"-"`
	// StreamCount is how many streams ffprobe listed, the ones Roxy leaves out (data
	// streams, cover art) included: every index below it is the file's own.
	StreamCount int `json:"-"`
	// Incomplete: the file ends before its own header says (a copy cut short); it plays
	// to PlayableMs (0 not known). See cut.go.
	Incomplete bool  `json:"incomplete,omitempty"`
	PlayableMs int64 `json:"playableMs,omitempty"`
}

type Chapter struct {
	StartMs int64  `json:"startMs"`
	EndMs   int64  `json:"endMs"`
	Title   string `json:"title,omitempty"`
	// Linked: what the chapter plays is in another file (Matroska segment linking: an
	// opening or ending kept once for a whole season). StartMs and EndMs are then both
	// the place in this file where that part would play. See matroska.go.
	Linked bool `json:"linked,omitempty"`
}

// ffprobe JSON shapes (only the fields we read).
type ffprobeOut struct {
	Format struct {
		FormatName string `json:"format_name"`
		Duration   string `json:"duration"`
		Size       string `json:"size"`
		BitRate    string `json:"bit_rate"`
	} `json:"format"`
	Frames   []ffFrame  `json:"frames"`
	Streams  []ffStream `json:"streams"`
	Chapters []struct {
		ID        int64             `json:"id"`
		StartTime string            `json:"start_time"`
		EndTime   string            `json:"end_time"`
		Tags      map[string]string `json:"tags"`
	} `json:"chapters"`
}

type ffStream struct {
	Index            int               `json:"index"`
	CodecName        string            `json:"codec_name"`
	CodecType        string            `json:"codec_type"`
	Profile          string            `json:"profile"`
	Level            int               `json:"level"`
	PixFmt           string            `json:"pix_fmt"`
	Width            int               `json:"width"`
	Height           int               `json:"height"`
	SampleAspect     string            `json:"sample_aspect_ratio"`
	RFrameRate       string            `json:"r_frame_rate"`
	AvgFrameRate     string            `json:"avg_frame_rate"`
	FieldOrder       string            `json:"field_order"`
	ColorPrimaries   string            `json:"color_primaries"`
	ColorTransfer    string            `json:"color_transfer"`
	ColorSpace       string            `json:"color_space"`
	BitsPerRawSample string            `json:"bits_per_raw_sample"`
	Channels         int               `json:"channels"`
	ChannelLayout    string            `json:"channel_layout"`
	SampleRate       string            `json:"sample_rate"`
	BitRate          string            `json:"bit_rate"`
	Tags             map[string]string `json:"tags"`
	Disposition      map[string]int    `json:"disposition"`
	SideDataList     []map[string]any  `json:"side_data_list"`
}

// ffFrame is a frame ffprobe printed (-show_frames): only what is attached to it.
type ffFrame struct {
	SideDataList   []map[string]any `json:"side_data_list"`
	ColorPrimaries string           `json:"color_primaries"`
	ColorTransfer  string           `json:"color_transfer"`
	ColorSpace     string           `json:"color_space"`
}

// File probes one media file.
func File(ctx context.Context, ff *ffmpeg.FFmpeg, path string) (*Result, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	out, err := ff.Probe(ctx, "-v", "error", "-print_format", "json", "-show_format", "-show_streams", "-show_chapters", "-i", path)
	if err != nil {
		return nil, fmt.Errorf("ffprobe %s: %w", filepath.Base(path), err)
	}
	var raw ffprobeOut
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, fmt.Errorf("parsing ffprobe output for %s: %w", filepath.Base(path), err)
	}

	res := &Result{
		Path:      path,
		Container: normalizeContainer(raw.Format.FormatName, path),
		Size:      fi.Size(),
		ModTime:   fi.ModTime(),
		Raw:       json.RawMessage(out),
	}
	if d, err := strconv.ParseFloat(raw.Format.Duration, 64); err == nil {
		res.DurationMs = int64(d * 1000)
	}
	if b, err := strconv.ParseInt(raw.Format.BitRate, 10, 64); err == nil {
		res.Bitrate = b
	}
	addStreams(res, raw.Streams)
	markHDR10Plus(ctx, ff, path, res)
	displayRates(ctx, ff, path, res, raw.Streams)
	if res.Incomplete, res.PlayableMs = cutFile(ctx, ff, path, res.Container, res.DurationMs); res.Incomplete {
		slog.Warn("probe: the file ends before its own header says (a copy cut short)", "file", filepath.Base(path),
			"header_ms", res.DurationMs, "plays_ms", res.PlayableMs)
	}
	res.Chapters = chaptersOf(path, &raw)
	return res, nil
}

// Chapters reads only the chapter list of the file at path, as File gives it: for a file
// read before its chapters were kept, without probing all of it again (its streams, its
// frames, its end). ffprobe still opens the file, a few tens of milliseconds a file.
func Chapters(ctx context.Context, ff *ffmpeg.FFmpeg, path string) ([]Chapter, error) {
	out, err := ff.Probe(ctx, "-v", "error", "-print_format", "json", "-show_format", "-show_chapters", "-i", path)
	if err != nil {
		return nil, fmt.Errorf("ffprobe %s: %w", filepath.Base(path), err)
	}
	var raw ffprobeOut
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, fmt.Errorf("parsing ffprobe output for %s: %w", filepath.Base(path), err)
	}
	return chaptersOf(path, &raw), nil
}

// chaptersOf is the chapter list of the file at path from what ffprobe printed of it: a
// Matroska file's corrected by its editions (see ownChapters).
func chaptersOf(path string, raw *ffprobeOut) []Chapter {
	var chapters []Chapter
	var uids []uint64 // ffprobe's chapter id is the Matroska chapter UID, printed signed
	for _, c := range raw.Chapters {
		st, _ := strconv.ParseFloat(c.StartTime, 64)
		en, _ := strconv.ParseFloat(c.EndTime, 64)
		chapters = append(chapters, Chapter{StartMs: int64(st * 1000), EndMs: int64(en * 1000), Title: c.Tags["title"]})
		uids = append(uids, uint64(c.ID))
	}
	if strings.Contains(raw.Format.FormatName, "matroska") {
		eds, err := matroskaEditionsOfFile(path)
		if err != nil {
			// ffprobe's list stands. It is wrong only for a file with linked chapters,
			// which this could not find out.
			slog.Warn("probe: could not read the file's own chapter list", "file", filepath.Base(path), "err", err)
		}
		chapters = ownChapters(eds, chapters, uids)
	}
	return chapters
}

// addStreams fills in the file's streams and attachments from what ffprobe listed.
func addStreams(res *Result, streams []ffStream) {
	res.StreamCount = len(streams)
	var fromStatistics []int // places in res.Streams whose rate is mkvmerge's word
	for _, s := range streams {
		if s.Index+1 > res.StreamCount {
			res.StreamCount = s.Index + 1
		}
		var st model.MediaStream
		switch s.CodecType {
		case "video":
			if s.Disposition["attached_pic"] == 1 {
				continue // cover art, not a video track
			}
			st = videoStream(s)
		case "audio":
			st = audioStream(s)
		case "subtitle":
			st = subtitleStream(s)
		case "attachment":
			res.Attachments = append(res.Attachments, model.Attachment{
				Index:    s.Index,
				Filename: s.Tags["filename"],
				Mime:     s.Tags["mimetype"],
			})
			continue
		default:
			continue
		}
		if st.Bitrate == 0 {
			if b := statisticsBitrate(s.Tags); b > 0 {
				st.Bitrate = b
				fromStatistics = append(fromStatistics, len(res.Streams))
			}
		}
		res.Streams = append(res.Streams, st)
	}
	// The statistics are written once, by mkvmerge, and another program that changes the
	// file carries them over as they were: a stream encoded again keeps the rate of the
	// one it replaced. Streams that together come to more than the whole file are not
	// believed. (A file remuxed without encoding keeps its streams and their figures.)
	if len(fromStatistics) > 0 && res.Bitrate > 0 {
		var sum int64
		for _, st := range res.Streams {
			sum += st.Bitrate
		}
		if sum > res.Bitrate+res.Bitrate/10 {
			for _, i := range fromStatistics {
				res.Streams[i].Bitrate = 0
			}
		}
	}
}

// statisticsBitrate is a Matroska stream's rate in bits a second from the statistics tags
// mkvmerge writes ("BPS", older versions "BPS-eng"): the rate itself, or else the bytes
// over the duration. ffprobe gives no rate for a stream of a Matroska file of its own: a
// file's video and most of its audio had none. 0 when there is none to be had.
func statisticsBitrate(tags map[string]string) int64 {
	if b, err := strconv.ParseInt(statisticsTag(tags, "BPS"), 10, 64); err == nil && b > 0 {
		return b
	}
	bytes, err := strconv.ParseInt(statisticsTag(tags, "NUMBER_OF_BYTES"), 10, 64)
	if err != nil || bytes <= 0 {
		return 0
	}
	// Under a second (a stream of one picture) says nothing of a rate.
	secs := clockSeconds(statisticsTag(tags, "DURATION"))
	if secs < 1 {
		return 0
	}
	return int64(float64(bytes) * 8 / secs)
}

// statisticsTag is a statistics tag by its name, or by the name with the language mkvmerge
// added to it until version 26 ("BPS-eng").
func statisticsTag(tags map[string]string, name string) string {
	if v, ok := tags[name]; ok {
		return strings.TrimSpace(v)
	}
	return strings.TrimSpace(tags[name+"-eng"])
}

// clockSeconds reads a duration written as a clock, "00:55:22.319000000", in seconds; 0
// when it is not one.
func clockSeconds(v string) float64 {
	parts := strings.Split(v, ":")
	if len(parts) != 3 {
		return 0
	}
	h, err1 := strconv.Atoi(parts[0])
	m, err2 := strconv.Atoi(parts[1])
	sec, err3 := strconv.ParseFloat(parts[2], 64)
	if err1 != nil || err2 != nil || err3 != nil || h < 0 || m < 0 || sec < 0 || math.IsInf(sec, 0) || math.IsNaN(sec) {
		return 0
	}
	return float64(h)*3600 + float64(m)*60 + sec
}

// markHDR10Plus looks for HDR10+ in the first frame of each HDR10 video stream. HDR10+ is
// carried with the frames (in HEVC, in their SEI messages), so ffprobe never lists it
// among a stream's own side data, and a file of it was labelled plain HDR10. One packet
// of the stream is read and decoded. A probe that fails leaves the label as it was.
//
// A video of 10 bits or more whose stream says nothing of its transfer is read the same
// way: HDR said only in the bitstream (an encoder's colour flags the container did not
// copy: the stream "unknown", its frames PQ or HLG with their mastering metadata) was
// taken for SDR, and its conversion was not tone-mapped. Its colours are then the first
// frame's. What the frame says of anything else (BT.709, nothing) changes nothing.
func markHDR10Plus(ctx context.Context, ff *ffmpeg.FFmpeg, path string, res *Result) {
	for i := range res.Streams {
		st := &res.Streams[i]
		silent := st.Type == model.StreamVideo && st.RangeType == model.RangeSDR && st.BitDepth >= 10 && unsaidColour(st.ColorTransfer)
		if st.Type != model.StreamVideo || (st.RangeType != model.RangeHDR10 && !silent) {
			continue
		}
		out, err := ff.Probe(ctx, "-v", "error", "-print_format", "json", "-select_streams", strconv.Itoa(st.Index),
			"-read_intervals", "%+#1", "-show_frames", "-i", path)
		if err != nil {
			slog.Warn("probe: could not read the first frame for HDR10+", "file", filepath.Base(path), "stream", st.Index, "err", err)
			continue
		}
		var raw ffprobeOut
		if err := json.Unmarshal(out, &raw); err != nil {
			continue
		}
		if silent {
			hdrOfTheFrame(st, raw.Frames)
			if st.RangeType != model.RangeHDR10 {
				continue
			}
		}
		for _, f := range raw.Frames {
			if hasHDR10Plus(f.SideDataList) {
				st.RangeType = model.RangeHDR10Plus
				break
			}
		}
	}
}

// unsaidColour: a colour field ffprobe has no value for.
func unsaidColour(v string) bool {
	return v == "" || v == "unknown" || v == "unspecified" || v == "reserved"
}

// hdrOfTheFrame gives a video stream that says nothing of its transfer the HDR its first
// frame says (PQ: HDR10, HLG): the frame's transfer, and its primaries and matrix where the
// stream has none. A frame of any other transfer leaves the stream as it is.
func hdrOfTheFrame(st *model.MediaStream, frames []ffFrame) {
	for _, f := range frames {
		var rt model.RangeType
		switch f.ColorTransfer {
		case "smpte2084":
			rt = model.RangeHDR10
		case "arib-std-b67":
			rt = model.RangeHLG
		default:
			continue
		}
		st.RangeType, st.ColorTransfer = rt, f.ColorTransfer
		if unsaidColour(st.ColorPrimaries) && !unsaidColour(f.ColorPrimaries) {
			st.ColorPrimaries = f.ColorPrimaries
		}
		if unsaidColour(st.ColorSpace) && !unsaidColour(f.ColorSpace) {
			st.ColorSpace = f.ColorSpace
		}
		return
	}
}

// hasHDR10Plus: side data that holds HDR10+'s dynamic metadata (SMPTE ST 2094-40). Not
// any "HDR Dynamic Metadata": China's HDR Vivid (CUVA 005.1) is called that too.
func hasHDR10Plus(sideData []map[string]any) bool {
	for _, sd := range sideData {
		t, _ := sd["side_data_type"].(string)
		if strings.Contains(t, "2094-40") || strings.Contains(t, "HDR10+") {
			return true
		}
	}
	return false
}

// ownChapters corrects the chapters ffprobe listed for a Matroska file (uids: each one's
// chapter UID) by the file's editions: no chapter that plays another file is left as one
// of this file's own. A file without linked chapters keeps ffprobe's list as it is.
func ownChapters(eds []mkvEdition, listed []Chapter, uids []uint64) []Chapter {
	if chapters, ok := chaptersOfEditions(eds); ok {
		return chapters
	}
	linked := linkedChapterUIDs(eds) // of an edition that is not the one played
	if len(linked) == 0 {
		return listed
	}
	var own []Chapter
	for i, c := range listed {
		if !linked[uids[i]] {
			own = append(own, c)
		}
	}
	return own
}

func common(s ffStream, t model.StreamType) model.MediaStream {
	st := model.MediaStream{
		Index:             s.Index,
		Type:              t,
		Codec:             strings.ToLower(s.CodecName),
		Profile:           s.Profile,
		Level:             s.Level,
		Language:          s.Tags["language"],
		Title:             s.Tags["title"],
		IsDefault:         s.Disposition["default"] == 1,
		IsForced:          s.Disposition["forced"] == 1,
		IsHearingImpaired: s.Disposition["hearing_impaired"] == 1,
	}
	if b, err := strconv.ParseInt(s.BitRate, 10, 64); err == nil {
		st.Bitrate = b
	}
	return st
}

func videoStream(s ffStream) model.MediaStream {
	st := common(s, model.StreamVideo)
	st.PixFmt = s.PixFmt
	st.Width, st.Height = s.Width, s.Height
	st.DisplayWidth, st.DisplayHeight = displaySize(s)
	st.FPS = parseRate(s.AvgFrameRate)
	if st.FPS == 0 {
		st.FPS = parseRate(s.RFrameRate)
	}
	if s.FieldOrder != "unknown" {
		st.FieldOrder = s.FieldOrder
	}
	st.ColorPrimaries, st.ColorTransfer, st.ColorSpace = s.ColorPrimaries, s.ColorTransfer, s.ColorSpace
	st.BitDepth = bitDepth(s.PixFmt, s.BitsPerRawSample)
	st.RangeType, st.DVProfile, st.DVOnly = rangeType(s)
	return st
}

func audioStream(s ffStream) model.MediaStream {
	st := common(s, model.StreamAudio)
	st.Title = trackName(s.Tags)
	st.Channels = s.Channels
	st.ChannelLayout = s.ChannelLayout
	st.SampleRate, _ = strconv.Atoi(s.SampleRate)
	return st
}

func subtitleStream(s ffStream) model.MediaStream {
	st := common(s, model.StreamSubtitle)
	st.Title = trackName(s.Tags)
	st.IsTextFormat = model.IsTextSubtitleCodec(st.Codec)
	return st
}

// trackName is an audio or subtitle track's name: its title, or in an MP4 (which has no
// title of its own) the "name" tag or the name of its handler. A handler's name is mostly
// the name of the program that wrote the file ("SoundHandler", "GPAC ISO Audio
// Handler"), which names nothing: those are left out. The tracks of 8 in 30 sampled MP4
// files were named there ("Stereo", "Japanese"), and a subtitle "SDH".
func trackName(tags map[string]string) string {
	for _, k := range []string{"title", "name", "handler_name"} {
		if v := strings.TrimSpace(tags[k]); v != "" && (k != "handler_name" || !stockHandlerName(v)) {
			return v
		}
	}
	return ""
}

// stockHandlerName: a handler name a muxer writes on every track of its kind.
func stockHandlerName(v string) bool {
	l := strings.ToLower(v)
	switch l {
	case "soundhandler", "subtitlehandler", "videohandler", "texthandler", "hint handler", "datahandler", "timed text handler",
		"sound media handler", "video media handler", "subtitle media handler", "text media handler", "apple sound media handler",
		"apple video media handler", "apple text media handler", "mp4 sound handler", "mp4 video handler", "mp4 text handler":
		return true
	}
	for _, p := range []string{"gpac iso", "gpac ", "core media", "l-smash", "mainconcept", "usp ", "bento4", "isomedia", "lavf", "handbrake", "mp4box", "apple "} {
		if strings.HasPrefix(l, p) {
			return true
		}
	}
	return false
}

// displaySize is the picture's size as it is shown: the stored width stretched by the
// shape of the pixels (sample aspect ratio), then turned by the file's rotation. The
// shape is the file's own word: one past 4:1 either way is taken for square pixels (real
// ones are within 2:1: a DVD's 8:9 to 32:27, HDV's 4:3).
func displaySize(s ffStream) (int, int) {
	w, h := s.Width, s.Height
	if w <= 0 || h <= 0 {
		return 0, 0
	}
	if num, den, ok := aspectRatio(s.SampleAspect); ok && num != den && num*4 >= den && den*4 >= num {
		w = int(math.Round(float64(w) * float64(num) / float64(den)))
	}
	if r := rotation(s); r == 90 || r == 270 {
		w, h = h, w
	}
	return w, h
}

// aspectRatio reads "num:den" with both above zero ("0:1" is ffprobe's "not known").
func aspectRatio(v string) (num, den int64, ok bool) {
	a, b, found := strings.Cut(v, ":")
	if !found {
		return 0, 0, false
	}
	num, err1 := strconv.ParseInt(a, 10, 64)
	den, err2 := strconv.ParseInt(b, 10, 64)
	if err1 != nil || err2 != nil || num <= 0 || den <= 0 || num > 1<<20 || den > 1<<20 {
		return 0, 0, false
	}
	return num, den, true
}

// rotation is how far the picture is turned to be shown, in degrees from 0 to 359, from
// its display matrix (or the "rotate" tag older ffprobes printed).
func rotation(s ffStream) int {
	deg := 0.0
	for _, sd := range s.SideDataList {
		if t, _ := sd["side_data_type"].(string); t == "Display Matrix" {
			if r, ok := sd["rotation"].(float64); ok {
				deg = r
			}
		}
	}
	if deg == 0 {
		if r, err := strconv.ParseFloat(s.Tags["rotate"], 64); err == nil {
			deg = r
		}
	}
	if math.IsNaN(deg) || math.IsInf(deg, 0) {
		return 0
	}
	return ((int(math.Round(deg)) % 360) + 360) % 360
}

var pixDepth = regexp.MustCompile(`p(\d{2})(le|be)?$`)

func bitDepth(pixFmt, bitsPerRaw string) int {
	if m := pixDepth.FindStringSubmatch(pixFmt); m != nil {
		if n, err := strconv.Atoi(m[1]); err == nil && n >= 9 && n <= 16 {
			return n
		}
	}
	if n, err := strconv.Atoi(bitsPerRaw); err == nil && n > 0 {
		return n
	}
	if pixFmt != "" {
		return 8
	}
	return 0
}

// rangeType names the picture's dynamic range, with its Dolby Vision profile, and whether
// it is Dolby Vision alone (see model.MediaStream.DVOnly).
func rangeType(s ffStream) (model.RangeType, int, bool) {
	dv, compat := 0, -1
	for _, sd := range s.SideDataList {
		t, _ := sd["side_data_type"].(string)
		if strings.Contains(t, "DOVI configuration") {
			if p, ok := sd["dv_profile"].(float64); ok {
				dv = int(p)
			}
			if c, ok := sd["dv_bl_signal_compatibility_id"].(float64); ok {
				compat = int(c)
			}
		}
	}
	if dv > 0 {
		// Profile 5 has no picture underneath; a record naming no compatible one (0) says
		// so for the others, but profile 7, whose base is always HDR10.
		return model.RangeDV, dv, dv == 5 || (compat == 0 && dv != 7)
	}
	switch s.ColorTransfer {
	case "smpte2084":
		// HDR10+ is in the frames, not here: see markHDR10Plus.
		if hasHDR10Plus(s.SideDataList) {
			return model.RangeHDR10Plus, 0, false
		}
		return model.RangeHDR10, 0, false
	case "arib-std-b67":
		return model.RangeHLG, 0, false
	}
	if s.CodecName != "" {
		return model.RangeSDR, 0, false
	}
	return "", 0, false
}

func parseRate(r string) float64 {
	if r == "" || r == "0/0" {
		return 0
	}
	parts := strings.SplitN(r, "/", 2)
	num, err := strconv.ParseFloat(parts[0], 64)
	if err != nil {
		return 0
	}
	if len(parts) == 1 {
		return num
	}
	den, err := strconv.ParseFloat(parts[1], 64)
	if err != nil || den == 0 {
		return 0
	}
	return num / den
}

// normalizeContainer maps ffprobe's comma-separated format_name to one container token.
func normalizeContainer(formatName, path string) string {
	ext := strings.TrimPrefix(strings.ToLower(filepath.Ext(path)), ".")
	switch {
	case strings.Contains(formatName, "matroska"):
		if ext == "webm" {
			return "webm"
		}
		return "mkv"
	case strings.Contains(formatName, "mp4"):
		if ext == "m4v" || ext == "mov" {
			return ext
		}
		return "mp4"
	case strings.Contains(formatName, "avi"):
		return "avi"
	case strings.Contains(formatName, "mpegts"):
		return "ts"
	}
	if ext != "" {
		return ext
	}
	return strings.SplitN(formatName, ",", 2)[0]
}
