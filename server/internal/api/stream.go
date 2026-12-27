package api

import (
	"bytes"
	"compress/gzip"
	"io"
	"log/slog"
	"mime"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/web"
)

func extractedCount(atts []model.Attachment) int {
	n := 0
	for _, a := range atts {
		if a.ExtractedPath != "" {
			n++
		}
	}
	return n
}

// GET /stream/{id} and /v1/stream/{id}: direct play with HTTP range support.
// {id} is a media source id, or (convenience) a file name stem such as "test-hi10p-ass".
func (s *Server) stream(w http.ResponseWriter, r *http.Request) {
	id := chi.URLParam(r, "id")
	src, err := s.store.GetSource(r.Context(), id)
	if err == nil && src == nil {
		src, err = s.store.FindSourceByPathStem(r.Context(), strings.TrimSuffix(id, filepath.Ext(id)))
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	if src == nil || len(src.Parts) == 0 {
		sourceGone(w, r)
		return
	}
	// No part asked for is the first. One that is asked for must be a whole number: "abc"
	// (or "", "1.0") used to fail to parse and quietly serve part 0 instead, which looks
	// like the right file and is not (as with subtitle and attachment indexes).
	part := src.Parts[0]
	if q := r.URL.Query(); q.Has("part") {
		n, err := strconv.Atoi(q.Get("part"))
		if err != nil {
			writeError(w, 400, "invalid part")
			return
		}
		if n < 0 || n >= len(src.Parts) {
			writeError(w, 404, "no such part")
			return
		}
		part = src.Parts[n]
	}
	// Opened and then checked, so that what is sent is what was checked: the name checked
	// and then opened again could be another file by then (see safefs.OpenMedia).
	f, ok := openMediaFile(w, r, part.Path)
	if !ok {
		return
	}
	defer f.Close()
	if notMedia(w, r, f) {
		return
	}
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	if part.Path == src.Parts[0].Path && anotherFile(w, r, fi) {
		return
	}
	if r.Method == http.MethodGet {
		defer s.streaming(r, src, activity.Stream{Method: activity.Direct, AudioIndex: -1})()
	}
	// ?attachments=apart: a Matroska file as a player reads it in one pass (fontsapart.go):
	// its fonts (and whatever else it attaches) a Void a player steps over, which a client
	// has from /v1/sources/{id}/fonts, and the Tags after its clusters named nothing.
	body, etag := apartView(r, src, part.Path, fi, f)
	w.Header().Set("Content-Type", containerMime(src.Container))
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("ETag", etag)
	w.Header().Set("Content-Disposition", contentDisposition("inline", filepath.Base(part.Path)))
	http.ServeContent(w, r, filepath.Base(part.Path), fi.ModTime(), body)
}

// mediaFile resolves a media path (video, sidecar) and refuses one that a symlink leads
// out of the media folders: 403, and ok is false. A missing file is a 404 (refuseFile).
func mediaFile(w http.ResponseWriter, r *http.Request, path string) (string, bool) {
	real, err := safefs.MediaPath(path)
	if err != nil {
		refuseFile(w, r, path, err)
		return "", false
	}
	return real, true
}

// openMediaFile opens a media file that is about to be sent as it is: mediaFile's check,
// made of the file that was opened and not of its name a moment before (safefs.OpenMedia).
// A file that is there and cannot be read was called "outside the media folders".
func openMediaFile(w http.ResponseWriter, r *http.Request, path string) (*os.File, bool) {
	f, _, err := safefs.OpenMedia(path)
	if err != nil {
		refuseFile(w, r, path, err)
		return nil, false
	}
	return f, true
}

// notMedia refuses a media file that is open to be sent and is not media: a program, a
// script or an archive put in its place since the library read it (the next scan takes it
// out). 415, and the log names the file.
func notMedia(w http.ResponseWriter, r *http.Request, f *os.File) bool {
	err := fakefile.CheckOpen(f)
	if err == nil {
		return false
	}
	slog.Warn("refused to send a file that is not media", "file", f.Name(), "err", err)
	refuseStart(w, r, http.StatusUnsupportedMediaType, codeNotMedia, "What is in this file's place on the server is not a video or a song.", 0, "file", f.Name())
	return true
}

// GET /v1/sources/{id}/attachments/{index}: an extracted font. The MKV names its own
// attachments' type, so anything that is not a font is served as an opaque download:
// an attachment tagged text/html or image/svg+xml must never run script on Roxy's origin.
func (s *Server) getAttachment(w http.ResponseWriter, r *http.Request) {
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil || src == nil {
		writeErrorCode(w, 404, codeFileGone, "This video is no longer in the library.")
		return
	}
	idx, ok := pathIndex(w, r)
	if !ok {
		return
	}
	for _, a := range src.Attachments {
		if a.Index != idx {
			continue
		}
		if a.ExtractedPath == "" {
			atts, ok := s.extractAttachments(w, r, src)
			if !ok {
				return
			}
			for _, b := range atts {
				if b.Index == idx {
					a = b
				}
			}
			if a.ExtractedPath == "" {
				writeError(w, 404, "attachment could not be extracted")
				return
			}
		}
		// Extracted fonts live in the attachment cache; nothing else is served from here.
		f, fi, err := s.openExtracted(a)
		if err != nil {
			writeError(w, 404, "attachment missing")
			return
		}
		defer f.Close()
		// Fonts are what attachments are for (the subtitles' typefaces), and nothing asks for
		// anything else: whatever else a file carries (a program, a page, an archive; the
		// library has chapter lists and subtitles riding along too) is not handed out from
		// the server's own address, whatever it is called.
		if !fontStart(f) {
			writeError(w, 404, "attachment is not a font")
			return
		}
		setAttachmentHeaders(w.Header(), a)
		sendFont(w, r, fi.ModTime(), f)
		return
	}
	writeError(w, 404, "attachment not found")
}

// sendFont sends a font, packed (gzip) for a client that takes it so: a TrueType font packs
// to about half, and a player away from home waits for them before its first picture (31 fonts,
// 10.5 MB, 45 s over a slow line; packed 5.4 MB). A part of it, a client that asks whether
// it changed, and a font that is packed already (WOFF) are served as the file is.
func sendFont(w http.ResponseWriter, r *http.Request, modified time.Time, f *os.File) {
	w.Header().Add("Vary", "Accept-Encoding")
	head := make([]byte, 4)
	n, _ := f.ReadAt(head, 0)
	packed := n == 4 && (string(head) == "wOFF" || string(head) == "wOF2")
	if packed || r.Method != http.MethodGet || r.Header.Get("Range") != "" || r.Header.Get("If-Modified-Since") != "" ||
		!web.AcceptsGzip(r.Header.Get("Accept-Encoding")) {
		http.ServeContent(w, r, "", modified, f)
		return
	}
	w.Header().Set("Content-Encoding", "gzip")
	w.Header().Set("Last-Modified", modified.UTC().Format(http.TimeFormat))
	z, _ := gzip.NewWriterLevel(w, 5)
	if _, err := io.Copy(z, f); err != nil {
		return // the client went away; without the end of the packed stream it is not taken for whole
	}
	_ = z.Close()
}

// setAttachmentHeaders: a font type from the allow-list (else octet-stream), no sniffing,
// always a download, and a CSP that forbids everything should a browser render it anyway.
// fontStart says whether a file begins as a font: TrueType, OpenType, a collection of
// them, WOFF, Type 1 or Embedded OpenType. Read where the file begins, leaving its place.
func fontStart(f io.ReaderAt) bool {
	head := make([]byte, 64)
	n, _ := f.ReadAt(head, 0)
	head = head[:n]
	for _, p := range []string{"\x00\x01\x00\x00", "OTTO", "true", "typ1", "ttcf", "wOFF", "wOF2", "\x80\x01", "%!PS-AdobeFont", "%!FontType1"} {
		if strings.HasPrefix(string(head), p) {
			return true
		}
	}
	return n >= 36 && string(head[34:36]) == "LP" // Embedded OpenType's magic number
}

func setAttachmentHeaders(h http.Header, a model.Attachment) {
	h.Set("Content-Type", attachmentMime(a.Mime, a.Filename))
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Content-Disposition", contentDisposition("attachment", safeAttachmentName(a.Filename)))
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
	h.Set("Cache-Control", "private, max-age=3600") // see trickplaySheet
}

var fontMimes = map[string]bool{
	"application/x-truetype-font":   true,
	"application/x-font-ttf":        true,
	"application/x-font-otf":        true,
	"application/vnd.ms-opentype":   true,
	"application/font-sfnt":         true,
	"application/font-woff":         true,
	"application/x-font-truetype":   true,
	"application/x-font-opentype":   true,
	"application/vnd.ms-fontobject": true,
}

var fontExts = map[string]string{
	".ttf": "font/ttf", ".otf": "font/otf", ".ttc": "font/collection", ".otc": "font/collection",
	".woff": "font/woff", ".woff2": "font/woff2",
}

// attachmentMime returns the attachment's declared type only when it is a font;
// everything else (and anything malformed) is application/octet-stream.
func attachmentMime(declared, filename string) string {
	m := strings.ToLower(strings.TrimSpace(declared))
	if i := strings.IndexByte(m, ';'); i >= 0 {
		m = strings.TrimSpace(m[:i])
	}
	if m != "" {
		for _, c := range m {
			if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '/' || c == '-' || c == '.' || c == '+') {
				return "application/octet-stream"
			}
		}
		if strings.Count(m, "/") == 1 && (strings.HasPrefix(m, "font/") && len(m) > len("font/") || strings.HasPrefix(m, "application/x-font-") || fontMimes[m]) {
			return m
		}
		return "application/octet-stream"
	}
	// No declared type: trust only a font extension (never mime.TypeByExtension, which
	// would happily answer text/html for "x.html").
	if t, ok := fontExts[strings.ToLower(filepath.Ext(filename))]; ok {
		return t
	}
	return "application/octet-stream"
}

func safeAttachmentName(name string) string {
	name = filepath.Base(strings.ReplaceAll(name, "\\", "/"))
	if name == "" || name == "." || name == "/" {
		return "attachment"
	}
	return name
}

// contentDisposition builds "<kind>; filename=..." with the name quoted and escaped (RFC
// 2231 filename*= for non-ASCII), so a quote or newline in a file name cannot break or
// add headers. Falls back to the bare kind if the name cannot be encoded.
func contentDisposition(kind, name string) string {
	name = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return -1
		}
		return r
	}, name)
	if v := mime.FormatMediaType(kind, map[string]string{"filename": name}); v != "" {
		return v
	}
	return kind
}

// GET /v1/sources/{id}/subtitles/{index}: a text subtitle track, byte for byte.
// Embedded tracks are extracted to the cache on first request; external sidecars are served directly.
func (s *Server) getSubtitle(w http.ResponseWriter, r *http.Request) {
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil || src == nil {
		writeErrorCode(w, 404, codeFileGone, "This video is no longer in the library.")
		return
	}
	idx, ok := pathIndex(w, r)
	if !ok {
		return
	}
	var st *model.MediaStream
	for i := range src.Streams {
		if src.Streams[i].Index == idx && src.Streams[i].Type == model.StreamSubtitle {
			st = &src.Streams[i]
			break
		}
	}
	if st == nil {
		writeError(w, 404, "subtitle stream not found")
		return
	}
	if !st.IsTextFormat {
		writeError(w, 415, "image subtitles are not served as files yet")
		return
	}
	var path string
	mime := st.Codec
	if probe.ConvertedToSRT(st.Codec) {
		mime = "subrip" // served converted (see probe.ConvertedToSRT)
	}
	sidecarCache := probe.SidecarCachePath(s.cfg.SubtitlesDir(), src.ID, *st)
	var f *os.File // the sidecar, opened and then checked
	if st.ExternalPath != "" && sidecarCache == "" {
		// A sidecar next to the media: must really be inside a media folder (a symlink to
		// /config/roxy.db is refused), checked of the file that was opened and is sent (a
		// name checked and then opened again could be another file by then, or a pipe
		// that never answers).
		var ok bool
		if f, ok = openMediaFile(w, r, st.ExternalPath); !ok {
			return
		}
		defer f.Close()
	} else {
		path = probe.EmbeddedCachePath(s.cfg.SubtitlesDir(), src.ID, *st)
		if sidecarCache != "" {
			// A track inside a .mks, or a SAMI file: extracted or converted into the cache
			// under the sidecar's time, so a replaced file is never served stale.
			path = sidecarCache
		}
		if _, err := os.Stat(path); err != nil {
			if len(src.Parts) == 0 {
				writeError(w, 404, "source has no file")
				return
			}
			input, index := "", st.Index
			var others []probe.TextTrack
			if st.ExternalPath != "" {
				p, ok := mediaFile(w, r, st.ExternalPath)
				if !ok {
					return
				}
				input, index = p, 0 // the sidecar's own (only) stream
				if st.ExternalIndex != nil {
					index = *st.ExternalIndex // a track inside a .mks
				}
			} else {
				video, ok := mediaFile(w, r, src.Parts[0].Path)
				if !ok {
					return
				}
				input = video
				others = otherTextTracks(s.cfg.SubtitlesDir(), src, st.Index)
			}
			// The file's other text tracks not copied yet come out of the same read of it:
			// ffmpeg reads the whole file for any one of them, and a player that changes
			// track (or the next start that picks another) would have it read again.
			tracks := append([]probe.TextTrack{{Index: index, Codec: st.Codec, Dst: path, Language: subtitleLanguage(*st), FrameRate: videoRate(src)}}, others...)
			if err := probe.EnsureTextSubtitles(r.Context(), s.ff, input, tracks)[0]; err != nil {
				serverError(w, r, err)
				return
			}
		}
	}
	if f == nil {
		// The server's own copy, in its own cache.
		var err error
		if f, err = os.Open(path); err != nil {
			writeError(w, 404, "subtitle file missing")
			return
		}
		defer f.Close()
	}
	fi, err := f.Stat()
	if err != nil || fi.IsDir() {
		writeError(w, 404, "subtitle file missing")
		return
	}
	w.Header().Set("Content-Type", subtitleMime(mime))
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if text, ok := subtitleAsUTF8(f, fi.Size(), subtitleLanguage(*st)); ok {
		sendSubtitle(w, r, fi.ModTime(), strings.NewReader(text))
		return
	}
	sendSubtitle(w, r, fi.ModTime(), f)
}

// sendSubtitle sends a subtitle file, packed (gzip) for a client that takes it so: a styled
// track whose songs are drawn letter by letter is 3 to 11 MB of text, waited for on a slow
// line before the first line shows, and packs to a tenth or less. A browser says so in
// Accept-Encoding. The app's player unpacks what it is sent and never says that it can, and
// asks for every file as "bytes=0-": the app says it in the address (?packed=1). A client
// that asks for a part, or whether the file changed, is served the file as it is.
func sendSubtitle(w http.ResponseWriter, r *http.Request, modified time.Time, content io.ReadSeeker) {
	w.Header().Add("Vary", "Accept-Encoding")
	part := r.Header.Get("Range")
	asked := r.URL.Query().Get("packed") == "1" && (part == "" || part == "bytes=0-") ||
		part == "" && web.AcceptsGzip(r.Header.Get("Accept-Encoding"))
	if !asked || r.Method != http.MethodGet || r.Header.Get("If-Modified-Since") != "" {
		http.ServeContent(w, r, "", modified, content)
		return
	}
	w.Header().Set("Content-Encoding", "gzip")
	w.Header().Set("Last-Modified", modified.UTC().Format(http.TimeFormat))
	z, _ := gzip.NewWriterLevel(w, 5)
	if _, err := io.Copy(z, content); err != nil {
		return // the client went away; without the end of the packed stream it is not taken for whole
	}
	_ = z.Close()
}

// subtitleAsUTF8 is the text of a subtitle file that is not UTF-8 (UTF-16, Windows-1252),
// made UTF-8, which is what it is sent as (charset=utf-8). It used to be sent byte for
// byte: the web reads a track as UTF-8 whatever it is (an accented letter or a curly
// quote of Windows-1252 came out as U+FFFD, UTF-16 as garbage between NULs), and the
// app's mpv, built without iconv, knows nothing but UTF-8 either. Text with no mark of
// UTF-16 is read in the code page of the track's language (lang: a Russian one in
// Windows-1251, a Korean one in CP949: probe.CodePageOf), else as the lyrics reader reads
// it (music.LyricsText: UTF-16, or Windows-1252). false: the file is sent as it is (UTF-8
// already, not text at all, or past the size an extracted track may have). f is read
// from its start and left there.
func subtitleAsUTF8(f *os.File, size int64, lang string) (string, bool) {
	defer func() { _, _ = f.Seek(0, io.SeekStart) }()
	if size <= 0 || size >= probe.MaxTextSubtitle || isUTF8Text(f) {
		return "", false
	}
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return "", false
	}
	b, err := io.ReadAll(io.LimitReader(f, probe.MaxTextSubtitle))
	if err != nil {
		return "", false
	}
	if cs := probe.CodePageOf(lang); cs != "" && !bytes.HasPrefix(b, []byte{0xFF, 0xFE}) && !bytes.HasPrefix(b, []byte{0xFE, 0xFF}) {
		if text, ok := probe.DecodeCodePage(b, cs); ok {
			return text, true
		}
	}
	return music.LyricsText(b)
}

// videoRate is the source's video frame rate (0 not known): what a MicroDVD sidecar's
// frames are counted at. Its display rate where it is known (a whole-millisecond
// Matroska declares 23.81 for 23.976: 0.7% off is ten seconds over an episode).
func videoRate(src *model.MediaSource) float64 {
	for _, v := range src.Streams {
		if v.Type == model.StreamVideo && !v.IsExternal {
			if v.DisplayFPS > 0 {
				return v.DisplayFPS
			}
			return v.FPS
		}
	}
	return 0
}

// subtitleLanguage is the language a subtitle track's text is read in: its tag (a
// sidecar's name says it: "Film.ru.srt"), else the one read from its text.
func subtitleLanguage(st model.MediaStream) string {
	if l := strings.TrimSpace(st.Language); l != "" && l != "und" {
		return l
	}
	return st.DetectedLanguage
}

// isUTF8Text reads r through: valid UTF-8 with no NUL in it (a NUL is UTF-16 without its
// mark, or no text). A read that fails says yes: the file is then sent as it is.
func isUTF8Text(r io.Reader) bool {
	buf := make([]byte, 64<<10)
	var carry []byte // the start of a character cut by the end of the last read
	for {
		n, err := r.Read(buf)
		chunk := append(carry, buf[:n]...)
		carry = nil
		if bytes.IndexByte(chunk, 0) >= 0 {
			return false
		}
		cut := len(chunk)
		for back := 1; back <= 3 && back <= len(chunk); back++ {
			if c := chunk[len(chunk)-back]; c >= 0xC0 { // a character's first byte
				if !utf8.FullRune(chunk[len(chunk)-back:]) {
					cut = len(chunk) - back
				}
				break
			} else if c < 0x80 {
				break
			}
		}
		if err != nil {
			return err != io.EOF || utf8.Valid(chunk)
		}
		if !utf8.Valid(chunk[:cut]) {
			return false
		}
		carry = append([]byte(nil), chunk[cut:]...)
	}
}

// subtitlesAlongside is how many of a file's other text tracks are copied out with the one
// a player asked for (each is an output of the same ffmpeg run; real releases carry a few
// dozen at the most, the number is the file's own word).
const subtitlesAlongside = 31

// otherTextTracks are the embedded text tracks of src, but the one numbered asked, that
// have no copy in the cache yet: at most subtitlesAlongside of them.
func otherTextTracks(subtitlesDir string, src *model.MediaSource, asked int) []probe.TextTrack {
	var out []probe.TextTrack
	for _, o := range src.Streams {
		if len(out) >= subtitlesAlongside {
			break
		}
		if o.Type != model.StreamSubtitle || !o.IsTextFormat || o.IsExternal || o.Index == asked {
			continue
		}
		dst := probe.EmbeddedCachePath(subtitlesDir, src.ID, o)
		if dst == "" {
			continue
		}
		if _, err := os.Stat(dst); err == nil {
			continue
		}
		out = append(out, probe.TextTrack{Index: o.Index, Codec: o.Codec, Dst: dst})
	}
	return out
}

func containerMime(c string) string {
	switch c {
	case "mkv":
		return "video/x-matroska"
	case "webm":
		return "video/webm"
	case "mp4", "m4v":
		return "video/mp4"
	case "mov":
		return "video/quicktime"
	case "avi":
		return "video/x-msvideo"
	case "ts":
		return "video/mp2t"
	}
	return "application/octet-stream"
}

func subtitleMime(codec string) string {
	switch codec {
	case "ass", "ssa":
		return "text/x-ssa; charset=utf-8"
	case "subrip", "srt":
		return "application/x-subrip; charset=utf-8"
	case "webvtt", "vtt":
		return "text/vtt; charset=utf-8"
	}
	return "text/plain; charset=utf-8"
}

// pathIndex reads the {index} URL part: a track or attachment number, 0 or more. Anything
// else is a 400. It used to be parsed with the error ignored, so "abc" (or any typo) read
// as index 0 and could serve track 0 instead of being refused.
func pathIndex(w http.ResponseWriter, r *http.Request) (int, bool) {
	idx, err := strconv.Atoi(chi.URLParam(r, "index"))
	if err != nil || idx < 0 {
		writeError(w, 400, "invalid index")
		return 0, false
	}
	return idx, true
}
