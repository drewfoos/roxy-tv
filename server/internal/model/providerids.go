package model

import "strings"

// ProviderIDValid reports whether value has the shape of an id of provider: a whole
// number above 0 for TMDB, TVDB, AniList and MyAnimeList, "tt" and digits for IMDb. An
// .nfo comes with whatever a download carries, and a tool that wrote no real id leaves
// "0", "-1", "none" or another provider's id in its place: taken as said, "0" made two
// films whose .nfo files both said it one film (and one's watch history the other's), and
// a negative TMDB id was looked up as it was and ended as "no match", with no search.
// Another provider's ids are taken as they come, but for one that is nothing or "0".
func ProviderIDValid(provider, value string) bool {
	switch provider {
	case "tmdb", "tvdb", "anilist", "mal":
		return wholeAboveZero(value, 10)
	case "imdb":
		rest, ok := strings.CutPrefix(value, "tt")
		return ok && len(rest) >= 7 && wholeAboveZero(rest, 12)
	}
	return value != "" && strings.Trim(value, "0") != ""
}

// wholeAboveZero: digits only, at most most of them, not all zeros.
func wholeAboveZero(s string, most int) bool {
	if s == "" || len(s) > most || strings.Trim(s, "0") == "" {
		return false
	}
	for _, c := range s {
		if c < '0' || c > '9' {
			return false
		}
	}
	return true
}
