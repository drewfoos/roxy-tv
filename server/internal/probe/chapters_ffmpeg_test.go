package probe

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"testing"
)

// Chapters, which reads a file probed before its chapters were kept, gives the very list
// File gives, for Matroska and MP4 alike, titles in Japanese and none at all included:
// what the library reads at a start is what a scan of the same file would have kept.
func TestChaptersAloneAreTheProbesChapters(t *testing.T) {
	ff := needFFmpeg(t)
	base := t.TempDir()
	meta := ";FFMETADATA1\n" +
		"[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=2000\ntitle=アバンタイトル\n" +
		"[CHAPTER]\nTIMEBASE=1/1000\nSTART=2000\nEND=5000\n" +
		"[CHAPTER]\nTIMEBASE=1/1000\nSTART=5000\nEND=8000\ntitle=Part B\n"
	metaPath := filepath.Join(base, "meta.txt")
	if err := os.WriteFile(metaPath, []byte(meta), 0o644); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"film.mkv", "film.mp4"} {
		path := filepath.Join(base, name)
		out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=duration=8:size=160x120:rate=5",
			"-i", metaPath, "-map_metadata", "1", "-map_chapters", "1", "-c:v", "mpeg4", path).CombinedOutput()
		if err != nil {
			t.Fatalf("making %s: %v\n%s", name, err, out)
		}
		res, err := File(context.Background(), ff, path)
		if err != nil {
			t.Fatal(err)
		}
		if len(res.Chapters) != 3 || res.Chapters[0].Title != "アバンタイトル" || res.Chapters[2].StartMs != 5000 {
			t.Fatalf("%s: the probe read %+v", name, res.Chapters)
		}
		alone, err := Chapters(context.Background(), ff, path)
		if err != nil {
			t.Fatal(err)
		}
		if !reflect.DeepEqual(alone, res.Chapters) {
			t.Fatalf("%s: its chapters alone %+v\nthe probe's %+v", name, alone, res.Chapters)
		}
	}
	// No chapters: none, and no error.
	plain := filepath.Join(base, "plain.mp4")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=duration=2:size=160x120:rate=5", "-c:v", "mpeg4", plain).CombinedOutput(); err != nil {
		t.Fatalf("%v\n%s", err, out)
	}
	if got, err := Chapters(context.Background(), ff, plain); err != nil || got != nil {
		t.Fatalf("a file with no chapters: %+v, %v", got, err)
	}
	// Not a video: an error, so the file is read again at the next start.
	junk := filepath.Join(base, "junk.mkv")
	if err := os.WriteFile(junk, []byte("not a video at all"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := Chapters(context.Background(), ff, junk); err == nil {
		t.Fatal("a file ffprobe cannot read gave no error")
	}
}
