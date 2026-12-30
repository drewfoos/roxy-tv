// Package music reads music folders into the library: every audio file is a song, named
// by its tags, and albums and artists are what the songs add up to.
package music

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/google/uuid"
	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/rootid"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// missingKept is how long the row of a file that is gone is kept (hidden), so that the
// file coming back, or the song coming back as another file, has its history.
var missingKept = 30 * 24 * time.Hour

// rootIdentity tells a music folder as a directory (rootid.Of); tests replace it.
var rootIdentity = rootid.Of

// Service scans the music folders and keeps the cover pictures.
type Service struct {
	store *store.Store
	ff    *ffmpeg.FFmpeg
	art   *ArtStore

	// Workers is how many files are read at once.
	Workers int

	// Busy, when set, says that the server has something to do that somebody is waiting
	// for (a film being converted for a player). Measuring loudness waits while it does:
	// nobody is waiting for that. See MeasureLoudness.
	Busy func() bool

	mu        sync.Mutex
	scanning  bool
	measuring bool // a loudness pass is running (loudness.go)
	again     bool // a scan was asked for while one ran
	againAll  bool // ... and it was a forced one
	status    Status
	resorted  bool // the library's sort names are by sortRule (resortOnce)

	picMu sync.Mutex
	pics  map[string]picture // folder pictures already read, by path
	// Pictures looked at for being square covers padded to a wider picture (coverPadded).
	paddedMu sync.Mutex
	padded   map[string]bool

	changed   bool // a scan added, changed, moved or lost a song, and nothing has acted on it yet (takeChanged)
	sweepSure bool // rows or a folder were removed on purpose: pictures left unused by that may go (art.Sweep)

	radioMu      sync.Mutex
	radioPool    []RadioSong // every song as a radio sees it (radio.go), for radioVersion of the library
	radioVersion int64

	mixMu sync.Mutex
	mixes map[string]dayMixes // the mixes made today, by profile (mixes.go)

	// Lyrics, when set, finds the lyrics of songs that have none of their own (lrclib.go).
	Lyrics *LyricsFinder

	lyrMu      sync.Mutex
	lyricFiles map[string]lyricsFileSeen // lyrics files already read, by path
	finding    bool                      // a pass that looks lyrics up is running

	unreadMu sync.Mutex
	unread   map[string]unreadFile // files that could not be read as they are, by path
	picOwed  map[string]int        // files whose own picture could not be kept, and how often that was tried (see readOne)
	clock    func() time.Time      // tests: the time, when it is not the real one

	// device says which drive a folder is on (tests; nil: the system's answer, see mounts.go).
	device func(path string) (uint64, bool)

	// batch is how many files are read before their songs are written down (0: scanBatch).
	batch int

	catalogMu sync.Mutex
	inLine    map[int64]folderLook // see catalogInLine

	albumMu    sync.Mutex // one working-out of albums' loudness at a time (RefreshAlbumLoudness)
	albumsRead func()     // tests: called between its reading and its writing

	// The matcher of what another service names against the library's songs, kept for
	// one shape of the library (library_match.go).
	matchMu    sync.Mutex
	matchKept  *LibraryMatcher
	matchShape int64
}

// unreadFile is a file that could not be read as a song, as it was then. It has no
// record in the library (there is nothing to record), so every pass took it for a new
// file and read it again: one file ffprobe cannot make sense of was an ffprobe run, of
// up to its time limit, and a warning in the log, every ten minutes for good. It is
// remembered here until it changes, a pass is asked to read everything again, or the
// server starts anew; each pass still says that it is there and why it was not read.
type unreadFile struct {
	size, mtime int64
	why         string
	until       time.Time
}

// How long a file that could not be read is left alone. It was for as long as the server
// ran, whatever the reason: a file whose reading was stopped once (the machine was busy,
// or out of memory) or that could not be opened then (its rights were put right later,
// which changes neither its size nor its time) was never tried again.
const (
	unreadKept        = 6 * time.Hour // the program read it and said it cannot
	unreadKeptStopped = time.Hour     // the program was stopped or killed: that says little about the file
	// unreadAllFailed: a pass in which not one file could be read and this many could not
	// says something about the program, not about the files. Nothing is remembered of it.
	unreadAllFailed = 20
)

// now is the time (tests move it).
func (s *Service) now() time.Time {
	if s.clock != nil {
		return s.clock()
	}
	return time.Now()
}

// maxUnread is how many such files are remembered (past it they are read again each pass).
const maxUnread = 20000

// wasUnread reports a file that could not be read and has not changed since.
func (s *Service) wasUnread(f diskFile) (why string, ok bool) {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	u, had := s.unread[f.path]
	if !had || u.size != f.size || u.mtime != f.mtime {
		return "", false
	}
	if !s.now().Before(u.until) {
		delete(s.unread, f.path)
		return "", false
	}
	return u.why, true
}

func (s *Service) noteUnread(f diskFile, why string, keep time.Duration) {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	if s.unread == nil {
		s.unread = map[string]unreadFile{}
	}
	if _, had := s.unread[f.path]; !had && len(s.unread) >= maxUnread {
		return
	}
	s.unread[f.path] = unreadFile{size: f.size, mtime: f.mtime, why: why, until: s.now().Add(keep)}
}

// maxMemo is how many entries each of the scan's memos (folder pictures, lyrics files,
// padded covers) holds: past it the memo starts again empty, and what it forgot is read
// again once. They lived as long as the server and were only ever added to.
const maxMemo = 50000

// forgetMemos lets go of what is remembered of folder pictures and lyrics files under
// root that the walk did not find again (dirNames: the names in each folder it read): a
// renamed, removed or unreadable one is read again if it comes back.
func (s *Service) forgetMemos(root string, dirNames map[string][]string) {
	sets := map[string]map[string]bool{}
	found := func(p string) bool {
		dir := filepath.Dir(p)
		set, ok := sets[dir]
		if !ok {
			if names, read := dirNames[dir]; read {
				set = make(map[string]bool, len(names))
				for _, n := range names {
					set[n] = true
				}
			}
			sets[dir] = set
		}
		return set[filepath.Base(p)]
	}
	under := func(p string) bool { return p == root || strings.HasPrefix(p, root+string(filepath.Separator)) }
	s.picMu.Lock()
	for p := range s.pics {
		if under(p) && !found(p) {
			delete(s.pics, p)
		}
	}
	s.picMu.Unlock()
	s.lyrMu.Lock()
	for p := range s.lyricFiles {
		if under(p) && !found(p) {
			delete(s.lyricFiles, p)
		}
	}
	s.lyrMu.Unlock()
}

// forgetUnread lets go of what is remembered of files under root that are no longer
// there (or, with onDisk nil, of every file under it).
func (s *Service) forgetUnread(root string, onDisk map[string]bool) {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	for p := range s.unread {
		if (p == root || strings.HasPrefix(p, root+string(filepath.Separator))) && !onDisk[p] {
			delete(s.unread, p)
		}
	}
}

// lyricsFileSeen is what a lyrics file held when it was last read: an unchanged one is
// not read again at every scan.
type lyricsFileSeen struct {
	size, mtime int64
	ok          bool
}

// holdsLyrics reads a lyrics file beside a song and says whether it holds lyrics.
func (s *Service) holdsLyrics(path string, size, mtime int64, kind string) bool {
	s.lyrMu.Lock()
	seen, had := s.lyricFiles[path]
	s.lyrMu.Unlock()
	if had && seen.size == size && seen.mtime == mtime {
		return seen.ok
	}
	text, ok := ReadLyricsFile(path)
	seen = lyricsFileSeen{size: size, mtime: mtime, ok: ok && LyricsKind(text, kind) != ""}
	s.lyrMu.Lock()
	if _, had := s.lyricFiles[path]; s.lyricFiles == nil || !had && len(s.lyricFiles) >= maxMemo {
		s.lyricFiles = map[string]lyricsFileSeen{}
	}
	s.lyricFiles[path] = seen
	s.lyrMu.Unlock()
	return seen.ok
}

type picture struct {
	size  int64
	mtime int64
	hash  string
}

// Status says what the scanner is doing and what its last pass found.
type Status struct {
	Scanning   bool           `json:"scanning"`
	StartedAt  *time.Time     `json:"startedAt,omitempty"`
	FinishedAt *time.Time     `json:"finishedAt,omitempty"`
	Done       int            `json:"done"`  // files read so far in this pass
	Total      int            `json:"total"` // files this pass has to read
	Folders    []FolderResult `json:"folders"`
	Error      string         `json:"error,omitempty"`
}

// FolderResult is what one pass did in one folder.
type FolderResult struct {
	FolderID int64  `json:"folderId"`
	Name     string `json:"name"`
	Files    int    `json:"files"`   // audio files found
	Added    int    `json:"added"`   // new songs
	Updated  int    `json:"updated"` // files read again because they changed
	Moved    int    `json:"moved"`   // songs found at a new place (or as a new file)
	Missing  int    `json:"missing"` // songs whose file is gone (hidden, kept)
	Removed  int    `json:"removed"` // rows of files long gone, dropped
	Failed   int    `json:"failed"`  // files that could not be read
	// LeftAlone says why nothing was changed, when the folder could not be read or held
	// no music at all (which is what an unmounted drive looks like).
	LeftAlone string   `json:"leftAlone,omitempty"`
	Problems  []string `json:"problems,omitempty"` // the first few files that failed, and why
}

// New makes the scanner. Pictures are kept under artDir (inside the data folder).
func New(st *store.Store, ff *ffmpeg.FFmpeg, artDir string) *Service {
	return &Service{store: st, ff: ff, art: NewArtStore(artDir), Workers: 4, pics: map[string]picture{}}
}

// EnsureFolders makes a music folder of every configured root (ROXY_MUSIC_ROOTS) that is
// not one yet. A root an admin removed in the app is not brought back by the setting.
func EnsureFolders(ctx context.Context, st *store.Store, roots []string) error {
	if len(roots) == 0 {
		return nil
	}
	removed, err := st.RemovedRoots(ctx)
	if err != nil {
		return err
	}
	folders, err := st.MusicFolders(ctx)
	if err != nil {
		return err
	}
	have := map[string]bool{}
	for _, f := range folders {
		have[f.Root] = true
	}
	for _, root := range roots {
		root = filepath.Clean(root)
		if have[root] {
			continue
		}
		if removed[root] {
			// Said: the setting names a folder and no music folder is made of it, which
			// looked like the setting not being read. (The list of what was removed in
			// the app is one for music and video folders.)
			slog.Info("music: a folder of ROXY_MUSIC_ROOTS was removed in the app and is not made again", "root", root)
			continue
		}
		// One inside another (or around it) would read the same files twice, and a file
		// has one row: every scan of the second failed on its first file, for good. The
		// app refuses such a folder; the setting was taken as it came.
		if other := overlapping(root, have); other != "" {
			slog.Warn("music: a folder of ROXY_MUSIC_ROOTS was left out: it lies in, or around, another music folder", "root", root, "other", other)
			continue
		}
		f := model.MusicFolder{Name: filepath.Base(root), Root: root}
		if err := st.CreateMusicFolder(ctx, &f); err != nil {
			return err
		}
		have[root] = true
		slog.Info("music folder added from ROXY_MUSIC_ROOTS", "name", f.Name, "root", root)
	}
	return nil
}

// overlapping names a folder of have that root lies in, or that lies in root ("" for none).
func overlapping(root string, have map[string]bool) string {
	within := func(inner, outer string) bool {
		rel, err := filepath.Rel(outer, inner)
		return err == nil && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
	}
	for other := range have {
		if within(root, other) || within(other, root) {
			return other
		}
	}
	return ""
}

// Art is where the cover pictures are kept.
func (s *Service) Art() *ArtStore { return s.art }

// Status reports the scanner's state.
func (s *Service) Status() Status {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := s.status
	st.Folders = append([]FolderResult{}, s.status.Folders...) // (an empty list, not none: it is said as JSON)
	return st
}

// Run scans at once (now) and then every interval (again) until ctx ends: files copied
// in, retagged or removed show up without anyone asking. A pass over a library that has
// not changed only lists the folders.
func (s *Service) Run(ctx context.Context, interval time.Duration, now, again bool) {
	for first := true; ; first = false {
		if !first || now {
			_ = safe.Do("music: a scan", nil, func() {
				if err := s.Scan(ctx, false); err != nil && ctx.Err() == nil {
					slog.Warn("music: scan failed", "err", err)
				}
				s.AfterScan(ctx, again, first)
			})
		}
		if !again {
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(interval):
		}
	}
}

// AfterScan measures the loudness of what a scan brought in (or changed). In the
// background when background is set: measuring a large library for the first time takes
// hours, and the folders go on being looked at meanwhile. When the scan moved songs
// between albums (or all is set: the first scan after a start), every album's loudness is
// worked out again, not only that of the albums with a newly measured song.
func (s *Service) AfterScan(ctx context.Context, background, all bool) {
	work := func() {
		if changed := s.takeChanged(); all || changed {
			if changed {
				s.store.StatisticsStale() // (gathered again below, when the passes are over)
			}
			// Songs that came in may be ones an imported history played (music/imported.go);
			// at a start, a build with other matching rules may find more than the last.
			if changed || all {
				if err := s.matchImportedAgain(ctx, !changed); err != nil && ctx.Err() == nil {
					slog.Warn("music: imported listens not matched to the songs that came in", "err", err)
				}
			}
			if err := s.RefreshAlbumLoudness(ctx, nil); err != nil && ctx.Err() == nil {
				slog.Warn("music: album loudness not worked out", "err", err)
				// Not done: still to be done after the next scan.
				s.mu.Lock()
				s.changed = true
				s.mu.Unlock()
			}
		}
		if _, err := s.MeasureLoudness(ctx); err != nil && ctx.Err() == nil {
			slog.Warn("music: loudness pass failed", "err", err)
		}
		// Songs with no lyrics of their own, where looking online is turned on.
		if _, err := s.FindLyrics(ctx); err != nil && ctx.Err() == nil {
			slog.Warn("music: lyrics pass failed", "err", err)
		}
		// The log of listens is kept to a length (store.MaxMusicPlaysKept a profile).
		if n, err := s.store.TrimMusicPlays(ctx, store.MaxMusicPlaysKept); err != nil && ctx.Err() == nil {
			slog.Warn("music: the log of listens was not trimmed", "err", err)
		} else if n > 0 {
			slog.Info("music: old listens removed from the log", "listens", n)
		}
		// Last, when every pass that writes is over: the planner's statistics, if the
		// library changed (store/statistics.go).
		if _, err := s.store.MaintainStatistics(ctx); err != nil && ctx.Err() == nil {
			slog.Warn("music: planner statistics not gathered", "err", err)
		}
	}
	if background {
		safe.Work("music: after a scan", work)
		return
	}
	work()
}

// takeChanged reports whether a scan added, changed, moved or lost a song since this was
// last asked, and starts counting anew. It was read off the last pass's result: a scan
// asked for while one ran makes a second pass, which finds nothing and writes its result
// over the first, so what the first changed was never acted on (an album that had lost a
// song kept a loudness that counted it).
func (s *Service) takeChanged() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	was := s.changed
	s.changed = false
	return was
}

// betweenPasses is called when a scan goes on to another pass (a variable for the tests).
var betweenPasses = func() {}

// Scan reads every music folder. force reads every file again, not only new and changed
// ones. A call while a scan runs returns at once, and one more pass runs when it ends.
func (s *Service) Scan(ctx context.Context, force bool) error {
	s.mu.Lock()
	if s.scanning {
		s.again, s.againAll = true, s.againAll || force
		s.mu.Unlock()
		return nil
	}
	s.scanning = true
	s.mu.Unlock()
	s.store.MusicScanning(true)
	var failed error // of any pass, not only the last
	for {
		var done Status
		err := safe.DoErr("music: a scan", nil, func() (err error) { done, err = s.scanAll(ctx, force); return err })
		failed = errors.Join(failed, err)
		s.mu.Lock()
		if s.again && ctx.Err() == nil {
			// The status goes on saying "scanning": one that said "finished" between two
			// passes had someone who waited for the scan read the library before the pass
			// that was asked for.
			force, s.again, s.againAll = s.againAll, false, false
			s.mu.Unlock()
			betweenPasses()
			continue
		}
		// The store hears it first: whoever reads "finished" is answered from the
		// library as it is (Store.MusicScanning).
		s.store.MusicScanning(false)
		s.status = done
		s.scanning = false
		s.again, s.againAll = false, false
		s.mu.Unlock()
		return failed
	}
}

// sortRule names the rule sort names are made by (SortName). A library sorted by another
// has every song's, album's and artist's sort name made anew, once: a file is read again
// only when it changes, and lists ordered half by the old rule and half by the new would
// be in no order at all. (1: folded, then the article taken off. 2: SortName now.)
const sortRule = "2"

// sortRuleSetting is where the rule the library was last sorted by is kept.
const sortRuleSetting = "music.sort-rule"

// resortOnce brings the library's sort names to sortRule, once a run of the server.
func (s *Service) resortOnce(ctx context.Context) {
	s.mu.Lock()
	done := s.resorted
	s.mu.Unlock()
	if done {
		return
	}
	var rule string
	if _, err := s.store.GetSetting(ctx, sortRuleSetting, &rule); err != nil {
		slog.Warn("music: the sort rule could not be read", "err", err)
		return
	}
	if rule != sortRule {
		n, err := s.store.ResortMusic(ctx, SortName)
		if n > 0 {
			s.catalogTouched()
			slog.Info("music: sort names made by the new rule", "changed", n)
		}
		if err != nil {
			slog.Warn("music: sort names not all made by the new rule (the next pass goes on)", "err", err)
			return
		}
		if err := s.store.SetSetting(ctx, sortRuleSetting, sortRule); err != nil {
			slog.Warn("music: the sort rule could not be kept", "err", err)
			return
		}
	}
	s.mu.Lock()
	s.resorted = true
	s.mu.Unlock()
}

// tagRule names how the scan reads a file's tags (ReadFile, buildRow). A library read
// by another reading is read again whole, once: a file is read again only when it
// changes, and what a better reading gives would reach only the songs changed since.
// ("": before it was named. 2: the file's own lists (owntags.go), R128 gains only from
// Opus, compact dates and ID3's original date, a slash after the album artist, the
// release group and the change time kept. 3: what other servers' libraries hold: ID3
// synchronised lyrics (SYLT), an MP3's ReplayGain in APEv2 and in RVA2, Picard's
// ID3v2.3 ARTISTS lists; an artist tag joined by ";" shown as names; a nested artist
// folder's name kept whole; an untagged file's album and number from its folder and name.)
const tagRule = "3"

// tagRuleSetting is where the reading the library was last read by whole is kept.
const tagRuleSetting = "music.tag-rule"

// scanAll is one pass over every folder; it returns the status to show when no other pass
// follows it.
func (s *Service) scanAll(ctx context.Context, force bool) (Status, error) {
	started := time.Now()
	s.mu.Lock()
	s.status = Status{Scanning: true, StartedAt: &started}
	s.mu.Unlock()
	s.resortOnce(ctx)
	var rule string
	found, ruleErr := s.store.GetSetting(ctx, tagRuleSetting, &rule)
	newRule := ruleErr == nil && rule != tagRule
	if newRule && !found {
		// A library never read has nothing read by an older reading.
		if some, err := s.store.MusicAnySongs(ctx); err == nil && !some {
			newRule = false
			if serr := s.store.SetSetting(ctx, tagRuleSetting, tagRule); serr != nil {
				slog.Warn("music: the reading of tags the library is read by could not be kept", "err", serr)
			}
		}
	}
	if newRule && !force {
		force = true
		slog.Info("music: every song is read again, once, by a new reading of tags", "was", rule, "now", tagRule)
	}
	folders, err := s.store.MusicFolders(ctx)
	var results []FolderResult
	if err == nil {
		for _, f := range folders {
			if ctx.Err() != nil {
				err = ctx.Err()
				break
			}
			res, ferr := s.scanFolder(ctx, f, force)
			results = append(results, res)
			if res.Added+res.Updated+res.Moved+res.Missing+res.Removed > 0 {
				s.mu.Lock()
				s.changed = true
				if res.Removed > 0 {
					s.sweepSure = true // rows went for good: so may the pictures only they showed
				}
				s.mu.Unlock()
			}
			if ferr != nil {
				err = errors.Join(err, fmt.Errorf("%s: %w", f.Name, ferr))
				continue
			}
			if res.LeftAlone != "" {
				slog.Warn("music: folder left as it is", "folder", f.Name, "root", f.Root, "why", res.LeftAlone)
			} else if res.Added+res.Updated+res.Moved+res.Missing+res.Removed+res.Failed > 0 {
				slog.Info("music: scanned", "folder", f.Name, "files", res.Files, "added", res.Added, "updated", res.Updated,
					"moved", res.Moved, "missing", res.Missing, "removed", res.Removed, "failed", res.Failed, "took", time.Since(started).Round(time.Millisecond))
			}
		}
	}
	if err == nil && ctx.Err() == nil {
		// A song of a folder taken out of the library that another folder has (the music
		// copied to a new path and scanned there before the old folder was removed): the
		// copy that stays inherits its listens, favourite and playlist places, as when one
		// file of a song goes while another stays.
		if n, ierr := s.removedSongsInherited(ctx); ierr != nil {
			slog.Warn("music: the songs of removed folders were not matched to the copies that stay", "err", ierr)
		} else if n > 0 {
			s.catalogTouched()
			s.mu.Lock()
			s.changed = true
			s.mu.Unlock()
			slog.Info("music: songs of removed folders handed their history to the copies that stay", "songs", n)
		}
		// The songs of folders taken out of the library are kept as long as those of files
		// that are gone (see store.DeleteMusicFolder); then they go, with the folders.
		if n, perr := s.store.PurgeRemovedMusicFolders(ctx, time.Now().Add(-missingKept)); perr != nil {
			slog.Warn("music: the songs of removed folders were not purged", "err", perr)
		} else if n > 0 {
			s.catalogTouched()
			s.mu.Lock()
			s.changed = true
			s.sweepSure = true // rows went for good: so may the pictures only they showed
			s.mu.Unlock()
			slog.Info("music: songs of folders removed a while ago were purged", "songs", n)
		}
	}
	if err == nil && ctx.Err() == nil {
		// Pictures nothing shows any more go; a failure here loses nothing.
		s.mu.Lock()
		sure := s.sweepSure
		s.mu.Unlock()
		if keep, kerr := s.store.MusicArtInUse(ctx); kerr == nil {
			var held *SweepHeld
			if n, serr := s.art.Sweep(keep, sure); errors.As(serr, &held) {
				if held.First { // said once, not at every pass
					slog.Warn("music: pictures not cleaned up for now", "why", serr, "until", "it has stayed so for "+sweepWaitsFor.String())
				}
			} else if serr != nil {
				slog.Warn("music: pictures not cleaned up", "err", serr)
			} else {
				s.mu.Lock()
				s.sweepSure = false
				s.mu.Unlock()
				if n > 0 {
					slog.Info("music: removed pictures nothing uses", "files", n)
				}
			}
		}
	}
	if newRule && err == nil && ctx.Err() == nil {
		// Only when every folder was read: one left alone (its drive away) is read by
		// the new reading when it is back.
		whole := true
		for _, r := range results {
			whole = whole && r.LeftAlone == ""
		}
		if whole {
			if serr := s.store.SetSetting(ctx, tagRuleSetting, tagRule); serr != nil {
				slog.Warn("music: the reading of tags the library was read by could not be kept (it is read again whole next time)", "err", serr)
			}
		}
	}
	finished := time.Now()
	done := Status{StartedAt: &started, FinishedAt: &finished, Folders: results}
	if err != nil {
		done.Error = err.Error()
	}
	return done, err
}

// removedSongsInherited gives each song of a folder taken out of the library that another
// folder has (a file of the same song that is there) to that copy: its listens, favourite
// and playlist places go to it, and its row goes. It returns how many went.
func (s *Service) removedSongsInherited(ctx context.Context) (int, error) {
	rows, err := s.store.RemovedMusicFolderStates(ctx)
	if err != nil || len(rows) == 0 {
		return 0, err
	}
	// MusicPresentElsewhere looks outside one folder: the removed folders' songs are all
	// hidden, so it finds only copies in folders that are in the library.
	identities := make([]string, 0, len(rows))
	seen := map[string]bool{}
	for _, st := range rows {
		if !seen[st.Identity] {
			seen[st.Identity] = true
			identities = append(identities, st.Identity)
		}
	}
	heirs, err := s.store.MusicPresentElsewhere(ctx, 0, identities)
	if err != nil {
		return 0, err
	}
	n := 0
	for _, st := range rows {
		heir, ok := heirs[st.Identity]
		if !ok || heir == st.ID {
			continue
		}
		if err := s.store.MoveMusicUserData(ctx, st.ID, heir); err != nil {
			return n, err
		}
		if err := s.store.DeleteMusicTrack(ctx, st.ID); err != nil {
			return n, err
		}
		n++
	}
	return n, nil
}

// FolderRemoved tells the service that a music folder was taken out of the library: the
// pictures only its songs showed are not "suddenly unused" (see ArtStore.Sweep).
func (s *Service) FolderRemoved() {
	s.catalogTouched()
	s.mu.Lock()
	s.sweepSure = true
	s.mu.Unlock()
}

// diskFile is an audio file as the walk found it.
type diskFile struct {
	path   string
	size   int64
	mtime  int64
	ctime  int64  // the change time (0: not known): see store.MusicTrackRow.Ctime
	top    string // the folder directly under the music folder it is in ("" for a file at the top)
	lyrics string // lyrics file beside it that holds lyrics: "lrc", "txt" or ""
	// nested are the folders it is in below top, the outermost first (Genres/Pop/Artist/
	// Album/song.mp3: Pop, Artist, Album).
	nested []string
	// songsBeside is how many audio files are in its folder, itself among them.
	songsBeside int
}

// walkMusic lists the audio files under root, and for every folder the names in it
// (lower case), which say what pictures and lyrics files are there. holdsLyrics, when
// given, is asked whether a lyrics file beside a song really holds lyrics (a file with
// nothing in it but an address does not count as the song having any).
func walkMusic(ctx context.Context, root string, holdsLyrics func(path string, size, mtime int64, kind string) bool) (files []diskFile, dirNames map[string][]string, unread []string, err error) {
	dirNames = map[string][]string{}
	var walk func(dir, top string, nested []string) error
	walk = func(dir, top string, nested []string) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		entries, err := os.ReadDir(dir)
		if err != nil {
			if dir == root {
				return err
			}
			slog.Warn("music: cannot read a folder", "dir", dir, "err", err)
			unread = append(unread, dir)
			return nil
		}
		names := make([]string, 0, len(entries))
		present := map[string]bool{}
		byName := map[string]os.DirEntry{}
		for _, e := range entries {
			if !e.IsDir() {
				names = append(names, e.Name())
				present[strings.ToLower(e.Name())] = true
				byName[strings.ToLower(e.Name())] = e
			}
		}
		// The lyrics file beside a song, of the kinds there are, in the order they are
		// preferred (lyricsSidecars): the first that holds lyrics.
		lyricsOf := func(audio string) string {
			if holdsLyrics == nil {
				return SidecarKind(audio, present)
			}
			for _, name := range lyricsSidecars(audio, names) {
				e, ok := byName[strings.ToLower(name)]
				if !ok || !e.Type().IsRegular() {
					continue
				}
				info, err := e.Info()
				if err != nil {
					continue
				}
				kind := lyricsKind(filepath.Ext(name))
				if holdsLyrics(filepath.Join(dir, e.Name()), info.Size(), info.ModTime().UnixNano(), kind) {
					return kind
				}
			}
			return ""
		}
		// A folder holding an ignore file is not read, nor anything under it.
		if present[".ignore"] || present[".roxyignore"] || present[".nomedia"] {
			return nil
		}
		dirNames[dir] = names
		songs := 0
		for _, e := range entries {
			if n := e.Name(); e.Type().IsRegular() && IsAudioFile(n) && !strings.HasPrefix(n, ".") && strings.IndexFunc(n, unicode.IsControl) < 0 {
				songs++
			}
		}
		for _, e := range entries {
			name := e.Name()
			if strings.HasPrefix(name, ".") || skippedDirs[strings.ToLower(name)] {
				continue
			}
			// A name with a line break (or another control character) in it is not read,
			// file or folder. ffmpeg prints the name of what it opens among the lines the
			// loudness meter's are read from, and what follows a line break in a name is a
			// line of its own there: a file named to look like the meter's readings was
			// measured as whatever its name said, and its album levelled by that.
			if strings.IndexFunc(name, unicode.IsControl) >= 0 {
				continue
			}
			full := filepath.Join(dir, name)
			if e.IsDir() {
				sub, below := top, nested
				if dir == root {
					sub = name
				} else {
					below = append(nested[:len(nested):len(nested)], name)
				}
				if err := walk(full, sub, below); err != nil {
					return err
				}
				continue
			}
			// Regular files only: a link could lead out of the music folder.
			if !e.Type().IsRegular() || !IsAudioFile(name) {
				continue
			}
			info, err := e.Info()
			if err != nil {
				unread = append(unread, full)
				continue
			}
			files = append(files, diskFile{path: full, size: info.Size(), mtime: info.ModTime().UnixNano(), ctime: changeTime(info), top: top, lyrics: lyricsOf(name), nested: nested, songsBeside: songs})
		}
		return nil
	}
	err = walk(root, "", nil)
	return files, dirNames, unread, err
}

// skippedDirs are folders that hold no music whatever is in them.
var skippedDirs = map[string]bool{
	"@eadir": true, "#recycle": true, "$recycle.bin": true, "system volume information": true, "lost+found": true,
}

// read is one file read by a worker.
type read struct {
	file diskFile
	info *FileInfo
	art  string
	err  error
}

func (s *Service) scanFolder(ctx context.Context, folder model.MusicFolder, force bool) (FolderResult, error) {
	res := FolderResult{FolderID: folder.ID, Name: folder.Name}
	states, err := s.store.MusicFileStates(ctx, folder.ID)
	if err != nil {
		return res, err
	}
	files, dirNames, unread, err := walkMusic(ctx, folder.Root, s.holdsLyrics)
	if err != nil {
		if ctx.Err() != nil {
			return res, ctx.Err()
		}
		res.LeftAlone = "the folder cannot be read: " + err.Error()
		return res, nil
	}
	res.Files = len(files)
	known := 0
	for _, st := range states {
		if !st.Missing {
			known++
		}
	}
	// No music at all where there was some: a drive that is not mounted looks exactly like
	// this (Docker even makes the empty folder). Nothing is touched; the songs stay listed.
	if len(files) == 0 && known > 0 {
		res.LeftAlone = "no music files were found in it, so its songs were kept (is the drive mounted?)"
		return res, nil
	}
	// Another directory than the one read before, holding far fewer songs: the drive is
	// not there, and something was written into the folder standing in its place. It is
	// left alone as an empty one is, and its identity is not taken for the folder's. One
	// song in the stand-in used to be enough for every other song to be "gone": hidden,
	// and a month later purged with its plays and playlist places. A drive replaced by a
	// copy holds all its songs and passes; a folder that really changed is taken as it is
	// once it is removed and added again.
	identity, idErr := rootIdentity(folder.Root)
	if idErr != nil {
		identity = ""
	}
	stored, err := s.store.MusicFolderRootIdentity(ctx, folder.ID)
	if err != nil {
		return res, err
	}
	if identity != "" && stored != "" && identity != stored && len(files)*2 < known {
		res.LeftAlone = fmt.Sprintf("it is not the folder that was read before and holds %d music files where %d songs are known, so its songs were kept (is the drive mounted? If the folder really changed, remove it and add it again)", len(files), known)
		return res, nil
	}
	if identity != "" && identity != stored {
		if err := s.store.SetMusicFolderRootIdentity(ctx, folder.ID, identity); err != nil {
			return res, err
		}
	}

	byPath := make(map[string]store.MusicFileState, len(states))
	for _, st := range states {
		byPath[st.Path] = st
	}
	onDisk := make(map[string]bool, len(files))
	// What lies in a folder that could not be read (its rights taken away, a drive that
	// went as the scan ran) was not found: that is not "its file is gone". Those songs
	// stay as they are, as a whole music folder that cannot be read does. They were
	// hidden, and purged a month later with their plays and playlist places.
	// So is a folder in it that a drive was mounted on, when the drive is away.
	away, err := s.mountsAway(ctx, folder, dirNames)
	if err != nil {
		return res, err
	}
	driveAway := map[string]bool{}
	for _, dir := range away {
		driveAway[dir] = true
		unread = append(unread, dir)
	}
	for _, dir := range unread {
		kept := 0
		for _, st := range states {
			if st.Path == dir || strings.HasPrefix(st.Path, dir+string(filepath.Separator)) {
				onDisk[st.Path] = true
				kept++
			}
		}
		if kept > 0 && len(res.Problems) < 5 {
			if driveAway[dir] {
				res.Problems = append(res.Problems, fmt.Sprintf("%s is empty where a drive was mounted: its %d songs were kept as they are (is the drive mounted?)", filepath.Base(dir), kept))
			} else {
				res.Problems = append(res.Problems, fmt.Sprintf("%s cannot be read: its %d songs were kept as they are", filepath.Base(dir), kept))
			}
		}
	}
	var toRead []diskFile
	// Whether a picture is still in the picture store, asked once a picture.
	kept := map[string]bool{}
	pictureLost := func(hash string) bool {
		if hash == "" {
			return false
		}
		there, asked := kept[hash]
		if !asked {
			there = s.art.Has(hash)
			kept[hash] = there
		}
		return !there
	}
	for _, f := range files {
		onDisk[f.path] = true
		st, seen := byPath[f.path]
		// Its change time too: a tag edited in place by a tool that keeps the file's time,
		// into the tag's padding (the size stays), changes nothing else. (Not for moving a
		// song: a file moved keeps its size and time, and is read again once for it.)
		changed := !seen || st.Missing || st.Size != f.size || st.Mtime != f.mtime || (st.Ctime != 0 && f.ctime != 0 && st.Ctime != f.ctime)
		if changed && !force {
			// (Also a file the library knows, that was changed into something that
			// cannot be read: it was read again, and failed again, at every pass.)
			if why, ok := s.wasUnread(f); ok {
				// It could not be read, and it is the same file: said again, not read again.
				res.Failed++
				if len(res.Problems) < 5 {
					res.Problems = append(res.Problems, filepath.Base(f.path)+": "+why)
				}
				continue
			}
		}
		// A file that has not changed is not read again, with three exceptions. Its own
		// picture is gone from the picture store (the store is a cache: it is not in a
		// backup, and a restored server had every song's cover as a name for a picture
		// that was nowhere, for good). Or its picture could not be copied out last time
		// (tried a few times, not for ever). Or its picture is a square cover padded to a
		// wider one, kept before such a picture was kept as its square: read again, it is.
		if changed || force || pictureLost(st.Art) || s.pictureOwed(f.path) || s.coverPadded(st.Art) {
			// A program, a script or an archive given a song's name (a fake share) is no
			// song: never read as one, and a song's file replaced by one is a song whose
			// file is gone (hidden, and back with a real file), not a song that plays it.
			if err := fakefile.Check(f.path); err != nil {
				slog.Warn("music: refused a file named as a song that is not one", "file", f.path, "err", err)
				delete(onDisk, f.path)
				res.Failed++
				if len(res.Problems) < 5 {
					res.Problems = append(res.Problems, filepath.Base(f.path)+": "+err.Error())
				}
				continue
			}
			toRead = append(toRead, f)
			continue
		}
		// Unchanged: only a lyrics file beside it may have come or gone.
		want := f.lyrics
		if want == "" && st.HasText {
			want = "embedded"
		}
		if want != st.Lyrics {
			if err := s.store.SetMusicTrackLyrics(ctx, st.ID, want); err != nil {
				return res, err
			}
		}
	}

	s.forgetUnread(folder.Root, onDisk)
	s.forgetMemos(folder.Root, dirNames)
	s.mu.Lock()
	s.status.Total += len(toRead)
	s.mu.Unlock()

	// Names the library knows as one artist: its artist folders, the artists it already
	// has, and every artist tag of this pass that names one artist plainly.
	// Of the artists it already has only those whose name is plainly one: a tag that was
	// left whole once ("Alpha & Beta", read before any song of Alpha's was there) became an
	// artist, and as an artist it was "known" and never taken apart again, whatever came
	// later and however often everything was read anew. Artist folders count as they are,
	// those of every music folder.
	// (Asked only when there is a file to read: it is every artist there is.)
	knownNames := map[string]bool{}
	if len(toRead) > 0 {
		names, err := s.store.MusicArtistNames(ctx)
		if err != nil {
			return res, err
		}
		for _, name := range names {
			if plainName(name) {
				knownNames[Fold(name)] = true
				if strings.Contains(name, "/") {
					knownNames[slashKey(name)] = true
				}
			}
		}
	}
	for _, f := range files {
		if f.top != "" {
			knownNames[Fold(f.top)] = true
		}
	}
	// The rows of the other music folders: a file that is new here may have come from one
	// of them (see takeElsewhere).
	var elsewhere []store.MusicFileState
	var otherTops []string // the folders at the top of the other music folders
	several := false       // there are other music folders
	if folders, ferr := s.store.MusicFolders(ctx); ferr == nil {
		for _, other := range folders {
			if other.ID == folder.ID {
				continue
			}
			several = true
			entries, _ := os.ReadDir(other.Root)
			for _, e := range entries {
				if e.IsDir() && !strings.HasPrefix(e.Name(), ".") {
					knownNames[Fold(e.Name())] = true
					otherTops = append(otherTops, e.Name())
				}
			}
			// Only from a folder that is there. One whose drive is away (an empty folder
			// stands in its place) is left alone by its own pass; here every one of its
			// files "was gone", and a new copy of a song arriving in this folder took the
			// row of the copy on the drive: when the drive came back, the file that had
			// never moved was a new song, without its plays, out of its playlists.
			if len(toRead) > 0 && len(entries) > 0 {
				rows, rerr := s.store.MusicFileStates(ctx, other.ID)
				if rerr != nil {
					return res, rerr
				}
				elsewhere = append(elsewhere, rows...)
			}
		}
	}
	// And from the folders taken out of the library, whatever is in them: they were taken
	// out on purpose (not a drive that is away), and their songs wait, hidden, for a folder
	// that brings them back (the folder moved to another path, or another holding the
	// same files): see store.DeleteMusicFolder.
	if len(toRead) > 0 {
		rows, rerr := s.store.RemovedMusicFolderStates(ctx)
		if rerr != nil {
			return res, rerr
		}
		elsewhere = append(elsewhere, rows...)
	}
	isKnown := func(folded string) bool { return knownNames[folded] }

	// The MusicBrainz release groups of the library's albums, but of the files read again
	// now (which may say another), and the songs of this pass as they are saved.
	groups := releaseGroups{}
	if len(toRead) > 0 {
		reading := make(map[string]bool, len(toRead))
		for _, f := range toRead {
			reading[f.path] = true
		}
		songs, err := s.store.MusicReleaseGroupSongs(ctx)
		if err != nil {
			return res, err
		}
		for _, g := range songs {
			if !reading[g.Path] {
				groups.add(plainAlbumKey(g.AlbumKey), g.ReleaseGroup, filepath.Dir(g.Path))
			}
		}
	}

	// Rows whose file is not where it was: a new file of the same song takes one over.
	var left []store.MusicFileState
	for _, st := range states {
		if !onDisk[st.Path] {
			left = append(left, st)
		}
	}
	gone, others := newDeparted(left, false), newDeparted(elsewhere, true)
	// The songs that are there, by identity (for a row that leaves while another file of
	// the same song stays).
	here := map[string]string{}
	for _, st := range states {
		if onDisk[st.Path] && !st.Missing {
			here[st.Identity] = st.ID
		}
	}

	// Whether this pass has written anything the albums and artists are worked out from
	// (see catalogInLine): said at the first such write, so that a pass that fails after
	// it leaves the working-out owed.
	wrote := false
	touch := func() {
		if !wrote {
			wrote = true
			s.catalogTouched()
		}
	}
	now := time.Now()
	// save writes down the song a file was read as.
	save := func(r read) error {
		touch()
		row := buildRow(folder.ID, r, isKnown)
		if al := row.Album; al != nil {
			dir := filepath.Dir(r.file.path)
			groups.add(al.Key, row.MBReleaseGroup, dir)
			if key := groups.key(al.Key, row.MBReleaseGroup, dir); key != al.Key {
				al.Key, al.ID = key, keyID("album", key)
			}
		}
		st, seen := byPath[r.file.path]
		switch {
		case seen:
			row.ID = st.ID
			// Put right as another song: it is no longer "the copy of that song that is
			// there". Left in the list, a file of the old song that went in this same pass
			// handed its plays to this row, a different song, and was removed.
			if st.Identity != row.Identity && here[st.Identity] == st.ID {
				delete(here, st.Identity)
			}
			if st.Missing {
				res.Moved++ // back where it was
			} else {
				res.Updated++
			}
		default:
			// Whose row a new file takes over, the surest first:
			// the row at this very path, of a folder taken out of the library (added
			// again, or one around it: the file itself);
			old, ok := others.at(r.file.path)
			if !ok {
				// the same song's, of this size (the file itself, moved);
				old, ok = gone.sameFile(row.Identity, r.file.size)
			}
			if !ok {
				// the same bytes with the same date under another name: a file whose song
				// is told by its place (no title tag: the file's name; an artist tag of
				// two: the folder's artist leads) was moved, and reads as another song;
				old, ok = gone.bytes(r.file.size, r.file.mtime)
			}
			if !ok {
				// another copy of the same song that left here (an MP3 for the FLAC);
				old, ok = gone.song(row.Identity, row.DurationMs)
			}
			if !ok {
				// a file tagged the same that was read as another song: which song a file
				// is goes by what the library knew of names when it was read, and a better
				// copy read later, with more names known, did not match its own song;
				old, ok = gone.tagged(TagKey(row.Artist, row.Title), row.DurationMs)
			}
			if !ok {
				// moved here from another music folder (each folder's scan saw only its own
				// rows, so the song was new here and lost there, with its history): the
				// same bytes whatever they read as here,
				old, ok = others.bytes(r.file.size, r.file.mtime)
			}
			if !ok {
				// or another copy of the song that left another music folder.
				old, ok = others.song(row.Identity, row.DurationMs)
			}
			if ok {
				row.ID = old.ID
				res.Moved++
			} else {
				row.ID = uuid.NewString()
				res.Added++
			}
			// A new song is as new as its file (a library read for the first time is not
			// all "added today"), never newer than now.
			row.AddedAt = time.Unix(0, r.file.mtime)
			if row.AddedAt.After(now) {
				row.AddedAt = now
			}
		}
		if err := s.store.SaveMusicTrack(ctx, row); err != nil {
			return fmt.Errorf("saving %s: %w", filepath.Base(r.file.path), err)
		}
		here[row.Identity] = row.ID
		return nil
	}

	// The files are read, and their songs written down, a batch at a time. All of a folder
	// was read before any of it was written down: a first scan of a large folder that was
	// stopped before its last file had nothing to show for itself, and what was read of
	// every file, lyrics and all, was held at once.
	//
	// Which artists a tag names can go by which names are known, and those of this pass
	// are all known only at its end. A file whose tags hold what may separate two artists
	// therefore waits for the end; any other (nearly all) is the same song whatever is
	// known, and is written down with its batch.
	batch := s.batch
	if batch < 1 {
		batch = scanBatch
	}
	var waiting, failed []read
	for at := 0; at < len(toRead); at += batch {
		reads := s.readFiles(ctx, toRead[at:min(len(toRead), at+batch)])
		if err := ctx.Err(); err != nil {
			return res, err
		}
		for _, r := range reads {
			if r.err != nil {
				failed = append(failed, read{file: r.file, err: r.err})
				continue
			}
			if r.info.Artist != "" && plainName(r.info.Artist) {
				knownNames[Fold(r.info.Artist)] = true
				if strings.Contains(r.info.Artist, "/") {
					knownNames[slashKey(r.info.Artist)] = true
				}
			}
			// A file that names each artist by itself (a list) says each is one name.
			if len(r.info.Artists) > 1 {
				for _, name := range r.info.Artists {
					if plainName(name) && !strings.Contains(name, "/") {
						knownNames[Fold(name)] = true
					}
				}
			}
			if !namesSettled(r) {
				waiting = append(waiting, r)
				continue
			}
			if err := save(r); err != nil {
				return res, err
			}
		}
	}
	for _, r := range waiting {
		if err := save(r); err != nil {
			return res, err
		}
	}
	// An album found to hold two release groups in this pass: its songs saved before
	// that was known (in this pass or before it) are put on their group's album.
	if moved, err := s.releaseGroupsApart(ctx, groups); err != nil {
		return res, err
	} else if moved {
		touch()
	}

	// Could anything be read at all? When not one file could and many could not, that is
	// the program's doing (it is missing, or shut out of the folder), and remembering it
	// of each file would leave the whole folder unread for hours after it is put right.
	remember := len(failed) < len(toRead) || len(failed) < unreadAllFailed
	if !remember {
		slog.Warn("music: not one file could be read: is ffprobe working? (they are tried again at the next pass)", "folder", folder.Name, "files", len(failed))
	}
	for _, r := range failed {
		res.Failed++
		if len(res.Problems) < 5 {
			res.Problems = append(res.Problems, filepath.Base(r.file.path)+": "+r.err.Error())
		}
		slog.Warn("music: file not read", "file", r.file.path, "err", r.err)
		// Remembered when it is the file's own doing: it is there and can be opened,
		// and reading it failed. A drive that went away mid-pass is not.
		if remember {
			if fi, err := os.Stat(r.file.path); err == nil && fi.Mode().IsRegular() {
				keep := unreadKept
				if errors.Is(r.err, ffmpeg.ErrStopped) {
					keep = unreadKeptStopped
				}
				s.noteUnread(r.file, r.err.Error(), keep)
			}
		}
	}

	// What is left of `gone` has no file any more. Where another file of the same song is
	// there, it inherits the plays and the favourite mark, and the row goes; otherwise the
	// row is hidden and kept for a while.
	var missing []string
	leftover := gone.left()
	// The copy that stays may be in another music folder: asked once for all that left.
	// (Each folder knew only its own rows: a song's MP3 deleted from one folder, with its
	// FLAC in another, was hidden with its plays, its favourite and its playlist places,
	// and dropped a month later.)
	var heirsElsewhere map[string]string
	if several && len(leftover) > 0 {
		identities := make([]string, 0, len(leftover))
		for _, st := range leftover {
			if _, ok := here[st.Identity]; !ok {
				identities = append(identities, st.Identity)
			}
		}
		if heirsElsewhere, err = s.store.MusicPresentElsewhere(ctx, folder.ID, identities); err != nil {
			return res, err
		}
	}
	for _, st := range leftover {
		heir, ok := here[st.Identity]
		if !ok {
			heir, ok = heirsElsewhere[st.Identity]
		}
		if ok && heir != st.ID {
			touch()
			if err := s.store.MoveMusicUserData(ctx, st.ID, heir); err != nil {
				return res, err
			}
			if err := s.store.DeleteMusicTrack(ctx, st.ID); err != nil {
				return res, err
			}
			res.Moved++
			continue
		}
		if !st.Missing {
			missing = append(missing, st.ID)
		}
	}
	if len(missing) > 0 {
		touch()
	}
	if err := s.store.MarkMusicMissing(ctx, missing); err != nil {
		return res, err
	}
	res.Missing = len(missing)
	if n, err := s.store.PurgeMusicMissing(ctx, folder.ID, now.Add(-missingKept)); err != nil {
		return res, err
	} else {
		res.Removed = n
		if n > 0 {
			touch()
		}
	}

	// What the folder's own folders say of covers and spellings. Its songs are the ones
	// read at the start when the pass wrote nothing.
	tracks := states
	if wrote {
		if tracks, err = s.store.MusicFileStates(ctx, folder.ID); err != nil {
			return res, err
		}
	}
	look := s.folderPictures(folder, tracks, dirNames, otherTops, unread)
	// Nothing was written since the albums and artists were last brought in line with
	// the songs, and the folders say what they said then: there is nothing to bring in
	// line. (It was done at every pass of every folder all the same: every album and
	// every artist worked out again from every song, a second of the one database
	// connection in a library of a hundred thousand, every ten minutes.)
	// (A pass that wrote anything is not in line: its first write said so.)
	if s.catalogInLine(folder.ID, look) {
		return res, nil
	}
	for _, sp := range look.spellings {
		if err := s.store.RenameMusicArtist(ctx, sp.id, sp.name, SortName(sp.name), sp.keep...); err != nil {
			return res, err
		}
	}
	// An album or an artist all of whose songs were renamed to another keeps what the
	// profiles noted about it (before the catalog drops what no song names any more).
	// Which became which was written down as each song was saved, at this pass or at one
	// that did not get this far.
	if err := s.store.CarryPendingMusicMarks(ctx); err != nil {
		return res, err
	}
	if err := s.store.RefreshMusicCatalog(ctx, folder.ID, look.albumArt, look.artistArt); err != nil {
		return res, err
	}
	s.catalogBroughtInLine(folder.ID, look)
	return res, nil
}

// scanBatch is how many files are read before their songs are written down.
const scanBatch = 200

// namesSettled reports a file that is the same song whatever names the library knows:
// neither its artist tag nor its album artist holds what may separate two artists (or
// the file names each artist by itself).
func namesSettled(r read) bool {
	artist := r.info.Artist
	if artist == "" {
		artist = r.file.top
	}
	if len(r.info.Artists) <= 1 && (!plainName(artist) || r.info.ArtistsSlashed != "") {
		return false
	}
	return r.info.Album == "" || r.info.AlbumArtist == "" || plainName(r.info.AlbumArtist)
}

// folderLook is what a music folder's own folders say of its albums and artists: the
// cover files, the artists' pictures, and how the artists' folders are spelled.
type folderLook struct {
	albumArt, artistArt map[string]string
	spellings           []artistSpelling
}

// artistSpelling is an artist to be spelled as their folder is (see store.RenameMusicArtist).
type artistSpelling struct {
	id, name string
	keep     []string
}

// catalogInLine reports that the albums and artists were brought in line with the songs
// (store.RefreshMusicCatalog) after the last write to any song, by a pass of this folder
// that found its folders saying what they say now. Nothing is kept across a restart: the
// first pass of each folder brings them in line.
func (s *Service) catalogInLine(folderID int64, look folderLook) bool {
	s.catalogMu.Lock()
	defer s.catalogMu.Unlock()
	was, ok := s.inLine[folderID]
	return ok && reflect.DeepEqual(was, look)
}

func (s *Service) catalogBroughtInLine(folderID int64, look folderLook) {
	s.catalogMu.Lock()
	defer s.catalogMu.Unlock()
	// What this folder's folders say has changed: a cover it no longer gives may be given
	// by another music folder now, which that folder's next pass sees to.
	if was, ok := s.inLine[folderID]; s.inLine == nil || (ok && !reflect.DeepEqual(was, look)) {
		s.inLine = map[int64]folderLook{}
	}
	s.inLine[folderID] = look
}

// catalogTouched: something the albums and artists are worked out from was written (a
// song saved, hidden or removed, by a pass of any folder; a folder removed).
func (s *Service) catalogTouched() {
	s.catalogMu.Lock()
	s.inLine = nil
	s.catalogMu.Unlock()
}

// plainName reports whether an artist tag holds nothing that could separate two artists.
func plainName(tag string) bool {
	if len(splitAny(tag, strongSeps)) > 1 {
		return false
	}
	return !strings.Contains(tag, ", ") && !strings.Contains(tag, " & ") && !strings.Contains(strings.ToLower(tag), " x ")
}

func abs64(n int64) int64 {
	if n < 0 {
		return -n
	}
	return n
}

// readFiles reads the tags and the picture of each file, several at a time.
func (s *Service) readFiles(ctx context.Context, files []diskFile) []read {
	out := make([]read, len(files))
	workers := s.Workers
	if workers < 1 {
		workers = 1
	}
	var wg sync.WaitGroup
	next := make(chan int)
	for w := 0; w < workers; w++ {
		wg.Add(1)
		safe.Go("music: reading songs", func() {
			defer wg.Done()
			for i := range next {
				// A file that panics the reader is one that could not be read (noted as such
				// below, not read again at every pass); the others are read on.
				if err := safe.Do("music: reading a song", files[i].path, func() { out[i] = s.readOne(ctx, files[i]) }); err != nil {
					out[i] = read{file: files[i], err: err}
				}
				s.mu.Lock()
				s.status.Done++
				s.mu.Unlock()
			}
		})
	}
	for i := range files {
		if ctx.Err() != nil {
			break
		}
		next <- i
	}
	close(next)
	wg.Wait()
	return out
}

// testHookRead, when set (tests), is called as a file is read.
var testHookRead func(path string)

func (s *Service) readOne(ctx context.Context, f diskFile) read {
	if testHookRead != nil {
		testHookRead(f.path)
	}
	r := read{file: f}
	r.info, r.err = ReadFile(ctx, s.ff, f.path)
	if r.err != nil {
		return r
	}
	if r.info.PictureStream >= 0 {
		// A picture that cannot be copied out or is not an image is no picture: the song
		// is still a song.
		data, err := EmbeddedPicture(ctx, s.ff, f.path, r.info.PictureStream)
		if err == nil {
			var hash string
			if hash, err = s.art.Put(data); err == nil {
				r.art = hash
			}
		}
		// Said, and tried again at the next passes: a picture that could not be copied
		// out once (ffmpeg was killed, the disk of the cache was full) was gone for good
		// and without a word, since a file that has not changed is not read again. One
		// that is no picture (ErrNotAPicture) is simply none.
		if err != nil && !errors.Is(err, ErrNotAPicture) && ctx.Err() == nil {
			slog.Warn("music: a song's picture could not be kept", "file", f.path, "err", err)
			s.pictureFailed(f.path)
		} else {
			s.pictureDone(f.path)
		}
	}
	return r
}

// pictureTries is how often a picture that could not be copied out is tried again.
const pictureTries = 3

// pictureFailed notes that a file's picture could not be kept; pictureOwed says whether
// it is still to be tried again; pictureDone that it is settled.
func (s *Service) pictureFailed(path string) {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	if s.picOwed == nil {
		s.picOwed = map[string]int{}
	}
	if len(s.picOwed) < maxUnread {
		s.picOwed[path]++
	}
}

func (s *Service) pictureOwed(path string) bool {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	n := s.picOwed[path]
	return n > 0 && n < pictureTries
}

func (s *Service) pictureDone(path string) {
	s.unreadMu.Lock()
	defer s.unreadMu.Unlock()
	delete(s.picOwed, path)
}

// Identity says which song a file is: its main artist and its title, folded. Two files
// with the same identity are the same song (an MP3 and the FLAC that replaces it).
func Identity(artist, title string) string { return Fold(artist) + keySep + Fold(title) }

// keySep stands between the parts of a key. Not a NUL: SQLite's LIKE reads text as far as
// the first one, and albums are searched by their key.
const keySep = "\x1f"

// AlbumKey says which album a song is on: the album's artist and its title, folded.
func AlbumKey(albumArtist, title string) string {
	return Fold(albumArtist) + keySep + leadingSign(title) + Fold(title)
}

// leadingSign is a title's first word when that word is nothing but signs and more
// follows it ("÷ (Deluxe)", "+ (Deluxe)"): folding drops signs, so those two were one
// album, with the songs of both under whichever title was read first. Titles that do not
// begin so (nearly all) fold as they did.
func leadingSign(title string) string {
	words := strings.Fields(title)
	if len(words) < 2 {
		return ""
	}
	for _, r := range words[0] {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			return ""
		}
	}
	return words[0] + " "
}

func artistRow(name string) store.MusicArtistRow {
	return store.MusicArtistRow{ID: ArtistID(name), Key: Fold(name), Name: name, SortName: SortName(name)}
}

// buildRow turns what a file says into its track row (the id is set by the caller).
func buildRow(folderID int64, r read, known func(string) bool) *store.MusicTrackRow {
	info, f := r.info, r.file
	known = folderNamed(known, f.nested, info.Artist, info.AlbumArtist)
	title := info.Title
	if title == "" {
		title = TitleFromName(f.path)
	}
	// The artist tag, or the artist folder for a file that has none.
	artistTag := info.Artist
	if artistTag == "" {
		artistTag = f.top
	}
	var names []string
	if len(info.Artists) > 1 {
		names = orderCredits(info.Artists, artistTag, f.top) // the file names each artist itself
	} else if parts := slashedArtists(info.ArtistsSlashed, known); parts != nil {
		names = orderCredits(parts, artistTag, f.top) // Picard's ID3v2.3 list
	} else if parts := slashCredits(artistTag, info.AlbumArtist, known); parts != nil {
		var all []string
		for _, part := range parts {
			all = append(all, Credits(part, f.top, known)...)
		}
		names = orderCredits(all, artistTag, f.top)
	} else {
		names = Credits(artistTag, f.top, known)
	}
	if artistTag == "" {
		artistTag = names[0]
	}
	// The tag as it is shown: a list of names joined by ";" (ffprobe joins a field the
	// file has several of so, and so does the file's own tag's list) as names.
	// (Only the well-known names that hold a ";" are kept whole here: folded, a list
	// joined by ";" is the name of the folder the duo's songs are in, "Kestrel & Marlowe",
	// and was shown "Kestrel;Marlowe".)
	if len(info.ArtistValues) > 1 && artistTag == info.Artist {
		artistTag = joinNames(info.ArtistValues)
	} else {
		artistTag = shownArtist(artistTag, wellKnown)
	}
	credits := make([]store.MusicArtistRow, 0, len(names))
	for _, n := range names {
		credits = append(credits, artistRow(n))
	}

	row := &store.MusicTrackRow{
		FolderID: folderID, Path: f.path, Size: f.size, Mtime: f.mtime, Ctime: f.ctime, MBReleaseGroup: info.MBReleaseGroup,
		Identity: Identity(names[0], title), Title: title, SortTitle: SortName(title),
		Artist: artistTag, Credits: credits,
		Disc: info.Disc, Track: info.Track, Year: info.Year, Genres: info.Genres,
		DurationMs: info.DurationMs, Container: info.Container, Codec: info.Codec, Bitrate: info.Bitrate,
		SampleRate: info.SampleRate, BitDepth: info.BitDepth, Channels: info.Channels,
		Art: r.art, LyricsText: lyricsOrNothing(info.Lyrics), MBRecording: info.MBRecording, MBAlbum: info.MBAlbum,
		GainTrack: info.GainTrack, PeakTrack: info.PeakTrack, GainAlbum: info.GainAlbum, PeakAlbum: info.PeakAlbum,
	}
	row.Lyrics = f.lyrics
	if row.Lyrics == "" && row.LyricsText != "" {
		row.Lyrics = "embedded"
	}
	album := info.Album
	if album == "" && info.Title == "" {
		// A file with no tags at all, in Artist/Album/NN - Title (the layout Jellyfin
		// documents): its album is its folder, its number the one its name begins with.
		if folder, year, disc, ok := albumOfFolder(f); ok {
			album = folder
			if row.Year == 0 {
				row.Year = year
			}
			if row.Disc == 0 {
				row.Disc = disc
			}
			if row.Track == 0 {
				row.Track = numberOfName(f.path)
			}
		}
	}
	search := []string{title, artistTag, album}
	search = append(search, names...)
	row.Search = Fold(strings.Join(search, " "))

	if album != "" {
		albumArtist := names[0]
		// The album artist the file names, else "Various Artists" for a compilation that
		// names none. The flag came first: a soundtrack tagged with its artist AND as a
		// compilation (iTunes sets the flag on mixes and soundtracks) was filed under
		// Various Artists and gone from its artist's albums.
		switch {
		case info.AlbumArtist != "":
			// Shown as names where it is a list kept whole (its folder's name, folded):
			// its id and the album's key go by the name folded, which this does not move.
			albumArtist = shownArtist(Credits(info.AlbumArtist, f.top, known)[0], wellKnown)
			if va := Fold(albumArtist); va == "various artists" || va == "various" || va == "va" {
				albumArtist = VariousArtists
			}
		case info.Compilation:
			albumArtist = VariousArtists
		}
		key := AlbumKey(albumArtist, album)
		row.Album = &store.MusicAlbumRow{ID: keyID("album", key), Key: key, Title: album, SortTitle: SortName(album), Artist: artistRow(albumArtist)}
		row.AlbumArtist = albumArtist
	}
	return row
}

// placeholderAlbums are folder names that say a song's album is not known, as download
// tools and players name the folder they put such a song in (folded).
var placeholderAlbums = map[string]bool{
	"unknown album": true, "unknown": true, "untitled": true, "untitled album": true, "no album": true,
	"singles": true, "misc": true, "miscellaneous": true, "various": true, "various artists": true,
}

var (
	reFolderYear = regexp.MustCompile(`^(.*\S)\s*[(\[]((?:1[5-9]|20)\d\d)[)\]]$`)
	reDiscFolder = regexp.MustCompile(`(?i)^(?:cd|disc|disk)\s*0*([1-9]\d?)$`)
)

// albumOfFolder is the album an untagged file's folder names: the folder below its artist
// folder that holds it and at least one other song ("Artist/Album/", the album's year
// after it: "Album (1999)"), or above its disc folder ("Album/CD2": disc 2). ok is false
// for a file in its artist's own folder, alone in its folder, or in a folder named as
// one whose songs have no album ("Unknown Album").
func albumOfFolder(f diskFile) (album string, year, disc int, ok bool) {
	if len(f.nested) == 0 || f.songsBeside < 2 {
		return "", 0, 0, false
	}
	album = f.nested[len(f.nested)-1]
	if m := reDiscFolder.FindStringSubmatch(album); m != nil {
		if len(f.nested) < 2 {
			return "", 0, 0, false
		}
		disc, _ = strconv.Atoi(m[1])
		album = f.nested[len(f.nested)-2]
	}
	if m := reFolderYear.FindStringSubmatch(album); m != nil {
		album = m[1]
		year, _ = strconv.Atoi(m[2])
	}
	album = strings.TrimSpace(album)
	if album == "" || placeholderAlbums[Fold(album)] || reDiscFolder.MatchString(album) {
		return "", 0, 0, false
	}
	return album, year, disc, true
}

// numberOfName is the place an untagged file's name gives it: "07 - Song" is track 7,
// the number TitleFromName takes off its title (0 for none).
func numberOfName(path string) int {
	stem := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
	return leadingNumber(strings.TrimRight(strings.TrimSpace(reTrackPrefix.FindString(stem)), "-._)"))
}

// folderNamed adds to the names known as one artist (known) the name of a folder the file
// sits in below its top folder that is its artist tag or its album artist's, whole
// ("Genres/Pop/Peter, Bjorn and John/"): the folder says the tag is one name, as an
// artist folder at the top does, and the same tags give the same artists at any depth
// (Jellyfin and Plex keep the name whole there too). Not a name holding what always
// separates two artists ("A feat. B"): tools that file songs by their album artist's tag
// name a folder so. Such a folder does not lead the credits, as a top folder does: that
// would give the songs of a library already read another main artist.
func folderNamed(known func(string) bool, nested []string, tags ...string) func(string) bool {
	var named map[string]bool
	for _, dir := range nested {
		k := Fold(dir)
		if k == "" || len(splitAny(dir, strongSeps)) > 1 {
			continue
		}
		for _, tag := range tags {
			if tag != "" && Fold(tag) == k {
				if named == nil {
					named = map[string]bool{}
				}
				named[k] = true
			}
		}
	}
	if named == nil {
		return known
	}
	return func(folded string) bool { return named[folded] || (known != nil && known(folded)) }
}

// slashedArtists reads an ID3v2.3 ARTISTS value with a "/" in it and no MusicBrainz ids
// ("Kestrel/Marlowe": FileInfo.ArtistsSlashed) as the names between the slashes, only
// where every one of them is an artist the library knows and the whole is not a name it
// knows as written, slash and all (slashKey): "AC/DC" (an artist of its own, filed in
// "AC/" as download tools cut its name) stays whole even where "AC" and "DC" are artists
// too. nil: not such a list. (The whole is not looked up folded: folded, "Kestrel/Marlowe"
// is the duo's folder "Kestrel & Marlowe".)
func slashedArtists(value string, known func(string) bool) []string {
	if value == "" || known == nil || wholeNames[Fold(value)] || known(slashKey(value)) {
		return nil
	}
	parts := strings.Split(value, "/")
	if len(parts) < 2 || len(parts) > maxOwnValues {
		return nil
	}
	for i, p := range parts {
		parts[i] = strings.TrimSpace(p)
		if k := Fold(parts[i]); k == "" || !(wholeNames[k] || known(k)) {
			return nil
		}
	}
	return parts
}

// slashKey is how a name with a "/" in it is kept among the names the library knows (the
// folded names), as written: lower case, after a "/" that no folded name begins with
// (Fold makes a slash a space). See slashedArtists.
func slashKey(name string) string { return "/" + strings.ToLower(strings.TrimSpace(name)) }

// slashCredits reads an artist tag in which a bare "/" stands between artists ("Joost/
// bbno$"): only where what comes before the first one is the artist the file's own
// album-artist tag names. A slash is no separator anywhere else: it is in names ("AC/DC",
// "HUNTR/X", "K/DA"), and download tools cut folder names at it (AC/DC's folder is "AC"),
// so a folder never says that one is. What follows is cut at each bare slash too, unless
// it is a name the library knows ("Joost/AC/DC"). nil: the tag is not such a one.
func slashCredits(tag, albumArtist string, known func(string) bool) []string {
	albumArtist = strings.TrimSpace(albumArtist)
	if albumArtist == "" || Fold(albumArtist) == Fold(VariousArtists) {
		return nil
	}
	i := strings.Index(tag, "/")
	if i <= 0 || i == len(tag)-1 || tag[i-1] == ' ' || tag[i+1] == ' ' || Fold(tag[:i]) != Fold(albumArtist) {
		return nil
	}
	first, rest := strings.TrimSpace(tag[:i]), strings.TrimSpace(tag[i+1:])
	if rest == "" {
		return nil
	}
	parts := []string{first}
	if f := Fold(rest); wholeNames[f] || (known != nil && known(f)) {
		return append(parts, rest)
	}
	for _, p := range strings.Split(rest, "/") {
		if p = strings.TrimSpace(p); p != "" {
			parts = append(parts, p)
		}
	}
	return parts
}

// folderPictures finds the pictures kept in the folders: an album's ("cover.jpg" in a
// folder that holds that album and nothing else) and an artist's (in the artist's folder:
// see artistPictureNames and artistFolder). It also gives each artist the spelling of
// their folder ("Bring Me the Horizon"), whatever the tags of single files say.
//
// tracks are this folder's songs, and of each only where it is, its album and who leads
// it. (Every song of the whole library was read for it, in full and in title order: a
// second and a half of the database, in a library of a hundred thousand, at every pass of
// every folder, with nothing changed.)
func (s *Service) folderPictures(folder model.MusicFolder, tracks []store.MusicFileState, dirNames map[string][]string, otherTops, unread []string) folderLook {
	root := filepath.Clean(folder.Root)
	albumsIn := map[string]map[string]bool{}  // folder -> the albums of the songs directly in it
	albumDirs := map[string]map[string]bool{} // album -> the folders its songs are in
	leaders := map[string]map[string]bool{}   // top folder -> the artists leading its songs
	topAlbums := map[string]map[string]bool{} // top folder -> the albums of every song under it ("" for none)
	ownerDirs := map[string]map[string]bool{} // artist -> the folders of the songs that are theirs (see owner)
	dirHolder := map[string]string{}          // folder -> whose every song directly in it is (mixed: several)
	for _, t := range tracks {
		if t.Missing || !within(t.Path, folder.Root) {
			continue
		}
		dir := filepath.Dir(t.Path)
		if albumsIn[dir] == nil {
			albumsIn[dir] = map[string]bool{}
		}
		albumsIn[dir][t.AlbumID] = true
		if t.AlbumID != "" {
			if albumDirs[t.AlbumID] == nil {
				albumDirs[t.AlbumID] = map[string]bool{}
			}
			albumDirs[t.AlbumID][dir] = true
		}
		// Whose a song is, for the artists' folders: its album's artist (a guest who leads
		// a song of the album does not make the album theirs), or who leads it when it is
		// on no album.
		owner := t.ArtistID
		if t.AlbumID != "" && t.AlbumArtist != "" {
			owner = ArtistID(t.AlbumArtist)
		}
		if ownerDirs[owner] == nil {
			ownerDirs[owner] = map[string]bool{}
		}
		ownerDirs[owner][dir] = true
		if was, ok := dirHolder[dir]; !ok {
			dirHolder[dir] = owner
		} else if was != owner {
			dirHolder[dir] = mixed
		}
		if top := topDir(folder.Root, t.Path); top != "" {
			if leaders[top] == nil {
				leaders[top] = map[string]bool{}
				topAlbums[top] = map[string]bool{}
			}
			leaders[top][t.ArtistID] = true
			topAlbums[top][t.AlbumID] = true
		}
	}
	// Whose every song at or below each folder is (mixed: several), from the folders the
	// songs are in up to the music folder.
	holders := map[string]string{}
	for dir, owner := range dirHolder {
		for at := dir; at != root && len(at) > len(root); at = filepath.Dir(at) {
			was, ok := holders[at]
			if ok && (was == owner || was == mixed) {
				break // (what is above it says so already)
			}
			if !ok {
				holders[at] = owner
			} else if was != owner {
				holders[at] = mixed
			}
		}
	}
	albumArt, artistArt := map[string]string{}, map[string]string{}
	var spellings []artistSpelling
	// Whether a folder directly under the music folder is one album's and nothing else's
	// ("Artist - Album/"): as a rule such a folder is an artist's, with loose songs.
	wholeTop := func(dir, album string) bool {
		albums := topAlbums[filepath.Base(dir)]
		return filepath.Dir(dir) == root && len(albums) == 1 && albums[album]
	}
	// A folder that could not be looked into (see scanFolder) says nothing about its
	// pictures either: what its albums and artists show stays as it is. (Their songs were
	// kept and their covers taken away, until the folder could be read again.)
	notSeen := func(dir string) bool {
		for _, u := range unread {
			if dir == u || within(dir, u) {
				return true
			}
		}
		return false
	}
	discParents := map[string]bool{} // folders holding an album's disc folders and nothing else
	for album, dirs := range albumDirs {
		for dir := range dirs {
			if notSeen(dir) {
				albumArt[album] = store.MusicArtAsItIs
			}
		}
		if albumArt[album] != "" {
			continue
		}
		// Where the album's cover file is looked for.
		var look []string
		if len(dirs) == 1 {
			for dir := range dirs {
				// The folder is the album's own: nothing else is in it, and it is not an
				// artist's folder with loose songs (whose picture would be the artist's).
				if len(albumsIn[dir]) == 1 && dir != root && (filepath.Dir(dir) != root || wholeTop(dir, album)) {
					look = []string{dir}
				}
			}
		} else {
			// An album kept in a folder a disc ("Album/CD1", "Album/CD2"): the folder the
			// discs are in, when that is the album's own, and then the discs themselves.
			// (Songs in two folders were no album's folder at all, and such an album had
			// no cover unless its files carried one.)
			parent, discs, own := "", make([]string, 0, len(dirs)), true
			for dir := range dirs {
				if parent == "" {
					parent = filepath.Dir(dir)
				}
				own = own && filepath.Dir(dir) == parent && len(albumsIn[dir]) == 1
				discs = append(discs, dir)
			}
			if inParent := albumsIn[parent]; len(inParent) > 1 || (len(inParent) == 1 && !inParent[album]) {
				own = false // other songs lie beside the discs
			}
			if own && parent != root && (filepath.Dir(parent) != root || wholeTop(parent, album)) {
				sort.Strings(discs)
				look = append([]string{parent}, discs...)
			}
			if own {
				discParents[parent] = true
			}
		}
		for _, dir := range look {
			if name := pickFolderArt(dirNames[dir]); name != "" {
				if hash := s.pictureHash(folder.Root, filepath.Join(dir, name)); hash != "" {
					albumArt[album] = hash
					break
				}
			}
		}
	}
	tops := make([]string, 0, len(leaders))
	for top := range leaders {
		tops = append(tops, top)
	}
	sort.Strings(tops)
	// How each artist's folders are spelled, here and in the other music folders: an
	// artist is given their folder's spelling once, and left alone when they have one of
	// them already (see store.RenameMusicArtist).
	spelled := map[string][]string{}
	for _, top := range append(append([]string(nil), tops...), otherTops...) {
		if plainSpelling(top) {
			spelled[ArtistID(top)] = append(spelled[ArtistID(top)], top)
		}
	}
	// The names an artist's picture is read by in a folder: every one where the folder
	// holds no song itself and is no album's, else "artist" alone (a "cover.jpg" or a
	// "folder.jpg" beside songs is theirs).
	pictureNames := func(dir string) []string {
		if albumsIn[dir] != nil || discParents[dir] {
			return artistPictureNames[:1]
		}
		return artistPictureNames
	}
	given := map[string]bool{} // folders whose picture an artist was given
	named := map[string]bool{}
	for _, top := range tops {
		if len(leaders[top]) != 1 {
			continue
		}
		dir := filepath.Join(folder.Root, top)
		if notSeen(dir) {
			for artistID := range leaders[top] {
				if artistArt[artistID] == "" {
					artistArt[artistID] = store.MusicArtAsItIs
				}
			}
			continue
		}
		for artistID := range leaders[top] {
			if artistID == ArtistID(top) && plainSpelling(top) && !named[artistID] {
				named[artistID] = true
				spellings = append(spellings, artistSpelling{artistID, top, spelled[artistID]})
			}
			if name := pickFolderArt(dirNames[dir], pictureNames(dir)...); name != "" {
				if hash := s.pictureHash(folder.Root, filepath.Join(dir, name)); hash != "" {
					artistArt[artistID] = hash
					given[dir] = true
				}
			}
		}
	}
	// Then every artist's own folder wherever it is (Genre/Artist/Album/), and one at the
	// top that a guest's song or another's on no album shares: the folder that holds all
	// their albums and nothing of anyone else's.
	owners := make([]string, 0, len(ownerDirs))
	for owner := range ownerDirs {
		owners = append(owners, owner)
	}
	sort.Strings(owners)
	for _, owner := range owners {
		if artistArt[owner] != "" {
			continue
		}
		dir, ok := artistFolder(root, ownerDirs[owner], holders, discParents, albumsIn, owner)
		if !ok || given[dir] {
			continue
		}
		if notSeen(dir) {
			artistArt[owner] = store.MusicArtAsItIs
			continue
		}
		if name := pickFolderArt(dirNames[dir], pictureNames(dir)...); name != "" {
			if hash := s.pictureHash(folder.Root, filepath.Join(dir, name)); hash != "" {
				artistArt[owner] = hash
				given[dir] = true
			}
		}
	}
	return folderLook{albumArt, artistArt, spellings}
}

// artistPictureNames are the names an artist's own picture is kept under in their folder,
// best first: Roxy's own ("artist"), then those Jellyfin reads there (its saver writes
// "folder"), then Kodi's ("thumb"). Only "artist.jpg" was read, so a library kept by
// either showed an album's cover for every artist.
var artistPictureNames = []string{"artist", "folder", "poster", "cover", "jacket", "default", "albumart", "thumb"}

// mixed stands, among the holders of a folder, for songs of several artists.
const mixed = "\x00"

// artistFolder is the folder that is an artist's own, as Kodi finds it: the one all the
// folders of their songs (dirs) are in, or the one above when that is an album's own
// folder (Artist/Album/), as long as it is below the music folder and holds no song that
// is someone else's (holders). ok is false where there is none.
func artistFolder(root string, dirs map[string]bool, holders map[string]string, discParents map[string]bool, albumsIn map[string]map[string]bool, owner string) (string, bool) {
	common := ""
	for dir := range dirs {
		if common == "" {
			common = dir
			continue
		}
		for common != root && !(dir == common || within(dir, common)) {
			common = filepath.Dir(common)
		}
	}
	// An album's own folder (its songs and nothing else's, or its discs' folders) is the
	// album's: its pictures are its cover.
	albumOwn := func(dir string) bool {
		in := albumsIn[dir]
		return discParents[dir] || (len(in) == 1 && !in[""])
	}
	for common != "" && common != root && albumOwn(common) {
		common = filepath.Dir(common)
	}
	if common == "" || common == root || !within(common, root) || holders[common] != owner {
		return "", false
	}
	return common, true
}

// plainSpelling reports whether a folder's name can be how its artist is spelled. Tools
// that make folders swap the characters a file name may not hold for look-alikes ("？",
// "：", "，", "_"): such a name is the folder's, not the artist's.
func plainSpelling(name string) bool {
	for _, r := range name {
		if r == '_' || (r >= 0xFF00 && r <= 0xFFEF) || r == '⧸' || r == '∕' || r == '꞉' {
			return false
		}
	}
	return true
}

// pictureHash keeps a picture file from a music folder and returns its hash ("" when it
// is not a picture). A file that has not changed since it was last read is not read again.
func (s *Service) pictureHash(root, path string) string {
	fi, err := os.Lstat(path)
	if err != nil || !fi.Mode().IsRegular() {
		return ""
	}
	s.picMu.Lock()
	if p, ok := s.pics[path]; ok && p.size == fi.Size() && p.mtime == fi.ModTime().UnixNano() && (p.hash == "" || s.art.Has(p.hash)) {
		s.picMu.Unlock()
		return p.hash
	}
	s.picMu.Unlock()
	hash := ""
	if data, err := readPicture(path, root); err == nil {
		hash, _ = s.art.Put(data)
	}
	s.picMu.Lock()
	if _, had := s.pics[path]; s.pics == nil || !had && len(s.pics) >= maxMemo {
		s.pics = map[string]picture{}
	}
	s.pics[path] = picture{size: fi.Size(), mtime: fi.ModTime().UnixNano(), hash: hash}
	s.picMu.Unlock()
	return hash
}

// topDir is the name of the folder directly under root that path is in ("" for a file
// at the top).
func topDir(root, path string) string {
	rel, err := filepath.Rel(root, path)
	if err != nil {
		return ""
	}
	parts := strings.Split(rel, string(filepath.Separator))
	if len(parts) < 2 {
		return ""
	}
	return parts[0]
}

// within reports whether path is below root.
func within(path, root string) bool {
	rel, err := filepath.Rel(root, path)
	return err == nil && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}
