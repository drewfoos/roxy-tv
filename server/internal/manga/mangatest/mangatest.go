// Package mangatest writes volumes for tests: ZIP and RAR archives of small pictures.
package mangatest

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"hash/crc32"
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"testing"
)

// Entry is one file of an archive.
type Entry struct {
	Name string
	Data []byte
}

// PNG is a picture of one colour, w by h.
func PNG(w, h int, shade uint8) []byte {
	img := image.NewPaletted(image.Rect(0, 0, w, h), color.Palette{color.Gray{Y: shade}})
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		panic(err)
	}
	return b.Bytes()
}

// Pages are n pages named as fmt says a number ("p%03d.png"), each w by h.
func Pages(n, w, h int, name func(i int) string) []Entry {
	out := make([]Entry, n)
	for i := range out {
		out[i] = Entry{name(i), PNG(w, h, uint8(i*3+int(crc32.ChecksumIEEE([]byte(name(i))))%97))}
	}
	return out
}

// Write writes data at path, its folders too.
func Write(t testing.TB, path string, data []byte) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, data, 0o644); err != nil {
		t.Fatal(err)
	}
}

// ZIP packs the entries as a .cbz's usual kind.
func ZIP(entries []Entry) []byte {
	var b bytes.Buffer
	z := zip.NewWriter(&b)
	for _, e := range entries {
		w, err := z.CreateHeader(&zip.FileHeader{Name: e.Name, Method: zip.Store})
		if err == nil {
			_, err = w.Write(e.Data)
		}
		if err != nil {
			panic(err)
		}
	}
	if err := z.Close(); err != nil {
		panic(err)
	}
	return b.Bytes()
}

// RAR packs the entries as RAR 5, stored: the few blocks of its format that takes.
func RAR(entries []Entry) []byte {
	var out bytes.Buffer
	out.WriteString("Rar!\x1a\x07\x01\x00")
	block := func(fields []byte, data []byte) {
		size := binary.AppendUvarint(nil, uint64(len(fields)))
		header := append(size, fields...)
		_ = binary.Write(&out, binary.LittleEndian, crc32.ChecksumIEEE(header))
		out.Write(header)
		out.Write(data)
	}
	numbers := func(v ...uint64) (b []byte) {
		for _, n := range v {
			b = binary.AppendUvarint(b, n)
		}
		return b
	}
	block(numbers(1, 0, 0), nil) // the archive: no flags
	for _, e := range entries {
		n := uint64(len(e.Data))
		f := numbers(2, 2, n, 4, n, 0o644) // a file with data, its CRC given
		f = binary.LittleEndian.AppendUint32(f, crc32.ChecksumIEEE(e.Data))
		f = append(f, numbers(0, 1, uint64(len(e.Name)))...) // stored, Unix
		block(append(f, e.Name...), e.Data)
	}
	block(numbers(5, 0, 0), nil)
	return out.Bytes()
}
