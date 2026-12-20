package library

import (
	"context"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/langdetect"
	"github.com/roxy-media/roxy/server/internal/model"
)

// writeFiles makes each file (and its folders) under dir, empty.
func writeFiles(t *testing.T, dir string, names ...string) {
	t.Helper()
	for _, n := range names {
		p := filepath.Join(dir, n)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte("x"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

// sidecarNames is what sidecarFiles finds for video, as paths below dir, sorted.
func sidecarNames(t *testing.T, root, video string) []string {
	t.Helper()
	entries, err := os.ReadDir(filepath.Dir(video))
	if err != nil {
		t.Fatal(err)
	}
	files, err := sidecarFiles(video, root, entries)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, p := range files {
		rel, _ := filepath.Rel(filepath.Dir(video), p)
		got = append(got, filepath.ToSlash(rel))
	}
	sort.Strings(got)
	return got
}

// Kodi's other sidecar forms: the video's name, then "-", " " or "_", then languages and
// flags only ("Film-fr.srt", "Film es.srt", "Film_it.srt"). They were never found: the
// video's name had to be followed by a dot. Any other words after such a separator are
// another video's name ("Film - Part 2"), never a sidecar; and overlapping names still go
// to the longest video they fit ("Show - 1" against "Show - 1 - fr" and "Show - 10").
func TestKodiSidecarForms(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "Film (2006)")
	writeFiles(t, dir,
		"Film (2006).mkv",
		"Film (2006)-fr.srt", "Film (2006) es.srt", "Film (2006)_it.srt",
		"Film (2006) - English.forced.srt", "Film (2006)-pt_BR.srt", "Film (2006)-de-forced.ass",
		"Film (2006).en.srt", // the usual form, as it was
		// Not sidecars of the film: a word that is no language or flag after the separator.
		"Film (2006) - Part 2.en.srt", "Film (2006)-trailer.srt", "Film (2006) Commentary.srt", "Film (2006)-.srt",
	)
	want := []string{"Film (2006) - English.forced.srt", "Film (2006) es.srt", "Film (2006)-de-forced.ass", "Film (2006)-fr.srt",
		"Film (2006)-pt_BR.srt", "Film (2006).en.srt", "Film (2006)_it.srt"}
	if got := sidecarNames(t, root, filepath.Join(dir, "Film (2006).mkv")); strings.Join(got, "|") != strings.Join(want, "|") {
		t.Errorf("film's sidecars:\n got  %q\n want %q", got, want)
	}
	streams, err := sidecarSubtitles(filepath.Join(dir, "Film (2006).mkv"), root, sidecarBase)
	if err != nil {
		t.Fatal(err)
	}
	type track struct {
		lang, title string
		forced      bool
	}
	byName := map[string]track{}
	for _, st := range streams {
		byName[filepath.Base(st.ExternalPath)] = track{st.Language, st.Title, st.IsForced}
	}
	for name, w := range map[string]track{
		"Film (2006)-fr.srt":               {"fra", "", false},
		"Film (2006) es.srt":               {"spa", "", false},
		"Film (2006)_it.srt":               {"ita", "", false},
		"Film (2006) - English.forced.srt": {"eng", "", true},
		"Film (2006)-pt_BR.srt":            {"por", "pt_BR", false},
		"Film (2006)-de-forced.ass":        {"deu", "", true},
		"Film (2006).en.srt":               {"eng", "", false},
	} {
		if got := byName[name]; got != w {
			t.Errorf("%s: %+v, want %+v", name, got, w)
		}
	}

	show := filepath.Join(root, "Show")
	writeFiles(t, show, "Show - 1.mkv", "Show - 1 - fr.srt", "Show - 1-en.srt", "Show - 10.mkv", "Show - 10-fr.srt", "Show - 10.en.srt")
	// A video whose name ends in a language has what is named after it, as the longest name.
	other := filepath.Join(root, "Show 2")
	writeFiles(t, other, "Show - 1.mkv", "Show - 1-de.srt", "Show - 1 - fr.mkv", "Show - 1 - fr.srt", "Show - 1 - fr.en.srt")
	for video, w := range map[string][]string{
		"Show/Show - 1.mkv":        {"Show - 1 - fr.srt", "Show - 1-en.srt"},
		"Show/Show - 10.mkv":       {"Show - 10-fr.srt", "Show - 10.en.srt"},
		"Show 2/Show - 1.mkv":      {"Show - 1-de.srt"},
		"Show 2/Show - 1 - fr.mkv": {"Show - 1 - fr.en.srt", "Show - 1 - fr.srt"},
	} {
		if got := sidecarNames(t, root, filepath.Join(root, video)); strings.Join(got, "|") != strings.Join(w, "|") {
			t.Errorf("%s:\n got  %q\n want %q", video, got, w)
		}
	}
}

// Subtitles in a "Subs" or "Subtitles" folder beside the video (Kodi's six names, any case;
// Plex reads the first two) are its sidecars, named after it as they are beside it. A
// season's one folder gives each episode its own files. Only one level down; a link out of
// the library is refused there too, and a subtitles folder that is itself a link is not
// followed. The folders are no media of their own. They used to be skipped as "Subtitles
// folder" and nothing in them was read.
func TestSidecarsInASubsFolder(t *testing.T) {
	root := t.TempDir()
	for _, folder := range []string{"Subs", "SUBTITLES", "sub", "Subtitle", "VobSub", "vobsubs"} {
		dir := filepath.Join(root, "Film "+folder+" (2006)")
		film := "Film " + folder + " (2006)"
		writeFiles(t, dir, film+".mkv", film+".en.srt", folder+"/"+film+".nl.srt", folder+"/"+film+"-fr.srt",
			folder+"/deeper/"+film+".de.srt", folder+"/Another (2001).en.srt")
		want := []string{film + ".en.srt", folder + "/" + film + "-fr.srt", folder + "/" + film + ".nl.srt"}
		if got := sidecarNames(t, root, filepath.Join(dir, film+".mkv")); strings.Join(got, "|") != strings.Join(want, "|") {
			t.Errorf("%s:\n got  %q\n want %q", folder, got, want)
		}
		// No media of their own: skipped by the scan, watched for subtitles. But "Sub", which
		// may hold a show's subtitled videos beside its "Dub": scanned as before.
		skipped := subtitlesFolder
		if folder == "sub" {
			skipped = ""
		}
		if r := SkipDirReasonUnder(root, filepath.Join(dir, folder)); r != skipped {
			t.Errorf("%s inside a film's folder: skipped as %q, want %q", folder, r, skipped)
		}
		if IsSubtitlesFolder(root, filepath.Join(dir, folder)) != (skipped != "") || IsSubtitlesFolder(root, filepath.Join(dir, folder, "deeper")) {
			t.Errorf("%s: IsSubtitlesFolder is wrong", folder)
		}
	}
	// At a library's root a folder so named is a title, as before.
	if r := SkipDirReasonUnder(root, filepath.Join(root, "Subtitles")); r != "" {
		t.Errorf("a library's own Subtitles folder is skipped: %q", r)
	}

	// Plex's season layout: one Subs folder for all the episodes, each file to its own.
	season := filepath.Join(root, "Show (2006)", "Season 02")
	writeFiles(t, season, "Show - s02e03.mkv", "Show - s02e13.mkv", "Show - s02e03.5.mkv",
		"Subs/Show - s02e03.en.forced.smi", "Subs/Show - s02e13.en.srt", "Subs/Show - s02e03.5.de.srt")
	for video, w := range map[string][]string{
		"Show - s02e03.mkv":   {"Subs/Show - s02e03.en.forced.smi"},
		"Show - s02e13.mkv":   {"Subs/Show - s02e13.en.srt"},
		"Show - s02e03.5.mkv": {"Subs/Show - s02e03.5.de.srt"},
	} {
		if got := sidecarNames(t, root, filepath.Join(season, video)); strings.Join(got, "|") != strings.Join(w, "|") {
			t.Errorf("%s:\n got  %q\n want %q", video, got, w)
		}
	}
	streams, err := sidecarSubtitles(filepath.Join(season, "Show - s02e03.mkv"), root, sidecarBase)
	if err != nil || len(streams) != 1 {
		t.Fatalf("streams %+v, %v", streams, err)
	}
	if st := streams[0]; st.ExternalPath != filepath.Join(season, "Subs", "Show - s02e03.en.forced.smi") || st.Language != "eng" || !st.IsForced || st.Codec != "sami" || st.Index != sidecarBase {
		t.Errorf("the Subs folder's track: %+v", st)
	}

	// Links: a sidecar in a Subs folder pointing out of the library is refused; a Subs
	// folder that is a link (here to another film's) is not followed.
	outside := t.TempDir()
	writeFiles(t, outside, "secret.srt")
	linked := filepath.Join(root, "Linked (2007)")
	writeFiles(t, linked, "Linked (2007).mkv", "Subs/Linked (2007).en.srt")
	if err := os.Symlink(filepath.Join(outside, "secret.srt"), filepath.Join(linked, "Subs", "Linked (2007).de.srt")); err != nil {
		t.Skipf("no links here: %v", err)
	}
	if got := sidecarNames(t, root, filepath.Join(linked, "Linked (2007).mkv")); strings.Join(got, "|") != "Subs/Linked (2007).en.srt" {
		t.Errorf("a link out of the library was taken: %q", got)
	}
	other := filepath.Join(root, "Other (2008)")
	writeFiles(t, other, "Other (2008).mkv", "real/Other (2008).en.srt")
	if err := os.Symlink(filepath.Join(other, "real"), filepath.Join(other, "Subtitles")); err != nil {
		t.Fatal(err)
	}
	if got := sidecarNames(t, root, filepath.Join(other, "Other (2008).mkv")); len(got) != 0 {
		t.Errorf("a Subtitles folder that is a link was followed: %q", got)
	}
}

// A subtitle put into a video's Subs folder later is noticed by a plain scan (the video is
// ingested again), as one put beside it is: the scan's check of a video's sidecars reads
// the folder too.
func TestASubtitleAddedToSubsFolderIsNoticed(t *testing.T) {
	ctx := context.Background()
	l, _, lib, paths := recordedLibrary(t)
	video := paths[0] // A/one.mkv
	if err := os.MkdirAll(filepath.Join(filepath.Dir(video), "Subs"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatalf("unchanged library: %v", err)
	}
	writeFiles(t, filepath.Dir(video), "Subs/one.en.srt")
	if !reingested(t, l.Scan(ctx, lib), video) {
		t.Fatal("a subtitle added to the Subs folder was not noticed")
	}
}

// The watcher watches a title's subtitles folder (the scan skips it as media): a subtitle
// copied into it later starts a scan, which takes it in. One already there when the watch
// began, and one made while it runs. Skipped as media, it was not watched, and a subtitle
// put in it waited for the next full scan (12 hours).
func TestWatchSeesASubtitleInASubsFolder(t *testing.T) {
	old := watchQuiet
	watchQuiet = 200 * time.Millisecond
	t.Cleanup(func() { watchQuiet = old })
	ctx := context.Background()
	l, _, lib, root, _ := moveFixture(t, model.KindMovies)
	first := filepath.Join(root, "Old (2000)", "Old (2000).mkv")
	second := filepath.Join(root, "Later (2001)", "Later (2001).mkv")
	writeSized(t, first, 50)
	writeSized(t, second, 60)
	if err := os.MkdirAll(filepath.Join(root, "Old (2000)", "Subs"), 0o755); err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	ingests := map[string]int{}
	own := l.ingestOne
	l.ingestOne = func(ctx context.Context, lib model.Library, path string) error {
		mu.Lock()
		ingests[path]++
		mu.Unlock()
		return own(ctx, lib, path)
	}
	count := func(p string) int { mu.Lock(); defer mu.Unlock(); return ingests[p] }
	if err := l.Scan(ctx, lib); err != nil {
		t.Fatal(err)
	}
	runWatch(t, l)
	time.Sleep(300 * time.Millisecond) // watches in place
	waitIngest := func(video string, before int) {
		t.Helper()
		for deadline := time.Now().Add(5 * time.Second); time.Now().Before(deadline); time.Sleep(50 * time.Millisecond) {
			if count(video) > before {
				return
			}
		}
		t.Fatalf("%s was not ingested again after a subtitle came into its Subs folder", filepath.Base(video))
	}

	before := count(first)
	writeFiles(t, filepath.Join(root, "Old (2000)"), "Subs/Old (2000).en.srt")
	waitIngest(first, before)

	// A Subs folder made while the watch runs: its own change is a scan; then, once that is
	// over, a subtitle written into it.
	if err := os.MkdirAll(filepath.Join(root, "Later (2001)", "Subtitles"), 0o755); err != nil {
		t.Fatal(err)
	}
	time.Sleep(time.Second)
	before = count(second)
	writeFiles(t, filepath.Join(root, "Later (2001)"), "Subtitles/Later (2001).de.srt")
	waitIngest(second, before)
}

// Kodi's "impaired" is a flag for the hard of hearing, as "sdh", "cc" and "hi" are: a track
// so named was recorded with the title "impaired" and no flag, and was turned on before
// the plain track of the same language. Bazarr's own codes ("pb", "zt", "ea") and names
// with their region in brackets ("Portuguese (Brazil)") are their language, and a country's
// code written for its language ("jp", "cz") too. A word in a language's place that no table
// reads is ANOTHER language ("mis"), never "none": an untagged track may be turned on for a
// viewer of any language, so a Czech ".cz.srt" was turned on for an English one.
func TestSidecarNamesOtherServersWrite(t *testing.T) {
	cases := []struct {
		rest        string
		lang, title string
		forced, hi  bool
	}{
		{".en.impaired", "eng", "", false, true},
		{".impaired.en", "eng", "", false, true},
		{".English.Impaired.forced", "eng", "", true, true},
		{".eng.original", "eng", "original", false, false}, // no field for it: the word stays the title
		{".pb", "por", "pb", false, false},
		{".pb.hi", "por", "pb", false, true},
		{".zt", "zho", "zt", false, false},
		{".zht", "zho", "zht", false, false},
		{".ea", "spa", "ea", false, false},
		{".Brazilian", "por", "Brazilian", false, false},
		{".Portuguese (Brazil)", "por", "Portuguese (Brazil)", false, false},
		{".Chinese (Traditional).forced", "zho", "Chinese (Traditional)", true, false},
		{".Español (Latinoamérica)", "spa", "Español (Latinoamérica)", false, false},
		{".pt_BR", "por", "pt_BR", false, false},
		{".jp", "jpn", "", false, false},
		{".cz", "ces", "", false, false},
		{".gr", "ell", "", false, false},
		{".dk.sdh", "dan", "", false, true},
		{".xx", otherLanguage, "xx", false, false},
		{".QQ.forced", otherLanguage, "QQ", true, false},
		{".Signs & Songs.zz", otherLanguage, "Signs & Songs zz", false, false},
		// Not a language's word: as before, a title of no known language.
		{".Commentary", "", "Commentary", false, false},
		{".v2", "", "v2", false, false},
		{".Director's Cut (2019)", "", "Director's Cut (2019)", false, false}, // its bracket kept
		{".WEB.English", "eng", "WEB", false, false},                          // a language elsewhere wins
		{".[Group].eng", "eng", "Group", false, false},
		{".cc", "", "", false, true},
		{"", "", "", false, false},
	}
	for _, c := range cases {
		got := parseSidecarTags(strings.Split(strings.Trim(c.rest, "."), "."))
		if got.language != c.lang || got.title != c.title || got.forced != c.forced || got.hi != c.hi {
			t.Errorf("%q: got %+v, want %s %q forced=%v hi=%v", c.rest, got, c.lang, c.title, c.forced, c.hi)
		}
	}
	// Its text still decides when the detector can tell: a ".xx.srt" of English lines is
	// English (the detected language comes first everywhere).
	english := "1\n00:00:01,000 --> 00:00:03,000\nWhere are you going with that, and why would you take it there?\n\n" +
		"2\n00:00:04,000 --> 00:00:06,000\nI think we should talk about this before anybody else gets hurt.\n"
	if r := langdetect.DetectTagged(otherLanguage, english); r.Lang != "eng" {
		t.Errorf("an %q track's English text is detected as %q", otherLanguage, r.Lang)
	}
}
