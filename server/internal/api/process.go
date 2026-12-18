package api

import (
	"bufio"
	"log/slog"
	"math"
	"net/http"
	"os"
	"runtime"
	"runtime/debug"
	"runtime/metrics"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/safe"
)

// The server process's own figures: its memory, its goroutines, its open files, its
// collector. Nothing showed them: a server that grew (a leak, a flood of made-up tokens:
// 430 MB a minute) was invisible until the kernel ended it, and the kernel ends by size,
// which on this box may be the game server first. The admin reads them (GET
// /v1/system/process), and the log says when the memory passes its mark (watchMemory).
//
// The memory ceiling itself is the container's and GOMEMLIMIT's, set where the server is
// run (the compose file). Go honours GOMEMLIMIT by itself and nothing here sets another:
// the limit in force is shown as memoryLimitBytes.

// processFigures is what the process holds now.
type processFigures struct {
	// heapBytes: the heap's objects, live or not yet swept. heldBytes: all the memory
	// the Go runtime holds from the system and has not given back (what GOMEMLIMIT
	// counts). heapGoalBytes: where the next collection begins.
	HeapBytes     uint64 `json:"heapBytes"`
	HeldBytes     uint64 `json:"heldBytes"`
	HeapGoalBytes uint64 `json:"heapGoalBytes"`
	// memoryLimitBytes: GOMEMLIMIT, or 0 when none was set.
	MemoryLimitBytes uint64 `json:"memoryLimitBytes"`
	// rssBytes: the process's resident memory as the system counts it (0 where the
	// system does not say).
	RSSBytes   uint64 `json:"rssBytes"`
	Goroutines int    `json:"goroutines"`
	Threads    int    `json:"threads,omitempty"`
	// openFiles and openFilesLimit: descriptors open, and the most allowed (0: not known).
	OpenFiles      int     `json:"openFiles"`
	OpenFilesLimit int     `json:"openFilesLimit,omitempty"`
	GCCycles       uint64  `json:"gcCycles"`
	GCPauseMs      float64 `json:"gcPauseMs"` // all the collector's pauses since the start
	LastGC         string  `json:"lastGc,omitempty"`
	Procs          int     `json:"procs"` // GOMAXPROCS
	GoVersion      string  `json:"goVersion"`
	StartedAt      string  `json:"startedAt"`
	UptimeSeconds  int64   `json:"uptimeSeconds"`
}

// readMemory reads the runtime's own counts: the heap, what the runtime holds, the
// collector's goal and the limit.
func readMemory() (heap, held, goal, limit uint64) {
	samples := []metrics.Sample{
		{Name: "/memory/classes/heap/objects:bytes"},
		{Name: "/memory/classes/total:bytes"},
		{Name: "/memory/classes/heap/released:bytes"},
		{Name: "/gc/heap/goal:bytes"},
		{Name: "/gc/gomemlimit:bytes"},
	}
	metrics.Read(samples)
	value := func(i int) uint64 {
		if samples[i].Value.Kind() != metrics.KindUint64 {
			return 0
		}
		return samples[i].Value.Uint64()
	}
	heap, goal, limit = value(0), value(3), value(4)
	if total, released := value(1), value(2); total > released {
		held = total - released
	}
	if limit >= math.MaxInt64 {
		limit = 0 // none set
	}
	return heap, held, goal, limit
}

func readProcess(started time.Time) processFigures {
	var f processFigures
	f.HeapBytes, f.HeldBytes, f.HeapGoalBytes, f.MemoryLimitBytes = readMemory()
	f.Goroutines = runtime.NumGoroutine()
	f.Procs = runtime.GOMAXPROCS(0)
	f.GoVersion = runtime.Version()
	var gc debug.GCStats
	debug.ReadGCStats(&gc)
	f.GCCycles = uint64(gc.NumGC)
	f.GCPauseMs = ms(gc.PauseTotal)
	f.LastGC = isoOrEmpty(gc.LastGC)
	f.StartedAt = isoOrEmpty(started)
	f.UptimeSeconds = int64(time.Since(started).Seconds())
	f.RSSBytes, f.Threads = procStatus()
	if fds, err := os.ReadDir("/proc/self/fd"); err == nil {
		f.OpenFiles = len(fds)
	}
	f.OpenFilesLimit = procOpenFilesLimit()
	return f
}

// procStatus reads the resident memory and the thread count from /proc (Linux): zero
// where there is no such file.
func procStatus() (rss uint64, threads int) {
	file, err := os.Open("/proc/self/status")
	if err != nil {
		return 0, 0
	}
	defer file.Close()
	sc := bufio.NewScanner(file)
	for sc.Scan() {
		name, rest, ok := strings.Cut(sc.Text(), ":")
		if !ok {
			continue
		}
		fields := strings.Fields(rest)
		if len(fields) == 0 {
			continue
		}
		switch name {
		case "VmRSS": // "  61232 kB"
			if kb, err := strconv.ParseUint(fields[0], 10, 64); err == nil {
				rss = kb << 10
			}
		case "Threads":
			threads, _ = strconv.Atoi(fields[0])
		}
	}
	return rss, threads
}

// procOpenFilesLimit is the process's soft limit on open files, from /proc (Linux).
func procOpenFilesLimit() int {
	body, err := os.ReadFile("/proc/self/limits")
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(string(body), "\n") {
		if rest, ok := strings.CutPrefix(line, "Max open files"); ok {
			if fields := strings.Fields(rest); len(fields) > 0 {
				n, _ := strconv.Atoi(fields[0]) // "unlimited" is 0: not known
				return n
			}
		}
	}
	return 0
}

// GET /v1/system/process (admin) -> processFigures: the server process's memory,
// goroutines, open files and collector, as they are now.
func (s *Server) processInfo(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	writeJSON(w, http.StatusOK, readProcess(s.start))
}

// memoryWarnAt is the mark the memory the runtime holds is held against when no
// GOMEMLIMIT is set. The server lives in 25-125 MB under load (measured 2026-12-18).
const memoryWarnAt = 1 << 30

// memoryEvery is how often the memory is looked at.
var memoryEvery = 30 * time.Second

// memoryWatch says in the log when the memory the runtime holds passes its mark (80% of
// GOMEMLIMIT when one is set, else memoryWarnAt), and when it is back well under it: a
// server that grows is then seen in its log before anything ends it.
type memoryWatch struct {
	over bool // the last look found it past the mark (said once, until it is back under)
}

// look takes one look at held bytes against the limit (0: none set).
func (m *memoryWatch) look(heap, held, limit uint64, goroutines int) {
	mark := uint64(memoryWarnAt)
	if limit > 0 {
		mark = limit / 10 * 8
	}
	switch {
	case !m.over && held >= mark:
		m.over = true
		slog.Warn("memory: the server holds more than it should; GET /v1/system/process has the figures",
			"heldMB", held>>20, "heapMB", heap>>20, "markMB", mark>>20, "limitMB", limit>>20, "goroutines", goroutines)
	case m.over && held < mark/4*3:
		m.over = false
		slog.Info("memory: back under its mark", "heldMB", held>>20, "heapMB", heap>>20, "markMB", mark>>20)
	}
}

var memoryWatched sync.Once

// watchMemory looks at the memory every memoryEvery for the life of the process (once,
// whatever number of routers are made: the figures are the process's).
func watchMemory() {
	memoryWatched.Do(func() {
		safe.Go("memory watch", func() {
			var m memoryWatch
			for {
				_ = safe.Do("memory watch", nil, func() {
					heap, held, _, limit := readMemory()
					m.look(heap, held, limit, runtime.NumGoroutine())
				})
				time.Sleep(memoryEvery)
			}
		})
	})
}
