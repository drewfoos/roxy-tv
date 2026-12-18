package music

import (
	"errors"
	"io/fs"
	"os"
	"sort"

	"github.com/roxy-media/roxy/server/internal/store"
)

// departed is a set of rows whose files are not where they were, for a new file to take
// one over: the same song found at another place, as another file, or read as another
// song than it was. A row is taken once. The rows are found by what a file can be known
// by (the song it reads as, its bytes, its tags as written), each through a list made
// once: looked for by walking all of them for every new file, a hundred thousand new
// files against a hundred thousand rows that had left were half an hour of the scan.
type departed struct {
	rows       []*departedRow
	byIdentity map[string][]*departedRow
	byBytes    map[[2]int64][]*departedRow
	byTags     map[string][]*departedRow
	byPath     map[string]*departedRow
	// away is set for the rows of other music folders: such a row is one to take only
	// when its own file is gone (a row whose file is where it was is another copy).
	away bool
}

type departedRow struct {
	st    store.MusicFileState
	taken bool
}

// TagKey names a song by its tags as they are written: the artist tag whole, and the
// title. Which song a file "is" goes by who leads it, and that is read from the artist
// tag with what the library knows of names at the time ("Alpha & Beta" is one name until
// an Alpha is known, two after). The tags as written do not change with that.
func TagKey(artistTag, title string) string { return Fold(artistTag) + keySep + Fold(title) }

// newDeparted makes the set. The rows are put in a fixed order first (by song, then by
// place), so that of two rows a file could take the same one is taken every time.
func newDeparted(rows []store.MusicFileState, away bool) *departed {
	d := &departed{byIdentity: map[string][]*departedRow{}, byBytes: map[[2]int64][]*departedRow{}, byTags: map[string][]*departedRow{}, byPath: map[string]*departedRow{}, away: away}
	sorted := append([]store.MusicFileState(nil), rows...)
	sort.SliceStable(sorted, func(i, j int) bool {
		if sorted[i].Identity != sorted[j].Identity {
			return sorted[i].Identity < sorted[j].Identity
		}
		return sorted[i].Path < sorted[j].Path
	})
	for _, st := range sorted {
		r := &departedRow{st: st}
		d.rows = append(d.rows, r)
		d.byIdentity[st.Identity] = append(d.byIdentity[st.Identity], r)
		d.byPath[st.Path] = r
		if st.Size > 0 {
			d.byBytes[[2]int64{st.Size, st.Mtime}] = append(d.byBytes[[2]int64{st.Size, st.Mtime}], r)
		}
		if st.Artist != "" || st.Title != "" {
			k := TagKey(st.Artist, st.Title)
			d.byTags[k] = append(d.byTags[k], r)
		}
	}
	return d
}

// free reports whether a row can be taken: not taken yet and, among the rows of other
// folders, one whose own file is gone.
func (d *departed) free(r *departedRow) bool {
	if r.taken {
		return false
	}
	if d.away && !r.st.Missing {
		if _, err := os.Lstat(r.st.Path); !errors.Is(err, fs.ErrNotExist) {
			return false
		}
	}
	return true
}

func (d *departed) take(r *departedRow) (store.MusicFileState, bool) {
	r.taken = true
	return r.st, true
}

// at takes the row that was this very path. Only a row of another folder can be (a path
// has one row): one taken out of the library, whose folder this one is again or lies in.
// Taken before anything else, it is also the only row the file can be saved under
// without another row holding its path.
func (d *departed) at(path string) (store.MusicFileState, bool) {
	if r, ok := d.byPath[path]; ok && d.free(r) {
		return d.take(r)
	}
	return store.MusicFileState{}, false
}

// sameFile takes the row of the same song whose file had this size: the file itself, at
// another place.
func (d *departed) sameFile(identity string, size int64) (store.MusicFileState, bool) {
	for _, r := range d.byIdentity[identity] {
		if r.st.Size == size && d.free(r) {
			return d.take(r)
		}
	}
	return store.MusicFileState{}, false
}

// bytes takes a row whose file was these very bytes (the same size, written at the same
// time): a move, whatever the song reads as now.
func (d *departed) bytes(size, mtime int64) (store.MusicFileState, bool) {
	if size == 0 {
		return store.MusicFileState{}, false
	}
	for _, r := range d.byBytes[[2]int64{size, mtime}] {
		if d.free(r) {
			return d.take(r)
		}
	}
	return store.MusicFileState{}, false
}

// song takes a row of the same song: the closest in length (another copy of it).
func (d *departed) song(identity string, durationMs int64) (store.MusicFileState, bool) {
	return d.closest(d.byIdentity[identity], durationMs)
}

// tagged takes a row whose file had the same tags as written (see TagKey): the closest in
// length.
func (d *departed) tagged(tags string, durationMs int64) (store.MusicFileState, bool) {
	return d.closest(d.byTags[tags], durationMs)
}

func (d *departed) closest(list []*departedRow, durationMs int64) (store.MusicFileState, bool) {
	var best *departedRow
	for _, r := range list {
		if !d.free(r) {
			continue
		}
		if best == nil || abs64(r.st.DurationMs-durationMs) < abs64(best.st.DurationMs-durationMs) {
			best = r
		}
	}
	if best == nil {
		return store.MusicFileState{}, false
	}
	return d.take(best)
}

// left lists the rows nothing took, in their fixed order.
func (d *departed) left() []store.MusicFileState {
	var out []store.MusicFileState
	for _, r := range d.rows {
		if !r.taken {
			out = append(out, r.st)
		}
	}
	return out
}
