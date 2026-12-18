package ffmpeg

import (
	"context"
	"strings"
	"sync"
	"time"
)

// filterLists remembers, per ffmpeg program, the filters it has (asked once).
var (
	filtersMu   sync.Mutex
	filterLists = map[string]map[string]bool{}
)

// filtersLimit bounds the asking ("ffmpeg -filters" is answered at once).
var filtersLimit = 20 * time.Second

// HasFilter reports whether this ffmpeg has the named filter: asked of it once (its list of
// filters, run as any other run is) and remembered while the server runs. The list is
// ~100 KB; past 4 MB the answer is no.
func (f *FFmpeg) HasFilter(name string) bool {
	filtersMu.Lock()
	defer filtersMu.Unlock()
	list, ok := filterLists[f.FFmpeg]
	if !ok {
		list = map[string]bool{}
		ctx, cancel := context.WithTimeout(context.Background(), filtersLimit)
		defer cancel()
		cmd := Command(ctx, f.FFmpeg, "-hide_banner", "-filters")
		out := &capWriter{max: 4 << 20, full: cancel}
		cmd.Stdout, cmd.WaitDelay = out, waitDelay
		if err := cmd.Run(); err == nil && !out.over {
			for _, line := range strings.Split(out.buf.String(), "\n") {
				// " TSC tonemapx          V->V       SIMD optimized HDR to SDR tonemapping"
				if fields := strings.Fields(line); len(fields) >= 2 {
					list[fields[1]] = true
				}
			}
		}
		filterLists[f.FFmpeg] = list
	}
	return list[name]
}
