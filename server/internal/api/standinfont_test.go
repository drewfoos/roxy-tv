package api

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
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

// Every family's regular face is where the image's packages put it, and the image installs
// them: a stand-in the image lacks is left out of the list, and the web draws in its one
// font again, without a word.
func TestTheImageInstallsTheStandIns(t *testing.T) {
	dockerfile, err := os.ReadFile("../../../deploy/Dockerfile")
	if os.IsNotExist(err) {
		// Only the server's folder is here (the ffmpeg tests' container mounts no more):
		// the whole checkout, CI's and the deploy's own go test, reads the file.
		if _, serr := os.Stat("../../../apps"); os.IsNotExist(serr) {
			t.Skip("the repository's deploy/ is not here, only server/")
		}
	}
	if err != nil {
		t.Fatal(err)
	}
	owner := map[string]string{
		"/usr/share/fonts/truetype/liberation2/": "fonts-liberation2",
		"/usr/share/fonts/truetype/crosextra/":   "fonts-crosextra-carlito",
		"/usr/share/fonts/truetype/dejavu/":      "fonts-dejavu-core",
		"/usr/share/wine/fonts/":                 "fonts-wine",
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
	generic := false
	for _, st := range standIns {
		generic = generic || st.family == standInGeneric
		for _, face := range []string{"regular", "bold"} {
			first := st.faces[face][0]
			pkg := ""
			for prefix, p := range owner {
				if strings.HasPrefix(first, prefix) {
					pkg = p
				}
			}
			if pkg == "" {
				t.Errorf("%s %s: %s is no package's the image installs", st.family, face, first)
			} else if !installs[pkg] {
				t.Errorf("%s %s: the image does not install %s", st.family, face, pkg)
			}
		}
	}
	if !generic {
		t.Errorf("the table has no %s, the stand-in for every family it does not name", standInGeneric)
	}
}
