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

// An interlaced video (a DVD, a TV recording) holds two moments in each picture, one in
// the odd lines and one in the even. Converted as it was, every moving edge came out
// combed, and baked in: the stream no longer says it is interlaced, so no player could
// undo it. A video whose field order says it is interlaced is deinterlaced first (bwdif,
// on the CPU before the GPU's upload); one that says nothing is left as it is.
func TestAnInterlacedVideoIsDeinterlacedWhenConverted(t *testing.T) {
	for _, c := range []struct {
		e          Encoder
		interlaced bool
		want       string
	}{
		{Software, true, "-vf bwdif=mode=send_frame:parity=auto:deint=interlaced,scale=-2:480,format=yuv420p "},
		{VAAPI, true, "-vf bwdif=mode=send_frame:parity=auto:deint=interlaced,scale=w=round(480*iw/ih/16)*16:h=480,format=nv12,hwupload "},
		{Software, false, "-vf scale=-2:480,format=yuv420p "},
	} {
		d := hardware(c.e, 0, 0)
		for _, web := range []bool{false, true} {
			args := strings.Join(d.Args(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, SrcWidth: 720, SrcHeight: 480, SrcInterlaced: c.interlaced, Web: web}), " ")
			if !strings.Contains(args, c.want) {
				t.Errorf("%s, interlaced %v, web %v: want %q in: %s", c.e, c.interlaced, web, c.want, args)
			}
		}
	}
}

// The same with ffmpeg: a combed picture is what ffmpeg's interlace detector (idet) finds
// in nearly every frame of the conversion of an interlaced video, and in next to none once
// it is deinterlaced.
func TestAConversionOfAnInterlacedVideoIsNotCombed(t *testing.T) {
	ff := integrationFFmpeg(t)
	ctx := context.Background()
	dir := t.TempDir()
	in := filepath.Join(dir, "in.mkv")
	// 60 moments a second woven into 30 interlaced pictures, top field first.
	if out, err := exec.Command(ff.FFmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=720x480:r=60000/1001", "-t", "4",
		"-vf", "tinterlace=mode=interleave_top,setfield=tff", "-c:v", "libx264", "-preset", "veryfast", "-flags", "+ildct+ilme", "-x264-params", "tff=1", in).CombinedOutput(); err != nil {
		t.Fatalf("making the video: %v %s", err, out)
	}
	d := NewDetector(ff.FFmpeg, string(Software), "")
	r := Request{Path: in, MaxHeight: 480, BitrateK: 1500, SrcWidth: 720, SrcHeight: 480, Container: "mkv", SrcInterlaced: true}
	out := filepath.Join(dir, "conversion.mkv")
	if _, err := ff.Run(ctx, "", append(append([]string{}, d.Args(r)[:len(d.Args(r))-1]...), "-y", out)...); err != nil {
		t.Fatal(err)
	}
	report, err := ff.RunCombined(ctx, "-hide_banner", "-nostats", "-i", out, "-vf", "idet", "-f", "null", "-")
	if err != nil {
		t.Fatal(err)
	}
	// The last report: ffmpeg 8 prints one of nothing first.
	all := regexp.MustCompile(`Multi frame detection: TFF:\s*(\d+)\s+BFF:\s*(\d+)\s+Progressive:\s*(\d+)`).FindAllStringSubmatch(string(report), -1)
	if all == nil {
		t.Fatalf("no idet report in: %s", report)
	}
	m := all[len(all)-1]
	tff, _ := strconv.Atoi(m[1])
	bff, _ := strconv.Atoi(m[2])
	prog, _ := strconv.Atoi(m[3])
	if prog < 50 || tff+bff > prog/10 {
		t.Errorf("the conversion is combed: idet found %d interlaced pictures and %d progressive", tff+bff, prog)
	}
}
