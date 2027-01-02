package listen

import (
	"regexp"
	"strings"
	"time"
)

// The dates of feeds. Most are RFC 2822; what the rest look like ("Thurs,", "Sept", no
// seconds, a full month's name, "CEST", ISO 8601, a day alone) is from what other readers
// met. A date that cannot be read is no date, never today's: an old episode came up as new.

// zones are the names that are met, with their hours. Go's own reading takes a name's offset
// from the machine it runs on and calls every other one +0000.
var zones = map[string]string{
	"UT": "+0000", "UTC": "+0000", "GMT": "+0000", "Z": "+0000", "WET": "+0000", "WEST": "+0100", "BST": "+0100", "CET": "+0100", "MEZ": "+0100", "CEST": "+0200", "MESZ": "+0200",
	"EET": "+0200", "EEST": "+0300", "MSK": "+0300", "IST": "+0530", "SGT": "+0800", "AWST": "+0800", "JST": "+0900", "KST": "+0900", "AEST": "+1000", "AEDT": "+1100", "NZST": "+1200", "NZDT": "+1300",
	"EST": "-0500", "EDT": "-0400", "CST": "-0600", "CDT": "-0500", "MST": "-0700", "MDT": "-0600", "PST": "-0800", "PDT": "-0700", "AKST": "-0900", "AKDT": "-0800", "HST": "-1000", "BRT": "-0300",
}

var (
	weekday   = regexp.MustCompile(`^[A-Za-z]+\.?,?\s+`)
	monthName = regexp.MustCompile(`\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\b`)
	lastWord  = regexp.MustCompile(`\s([A-Z]{1,4})$`)
	midnight  = regexp.MustCompile(`([ T])24:00(:00)?\b`) // (not the end of "10:24:00")
	offset    = regexp.MustCompile(`([+-]\d{2}):(\d{2})$`)
	writtenAs = []string{
		"2 Jan 2006 15:04:05 -0700", "2 Jan 2006 15:04 -0700", "2 Jan 2006 15:04:05", "2 Jan 2006 15:04", "2 Jan 2006", "2 Jan 06 15:04:05 -0700", "2 Jan 06 15:04 -0700",
		"Jan 2, 2006 15:04:05 -0700", "Jan 2, 2006 15:04:05", "Jan 2, 2006", "Jan 2 2006 15:04:05 -0700", "Jan 2 15:04:05 2006",
		"2006-01-02T15:04:05-0700", "2006-01-02T15:04:05.999999999-0700", "2006-01-02T15:04-0700", "2006-01-02T15:04:05", "2006-01-02 15:04:05 -0700", "2006-01-02 15:04:05-0700", "2006-01-02 15:04:05", "2006-01-02",
		"2006/01/02", "1/2/2006", "20060102",
	}
)

// ParseDate reads a feed's date; ok false for one that says nothing.
func ParseDate(s string) (at time.Time, ok bool) {
	s = oneLine(s)
	if s == "" || len(s) > 80 {
		return time.Time{}, false
	}
	iso := s[0] >= '0' && s[0] <= '9' && len(s) > 4 && (s[4] == '-' || s[4] == '/')
	if !iso && !monthName.MatchString(strings.SplitN(s, " ", 2)[0]) {
		s = weekday.ReplaceAllString(s, "") // (a wrong one is no reason to refuse the day)
	}
	s = monthName.ReplaceAllString(s, "$1")
	if i := strings.Index(s, " ("); i > 0 {
		s = s[:i] // "+0000 (UTC)"
	}
	late := midnight.MatchString(s)
	if late {
		s = midnight.ReplaceAllString(s, "${1}00:00:00")
	}
	if strings.HasSuffix(s, "Z") && iso {
		s = s[:len(s)-1] + "+0000"
	} else if m := lastWord.FindStringSubmatch(s); m != nil {
		to, known := zones[m[1]]
		if !known {
			to = "+0000"
		}
		s = s[:len(s)-len(m[1])] + to
	}
	s = offset.ReplaceAllString(s, "$1$2")
	for _, as := range writtenAs {
		t, err := time.Parse(as, s)
		if err != nil {
			continue
		}
		if late {
			t = t.Add(24 * time.Hour)
		}
		if t.Year() < 1990 || t.Year() > 2200 {
			return time.Time{}, false // ("0001-01-01": none)
		}
		return t.UTC(), true
	}
	return time.Time{}, false
}
