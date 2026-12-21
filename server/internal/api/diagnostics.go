package api

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"regexp"
	"sync"
	"unicode"

	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
)

// maxCrashBody is the most of a crash report's request that is read. The app sends up to
// 60 000 characters of report, which JSON escaping (every line break and tab of a stack
// trace is two bytes) can double; the 16 KB this used to be cut most real reports short,
// they were refused as invalid, and the app (which keeps a report until it is accepted)
// sent the same one at every start.
const maxCrashBody = 256 << 10

// crashReports: a few crash reports in a burst, then one a minute, for each device (its
// sign-in, else its address). An app sends the one report of its last run when it starts
// and keeps one that was refused for its next start; a report may be 256 KB, so the
// general limit (20 a second) let a looping device write 5 MB a second to the log.
var crashReports = sync.OnceValue(func() *rateLimiter { return newRateLimiter(1.0/60, 5) })

// POST /v1/diagnostics/crash {report}: an app's crash from its previous run, logged so
// it can be read from the server's log (docker logs roxy | grep "client crash").
func (s *Server) clientCrash(w http.ResponseWriter, r *http.Request) {
	if !crashReports().allow(reporter(r)) {
		w.Header().Set("Retry-After", "60") // one a minute, after a burst of five
		writeErrorCode(w, http.StatusTooManyRequests, "rate_limited", "too many crash reports")
		return
	}
	var body struct {
		Report string `json:"report"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, maxCrashBody)).Decode(&body); err != nil || body.Report == "" {
		writeError(w, 400, "invalid request body")
		return
	}
	user := ""
	if p := auth.PrincipalFrom(r.Context()); p != nil && p.User != nil {
		user = p.User.Name
	}
	slog.Error("client crash", "user", user, "from", auth.RemoteIP(r), "report", body.Report)
	w.WriteHeader(204)
}

// maxStartBody is the most of a start report that is read: it is a few hundred bytes.
const maxStartBody = 4 << 10

// startStepMax: a step later than this after the press is not a start being timed.
const startStepMax = 10 * 60 * 1000

// startReports: a few start reports in a burst, then one each 2 s, for each device (its
// sign-in, else its address): what real plays need many times over, where the general limit
// (20 a second) let a looping device write twenty lines a second to the log.
// Made at the first report (a limiter sweeps its buckets on a goroutine of its own).
var startReports = sync.OnceValue(func() *rateLimiter { return newRateLimiter(0.5, 10) })

// POST /v1/diagnostics/start: how long a video took to start on an app and where the time
// went, from the press: its file's facts known, its fonts at hand (when they come apart),
// the file asked for, open, and its picture moving (ms; a step that did not happen is left
// out). Logged, so a start can be read from the server's log (docker logs roxy | grep
// "player start"): the device's own timings, from every play.
func (s *Server) clientStart(w http.ResponseWriter, r *http.Request) {
	if !startReports().allow(reporter(r)) {
		w.Header().Set("Retry-After", "2") // one every two seconds, after a burst of ten
		writeErrorCode(w, http.StatusTooManyRequests, "rate_limited", "too many start reports")
		return
	}
	var body struct {
		ItemID    string `json:"itemId"`
		Way       string `json:"way"`       // apart | file | local | transcode
		Via       string `json:"via"`       // home | tailscale | other
		Device    string `json:"device"`    // the app's own word for what it runs on
		ResumeSec int    `json:"resumeSec"` // where it began
		FactsMs   *int64 `json:"factsMs"`
		FontsMs   *int64 `json:"fontsMs"`
		LoadMs    *int64 `json:"loadMs"`
		LoadedMs  *int64 `json:"loadedMs"`
		PlayingMs *int64 `json:"playingMs"`
		// A start that did not happen: the app's short word for why (the refusal's code,
		// "http 503", "timeout"), and the reference the server's refusal carried
		// (X-Roxy-Ref), so this line and the refusal's own are found together.
		Failed string `json:"failed"`
		Ref    string `json:"ref"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, maxStartBody)).Decode(&body); err != nil || body.ItemID == "" {
		writeError(w, 400, "invalid request body")
		return
	}
	attrs := []any{"way", oneOf(body.Way, "apart", "file", "local", "transcode"), "via", oneOf(body.Via, "home", "tailscale", "other"),
		"device", printable(body.Device, 40), "resume", max(body.ResumeSec, 0)}
	if body.Failed != "" {
		attrs = append(attrs, "failed", printable(body.Failed, 60))
	}
	if refShape.MatchString(body.Ref) {
		attrs = append(attrs, "ref", body.Ref)
	}
	for _, step := range []struct {
		name string
		ms   *int64
	}{{"facts", body.FactsMs}, {"fonts", body.FontsMs}, {"load", body.LoadMs}, {"loaded", body.LoadedMs}, {"playing", body.PlayingMs}} {
		if step.ms != nil && *step.ms >= 0 && *step.ms <= startStepMax {
			attrs = append(attrs, step.name, *step.ms)
		}
	}
	item := ""
	if it, err := s.store.GetItem(r.Context(), body.ItemID); err == nil && it != nil {
		item = it.Title
		// An episode by its show too: a title alone ("What's Been Built Up") says little.
		series := it.SeriesTitle
		if series == "" && it.Type == model.TypeEpisode && it.ParentID != nil {
			if refs, err := s.store.SeriesForSeasons(r.Context(), []string{*it.ParentID}); err == nil {
				series = refs[*it.ParentID].Title
			}
		}
		if series != "" {
			item = series + " / " + it.Title
		}
	}
	user := ""
	if p := auth.PrincipalFrom(r.Context()); p != nil && p.User != nil {
		user = p.User.Name
	}
	slog.Info("player start", append([]any{"user", user, "item", printable(item, 80)}, attrs...)...)
	w.WriteHeader(204)
}

// refShape is a reference as the server makes them (fault.Ref): anything else a start
// report names is not written to the log.
var refShape = regexp.MustCompile(`^[0-9a-f]{8}$`)

// reporter is who a report is counted for: the device signed in, else the address.
func reporter(r *http.Request) string {
	if p := auth.PrincipalFrom(r.Context()); p != nil && p.DeviceID != "" {
		return "device:" + p.DeviceID
	}
	return auth.RemoteIP(r)
}

// oneOf is v when it is one of the words, else "other".
func oneOf(v string, words ...string) string {
	for _, w := range words {
		if v == w {
			return v
		}
	}
	return "other"
}

// printable is s with anything but printable letters left out, at most n runes long.
func printable(s string, n int) string {
	out := make([]rune, 0, len(s))
	for _, r := range s {
		if len(out) == n {
			break
		}
		if unicode.IsPrint(r) {
			out = append(out, r)
		}
	}
	return string(out)
}
