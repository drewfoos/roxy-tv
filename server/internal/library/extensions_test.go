package library

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

// The other kinds of video file Kodi and Jellyfin take: satellite and DVR recordings
// (MPEG-TS as .tp, .trp, .rec), MythTV's .nuv, HD DVD's .evo, and the MXF of cameras. They
// were not scanned at all, and the folder browser said "no videos" of them.
func TestRecordingExtensionsAreVideos(t *testing.T) {
	for _, n := range []string{"a.tp", "a.TRP", "a.rec", "a.nuv", "a.evo", "a.mxf", "a.mkv", "a.mpg", "a.flv"} {
		if !IsVideoFile(n) {
			t.Errorf("%s is not a video", n)
		}
	}
	for _, n := range []string{"a.srt", "a.iso", "a.strm", "a.nfo", "tp", "a.recx"} {
		if IsVideoFile(n) {
			t.Errorf("%s is taken for a video", n)
		}
	}
	// The scan takes them: each is ingested (the test library has no prober, so each
	// shows up among the files that could not be added; the scan names three at most).
	l, _, lib, _ := recordedLibrary(t)
	for _, set := range [][]string{{"Rec (2001).tp", "Rec (2001) b.trp", "Rec (2001) c.rec"}, {"Rec (2001) d.mxf", "Rec (2001) e.nuv", "Rec (2001) f.evo"}} {
		dir := filepath.Join(lib.Root, "Rec (2001)")
		if err := os.RemoveAll(dir); err != nil {
			t.Fatal(err)
		}
		writeFiles(t, dir, set...)
		err := l.Scan(context.Background(), lib)
		if err == nil {
			t.Fatalf("%q were not looked at", set)
		}
		for _, n := range set {
			if !reingested(t, err, n) {
				t.Errorf("%s was not scanned: %v", n, err)
			}
		}
	}
}
