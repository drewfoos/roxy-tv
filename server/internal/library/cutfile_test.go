package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

// A Matroska file cut short: an EBML header, a Segment that says it is 256 bytes, and in the
// 15 bytes there are of it, one cluster at 5 s with a block 100 ms into it.
const cutMatroska = "\x1a\x45\xdf\xa3\x80" + "\x18\x53\x80\x67\x41\x00" + "\x1f\x43\xb6\x75\x8a" + "\xe7\x82\x13\x88" + "\xa3\x84\x81\x00\x64\x80"

// A file that ends before its header says is added with that said, and how far it plays:
// the players and the server's own conversions go by it.
func TestACutFileIsAddedAsCut(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Film (2001)", "Film (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte(cutMatroska), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""})
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	src, err := st.GetSource(ctx, stableID("source", film))
	if err != nil || src == nil {
		t.Fatalf("%v %v", err, src)
	}
	if !src.Incomplete || src.PlayableMs != 5100 {
		t.Errorf("incomplete %v, plays %d ms; want a cut file that plays 5100 ms", src.Incomplete, src.PlayableMs)
	}
}
