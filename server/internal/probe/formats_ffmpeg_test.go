package probe

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/safefs"
)

// A "film" that is really a script naming another file to read. ffmpeg decides what a
// file is by looking inside it, so "film.mkv" holding two lines of text was read as a
// concat script; the file it names, a link out of the library to a text file, was drawn
// as a text screen, and anybody who could play the film could read the file off the
// picture. With a list of what a library's file may be read as (ffmpeg.MediaFormats) the
// script is no film: not to the probe, and not to an ffmpeg run that is handed it anyway.
func TestRealScriptsAreNotFilms(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	lib, outside := t.TempDir(), t.TempDir()
	secret := filepath.Join(outside, "keys.env")
	if err := os.WriteFile(secret, []byte("API_KEY=the-secret-outside-the-library\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	// A real film beside them, for the playlist to name: what it names is not the point.
	real := filepath.Join(lib, "real.ts")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=24:duration=1",
		"-c:v", "mpeg2video", "-f", "mpegts", real).CombinedOutput(); err != nil {
		t.Fatalf("making a film: %v: %s", err, out)
	}

	scripts := map[string]string{
		// The picture: a text file drawn as a screen of text.
		"text as a picture.mkv": "ffconcat version 1.0\nfile data.nfo\n",
		// The sound: any file's bytes taken as samples.
		"bytes as sound.mp4": "ffconcat version 1.0\nfile data.ub\n",
		// A playlist of other files.
		"a playlist.mkv": "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:1.0,\nreal.ts\n#EXT-X-ENDLIST\n",
	}
	for _, link := range []string{"data.nfo", "data.ub"} {
		if err := os.Symlink(secret, filepath.Join(lib, link)); err != nil {
			t.Skipf("no links here: %v", err)
		}
	}
	for name, text := range scripts {
		path := filepath.Join(lib, name)
		if err := os.WriteFile(path, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
		if res, err := File(ctx, ff, path); err == nil {
			t.Errorf("%s was read as a film: container %q, streams %+v", name, res.Container, res.Streams)
		}
		// Handed to ffmpeg anyway (a record of it kept from before): nothing comes out.
		out := filepath.Join(t.TempDir(), "out.mkv")
		_, err := ff.Run(ctx, "", "-v", "error", "-y", "-i", path, "-t", "1", "-c:v", "mpeg4", "-c:a", "aac", out)
		if fi, serr := os.Stat(out); err == nil || (serr == nil && fi.Size() > 0) {
			t.Errorf("%s was converted: err %v, %d bytes written", name, err, sizeOf(out))
		}
	}
}

func sizeOf(path string) int64 {
	fi, err := os.Stat(path)
	if err != nil {
		return 0
	}
	return fi.Size()
}

// The list must not cost a real file: every kind of video file the scan takes, and the
// subtitle files that are read or converted, made by the real ffmpeg and read back.
// A kind this ffmpeg cannot make is passed over; the common ones must all be there.
func TestRealContainersAreStillRead(t *testing.T) {
	ff := needFFmpeg(t)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	dir := t.TempDir()
	pic := []string{"-f", "lavfi", "-i", "testsrc2=size=160x120:rate=25:duration=1"}
	kinds := []struct {
		file string
		must bool
		args []string
	}{
		{"a.mkv", true, []string{"-c:v", "mpeg4"}},
		{"a.mk3d", false, []string{"-c:v", "mpeg4", "-f", "matroska"}},
		{"a.webm", false, []string{"-c:v", "libvpx", "-b:v", "200k"}},
		{"a.mp4", true, []string{"-c:v", "mpeg4"}},
		{"a.m4v", true, []string{"-c:v", "mpeg4", "-f", "mp4"}},
		{"a.mov", true, []string{"-c:v", "mpeg4"}},
		{"a.qt", false, []string{"-c:v", "mpeg4", "-f", "mov"}},
		{"a.3gp", false, []string{"-c:v", "mpeg4", "-f", "3gp"}},
		{"a.3g2", false, []string{"-c:v", "mpeg4", "-f", "3g2"}},
		{"a.f4v", false, []string{"-c:v", "mpeg4", "-f", "mp4"}},
		{"a.avi", true, []string{"-c:v", "mpeg4"}},
		{"a.divx", false, []string{"-c:v", "mpeg4", "-f", "avi"}},
		{"a.xvid", false, []string{"-c:v", "mpeg4", "-f", "avi"}},
		{"a.ts", true, []string{"-c:v", "mpeg2video", "-f", "mpegts"}},
		{"a.m2ts", true, []string{"-c:v", "mpeg2video", "-f", "mpegts", "-mpegts_m2ts_mode", "1"}},
		{"a.mts", false, []string{"-c:v", "mpeg2video", "-f", "mpegts"}},
		{"a.mpg", true, []string{"-c:v", "mpeg2video", "-f", "mpeg"}},
		{"a.mpeg", false, []string{"-c:v", "mpeg1video", "-f", "mpeg"}},
		{"a.vob", false, []string{"-c:v", "mpeg2video", "-f", "vob"}},
		{"a.m2v", false, []string{"-c:v", "mpeg2video", "-f", "mpeg2video"}},
		{"raw mpeg-4.m4v", false, []string{"-c:v", "mpeg4", "-f", "m4v"}},
		{"raw h264.ts", false, []string{"-c:v", "libx264", "-f", "h264"}},
		{"raw hevc.ts", false, []string{"-c:v", "libx265", "-f", "hevc"}},
		{"a.wmv", true, []string{"-c:v", "wmv2", "-f", "asf"}},
		{"a.asf", false, []string{"-c:v", "wmv2", "-f", "asf"}},
		{"a.wtv", false, []string{"-c:v", "mpeg2video", "-f", "wtv"}},
		{"a.flv", true, []string{"-c:v", "flv1", "-f", "flv"}},
		{"a.ogv", false, []string{"-c:v", "libtheora", "-f", "ogg"}},
		{"a.ogm", false, []string{"-c:v", "libtheora", "-f", "ogg"}},
		{"a.rm", false, []string{"-c:v", "rv10", "-f", "rm"}},
		{"a.dv", false, []string{"-s", "720x576", "-pix_fmt", "yuv420p", "-c:v", "dvvideo", "-f", "dv"}},
		// Recordings and camera files under their own names (MPEG-TS from a satellite or
		// DVR box, HD DVD's program stream), and a camera's MXF: Kodi and Jellyfin take them.
		{"a.tp", true, []string{"-c:v", "mpeg2video", "-f", "mpegts"}},
		{"a.trp", true, []string{"-c:v", "mpeg2video", "-f", "mpegts"}},
		{"a.rec", true, []string{"-c:v", "mpeg2video", "-f", "mpegts"}},
		{"a.evo", false, []string{"-c:v", "mpeg2video", "-f", "vob"}},
		{"a.mxf", true, []string{"-c:v", "mpeg2video", "-f", "mxf"}},
	}
	made := 0
	for _, k := range kinds {
		path := filepath.Join(dir, k.file)
		args := append(append([]string{"-v", "error", "-y"}, pic...), append(append([]string{"-an"}, k.args...), path)...)
		if out, err := exec.CommandContext(ctx, ff.FFmpeg, args...).CombinedOutput(); err != nil {
			if k.must {
				t.Errorf("%s could not be made: %v: %s", k.file, err, strings.TrimSpace(string(out)))
			} else {
				t.Logf("%s: not made by this ffmpeg, passed over", k.file)
			}
			continue
		}
		made++
		res, err := File(ctx, ff, path)
		if err != nil {
			t.Errorf("%s is no longer read: %v", k.file, err)
			continue
		}
		video := false
		for _, st := range res.Streams {
			video = video || st.Type == "video"
		}
		if !video {
			t.Errorf("%s was read without its picture: %+v", k.file, res.Streams)
		}
	}
	if made < 12 {
		t.Errorf("only %d kinds of file were made: the test says little", made)
	}

	safefs.Init(filepath.Join(dir, "config")) // where the tracks taken out are written
	// Subtitle files handed to ffmpeg: a .mks (Matroska with only subtitles), and the two
	// kinds that are converted to SubRip, SAMI and MicroDVD.
	srt := filepath.Join(dir, "in.srt")
	if err := os.WriteFile(srt, []byte("1\n00:00:01,000 --> 00:00:02,000\nA line\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	mks := filepath.Join(dir, "a.mks")
	if out, err := exec.CommandContext(ctx, ff.FFmpeg, "-v", "error", "-y", "-i", srt, "-c:s", "srt", "-f", "matroska", mks).CombinedOutput(); err != nil {
		t.Fatalf("making a .mks: %v: %s", err, out)
	}
	texts := map[string]string{
		"a.smi": "<SAMI>\n<BODY>\n<SYNC Start=1000><P Class=ENCC>A line\n<SYNC Start=2000><P Class=ENCC>&nbsp;\n</BODY>\n</SAMI>\n",
		"a.sub": "{25}{50}A line\n{75}{100}Another\n{125}{150}A third\n{175}{200}A fourth\n",
	}
	for name, text := range texts {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	for name, codec := range map[string]string{"a.mks": "subrip", "a.smi": "sami", "a.sub": "microdvd"} {
		path := filepath.Join(dir, name)
		res, err := File(ctx, ff, path)
		if err != nil {
			t.Errorf("%s is no longer read: %v", name, err)
			continue
		}
		if len(res.Streams) != 1 || res.Streams[0].Type != "subtitle" {
			t.Errorf("%s: read as %+v, want its one subtitle track", name, res.Streams)
			continue
		}
		// And taken out the way the server does it: copied (a .mks) or converted to SubRip.
		dst := filepath.Join(dir, "config", "subtitles", name+".srt")
		if err := ExtractTextSubtitle(ctx, ff, path, 0, codec, dst); err != nil {
			t.Errorf("%s: its track is no longer taken out: %v", name, err)
			continue
		}
		if b, _ := os.ReadFile(dst); !strings.Contains(string(b), "A line") {
			t.Errorf("%s: taken out as %q", name, b)
		}
	}
}
