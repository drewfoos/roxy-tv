// Package trickplay generates seek-preview thumbnails ("trickplay", "BIF", "scrubbing
// thumbnails"): one small frame every IntervalMs tiled into JPEG sheets plus a manifest,
// per media source. Clients show the tile for the hovered time above the seek bar.
//
// Generation decodes keyframes only (-skip_frame nokey), so a 25-minute HEVC episode
// takes seconds, not minutes. ffmpeg writes one small picture per keyframe with its time
// and the sheets are put together here, because a decoder fed keyframes alone hands
// them out in the wrong order (see keyframes). One worker, lowest priority: it runs
// after ingest and a missing set is requested lazily by the API.
package trickplay

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/roxy-media/roxy/server/internal/room"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
	"io"
	"log/slog"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
	"github.com/roxy-media/roxy/server/internal/transcode"
)

const (
	IntervalMs = 10_000
	TileWidth  = 320
	Columns    = 10
	Rows       = 10
	queueSize  = 4096
	redoSize   = 16384

	// generatorVersion goes into the note left for a file whose previews could not be
	// made. Raise it when generation changes in a way that could make such a file work:
	// notes from another version are ignored, so every one of them is tried again.
	generatorVersion = 2
	// manifestVersion goes into each manifest. Raise it when generation changes in a way
	// that makes better sheets from the same file: sheets from an older version (or from
	// before there was one) are still served, and are made again in the background,
	// behind the files that have none.
	manifestVersion = 1
	// failureAttempts is how many failed tries (an hour or a restart apart) it takes
	// before a file is left alone: one failure may be this machine's (a full disk).
	failureAttempts = 3
	// failureLife is how long that note stops new attempts while the file stays as it is.
	failureLife = 30 * 24 * time.Hour
	// fillBudget and slowGrab bound the single frames fetched by seeking (see fillGaps):
	// all of them together, and one that says seeking in this file is slow.
	fillBudget = time.Minute
	slowGrab   = 3 * time.Second
)

// Manifest describes the sheets of one source. Served as JSON.
type Manifest struct {
	Version    int    `json:"version,omitempty"` // manifestVersion of the generator that made the sheets
	IntervalMs int    `json:"intervalMs"`
	Width      int    `json:"width"`  // tile width
	Height     int    `json:"height"` // tile height
	Columns    int    `json:"columns"`
	Rows       int    `json:"rows"`
	Count      int    `json:"count"`  // number of tiles overall
	Sheets     int    `json:"sheets"` // number of sheet images (0-based: /trickplay/{n})
	Generated  string `json:"generatedAt"`
	// ToneMaps: made by a generator that tone-maps an HDR picture (where its ffmpeg can).
	// An HDR file's sheets made before it are made again (see current).
	ToneMaps bool `json:"toneMaps,omitempty"`
}

type Service struct {
	store *store.Store
	ff    *ffmpeg.FFmpeg
	cfg   *config.Config

	queue   chan string // sources with no sheets
	redo    chan string // sources whose sheets an older generator made: after the queue
	mu      sync.Mutex
	pending map[string]bool // queued or being made
	running string          // the source being made now
	again   map[string]bool // Regenerate asked for while the source was being made
	failed  map[string]time.Time
	hdr     map[string]bool // sources whose pictures are tone-mapped (as of the last sweep)
	// Sources asked for while their channel was full, in order (under mu): next moves
	// them in as it takes. They were dropped, without a word. Bounded by the library: a
	// source waits once (pending).
	queueOver, redoOver []string
	// remake: Library > Refresh > Trickplay asked for the source. Its sheets are removed
	// when it is taken up, not when it is asked for (they were removed first, and a
	// source the full queue then dropped had no previews until the next restart).
	remake map[string]bool
	// sweptAt is when SweepMissing last began (SweepAfterScans).
	sweptAt time.Time
}

func New(st *store.Store, ff *ffmpeg.FFmpeg, cfg *config.Config) *Service {
	return &Service{store: st, ff: ff, cfg: cfg, queue: make(chan string, queueSize), redo: make(chan string, redoSize), pending: map[string]bool{}, again: map[string]bool{}, failed: map[string]time.Time{}, remake: map[string]bool{}}
}

// pushLocked puts a source in line (mu held): into ch while it has room and nothing
// waits in over, else at the end of over.
func pushLocked(ch chan string, over *[]string, id string) {
	if len(*over) == 0 {
		select {
		case ch <- id:
			return
		default:
		}
	}
	*over = append(*over, id)
}

// refillLocked moves what waits in over into ch while it has room (mu held).
func refillLocked(ch chan string, over *[]string) {
	for len(*over) > 0 {
		select {
		case ch <- (*over)[0]:
			*over = (*over)[1:]
		default:
			return
		}
	}
	*over = nil
}

func (s *Service) dir(sourceID string) string {
	return filepath.Join(s.cfg.TrickplayDir(), sourceID)
}

func (s *Service) manifestPath(sourceID string) string {
	return filepath.Join(s.dir(sourceID), "manifest.json")
}

// SheetPath is the file for sheet n (0-based) of a source.
func (s *Service) SheetPath(sourceID string, n int) string {
	return filepath.Join(s.dir(sourceID), fmt.Sprintf("sheet_%03d.jpg", n+1))
}

// Manifest returns the generated manifest, or nil when none exists yet.
func (s *Service) Manifest(sourceID string) *Manifest {
	b, err := os.ReadFile(s.manifestPath(sourceID))
	if err != nil {
		return nil
	}
	var m Manifest
	if json.Unmarshal(b, &m) != nil {
		return nil
	}
	return &m
}

func (s *Service) Start(ctx context.Context) {
	safe.Work("previews", func() {
		// safe: each source is made under safe.Do (work), and noted failed when it panics
		for {
			id, ok := s.next(ctx)
			if !ok {
				return
			}
			s.work(ctx, id)
		}
	})
}

// work makes one queued source's thumbnails. The source stays pending until they are
// done (pending is "queued or being made"), and a Regenerate that came meanwhile is
// honoured afterwards: the run in progress started before it was asked for, maybe on
// the file as it was before it was replaced.
func (s *Service) work(ctx context.Context, id string) {
	s.mu.Lock()
	s.running = id
	remake := s.remake[id]
	delete(s.remake, id)
	s.mu.Unlock()
	if remake {
		// Asked to be made again (Regenerate): the old sheets go now that it is its turn.
		safefs.RemoveAll(s.dir(id))
	}
	// Nobody waits for previews: see ffmpeg.Background. A panic is noted as the file's
	// failure, for good (until the file or the generator changes): it would be met again
	// at every start's sweep.
	if err := safe.Do("previews", id, func() { s.attempt(ffmpeg.Background(ctx), id) }); err != nil {
		s.notePanic(ctx, id, err)
	}
	s.mu.Lock()
	s.running = ""
	delete(s.pending, id)
	again := s.again[id]
	delete(s.again, id)
	s.mu.Unlock()
	if again && ctx.Err() == nil {
		s.Regenerate(id)
	}
}

// next waits for the next source to work on: one with no sheets at all before one whose
// sheets are only old. It reports false when the server is stopping.
func (s *Service) next(ctx context.Context) (string, bool) {
	id, ok := s.nextIn(ctx)
	if ok {
		s.mu.Lock()
		refillLocked(s.queue, &s.queueOver)
		refillLocked(s.redo, &s.redoOver)
		s.mu.Unlock()
	}
	return id, ok
}

func (s *Service) nextIn(ctx context.Context) (string, bool) {
	select {
	case <-ctx.Done():
		return "", false
	case id := <-s.queue:
		return id, true
	default:
	}
	select {
	case <-ctx.Done():
		return "", false
	case id := <-s.queue:
		return id, true
	case id := <-s.redo:
		return id, true
	}
}

// current reports whether a manifest's sheets are this generator's.
func current(m *Manifest) bool { return m != nil && m.Version >= manifestVersion }

// currentFor is current for the source's own sheets: those of an HDR file must also have
// been tone-mapped (they were grey and washed out before), which is not worth making every
// other file's again for (manifestVersion).
func (s *Service) currentFor(sourceID string, m *Manifest) bool {
	if !current(m) {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return m.ToneMaps || !s.hdr[sourceID]
}

// notePanic notes a source whose previews panicked the generator as failed: in memory, and
// on disk with every attempt used up, so that no sweep tries it again until the file, or
// the generator, changes.
func (s *Service) notePanic(ctx context.Context, id string, err error) {
	s.mu.Lock()
	s.failed[id] = time.Now()
	s.mu.Unlock()
	src, gerr := s.store.GetSource(ctx, id)
	if gerr != nil || src == nil || len(src.Parts) == 0 {
		return
	}
	path, perr := safefs.MediaPath(src.Parts[0].Path)
	if perr != nil {
		return
	}
	s.noteFailure(id, &sourceError{path: path, err: err, final: true})
}

// testHookAttempt, when set (tests), is called as an attempt begins.
var testHookAttempt func(id string)

// attempt generates one source's thumbnails and remembers a failure: for an hour in
// memory whatever it was, and in a note on disk when it was the file's own.
func (s *Service) attempt(ctx context.Context, id string) {
	if testHookAttempt != nil {
		testHookAttempt(id)
	}
	if s.currentFor(id, s.Manifest(id)) {
		return // made while this waited in the queue (asked for twice)
	}
	before := s.fileMark(ctx, id)
	err := s.generate(ctx, id)
	if ctx.Err() != nil { // stopping the server is not the file's fault
		return
	}
	if after := s.fileMark(ctx, id); before != "" && after != before {
		// The file was replaced while its previews were being made (a re-download at the
		// same path): what was made shows the old file, or failed on a half-written one.
		// Neither is kept or counted; it is made again from the file as it is now (work).
		// Before, the old file's previews stayed for good: the new file's own request to
		// be queued was refused, the run being "in progress".
		s.mu.Lock()
		s.again[id] = true
		s.mu.Unlock()
		return
	}
	if err == nil {
		return
	}
	slog.Warn("trickplay: generation failed", "source", id, "err", err)
	s.mu.Lock()
	s.failed[id] = time.Now()
	s.mu.Unlock()
	var bad *sourceError
	if errors.As(err, &bad) {
		s.noteFailure(id, bad)
	}
}

// fileMark is what tells a source's file from the one that replaced it at the same
// path, "" when it cannot be read: its size and time, and where the system gives them
// (fileSerial) its file number and change time. Size and time alone miss a replacement
// of the same length whose time was carried over (a copy that keeps times, a download
// client that sets the release's own). A file moved into place has another number; one
// rewritten in place has a new change time, which no program can set.
func (s *Service) fileMark(ctx context.Context, sourceID string) string {
	src, err := s.store.GetSource(ctx, sourceID)
	if err != nil || src == nil || len(src.Parts) == 0 {
		return ""
	}
	path, err := safefs.MediaPath(src.Parts[0].Path)
	if err != nil {
		return ""
	}
	fi, err := os.Stat(path)
	if err != nil {
		return ""
	}
	return fmt.Sprintf("%d:%d:%s", fi.Size(), fi.ModTime().UnixNano(), fileSerial(fi))
}

// sourceError is a failure that is the media file's own (ffmpeg could not read it, or
// got no picture out of it), as opposed to one of this server's (a full disk, a
// database error). Only these are remembered across restarts.
type sourceError struct {
	path string
	err  error
	// final: no further attempt can go otherwise (the generator panicked on the file).
	final bool
}

func (e *sourceError) Error() string { return e.err.Error() }
func (e *sourceError) Unwrap() error { return e.err }

// failure is the note kept beside the sheets' folders for a file whose previews could
// not be made, so it is not decoded again at every start: the list in memory was all
// there was, and a file like that was retried by every restart's sweep, forever. After
// failureAttempts tries the file is left alone until it changes, the generator does
// (Version), or the note grows old.
type failure struct {
	Version  int    `json:"version"`
	Path     string `json:"path"`
	Size     int64  `json:"size"`
	ModTime  int64  `json:"modTime"` // unix nanoseconds
	Attempts int    `json:"attempts"`
	Reason   string `json:"reason"`
	At       string `json:"at"` // the last attempt
	// Serial is the file's device, number and change time (fileSerial), where the system
	// gives them: rights put right (chmod) change neither the size nor the time, but they
	// do change this, and the file is tried again.
	Serial string `json:"serial,omitempty"`
}

func (s *Service) failurePath(sourceID string) string {
	return FailureNote(s.cfg, sourceID)
}

// FailureNote is where the note about a source's failed previews is kept. The library
// removes it with the source's other caches when the file is replaced.
func FailureNote(cfg *config.Config, sourceID string) string {
	return filepath.Join(cfg.TrickplayDir(), sourceID+".failed")
}

// readFailure returns the note about a source if it still applies: written by this
// generator, about the file as it is now, not too long ago. One that does not is removed.
func (s *Service) readFailure(sourceID string) *failure {
	p := s.failurePath(sourceID)
	b, err := os.ReadFile(p)
	if err != nil {
		return nil
	}
	var f failure
	if json.Unmarshal(b, &f) == nil && f.Version == generatorVersion {
		at, _ := time.Parse(time.RFC3339, f.At)
		if fi, err := os.Stat(f.Path); err == nil && fi.Size() == f.Size && fi.ModTime().UnixNano() == f.ModTime && time.Since(at) < failureLife &&
			(f.Serial == "" || f.Serial == fileSerial(fi)) {
			return &f
		}
	}
	safefs.Remove(p)
	return nil
}

func (s *Service) noteFailure(sourceID string, e *sourceError) {
	// The file is not there (an unmounted drive), or cannot be opened (its rights taken
	// away, an I/O error): nothing was learnt about the file itself. Such a failure was
	// noted, and three of them left the file without previews for 30 days, also after
	// its rights were put right, which changes neither its size nor its time.
	f, fi, err := safefs.OpenRegular(e.path)
	if err != nil {
		return
	}
	_ = f.Close()
	attempts := 1
	if old := s.readFailure(sourceID); old != nil && old.Path == e.path {
		attempts = old.Attempts + 1
	}
	if e.final {
		attempts = max(attempts, failureAttempts)
	}
	reason := e.Error()
	if len(reason) > 500 {
		reason = reason[:500]
	}
	b, _ := json.MarshalIndent(failure{Version: generatorVersion, Path: e.path, Size: fi.Size(), ModTime: fi.ModTime().UnixNano(),
		Attempts: attempts, Reason: reason, At: time.Now().UTC().Format(time.RFC3339), Serial: fileSerial(fi)}, "", "  ")
	if err := safefs.MkdirAll(s.cfg.TrickplayDir(), 0o755); err != nil {
		return
	}
	if err := safefs.WriteFile(s.failurePath(sourceID), b, 0o644); err != nil {
		slog.Warn("trickplay: could not note the failure", "source", sourceID, "err", err)
	}
}

// failedBefore reports whether this very file has failed with this generator often
// enough to be left alone.
func (s *Service) failedBefore(sourceID string) bool {
	f := s.readFailure(sourceID)
	return f != nil && f.Attempts >= failureAttempts
}

// Failed reports whether generating a source's thumbnails failed: within the last hour,
// or earlier for the file as it still is (Enqueue will not try again).
func (s *Service) Failed(sourceID string) bool {
	s.mu.Lock()
	t, ok := s.failed[sourceID]
	s.mu.Unlock()
	return (ok && time.Since(t) < time.Hour) || s.failedBefore(sourceID)
}

// Enqueue schedules generation for a source unless it already has this generator's
// sheets, is queued, or failed (within the last hour, or before as the same file). A
// source with an older generator's sheets waits behind those with none, and its old
// sheets are served until the new ones replace them. It reports whether the source was
// queued.
func (s *Service) Enqueue(sourceID string) bool {
	if sourceID == "" {
		return false
	}
	m := s.Manifest(sourceID)
	if s.currentFor(sourceID, m) || s.failedBefore(sourceID) {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.pending[sourceID] {
		return false
	}
	if t, ok := s.failed[sourceID]; ok && time.Since(t) < time.Hour {
		return false
	}
	s.pending[sourceID] = true
	if m != nil {
		pushLocked(s.redo, &s.redoOver, sourceID)
	} else {
		pushLocked(s.queue, &s.queueOver, sourceID)
	}
	return true
}

// Regenerate makes a source's thumbnails again (Library > Refresh > Trickplay), e.g.
// after the file was replaced or the sheets came out wrong. It is queued at once, ahead
// of the remakes, and its old sheets are removed when its turn comes (work); until then
// they are served as they are.
func (s *Service) Regenerate(sourceID string) {
	if sourceID == "" {
		return
	}
	s.mu.Lock()
	if s.running == sourceID {
		// Being made right now, from before this was asked: its sheets must not be
		// removed under it, nor kept. Made again once it is done (work).
		s.again[sourceID] = true
		s.mu.Unlock()
		return
	}
	delete(s.failed, sourceID)
	s.remake[sourceID] = true
	if !s.pending[sourceID] { // (one waiting its turn is made from the file as it is then)
		s.pending[sourceID] = true
		pushLocked(s.queue, &s.queueOver, sourceID)
	}
	s.mu.Unlock()
	safefs.Remove(s.failurePath(sourceID)) // a failure noted before is not held against it
}

// SweepMissing enqueues every source without a manifest, and every one whose sheets an
// older generator made (startup, and after scans: SweepAfterScans). Sources that are not
// tried again (they failed as the file they still are) are not counted.
func (s *Service) SweepMissing(ctx context.Context) {
	s.mu.Lock()
	s.sweptAt = time.Now()
	s.mu.Unlock()
	ids, err := s.store.AllSourceIDs(ctx)
	if err != nil {
		return
	}
	if hdr, err := s.store.ToneMappedSourceIDs(ctx); err == nil {
		s.mu.Lock()
		s.hdr = map[string]bool{}
		for _, id := range hdr {
			s.hdr[id] = true
		}
		s.mu.Unlock()
	}
	n, old := 0, 0
	for _, id := range ids {
		had := s.Manifest(id) != nil
		if s.Enqueue(id) {
			if had {
				old++
			} else {
				n++
			}
		}
	}
	if n > 0 || old > 0 {
		slog.Info("trickplay: queued", "sources", n, "remakes", old)
	}
}

// SweepAfterScans runs SweepMissing once each full library scan is over (scanned says
// when the last one ended; the library's ScanStatus), unless a sweep began after it
// (the one after the first scan at start). The comment above always said "after scans";
// only the start swept: previews a scan's files did not get queued for (a source that
// failed an hour before, sheets lost from the cache) waited for the next restart. It
// returns when ctx ends.
func (s *Service) SweepAfterScans(ctx context.Context, scanned func() time.Time) {
	t := time.NewTicker(scanLookEvery)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		last := scanned()
		s.mu.Lock()
		due := !last.IsZero() && last.After(s.sweptAt)
		s.mu.Unlock()
		if due {
			_ = safe.Do("previews: the sweep after a scan", nil, func() { s.SweepMissing(ctx) })
		}
	}
}

// scanLookEvery is how often SweepAfterScans asks whether a scan has ended (a variable
// for tests).
var scanLookEvery = time.Minute

func (s *Service) generate(ctx context.Context, sourceID string) (err error) {
	src, err := s.store.GetSource(ctx, sourceID)
	if err != nil {
		return err
	}
	if src == nil || len(src.Parts) == 0 {
		return fmt.Errorf("source has no file")
	}
	path, err := safefs.MediaPath(src.Parts[0].Path) // never decode a file a symlink leads out of media
	if err != nil {
		return err
	}
	dir := s.dir(sourceID)
	// Not the file's doing: made once there is room (only a sourceError is noted as one).
	if err := room.Check(filepath.Dir(dir)); err != nil {
		return err
	}
	tmp := dir + ".tmp"
	safefs.RemoveAll(tmp)
	if err := safefs.MkdirAll(tmp, 0o755); err != nil {
		return err
	}
	// Whatever goes wrong, nothing half-made stays behind (three of the ways out used to
	// leave the .tmp folder).
	defer func() {
		if err != nil {
			safefs.RemoveAll(tmp)
		}
	}()
	start := time.Now()
	pre := before(s.ff, src)
	frames, err := s.keyframes(ctx, tmp, path, pre, true)
	if err == nil && len(frames) == 0 {
		// No frame the decoder calls a keyframe (some streams flag none): decode everything
		// and keep one frame per interval. Slow, and rare.
		frames, err = s.keyframes(ctx, tmp, path, pre, false)
	}
	if err != nil {
		return &sourceError{path: path, err: err}
	}
	if len(frames) == 0 {
		return &sourceError{path: path, err: errors.New("ffmpeg produced no frames")}
	}
	interval := float64(IntervalMs) / 1000
	count := tileCount(src.PlayableDurationMs(), frames)
	picks := pickTiles(frames, count, interval)
	frames, picks = s.fillGaps(ctx, tmp, path, pre, frames, picks, interval)
	if err := ctx.Err(); err != nil {
		return err
	}
	width, height, sheets, err := writeSheets(tmp, frames, picks)
	if errors.Is(err, errTileTooLarge) {
		return &sourceError{path: path, err: err}
	}
	if err != nil {
		return err
	}
	if sheets == 0 {
		return &sourceError{path: path, err: errors.New("no frame ffmpeg wrote could be read")}
	}
	if err := safefs.RemoveAll(filepath.Join(tmp, framesDir)); err != nil {
		return err
	}
	m := Manifest{
		Version:    manifestVersion,
		IntervalMs: IntervalMs,
		Width:      width,
		Height:     height,
		Columns:    Columns,
		Rows:       Rows,
		Count:      count,
		Sheets:     sheets,
		Generated:  time.Now().UTC().Format(time.RFC3339),
		ToneMaps:   true,
	}
	b, _ := json.MarshalIndent(m, "", "  ")
	if err := safefs.WriteFile(filepath.Join(tmp, "manifest.json"), b, 0o644); err != nil {
		return err
	}
	safefs.RemoveAll(dir)
	if err := safefs.Rename(tmp, dir); err != nil {
		return err
	}
	safefs.Remove(s.failurePath(sourceID))
	slog.Info("trickplay: generated", "source", sourceID, "file", filepath.Base(path), "tiles", m.Count, "sheets", m.Sheets, "tile", fmt.Sprintf("%dx%d", m.Width, m.Height), "took", time.Since(start).Round(time.Millisecond))
	return nil
}

// before is what the frames go through before they are scaled: deinterlacing, then the tone
// mapping or the names of their colours.
func before(ff *ffmpeg.FFmpeg, src *model.MediaSource) string {
	return PictureFilters(src) + ColorFilters(ff, src.Streams)
}

// framesDir (inside the work folder) holds the single pictures ffmpeg writes and the
// list of their times.
const (
	framesDir = "frames"
	timesFile = "times.txt"
)

// frame is one picture ffmpeg wrote: its file and its time in the video, in seconds.
type frame struct {
	file string
	at   float64
}

// keyframes has ffmpeg write a small picture for each keyframe of the video (keysOnly),
// or for one frame per interval of a full decode, and returns them with their times, in
// the order ffmpeg wrote them.
//
// That order is not the order of time. A decoder that is fed keyframes alone loses count
// of the frames between them, and HEVC's picture numbers wrap every few hundred frames,
// so it hands a later keyframe out before an earlier one (and drops some as duplicates):
// about one in seven on an ordinary episode. The fps and tile filters this used to run
// through need rising times: previews came out a keyframe off, and a short clip whose
// second keyframe came out first got none at all. So each picture's own time is written
// to a list (the metadata filter), the encoder is given a plain count for a time, and
// the caller sorts.
//
// The scale keeps the picture's shape as it is shown: by display aspect, so a video with
// non-square pixels is not squeezed. Full-range 4:2:0 before the JPEG encoder: it
// refuses limited-range input it cannot map itself. pre: what the frames go through before
// they are scaled, ending in a comma (before), or "".
func (s *Service) keyframes(ctx context.Context, tmp, path, pre string, keysOnly bool) ([]frame, error) {
	dir := filepath.Join(tmp, framesDir)
	safefs.RemoveAll(dir)
	if err := safefs.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	vf := fmt.Sprintf("metadata=mode=add:key=roxy:value=1,metadata=mode=print:file=%s,setpts=N/TB,%sscale=%s:out_range=full,setsar=1,format=yuvj420p", timesFile, pre, ScaleToWidth(TileWidth)+JPEGColors)
	args := []string{"-y", "-v", "error"}
	if keysOnly {
		args = append(args, "-skip_frame", "nokey")
	} else {
		vf = fmt.Sprintf("fps=1/%d,", IntervalMs/1000) + vf // the interval's frames first: pre runs on those alone
	}
	args = append(args, "-i", path, "-map", VideoStream, "-an", "-sn", "-dn", "-fps_mode", "passthrough", "-vf", vf, "-qscale:v", "5", "-f", "image2", "kf_%07d.jpg")
	if _, err := s.ff.Run(ctx, dir, args...); err != nil {
		return nil, err
	}
	f, err := os.Open(filepath.Join(dir, timesFile))
	if err != nil {
		if os.IsNotExist(err) {
			return nil, nil
		}
		return nil, err
	}
	defer f.Close()
	times, err := readTimes(f)
	if err != nil {
		return nil, err
	}
	var frames []frame
	for i, at := range times {
		file := filepath.Join(dir, fmt.Sprintf("kf_%07d.jpg", i+1)) // image2 numbers from 1
		if _, err := os.Stat(file); err != nil {
			continue
		}
		if !math.IsNaN(at) {
			frames = append(frames, frame{file, at})
		}
	}
	return frames, nil
}

// staleTiles lists the tiles whose frame says little about them: it is from more than
// an interval before the tile's middle, or (the earliest there is) from after it.
func staleTiles(frames []frame, picks []int, interval float64) []int {
	var stale []int
	for n, pick := range picks {
		middle := float64(n)*interval + interval/2
		if at := frames[pick].at; at > middle || at <= middle-interval {
			stale = append(stale, n)
		}
	}
	return stale
}

// fillGaps fetches a frame of their own for the stale tiles: the keyframe before the
// tile's middle, found by seeking and decoded as a player would. Usually there is none
// nearer (a long still shot) and the same picture comes back; but the decoder of the
// keyframe pass also drops a keyframe now and then (it takes its confused number for a
// duplicate), and with evenly spaced keyframes far apart it drops many. Seeking may be
// slow (a file with no index is read from its start each time), so this is given up
// when one fetch takes long or all of them do: the tiles keep the frame they had.
func (s *Service) fillGaps(ctx context.Context, tmp, path, pre string, frames []frame, picks []int, interval float64) ([]frame, []int) {
	dir := filepath.Join(tmp, framesDir)
	began := time.Now()
	vf := fmt.Sprintf("%sscale=%s:out_range=full,setsar=1,format=yuvj420p", pre, ScaleToWidth(TileWidth)+JPEGColors)
	for _, n := range staleTiles(frames, picks, interval) {
		if ctx.Err() != nil || time.Since(began) > fillBudget {
			break
		}
		middle := float64(n)*interval + interval/2
		name := fmt.Sprintf("fill_%07d.jpg", n)
		one := time.Now()
		_, err := s.ff.Run(ctx, dir, "-y", "-v", "error", "-noaccurate_seek", "-ss", strconv.FormatFloat(middle, 'f', 3, 64), "-i", path,
			"-map", VideoStream, "-an", "-sn", "-dn", "-frames:v", "1", "-vf", vf, "-qscale:v", "5", "-f", "image2", name)
		if err == nil {
			if _, err := os.Stat(filepath.Join(dir, name)); err == nil {
				frames = append(frames, frame{filepath.Join(dir, name), middle})
				picks[n] = len(frames) - 1
			}
		}
		if time.Since(one) > slowGrab {
			break
		}
	}
	return frames, picks
}

// ColorFilters is what the colours of a file's video need before a picture is taken of it,
// ending in a comma. For a file whose video is HDR (or Dolby Vision alone) the conversion's
// tone mapping (transcode.ToneMap), so its pictures look as it does converted: they were
// grey and washed out. Nothing where this ffmpeg has no such filter (the conversion is not
// tone-mapped there either). For any other file the names of its colours, for the scale
// after it to go by (JPEGColors).
func ColorFilters(ff *ffmpeg.FFmpeg, streams []model.MediaStream) string {
	for _, st := range streams {
		if st.Type != model.StreamVideo {
			continue
		}
		if st.NeedsToneMapping() && ff.HasFilter("tonemapx") {
			return transcode.ToneMap + ","
		}
		if say := transcode.SayColors(st.ShownColors()); say != "" && !st.NeedsToneMapping() {
			return say + ","
		}
		return ""
	}
	return ""
}

// JPEGColors is the end of the scale's arguments for a picture that becomes a JPEG. A JPEG
// names no matrix and is always read with BT.601; HD video is BT.709, and written into one
// as it was it showed other colours than the film (greens lighter, reds darker).
const JPEGColors = ":out_color_matrix=bt601"

// VideoStream is ffmpeg's name for the video a picture of a file is taken from: its first
// video stream that is not a cover picture, the one the probe records and conversions
// map. Left to itself ffmpeg takes the largest picture when no track is marked the
// default, and a file with a second, larger one (a cover stored as a video track) gave
// previews of that.
const VideoStream = "0:V:0"

// DeinterlacePicture deinterlaces a picture taken of an interlaced video (each of whose
// pictures holds two moments: taken as it is, every moving edge is combed). It looks at
// the picture alone (estdif, edge slope tracing): previews are made of keyframes seconds
// apart, and a deinterlacer that looks at the frames around (bwdif, as conversions use)
// would mix two scenes. One picture a frame, and only frames the decoder says are
// interlaced.
const DeinterlacePicture = "estdif=mode=frame:parity=auto:deint=interlaced"

// PictureFilters is what a picture taken of the source's video goes through first, as
// decoded, ending in a comma: the deinterlacer when its field order says it is interlaced
// (and nothing is guessed when it does not say); else nothing.
func PictureFilters(src *model.MediaSource) string {
	for _, st := range src.Streams {
		if st.Type == model.StreamVideo && !st.IsExternal {
			if st.Interlaced() {
				return DeinterlacePicture + ","
			}
			return ""
		}
	}
	return ""
}

// ScaleToWidth is the arguments of ffmpeg's scale filter for a picture w wide in the
// shape the video is shown in (its display aspect, height even), to be followed by
// setsar=1. "scale=w:-2" keeps the stored shape instead, which is squeezed for video
// with non-square pixels (DVDs, some 1440x1080 broadcasts). The shape is the file's own
// word: a picture is never made more than twice as tall as it is wide (a phone's upright
// video is 16:9 the other way; one that said its pixels were 200 times as tall as wide
// was 320x32000).
func ScaleToWidth(w int) string {
	return fmt.Sprintf("%d:trunc(min(%d/dar\\,%d)/2)*2", w, w, 2*w)
}

// readTimes reads the list ffmpeg's metadata filter prints, one "frame:N pts:P
// pts_time:T" line per frame (and a line per metadata key between them), into the time
// of each frame in the order written. A time that cannot be read is NaN, so the count
// still matches the pictures.
func readTimes(r io.Reader) ([]float64, error) {
	var times []float64
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		line := sc.Text()
		if !strings.HasPrefix(line, "frame:") {
			continue
		}
		at := math.NaN()
		for _, field := range strings.Fields(line) {
			if v, ok := strings.CutPrefix(field, "pts_time:"); ok {
				if t, err := strconv.ParseFloat(v, 64); err == nil {
					at = t
				}
			}
		}
		times = append(times, at)
	}
	return times, sc.Err()
}

// maxTiles is the most tiles a video is given, whatever length it says it has: 48 hours of
// them. The length is the file's own word (a file may say it lasts for ever, and one that
// said 10^12 seconds made a list of 10^11 tiles: the server died of it), and so are the
// times of its pictures.
const maxTiles = 48 * 3600 * 1000 / IntervalMs

// pastLastPicture is how many tiles may follow the last picture found (five minutes of
// them): a video's last keyframe may come a little before its end, never hours before.
const pastLastPicture = 30

// tileCount is how many tiles a video of durationMs (0: not known) gets: as many as its
// length holds, but no more than its pictures reach and never more than maxTiles.
func tileCount(durationMs int64, frames []frame) int {
	interval := float64(IntervalMs) / 1000
	last := 0.0
	for _, f := range frames {
		if f.at > last { // (a time that is not a number is no time)
			last = f.at
		}
	}
	byPictures := int(math.Min(last/interval, maxTiles)) + 1
	count := byPictures
	if durationMs > 0 {
		count = int(math.Min(math.Ceil(float64(durationMs)/float64(IntervalMs)), maxTiles))
		count = min(count, byPictures+pastLastPicture)
	}
	return min(count, maxTiles)
}

// pickTiles chooses the frame for each of count tiles: tile n covers the interval
// starting at n*interval and shows the last frame at or before its middle (what the
// video shows there, as far as keyframes can say), or the earliest frame when none comes
// that early. The result holds an index into frames per tile.
func pickTiles(frames []frame, count int, interval float64) []int {
	if len(frames) == 0 || count <= 0 {
		return nil
	}
	order := make([]int, len(frames))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(a, b int) bool { return frames[order[a]].at < frames[order[b]].at })
	picks := make([]int, count)
	next := 0 // the first frame, by time, that is after the tile's middle
	for n := range picks {
		middle := float64(n)*interval + interval/2
		for next < len(order) && frames[order[next]].at <= middle {
			next++
		}
		if next == 0 {
			picks[n] = order[0]
		} else {
			picks[n] = order[next-1]
		}
	}
	return picks
}

// maxTileSide is the most a tile may measure either way: ScaleToWidth holds a picture to
// twice as tall as it is wide.
const maxTileSide = 2 * TileWidth

// errTileTooLarge is a picture larger than a tile may be: the file's own doing.
var errTileTooLarge = errors.New("the video's pictures are larger than a tile may be")

// writeSheets puts the picked frames together, Columns x Rows tiles to a sheet, as
// sheet_001.jpg... in dir. A sheet is Columns x Rows tiles but the last, which ends with
// the last row it uses (and, when that is its first, the last tile): a player decodes a
// sheet whole, as wide and as tall as it is, and a 2-minute episode's one sheet of 12
// tiles was 3200x1800 pixels, 23 MB once decoded, for 2 of its 10 rows (2026-12-20 audit,
// L3). A tile is where it would be on a whole sheet, so the clients' arithmetic is the
// same. It returns the size of a tile and how many sheets it wrote; a frame that cannot be
// read leaves its tile black.
func writeSheets(dir string, frames []frame, picks []int) (width, height, sheets int, err error) {
	var canvas *image.RGBA
	perSheet := Columns * Rows
	flush := func(tiles int) error {
		if canvas == nil {
			return nil
		}
		used := image.Image(canvas)
		if tiles < perSheet {
			rows := (tiles + Columns - 1) / Columns
			cols := Columns
			if rows == 1 {
				cols = tiles
			}
			used = canvas.SubImage(image.Rect(0, 0, cols*width, rows*height))
		}
		var buf bytes.Buffer
		if err := jpeg.Encode(&buf, used, &jpeg.Options{Quality: 72}); err != nil {
			return err
		}
		if err := safefs.WriteFile(filepath.Join(dir, fmt.Sprintf("sheet_%03d.jpg", sheets+1)), buf.Bytes(), 0o644); err != nil {
			return err
		}
		sheets++
		canvas = nil
		return nil
	}
	var last image.Image
	lastPick := -1
	for n, pick := range picks {
		if pick != lastPick { // a long shot between keyframes fills several tiles with one frame
			last, lastPick = nil, pick
			if f, err := os.Open(frames[pick].file); err == nil {
				last, _ = jpeg.Decode(f)
				f.Close()
			}
		}
		if last != nil && width == 0 {
			width, height = last.Bounds().Dx(), last.Bounds().Dy()
		}
		if width == 0 {
			continue // nothing readable yet: the size of a tile is not known
		}
		if width > maxTileSide || height > maxTileSide {
			// A picture the scale filter did not hold to a tile's shape: a sheet of them is
			// a hundred times as large (a file that said its pixels were 200 times as tall
			// as wide made tiles of 320x32000, and a sheet of 4 GB).
			return 0, 0, 0, fmt.Errorf("%w: %dx%d", errTileTooLarge, width, height)
		}
		if canvas == nil {
			canvas = image.NewRGBA(image.Rect(0, 0, width*Columns, height*Rows))
			draw.Draw(canvas, canvas.Bounds(), image.NewUniform(color.Black), image.Point{}, draw.Src)
		}
		if last != nil {
			at := image.Pt((n%perSheet%Columns)*width, (n%perSheet/Columns)*height)
			draw.Draw(canvas, image.Rectangle{Min: at, Max: at.Add(image.Pt(width, height))}, last, last.Bounds().Min, draw.Src)
		}
		if n%perSheet == perSheet-1 {
			if err := flush(perSheet); err != nil {
				return 0, 0, 0, err
			}
		}
	}
	if err := flush(len(picks) - sheets*perSheet); err != nil {
		return 0, 0, 0, err
	}
	return width, height, sheets, nil
}
