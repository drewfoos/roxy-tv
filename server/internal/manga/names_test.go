package manga

import (
	"fmt"
	"sort"
	"strings"
	"testing"
)

func TestSeriesFolders(t *testing.T) {
	for dir, want := range map[string]string{
		"Akira (1982)":                           "Akira 1982",
		"Akira - Epic Colored Edition":           "Akira - Epic Colored Edition 0",
		"Frieren - Beyond Journey's End (2020)":  "Frieren - Beyond Journey's End 2020",
		"Spy x Family (2019-) (Digital) [Group]": "Spy x Family 2019",
		"20th Century Boys":                      "20th Century Boys 0",
		"[Oshi no Ko]":                           "Oshi no Ko 0",
		"Some_Series_(2001)":                     "Some Series 2001",
	} {
		if title, year := seriesName(dir); fmt.Sprint(title, " ", year) != want {
			t.Errorf("%q: %q %d, want %q", dir, title, year, want)
		}
	}
	for dir, want := range map[string]string{
		"": " main", "[Alt Edition]": "Alt Edition other", "[Extras]": "Extras extra", "[Artbook]": "Artbook extra", "[Specials]": "Specials extra",
		"Colored/French": "Colored · French other",
	} {
		if name, kind := editionOf(dir); name+" "+kind != want {
			t.Errorf("%q: %q %s", dir, name, kind)
		}
	}
}

func TestVolumeNames(t *testing.T) {
	say := func(v volumeName) string {
		s := v.Unit
		for _, n := range []*float64{v.Number, v.NumberEnd, v.ChapterFrom, v.ChapterTo} {
			if n == nil {
				s += " -"
			} else {
				s += fmt.Sprint(" ", *n)
			}
		}
		return s + " " + v.Title
	}
	for _, c := range []struct{ series, file, want string }{
		{"Akira", "Akira Vol 01.cbz", "volume 1 - - - "},
		{"Chainsaw Man", "Chainsaw Man v01_(AE5A1BF8).cbz", "volume 1 - - - "},
		{"Chainsaw Man", "Chainsaw Man v10 (80-97) [Part I END]_(C342CA8A).cbz", "volume 10 - 80 97 "},
		{"Chainsaw Man", "Chainsaw Man_(C342CA8A).cbz", " - - - - Chainsaw Man"},
		{"Chainsaw Man", "Chainsaw Man Vol.01-04 VIZ Colored Extras_(AE5A1BF8).cbz", "volume 1 4 - - VIZ Colored Extras"},
		{"Horimiya", "Horimiya Vol.01 (2015) (LuCaZ)_(AE5A1BF8).cbz", "volume 1 - - - "},
		{"Solo Leveling", "Solo Leveling v11 (100-110) S1 Finale_(AE5A1BF8).cbz", "volume 11 - 100 110 S1 Finale"},
		{"Tokyo Ghoul re", "Tokyo Ghoul - re v01 (2017) (danke-Empire)_(AE5A1BF8).cbz", "volume 1 - - - "},
		{"Tokyo Ghoul", "Tokyo Ghoul OneShot and Extra_(AE5A1BF8).cbz", " - - - - OneShot and Extra"},
		{"Spy x Family", "SPY x FAMILY Extra_(AE5A1BF8).cbz", " - - - - Extra"},
		{"Fullmetal Alchemist", "FullMetal Alchemist ArtBook 1_(AE5A1BF8).cbz", " - - - - ArtBook 1"},
		{"Bleach", "Bleach c012.5.cbz", "chapter 12.5 - - - "},
		{"Bleach", "Bleach Chapter 7 - The Pink Cheeked Parakeet.cbz", "chapter 7 - - - The Pink Cheeked Parakeet"},
		{"Bleach", "Bleach #12.cbz", "chapter 12 - - - "},
		{"Bleach", "Bleach 012.cbz", "chapter 12 - - - "},
		{"20th Century Boys", "20th Century Boys v03.cbz", "volume 3 - - - "},
		{"20th Century Boys", "20th Century Boys.cbz", " - - - - 20th Century Boys"},
		{"Bleach", "v5.cbz", "volume 5 - - - "},
		{"Bleach", "Bleach Volume 5.cbz", "volume 5 - - - "},
	} {
		if got := say(parseVolume(c.file, c.series)); strings.TrimRight(got, " ") != strings.TrimRight(c.want, " ") {
			t.Errorf("%s: %q, want %q", c.file, got, c.want)
		}
	}
}

func TestChapters(t *testing.T) {
	say := func(cs []Chapter) string {
		var s []string
		for _, c := range cs {
			s = append(s, strings.TrimSuffix(fmt.Sprintf("%d %s: %s", c.Page, c.Name, c.Title), ": "))
		}
		return strings.Join(s, " | ")
	}
	for name, c := range map[string]struct {
		pages []string
		want  string
	}{
		"a folder each": {[]string{
			"V/Vol.01 Ch.0001 - The End of the Adventure (gb) [Kirei Cake]/01.jpg", "V/Vol.01 Ch.0001 - The End of the Adventure (gb) [Kirei Cake]/02.jpg",
			"V/Vol. 02 Ch. 013.5 - Extras/01.jpg", "V/MISSION 003/1.jpg", "V/Solo Leveling 010 (2020) (LuCaZ)/1.jpg", "V/Afterword/1.jpg",
		}, "0 Chapter 1: The End of the Adventure | 2 Chapter 13.5: Extras | 3 Mission 3 | 4 Chapter 10 | 5 Afterword"},
		"in the pages' names": {[]string{
			"V/CSM - c001 (v01) - p000 [Cover] [dig] [VIZ Media] [LuCaZ].jpg", "V/CSM - c001 (v01) - p001 [dig] [VIZ Media] [LuCaZ].jpg",
			"V/CSM - c002 (v01) - p002 [dig] [Bone] [VIZ Media] [LuCaZ].jpg",
		}, "0 Chapter 1 | 2 Chapter 2: Bone"},
		"the contents belong to the first": {[]string{"V/a.jpg", "V/b.jpg", "V/c - c005 - 1.jpg", "V/c - c006 - 1.jpg"}, "0 Chapter 5 | 3 Chapter 6"},
		"one is the volume":                {[]string{"V/c001 - 1.jpg", "V/c001 - 2.jpg"}, ""},
		"none said":                        {[]string{"V/001.jpg", "V/002.jpg"}, ""},
	} {
		if got := say(chaptersOf(c.pages)); got != c.want {
			t.Errorf("%s:\n got %s\nwant %s", name, got, c.want)
		}
	}
}

func TestNaturalOrder(t *testing.T) {
	want := []string{"a/1.png", "a/2.png", "a/10.png", "A/11.png", "a b/1.png", "b.png", "b1.png", "b01x.png", "b2.png"}
	got := append([]string{}, want...)
	sort.Sort(sort.Reverse(sort.StringSlice(got)))
	sort.SliceStable(got, func(i, j int) bool { return naturalLess(got[i], got[j]) })
	if strings.Join(got, " ") != strings.Join(want, " ") {
		t.Errorf("got  %v\nwant %v", got, want)
	}
}

func FuzzNames(f *testing.F) {
	f.Add("Chainsaw Man v10 (80-97) [Part I END]_(C342CA8A).cbz", "Vol.01 Ch.0001 - The End (gb)")
	f.Add("#1", "((((")
	f.Fuzz(func(t *testing.T, a, b string) {
		title, _ := seriesName(a)
		if a != "" && title == "" {
			t.Errorf("%q has no title", a)
		}
		_ = parseVolume(a, title, b)
		if _, kind := editionOf(b); kind == "" {
			t.Error("no kind")
		}
		cs := chaptersOf([]string{"x/" + a + "/1.png", "x/" + b + "/1.png", a, b})
		for i, c := range cs {
			if c.Name == "" || c.Page < 0 || c.Page > 3 || i > 0 && c.Page <= cs[i-1].Page {
				t.Errorf("chapters %+v", cs)
			}
		}
		if naturalLess(a, b) && naturalLess(b, a) {
			t.Errorf("%q and %q are before each other", a, b)
		}
	})
}
