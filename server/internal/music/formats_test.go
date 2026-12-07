package music

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// A file ffprobe read as something other than a kind of audio file is not a song, though
// it has an audio stream: this is what it says of a two-line script naming a file to
// read as raw samples (see audioDemuxers).
func TestParseProbeRefusesWhatIsNotAnAudioFile(t *testing.T) {
	script := `{"format": {"format_name": "concat", "duration": "0.092880"},
		"streams": [{"index": 0, "codec_name": "pcm_u8", "codec_type": "audio", "sample_rate": "44100", "channels": 1}]}`
	if info, err := parseProbe([]byte(script), "/m/A/song.mka"); err == nil {
		t.Errorf("a concat script was taken for a song: %+v", info)
	}
	for _, name := range []string{"hls", "lavfi", "u8", "s16le", "image2", "tty", "bin", "data", ""} {
		raw := `{"format": {"format_name": "` + name + `"}, "streams": [{"index": 0, "codec_name": "pcm_u8", "codec_type": "audio"}]}`
		if _, err := parseProbe([]byte(raw), "/m/x.mp3"); err == nil {
			t.Errorf("a file read as %q was taken for a song", name)
		}
	}
	for _, name := range []string{"mp3", "flac", "ogg", "mov,mp4,m4a,3gp,3g2,mj2", "matroska,webm", "wav", "aiff", "asf", "ape", "wv", "dsf", "aac", "w64"} {
		raw := `{"format": {"format_name": "` + name + `"}, "streams": [{"index": 0, "codec_name": "x", "codec_type": "audio"}]}`
		if _, err := parseProbe([]byte(raw), "/m/x.mp3"); err != nil {
			t.Errorf("an audio file read as %q was refused: %v", name, err)
		}
	}
}

// Every place this package hands a file to ffmpeg or ffprobe does it through songInput:
// a "-i" written out by hand would open the file as whatever it claims to be.
func TestEverySongIsHandedOverThroughSongInput(t *testing.T) {
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	byHand := regexp.MustCompile(`"-i"`)
	for _, f := range files {
		if strings.HasSuffix(f, "_test.go") || f == "formats.go" {
			continue
		}
		src, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		for i, line := range strings.Split(string(src), "\n") {
			if byHand.MatchString(line) {
				t.Errorf("%s:%d hands ffmpeg an input without naming what it may be read as: %s", f, i+1, strings.TrimSpace(line))
			}
		}
	}
	if got := songInput("/m/a.mp3"); len(got) != 4 || got[0] != "-format_whitelist" || got[1] != audioDemuxers || got[2] != "-i" || got[3] != "/m/a.mp3" {
		t.Errorf("songInput: %q", got)
	}
}

// With the real ffmpeg: the script trick itself. A two-line "song" that names a file to
// read as raw samples, the file a link to something outside the music (the server's
// database), is not read as a song by any of the things that read songs, and what a
// conversion of it would have given back (the database, byte for byte) is not made.
// Real files of every kind the scan takes are still read.
func TestRealScriptsAreNotSongs(t *testing.T) {
	ff := needFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	secret := filepath.Join(dir, "outside", "roxy.db")
	if err := os.MkdirAll(filepath.Dir(secret), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(secret, []byte(strings.Repeat("SQLite format 3 and the passwords. ", 4000)), 0o600); err != nil {
		t.Fatal(err)
	}
	album := filepath.Join(dir, "Music", "A", "B")
	if err := os.MkdirAll(album, 0o755); err != nil {
		t.Fatal(err)
	}
	for _, link := range []string{"data.ub", "data.sw"} {
		if err := os.Symlink(secret, filepath.Join(album, link)); err != nil {
			t.Fatal(err)
		}
	}
	for _, name := range []string{"song.mka", "song.mp3", "song.flac", "song.wav", "song.m4a"} {
		script := filepath.Join(album, name)
		if err := os.WriteFile(script, []byte("ffconcat version 1.0\nfile data.ub\n"), 0o644); err != nil {
			t.Fatal(err)
		}
		if info, err := ReadFile(ctx, ff, script); err == nil {
			t.Errorf("%s (a script) was read as a song: %+v", name, info)
		}
		out := filepath.Join(dir, name+".flac")
		if _, err := ff.Run(ctx, "", AudioFormat{Codec: "flac"}.args(script, out, 44100, 1)...); err == nil {
			st, _ := os.Stat(out)
			t.Errorf("%s (a script) was converted: %v", name, st)
		}
		if l, err := MeasureFile(ctx, ff, script); err == nil {
			t.Errorf("%s (a script) was measured: %+v", name, l)
		}
		if levels, err := waveLevels(ctx, ff, script, 400); err == nil && len(levels) > 0 {
			t.Errorf("%s (a script) gave a shape of %d levels", name, len(levels))
		}
		if pic, err := EmbeddedPicture(ctx, ff, script, 0); err == nil && len(pic) > 0 {
			t.Errorf("%s (a script) gave a picture of %d bytes", name, len(pic))
		}
	}
	// The real things, one of each kind this ffmpeg can make: read, measured, converted.
	real := map[string][]string{
		"real.mp3":  {"-c:a", "libmp3lame"},
		"real.flac": {"-c:a", "flac"},
		"real.ogg":  {"-c:a", "libvorbis"},
		"real.oga":  {"-c:a", "flac", "-f", "ogg"},
		"real.opus": {"-c:a", "libopus"},
		"real.m4a":  {"-c:a", "aac"},
		"real.aac":  {"-c:a", "aac", "-f", "adts"},
		"real.wav":  {"-c:a", "pcm_s16le"},
		"real.aiff": {"-c:a", "pcm_s16be"},
		"real.mka":  {"-c:a", "flac"},
		"real.wma":  {"-c:a", "wmav2"},
		"real.wv":   {"-c:a", "wavpack"},
	}
	for name, args := range real {
		path := filepath.Join(album, name)
		makeAudio(t, ff, path, "", append(args, "-metadata", "title=Real")...)
		info, err := ReadFile(ctx, ff, path)
		if err != nil || info.DurationMs < 1500 {
			t.Errorf("%s (a real file) was not read: %v %+v", name, err, info)
			continue
		}
		out := filepath.Join(dir, name+".out.flac")
		if _, err := ff.Run(ctx, "", AudioFormat{Codec: "flac"}.args(path, out, info.SampleRate, info.Channels)...); err != nil {
			t.Errorf("%s (a real file) was not converted: %v", name, err)
		}
		if _, err := MeasureFile(ctx, ff, path); err != nil {
			t.Errorf("%s (a real file) was not measured: %v", name, err)
		}
		if levels, err := waveLevels(ctx, ff, path, 400); err != nil || len(levels) == 0 {
			t.Errorf("%s (a real file) gave no shape: %v", name, err)
		}
	}
}

// A conversion stops at a size (MaxConvertedFile): a file that decodes without end fills
// that much of the disk and no more. And the "picture" copied out of a file is read up
// to what a cover may be: the whole of it was read into memory before its size was seen.
func TestConversionsAndPicturesAreBounded(t *testing.T) {
	for _, codec := range []string{"opus", "mp3", "aac", "flac"} {
		a := AudioFormat{Codec: codec, BitrateK: 128}.args("/m/in.flac", "/c/out", 44100, 2)
		at := -1
		for i, v := range a {
			if v == "-fs" {
				at = i
			}
		}
		if at < 0 || at != len(a)-3 || a[at+1] != "2147483648" || a[len(a)-1] != "/c/out" {
			t.Errorf("%s: no size limit just before the output: %q", codec, a)
		}
	}
	dir := t.TempDir()
	endless := filepath.Join(dir, "ffmpeg")
	if err := os.WriteFile(endless, []byte("#!/bin/sh\nexec yes picturepicturepicturepicturepicturepicturepicturepicturepicture\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() {
		_, err := EmbeddedPicture(context.Background(), &ffmpeg.FFmpeg{FFmpeg: endless}, "/m/song.mp3", 1)
		done <- err
	}()
	select {
	case err := <-done:
		if !errors.Is(err, ErrNotAPicture) {
			t.Errorf("a picture without end: %v, want ErrNotAPicture", err)
		}
	case <-time.After(20 * time.Second):
		t.Fatal("a picture without end was read without end")
	}
}
