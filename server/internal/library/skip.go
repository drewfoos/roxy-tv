package library

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

// What the scanner leaves alone inside a media folder, and why. The folder browser shows the
// same reasons, so what a user sees there is what a scan will find. Modelled on the folders
// Jellyfin, Plex and Kodi skip, plus download-client folders that sit next to a library.

// skipDirs: folder name (lower case) -> reason.
var skipDirs = map[string]string{
	// Download clients: unfinished or not yet imported by Sonarr/Radarr.
	"downloads":    "Download client folder",
	"download":     "Download client folder",
	"torrents":     "Download client folder",
	"incomplete":   "Unfinished downloads",
	"intermediate": "Unfinished downloads",
	// Extras folders are not skipped: their videos become extras of the title (extras.go).
	"sample":  "Samples",
	"samples": "Samples",
	// NAS and OS housekeeping.
	"@eadir":                    "System folder",
	"#recycle":                  "Recycle bin",
	"#snapshot":                 "System folder",
	"$recycle.bin":              "Recycle bin",
	"system volume information": "System folder",
	"lost+found":                "System folder",
	"@recycle":                  "Recycle bin",
	// Metadata and artwork folders other servers keep next to the media.
	"metadata":    "Metadata folder",
	"extrafanart": "Artwork folder",
	"extrathumbs": "Artwork folder",
	"temprec":     "Recording in progress",
	// A Blu-ray's or DVD's folders as they are on the disc: every stream in them would be
	// a title of its own ("00001", "VTS_01_1"), hundreds from one disc. Disc images
	// (.iso) are not videos to the scanner at all.
	"bdmv":        discStructure,
	"video_ts":    discStructure,
	"audio_ts":    discStructure,
	"certificate": discStructure,
}

const discStructure = "Disc structure (not supported)"

// reDiscFile is a DVD's own video file outside its VIDEO_TS folder ("VTS_01_1.VOB").
var reDiscFile = regexp.MustCompile(`(?i)^(?:vts_\d{2}_\d|video_ts)\.vob$`)

// IgnoreMarkers: a folder holding one of these files is skipped with everything in it
// (".ignore" is what Jellyfin uses, so existing setups carry over).
var IgnoreMarkers = []string{".ignore", ".roxyignore"}

// noMediaMarker: a folder holding it is skipped with everything in it, whatever it holds
// (Android's mark for "no media here", which Kodi honours in video folders and the music
// scan here already did).
const noMediaMarker = ".nomedia"

// insideTitleDirs: folders a release keeps inside a film's (or show's) folder, never media
// of their own (Kodi leaves them out of a scan): the release's proof pictures and its
// subtitles. Only inside a title's folder: at a library's root a folder so named is a
// title ("Proof", a series).
var insideTitleDirs = func() map[string]string {
	m := map[string]string{"proof": "Release proof"}
	// Their subtitles are read as the videos' beside them (sidecarFiles). All but "Sub": a
	// show keeps its subtitled videos in one beside its "Dub" as often as subtitles.
	for name := range subtitleFolders {
		if name != "sub" {
			m[name] = subtitlesFolder
		}
	}
	return m
}()

const subtitlesFolder = "Subtitles folder"

// SkipDirReason says why the folder at path is skipped, or "" to scan it.
func SkipDirReason(path string) string {
	name := filepath.Base(path)
	if strings.HasPrefix(name, ".") {
		return "Hidden"
	}
	lower := strings.ToLower(name)
	if r, ok := skipDirs[lower]; ok {
		return r
	}
	// SABnzbd and NZBGet leave these while unpacking or after a failure.
	if strings.HasPrefix(lower, "_unpack_") || strings.HasPrefix(lower, "_failed_") {
		return "Unfinished downloads"
	}
	if strings.HasSuffix(lower, ".trickplay") {
		return "Seek preview folder"
	}
	if _, err := os.Lstat(filepath.Join(path, noMediaMarker)); err == nil {
		return "Ignored (" + noMediaMarker + " file)"
	}
	// An .ignore with nothing in it skips its folder; one with patterns skips only what
	// they name (ignore.go), so the folder itself is scanned.
	if r := readIgnore(path); r != nil && r.all {
		for _, m := range IgnoreMarkers {
			if _, err := os.Stat(filepath.Join(path, m)); err == nil {
				return "Ignored (" + m + " file)"
			}
		}
	}
	return ""
}

// SkipDirReasonUnder is SkipDirReason for a folder of the library whose folder is root,
// which also skips the folders a release keeps inside a title's folder (insideTitleDirs):
// "Film (2010)/Proof/prf-proof.mkv" was a film called "Proof".
func SkipDirReasonUnder(root, path string) string {
	if r := SkipDirReason(path); r != "" {
		return r
	}
	if root != "" && filepath.Clean(path) != filepath.Clean(root) && filepath.Clean(filepath.Dir(path)) != filepath.Clean(root) && isUnder(root, path) {
		return insideTitleDirs[strings.ToLower(filepath.Base(path))]
	}
	return ""
}

// IsSubtitlesFolder reports whether the folder at path, in the library whose folder is
// root, is a subtitles folder inside a title's folder ("Film (2006)/Subs"): no media of its
// own, but its subtitle files are the videos' beside it, so the watcher watches it.
func IsSubtitlesFolder(root, path string) bool {
	return SkipDirReasonUnder(root, path) == subtitlesFolder
}

// SkipFileReason says why a video file is skipped, or "" to scan it. Only exact sample
// names count, so a show called "Shomin Sample" is still found. A number after the word
// counts as part of it ("sample1", "Film-sample2"), as Jellyfin reads them; "- sample"
// after an episode's number is that episode's title.
func SkipFileReason(name string) string {
	stem := strings.ToLower(strings.TrimSuffix(name, filepath.Ext(name)))
	if strings.HasPrefix(stem, ".") {
		return "Hidden"
	}
	if reDiscFile.MatchString(name) {
		return discStructure
	}
	word := strings.TrimRight(strings.TrimRight(stem, "0123456789"), " ")
	if word == "sample" || word == "minta" || strings.HasPrefix(stem, "sample.") || strings.HasPrefix(stem, "sample-") {
		return "Sample"
	}
	for _, suf := range []string{".sample", "-sample", "_sample", ".minta", "-minta", "_minta"} {
		if strings.HasSuffix(word, suf) {
			return "Sample"
		}
	}
	for _, suf := range []string{" - sample", " - minta"} {
		if strings.HasSuffix(word, suf) && !numberedEpisode(stem[:len(word)-len(suf)]) {
			return "Sample"
		}
	}
	return ""
}
