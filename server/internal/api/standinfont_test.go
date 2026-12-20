package api

import (
	"encoding/json"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"reflect"
	"regexp"
	"strings"
	"testing"
)

// A subtitle that names a font its file does not carry (Times New Roman, Tahoma, Calibri...)
// was drawn on the web in the renderer's one font, Liberation Sans: a serif came out a
// sans 9% wider, Tahoma 8% wider. The server lists the fonts it stands in with, each with
// the families it is for and the faces it has here, and sends each face.
func TestSubtitleStandIns(t *testing.T) {
	dir := t.TempDir()
	put := func(name, body string) string {
		p := filepath.Join(dir, name)
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
		return p
	}
	sansRegular := put("sans.ttf", "\x00\x01\x00\x00 sans regular")
	sansBold := put("sans-bold.ttf", "\x00\x01\x00\x00 sans bold")
	serifRegular := put("serif.otf", "OTTO serif regular")
	notFont := put("not-a-font.ttf", "<html>")
	old := standIns
	t.Cleanup(func() { standIns = old })
	standIns = []standInFamily{
		{"Liberation Sans", []string{"arial", "sans-serif"}, map[string][]string{
			"regular": {filepath.Join(dir, "missing.ttf"), sansRegular}, "bold": {sansBold},
			"italic": {notFont}, "boldItalic": {dir},
		}},
		{"Liberation Serif", []string{"times new roman"}, map[string][]string{"regular": {serifRegular}}},
		{"Carlito", []string{"calibri"}, map[string][]string{"regular": {notFont}, "bold": {sansBold}}}, // no regular here: left out
	}
	s := &Server{}
	rec := get(http.HandlerFunc(s.subtitleStandIns), "/v1/subtitles/stand-ins")
	if rec.Code != 200 {
		t.Fatalf("%d %s", rec.Code, rec.Body.String())
	}
	var got struct {
		Generic  string          `json:"generic"`
		StandIns []standInAnswer `json:"standIns"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	want := []standInAnswer{
		{"Liberation Sans", []string{"arial", "sans-serif"}, []string{"regular", "bold"}},
		{"Liberation Serif", []string{"times new roman"}, []string{"regular"}},
	}
	if got.Generic != "Liberation Sans" || !reflect.DeepEqual(got.StandIns, want) {
		t.Errorf("got %+v", got)
	}

	font := func(q string) (int, string, http.Header) {
		rec := get(http.HandlerFunc(s.subtitleStandInFont), "/v1/subtitles/stand-in-font"+q)
		return rec.Code, rec.Body.String(), rec.Header()
	}
	if code, body, h := font("?family=Liberation%20Sans&face=bold"); code != 200 || body != "\x00\x01\x00\x00 sans bold" ||
		h.Get("X-Roxy-Font-Family") != "Liberation Sans" || h.Get("Content-Type") != "font/ttf" || h.Get("X-Content-Type-Options") != "nosniff" {
		t.Errorf("bold: %d %q %v", code, body, h)
	}
	if code, body, _ := font("?family=Liberation%20Sans"); code != 200 || body != "\x00\x01\x00\x00 sans regular" {
		t.Errorf("no face is the regular one: %d %q", code, body)
	}
	if code, _, h := font("?family=Liberation%20Serif&face=regular"); code != 200 || h.Get("Content-Type") != "font/otf" {
		t.Errorf("serif: %d %v", code, h)
	}
	for q, wantCode := range map[string]int{
		"?family=Liberation%20Sans&face=italic":     404, // not a font
		"?family=Liberation%20Sans&face=boldItalic": 404, // a folder
		"?family=Liberation%20Serif&face=bold":      404, // not in its table
		"?family=Liberation%20Sans&face=heavy":      400,
		"?family=Comic%20Sans%20MS":                 400,
		"?family=..%2Fetc%2Fpasswd":                 400,
		"":                                          400,
	} {
		if code, body, _ := font(q); code != wantCode {
			t.Errorf("%q: %d %q, want %d", q, code, body, wantCode)
		}
	}

	// A server without the generic one says none.
	standIns = standIns[1:2]
	rec = get(http.HandlerFunc(s.subtitleStandIns), "/v1/subtitles/stand-ins")
	if strings.Contains(rec.Body.String(), "generic") {
		t.Errorf("no generic stand-in here: %s", rec.Body.String())
	}
}

// repoFile reads a file of the repository outside server/. Where only the server's folder
// is here (the ffmpeg tests' container mounts no more) the test is skipped: the whole
// checkout, CI's and the deploy's own go test, reads the file.
func repoFile(t *testing.T, name string) []byte {
	t.Helper()
	b, err := os.ReadFile(filepath.Join("..", "..", "..", filepath.FromSlash(name)))
	if os.IsNotExist(err) {
		if _, serr := os.Stat("../../../apps"); os.IsNotExist(serr) {
			t.Skip("the repository's " + name + " is not here, only server/")
		}
	}
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// Every face of the table is where the image puts it: a package it installs, or a file it
// fetches itself. A stand-in the image lacks is left out of the list, and the web draws in
// its one font again, without a word.
func TestTheImageInstallsTheStandIns(t *testing.T) {
	dockerfile := repoFile(t, "deploy/Dockerfile")
	owner := map[string]string{
		"/usr/share/fonts/truetype/liberation2/":     "fonts-liberation2",
		"/usr/share/fonts/truetype/crosextra/":       "fonts-crosextra-carlito",
		"/usr/share/fonts/truetype/dejavu/":          "fonts-dejavu-core",
		"/usr/share/wine/fonts/":                     "fonts-wine",
		"/usr/share/fonts/truetype/roboto/unhinted/": "fonts-roboto-unhinted",
	}
	// The packages the image installs: the words of its lines that are not comments.
	installs := map[string]bool{}
	for _, line := range strings.Split(string(dockerfile), "\n") {
		if !strings.HasPrefix(strings.TrimSpace(line), "#") {
			for _, word := range strings.Fields(line) {
				installs[word] = true
			}
		}
	}
	fetched := fetchedFonts(t, string(dockerfile))
	generic := false
	for _, st := range standIns {
		generic = generic || st.family == standInGeneric
		if len(st.faces["regular"]) == 0 {
			t.Errorf("%s has no regular face: the list would leave it out", st.family)
		}
		for _, face := range standInFaces {
			paths, ok := st.faces[face]
			if !ok {
				continue
			}
			first := paths[0]
			if _, ok := fetched[first]; ok {
				continue
			}
			pkg := ""
			for prefix, p := range owner {
				if strings.HasPrefix(first, prefix) {
					pkg = p
				}
			}
			if pkg == "" {
				t.Errorf("%s %s: %s is no package's the image installs, nor a file it fetches", st.family, face, first)
			} else if !installs[pkg] {
				t.Errorf("%s %s: the image does not install %s", st.family, face, pkg)
			}
		}
	}
	if !generic {
		t.Errorf("the table has no %s, the stand-in for every family it does not name", standInGeneric)
	}
}

// fetchedFonts: the files the Dockerfile's fonts stage fetches (ADD --checksum=sha256:<sum>
// <address> <folder>/), by where they are in the image (the stage's folder is copied into
// it: COPY --from=fonts <folder>/ <where>/), each with its sha256 and address.
func fetchedFonts(t *testing.T, dockerfile string) map[string][2]string {
	t.Helper()
	inStage := map[string][2]string{}
	made := map[string]bool{} // the folders WORKDIR made in the stage
	stage, from, to := "", "", ""
	text := strings.ReplaceAll(dockerfile, "\\\n", " ")
	for _, line := range strings.Split(text, "\n") {
		f := strings.Fields(line)
		if len(f) == 0 || strings.HasPrefix(f[0], "#") {
			continue
		}
		switch strings.ToUpper(f[0]) {
		case "FROM":
			stage = ""
			if len(f) == 4 && strings.EqualFold(f[2], "AS") {
				stage = f[3]
			}
		case "WORKDIR":
			if stage == "fonts" && len(f) == 2 {
				for d := path.Clean(f[1]); d != "/"; d = path.Dir(d) {
					made[d+"/"] = true
				}
			}
		case "ADD":
			if stage != "fonts" {
				continue
			}
			sum, args := "", []string{}
			for _, a := range f[1:] {
				if v, ok := strings.CutPrefix(a, "--checksum=sha256:"); ok {
					sum = v
				} else if !strings.HasPrefix(a, "--") {
					args = append(args, a)
				}
			}
			if len(args) != 2 || !strings.HasSuffix(args[1], "/") {
				t.Errorf("Dockerfile: %q: the fonts stage fetches one address into a folder", line)
				continue
			}
			if sum == "" {
				t.Errorf("Dockerfile: %q: fetched without its sha256", line)
			}
			// ADD gives a folder it makes the files' mode: 644, a folder the server's user
			// cannot open (the first build of this stage had /usr itself at 644).
			if !made[args[1]] {
				t.Errorf("Dockerfile: %q: %s is not made by a WORKDIR first, so ADD would make it with the files' mode", line, args[1])
			}
			inStage[args[1]+path.Base(args[0])] = [2]string{sum, args[0]}
		case "COPY":
			if len(f) == 4 && f[1] == "--from=fonts" {
				from, to = f[2], f[3]
			}
		}
	}
	if len(inStage) > 0 && (from == "" || !strings.HasSuffix(from, "/") || !strings.HasPrefix(to, "/usr/share/fonts/")) {
		t.Errorf("Dockerfile: the fonts stage is not copied into the image's fonts as one folder (COPY --from=fonts <folder>/ /usr/share/fonts/…/): %q %q", from, to)
		return nil
	}
	out := map[string][2]string{}
	for p, v := range inStage {
		if rest, ok := strings.CutPrefix(p, from); ok {
			out[to+rest] = v
		} else {
			t.Errorf("Dockerfile: %s is fetched outside the folder the image copies (%s)", p, from)
		}
	}
	return out
}

// The fonts the image fetches are the app's own, byte for byte: the same file at an address
// that cannot change (a commit), checked against the sha256 the app's list of bundled fonts
// begins (apps/android/FONTS.md). Debian's Lato, Cabin and Open Sans are other versions,
// drawn 6-21% wider: a line would not be the width it is in the app.
func TestTheImageFetchesTheAppsOwnFonts(t *testing.T) {
	dockerfile := repoFile(t, "deploy/Dockerfile")
	list := repoFile(t, "apps/android/FONTS.md")
	fetched := fetchedFonts(t, string(dockerfile))
	commit := regexp.MustCompile(`^https://raw\.githubusercontent\.com/[^/]+/[^/]+/[0-9a-f]{40}/`)
	fonts := 0
	for where, got := range fetched {
		sum, address := got[0], got[1]
		if !regexp.MustCompile(`^[0-9a-f]{64}$`).MatchString(sum) {
			t.Errorf("%s: %q is not a sha256", where, sum)
		}
		if !commit.MatchString(address) {
			t.Errorf("%s: %s is not an address of one commit", where, address)
		}
		if !strings.HasSuffix(where, ".ttf") {
			continue // a licence
		}
		fonts++
		row := regexp.MustCompile("(?m)^\\| [^|]+ \\| " + regexp.QuoteMeta(path.Base(where)) + " \\| [0-9]+ \\| `([0-9a-f]{16})").FindStringSubmatch(string(list))
		if row == nil {
			t.Errorf("%s: the app does not bundle %s (apps/android/FONTS.md)", where, path.Base(where))
		} else if !strings.HasPrefix(sum, row[1]) {
			t.Errorf("%s: sha256 %s is not the app's %s…", where, sum, row[1])
		}
	}
	// Every face of the table that the image fetches is fetched.
	for _, st := range standIns {
		for face, paths := range st.faces {
			if strings.HasPrefix(paths[0], appFonts) {
				if _, ok := fetched[paths[0]]; !ok {
					t.Errorf("%s %s: the image does not fetch %s", st.family, face, paths[0])
				}
			}
		}
	}
	if fonts == 0 {
		t.Error("the Dockerfile fetches no font this test can see: the rule went blind")
	}
}
