package transcode

import (
	"strings"
	"testing"
)

// A conversion for a player that has the file's fonts apart (it fetched them from
// /v1/sources/{id}/fonts, as for a file it plays as it is) carries no attachments: 44 MB of
// fonts went ahead of the first picture at every start, far seek and change of quality. One
// that does not ask keeps them all (the apps installed before it), and the web's carries
// none either way.
func TestAConversionForAPlayerWithItsFontsApartCarriesNone(t *testing.T) {
	d := NewDetector("ffmpeg", string(Software), "")
	base := Request{Path: "/m/a.mkv", StartSec: 600, MaxHeight: 480, BitrateK: 1500, SrcHeight: 1080, Container: "matroska", Subtitles: []string{"ass", "ass"}}

	whole := strings.Join(d.Args(base), " ")
	for _, want := range []string{"-map 0:s?", "-map 0:t?", "-c:t copy"} {
		if !strings.Contains(whole, want) {
			t.Errorf("a player that did not ask still gets the fonts: %q missing from %s", want, whole)
		}
	}

	apart := base
	apart.FontsApart = true
	got := strings.Join(d.Args(apart), " ")
	for _, bad := range []string{"0:t", "-c:t"} {
		if strings.Contains(got, bad) {
			t.Errorf("fonts apart: the conversion must carry no attachments, found %q in %s", bad, got)
		}
	}
	// Everything else as before: every sound and subtitle track, the chapters, the clock.
	for _, want := range []string{"-copyts -start_at_zero -i /m/a.mkv", "-map 0:V:0 -map 0:a? -map 0:s?", "-map_chapters 0", "-c:s:0 copy -c:s:1 copy", "-f matroska pipe:1"} {
		if !strings.Contains(got, want) {
			t.Errorf("fonts apart: %q missing from %s", want, got)
		}
	}
	if without := strings.Replace(strings.Replace(whole, " -map 0:t?", "", 1), " -c:t copy", "", 1); without != got {
		t.Errorf("fonts apart changes nothing but the attachments:\n%s\n%s", without, got)
	}

	web := base
	web.Web, web.FontsApart = true, true
	if w := strings.Join(d.Args(web), " "); strings.Contains(w, "0:t") || strings.Contains(w, "-c:t") || !strings.Contains(w, "-sn") {
		t.Errorf("a web stream carries no fonts and no subtitles, asked or not: %s", w)
	}
}
