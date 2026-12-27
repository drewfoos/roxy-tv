// Package transcode turns a library file into a lower-bitrate stream for Roxy's own
// players (libmpv + libass), using jellyfin-ffmpeg and whichever GPU encoder the server
// has: NVIDIA (NVENC), Intel (Quick Sync), AMD (VAAPI on Linux, AMF on Windows), or
// software x264.
//
// The output is Matroska streamed over HTTP, not HLS: video is re-encoded to H.264 and
// audio to AAC, while every subtitle track, font attachment and chapter is copied as-is
// (the fonts left out for a player that has them apart: Request.FontsApart).
// The player therefore keeps rendering ASS with libass, keeps dub/sub switching and
// skip markers, exactly as in direct play. Timestamps keep the file's own clock
// (-copyts, from zero at the file's start as players show it), so a stream started
// mid-file still lines up with subtitles and segments.
// A seek beyond what the player has buffered restarts the stream at the new position.
// HLS (for browsers and Cast) is a later addition beside this, not a replacement.
package transcode

import (
	"context"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
)

// Encoder is one way to encode H.264.
type Encoder string

const (
	NVENC    Encoder = "nvenc"
	QSV      Encoder = "qsv"
	VAAPI    Encoder = "vaapi"
	AMF      Encoder = "amf"
	Software Encoder = "software"
)

// Request is what the player asked for.
type Request struct {
	Path      string
	StartSec  float64
	MaxHeight int // 0 = keep; else the quality asked for by its height (720, 1080, 1440...): see OutputSize
	BitrateK  int // video kbps
	// Light: the stream is for a slow or a metered connection, and its rate is a small one
	// for its size (1080p at 2 Mb/s). x264 makes it where this server's CPU is quick enough
	// (see EncoderFor): it spends what the picture needs, where a graphics card's encoder
	// fills the rate it is given and looks worse at these.
	Light     bool
	SrcWidth  int
	SrcHeight int
	SrcFPS    float64 // 0 = not known
	SrcHDR    bool
	// What the source's video is, for the most a conversion of it is given (videoKbps):
	// its codec, bit depth and rate in kb/s (the video's own, else the whole file's; 0 =
	// not known).
	SrcCodec    string
	SrcBitDepth int
	SrcKbps     int
	// SrcProfile and SrcPixFmt are the video's profile and pixel format as ffprobe names
	// them: a picture of a profile no hardware decoder is made for is decoded on the CPU
	// (see gpuDecodes).
	SrcProfile  string
	SrcPixFmt   string
	Container   string // source container, for the subtitle codec choice
	VAAPIDevice string
	// SrcInterlaced: the source's field order says it is interlaced (deinterlaced first).
	SrcInterlaced bool
	// SrcColors are the source's colours as players show them (model.MediaStream.ShownColors),
	// which the conversion names: a source that names none is taken by its size, and the
	// conversion, of another size, for another. Empty: not known, and left as it is.
	SrcColors model.Colors
	// Audio lists the file's embedded audio tracks in order (what `-map 0:a` picks up).
	Audio []AudioTrack
	// Subtitles lists the codecs of the file's embedded subtitle tracks in order (what
	// `-map 0:s` picks up). Empty: the choice falls back to the container.
	Subtitles []string
	// Web: for a browser, which cannot switch audio tracks or decode AC3 / E-AC3 / DTS /
	// TrueHD: carry one audio track (WebAudio, by its stream index) as AAC unless it is
	// already a codec browsers decode, leave subtitles and fonts out (the page draws
	// them from the API), and restart timestamps at zero at StartSec (the player adds
	// the offset back) instead of keeping the file's clock.
	Web      bool
	WebAudio *WebAudioTrack
	// FontsApart (Roxy's own players): the player has the file's fonts already, from
	// /v1/sources/{id}/fonts as for a file played as it is (the stream's attachments=apart),
	// so the conversion carries no attachments. Matroska puts them ahead of the first
	// picture, and a conversion is begun again at every far seek, reconnect and change of
	// quality: 44 MB of fonts before the first picture of an episode took 25.5 s on a
	// 15 Mb/s link and 123.5 s at 3 Mb/s, against 1.6 s without them (2026-12-20 audit, N1).
	// A player that does not ask gets every attachment, as before.
	FontsApart bool
	// MP4 (with Web): fragmented MP4 instead of Matroska, for Firefox and Safari (see
	// RemuxRequest.MP4). Audio is copied into it only when every browser plays it from
	// MP4; the rest becomes AAC.
	MP4 bool
}

// WebAudioTrack names the one audio track a web stream carries.
type WebAudioTrack struct {
	Index    int // ffprobe stream index
	Codec    string
	Channels int
}

// AudioTrack is what the per-track audio choice needs to know.
type AudioTrack struct {
	Codec    string
	Channels int
	Bitrate  int64 // bits/s; 0 when the container does not say (common in MKV)
}

// lowQuality: the 480p-class presets, meant for slow connections.
func (r Request) lowQuality() bool {
	return (r.MaxHeight > 0 && r.MaxHeight <= 480) || (r.BitrateK > 0 && r.BitrateK < 2500)
}

// videoKbps is the video's bitrate: the one asked for, held under what the source can
// use. A real-time H.264 encode of an already compressed picture needs more than the
// source's own rate, so the ceiling gives room on top of it: 2.5 times a source of 2 Mb/s
// or less and twice one of 3 Mb/s or less; up to half as much again for a source of more
// than 8 bits (made 8-bit here); then 1/0.6 for HEVC and VP9 and twice for AV1 (more
// efficient codecs than H.264), at least 4, 3, 2.5 and 2 times at 0.5, 1, 2 and 3 Mb/s,
// none past 30 Mb/s. (Jellyfin's rule, from its testing; it is generous: a 1.2 Mb/s
// 10-bit HEVC episode keeps 7.5 Mb/s of 8.) The web asked for a class's whole rate (8000
// kb/s at 1080p) whatever the file, and VAAPI, whose VBR aims at its target, sent 8 Mb/s
// of a 2 Mb/s H.264 encode. A source of unknown rate gets the rate asked for. The 480p
// class counts its sound inside the rate (audioKbps).
func (r Request) videoKbps() int {
	asked := r.BitrateK
	if asked <= 0 {
		asked = 8000
	}
	video := asked
	if c := r.sourceCeiling(); c > 0 {
		video = min(video, c)
	}
	if r.lowQuality() {
		// The 480p class's rate is the whole stream's: the sound comes out of it, the
		// video keeping half at least (see audioKbps).
		video = min(video, max(asked-r.audioKbps(), asked/2))
	}
	return video
}

// sourceCeiling is the most the source's video can use, in kb/s (see videoKbps); 0 when
// its rate is not known.
func (r Request) sourceCeiling() int {
	if r.SrcKbps <= 0 {
		return 0
	}
	src := float64(r.SrcKbps)
	room := src
	switch {
	case src <= 2000:
		room = src * 2.5
	case src <= 3000:
		room = src * 2
	}
	if r.SrcBitDepth > 8 {
		switch {
		case src <= 4000:
			room *= 1.5
		case src <= 8000:
			room *= 1.2
		case src <= 12000:
			room *= 1.1
		default:
			room *= 1.05
		}
	}
	codec := 1.0
	switch strings.ToLower(r.SrcCodec) {
	case "hevc", "h265", "vp9":
		codec = 1 / 0.6
	case "av1":
		codec = 2
	}
	switch {
	case room <= 500:
		codec = max(codec, 4)
	case room <= 1000:
		codec = max(codec, 3)
	case room <= 2000:
		codec = max(codec, 2.5)
	case room <= 3000:
		codec = max(codec, 2)
	case room >= 30000:
		codec = 1
	}
	return int(room * codec)
}

// audioKbps is what the sound of a 480p-class stream takes, in kb/s: each track as it is
// sent (a copied one at its rate, 128 when the file does not say; a converted one at
// 128), a browser's one track at 160, 160 when the tracks are not known. The 480p class
// is for slow connections: its rate was the video's alone, with every audio track on top
// (all of them, so the app switches dub and sub at once), and "1500 kb/s" of a
// dual-audio episode sent 1756.
func (r Request) audioKbps() int {
	if r.Web || len(r.Audio) == 0 {
		return 160
	}
	total := 0
	for _, a := range r.Audio {
		if r.copiesAudio(a) && a.Bitrate > 0 {
			total += int(a.Bitrate / 1000)
		} else {
			total += 128
		}
	}
	return total
}

// audioArgs decides each audio track on its own; every track stays in the stream so the
// dub/sub switch remains instant.
//   - Normal qualities: tracks that are already compact and that every player decodes
//     (AAC, AC3, E-AC3, Opus, MP3; at most 640 kb/s) are copied untouched, which also
//     keeps them for soundbar passthrough. Heavy ones (FLAC, TrueHD, DTS, PCM) become
//     AAC, 5.1 at 384 kb/s or stereo at 160 kb/s, so surround survives.
//   - Low qualities: stereo AAC at 128 kb/s (a small stereo AAC/Opus track is copied).
func audioArgs(r Request) []string {
	if len(r.Audio) == 0 {
		return []string{"-c:a", "aac", "-ac", "2", "-b:a", "160k"}
	}
	var args []string
	for i, a := range r.Audio {
		n := strconv.Itoa(i)
		if r.lowQuality() {
			if r.copiesAudio(a) {
				args = append(args, "-c:a:"+n, "copy")
				continue
			}
			args = append(args, "-c:a:"+n, "aac")
			if a.Channels > 2 {
				args = append(args, "-filter:a:"+n, stereoDownmix)
			}
			args = append(args, "-ac:a:"+n, "2", "-b:a:"+n, "128k")
			continue
		}
		switch {
		case r.copiesAudio(a):
			args = append(args, "-c:a:"+n, "copy")
		case a.Channels > 6:
			args = append(args, "-c:a:"+n, "aac", "-filter:a:"+n, surroundFold, "-ac:a:"+n, "6", "-b:a:"+n, "384k")
		case a.Channels > 2:
			args = append(args, "-c:a:"+n, "aac", "-ac:a:"+n, "6", "-b:a:"+n, "384k")
		default:
			args = append(args, "-c:a:"+n, "aac", "-ac:a:"+n, "2", "-b:a:"+n, "160k")
		}
	}
	return args
}

// stereoDownmix is what a surround track made stereo goes through: the standard downmix
// (each side its front, the centre and the surround at -3 dB, no LFE), which ffmpeg sums
// in floating point and does not lower, then a limiter at -1 dBFS. Measured over 300 s of
// five films and episodes against the stereo mix of the same programme, the downmix came
// out as loud or louder (-0.5 to +5.6 LU: it needs no boost), and its peaks went up to
// +4.5 dBFS true peak, which the player's output clips; the limiter held them at -0.8
// with the loudness unchanged. (The limiter's delay is taken back: latency.)
const stereoDownmix = "aformat=channel_layouts=stereo,alimiter=limit=0.891251:level=false:latency=true"

// surroundFold is what a track of more than six channels (7.1) made 5.1 goes through: the
// fold, which sums each back channel into its side, then the same limiter. A 7.1 tone at
// -1 dBFS in the back and side channels came out of the fold at +4.1 dBFS (ffmpeg 5.1;
// +3.6 in the image's), which an integer output and the AC-3 encoder clip; with the
// limiter, -0.3 after the AAC encoder.
const surroundFold = "aformat=channel_layouts=5.1,alimiter=limit=0.891251:level=false:latency=true"

// copiesAudio: whether a track of the file goes out untouched (the rules above).
func (r Request) copiesAudio(a AudioTrack) bool {
	codec := strings.ToLower(a.Codec)
	if r.lowQuality() {
		return (codec == "aac" || codec == "opus") && a.Channels > 0 && a.Channels <= 2 && (a.Bitrate == 0 || a.Bitrate <= 160_000)
	}
	small := a.Bitrate == 0 || a.Bitrate <= 640_000
	return small && (codec == "aac" || codec == "ac3" || codec == "eac3" || codec == "opus" || codec == "mp3")
}

// CopiesAudio reports whether a transcode at this height and bitrate sends an audio track
// as it is in the file ("Now playing" says which tracks are converted). web: a browser's
// stream, which keeps only what browsers decode.
func CopiesAudio(maxHeight, bitrateK int, web bool, a AudioTrack) bool {
	if web {
		return BrowserAudio(a.Codec)
	}
	return Request{MaxHeight: maxHeight, BitrateK: bitrateK}.copiesAudio(a)
}

// Auto lets the server pick the first encoder that works.
const Auto = "auto"

// Candidates are the hardware encoders this OS can have, in the order Auto tries them.
func Candidates() []Encoder {
	if runtime.GOOS != "linux" {
		return []Encoder{NVENC, QSV, AMF}
	}
	return []Encoder{NVENC, QSV, VAAPI, AMF}
}

// Label is how settings screens name an encoder.
func (e Encoder) Label() string {
	switch e {
	case NVENC:
		return "NVIDIA NVENC"
	case QSV:
		return "Intel Quick Sync"
	case VAAPI:
		return "VAAPI (AMD / Intel on Linux)"
	case AMF:
		return "AMD AMF"
	}
	return "Software (CPU)"
}

// NormalizeChoice maps a setting or env value to auto | nvenc | qsv | vaapi | amf | software,
// or "" when it names nothing this OS can use.
func NormalizeChoice(v string) string {
	v = strings.ToLower(strings.TrimSpace(v))
	switch v {
	case "", Auto:
		return Auto
	case "none", "software", "cpu", "x264", "libx264":
		return string(Software)
	}
	for _, e := range Candidates() {
		if v == string(e) {
			return v
		}
	}
	return ""
}

// OutputSize is the picture a request is converted to: the quality asked for is a class
// named by its height ("1440p"), which means fitting inside that height AND the width a
// 16:9 picture of that height has (2560 x 1440), never larger than the file. A film wider
// than 16:9 used to be scaled by height alone: "1440p" of a 3840 x 1604 film came out
// 3448 x 1440 (still "4K" by its width, and more than a small GPU encodes in real time),
// "720p" of a 1920 x 802 one 1724 x 720. Both sides are even; the fitted ones are the
// nearest even numbers, so a picture a hair wider than 16:9 (1915 x 1077) still gets the
// full 1280 x 720, and the width is the one ffmpeg's scale=-2:h works out. Width 0: left
// to ffmpeg (the source's width is not known).
func OutputSize(srcW, srcH, maxHeight int) (w, h int) {
	h = maxHeight
	if srcH > 0 && (h <= 0 || h > srcH) {
		h = srcH
	}
	if h <= 0 {
		return 0, 0
	}
	h -= h % 2
	if srcW <= 0 || srcH <= 0 {
		return 0, h
	}
	if boxW := maxHeight * 16 / 9; maxHeight > 0 && srcW*h > boxW*srcH {
		if fit := nearestEven(boxW, srcH, srcW); fit < h {
			h = fit
		}
	}
	if h < 2 {
		h = 2
	}
	return nearestEven(h, srcW, srcH), h
}

// encoderBlock is the side of the squares H.264 stores a picture in. A picture that is not
// a whole number of them is stored with rows or columns that are not part of it, marked to
// be cut off when it is shown.
const encoderBlock = 16

// EncodedSize is the picture [e] makes of a request: OutputSize's, and for a hardware
// encoder each side as the nearest whole number of blocks ("480p" of a 16:9 file is
// 848 x 480 and not 854 x 480, 1080p is 1088 lines), with the shape of the pixels saying
// what the picture's shape is (ffmpeg's scale filter works that out: 160:159 for 848 x 480),
// so it is shown as it was. What a hardware encoder stores beside the picture is whatever
// the graphics memory held: VAAPI on an RX 550 stores zeros, which is GREEN. A player that
// does not cut it off shows a green line there: 2026-12-26, a Galaxy S25 Ultra's own H.264
// decoder, ten columns at the right of 480p. x264 repeats the picture's edge, which nobody
// sees, so its pictures keep their exact size. (Rows added to a 1080p file kept at its size:
// 1088 lines instead of 1080 cost 0.0005-0.0007 of SSIM at 8 Mb/s, measured on anime.)
func EncodedSize(e Encoder, srcW, srcH, maxHeight int) (w, h int) {
	w, h = OutputSize(srcW, srcH, maxHeight)
	if e == Software {
		return w, h
	}
	return wholeBlocks(w), wholeBlocks(h)
}

// wholeBlocks is n as the nearest number of whole blocks, at least one; 0 (not known) stays 0.
func wholeBlocks(n int) int {
	if n <= 0 {
		return 0
	}
	return max(1, (n+encoderBlock/2)/encoderBlock) * encoderBlock
}

// scaleTo is the filter that makes the picture [height] lines high for [e] (0: as high as it
// is), as EncodedSize says. The width is worked out by ffmpeg from the frames it gets, which
// a phone's film held upright turns: from the height asked for, before that was rounded.
func scaleTo(e Encoder, height int) string {
	height -= height % 2
	switch {
	case e == Software && height <= 0:
		return ""
	case e == Software:
		return fmt.Sprintf("scale=-2:%d", height)
	case height <= 0:
		return fmt.Sprintf("scale=w=round(iw/%[1]d)*%[1]d:h=round(ih/%[1]d)*%[1]d", encoderBlock)
	}
	return fmt.Sprintf("scale=w=round(%[2]d*iw/ih/%[1]d)*%[1]d:h=%[3]d", encoderBlock, height, wholeBlocks(height))
}

// nearestEven is a*b/c as the nearest even number.
func nearestEven(a, b, c int) int {
	return int((int64(a)*int64(b)+int64(c))/(2*int64(c))) * 2
}

// Detector picks the encoder transcodes use and can be told to pick again when the
// admin changes the setting. Test results are cached, but not for good: a GPU can go
// while the server runs (see Failed), and may come back.
type Detector struct {
	ffmpeg string
	device string

	mu       sync.Mutex
	want     string // auto | nvenc | qsv | vaapi | amf | software
	decided  bool
	chosen   Encoder
	tonemapx bool
	tested   map[Encoder]bool
	measures bool // time the encoders once one is chosen (NewDetector: on)
	// How many pixels a second the chosen hardware encoder and the software one get
	// through on this server, measured once in the background (see measure); 0 = not
	// known. gen counts choices, so a measurement of an encoder since replaced is dropped.
	hwRate, swRate float64
	gen            int
	// A hardware encoder that stopped working while the server ran (see Failed): which,
	// when it was last found not to work, and whether it is being tried again right now.
	lost      Encoder
	lostAt    time.Time
	retrying  bool
	rechecked time.Time // the last test run on the word of a failed conversion
	// Hardware encoders asked for (Auto's candidates, or the one named) of which none
	// passed its test when the choice was made: the server runs on the CPU, and they are
	// tried again every lostRetry as a lost one is (a GPU whose driver was not loaded yet
	// at start, a container started before its device). missingGen counts such lists, so a
	// test of one since replaced is dropped.
	missing    []Encoder
	missingAt  time.Time
	missingGen int
	// Files a hardware encoder stood still over, by path (see StuckOn).
	stuck map[string]stuck

	// Hardware encoders that work outside the fence around ffmpeg and not inside it (see
	// test). A lock of its own: test runs with and without mu held.
	fenceMu     sync.Mutex
	fenceBlocks map[Encoder]bool

	// vaapiNoVBR: the VAAPI driver found by the encoder's test is Intel's old i965, whose
	// VBR is known to give pixelated pictures; there the driver keeps its own choice.
	vaapiNoVBR atomic.Bool
}

// BlockedByFence lists the hardware encoders this machine has that work, but not inside
// the fence around ffmpeg. They are not used: the fence stays, and the admin's page and
// the log say which they are, so that "no hardware encoding" is never a guess between a
// GPU that is not there and a fence that keeps it out.
func (d *Detector) BlockedByFence() []Encoder {
	d.fenceMu.Lock()
	defer d.fenceMu.Unlock()
	var out []Encoder
	for _, e := range Candidates() {
		if d.fenceBlocks[e] {
			out = append(out, e)
		}
	}
	return out
}

// failedRecheck: on the word of failed conversions, a hardware encoder's test is run again
// at most this often (a file it cannot take fails every time it is opened).
var failedRecheck = 30 * time.Second

// lostRetry: a hardware encoder that stopped working is tried again this often, so one
// that returns (a device reset, a driver loaded again) is used again without a restart.
var lostRetry = 10 * time.Minute

// Failed is told that a conversion with encoder e ended in an ffmpeg error. A hardware
// encoder that passed its test at start can stop working while the server runs: a GPU
// the kernel failed to power down in the middle of an encode stays unusable until it is
// reset. Every conversion then failed the moment it began, and players asked again
// without end. The encoder's test is run again, and when it no longer passes the choice
// is made again without it. The answer is the encoder to use now.
func (d *Detector) Failed(e Encoder) Encoder {
	d.mu.Lock()
	if !d.decided {
		d.decide()
	}
	if e == Software || e != d.chosen || time.Since(d.rechecked) < failedRecheck {
		defer d.mu.Unlock()
		return d.chosen
	}
	d.rechecked = time.Now()
	d.mu.Unlock()
	ok := d.test(e) // not under the lock: conversions that start meanwhile do not wait for it
	d.mu.Lock()
	defer d.mu.Unlock()
	if ok || e != d.chosen {
		return d.chosen // the encoder is fine: it was that file, or that moment
	}
	slog.Warn("transcode: the hardware encoder stopped working; it is tried again every "+lostRetry.String(), "encoder", e)
	d.tested[e] = false
	d.lost, d.lostAt = e, time.Now()
	d.decide()
	return d.chosen
}

// retryLost runs with mu held: once lostRetry has passed, the encoder that stopped working
// is tested again in the background, and chosen again when it passes; so are the ones
// that did not work when the choice was made (retryMissing).
func (d *Detector) retryLost() {
	if d.lost == "" {
		d.retryMissing()
		return
	}
	if d.retrying || time.Since(d.lostAt) < lostRetry {
		return
	}
	d.retrying = true
	e := d.lost
	safe.Go("transcode: encoder retry", func() {
		ok := false // a test that panics is a test that failed
		_ = safe.Do("transcode: encoder test", e, func() { ok = d.test(e) })
		d.mu.Lock()
		defer d.mu.Unlock()
		d.retrying = false
		if d.lost != e {
			return
		}
		d.tested[e] = ok
		if !ok {
			d.lostAt = time.Now()
			return
		}
		slog.Info("transcode: the hardware encoder works again", "encoder", e)
		d.lost = ""
		d.decide()
	})
}

// retryMissing runs with mu held: once lostRetry has passed since the hardware encoders
// asked for were last found not to work, they are tested again in the background, in
// their order, and the first that passes is chosen. One whose device is not there is
// not tested (nothing to find: a machine with no GPU runs no tests for nothing), nor one
// the fence keeps out (it says so loudly at every test; see BlockedByFence). A GPU that
// failed its test at start was never tried again: the server ran on the CPU until it
// was restarted by hand.
func (d *Detector) retryMissing() {
	if len(d.missing) == 0 || d.retrying || time.Since(d.missingAt) < lostRetry {
		return
	}
	d.retrying = true
	list, gen := append([]Encoder(nil), d.missing...), d.missingGen
	safe.Go("transcode: encoder retry", func() {
		found := Encoder("")
		for _, e := range list {
			if !d.deviceThere(e) || d.fenceBlocked(e) {
				continue
			}
			ok := false
			_ = safe.Do("transcode: encoder test", e, func() { ok = d.test(e) })
			if ok {
				found = e
				break
			}
		}
		d.mu.Lock()
		defer d.mu.Unlock()
		d.retrying = false
		if gen != d.missingGen {
			return // the choice was made again meanwhile
		}
		if found == "" {
			d.missingAt = time.Now()
			return
		}
		slog.Info("transcode: a hardware encoder that did not work before works now", "encoder", found)
		d.tested[found] = true // (the others keep their answers: the choice runs no test under the lock)
		d.decide()
	})
}

// deviceThere says whether the device a hardware encoder is driven through exists, where
// that can be known (Linux): NVIDIA's for NVENC, the VAAPI device named for VAAPI, a
// render node for the others. Elsewhere it is always taken to be there.
func (d *Detector) deviceThere(e Encoder) bool {
	if runtime.GOOS != "linux" {
		return true
	}
	some := func(pattern string) bool {
		found, _ := filepath.Glob(pattern)
		return len(found) > 0
	}
	switch e {
	case NVENC:
		return some("/dev/nvidia*")
	case VAAPI:
		_, err := os.Stat(d.device)
		return err == nil
	default:
		return some(renderNodes)
	}
}

// renderNodes are the GPUs' render nodes (a variable for tests).
var renderNodes = "/dev/dri/renderD*"

func (d *Detector) fenceBlocked(e Encoder) bool {
	d.fenceMu.Lock()
	defer d.fenceMu.Unlock()
	return d.fenceBlocks[e]
}

// hwMaxSide: no picture with more lines or columns than this is asked of a hardware
// encoder (an 8K file kept at its size): it is beyond the H.264 encoders of GPUs, and went
// to the CPU only after the GPU failed (which cost the GPU a test too).
const hwMaxSide = 4096

// hwHeadroom: a hardware encoder is used for a conversion it can make at least this many
// times faster than the video plays; a seek, a second viewer or a busy scene need the rest.
const hwHeadroom = 1.5

// swRealContent: the software encoder on real pictures against the test pattern it is
// measured with (measured on a 4K film: 0.37).
const swRealContent = 0.4

// swLightContent is the same for a light stream, whose small rate leaves x264 less to write
// (measured on 1080p episodes at 2 Mb/s: 0.65-0.71).
const swLightContent = 0.65

// lightHeadroom: a light stream is the software encoder's when it can make it at least this
// many times faster than it plays. Twice hwHeadroom: one device may have two conversions
// under way (a seek asks for the next before the last has ended), and both are the CPU's.
const lightHeadroom = 2 * hwHeadroom

// stuck is a hardware encoder that stood still over a file, and when.
type stuck struct {
	encoder Encoder
	at      time.Time
}

// stuckMost is how many files StuckOn remembers (past it, it begins again) and stuckFor
// how long: what was taken for the encoder can have been a disk that stood still.
const (
	stuckMost = 1000
	stuckFor  = 12 * time.Hour
)

// StuckOn is told that encoder e stood still over the file at path.
// The CPU converts that file for the time being: an encoder that works can stand still
// over one file (a driver that never came to the end of that stream's header), its test
// passes, and every seek and every try again of a player met the same silence.
func (d *Detector) StuckOn(e Encoder, path string) {
	if e == Software {
		return
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.stuck == nil || len(d.stuck) >= stuckMost {
		d.stuck = map[string]stuck{}
	}
	d.stuck[path] = stuck{encoder: e, at: time.Now()}
}

// EncoderFor is the encoder for one request: the chosen hardware encoder when it can make
// that picture comfortably faster than it plays, else the software encoder if that is the
// quicker of the two here. A light stream (Request.Light) is the software encoder's wherever
// that one is quick enough by itself (lightHeadroom), whatever the graphics card can do, or
// is the quicker of the two at it. (The speeds are timed at start, on a machine that may be
// busy then: this server's CPU was found anywhere between 170 and 650 in one week.)
// Small GPUs are the reason: an RX 550 encodes about 90 million
// pixels a second, which is 1080p at 43 frames a second but a 1440p-class picture of a
// 24 fps film at only 1.2 times its speed, where sixteen CPU cores do 3.2 times. Until the
// speeds are measured, and when they cannot be, the chosen encoder is used as before.
func (d *Detector) EncoderFor(r Request) Encoder {
	e := d.Encoder()
	if e == Software {
		return e
	}
	d.mu.Lock()
	hw, sw := d.hwRate, d.swRate
	over := d.stuck[r.Path]
	d.mu.Unlock()
	if over.encoder == e && time.Since(over.at) < stuckFor {
		return Software
	}
	w, h := OutputSize(r.SrcWidth, r.SrcHeight, r.MaxHeight)
	if w > hwMaxSide || h > hwMaxSide {
		return Software
	}
	fps := r.SrcFPS
	if fps <= 0 || fps > 240 {
		fps = 24
	}
	need := float64(w) * float64(h) * fps
	if light := sw * swLightContent; r.Light && need > 0 && (need*lightHeadroom <= light || (light > hw && need*hwHeadroom <= light)) {
		return Software
	}
	if hw <= 0 || sw <= 0 || need <= 0 {
		return e
	}
	if need*hwHeadroom <= hw || sw*swRealContent <= hw {
		return e
	}
	return Software
}

// SetRates sets the measured speeds (pixels a second): for tests.
func (d *Detector) SetRates(hw, sw float64) {
	d.mu.Lock()
	d.hwRate, d.swRate = hw, sw
	d.mu.Unlock()
}

// measure times the chosen hardware encoder and the software one on four seconds of a
// 1080p test pattern each, in the background (a few seconds of one GPU and some CPU), and
// once more when the server has settled: right after a start (a boot with every other
// service starting too, a deploy) the machine is busy and both read low.
func (d *Detector) measure(e Encoder, gen int) {
	if !d.measured(gen, e, d.speed(e), d.speed(Software)) {
		return
	}
	time.Sleep(remeasureAfter)
	d.mu.Lock()
	current := gen == d.gen
	d.mu.Unlock()
	if current {
		d.measured(gen, e, d.speed(e), d.speed(Software))
	}
}

// remeasureAfter is how long after the first measurement the second one is made.
var remeasureAfter = 10 * time.Minute

// measured records the speeds found for choice number [gen], keeping the higher of each
// when there are two readings (what an encoder can do is its best one; the lower was a
// busy machine). Those of a choice since replaced are dropped: false.
func (d *Detector) measured(gen int, e Encoder, hw, sw float64) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	if gen != d.gen {
		return false
	}
	d.hwRate, d.swRate = max(d.hwRate, hw), max(d.swRate, sw)
	slog.Info("transcode: encoder speed", "encoder", e, "megapixelsPerSec", int(d.hwRate/1e6), "software", int(d.swRate/1e6))
	return true
}

// speed is how many pixels a second [e] encodes (a 1080p test pattern, 96 frames); 0 when
// the test could not be run.
func (d *Detector) speed(e Encoder) float64 {
	const frames, w, h = 96, 1920, 1080
	args := []string{"-hide_banner", "-loglevel", "error"}
	args = append(args, hwInit(e, d.device)...)
	args = append(args, "-f", "lavfi", "-i", fmt.Sprintf("testsrc2=s=%dx%d:r=24:d=%d", w, h, frames/24))
	args = append(args, "-vf", videoFilter(e, h, false, false, false, model.Colors{}))
	args = append(args, d.codec(e, 8000)...)
	args = append(args, "-f", "null", "-")
	ctx, cancel := context.WithTimeout(context.Background(), checkTimeout)
	defer cancel()
	out := &capped{max: 64 << 10}
	cmd := ffmpeg.Command(ctx, d.ffmpeg, args...)
	cmd.Stdout, cmd.Stderr, cmd.WaitDelay = out, out, 5*time.Second
	start := time.Now()
	if err := cmd.Run(); err != nil {
		slog.Debug("transcode: encoder speed test", "encoder", e, "err", err, "out", strings.TrimSpace(out.String()))
		return 0
	}
	took := time.Since(start).Seconds()
	if took <= 0 {
		return 0
	}
	return frames * w * h / took
}

func NewDetector(ffmpegPath, want, vaapiDevice string) *Detector {
	if vaapiDevice == "" {
		vaapiDevice = "/dev/dri/renderD128"
	}
	w := NormalizeChoice(want)
	if w == "" {
		slog.Warn("transcode: unknown hardware acceleration, using auto", "value", want)
		w = Auto
	}
	return &Detector{ffmpeg: ffmpegPath, want: w, device: vaapiDevice, tested: map[Encoder]bool{}, measures: true}
}

// Encoder is the encoder transcodes use: the chosen one when it works, else (and for
// Auto) the first that passes a one-second test encode, in the order NVENC, Quick Sync,
// VAAPI, AMF, software.
func (d *Detector) Encoder() Encoder {
	d.mu.Lock()
	defer d.mu.Unlock()
	if !d.decided {
		d.decide()
	}
	d.retryLost()
	return d.chosen
}

// Choice is the configured setting (auto or one encoder), not necessarily what runs.
func (d *Detector) Choice() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.want
}

// SetChoice switches to [choice] (see NormalizeChoice). A named hardware encoder must
// pass its test encode first; otherwise nothing changes and an error says why.
func (d *Detector) SetChoice(choice string) (Encoder, error) {
	w := NormalizeChoice(choice)
	if w == "" {
		return "", fmt.Errorf("unknown encoder %q", choice)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if w != Auto && w != string(Software) && !d.works(Encoder(w)) {
		return "", fmt.Errorf("%s did not work on this server (no such GPU, driver or device access)", Encoder(w).Label())
	}
	d.want = w
	d.lost = "" // a new choice: what stopped working under the old one is not waited for
	d.decide()
	return d.chosen, nil
}

// Available tests every candidate (cached) and says which work; software always does.
func (d *Detector) Available() map[Encoder]bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	out := map[Encoder]bool{Software: true}
	for _, e := range Candidates() {
		out[e] = d.works(e)
	}
	return out
}

// decide runs with mu held.
func (d *Detector) decide() {
	var order []Encoder
	switch d.want {
	case Auto:
		order = Candidates()
	case string(Software):
	default:
		order = []Encoder{Encoder(d.want)}
	}
	d.chosen = Software
	var failed []Encoder
	for _, e := range order {
		if d.works(e) {
			d.chosen = e
			break
		}
		failed = append(failed, e)
		slog.Info("transcode: encoder unavailable", "encoder", e)
	}
	// None of the hardware asked for works: it is tried again (retryMissing). An encoder
	// that stopped working while the server ran has a retry of its own (lost).
	d.missing, d.missingAt = nil, time.Now()
	d.missingGen++
	if d.chosen == Software && d.lost == "" {
		d.missing = failed
	}
	if !d.decided {
		d.tonemapx = d.hasFilter("tonemapx")
	}
	d.decided = true
	d.gen++
	d.hwRate, d.swRate = 0, 0
	slog.Info("transcode: encoder", "setting", d.want, "encoder", d.chosen, "tonemapx", d.tonemapx)
	if d.chosen != Software && d.measures {
		e, gen := d.chosen, d.gen
		safe.Go("transcode: encoder speed", func() { d.measure(e, gen) })
	}
}

// works runs with mu held.
func (d *Detector) works(e Encoder) bool {
	if ok, seen := d.tested[e]; seen {
		return ok
	}
	ok := d.test(e)
	d.tested[e] = ok
	return ok
}

func (d *Detector) test(e Encoder) bool {
	level := "error"
	if e == VAAPI {
		level = "verbose" // ffmpeg names the driver it opened (see vaapiNoVBR)
	}
	args := []string{"-hide_banner", "-loglevel", level}
	args = append(args, hwInit(e, d.device)...)
	args = append(args, "-f", "lavfi", "-i", "testsrc2=s=1280x720:d=1:r=24")
	args = append(args, "-vf", videoFilter(e, 720, false, false, false, model.Colors{}))
	args = append(args, d.codec(e, 2000)...)
	args = append(args, "-f", "null", "-")
	inside, said := d.testRun(e, args, true)
	if inside && e == VAAPI {
		d.vaapiNoVBR.Store(intelI965(said))
	}
	blocked := false
	// It does not work inside the fence: is it the fence? The same test once more outside
	// it. (Its input is a picture ffmpeg draws itself: no file of anybody's is read, which
	// is the only thing ever run out there.) An encoder that works out there and not in
	// here is said loudly, at every start, and is not used: the fence does not come down
	// for it by itself.
	if !inside && e != Software && ffmpeg.Fenced() && worked(d.testRun(e, args, false)) {
		blocked = true
		slog.Error("transcode: this encoder works, but NOT inside the fence around ffmpeg, so it is not used and conversions run on the CPU. "+
			"Please report it (what the GPU's driver needs is missing from the fence). Until then ROXY_FFMPEG_FENCE=off brings the encoder back, without the fence.", "encoder", e)
	}
	d.fenceMu.Lock()
	if d.fenceBlocks == nil {
		d.fenceBlocks = map[Encoder]bool{}
	}
	d.fenceBlocks[e] = blocked
	d.fenceMu.Unlock()
	if inside && e != Software && ffmpeg.Fenced() {
		slog.Info("transcode: encoder works inside the fence", "encoder", e)
	}
	return inside
}

// worked is the first of testRun's answers.
func worked(ok bool, _ string) bool { return ok }

// intelI965 reports whether ffmpeg's output names Intel's old VAAPI driver as the one it
// opened ("VAAPI driver: Intel i965 driver for Intel(R) ...", printed at -loglevel verbose).
func intelI965(out string) bool {
	for _, line := range strings.Split(out, "\n") {
		if _, driver, ok := strings.Cut(line, "VAAPI driver: "); ok {
			return strings.Contains(driver, "i965")
		}
	}
	return false
}

// testRun runs one test encode: inside the fence, as every conversion runs, or outside.
// The answer says whether it worked and what ffmpeg printed (the first 64 KB).
func (d *Detector) testRun(e Encoder, args []string, fenced bool) (bool, string) {
	ctx, cancel := context.WithTimeout(context.Background(), checkTimeout)
	defer cancel()
	out := &capped{max: 64 << 10}
	start := ffmpeg.CommandUnfenced
	if fenced {
		start = ffmpeg.Command
	}
	cmd := start(ctx, d.ffmpeg, args...)
	cmd.Stdout, cmd.Stderr, cmd.WaitDelay = out, out, 5*time.Second
	if err := cmd.Run(); err != nil {
		slog.Debug("transcode: encoder test", "encoder", e, "fenced", fenced, "err", err, "out", strings.TrimSpace(out.String()))
		return false, out.String()
	}
	return true, out.String()
}

func (d *Detector) hasFilter(name string) bool {
	ctx, cancel := context.WithTimeout(context.Background(), checkTimeout)
	defer cancel()
	out := &capped{max: 4 << 20} // the whole list is ~100 KB
	cmd := ffmpeg.Command(ctx, d.ffmpeg, "-hide_banner", "-filters")
	cmd.Stdout, cmd.WaitDelay = out, 5*time.Second
	return cmd.Run() == nil && strings.Contains(out.String(), " "+name+" ")
}

// checkTimeout bounds each encoder check (a test encode, the filter list).
var checkTimeout = 20 * time.Second

// capped keeps at most max bytes of what is written to it (the first ones) and drops the
// rest: the encoder checks read ffmpeg's output, which a broken or odd ffmpeg binary could
// make endless, and used to hold all of it in memory (with no time limit on the filter
// list either).
type capped struct {
	max int
	buf []byte
}

func (c *capped) Write(p []byte) (int, error) {
	if room := c.max - len(c.buf); room > 0 {
		if len(p) < room {
			room = len(p)
		}
		c.buf = append(c.buf, p[:room]...)
	}
	return len(p), nil
}

func (c *capped) String() string { return string(c.buf) }

// Args is the ffmpeg command line for a request, writing Matroska to stdout.
func (d *Detector) Args(r Request) []string {
	return d.ArgsWith(r, d.EncoderFor(r))
}

// ArgsWith is Args with the encoder named: the same picture from another encoder, when
// the one chosen for it failed.
func (d *Detector) ArgsWith(r Request, e Encoder) []string {
	d.mu.Lock()
	tonemapx := d.tonemapx
	d.mu.Unlock()
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin"}
	setup := hwInit(e, d.device)
	if e == NVENC && !gpuDecodes(r.SrcCodec, r.SrcProfile, r.SrcPixFmt) {
		setup = nil // decoded on the CPU; the encoder takes its frames as they are
	}
	args = append(args, setup...)
	if r.StartSec > 0 {
		// Input seek (fast, keyframe-accurate), counted from the file's start.
		args = append(args, "-ss", strconv.FormatFloat(r.StartSec, 'f', 3, 64))
	}
	// The video is 0:V:0, the first video stream that is not a cover picture: the one the
	// probe calls the video (0:v:0 counts covers, and converted a file whose cover is
	// listed first as a still of the cover).
	if r.Web {
		args = append(args, "-i", r.Path, "-map", "0:V:0")
		if r.WebAudio != nil {
			args = append(args, "-map", "0:"+strconv.Itoa(r.WebAudio.Index))
		} else {
			args = append(args, "-map", "0:a:0?")
		}
	} else {
		// The file's clock as the players show it: from zero at the file's start (mpv's
		// rebase-start-time, and what -ss counts from). -copyts alone kept a file's own
		// start time (seconds in a TS recording) and ran that far ahead of direct play.
		args = append(args, "-copyts", "-start_at_zero", "-i", r.Path)
		args = append(args, "-map", "0:V:0", "-map", "0:a?", "-map", "0:s?")
		if !r.FontsApart {
			args = append(args, "-map", "0:t?")
		}
		args = append(args, "-map_metadata", "0", "-map_chapters", "0")
	}
	_, height := OutputSize(r.SrcWidth, r.SrcHeight, r.MaxHeight)
	args = append(args, "-vf", videoFilter(e, height, r.SrcHDR, tonemapx, r.SrcInterlaced, r.SrcColors))
	args = append(args, d.codec(e, r.videoKbps())...)
	if r.Web {
		// One track, in a codec the browser decodes; small stereo AAC / Opus is copied.
		codec, channels := "", 2
		if r.WebAudio != nil {
			codec, channels = strings.ToLower(r.WebAudio.Codec), r.WebAudio.Channels
		}
		switch {
		case copiesFrom(codec, r.Container, r.MP4) && !r.lowQuality():
			// Copied sound is not decoded, so the seek's cut at the start point (which the
			// converted picture gets) does not reach it: it would begin at the keyframe
			// the seek landed on, up to a GOP early, and the stream's zero with it, while
			// the page takes zero for the start point. Packets before it are dropped.
			args = append(args, "-c:a", "copy", "-copypriorss:a", "0")
		case channels > 6 && !r.lowQuality():
			args = append(args, "-c:a", "aac", "-filter:a", surroundFold, "-ac", "6", "-b:a", "384k")
		case channels > 2 && !r.lowQuality():
			args = append(args, "-c:a", "aac", "-ac", "6", "-b:a", "384k")
		case channels > 2:
			args = append(args, "-c:a", "aac", "-filter:a", stereoDownmix, "-ac", "2", "-b:a", "160k")
		default:
			args = append(args, "-c:a", "aac", "-ac", "2", "-b:a", "160k")
		}
		// The stream's clock: zero is the start point (the page adds it back), and every
		// picture and sound keeps the time it has in the file, counted from there. Two
		// things moved it. Timestamps were shifted until the first one written was zero
		// (make_zero), and with B-frames that is the first picture's decode time, two
		// frames below its own: the page's clock, its subtitles and its skip markers ran
		// two frames (60-83 ms) ahead of the picture in every conversion. And the encoder
		// counted time in whole frames from the start point, so a picture that lies a part
		// of a frame after it was put on the frame before or after (the picture up to half
		// a frame off the sound and the clock). Nothing is shifted now, and the encoder
		// counts in pictureTimeBase, every picture at its own time (-fps_mode vfr: ffmpeg's
		// choice for Matroska anyway, and for MP4 since ffmpeg 6; before that it filled an
		// MP4's every unit of time with a picture).
		args = append(args, "-sn", "-dn", "-map_chapters", "-1",
			"-fps_mode", "vfr", "-enc_time_base:v", pictureTimeBase, "-avoid_negative_ts", "disabled", "-max_muxing_queue_size", "4096")
		return append(args, muxing(r.MP4, mp4Timed)...)
	}
	// Audio: every track (dub and sub stay switchable), each copied or converted on its own.
	args = append(args, audioArgs(r)...)
	args = append(args, subtitleArgs(r)...)
	if !r.FontsApart {
		args = append(args, "-c:t", "copy")
	}
	// Every picture at its own time on the file's clock, as in a browser's stream (see
	// pictureTimeBase): counted in whole frames from zero, a picture that lies a part of a
	// frame off that grid was put on the frame before or after it, up to half a frame off
	// its sound and its subtitles (21 ms of a film at 24 pictures a second whose pictures
	// begin 21 ms after its start).
	args = append(args, "-fps_mode", "vfr", "-enc_time_base:v", pictureTimeBase,
		"-max_interleave_delta", maxInterleaveDelta,
		"-avoid_negative_ts", "disabled", "-max_muxing_queue_size", "4096",
		"-f", "matroska", "pipe:1")
	return args
}

// maxInterleaveDelta is how much of the stream's time (in microseconds) the muxer may hold
// back waiting for a packet of every track before it writes what it has. A muxer writes a
// packet only when every track has one queued, or when what is queued spans more than
// this; ffmpeg's own limit is 10 s. Subtitle tracks are sparse (a signs track is quiet for
// minutes, a dialogue track until its first line), so the stream sent nothing until ten
// seconds of picture and sound were encoded behind a quiet track, at every start and every
// far seek: the first picture of a 1080p HEVC episode's 1080p conversion from 19:45 came
// 5.3 s after ffmpeg was started on two cores, 2.3 s with 1 s; at 480p 3.5-3.7 s, 1.7-1.8 s
// (the image's ffmpeg, its 44 MB of fonts in the stream both times; 2026-12-20 audit,
// N2). Every subtitle packet is still written (the subtitles are copied, so they are never
// behind the encoder); the picture's packets come up to about two seconds after the
// sound's of the same time (x264's lookahead holds them), which the player's demuxer
// queues per track. The web's streams carry no subtitles and keep ffmpeg's limit.
const maxInterleaveDelta = "1000000"

// pictureTimeBase is the unit a conversion's encoder counts time in (a browser's and the
// app's): fine enough for a picture to keep the time it has in the file (a millisecond is
// 90 of them). ffmpeg's own choice is one frame, which put every picture on a whole frame
// from the start point (a browser's) or from the file's start (the app's).
// Written as a number: ffmpeg before 6.1 does not know the words "filter" and "demux".
const pictureTimeBase = "1:90000"

// matroskaSubtitles are the subtitle codecs a Matroska stream carries as they are.
var matroskaSubtitles = map[string]bool{
	"subrip": true, "srt": true, "ass": true, "ssa": true, "webvtt": true, "vtt": true,
	"hdmv_pgs_subtitle": true, "dvd_subtitle": true, "dvb_subtitle": true,
	"hdmv_text_subtitle": true,
}

// subtitleArgs decides each subtitle track on its own. Subtitles pass through untouched
// where Matroska can carry them; a text format it cannot carry (MP4's mov_text) becomes
// SRT. One choice for the whole file went wrong both ways: an MP4 with a picture track
// (DVD subtitles) was asked to turn pictures into SRT, and ffmpeg gave up on the whole
// stream. A track that can be neither carried nor converted (teletext in a TS file) is
// left out, which is better than no stream: the tracks after it then sit one place
// earlier than in the file. A Matroska source is always copied: whatever it holds,
// Matroska can hold.
func subtitleArgs(r Request) []string {
	container := strings.ToLower(r.Container)
	if len(r.Subtitles) == 0 {
		if strings.Contains(container, "mp4") || strings.Contains(container, "mov") {
			return []string{"-c:s", "srt"}
		}
		return []string{"-c:s", "copy"}
	}
	matroska := strings.Contains(container, "mkv") || strings.Contains(container, "matroska") || strings.Contains(container, "webm")
	var drop, codecs []string
	out := 0
	for i, codec := range r.Subtitles {
		codec = strings.ToLower(codec)
		choice := ""
		switch {
		case matroska || matroskaSubtitles[codec]:
			choice = "copy"
		case model.IsTextSubtitleCodec(codec):
			choice = "srt"
		}
		if choice == "" {
			drop = append(drop, "-map", "-0:s:"+strconv.Itoa(i))
			continue
		}
		codecs = append(codecs, "-c:s:"+strconv.Itoa(out), choice)
		out++
	}
	return append(drop, codecs...)
}

// gpuDecodes reports whether a hardware decoder is made for the picture: H.264 up to its
// High profile and HEVC's Main, Main 10 and Main Still Picture, in 4:2:0 at 8 or 10 bits.
// Anything else (HEVC's range extensions: 4:2:2, 4:4:4, 12-bit; H.264 High 10, 4:2:2 and
// 4:4:4) is decoded on the CPU: a decoder handed a profile it does not name decodes it
// wrong or not at all, and Kodi sends such pictures to software (HEVC RExt since #18926,
// "there is no known hardware decoder for 12bit h265"). A picture whose profile and
// pixel format are not known, and any other codec, are left as they were.
func gpuDecodes(codec, profile, pixFmt string) bool {
	if pixFmt != "" && pixFmt != "yuv420p" && pixFmt != "yuvj420p" && pixFmt != "yuv420p10le" && pixFmt != "nv12" && pixFmt != "p010le" {
		return false
	}
	switch strings.ToLower(codec) {
	case "h264", "avc":
		switch strings.ToLower(profile) {
		case "", "baseline", "constrained baseline", "main", "extended", "high", "constrained high", "progressive high":
			return pixFmt != "yuv420p10le" && pixFmt != "p010le"
		}
		return false
	case "hevc", "h265":
		switch strings.ToLower(profile) {
		case "", "main", "main 10", "main still picture":
			return true
		}
		return false
	}
	return true
}

// hwInit is the device setup before the input. Decoding stays on the CPU except for
// NVIDIA (whose decoder falls back by itself when it cannot handle a format, Hi10P for
// one); frames are scaled on the CPU and uploaded for the encoders that need GPU frames.
func hwInit(e Encoder, device string) []string {
	switch e {
	case NVENC:
		return []string{"-hwaccel", "cuda"}
	case QSV:
		return []string{"-init_hw_device", "qsv=hw", "-filter_hw_device", "hw"}
	case VAAPI:
		return []string{"-init_hw_device", "vaapi=va:" + device, "-filter_hw_device", "va"}
	}
	return nil
}

// ToneMap is the filter that makes an HDR picture SDR (jellyfin-ffmpeg's tonemapx): the
// conversion's, and the seek previews' and stills' (trickplay, stills), so the three look
// alike. It reads a Dolby Vision picture's own metadata (apply_dovi, on unless told
// otherwise), which is what a picture of Dolby Vision alone (profile 5) needs to come out
// in its colours.
const ToneMap = "tonemapx=tonemap=bt2390:desat=0:peak=100:t=bt709:m=bt709:p=bt709:format=yuv420p"

// Deinterlace is the deinterlacer of a conversion of an interlaced video: bwdif (motion
// adaptive, field by field from the frames around), one picture a frame, and only frames
// the decoder says are interlaced (a soft-telecined film's progressive frames pass).
const Deinterlace = "bwdif=mode=send_frame:parity=auto:deint=interlaced"

// SayColors is the filter that has the pictures, and so the encoder's stream, name these
// colours ("" when there is nothing to name). It changes no picture. All of them, also what
// the file names: that may be the container's word alone, which players go by and ffmpeg's
// decoder does not hand on (a film of 2026 in Matroska, whose HEVC says nothing). The
// encoder's own options for it, -colorspace and its like, are since ffmpeg 7 what the
// picture is to be CONVERTED to.
func SayColors(c model.Colors) string {
	var say []string
	for _, one := range []struct {
		option, name string
		known        map[string]string
	}{
		{"colorspace", c.Matrix, matrixNames},
		{"color_primaries", c.Primaries, primariesNames},
		{"color_trc", c.Transfer, transferNames},
	} {
		if name := one.known[one.name]; name != "" {
			say = append(say, one.option+"="+name)
		}
	}
	if say == nil {
		return ""
	}
	return "setparams=" + strings.Join(say, ":")
}

// The colours setparams can name, in every ffmpeg Roxy runs with, by ffprobe's names for
// them (which are its own but for two). Any other stays as the picture has it.
var (
	matrixNames    = names("bt709", "fcc", "bt470bg", "smpte170m", "smpte240m", "bt2020nc", "bt2020c")
	primariesNames = names("bt709", "bt470m", "bt470bg", "smpte170m", "smpte240m", "film", "bt2020", "smpte428", "smpte431", "smpte432")
	transferNames  = names("bt709", "gamma22=bt470m", "gamma28=bt470bg", "smpte170m", "smpte240m", "linear", "iec61966-2-4", "iec61966-2-1", "bt2020-10", "bt2020-12", "smpte2084", "arib-std-b67")
)

func names(list ...string) map[string]string {
	m := map[string]string{}
	for _, n := range list {
		probe, filter, other := strings.Cut(n, "=")
		if !other {
			filter = probe
		}
		m[probe] = filter
	}
	return m
}

func videoFilter(e Encoder, height int, hdr, tonemapx, interlaced bool, colors model.Colors) string {
	var f []string
	if interlaced {
		// First, on the frames as decoded: scaled, the two fields would be blended.
		f = append(f, Deinterlace)
	}
	if hdr && tonemapx {
		f = append(f, ToneMap)
	} else if say := SayColors(colors); say != "" && !hdr {
		f = append(f, say)
	}
	if s := scaleTo(e, height); s != "" {
		f = append(f, s)
	}
	switch e {
	case QSV:
		f = append(f, "format=nv12", "hwupload=extra_hw_frames=64")
	case VAAPI:
		f = append(f, "format=nv12", "hwupload")
	case AMF:
		f = append(f, "format=nv12")
	default:
		f = append(f, "format=yuv420p")
	}
	return strings.Join(f, ",")
}

// x264CRF is the quality x264 encodes at under a quality's bitrate. Measured on 40 s of
// three episodes at 1080p / 8 Mb/s (x264 veryfast): anime came out at 1.7-2.0 Mb/s with
// an SSIM 0.004-0.005 below the 7.4 Mb/s an average of 8 Mb/s gave; a grainy Blu-ray
// film at 5.2 Mb/s with the same SSIM. 23 (x264's default) gave anime 57-59% of that at
// an SSIM 0.005-0.009 below the 7.4 Mb/s; 18 gave 2.3-2.9 Mb/s for 0.001-0.002 more.
const x264CRF = "20"

// codec is videoCodec with what the encoder's test found out about this machine.
func (d *Detector) codec(e Encoder, kbps int) []string {
	return videoCodec(e, kbps, !d.vaapiNoVBR.Load())
}

// videoCodec is the encoder's arguments for a picture of at most kbps: the quality's
// bitrate is a ceiling for the network, not a rate to fill. x264 encodes at a constant
// quality under it (-crf with VBV); NVENC, VAAPI and AMF in VBR up to it. (VAAPI on an
// RX 550 was measured: its VBR aims at the target it is given, so a target equal to the
// ceiling gave 1-3% less than the CBR it replaces, with the same speed and quality; a
// lower target would lower every picture alike. vaapiVBR false: the driver's own choice.)
// Quick Sync keeps the rate as it was: untried here.
func videoCodec(e Encoder, kbps int, vaapiVBR bool) []string {
	br := strconv.Itoa(kbps) + "k"
	buf := strconv.Itoa(kbps*2) + "k"
	rate := []string{"-b:v", br, "-maxrate", br, "-bufsize", buf}
	switch e {
	case NVENC:
		return append([]string{"-c:v", "h264_nvenc", "-preset", "p4", "-rc", "vbr", "-profile:v", "high"}, rate...)
	case QSV:
		if kbps < 1000 { // Quick Sync's H.264 encoder refuses less
			br, buf = "1000k", "2000k"
			rate = []string{"-b:v", br, "-maxrate", br, "-bufsize", buf}
		}
		return append([]string{"-c:v", "h264_qsv", "-preset", "veryfast", "-profile:v", "high"}, rate...)
	case VAAPI:
		// No A/53 captions: ffmpeg's VAAPI encoder writes those the decoder found in the
		// file as SEI, and a frame with real captions can outgrow the driver's buffer
		// ("Access unit too large"), which ends the conversion.
		// -aud 1: every picture begins with an access unit delimiter (two bytes the players
		// pass over). It is here for what it does to the stream's header: Mesa's driver for
		// AMD cards reads the header ffmpeg made, and a frame rate of 30000/1001 or
		// 25000/1001 in it, at the place it has in a picture of SD size, was read wrong and
		// never came to an end: the conversion sent its first 711 bytes and no picture, and
		// so did every one after it. With the delimiter ahead the header lies elsewhere
		// (83 of 360 made-up sizes, rates, shapes and colours stood still without it, none
		// with it).
		args := []string{"-c:v", "h264_vaapi", "-profile:v", "high", "-sei", "-a53_cc", "-aud", "1"}
		if vaapiVBR {
			args = append(args, "-rc_mode", "VBR")
		}
		return append(args, rate...)
	case AMF:
		return append([]string{"-c:v", "h264_amf", "-quality", "speed", "-rc", "vbr_peak", "-profile:v", "high"}, rate...)
	}
	return []string{"-c:v", "libx264", "-preset", "veryfast", "-profile:v", "high", "-crf", x264CRF, "-maxrate", br, "-bufsize", buf}
}
