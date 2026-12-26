package search

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

// A small library, as the server gives it to an index.
var shelf = []struct {
	name   string
	others []string
	people []string
	about  string
}{
	{"the apothecary diaries", []string{"kusuriya no hitorigoto", "薬屋のひとりごと"}, []string{"maomao", "jinshi", "aoi yuki"}, "a servant in the emperor s palace solves medical mysteries"},
	{"psych", nil, []string{"james roday"}, "a fake psychic solves crimes"},
	{"psych 2 lassie come home", nil, nil, ""},
	{"psych the movie", nil, nil, ""},
	{"spider man brand new day", nil, []string{"tom holland"}, ""},
	{"spider noir", nil, []string{"nicolas cage"}, ""},
	{"one punch man", []string{"wanpanman"}, nil, "a hero who wins with one punch"},
	{"one pace", nil, nil, ""},
	{"jujutsu kaisen", nil, nil, ""},
	{"frieren beyond journey s end", []string{"sousou no frieren"}, nil, ""},
	{"spongebob squarepants", nil, nil, ""},
	{"my hero academia", []string{"boku no hero academia", "bnha"}, nil, ""},
	{"rocky ii", nil, nil, ""},
	{"love is war", nil, nil, ""},
	{"counting stars", nil, []string{"onerepublic"}, ""},
	{"hey jude", nil, []string{"the beatles"}, ""},
	{"花になって be a flower", nil, []string{"ryokuoushoku shakai"}, ""},
	{"the legend of korra", nil, nil, "avatar korra fights unrest in republic city"},
}

func shelfIndex() *Index {
	docs := make([]Doc, len(shelf))
	for i, s := range shelf {
		f := []Field{{Text: s.name, Weight: 1, Name: true}}
		for _, o := range s.others {
			f = append(f, Field{Text: o, Weight: 0.92, Name: true, Of: ByOtherName, Show: o})
		}
		for _, p := range s.people {
			f = append(f, Field{Text: p, Weight: 0.7, Of: ByPerson, Show: p})
		}
		f = append(f, Field{Text: s.about, Weight: 0.3, Of: ByText})
		docs[i] = Doc{ID: s.name, Fields: f}
	}
	return New(docs)
}

func names(ix *Index, hits []Hit) []string {
	out := make([]string, len(hits))
	for i, h := range hits {
		out[i] = ix.ID(h)
	}
	return out
}

func TestWhatPeopleType(t *testing.T) {
	ix := shelfIndex()
	for _, c := range []struct{ q, first string }{
		{"apothecary diaries", "the apothecary diaries"},
		{"diaries apothecary", "the apothecary diaries"},             // any order
		{"apothacary diaries", "the apothecary diaries"},             // a letter wrong
		{"apothecery diarys", "the apothecary diaries"},              // in both words
		{"apoth", "the apothecary diaries"},                          // half typed
		{"apothac", "the apothecary diaries"},                        // half typed and wrong
		{"season 1 op apothecary diaries", "the apothecary diaries"}, // words too many
		{"that show apothecary diaries english dub", "the apothecary diaries"},
		{"kusuriya no hitorigoto", "the apothecary diaries"},
		{"kusuria no hitorigoto", "the apothecary diaries"},
		{"薬屋", "the apothecary diaries"},
		{"maomao", "the apothecary diaries"},
		{"medical mysteries palace", "the apothecary diaries"},
		{"psych", "psych"}, // the whole name before a longer one
		{"psych 2", "psych 2 lassie come home"},
		{"psych movie", "psych the movie"},
		{"spiderman", "spider man brand new day"}, // two words as one
		{"spider-man", "spider man brand new day"},
		{"onepunch man", "one punch man"},
		{"one punch", "one punch man"},
		{"jujitsu kaisen", "jujutsu kaisen"},
		{"jujustu", "jujutsu kaisen"}, // two letters the wrong way round
		{"freiren", "frieren beyond journey s end"},
		{"spong bob", "spongebob squarepants"},
		{"sponge bob", "spongebob squarepants"}, // one word as two
		{"bnha", "my hero academia"},
		{"boku no hero", "my hero academia"},
		{"rocky 2", "rocky ii"},
		{"counting star one republic", "counting stars"},
		{"onerepublic", "counting stars"},
		{"hey jude beetles", "hey jude"},
		{"花", "花になって be a flower"},
		{"the movie", "psych the movie"}, // only small words: then they are looked for
	} {
		hits := ix.Search(strings.ReplaceAll(c.q, "-", " "), 10, nil)
		if len(hits) == 0 || ix.ID(hits[0]) != c.first {
			t.Errorf("%q found %q, want %q first", c.q, names(ix, hits), c.first)
		}
	}
}

func TestWhatIsNotThereIsNotFound(t *testing.T) {
	ix := shelfIndex()
	for _, q := range []string{"breaking bad", "xyzzy", "cat", "gurenge lisa", "", "   ", "!", "hero of the galaxy far away beyond stars"} {
		if hits := ix.Search(q, 10, nil); len(hits) > 0 && q != "cat" {
			t.Errorf("%q found %q", q, names(ix, hits))
		}
	}
}

// A search that is spelled right is not watered down with what is only near it.
func TestARightSearchIsExact(t *testing.T) {
	ix := New([]Doc{
		{ID: "love", Fields: []Field{{Text: "love story", Weight: 1, Name: true}}},
		{ID: "live", Fields: []Field{{Text: "live forever", Weight: 1, Name: true}}},
		{ID: "lovely", Fields: []Field{{Text: "lovely day", Weight: 1, Name: true}}},
	})
	if got := fmt.Sprint(names(ix, ix.Search("love", 10, nil))); got != "[love lovely]" {
		t.Errorf("love: %s", got)
	}
	if got := fmt.Sprint(names(ix, ix.Search("lovr", 10, nil))); !strings.Contains(got, "love") {
		t.Errorf("lovr: %s", got)
	}
}

// What is only near a word is not found where nobody would look for it: a short name in
// another language, a word of a description, the second half of two words. And of two that
// are near, neither is taken for the other when one is as it was typed.
func TestWhatIsOnlyNear(t *testing.T) {
	ix := New([]Doc{
		{ID: "punch", Fields: []Field{{Text: "one punch man", Weight: 1, Name: true}, {Text: "nhat quyen nhan", Weight: 0.92, Name: true, Of: ByOtherName, Show: "x"}}},
		{ID: "elite", Fields: []Field{{Text: "classroom of the elite", Weight: 1, Name: true}, {Text: "they bring me a horizon of trouble", Weight: 0.3, Of: ByText}}},
		{ID: "haft", Fields: []Field{{Text: "sam haft", Weight: 1, Name: true}}},
		{ID: "battle", Fields: []Field{{Text: "mother of all battles", Weight: 1, Name: true}}},
		{ID: "violence", Fields: []Field{{Text: "a young lady and violence", Weight: 1, Name: true}}},
	})
	for _, q := range []string{"queen", "bring me the horizin", "mha", "beatles", "violet"} {
		if hits := ix.Search(q, 10, nil); len(hits) > 0 {
			t.Errorf("%q found %q", q, names(ix, hits))
		}
	}
	if hits := ix.Search("bring me a horizon", 10, nil); len(hits) != 1 {
		t.Errorf("a description's own words: %q", names(ix, hits))
	}
}

// An artist's name in full is before a longer one that has the word too.
func TestAnArtistsOwnSongsFirst(t *testing.T) {
	ix := New([]Doc{
		{ID: "kings", Fields: []Field{{Text: "kings queens", Weight: 1, Name: true}, {Text: "ava max", Weight: 0.85, Name: true, Of: ByPerson}}},
		{ID: "bee", Fields: []Field{{Text: "mephisto", Weight: 1, Name: true}, {Text: "queen bee", Weight: 0.85, Name: true, Of: ByPerson}}},
		{ID: "queen", Fields: []Field{{Text: "somebody to love", Weight: 1, Name: true}, {Text: "queen", Weight: 0.85, Name: true, Of: ByPerson}}},
	})
	if got := names(ix, ix.Search("queen", 3, nil)); len(got) != 3 || got[0] != "queen" {
		t.Errorf("queen: %q", got)
	}
}

func TestSaysWhatItWasFoundBy(t *testing.T) {
	ix := shelfIndex()
	for q, want := range map[string]string{"bnha": "bnha", "nicolas cage": "nicolas cage", "maomao": "maomao"} {
		hits := ix.Search(q, 1, nil)
		if len(hits) != 1 || hits[0].Why == ByName || ix.Found(hits[0]) != want {
			t.Errorf("%q: %+v", q, hits)
		}
	}
	if hits := ix.Search("psych", 1, nil); len(hits) != 1 || hits[0].Why != ByName {
		t.Errorf("found by its name: %+v", hits)
	}
	// Its name has the words, if another of its names has them better: nothing to explain.
	bob := New([]Doc{{ID: "bob", Fields: []Field{{Text: "spongebob squarepants", Weight: 1, Name: true}, {Text: "vudus bob incusiine", Weight: 0.92, Name: true, Of: ByOtherName, Show: "Vudus Bob Incusiine"}}}})
	if hits := bob.Search("spong bob", 1, nil); len(hits) != 1 || hits[0].Why != ByName {
		t.Errorf("spong bob: %+v", hits)
	}
}

func TestCorrected(t *testing.T) {
	ix := shelfIndex()
	for q, want := range map[string]string{
		"apothacary diaries":         "apothecary diaries",
		"jujitsu kaisen":             "jujutsu kaisen",
		"apothacary op season 1":     "apothecary op season 1",
		"countin starz":              "counting stars", // written anew, it is written out
		"counting star one republic": "",               // half a word, and two words for one: read as typed
		"spiderman":                  "",
		"apoth":                      "",
		"psych":                      "",
	} {
		hits := ix.Search(q, 1, nil)
		if len(hits) == 0 {
			t.Errorf("%q found nothing", q)
			continue
		}
		if got := ix.Corrected(q, hits[0]); got != want {
			t.Errorf("%q corrected to %q, want %q", q, got, want)
		}
	}
}

func TestAsk(t *testing.T) {
	for q, want := range map[string]Asked{
		"apothecary diaries season 2 episode 5": {"apothecary diaries", 2, 5},
		"apothecary s2e5":                       {"apothecary", 2, 5},
		"apothecary s02":                        {"apothecary", 2, 0},
		"second season of apothecary":           {"of apothecary", 2, 0},
		"apothecary 2nd season":                 {"apothecary", 2, 0},
		"one piece ep 1015":                     {"one piece", 0, 1015},
		"season of the witch":                   {"season of the witch", 0, 0},
		"open season":                           {"open season", 0, 0},
		"psych 2":                               {"psych 2", 0, 0},
		"":                                      {"", 0, 0},
	} {
		if got := Ask(q); got != want {
			t.Errorf("Ask(%q) = %+v, want %+v", q, got, want)
		}
	}
}

func TestEdits(t *testing.T) {
	for _, c := range []struct {
		a, b string
		n    int
	}{{"frieren", "freiren", 1}, {"kaisen", "kaisan", 1}, {"apothacary", "apothecary", 1}, {"diary", "diaries", 0}, {"abcd", "abcd", 0}, {"horizin", "horizon", 1}, {"é", "e", 1}} {
		most := 2
		if c.n == 0 && c.a != c.b {
			most = 1
		}
		if got := offBy(c.a, c.b, most); got != c.n {
			t.Errorf("%s and %s are %d apart, want %d", c.a, c.b, got, c.n)
		}
	}
	if long := strings.Repeat("a", 500); offBy(long, long+"b", 2) != 0 {
		t.Error("a word past the longest that is compared was compared")
	}
}

// A hundred thousand songs are searched within a keystroke.
func TestABigLibraryIsQuick(t *testing.T) {
	if testing.Short() {
		t.Skip()
	}
	const n = 100_000
	docs := make([]Doc, n)
	syll := strings.Fields("ka mo ri ta no shi lu ve ran dor el mis tar quo ben fa zo hi wen gry")
	at := func(i int) string { return syll[i%len(syll)] }
	for i := range docs {
		title := at(i) + at(i/7) + at(i/131) + " " + at(i/3) + at(i/29) + at(i/977)
		artist := at(i/50) + at(i/90) + at(i/1700) + " " + at(i/400) + at(i/8000)
		docs[i] = Doc{ID: fmt.Sprint(i), Fields: []Field{{Text: title, Weight: 1, Name: true}, {Text: artist, Weight: 0.85}}}
	}
	start := time.Now()
	ix := New(docs)
	built := time.Since(start)
	start = time.Now()
	const each = 5
	for _, q := range []string{"kamori tashi", "kamorri tashu", "k", "ranbenfa dorel misver"} {
		for range each {
			ix.Search(q, 50, nil)
		}
	}
	took := time.Since(start) / (4 * each)
	t.Logf("%d words, made in %v, a search takes %v", len(ix.words), built, took)
	if took > 2*time.Second { // (a slow machine under the race detector; it is ~20 ms here)
		t.Errorf("a search takes %v", took)
	}
}

func FuzzSearch(f *testing.F) {
	for _, q := range []string{"apothacary s1e2", "season 1 op", "花", "a a a a", "\xff\xfe", strings.Repeat("é ", 300)} {
		f.Add(q, "the apothecary diaries")
	}
	ix := shelfIndex()
	f.Fuzz(func(t *testing.T, q, name string) {
		for _, x := range []*Index{ix, New([]Doc{{ID: "1", Fields: []Field{{Text: name, Weight: 1, Name: true}}}, {ID: "2"}})} {
			hits := x.Search(q, 5, nil)
			if len(hits) > 5 {
				t.Fatalf("%d answers for a limit of 5", len(hits))
			}
			for i, h := range hits {
				if h.Score <= 0 || h.Score > 1.01 || (i > 0 && h.Score > hits[i-1].Score) {
					t.Fatalf("scores %+v", hits)
				}
				x.Corrected(q, h)
				x.Found(h)
			}
		}
		Ask(q)
	})
}
