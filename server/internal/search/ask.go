package search

import (
	"regexp"
	"strconv"
	"strings"
)

// Asked is a query taken apart: the words that name something, and the season and episode
// that were asked for with them (0: none).
type Asked struct {
	Words           string
	Season, Episode int
}

var (
	reCode    = regexp.MustCompile(`^s(\d{1,3})(?:e(\d{1,4}))?$`)
	reEpCode  = regexp.MustCompile(`^(?:e|ep)(\d{1,4})$`)
	reOrdinal = regexp.MustCompile(`^(\d{1,3})(?:st|nd|rd|th)$`)
)

// seasonCode: "s2", "s01e05", "ep12": a place in a show, not a word of its name.
func seasonCode(t string) bool { return reCode.MatchString(t) || reEpCode.MatchString(t) }

var ordinals = map[string]int{"first": 1, "second": 2, "third": 3, "fourth": 4, "fifth": 5, "sixth": 6, "seventh": 7, "eighth": 8, "ninth": 9, "tenth": 10}

// Ask takes a folded query apart: "apothecary diaries season 2 episode 5", "apothecary
// s2e5", "second season of apothecary". What it is not sure of stays a word.
func Ask(query string) Asked {
	parts := strings.Fields(cut(query))
	var a Asked
	var words []string
	number := func(i int) int {
		if i < 0 || i >= len(parts) {
			return 0
		}
		if n, err := strconv.Atoi(parts[i]); err == nil && n > 0 && n < 10_000 {
			return n
		}
		if m := reOrdinal.FindStringSubmatch(parts[i]); m != nil {
			n, _ := strconv.Atoi(m[1])
			return n
		}
		return ordinals[parts[i]]
	}
	for i := 0; i < len(parts); i++ {
		t := parts[i]
		if m := reCode.FindStringSubmatch(t); m != nil {
			a.Season, _ = strconv.Atoi(m[1])
			if m[2] != "" {
				a.Episode, _ = strconv.Atoi(m[2])
			}
			continue
		}
		if m := reEpCode.FindStringSubmatch(t); m != nil {
			a.Episode, _ = strconv.Atoi(m[1])
			continue
		}
		switch t {
		case "season", "episode", "ep":
			into := &a.Season
			if t != "season" {
				into = &a.Episode
			}
			if n := number(i + 1); n > 0 && !(i > 0 && ordinals[parts[i+1]] > 0) {
				*into = n
				i++
				continue
			}
			if n := number(i - 1); n > 0 && len(words) > 0 && !isNumber(parts[i-1]) { // "second season"
				*into = n
				words = words[:len(words)-1]
				continue
			}
		}
		words = append(words, t)
	}
	// ("the second season of apothecary": what is left of it says nothing by itself.)
	a.Words = strings.Join(words, " ")
	return a
}
