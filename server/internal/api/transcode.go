package api

import (
	"context"
	"encoding/json"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"log/slog"
	"math"
	"net/http"
	"strconv"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/transcode"
)

// transcodeSlots caps simultaneous transcodes; a GPU handles a few, software x264 fewer.
var transcodeSlots = make(chan struct{}, 4)

// GET /v1/sources/{id}/transcode?height=720&bitrate=4000&start=123.4[&attachments=apart][&light=1]
// Streams the source re-encoded as Matroska (H.264 + AAC, subtitles, fonts and chapters
// copied; the fonts left out with attachments=apart) for Roxy's players; see
// internal/transcode. With web=1, container=mp4 sends fragmented MP4 instead (see
// remuxStream). Auth: Bearer or ?api_key=.
func (s *Server) transcodeStream(w http.ResponseWriter, r *http.Request) {
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if src == nil || len(src.Parts) == 0 {
		sourceGone(w, r)
		return
	}
	q := r.URL.Query()
	height, _ := strconv.Atoi(q.Get("height"))
	bitrate, _ := strconv.Atoi(q.Get("bitrate"))
	start, _ := strconv.ParseFloat(q.Get("start"), 64)
	if bitrate < 0 || bitrate > 80000 || height < 0 || height > 4320 || start < 0 || math.IsNaN(start) || math.IsInf(start, 0) || start > 7*24*3600 {
		writeError(w, 400, "bad height, bitrate or start")
		return
	}
	start = clampStart(start, src)
	video, ok := mediaFile(w, r, src.Parts[0].Path)
	if !ok || anotherFileAt(w, r, video) {
		return
	}
	req := transcode.Request{Path: video, StartSec: start, MaxHeight: height, BitrateK: bitrate, Container: src.Container}
	// light=1: for a slow or a metered connection; the CPU's where it is quick enough.
	req.Light = q.Get("light") == "1"
	// web=1: one browser-safe audio track (audio=<stream index>, else the first), no
	// subtitles, timestamps from zero at start. See transcode.Request.Web.
	mp4, ok := containerAsked(w, q.Get("container"))
	if !ok {
		return
	}
	if mp4 && q.Get("web") != "1" {
		// Roxy's own players read Matroska: every subtitle track, font and chapter is in it.
		writeError(w, 400, "container=mp4 is for web=1 streams")
		return
	}
	req.MP4 = mp4
	// attachments=apart, as the stream takes it (fontsapart.go): the player has the fonts
	// from /v1/sources/{id}/fonts, and the conversion carries none. A web stream carries
	// none anyway.
	req.FontsApart = q.Get(apartParam) == "apart"
	if q.Get("web") == "1" {
		req.Web = true
		want, hasWant := strconv.Atoi(q.Get("audio"))
		for i := range src.Streams {
			st := &src.Streams[i]
			if st.Type != model.StreamAudio || st.IsExternal {
				continue
			}
			if hasWant == nil && st.Index != want {
				continue
			}
			req.WebAudio = &transcode.WebAudioTrack{Index: st.Index, Codec: st.Codec, Channels: st.Channels}
			break
		}
		if hasWant == nil && req.WebAudio == nil {
			writeError(w, 404, "no such audio track")
			return
		}
	}
	videoSeen := false
	for _, st := range src.Streams {
		switch {
		case st.Type == model.StreamVideo && !videoSeen:
			videoSeen = true
			req.SrcWidth, req.SrcHeight, req.SrcFPS = st.Width, st.Height, st.FPS
			req.SrcHDR = st.NeedsToneMapping() // Dolby Vision alone too: green and purple otherwise
			req.SrcColors = st.ShownColors()   // or a small conversion of an HD file changes colour
			// The video's own rate, else the whole file's (Matroska rarely says the
			// video's): what the conversion's rate is held under (transcode.Request).
			req.SrcInterlaced = st.Interlaced()
			req.SrcCodec, req.SrcBitDepth, req.SrcKbps = st.Codec, st.BitDepth, int(st.Bitrate/1000)
			req.SrcProfile, req.SrcPixFmt = st.Profile, st.PixFmt
			if req.SrcKbps <= 0 {
				req.SrcKbps = int(src.Bitrate / 1000)
			}
		case st.Type == model.StreamAudio && !st.IsExternal:
			req.Audio = append(req.Audio, transcode.AudioTrack{Codec: st.Codec, Channels: st.Channels, Bitrate: st.Bitrate})
		case st.Type == model.StreamSubtitle && !st.IsExternal:
			req.Subtitles = append(req.Subtitles, st.Codec)
		}
	}
	// Limits of the conversion's own, per client (see conversions): how fast they may be
	// started, and one client's newest ends its oldest rather than taking a third place.
	client := conversionClient(r)
	if !s.conv.mayStart(client) {
		tooManyConversions(w, r)
		return
	}
	ctx, superseded, end := s.conv.begin(r.Context(), "transcode", client, src.ID, clientShare(transcodeSlots))
	defer end()
	r = r.WithContext(ctx)
	if !takeSlot(ctx, transcodeSlots, superseded, func() bool { return s.conv.makeRoom(ctx, "transcode", client) }) {
		conversionsFull(w, r, "transcode")
		return
	}
	defer func() { <-transcodeSlots }()
	audioIndex := -1
	if req.WebAudio != nil {
		audioIndex = req.WebAudio.Index
	}
	// The encoder for THIS picture: a large one goes to the CPU where the GPU is too slow for it.
	encoder := s.transcoder.EncoderFor(req)
	defer s.streaming(r, src, activity.Stream{Method: activity.Transcode, AudioIndex: audioIndex, Web: req.Web, MaxHeight: height, BitrateK: bitrate, Encoder: string(encoder)})()
	attrs := func(e transcode.Encoder) []any {
		outW, outH := transcode.EncodedSize(e, req.SrcWidth, req.SrcHeight, req.MaxHeight)
		return []any{"source", src.ID, "encoder", e, "height", height, "size", strconv.Itoa(outW) + "x" + strconv.Itoa(outH), "kbps", bitrate, "light", req.Light, "start", start}
	}
	came := s.pipeFFmpeg(w, r, "transcode", ffmpeg.LocalInputs(s.transcoder.ArgsWith(req, encoder)), attrs(encoder)...)
	if encoder == transcode.Software {
		return
	}
	if came.stuck {
		// The CPU has this film now, also when the player left before the silence was over
		// (a browser asks again after 15 seconds): the encoder's own test can pass, and it
		// would stand still over the film again.
		s.transcoder.StuckOn(encoder, req.Path)
	}
	if !came.failed {
		return
	}
	// The hardware encoder failed: the server looks whether it still works at all, so the
	// next conversion does not walk into the same wall (see transcode.Detector.Failed).
	s.transcoder.Failed(encoder)
	if came.sent > 0 {
		return // the player has part of the stream: it asks again from where that ended
	}
	// Nothing has gone out, so the player need not know: the same picture from the CPU.
	slog.Info("transcode: again with the software encoder", "source", src.ID, "failed", encoder)
	s.pipeAgain(w, r, "transcode", ffmpeg.LocalInputs(s.transcoder.ArgsWith(req, transcode.Software)), attrs(transcode.Software)...)
}

// lastStart is how near the end of the file a conversion or remux may begin, in seconds.
const lastStart = 5.0

// clampStart holds a start to the file: no later than lastStart before its end (from its
// beginning, for a file shorter than that). A start past the end left ffmpeg nothing to
// convert: with VAAPI on an RX 550 it crashed after the stream's header, which was taken
// for a GPU that stopped working (its test run again); on the CPU an empty stream. A
// file whose length is not known keeps the start asked for. The app's conversion keeps
// the file's clock and a remux tells its zero, so they show the right time from there;
// a browser's conversion counts from the start it asked for, which is off only inside
// the last seconds, where the page takes a stream that ends for the end of the file.
func clampStart(start float64, src *model.MediaSource) float64 {
	ms := src.PlayableDurationMs() // a file cut short ends where its bytes do
	if ms <= 0 && len(src.Parts) > 0 {
		ms = src.Parts[0].DurationMs
	}
	if ms <= 0 || start <= float64(ms)/1000-lastStart {
		return start
	}
	return max(0, float64(ms)/1000-lastStart)
}

// GET /v1/system/transcoding -> {encoder}: which encoder the server uses.
func (s *Server) transcodingInfo(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, map[string]any{"encoder": s.transcoder.Encoder(), "ffmpeg": s.ff.Version, "fenced": ffmpeg.Fenced()})
}

// TranscodingSettings is the "transcoding" row of the settings table. When it is
// saved it wins over ROXY_HWACCEL, which only sets the first-run default.
type TranscodingSettings struct {
	HWAccel string `json:"hwAccel"` // auto | nvenc | qsv | vaapi | amf | software
}

// loadTranscodingSetting applies a saved choice at startup.
func (s *Server) loadTranscodingSetting() {
	var cfg TranscodingSettings
	ok, err := s.store.GetSetting(context.Background(), "transcoding", &cfg)
	if err != nil || !ok || cfg.HWAccel == "" {
		return
	}
	if _, err := s.transcoder.SetChoice(cfg.HWAccel); err != nil {
		// The GPU went away (new machine, container without the device): keep serving.
		slog.Warn("transcode: saved encoder unavailable, using auto", "setting", cfg.HWAccel, "err", err)
		_, _ = s.transcoder.SetChoice(transcode.Auto)
	}
}

func (s *Server) transcodingSettingsJSON() map[string]any {
	avail := s.transcoder.Available()
	// Auto's label names what it picks on this machine: the first working GPU, else the CPU.
	best := transcode.Software
	for _, e := range transcode.Candidates() {
		if avail[e] {
			best = e
			break
		}
	}
	options := []map[string]any{{"id": transcode.Auto, "label": "Auto (" + best.Label() + ")", "suggested": string(best), "available": true}}
	for _, e := range append(transcode.Candidates(), transcode.Software) {
		options = append(options, map[string]any{"id": string(e), "label": e.Label(), "available": avail[e]})
	}
	return map[string]any{
		"hwAccel": s.transcoder.Choice(),
		"encoder": s.transcoder.Encoder(),
		"options": options,
		"fence":   fenceJSON(s.transcoder.BlockedByFence()),
	}
}

// fenceJSON is how the fence around ffmpeg stands, for the admin's page: whether it is
// up, why not when it is not, and which of this machine's GPU encoders it keeps from
// working (see transcode.Detector.BlockedByFence).
func fenceJSON(blocked []transcode.Encoder) map[string]any {
	st := ffmpeg.FenceStatus()
	out := map[string]any{"policy": st.Policy, "up": st.Up, "syscalls": st.Syscalls}
	if st.Landlock > 0 {
		out["landlock"] = st.Landlock
	}
	if st.Why != "" {
		out["why"] = st.Why
	}
	names := []string{}
	for _, e := range blocked {
		names = append(names, string(e))
	}
	out["blocksHardware"] = names
	return out
}

// GET /v1/settings/transcoding (admin) -> {hwAccel, encoder, options: [{id, label, available}]}.
// The first call test-encodes with each GPU encoder (a few seconds); later calls are instant.
func (s *Server) transcodingSettingsGet(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	writeJSON(w, 200, s.transcodingSettingsJSON())
}

// PUT /v1/settings/transcoding {hwAccel} -> same as GET. A hardware encoder that fails
// its test encode is refused (422) and nothing is saved. Running transcodes keep their
// encoder; the next one uses the new choice.
func (s *Server) transcodingSettingsPut(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var body TranscodingSettings
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body: "+err.Error())
		return
	}
	choice := transcode.NormalizeChoice(body.HWAccel)
	if choice == "" {
		writeError(w, 400, "unknown encoder "+body.HWAccel)
		return
	}
	if _, err := s.transcoder.SetChoice(choice); err != nil {
		refuse(w, r, 422, err)
		return
	}
	if err := s.store.SetSetting(r.Context(), "transcoding", TranscodingSettings{HWAccel: choice}); err != nil {
		serverError(w, r, err)
		return
	}
	slog.Info("transcode: setting saved", "hwAccel", choice, "encoder", s.transcoder.Encoder())
	writeJSON(w, 200, s.transcodingSettingsJSON())
}

func tailString(s string, n int) string {
	if len(s) <= n {
		return s
	}
	return s[len(s)-n:]
}

// tailBuffer is an io.Writer that keeps only the last max bytes written (ffmpeg's stderr
// for a long stream can be endless; only its end is ever logged).
type tailBuffer struct {
	max int
	buf []byte
}

func (t *tailBuffer) Write(p []byte) (int, error) {
	n := len(p)
	if len(p) >= t.max {
		t.buf = append(t.buf[:0], p[len(p)-t.max:]...)
		return n, nil
	}
	if over := len(t.buf) + len(p) - t.max; over > 0 {
		t.buf = append(t.buf[:0], t.buf[over:]...)
	}
	t.buf = append(t.buf, p...)
	return n, nil
}

func (t *tailBuffer) Len() int       { return len(t.buf) }
func (t *tailBuffer) String() string { return string(t.buf) }
