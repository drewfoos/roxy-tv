package api

import (
	"context"
	"fmt"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"log/slog"
	"net/http"
	"strings"
	"sync/atomic"
	"time"
)

// ffmpegWaitDelay bounds the wait for ffmpeg once it has been told to stop.
const ffmpegWaitDelay = 5 * time.Second

// pipeStall is how long the player may take to accept the next piece of the stream. One
// that stops reading but keeps the connection open (paused with its buffer full, a phone
// whose app was put away) used to hold ffmpeg, and the transcode slot, for as long as
// the connection lived: four of those and no one could transcode. Past it the stream is
// ended; Roxy's player reopens it where it was when playback goes on (a stream that ends
// well before the end of the file is a dropped connection to it). A variable for tests.
var pipeStall = 10 * time.Minute

// pipeSilenceFirst and pipeSilence are how long ffmpeg may send nothing while the stream
// waits for it: before its first bytes (it opens the file, seeks, starts its encoder and
// writes the header: a second or two), and between two reads afterwards (it runs faster
// than playback). An ffmpeg that sent nothing was never ended: a GPU that stalled in the
// middle of an encode held every conversion, and its place, until each player gave up,
// with no word in the log but an ordinary end, and nothing tried again on the CPU. Past
// the limit the run is ended and counted as a failure of ffmpeg's, so a conversion's
// encoder is tested again and, when nothing has gone out yet, the CPU takes over in the
// same answer (transcodeStream). Only time spent waiting for ffmpeg counts: a player
// that is slow to read is pipeStall's business. Variables for tests.
var (
	pipeSilenceFirst = 30 * time.Second
	pipeSilence      = 60 * time.Second
)

// streamType is the Content-Type of what ffmpeg writes with args: the last -f is its
// output's format (fragmented MP4 for a browser that asked for it, else Matroska).
func streamType(args []string) string {
	for i := len(args) - 2; i >= 0; i-- {
		if args[i] == "-f" {
			if args[i+1] == "mp4" {
				return "video/mp4"
			}
			break
		}
	}
	return "video/x-matroska"
}

// pipeFFmpeg runs ffmpeg with args and streams its stdout to the player as Matroska,
// returning once ffmpeg has exited. what ("transcode", "remux") and attrs label the logs.
//
// A failed write (the player stopped or seeked away) kills ffmpeg at once. It used to
// only stop reading and then wait for ffmpeg, which relied on the request context being
// cancelled: when it was not, ffmpeg blocked writing into the full pipe, the wait never
// returned, and the transcode slot stayed taken; a few of those and no one could start
// a transcode. WaitDelay caps the wait in any case.
//
// The answer says how many bytes went out and whether ffmpeg itself failed (it ended in
// an error, or sent nothing for too long, with the player still there), so the caller
// can try another way.
func (s *Server) pipeFFmpeg(w http.ResponseWriter, r *http.Request, what string, args []string, attrs ...any) (sent int64, failed bool) {
	return s.pipe(w, r, what, args, false, attrs)
}

// pipeAgain is pipeFFmpeg for an answer that has begun: a first ffmpeg gave nothing and
// failed, and this one takes its place. The player sees one answer.
func (s *Server) pipeAgain(w http.ResponseWriter, r *http.Request, what string, args []string, attrs ...any) (sent int64, failed bool) {
	return s.pipe(w, r, what, args, true, attrs)
}

func (s *Server) pipe(w http.ResponseWriter, r *http.Request, what string, args []string, begun bool, attrs []any) (sent int64, failed bool) {
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	// Every input with what it may be opened through and read as, whoever made the command
	// (its callers do it too: applied twice it is the same).
	cmd := ffmpeg.Command(ctx, s.ff.FFmpeg, ffmpeg.LocalInputs(args)...)
	cmd.WaitDelay = ffmpegWaitDelay
	stderr := &tailBuffer{max: 64 << 10} // only the end is logged; a chatty ffmpeg cannot grow it
	cmd.Stderr = stderr
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		if !begun {
			serverError(w, r, err)
		}
		return 0, true
	}
	began := time.Now()
	if err := cmd.Start(); err != nil {
		if !begun {
			serverError(w, r, fmt.Errorf("starting ffmpeg: %w", err))
		}
		return 0, true
	}
	slog.Info(what+": start", attrs...)
	if !begun {
		w.Header().Set("Content-Type", streamType(args))
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(200)
	}
	buf := make([]byte, 256*1024)
	flusher, _ := w.(http.Flusher)
	rc := http.NewResponseController(w)
	// The stream is ended from outside (its client's next conversion took its place, see
	// conversions.begin; the server stops): a player that holds the connection open and
	// reads nothing would keep this handler in its write, and the conversion's place with
	// it, until pipeStall. The write is given up now.
	defer context.AfterFunc(ctx, func() { _ = rc.SetWriteDeadline(time.Now()) })()
	// The silence limit runs only while this waits for ffmpeg (see pipeSilence). Past it
	// ffmpeg is killed and its output closed, which ends the read even when the process
	// cannot die at once (stuck in a driver). Not by cancelling ctx: that would cut the
	// answer's connection, which the CPU's run may still use.
	var silenced atomic.Bool
	silence := pipeSilenceFirst
	quiet := time.AfterFunc(silence, func() {
		silenced.Store(true)
		_ = cmd.Process.Kill()
		_ = stdout.Close()
	})
	defer quiet.Stop()
	playerGone := false
	// The conversion's entry hears when the stream waits for its player: one that waits
	// long gives way to a new conversion (conversions.giveWay).
	conv := conversionOf(ctx)
	for {
		n, rerr := stdout.Read(buf)
		quiet.Stop()
		if n > 0 {
			_ = rc.SetWriteDeadline(time.Now().Add(pipeStall)) // not supported by every writer: then no limit
			// Looked at after the deadline was set: an ending that comes from here on
			// cuts the write short itself.
			if ctx.Err() != nil {
				playerGone = true
				break
			}
			conv.writing(true)
			if _, werr := w.Write(buf[:n]); werr != nil {
				conv.writing(false)
				playerGone = true
				cancel() // stop ffmpeg now; nothing reads its output any more
				break
			}
			sent += int64(n)
			if flusher != nil {
				flusher.Flush()
			}
			conv.writing(false)
		}
		if rerr != nil {
			break
		}
		if sent > 0 {
			silence = pipeSilence
		}
		quiet.Reset(silence)
	}
	werr := cmd.Wait()
	playerThere := !playerGone && r.Context().Err() == nil
	if silenced.Load() {
		slog.Warn(what+": ffmpeg sent nothing for "+silence.String()+"; it was stopped", append(attrs, "bytes", sent)...)
		return sent, playerThere
	}
	if playerThere && stderr.Len() > 0 {
		slog.Warn(what+": ffmpeg", append(attrs, "err", strings.TrimSpace(tailString(stderr.String(), 600)))...)
	}
	slog.Info(what+": end", append(attrs, "bytes", sent, "took", time.Since(began).Round(time.Second))...)
	return sent, playerThere && werr != nil
}
