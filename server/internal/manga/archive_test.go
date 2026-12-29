package manga

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/manga/mangatest"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

func mediaDir(t testing.TB) string {
	t.Helper()
	dir := t.TempDir()
	safefs.SetMediaRoots([]string{dir})
	t.Cleanup(func() { safefs.SetMediaRoots(nil) })
	return dir
}

func TestArchivesAreReadByWhatTheyAre(t *testing.T) {
	dir := mediaDir(t)
	entries := []mangatest.Entry{
		{Name: "Vol 1/Ch 2/01.png", Data: mangatest.PNG(3, 4, 3)},
		{Name: "Vol 1/Ch 10/1.png", Data: mangatest.PNG(3, 4, 4)},
		{Name: "Vol 1/Ch 1/10.png", Data: mangatest.PNG(3, 4, 2)},
		{Name: "Vol 1/Ch 1/2.png", Data: mangatest.PNG(3, 4, 1)},
		{Name: "Vol 1/cover.jpg.md5", Data: []byte("x")},
		{Name: "Vol 1/.hidden.png", Data: []byte("x")},
		{Name: "__MACOSX/Vol 1/2.png", Data: []byte("x")},
		{Name: "info.nfo", Data: []byte("x")},
	}
	want := []string{"Vol 1/Ch 1/2.png", "Vol 1/Ch 1/10.png", "Vol 1/Ch 2/01.png", "Vol 1/Ch 10/1.png"}
	for kind, data := range map[string][]byte{"zip": mangatest.ZIP(entries), "rar": mangatest.RAR(entries)} {
		t.Run(kind, func(t *testing.T) {
			p := filepath.Join(dir, kind+" [1].cbz") // the same ending for both
			mangatest.Write(t, p, data)
			a, err := OpenArchive(p)
			if err != nil {
				t.Fatal(err)
			}
			if a.kind != kind || a.Pages() != len(want) {
				t.Fatalf("read as %s with %d pages", a.kind, a.Pages())
			}
			for i, n := range want {
				if a.Name(i) != n {
					t.Errorf("page %d is %s, want %s", i, a.Name(i), n)
				}
				got, err := a.ReadPage(context.Background(), i)
				if err != nil || !bytes.Equal(got, mangatest.PNG(3, 4, uint8(i+1))) {
					t.Errorf("page %d: %d bytes, %v", i, len(got), err)
				}
			}
			if _, err := a.ReadPage(context.Background(), 4); !errors.Is(err, os.ErrNotExist) {
				t.Errorf("a page past the last: %v", err)
			}
			gone, cancel := context.WithCancel(context.Background())
			cancel()
			if _, err := a.ReadPage(gone, 0); !errors.Is(err, context.Canceled) {
				t.Errorf("a page nobody waits for: %v", err)
			}
		})
	}
}

func TestArchivesThatAreNone(t *testing.T) {
	dir := mediaDir(t)
	for name, c := range map[string]struct {
		data []byte
		want error
	}{
		"text.cbz":  {[]byte("not an archive at all"), ErrNotAnArchive},
		"empty.cbz": {nil, ErrNotAnArchive},
		"none.cbz":  {mangatest.ZIP([]mangatest.Entry{{Name: "readme.txt", Data: []byte("x")}}), ErrNoPages},
		"none.cbr":  {mangatest.RAR([]mangatest.Entry{{Name: "readme.txt", Data: []byte("x")}}), ErrNoPages},
	} {
		p := filepath.Join(dir, name)
		mangatest.Write(t, p, c.data)
		if _, err := OpenArchive(p); !errors.Is(err, c.want) {
			t.Errorf("%s: %v, want %v", name, err, c.want)
		}
	}
	outside := filepath.Join(t.TempDir(), "outside.cbz")
	for kind, data := range map[string][]byte{"zip": mangatest.ZIP(mangatest.Pages(1, 2, 3, func(int) string { return "1.png" })), "rar": mangatest.RAR(mangatest.Pages(1, 2, 3, func(int) string { return "1.png" }))} {
		mangatest.Write(t, outside, data)
		link := filepath.Join(dir, kind+"-link.cbz")
		if err := os.Symlink(outside, link); err != nil {
			t.Fatal(err)
		}
		if _, err := OpenArchive(link); err == nil {
			t.Errorf("%s: a link out of the manga folder was read", kind)
		}
	}
}

func TestAPageIsNeverReadPastItsLimit(t *testing.T) {
	r := limited(endless{})
	n := int64(0)
	buf := make([]byte, 1<<20)
	for {
		k, err := r.Read(buf)
		n += int64(k)
		if err != nil {
			if !errors.Is(err, ErrPageTooLarge) {
				t.Fatal(err)
			}
			break
		}
	}
	if n > maxPageBytes {
		t.Errorf("read %d bytes", n)
	}
}

type endless struct{}

func (endless) Read(p []byte) (int, error) { return len(p), nil }

func TestOpenedKeepsTheLastFew(t *testing.T) {
	dir := mediaDir(t)
	var o opened
	open := func(i int, mtime int64) *Archive {
		p := filepath.Join(dir, fmt.Sprintf("%d.cbz", i))
		if _, err := os.Stat(p); err != nil {
			mangatest.Write(t, p, mangatest.ZIP(mangatest.Pages(1, 2, 3, func(int) string { return "1.png" })))
		}
		a, err := o.get(p, 1, mtime)
		if err != nil {
			t.Fatal(err)
		}
		return a
	}
	first := open(0, 1)
	if open(0, 1) != first {
		t.Error("listed twice")
	}
	if open(0, 2) == first {
		t.Error("a changed file kept its old listing")
	}
	for i := range maxOpened + 5 {
		open(i, 2)
	}
	if len(o.list) != maxOpened {
		t.Errorf("%d kept", len(o.list))
	}
}

func FuzzArchive(f *testing.F) {
	pages := mangatest.Pages(2, 2, 3, func(i int) string { return fmt.Sprintf("a/%d.png", i) })
	f.Add(mangatest.ZIP(pages))
	f.Add(mangatest.RAR(pages))
	f.Add([]byte("Rar!\x1a\x07\x00"))
	dir := mediaDir(f)
	p := filepath.Join(dir, "x.cbz")
	f.Fuzz(func(t *testing.T, data []byte) {
		mangatest.Write(t, p, data)
		a, err := OpenArchive(p)
		if err != nil {
			return
		}
		for i := range min(a.Pages(), 4) {
			b, err := a.ReadPage(context.Background(), i)
			if err == nil && len(b) > maxPageBytes {
				t.Fatalf("a page of %d bytes", len(b))
			}
		}
	})
}
