// Package manga reads manga folders into the library: a series is a folder, a volume an
// archive of pictures in it. What an archive is goes by its first bytes, never its name:
// a ".cbz" is as often a RAR as a ZIP.
package manga

import (
	"archive/zip"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path"
	"sort"
	"strings"
	"sync"

	"github.com/nwaples/rardecode/v2"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// What an archive may be. They are far past any real volume (a whole webtoon season in
// one file is 1,224 pages) and well short of what would hurt: a file says of itself what
// it likes.
const (
	maxEntries    = 20000
	maxPages      = 8000
	maxPageBytes  = 64 << 20
	maxDictionary = 64 << 20 // RAR; the library's own limit is 4 GB
)

var (
	// ErrNotAnArchive: the file is neither a ZIP nor a RAR.
	ErrNotAnArchive = errors.New("not a ZIP or RAR archive")
	// ErrNoPages: an archive with no pictures in it.
	ErrNoPages = errors.New("no pages in it")
	// ErrPageTooLarge: one entry is larger than a page is allowed to be.
	ErrPageTooLarge = errors.New("the page is too large")
	errTooMany      = errors.New("too many files in it")
	errEncrypted    = errors.New("it is protected with a password")
)

// Archive is a volume's file, opened to be listed: its pages in reading order. It holds
// no open file: every read opens the file anew, and checks where it really lies.
type Archive struct {
	path  string
	kind  string // "zip", "rar"
	pages []entry
}

type entry struct {
	name  string
	size  int64
	index int             // ZIP: its place in the directory
	rar   *rardecode.File // RAR
}

// OpenArchive lists the pages of the archive at path.
func OpenArchive(path string) (*Archive, error) {
	f, fi, err := safefs.OpenMedia(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	head := make([]byte, 8)
	n, _ := io.ReadFull(f, head)
	head = head[:n]
	a := &Archive{path: path}
	switch {
	case bytes.HasPrefix(head, []byte("PK\x03\x04")):
		a.kind = "zip"
		err = a.listZip(f, fi.Size())
	case bytes.HasPrefix(head, []byte("Rar!\x1a\x07")):
		a.kind = "rar"
		err = a.listRar()
	default:
		return nil, ErrNotAnArchive
	}
	if err != nil {
		return nil, err
	}
	if len(a.pages) == 0 {
		return nil, ErrNoPages
	}
	if len(a.pages) > maxPages {
		return nil, errTooMany
	}
	// By the whole path: volumes with a folder for each chapter number their pages anew in
	// each, and by the name alone page 1 of every chapter came before any page 2.
	sort.SliceStable(a.pages, func(i, j int) bool { return naturalLess(a.pages[i].name, a.pages[j].name) })
	return a, nil
}

func (a *Archive) listZip(f *os.File, size int64) error {
	z, err := zip.NewReader(f, size)
	if err != nil {
		return err
	}
	if len(z.File) > maxEntries {
		return errTooMany
	}
	for i, e := range z.File {
		if e.FileInfo().Mode().IsRegular() && isPage(e.Name) {
			if e.Flags&1 != 0 {
				return errEncrypted
			}
			a.pages = append(a.pages, entry{name: cleanName(e.Name), size: int64(min(e.UncompressedSize64, 1<<62)), index: i})
		}
	}
	return nil
}

func rarOptions() []rardecode.Option {
	return []rardecode.Option{rardecode.FileSystem(mediaFS{}), rardecode.MaxDictionarySize(maxDictionary)}
}

func (a *Archive) listRar() error {
	files, err := rardecode.List(a.path, rarOptions()...)
	if err != nil {
		if errors.Is(err, rardecode.ErrArchiveEncrypted) || errors.Is(err, rardecode.ErrArchivedFileEncrypted) {
			return errEncrypted
		}
		return err
	}
	if len(files) > maxEntries {
		return errTooMany
	}
	for _, e := range files {
		if e.IsDir || e.LinkType != rardecode.LinkTypeNone || !isPage(e.Name) {
			continue
		}
		if e.Encrypted {
			return errEncrypted
		}
		a.pages = append(a.pages, entry{name: cleanName(e.Name), size: e.UnPackedSize, rar: e})
	}
	return nil
}

// mediaFS opens an archive the RAR reader asks for the way every media file is opened:
// a regular file that really lies in a media folder, the later parts of a set included.
type mediaFS struct{}

func (mediaFS) Open(name string) (fs.File, error) {
	f, _, err := safefs.OpenMedia(name)
	if err != nil {
		return nil, err
	}
	return f, nil
}

// Pages is how many pages there are.
func (a *Archive) Pages() int { return len(a.pages) }

// Name is page i's path in the archive.
func (a *Archive) Name(i int) string { return a.pages[i].name }

// OpenPage opens page i. A read past what a page may be ends in ErrPageTooLarge, whatever
// size the archive stated.
func (a *Archive) OpenPage(i int) (io.ReadCloser, error) {
	if i < 0 || i >= len(a.pages) {
		return nil, fs.ErrNotExist
	}
	e := a.pages[i]
	if e.size > maxPageBytes {
		return nil, ErrPageTooLarge
	}
	if a.kind == "zip" {
		f, fi, err := safefs.OpenMedia(a.path)
		if err != nil {
			return nil, err
		}
		z, err := zip.NewReader(f, fi.Size())
		if err == nil && (e.index >= len(z.File) || cleanName(z.File[e.index].Name) != e.name) {
			err = fs.ErrNotExist // another file by now
		}
		if err != nil {
			f.Close()
			return nil, err
		}
		r, err := z.File[e.index].Open()
		if err != nil {
			f.Close()
			return nil, err
		}
		return limited(r, r, f), nil
	}
	r, err := e.rar.Open()
	if err == nil {
		return limited(r, r), nil
	}
	if !errors.Is(err, rardecode.ErrSolidOpen) {
		return nil, err
	}
	// Packed as one stream ("solid"): everything before the page is unpacked on the way.
	all, err := rardecode.OpenReader(a.path, rarOptions()...)
	if err != nil {
		return nil, err
	}
	for {
		h, err := all.Next()
		if err != nil {
			all.Close()
			if errors.Is(err, io.EOF) {
				err = fs.ErrNotExist
			}
			return nil, err
		}
		if !h.IsDir && cleanName(h.Name) == e.name {
			return limited(all, all), nil
		}
	}
}

// ReadPage reads page i whole.
func (a *Archive) ReadPage(ctx context.Context, i int) ([]byte, error) {
	r, err := a.OpenPage(i)
	if err != nil {
		return nil, err
	}
	defer r.Close()
	var buf bytes.Buffer
	if n := a.pages[i].size; n > 0 {
		buf.Grow(int(min(n, 8<<20)) + bytes.MinRead)
	}
	if _, err := io.Copy(&buf, untilDone{ctx, r}); err != nil {
		return nil, fmt.Errorf("page %d: %w", i+1, err)
	}
	return buf.Bytes(), nil
}

// untilDone stops a read nobody waits for any more.
type untilDone struct {
	ctx context.Context
	r   io.Reader
}

func (u untilDone) Read(p []byte) (int, error) {
	if err := u.ctx.Err(); err != nil {
		return 0, err
	}
	return u.r.Read(p)
}

type limitedPage struct {
	r     io.Reader
	left  int64
	close []io.Closer
}

func limited(r io.Reader, close ...io.Closer) io.ReadCloser {
	return &limitedPage{r: r, left: maxPageBytes, close: close}
}

func (l *limitedPage) Read(p []byte) (int, error) {
	n, err := l.r.Read(p)
	if l.left -= int64(n); l.left < 0 {
		return 0, ErrPageTooLarge
	}
	return n, err
}

func (l *limitedPage) Close() (err error) {
	for _, c := range l.close {
		err = errors.Join(err, c.Close())
	}
	return err
}

func cleanName(n string) string {
	return strings.ToValidUTF8(strings.ReplaceAll(n, "\\", "/"), "\uFFFD")
}

// isPage goes by the name: a picture a browser can show, and not what a Mac or a
// thumbnailer leaves beside them.
func isPage(name string) bool {
	name = cleanName(name)
	for _, part := range strings.Split(name, "/") {
		if strings.HasPrefix(part, ".") && part != "." || strings.EqualFold(part, "__MACOSX") {
			return false
		}
	}
	switch strings.ToLower(path.Ext(name)) {
	case ".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif":
		return true
	}
	return false
}

// naturalLess orders paths as a person would: "2" before "10", a folder's own files
// together, no difference between capitals and small letters.
func naturalLess(a, b string) bool {
	x, y := []rune(strings.ToLower(a)), []rune(strings.ToLower(b))
	i, j := 0, 0
	digit := func(r rune) bool { return r >= '0' && r <= '9' }
	for i < len(x) && j < len(y) {
		if digit(x[i]) && digit(y[j]) {
			s, t := i, j
			for i < len(x) && digit(x[i]) {
				i++
			}
			for j < len(y) && digit(y[j]) {
				j++
			}
			m, n := strings.TrimLeft(string(x[s:i]), "0"), strings.TrimLeft(string(y[t:j]), "0")
			if len(m) != len(n) {
				return len(m) < len(n)
			}
			if m != n {
				return m < n
			}
			continue
		}
		if x[i] != y[j] {
			if x[i] == '/' || y[j] == '/' {
				return x[i] == '/'
			}
			return x[i] < y[j]
		}
		i++
		j++
	}
	if len(x)-i != len(y)-j {
		return len(x)-i < len(y)-j
	}
	return a < b
}

// opened keeps the listings of the volumes being read: a reader asks for a page at a
// time, and listing a RAR of 200 pages is a walk through the whole file (64 ms here,
// where the page itself is 6).
type opened struct {
	mu   sync.Mutex
	list []openedOne // the last used at the end
}

type openedOne struct {
	path        string
	size, mtime int64
	a           *Archive
}

const maxOpened = 12

// get answers the listing of the file at path, if it is still that file.
func (o *opened) get(path string, size, mtime int64) (*Archive, error) {
	o.mu.Lock()
	for i, one := range o.list {
		if one.path == path && one.size == size && one.mtime == mtime {
			o.list = append(append(o.list[:i:i], o.list[i+1:]...), one)
			o.mu.Unlock()
			return one.a, nil
		}
	}
	o.mu.Unlock()
	a, err := OpenArchive(path)
	if err != nil {
		return nil, err
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	kept := o.list[:0:0]
	for _, one := range o.list {
		if one.path != path {
			kept = append(kept, one)
		}
	}
	kept = append(kept, openedOne{path, size, mtime, a})
	if len(kept) > maxOpened {
		kept = kept[len(kept)-maxOpened:]
	}
	o.list = kept
	return a, nil
}
