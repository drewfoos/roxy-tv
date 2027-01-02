package listen

import (
	"cmp"
	"context"
	"fmt"
	"io"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Which files of a folder are one book, and what it is called.

// wholeBook is the size from which a file is thought to be a book by itself, whatever it is
// called. An .m4b is one at any size.
const wholeBook = 200 << 20

// soundTypes are the files looked at, and what each is sent as: what a browser and a phone
// can play as it is.
var soundTypes = map[string]string{".mp3": "audio/mpeg", ".m4b": "audio/mp4", ".m4a": "audio/mp4", ".mp4": "audio/mp4", ".aac": "audio/aac", ".flac": "audio/flac",
	".ogg": "audio/ogg", ".oga": "audio/ogg", ".opus": "audio/ogg", ".wav": "audio/wav"}

var pictureTypes = map[string]bool{".jpg": true, ".jpeg": true, ".png": true, ".webp": true}

// onDisk is a file of a folder. rel is its path below it, with slashes.
type onDisk struct {
	path, rel   string
	size, mtime int64
}

func (f onDisk) dir() string {
	if i := strings.LastIndexByte(f.rel, '/'); i >= 0 {
		return f.rel[:i]
	}
	return ""
}
func (f onDisk) name() string { return f.rel[strings.LastIndexByte(f.rel, '/')+1:] }
func (f onDisk) stem() string { return strings.TrimSuffix(f.name(), filepath.Ext(f.name())) }
func (f onDisk) whole() bool {
	return f.size > wholeBook || strings.EqualFold(filepath.Ext(f.name()), ".m4b")
}

// onShelf is one book of a folder's. place is where it is: its folder, or its (first) file.
type onShelf struct {
	place   string
	alone   bool // it is a file among others, and not a folder
	files   []onDisk
	picture *onDisk
	partly  bool // some of its files could not be read
}

var (
	discDir = regexp.MustCompile(`(?i)^(part|pt|side|tape|cassette)[\s._#-]*\d{1,3}\b|(^|[\s._(\[-])(cd|dis[ck])[\s._#-]*\d{1,3}\b`)
	// partOf: what the files of one book differ by.
	partOf = regexp.MustCompile(`(?i)[\s._(\[-]*\b((part|pt|cd|dis[ck])[\s._#-]*\d{1,3}([\s._]*of[\s._]*\d{1,3})?|\d{1,3}[\s._]*of[\s._]*\d{1,3})\b[)\]]*`)
)

// shelve tells which files are one book. A folder whose folders are all discs is one; one
// that holds chapters is one; and what is left is a book by itself, unless its name says it
// is a part of one.
func shelve(files, pictures []onDisk) []onShelf {
	in, below := map[string][]onDisk{}, map[string][]string{}
	for _, f := range files {
		dir := f.dir()
		for d := dir; ; d = filepath.Dir(d) {
			if d == "." {
				d = ""
			}
			if _, known := in[d]; known {
				break
			}
			in[d] = nil
			if d == "" {
				break
			}
			up := filepath.Dir(d)
			if up == "." {
				up = ""
			}
			below[up] = append(below[up], d)
		}
		in[dir] = append(in[dir], f)
	}
	var out []onShelf
	var look func(dir string)
	look = func(dir string) {
		here, dirs := in[dir], below[dir]
		folder := func(all []onDisk, from ...string) {
			b := onShelf{place: dir, files: all}
			for _, d := range append([]string{dir}, from...) {
				if b.picture = coverIn(pictures, d); b.picture != nil {
					break
				}
			}
			out = append(out, b)
		}
		discs := len(dirs) > 0
		for _, d := range dirs {
			discs = discs && discDir.MatchString(filepath.Base(d)) && len(below[d]) == 0
		}
		if dir != "" && discs {
			all := slices.Clone(here)
			for _, d := range dirs {
				all = append(all, in[d]...)
			}
			folder(all, dirs...)
			return
		}
		whole := 0
		for _, f := range here {
			if f.whole() {
				whole++
			}
		}
		parts := map[string][]onDisk{}
		for _, f := range here {
			key := f.name()
			if partOf.MatchString(f.stem()) {
				key = strings.ToLower(partOf.ReplaceAllString(f.stem(), ""))
			}
			parts[key] = append(parts[key], f)
		}
		switch {
		case len(here) == 0:
		case dir != "" && (len(here)-whole > whole+len(dirs) || len(dirs) == 0 && len(parts) == 1):
			folder(here)
		default:
			for _, key := range sortedKeys(parts) {
				b := onShelf{place: parts[key][0].rel, alone: true, files: parts[key]}
				for i, p := range pictures {
					if p.dir() == dir && p.stem() == parts[key][0].stem() {
						b.picture = &pictures[i]
					}
				}
				if b.picture == nil && len(parts) == 1 {
					b.picture = coverIn(pictures, dir)
				}
				out = append(out, b)
			}
		}
		for _, d := range dirs {
			look(d)
		}
	}
	if len(files) > 0 {
		look("")
	}
	return out
}

func sortedKeys(m map[string][]onDisk) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	slices.SortFunc(keys, natural)
	return keys
}

// coverIn is a folder's picture: the one that is called so, else the largest.
func coverIn(pictures []onDisk, dir string) *onDisk {
	var best *onDisk
	rank := func(p *onDisk) int {
		if i := slices.Index([]string{"cover", "folder", "front"}, strings.ToLower(p.stem())); i >= 0 {
			return i
		}
		return 3
	}
	for i := range pictures {
		p := &pictures[i]
		if p.dir() == dir && (best == nil || rank(p) < rank(best) || rank(p) == rank(best) && p.size > best.size) {
			best = p
		}
	}
	return best
}

// ---- what a book is called ----

var (
	inBrackets = regexp.MustCompile(`\s*(\[[^\]]*\]|\{[^}]*\})`)
	yearBefore = regexp.MustCompile(`^[(\[]?((?:1[5-9]|20)\d\d)[)\]]?\s*[-–—.]\s*`)
	yearAfter  = regexp.MustCompile(`\s*\(((?:1[5-9]|20)\d\d)\)\s*$`)
	partBefore = regexp.MustCompile(`(?i)^(?:(?:book|vol(?:ume)?\.?|#)\s*)?(\d{1,3}(?:\.\d)?)\s*[-–—:.]\s*`)
	unabridged = regexp.MustCompile(`(?i)\s*[(\[](un)?abridged[)\]]`)
	nobody     = regexp.MustCompile(`(?i)^(unknown( (album|artist|author))?|various( artists)?|audiobook)$`)
	anyYear    = regexp.MustCompile(`\b(1[5-9]|20)\d\d\b`)
)

// called is what the names of a book's folders, or of its file, say of it: Author/Title,
// Author/Series/Title, or "Author - Title".
func (b onShelf) called() (m model.ListenItem) {
	parts := strings.Split(b.place, "/")
	title := parts[len(parts)-1]
	if b.alone {
		title = partOf.ReplaceAllString(b.files[0].stem(), "")
	}
	parts = parts[:len(parts)-1]
	title = strings.TrimSpace(inBrackets.ReplaceAllString(strings.ReplaceAll(title, "_", " "), ""))
	if y := yearBefore.FindStringSubmatch(title); y != nil {
		m.Year, _ = strconv.Atoi(y[1])
		title = title[len(y[0]):]
	} else if y := yearAfter.FindStringSubmatch(title); y != nil {
		m.Year, _ = strconv.Atoi(y[1])
		title = strings.TrimSuffix(title, y[0])
	}
	if n := partBefore.FindStringSubmatch(title); n != nil && len(n[0]) < len(title) {
		m.SeriesPart = strings.TrimLeft(n[1], "0")
		title = title[len(n[0]):]
	}
	if len(parts) > 0 {
		m.Author = oneLine(parts[0])
	} else if who, what, ok := strings.Cut(title, " - "); ok && strings.TrimSpace(what) != "" {
		m.Author, title = oneLine(who), what
	}
	if len(parts) > 1 {
		m.Series = oneLine(parts[len(parts)-1])
	}
	if m.Title = oneLine(title); m.Title == "" {
		m.Title = oneLine(b.files[0].stem())
	}
	return m
}

// most is what a book's files say, by more than half of those that say something, when those
// are half of them at least; else "".
func most(read []*probed, names ...string) string {
	count, said := map[string]int{}, 0
	for _, p := range read {
		for _, n := range names {
			if v := oneLine(p.tags[n]); v != "" && !nobody.MatchString(v) {
				count[v]++
				said++
				break
			}
		}
	}
	for v, n := range count {
		if 2*n > said && 2*said >= len(read) {
			return v
		}
	}
	return ""
}

// told is a book put together from its names and from what is written in its files, which
// goes before.
func told(b onShelf, read []*probed) store.ListenBook {
	m := b.called()
	m.Kind = "book"
	album := most(read, "album")
	if album == "" && len(read) == 1 && !b.partly {
		album = most(read, "title")
	}
	if album != "" {
		m.Title = unabridged.ReplaceAllString(album, "")
	}
	if v := most(read, "album_artist", "artist", "author"); v != "" {
		m.Author = v
	}
	m.Title = bookTitle(m.Title, m.Author)
	if v := most(read, "narrator", "narratedby", "composer"); v != m.Author {
		m.Reader = v
	}
	if v := most(read, "series", "mvnm"); v != "" {
		m.Series, m.SeriesPart = v, most(read, "series-part", "series_part", "mvin")
	}
	if y := anyYear.FindString(most(read, "date", "year", "tdor", "originaldate")); y != "" {
		m.Year, _ = strconv.Atoi(y)
	}
	m.Language = read[0].language
	if m.Language == "und" {
		m.Language = ""
	}
	out := store.ListenBook{Place: b.place}
	for _, n := range []string{"description", "synopsis", "comment", "ldes"} {
		if v := strings.TrimSpace(read[0].tags[n]); len(v) > len(out.Description) && len(v) < 64<<10 {
			out.Description = strings.ToValidUTF8(v, "")
		}
	}
	// Each file's own chapters, or the file as one.
	names := map[string]bool{}
	for _, p := range read {
		names[oneLine(p.tags["title"])] = true
	}
	for i, p := range read {
		f := b.files[i]
		title := oneLine(p.tags["title"])
		if len(names) < len(read) || title == "" { // (the book's name on each says nothing)
			if title = f.stem(); strings.EqualFold(partTitle(title, i), m.Title) {
				title = ""
			}
		}
		title = partTitle(title, i)
		if len(p.chapters) > 1 || len(read) == 1 {
			for _, ch := range p.chapters {
				out.Chapters = append(out.Chapters, Chapter{StartMs: m.LengthMs + ch.StartMs, Title: ch.Title})
			}
		} else {
			out.Chapters = append(out.Chapters, Chapter{StartMs: m.LengthMs, Title: title})
		}
		out.Files = append(out.Files, model.ListenFile{Path: f.path, Size: f.size, Mtime: f.mtime, LengthMs: p.length, Kind: soundTypes[strings.ToLower(filepath.Ext(f.name()))], Title: title})
		m.LengthMs += p.length
	}
	out.Chapters = TidyChapters(out.Chapters, m.LengthMs)
	at := ""
	if b.picture != nil {
		at = ownPicture("file", *b.picture)
	} else {
		for i, p := range read {
			if p.picture >= 0 {
				at = ownPicture("in"+strconv.Itoa(p.picture), b.files[i])
				break
			}
		}
	}
	if at != "" {
		m.Image = PictureKey(at)
		out.Pictures = map[string]string{m.Image: at}
	}
	out.Item = m
	return out
}

// ownPicture is where a picture on the media drive is, as pictures.go reads it back: another
// one when the file changes.
func ownPicture(how string, f onDisk) string {
	return fmt.Sprintf("own:%s:%x-%x:%s", how, f.size, f.mtime, f.path)
}

// readOwnPicture is the other way round. ok: at is such a place.
func (s *Service) readOwnPicture(ctx context.Context, at string) (data []byte, ok bool, err error) {
	rest, ok := strings.CutPrefix(at, "own:")
	parts := strings.SplitN(rest, ":", 3)
	if !ok || len(parts) != 3 {
		return nil, false, nil
	}
	if in, inside := strings.CutPrefix(parts[0], "in"); inside {
		n, err := strconv.Atoi(in)
		if err != nil {
			return nil, true, ErrNoPicture
		}
		data, err = music.EmbeddedPicture(ctx, s.cuts.ff, parts[2], n)
		return data, true, err
	}
	data, err = readMedia(parts[2], pictureMost)
	return data, true, err
}

func readMedia(path string, most int64) ([]byte, error) {
	f, fi, err := safefs.OpenMedia(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if fi.Size() > most {
		return nil, ErrTooLarge
	}
	return io.ReadAll(io.LimitReader(f, most))
}

// inOrder puts a book's files in the order they are heard in. They come in that of their
// names; where one of those has no number ("Epilogue"), the numbers inside the files go
// before, when each has its own.
func inOrder(files []onDisk, read []*probed) {
	bare := false
	for _, f := range files {
		bare = bare || !strings.ContainsAny(f.stem(), "0123456789")
	}
	if !bare {
		return
	}
	type numbers struct{ disc, track int }
	first := func(s string) int {
		n, _ := strconv.Atoi(s[:digits(s)])
		return n
	}
	of, seen := map[*probed]numbers{}, map[numbers]bool{}
	for _, p := range read {
		n := numbers{first(p.tags["disc"]), first(p.tags["track"])}
		if n.track == 0 || seen[n] {
			return
		}
		of[p], seen[n] = n, true
	}
	by := make([]int, len(files))
	for i := range by {
		by[i] = i
	}
	slices.SortFunc(by, func(x, y int) int {
		a, b := of[read[x]], of[read[y]]
		return cmp.Or(a.disc-b.disc, a.track-b.track)
	})
	f2, r2 := slices.Clone(files), slices.Clone(read)
	for to, from := range by {
		files[to], read[to] = f2[from], r2[from]
	}
}
