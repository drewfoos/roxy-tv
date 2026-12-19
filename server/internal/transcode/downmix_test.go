package transcode

import (
	"context"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"testing"
)

const limited = "aformat=channel_layouts=stereo,alimiter=limit=0.891251:level=false:latency=true"

// A surround track made stereo is summed as the standard downmix does (each side: its
// front, and the centre and surround at -3 dB; no LFE), in floating point, so nothing
// lowers it: measured over 300 s of five films and episodes against the stereo mix of the
// same programme, it came out as loud or louder (-0.5 to +5.6 LU), and its peaks went past
// full scale (up to +4.5 dBFS true peak), which the player's output clips. Every stereo
// downmix now ends in a limiter at -1 dBFS (it held the same five to -0.8 dBFS true peak
// with their loudness unchanged). A track that is stereo already is left alone.
func TestAStereoDownmixIsKeptUnderFullScale(t *testing.T) {
	surround, stereo := AudioTrack{Codec: "truehd", Channels: 6}, AudioTrack{Codec: "flac", Channels: 2}
	low := strings.Join(audioArgs(Request{MaxHeight: 480, BitrateK: 1500, Audio: []AudioTrack{surround, stereo}}), " ")
	if want := "-c:a:0 aac -filter:a:0 " + limited + " -ac:a:0 2 -b:a:0 128k -c:a:1 aac -ac:a:1 2 -b:a:1 128k"; low != want {
		t.Errorf("480p:\n got  %s\n want %s", low, want)
	}
	// Above 480p surround stays surround: nothing is summed.
	if normal := strings.Join(audioArgs(Request{MaxHeight: 720, BitrateK: 4000, Audio: []AudioTrack{surround}}), " "); strings.Contains(normal, "alimiter") {
		t.Errorf("720p keeps 5.1: %s", normal)
	}
	d := NewDetector("ffmpeg", string(Software), "")
	web := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "eac3", Channels: 6}}), " ")
	if !strings.Contains(web, "-c:a aac -filter:a "+limited+" -ac 2 -b:a 160k") {
		t.Errorf("a browser's 480p stream of a 5.1 track: %s", web)
	}
	webStereo := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "ac3", Channels: 2}}), " ")
	if strings.Contains(webStereo, "alimiter") {
		t.Errorf("a stereo track is not limited: %s", webStereo)
	}
}

// The same with ffmpeg: a 5.1 track whose six channels are loud together (a tone at
// -1.2 dBFS in each: lavfi's sine is at 1/8 of full scale, made 7 times louder), made
// stereo by the 480p conversion, stays under full scale.
func TestAStereoDownmixDoesNotClip(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := filepath.Join(dir, "in.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=24:d=4",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:d=4", "-filter_complex", "[1:a]volume=7,pan=5.1|c0=c0|c1=c0|c2=c0|c3=c0|c4=c0|c5=c0[a]",
		"-map", "0:v", "-map", "[a]", "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "flac", in).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	d := NewDetector(ff.FFmpeg, string(Software), "")
	r := Request{Path: in, MaxHeight: 480, BitrateK: 1500, SrcWidth: 160, SrcHeight: 120, Container: "mkv", Audio: []AudioTrack{{Codec: "flac", Channels: 6}}}
	args := d.Args(r)
	conv := filepath.Join(dir, "conversion.mkv")
	if _, err := ff.Run(ctx, "", append(append([]string{}, args[:len(args)-1]...), "-y", conv)...); err != nil {
		t.Fatal(err)
	}
	// astats reads the decoded floats as they are (past full scale too).
	report, err := ff.RunCombined(ctx, "-hide_banner", "-nostats", "-i", conv, "-map", "0:a:0", "-af", "astats=measure_overall=Peak_level:measure_perchannel=none", "-f", "null", "-")
	if err != nil {
		t.Fatal(err)
	}
	m := regexp.MustCompile(`Peak level dB:\s*(-?[\d.]+)`).FindAllStringSubmatch(string(report), -1)
	if m == nil {
		t.Fatalf("no astats report in: %s", report)
	}
	peak, _ := strconv.ParseFloat(m[len(m)-1][1], 64)
	if peak > -0.3 {
		t.Errorf("the stereo downmix peaks at %.1f dB, want under full scale (the limiter's -1 dB)", peak)
	}
}

const folded = "aformat=channel_layouts=5.1,alimiter=limit=0.891251:level=false:latency=true"

// A track of more than six channels (7.1) made 5.1 has each back channel summed into its
// side, and its peaks go past full scale as the stereo downmix's did (+3.6 dBFS in the
// image's ffmpeg for a 7.1 tone at -1 dBFS): the fold ends in the same limiter, in a
// conversion, a browser's stream and a remux. 5.1 stays as it is.
func TestASurroundFoldIsHeldUnderFullScale(t *testing.T) {
	seven, six := AudioTrack{Codec: "truehd", Channels: 8}, AudioTrack{Codec: "dts", Channels: 6}
	got := strings.Join(audioArgs(Request{MaxHeight: 1080, BitrateK: 8000, Audio: []AudioTrack{seven, six}}), " ")
	if want := "-c:a:0 aac -filter:a:0 " + folded + " -ac:a:0 6 -b:a:0 384k -c:a:1 aac -ac:a:1 6 -b:a:1 384k"; got != want {
		t.Errorf("1080p:\n got  %s\n want %s", got, want)
	}
	d := NewDetector("ffmpeg", string(Software), "")
	web := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 1080, BitrateK: 8000, Web: true, WebAudio: &WebAudioTrack{Index: 1, Codec: "truehd", Channels: 8}}), " ")
	if !strings.Contains(web, "-c:a aac -filter:a "+folded+" -ac 6 -b:a 384k") {
		t.Errorf("a browser's stream of a 7.1 track: %s", web)
	}
	remux := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "truehd", Channels: 8}), " ")
	if !strings.Contains(remux, "-c:a aac -filter:a "+folded+" -ac 6 -b:a 384k") {
		t.Errorf("a remux of a 7.1 track: %s", remux)
	}
	if six := strings.Join(RemuxArgs(RemuxRequest{Path: "/m/a.mkv", AudioIndex: 1, Codec: "dts", Channels: 6}), " "); strings.Contains(six, "alimiter") {
		t.Errorf("5.1 is not folded: %s", six)
	}
}

// The same with ffmpeg: a 7.1 tone at -1.2 dBFS in every channel, converted, stays under
// full scale in 5.1.
func TestASurroundFoldDoesNotClip(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := filepath.Join(dir, "in.mkv")
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=160x120:r=24:d=4",
		"-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:d=4", "-filter_complex", "[1:a]volume=7,pan=7.1|c0=c0|c1=c0|c2=c0|c3=c0|c4=c0|c5=c0|c6=c0|c7=c0[a]",
		"-map", "0:v", "-map", "[a]", "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "flac", in).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	d := NewDetector(ff.FFmpeg, string(Software), "")
	r := Request{Path: in, MaxHeight: 1080, BitrateK: 8000, SrcWidth: 160, SrcHeight: 120, Container: "mkv", Audio: []AudioTrack{{Codec: "flac", Channels: 8}}}
	args := d.Args(r)
	conv := filepath.Join(dir, "conversion.mkv")
	if _, err := ff.Run(ctx, "", append(append([]string{}, args[:len(args)-1]...), "-y", conv)...); err != nil {
		t.Fatal(err)
	}
	report, err := ff.RunCombined(ctx, "-hide_banner", "-nostats", "-i", conv, "-map", "0:a:0", "-af", "astats=measure_overall=Peak_level:measure_perchannel=none", "-f", "null", "-")
	if err != nil {
		t.Fatal(err)
	}
	m := regexp.MustCompile(`Peak level dB:\s*(-?[\d.]+)`).FindAllStringSubmatch(string(report), -1)
	if m == nil {
		t.Fatalf("no astats report in: %s", report)
	}
	if peak, _ := strconv.ParseFloat(m[len(m)-1][1], 64); peak > -0.1 {
		t.Errorf("the 7.1 fold to 5.1 peaks at %.1f dB, want under full scale (the limiter's -1 dB)", peak)
	}
}
