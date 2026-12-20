package mkvfonts

import (
	"bytes"
	"io"
	"testing"
)

// The view of any file, read from any place in steps of any size, is the file with the
// patches written over it, byte for byte (a player's range requests start anywhere).
func FuzzView(f *testing.F) {
	file, _, _, _ := sample(500, true)
	f.Add(file, uint32(0), uint16(7))
	f.Add(file, uint32(70), uint16(1))
	f.Add(mkvmergeLaid(), uint32(30), uint16(3))
	f.Fuzz(func(t *testing.T, file []byte, from uint32, step uint16) {
		a, _ := Find(bytes.NewReader(file), int64(len(file)))
		want := append([]byte(nil), file...)
		for _, p := range a.Patches {
			copy(want[p.Offset:], p.Data)
		}
		at := int64(from) % int64(len(file)+1)
		v := NewView(bytes.NewReader(file), a)
		if _, err := v.Seek(at, io.SeekStart); err != nil {
			t.Fatal(err)
		}
		buf := make([]byte, int(step)%4096+1)
		var got []byte
		for {
			n, err := v.Read(buf)
			got = append(got, buf[:n]...)
			if err != nil {
				break
			}
		}
		if !bytes.Equal(got, want[at:]) {
			t.Fatalf("from %d in steps of %d: not the patched file", at, len(buf))
		}
	})
}
