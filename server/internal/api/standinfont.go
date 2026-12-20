package api

import (
	"net/http"
	"os"
)

// A styled subtitle names its fonts (Arial, Times New Roman, Tahoma...), and a file often
// does not carry them. Each player then stands in another: the app through its fontconfig
// aliases (the same table as this one: keep them alike), the web through these. The web's
// renderer (libass in the browser) has only the fonts it is handed, so everything a file
// did not carry fell to its one font, Liberation Sans: Times New Roman came out a sans 9%
// wider, Tahoma 8% wider, and a bold line in a synthetic bold.
//
// The stand-ins are the fonts made with the same widths as the ones they stand in for,
// measured as libass sizes a font (by its whole cell, win ascent + descent) over real
// tracks of the library against the Windows originals other files carry (2026-12-20):
//   - Liberation Sans (Arial's widths): Arial, Helvetica, sans-serif 0.0%; Trebuchet MS
//     +2.3% (no font has its widths: Fira Sans was -2.6%, but Debian has none to serve).
//     It is also what any family not here becomes;
//   - Liberation Serif (Times New Roman's): Times New Roman 0.0%, Cambria +1.1% (Caladea,
//     made with Cambria's widths per em, is -13.4% per cell), Georgia -0.1%;
//   - Liberation Mono (Courier New's): 0.0%; Carlito (Calibri's): 0.0%;
//   - DejaVu Sans: Verdana +1.5% (bold +3.1%);
//   - Wine's Tahoma (made with Tahoma's widths; LGPL 2.1): Tahoma -0.1%, bold 0.0%
//     (Liberation Sans was +9.1%, DejaVu Sans +19.5%).
//
// The server's image installs them (fonts-liberation2, fonts-crosextra-carlito,
// fonts-dejavu-core, fonts-wine; no font is kept in the repository). Paths of other
// systems follow Debian's, for a server run outside the image.
//
// Then the families the app has fonts of its own for, given to the web as themselves, so a
// line is the same font on both (2026-12-20: 13 tracks were drawn in Roboto, Lato, Cabin or
// Open Sans in the app and in Liberation Sans on the web):
//   - Roboto, the phone's and the TV's own (Android finds it by family and by each weight's
//     full name: "Roboto Medium"): Debian's fonts-roboto-unhinted (2.138) has the widths of
//     Android's (3.005, the variable one of Android 12 on) on every face it has, within 0.1%
//     per cell. Its other weights are families of their own in Debian's files ("Roboto
//     Medium"), with the upright face only: Android finds "Roboto Medium" by its full name,
//     one face, and slants it for an italic line, as libass does here with one face;
//   - Lato, Cabin and Open Sans, the files the app bundles (apps/android/FONTS.md), fetched
//     by the image by commit and checked against the app's sha256: Debian's are other
//     versions that libass draws 18% (Lato: another cell), 21% (Cabin 1.005) and 6% (Open
//     Sans 1.10) wider. Only the faces the app has (no Cabin italic: both sides slant the
//     regular).
type standInFamily struct {
	family string              // the family name inside its files
	stands []string            // the families it stands in for, in lower case
	faces  map[string][]string // regular, bold, italic, boldItalic: where systems keep it
}

// standInGeneric stands in for every family a file does not carry and the table does not name.
const standInGeneric = "Liberation Sans"

// standInFaces are the faces a stand-in may have, as the web asks for them.
var standInFaces = []string{"regular", "bold", "italic", "boldItalic"}

// liberation: a Liberation family's faces, by its file name (LiberationSans) and Fedora's
// folder for it (sans).
func liberation(name, fedora string) map[string][]string {
	at := func(file string) []string {
		return []string{
			"/usr/share/fonts/truetype/liberation2/" + file, // Debian, Ubuntu (fonts-liberation2)
			"/usr/share/fonts/truetype/liberation/" + file,  // Debian's older fonts-liberation
			"/usr/share/fonts/liberation/" + file,           // Arch
			"/usr/share/fonts/liberation-" + fedora + "/" + file,
		}
	}
	return map[string][]string{
		"regular":    at(name + "-Regular.ttf"),
		"bold":       at(name + "-Bold.ttf"),
		"italic":     at(name + "-Italic.ttf"),
		"boldItalic": at(name + "-BoldItalic.ttf"),
	}
}

// A variable so tests can point it elsewhere.
var standIns = []standInFamily{
	{"Liberation Sans", []string{"arial", "helvetica", "arial unicode ms", "sans-serif", "trebuchet ms"}, liberation("LiberationSans", "sans")},
	{"Liberation Serif", []string{"times new roman", "times", "serif", "georgia", "cambria"}, liberation("LiberationSerif", "serif")},
	{"Liberation Mono", []string{"courier new", "courier", "monospace"}, liberation("LiberationMono", "mono")},
	{"Carlito", []string{"calibri"}, map[string][]string{
		"regular":    {"/usr/share/fonts/truetype/crosextra/Carlito-Regular.ttf", "/usr/share/fonts/google-carlito-fonts/Carlito-Regular.ttf", "/usr/share/fonts/TTF/Carlito-Regular.ttf"},
		"bold":       {"/usr/share/fonts/truetype/crosextra/Carlito-Bold.ttf", "/usr/share/fonts/google-carlito-fonts/Carlito-Bold.ttf", "/usr/share/fonts/TTF/Carlito-Bold.ttf"},
		"italic":     {"/usr/share/fonts/truetype/crosextra/Carlito-Italic.ttf", "/usr/share/fonts/google-carlito-fonts/Carlito-Italic.ttf", "/usr/share/fonts/TTF/Carlito-Italic.ttf"},
		"boldItalic": {"/usr/share/fonts/truetype/crosextra/Carlito-BoldItalic.ttf", "/usr/share/fonts/google-carlito-fonts/Carlito-BoldItalic.ttf", "/usr/share/fonts/TTF/Carlito-BoldItalic.ttf"},
	}},
	{"DejaVu Sans", []string{"verdana"}, map[string][]string{
		"regular":    {"/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans.ttf", "/usr/share/fonts/TTF/DejaVuSans.ttf"},
		"bold":       {"/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-Bold.ttf", "/usr/share/fonts/TTF/DejaVuSans-Bold.ttf"},
		"italic":     {"/usr/share/fonts/truetype/dejavu/DejaVuSans-Oblique.ttf", "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-Oblique.ttf", "/usr/share/fonts/TTF/DejaVuSans-Oblique.ttf"},
		"boldItalic": {"/usr/share/fonts/truetype/dejavu/DejaVuSans-BoldOblique.ttf", "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-BoldOblique.ttf", "/usr/share/fonts/TTF/DejaVuSans-BoldOblique.ttf"},
	}},
	{"Tahoma", []string{"tahoma"}, map[string][]string{
		"regular": {"/usr/share/wine/fonts/tahoma.ttf", "/usr/share/fonts/wine-tahoma-fonts/tahoma.ttf"},
		"bold":    {"/usr/share/wine/fonts/tahomabd.ttf", "/usr/share/fonts/wine-tahoma-fonts/tahomabd.ttf"},
	}},
	{"Roboto", []string{"roboto"}, map[string][]string{
		"regular":    {roboto + "Roboto-Regular.ttf"},
		"bold":       {roboto + "Roboto-Bold.ttf"},
		"italic":     {roboto + "Roboto-Italic.ttf"},
		"boldItalic": {roboto + "Roboto-BoldItalic.ttf"},
	}},
	{"Roboto Thin", []string{"roboto thin"}, map[string][]string{"regular": {roboto + "Roboto-Thin.ttf"}}},
	{"Roboto Light", []string{"roboto light"}, map[string][]string{"regular": {roboto + "Roboto-Light.ttf"}}},
	{"Roboto Medium", []string{"roboto medium"}, map[string][]string{"regular": {roboto + "Roboto-Medium.ttf"}}},
	{"Roboto Black", []string{"roboto black"}, map[string][]string{"regular": {roboto + "Roboto-Black.ttf"}}},
	{"Lato", []string{"lato"}, map[string][]string{
		"regular":    {appFonts + "lato/Lato-Regular.ttf"},
		"bold":       {appFonts + "lato/Lato-Bold.ttf"},
		"italic":     {appFonts + "lato/Lato-Italic.ttf"},
		"boldItalic": {appFonts + "lato/Lato-BoldItalic.ttf"},
	}},
	{"Cabin", []string{"cabin"}, map[string][]string{
		"regular": {appFonts + "cabin/Cabin-Regular.ttf"},
		"bold":    {appFonts + "cabin/Cabin-Bold.ttf"},
	}},
	{"Open Sans", []string{"open sans"}, map[string][]string{
		"regular":    {appFonts + "open-sans/OpenSans-Regular.ttf"},
		"bold":       {appFonts + "open-sans/OpenSans-Bold.ttf"},
		"italic":     {appFonts + "open-sans/OpenSans-Italic.ttf"},
		"boldItalic": {appFonts + "open-sans/OpenSans-BoldItalic.ttf"},
	}},
	{"Open Sans SemiBold", []string{"open sans semibold"}, map[string][]string{
		"regular": {appFonts + "open-sans/OpenSans-SemiBold.ttf"},
		"italic":  {appFonts + "open-sans/OpenSans-SemiBoldItalic.ttf"},
	}},
}

// Where Debian's fonts-roboto-unhinted keeps Roboto, and where the image puts the fonts it
// fetches as the app bundles them (deploy/Dockerfile, the fonts stage). No other system's
// copies are named: other versions of these families have other widths.
const (
	roboto   = "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/"
	appFonts = "/usr/share/fonts/truetype/roxy/"
)

// openFont opens the first of paths that is a regular file of a font's size that begins as
// a font, checked of the file that was opened. nil when none is.
func openFont(paths []string) (*os.File, os.FileInfo) {
	for _, p := range paths {
		f, err := os.Open(p)
		if err != nil {
			continue
		}
		fi, err := f.Stat()
		if err != nil || !fi.Mode().IsRegular() || fi.Size() > maxFallbackFont || !fontStart(f) {
			f.Close()
			continue
		}
		return f, fi
	}
	return nil, nil
}

func hasFont(paths []string) bool {
	f, _ := openFont(paths)
	if f == nil {
		return false
	}
	f.Close()
	return true
}

type standInAnswer struct {
	Family string   `json:"family"`
	For    []string `json:"for"`
	Faces  []string `json:"faces"`
}

// GET /v1/subtitles/stand-ins: the fonts this server stands in with for the families a
// subtitle names and its file does not carry, each with the families it is for and the
// faces it has here (a family whose regular face is not here is left out). generic: the
// one for every other family (none when this server does not have it). The web's renderer
// draws a styled track with them; the app's fontconfig has the same table.
func (s *Server) subtitleStandIns(w http.ResponseWriter, r *http.Request) {
	out := struct {
		Generic  string          `json:"generic,omitempty"`
		StandIns []standInAnswer `json:"standIns"`
	}{StandIns: []standInAnswer{}}
	for _, st := range standIns {
		if !hasFont(st.faces["regular"]) {
			continue
		}
		a := standInAnswer{Family: st.family, For: st.stands, Faces: []string{}}
		for _, face := range standInFaces {
			if paths, ok := st.faces[face]; ok && hasFont(paths) {
				a.Faces = append(a.Faces, face)
			}
		}
		if st.family == standInGeneric {
			out.Generic = st.family
		}
		out.StandIns = append(out.StandIns, a)
	}
	w.Header().Set("Cache-Control", "private, max-age=86400")
	writeJSON(w, http.StatusOK, out)
}

// GET /v1/subtitles/stand-in-font?family=Liberation Serif&face=bold: one face of a
// stand-in (see subtitleStandIns). 400 for a family or face not in the table, 404 when this
// server does not have it.
func (s *Server) subtitleStandInFont(w http.ResponseWriter, r *http.Request) {
	family, face := r.URL.Query().Get("family"), r.URL.Query().Get("face")
	if face == "" {
		face = "regular"
	}
	for _, st := range standIns {
		if st.family != family {
			continue
		}
		paths, ok := st.faces[face]
		if !ok {
			if !knownFace(face) {
				writeError(w, 400, "no such face: regular, bold, italic or boldItalic")
				return
			}
			writeError(w, 404, "this server has no "+face+" "+family)
			return
		}
		if !serveFont(w, r, paths, family) {
			writeError(w, 404, "this server has no "+face+" "+family)
		}
		return
	}
	writeError(w, 400, "no such stand-in font")
}

func knownFace(face string) bool {
	for _, f := range standInFaces {
		if f == face {
			return true
		}
	}
	return false
}
