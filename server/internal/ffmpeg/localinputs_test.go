package ffmpeg

import (
	"context"
	"os"
	"reflect"
	"strings"
	"testing"
)

// Every input is opened through local protocols only and read only as a kind of media
// file, whatever else the command says.
func TestLocalInputs(t *testing.T) {
	got := LocalInputs([]string{"-ss", "5", "-i", "/m/a.mkv", "-i", "/m/a.smi", "-c", "copy", "-f", "matroska", "out.mkv"})
	want := []string{"-ss", "5",
		"-protocol_whitelist", "file,pipe", "-format_whitelist", MediaFormats, "-i", "/m/a.mkv",
		"-protocol_whitelist", "file,pipe", "-format_whitelist", MediaFormats, "-i", "/m/a.smi",
		"-c", "copy", "-f", "matroska", "out.mkv"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v", got)
	}
}

// An input whose caller says what it is keeps the caller's word, and only that input: a
// list of its own (a song's), or a format it names (the pictures ffmpeg draws itself).
func TestLocalInputsKeepWhatTheCallerNamed(t *testing.T) {
	got := LocalInputs([]string{"-format_whitelist", "flac,mp3", "-i", "/m/a.flac", "-i", "/m/b.mkv", "-f", "lavfi", "-i", "testsrc2", "-i", "/m/c.mkv", "out.mkv"})
	want := []string{
		"-format_whitelist", "flac,mp3", "-protocol_whitelist", "file,pipe", "-i", "/m/a.flac",
		"-protocol_whitelist", "file,pipe", "-format_whitelist", MediaFormats, "-i", "/m/b.mkv",
		"-f", "lavfi", "-protocol_whitelist", "file,pipe", "-i", "testsrc2",
		"-protocol_whitelist", "file,pipe", "-format_whitelist", MediaFormats, "-i", "/m/c.mkv",
		"out.mkv"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v", got)
	}
}

// What a library's file may be read as: containers and the two converted subtitle kinds.
// Nothing that reads other files (a concat script, a playlist), draws bytes as a picture
// (a text screen, raw video) or plays them as sound (raw samples) may ever be added.
func TestMediaFormatsHoldNoScriptsAndNothingRaw(t *testing.T) {
	never := []string{"concat", "hls", "applehttp", "dash", "imf", "sdp", "rtsp", "tty", "ansi", "bin", "xbin", "adf", "idf",
		"rawvideo", "image2", "image2pipe", "lavfi", "data", "u8", "s8", "s16le", "s16be", "alaw", "mulaw", "gsm", "cdg", "vobsub", "tedcaptions"}
	have := map[string]bool{}
	for _, f := range strings.Split(MediaFormats, ",") {
		if f == "" || f != strings.TrimSpace(f) {
			t.Errorf("a name in the list is empty or has a space: %q", f)
		}
		have[f] = true
	}
	for _, n := range never {
		if have[n] {
			t.Errorf("%q is in the list of what a library's file may be read as", n)
		}
	}
	for _, n := range []string{"matroska", "mov", "avi", "mpegts", "mpeg", "asf", "flv", "ogg", "rm", "sami", "microdvd"} {
		if !have[n] {
			t.Errorf("%q is not in the list: the scan takes files of that kind", n)
		}
	}
}

// ffprobe is given the same two fences as ffmpeg's inputs, and a caller's own list is
// left as the only one.
func TestProbeNamesWhatAFileMayBeReadAs(t *testing.T) {
	dir := t.TempDir()
	said := dir + "/args"
	f := &FFmpeg{FFprobe: fakeBin(t, `printf '%s\n' "$@" > `+said+`; echo '{}'`)}
	if _, err := f.Probe(context.Background(), "-v", "error", "-print_format", "json", "-i", "/m/a.mkv"); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(said)
	got := strings.Split(strings.TrimSpace(string(b)), "\n")
	want := []string{"-protocol_whitelist", "file,pipe", "-format_whitelist", MediaFormats, "-v", "error", "-print_format", "json", "-i", "/m/a.mkv"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("ffprobe was run with %v", got)
	}
	if _, err := f.Probe(context.Background(), "-format_whitelist", "flac,mp3", "-i", "/m/a.flac"); err != nil {
		t.Fatal(err)
	}
	b, _ = os.ReadFile(said)
	if n := strings.Count(string(b), "-format_whitelist"); n != 1 || !strings.Contains(string(b), "flac,mp3") || strings.Contains(string(b), MediaFormats) {
		t.Fatalf("a caller's own list was not the only one: %q", string(b))
	}
}
