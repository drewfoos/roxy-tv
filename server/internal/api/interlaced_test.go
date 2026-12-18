package api

import (
	"context"
	"strings"
	"testing"
	"time"
)

// A source whose video the probe found interlaced is converted deinterlaced (the handler
// tells the conversion so); one that is progressive or not known is not.
func TestAnInterlacedSourceIsConvertedDeinterlaced(t *testing.T) {
	w := newPipeWorld(t)
	ctx := context.Background()
	src, err := w.s.store.GetSource(ctx, "src")
	if err != nil || src == nil {
		t.Fatalf("source: %v %v", src, err)
	}
	for _, c := range []struct {
		order string
		want  bool
	}{{"tt", true}, {"bb", true}, {"progressive", false}, {"", false}} {
		src.Streams[0].FieldOrder = c.order
		if err := w.s.store.ReplaceSource(ctx, src, "{}"); err != nil {
			t.Fatal(err)
		}
		resp := w.open(t, "/v1/sources/src/transcode?height=480&bitrate=1500")
		resp.Body.Close()
		if got := w.lastArgs(t); strings.Contains(got, "bwdif") != c.want {
			t.Errorf("field order %q: deinterlaced %v, want %v: %s", c.order, !c.want, c.want, got)
		}
		waitUntil(t, "ffmpeg to stop", 5*time.Second, func() bool { return len(w.running()) == 0 })
	}
}
