package library

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/google/uuid"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Extras: trailers, featurettes and the like that belong to a film or show, recognised the
// way Jellyfin, Kodi and Plex name them. They become items of type "extra" under their
// title, never titles (or versions, or episodes) of their own.

// extraFolders: a folder of extras (lower case) -> the kind of extra in it.
var extraFolders = map[string]string{
	"trailers":          "trailer",
	"featurettes":       "featurette",
	"behind the scenes": "behindthescenes",
	"deleted scenes":    "deleted",
	"interviews":        "interview",
	"scenes":            "scene",
	"shorts":            "short",
	"clips":             "clip",
	"extras":            "extra",
	"extra":             "extra",
	"other":             "extra",
	"special features":  "featurette",
	"backdrops":         "theme", // Jellyfin's theme videos
	"theme-videos":      "theme",
	// A BD batch's creditless openings and endings, its menus, its promotional videos and
	// commercials (they were episodes of season 1 among the real ones).
	"nc":    "extra",
	"ncop":  "extra",
	"nced":  "extra",
	"menus": "extra",
	"menu":  "extra",
	"pv":    "trailer",
	"pvs":   "trailer",
	"cm":    "trailer",
	"cms":   "trailer",
}

// reBonusFolder is a folder of a disc's bonus material as rips name it ("Bonus Features",
// "Bonus Disc", "Bonus_Content"; Kodi's extras folders): its videos are extras. Such a
// folder inside a film's folder was a film of its own, looked up as "Bonus Features".
var reBonusFolder = regexp.MustCompile(`(?i)^bonus[ ._-]*(?:dis[ck]|content|feature)s?$`)

// "Film (2020)-trailer", "Film (2020)-featurette2", "Show - S01E01-deleted": a suffix after
// a dash, with an optional number; a trailer also after a dot or underscore ("Film.trailer"),
// as Jellyfin reads them. Other kinds after a dot or underscore are not extras: they are
// episode titles ("M.A.S.H.S04E24.The.Interview", "Show.S01E05.The.Other", "Show_-_S01E03_-_
// The_Short"), which used to be taken for extras and dropped from their season.
var reExtraSuffix = regexp.MustCompile(`(?i)(?:[-._](trailer)|-(featurette|behindthescenes|deletedscene|deleted|interview|scene|clip|short|extra|other|theme))(\d*)$`)

// The other ways a trailer is named, as Jellyfin reads them: the word alone with its
// number ("trailer.mkv", "trailer2.mkv"), and after " - " ("Film (2020) - trailer.mkv").
// Taken for films, the first became films called "trailer" and the second a version of
// its film (a 2160p trailer the version that played).
var (
	reTrailerAlone  = regexp.MustCompile(`(?i)^(trailer)\s?(\d*)$`)
	reTrailerSpaced = regexp.MustCompile(`(?i)\s+-\s+(trailer)\s?(\d*)$`)
)

// extraSuffix finds an extra suffix at the end of a file name without extension: where it
// starts, its kind word (lower case) and its number ("" when none). A name that is only
// "trailer" starts at 0.
func extraSuffix(stem string) (start int, kind, num string, ok bool) {
	if m := reExtraSuffix.FindStringSubmatchIndex(stem); m != nil && m[0] > 0 {
		if m[2] >= 0 {
			kind = stem[m[2]:m[3]]
		} else {
			kind = stem[m[4]:m[5]]
		}
		return m[0], strings.ToLower(kind), stem[m[6]:m[7]], true
	}
	if m := reTrailerAlone.FindStringSubmatchIndex(stem); m != nil {
		return 0, "trailer", stem[m[4]:m[5]], true
	}
	if m := reTrailerSpaced.FindStringSubmatchIndex(stem); m != nil && m[0] > 0 && !numberedEpisode(stem[:m[0]]) {
		return m[0], "trailer", stem[m[4]:m[5]], true
	}
	return 0, "", "", false
}

// A creditless opening or ending, a menu, a promotional video or a commercial loose in a
// show's folder, after the show's name: "[Grp] Show - NCOP [1080p]", "- NCED 2", "- Menu01",
// "- OP1", "- PV2" (OP, ED, PV and CM in capitals only). Each was a film of its own in a
// folder named with the show's year.
var (
	reLooseExtra     = regexp.MustCompile(`(?i)(?:^|\s-\s|_-_)(?:nc[\s._-]?(?:op|ed)|creditless[\s._-](?:op|ed|opening|ending)|menu)[\s._]?\d{0,2}(?:v\d)?$`)
	reLooseExtraTags = regexp.MustCompile(`(?:^|\s-\s|_-_)(?:(OP|ED)|PV|CM)[\s._]?\d{0,2}(?:v\d)?$`)
)

// looseExtra is the kind of extra a file's name (stem) says it is by such a word, ok false
// when it says none, or when the word is an episode's title after its number ("Show -
// S01E13 - Menu").
func looseExtra(stem string) (kind string, ok bool) {
	s := stripBrackets(stem)
	if m := reLooseExtra.FindStringIndex(s); m != nil && !numberedEpisode(s[:m[0]]) {
		return "extra", true
	}
	if m := reLooseExtraTags.FindStringSubmatchIndex(s); m != nil && !numberedEpisode(s[:m[0]]) {
		if m[2] >= 0 {
			return "extra", true
		}
		return "trailer", true
	}
	return "", false
}

// numberedEpisode says whether a name carries an episode's number or date: " - Trailer"
// after one is the episode's title ("Show - S00E01 - Trailer" is a special a show's guide
// calls so), never an extra's mark.
func numberedEpisode(name string) bool {
	p := ParseEpisodeFile(name + ".mkv") // as a file name: a dot in it is no extension
	return p.Episode != nil || p.Absolute != nil || p.AirDate != ""
}

var extraSuffixKind = map[string]string{"deletedscene": "deleted", "other": "extra"}

// ExtraOf says whether the video at rel (path relative to the library root, slash
// separated) is an extra: its kind, the folder of the title it belongs to (relative, ""
// for the root), and the file's name without the suffix ("Film (2020)" for
// "Film (2020)-trailer"). A file inside an extras folder belongs to the folder above it;
// one with an extra suffix belongs to its own folder.
func ExtraOf(rel string) (kind, ownerDir, base string, ok bool) {
	parts := strings.Split(rel, "/")
	for i := len(parts) - 2; i >= 1; i-- { // a folder at the root is a title, not extras
		if k, isExtra := extraFolders[strings.ToLower(parts[i])]; isExtra {
			return k, strings.Join(parts[:i], "/"), "", true
		}
		if reBonusFolder.MatchString(parts[i]) {
			return "extra", strings.Join(parts[:i], "/"), "", true
		}
	}
	name := parts[len(parts)-1]
	stem := strings.TrimSuffix(name, filepath.Ext(name))
	// "trailer.mkv" belongs to the title whose folder it is in: at the root it has none.
	if start, k, _, found := extraSuffix(stem); found && (start > 0 || len(parts) > 1) {
		if alt, ok := extraSuffixKind[k]; ok {
			k = alt
		}
		return k, strings.Join(parts[:len(parts)-1], "/"), strings.TrimSpace(stem[:start]), true
	}
	if k, found := looseExtra(stem); found && len(parts) > 1 {
		return k, strings.Join(parts[:len(parts)-1], "/"), "", true
	}
	return "", "", "", false
}

// extraTitle is what an extra is called: by its kind for a suffixed one ("Film-trailer2"
// is "Trailer 2": the rest is just the film's name), else its file name without release
// tags, or the kind when nothing is left.
func extraTitle(name, kind string) string {
	stem := strings.TrimSuffix(name, filepath.Ext(name))
	if _, _, num, found := extraSuffix(stem); found {
		t := extraKindName(kind)
		if n := strings.TrimLeft(num, "0"); n != "" {
			t += " " + n
		}
		return t
	}
	t := strings.TrimSpace(strings.ReplaceAll(stripBrackets(stem), "_", " "))
	if t == "" {
		t = extraKindName(kind)
	}
	return t
}

func extraKindName(kind string) string {
	switch kind {
	case "behindthescenes":
		return "Behind the scenes"
	case "deleted":
		return "Deleted scene"
	case "theme":
		return "Theme video"
	case "":
		return "Extra"
	}
	return strings.ToUpper(kind[:1]) + kind[1:]
}

// resolveExtra makes (or finds) the extra item for the file at path: under the title
// whose files sit in ownerDir (relative to the library root), the one named base when
// several do ("Film A (2020)-trailer" next to Film A and Film B). An error when no title
// there owns it yet or the owner is ambiguous: the scan tries again next time.
func (l *Library) resolveExtra(ctx context.Context, lib model.Library, path, kind, ownerDir, base string) (*model.Item, error) {
	dir := filepath.Join(lib.Root, filepath.FromSlash(ownerDir))
	files, err := l.store.ItemsWithMediaUnder(ctx, dir)
	if err != nil {
		return nil, err
	}
	owners := map[string]bool{}
	named := ""
	for p, id := range files {
		top, err := l.store.TopLevelID(ctx, id)
		if err != nil {
			return nil, err
		}
		owners[top] = true
		if base != "" && filepath.Dir(p) == dir && strings.EqualFold(strings.TrimSuffix(filepath.Base(p), filepath.Ext(p)), base) {
			named = top
		}
	}
	owner := named
	if owner == "" && len(owners) == 1 {
		for id := range owners {
			owner = id
		}
	}
	if owner == "" {
		return nil, fmt.Errorf("extra %s: no single title in %s to belong to (%d found)", filepath.Base(path), dir, len(owners))
	}
	guid := "extra:" + hashHex(path)
	parent, err := l.extraSeason(ctx, owner, ownerDir, guid)
	if err != nil {
		return nil, err
	}
	it := &model.Item{ID: uuid.NewString(), GUID: guid, LibraryID: lib.ID, Type: model.TypeExtra,
		ParentID: &parent, Title: extraTitle(filepath.Base(path), kind), ExtraType: kind, DateCreated: arrived(path)}
	if err := l.store.UpsertItem(ctx, it); err != nil {
		return nil, err
	}
	return it, nil
}

// extraSeason is what an extra (guid) of the title owner whose files sit in ownerDir
// (relative to the library's folder) is under: the season, when ownerDir is a season's
// folder of a show ("Show/Season 01/trailers/trailer1.mp4", "Show/Season 01/Behind The
// Scenes/…"), as Jellyfin and Plex keep a season's extras; else the title. A season's
// extras were the show's: one already in the library under the show stays there (the
// show's list of extras holds its seasons' as well, so either way it is listed there).
func (l *Library) extraSeason(ctx context.Context, owner, ownerDir, guid string) (string, error) {
	if cur, err := l.store.GetItemByGUID(ctx, guid); err != nil || cur != nil && cur.ParentID != nil && *cur.ParentID == owner {
		return owner, err
	}
	parts := strings.Split(ownerDir, "/")
	if len(parts) < 2 {
		return owner, nil
	}
	n, ok := seasonDirIn(parts[len(parts)-1], parts[len(parts)-2])
	if !ok {
		return owner, nil
	}
	show, err := l.store.GetItem(ctx, owner)
	if err != nil || show == nil || show.Type != model.TypeSeries {
		return owner, err
	}
	season, err := l.store.GetItemByGUID(ctx, fmt.Sprintf("%s:season:%d", show.GUID, n))
	if err != nil || season == nil || season.ParentID == nil || *season.ParentID != owner {
		return owner, err
	}
	return season.ID, nil
}

// extraUpToDate reports whether an extra is already in the library as an extra and its
// file has not changed (size and time), so the scan can skip it.
func (l *Library) extraUpToDate(ctx context.Context, path string) bool {
	part, err := l.store.GetPartByPath(ctx, path)
	if err != nil || part == nil {
		return false
	}
	it, err := l.store.ItemForPath(ctx, path)
	if err != nil || it == nil || it.Type != model.TypeExtra {
		return false // not recorded, or recorded as something else (a trailer taken for a version)
	}
	fi, err := os.Stat(path)
	return err == nil && part.Size == fi.Size() && part.ModTime.Equal(fi.ModTime().UTC().Truncate(time.Millisecond))
}

// versionLabel names a version of a film for a picker, as Jellyfin does: what its file
// name adds after the folder's name ("Film (2020) - 2160p" in "Film (2020)" is "2160p"),
// else the edition its name or its folder's names in Plex's form ("Blade Runner (1982)
// {edition-Final Cut}.mkv" flat in the library, a folder "Alien (1979) {edition-Director's
// Cut}": Plex's two layouts, labelled by their height), else its video height ("1080p"),
// else "".
func versionLabel(path string, streams []model.MediaStream) string {
	stem := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
	// A version of an episode as Jellyfin names them, "S01E01 - 720p", "- Extended": its
	// folder is a season's, so its label was its height ("1080p" for the Extended one too).
	if v, ok := episodeVersion(stem); ok {
		return v
	}
	folder := filepath.Base(filepath.Dir(path))
	if len(stem) > len(folder) && strings.EqualFold(stem[:len(folder)], folder) {
		rest := stem[len(folder):]
		if reEdition.MatchString(rest) {
			rest = strings.Join(strings.Fields(reEdition.ReplaceAllString(rest, " $1 ")), " ")
		}
		if l := strings.Trim(rest, " -._[]()"); l != "" {
			return l
		}
	}
	for _, name := range []string{stem, folder} {
		if m := reEdition.FindStringSubmatch(name); m != nil {
			if l := strings.TrimSpace(m[1]); l != "" {
				return l
			}
		}
	}
	w, h := 0, 0
	for _, st := range streams {
		if st.Type == model.StreamVideo && st.Width > w {
			w, h = st.Width, st.Height
		}
	}
	return resolutionClass(w, h)
}

// reVersionWord is what names a version after an episode's number rather than a title: a
// picture size, an edition, a cut.
var reVersionWord = regexp.MustCompile(`(?i)^(?:\d{3,4}[pi]|[248]k|uhd|hdr(?:10)?|extended(?:[ ._-](?:cut|edition|version))?|uncut|unrated|uncensored|director'?s[ ._-]cut|theatrical(?:[ ._-](?:cut|version))?|remastered|special[ ._-]edition|final[ ._-]cut|3d)$`)

// episodeVersion is the version an episode file's name (stem) gives after its number,
// "Series Name S01E01 - Extended": ok false when what follows is no version's word (a
// title) or nothing.
func episodeVersion(stem string) (string, bool) {
	s := strings.TrimSpace(stripBrackets(stem))
	t, ok := findSxxExx(s)
	if !ok {
		return "", false
	}
	rest := strings.TrimSpace(s[t.end:])
	if !strings.HasPrefix(rest, "- ") {
		return "", false
	}
	if v := strings.TrimSpace(rest[2:]); reVersionWord.MatchString(v) {
		return v, true
	}
	return "", false
}

// reEdition is the edition a file name gives in Plex's form, "{edition-Director's Cut}"
// (Kodi 22 reads it as the version's name): its name alone. The label was the braces and
// all.
var reEdition = regexp.MustCompile(`(?i)\{edition-([^{}]*)\}`)

// resolutionClass is the usual name of a picture size, from its width so widescreen films
// (1920x802) still read as "1080p", as Jellyfin labels them; "" when unknown.
func resolutionClass(w, h int) string {
	switch {
	case w >= 7000:
		return "4320p"
	case w >= 3200:
		return "2160p"
	case w >= 2200:
		return "1440p"
	case w >= 1600:
		return "1080p"
	case w >= 1100:
		return "720p"
	case w >= 800:
		return "576p"
	case w > 0:
		return "480p"
	case h > 0:
		return fmt.Sprintf("%dp", h)
	}
	return ""
}
