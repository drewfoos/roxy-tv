package library

import (
	"path/filepath"
	"strings"
	"testing"
)

// A subtitle file's name beside a video (it comes with a download, or from a subtitle
// site) is read whatever it holds: no panic; a name taken as the video's sidecar is read
// the same way when its tracks are made, in the case it is written in (sidecarFiles
// compares lower case, sidecarSubtitles cuts the name as written: a name one takes and the
// other cannot read was listed at every scan and never stored, and re-ingested its video
// each time); and a language read is a three-letter code.
func FuzzSidecarName(f *testing.F) {
	for _, s := range [][2]string{
		{"Film (2006)", "Film (2006).en.srt"}, {"Film (2006)", "Film (2006)-fr.srt"}, {"Film (2006)", "Film (2006) es.ass"},
		{"Film", "Film_pt_BR.srt"}, {"Film", "Film - English.forced.srt"}, {"Film", "Film.Portuguese (Brazil).srt"},
		{"Show - 1", "Show - 10.en.srt"}, {"Show - 1", "Show - 1 - Part 2.en.srt"}, {"Film", "Film.[Group].eng.sdh.default.srt"},
		{"Kelvin K", "kelvin k.en.srt"}, {"Film", "Film.en.impaired.srt"}, {"Film", "Film.xx.srt"}, {"Film", "Film-de-forced.ass"},
	} {
		f.Add(s[0], s[1])
	}
	f.Fuzz(func(t *testing.T, stem, name string) {
		if strings.ContainsAny(stem+name, "/\\\x00") {
			return // not one name
		}
		lstem, lname := strings.ToLower(stem), strings.ToLower(name)
		if !sidecarOf(lstem, lname) {
			return
		}
		cut := foldPrefixLen(name, stem)
		if cut < 0 {
			return // the case of the two names folds apart: not taken (sidecarSubtitles passes it over)
		}
		rest := strings.TrimSuffix(name[cut:], filepath.Ext(name))
		tokens, ok := sidecarTokens(rest)
		if !ok {
			t.Fatalf("%q taken as a sidecar of %q in lower case, but its tags %q are not read as written", name, stem, rest)
		}
		tags := parseSidecarTags(tokens)
		if tags.language != "" && len(tags.language) != 3 {
			t.Fatalf("%q: language %q", name, tags.language)
		}
	})
}
