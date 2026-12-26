package transcode

import (
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A video that names no colours is shown by its size: BT.709 when it is HD, BT.601 when
// it is not. Its conversion to 480p named none either, and was shown in the colours of the
// other: greens lighter, reds duller, from the moment the quality was changed. So the
// conversion names its colours. (What a player then shows is measured in the API's
// TestAConversionShowsTheFile.)
func TestAConversionNamesItsColours(t *testing.T) {
	video := func(w, h int, matrix, primaries, transfer string) model.MediaStream {
		return model.MediaStream{Type: model.StreamVideo, Width: w, Height: h, ColorSpace: matrix, ColorPrimaries: primaries, ColorTransfer: transfer}
	}
	for _, c := range []struct {
		name string
		v    model.MediaStream
		want string
	}{
		{"HD, nothing named", video(1920, 1080, "", "", ""), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"HD, ffprobe's words for nothing", video(1920, 1080, "unknown", "unknown", "reserved"), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"HD by its width alone", video(1280, 534, "", "", ""), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"a DVD of 480 lines", video(720, 480, "", "", ""), "setparams=colorspace=smpte170m:color_primaries=smpte170m:color_trc=bt709"},
		{"a DVD of 576 lines", video(720, 576, "", "", ""), "setparams=colorspace=bt470bg:color_primaries=bt470bg:color_trc=bt709"},
		{"the matrix named alone", video(1280, 720, "bt709", "", ""), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"the transfer named alone", video(1920, 1080, "", "", "bt709"), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"a wide gamut without its primaries", video(3840, 2160, "bt2020nc", "", "bt2020-10"), "setparams=colorspace=bt2020nc:color_primaries=bt2020:color_trc=bt2020-10"},
		{"everything named (the container's word may be alone)", video(1920, 1080, "bt709", "bt709", "bt709"), "setparams=colorspace=bt709:color_primaries=bt709:color_trc=bt709"},
		{"a DVD that names its own", video(720, 480, "smpte170m", "smpte170m", "smpte170m"), "setparams=colorspace=smpte170m:color_primaries=smpte170m:color_trc=smpte170m"},
		{"names the filter has another word for, or none", video(720, 576, "ycgco-re", "bt470bg", "gamma28"), "setparams=color_primaries=bt470bg:color_trc=bt470bg"},
		{"no size known", video(0, 0, "", "", ""), ""},
	} {
		for _, e := range []Encoder{Software, VAAPI} {
			for _, web := range []bool{false, true} {
				args := strings.Join(hardware(e, 0, 0).ArgsWith(Request{Path: "/m/a.mkv", MaxHeight: 480, BitrateK: 1500, SrcWidth: c.v.Width, SrcHeight: c.v.Height, SrcColors: c.v.ShownColors(), Web: web}, e), " ")
				if got := strings.Contains(args, "setparams="); got != (c.want != "") || !strings.Contains(args, c.want) {
					t.Errorf("%s, %s, web %v: want %q in: %s", c.name, e, web, c.want, args)
				}
			}
		}
	}
	// HDR has its colours from the tone mapping, or keeps its own where there is none.
	hdr := strings.Join(hardware(Software, 0, 0).Args(Request{Path: "/m/a.mkv", MaxHeight: 480, SrcWidth: 3840, SrcHeight: 2160, SrcHDR: true, SrcColors: video(3840, 2160, "", "", "smpte2084").ShownColors()}), " ")
	if strings.Contains(hdr, "setparams=") {
		t.Errorf("an HDR source's conversion is given colours of the size: %s", hdr)
	}
}
