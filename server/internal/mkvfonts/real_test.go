package mkvfonts

import (
	"bytes"
	"encoding/binary"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// realTools is the machine's ffmpeg and ffprobe for a test that runs them, or a skip: a
// failure where ROXY_REQUIRE_INTEGRATION is set (CI's integration jobs), so a green job
// means it ran.
func realTools(t *testing.T) (ffmpeg, ffprobe string) {
	t.Helper()
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err == nil {
		ffprobe, err = exec.LookPath("ffprobe")
	}
	if err != nil {
		if os.Getenv("ROXY_REQUIRE_INTEGRATION") != "" {
			t.Fatalf("ROXY_REQUIRE_INTEGRATION is set but ffmpeg is not usable: %v", err)
		}
		t.Skip("needs ffmpeg and ffprobe")
	}
	return ffmpeg, ffprobe
}

// tagsToTheEnd lays a file FFmpeg wrote out as mkvmerge would have: its Tags after the
// last cluster (a copy there, the SeekHead pointing at it, the segment that much longer)
// and a Void where they were.
func tagsToTheEnd(t *testing.T, file []byte) []byte {
	t.Helper()
	r := bytes.NewReader(file)
	_, at, err := readID(r, 0)
	if err != nil {
		t.Fatal(err)
	}
	n, at, _ := readSize(r, at)
	segAt := at + n
	_, sizeAt, _ := readID(r, segAt)
	segSize, segment, err := readSize(r, sizeAt)
	if err != nil || segment-sizeAt != 8 || segSize != int64(len(file))-segment {
		t.Fatalf("the segment's size is not written as FFmpeg writes it: %d bytes at %d, %d in the file (%v)", segSize, sizeAt, int64(len(file))-segment, err)
	}
	// The SeekHead's entry for the Tags: 53 AB 84 <Tags> 53 AC <size> <position>.
	entry := bytes.Index(file, []byte{0x53, 0xAB, 0x84, 0x12, 0x54, 0xC3, 0x67, 0x53, 0xAC})
	if entry < 0 {
		t.Fatal("the SeekHead does not name the Tags")
	}
	posLen, posAt, _ := readSize(r, int64(entry+9))
	var pos int64
	for _, b := range file[posAt : posAt+posLen] {
		pos = pos<<8 | int64(b)
	}
	tagsAt := segment + pos
	if id, _, _ := readID(r, tagsAt); id != idTags {
		t.Fatalf("no Tags at %d", tagsAt)
	}
	_, a, _ := readID(r, tagsAt)
	tn, data, _ := readSize(r, a)
	tags := append([]byte(nil), file[tagsAt:data+tn]...)
	void, _, err := asVoid(r, tagsAt, int64(len(file)))
	if err != nil {
		t.Fatal(err)
	}
	out := append(append([]byte(nil), file...), tags...)
	copy(out[void.Offset:], void.Data)
	newPos := int64(len(file)) - segment
	for i := posLen - 1; i >= 0; i-- {
		out[posAt+i] = byte(newPos)
		newPos >>= 8
	}
	if newPos != 0 {
		t.Fatalf("the new position does not fit %d bytes", posLen)
	}
	binary.BigEndian.PutUint64(out[sizeAt:], uint64(segSize+int64(len(tags))))
	out[sizeAt] = 0x01
	return out
}

// A real file (made by FFmpeg, with a font, chapters and a subtitle track, laid out as
// mkvmerge lays its files out: the Tags after the clusters) read by the real ffprobe as it
// is and through the view: the same tracks, chapters, length and packets, the font gone.
func TestARealFileReadsTheSameThroughTheView(t *testing.T) {
	ffmpeg, ffprobe := realTools(t)
	dir := t.TempDir()
	write := func(name, text string) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	subs := write("s.srt", "1\n00:00:00,500 --> 00:00:01,500\nA line\n\n2\n00:00:02,000 --> 00:00:03,000\nAnother\n")
	meta := write("m.txt", ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=2000\ntitle=One\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=2000\nEND=4000\ntitle=Two\n")
	font := filepath.Join(dir, "f.ttf")
	if err := os.WriteFile(font, append([]byte{0, 1, 0, 0}, bytes.Repeat([]byte{0x5A}, 6_000)...), 0o644); err != nil {
		t.Fatal(err)
	}
	// A small file: FFmpeg writes the SeekHead's positions in two bytes, and the Tags' new
	// place at the end must fit them (tagsToTheEnd says so when it does not).
	in := filepath.Join(dir, "in.mkv")
	if out, err := exec.Command(ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=64x48:rate=24:duration=4",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=4", "-i", subs, "-i", meta,
		"-map", "0:v", "-map", "1:a", "-map", "2:s", "-map_chapters", "3",
		"-c:v", "libx264", "-preset", "ultrafast", "-crf", "40", "-g", "24", "-c:a", "aac", "-ac", "1", "-b:a", "24k", "-c:s", "ass",
		"-attach", font, "-metadata:s:t:0", "mimetype=application/x-truetype-font", "-metadata:s:t:0", "filename=f.ttf",
		in).CombinedOutput(); err != nil {
		t.Fatalf("making the file: %v %s", err, out)
	}
	made, err := os.ReadFile(in)
	if err != nil {
		t.Fatal(err)
	}
	file := tagsToTheEnd(t, made)
	plain := filepath.Join(dir, "plain.mkv")
	if err := os.WriteFile(plain, file, 0o644); err != nil {
		t.Fatal(err)
	}
	a, err := Find(bytes.NewReader(file), int64(len(file)))
	if err != nil || a.Tags != 1 || a.Hidden < 6_000 {
		t.Fatalf("the file's view: %+v %v, want its font hidden and its trailing Tags named nothing", a, err)
	}
	view := filepath.Join(dir, "view.mkv")
	seen, err := io.ReadAll(NewView(bytes.NewReader(file), a))
	if err != nil || len(seen) != len(file) {
		t.Fatalf("the view: %d bytes of %d, %v", len(seen), len(file), err)
	}
	if err := os.WriteFile(view, seen, 0o644); err != nil {
		t.Fatal(err)
	}
	probe := func(file string, entries ...string) string {
		args := append([]string{"-v", "error", "-of", "default=nw=1"}, entries...)
		out, err := exec.Command(ffprobe, append(args, file)...).CombinedOutput()
		if err != nil {
			t.Fatalf("ffprobe %s: %v %s", filepath.Base(file), err, out)
		}
		return string(out)
	}
	// ffprobe says nothing at -v error of a file it reads well: a word here is a complaint.
	for _, f := range []string{plain, view} {
		if out := probe(f, "-count_packets", "-show_entries", "format=duration"); strings.Count(out, "\n") != 1 {
			t.Errorf("%s: ffprobe says %q", filepath.Base(f), out)
		}
	}
	for what, entries := range map[string][]string{
		"the picture":        {"-select_streams", "V", "-count_packets", "-show_entries", "stream=index,codec_name,codec_type,width,height,r_frame_rate,nb_read_packets"},
		"the sound track":    {"-select_streams", "a", "-count_packets", "-show_entries", "stream=index,codec_name,sample_rate,channels,nb_read_packets"},
		"the subtitle track": {"-select_streams", "s", "-count_packets", "-show_entries", "stream=index,codec_name,nb_read_packets"},
		"the length":         {"-show_entries", "format=duration"},
		"the chapters":       {"-show_entries", "chapter=start_time,end_time:chapter_tags=title"},
	} {
		p, v := probe(plain, entries...), probe(view, entries...)
		if p != v || strings.TrimSpace(p) == "" {
			t.Errorf("%s through the view:\n%s\nin the file:\n%s", what, v, p)
		}
	}
	if p, v := probe(plain, "-select_streams", "t", "-show_entries", "stream=codec_type"), probe(view, "-select_streams", "t", "-show_entries", "stream=codec_type"); !strings.Contains(p, "attachment") || strings.Contains(v, "attachment") {
		t.Errorf("the font: in the file %q, through the view %q (want it only in the file)", p, v)
	}
}
