// Package search finds things by words as people type them: in any order, with a word too
// many, a letter wrong, a word half typed, or the name in another language. It knows nothing
// of the database: it is given documents (a title, a song, an artist), each with a few texts
// that name or describe it, and answers with those that fit a query best, best first.
//
// An Index is made once and never changed, so any number of requests may use it together.
// It holds every distinct word of the library once, with the documents it stands in. A
// query's words are compared with those words (a hundred thousand songs have some tens of
// thousands), never with the documents.
package search

import (
	"cmp"
	"math"
	"slices"
	"strings"
	"unicode"
	"unicode/utf8"
)

// Field is one text of a document. Weight says how much a word found in it counts, from
// 1 (its name) down to a little (a description).
type Field struct {
	Text   string // folded (see Fold in the music package): lower case, no accents or punctuation
	Weight float64
	Name   bool   // it names the document (or who made it): a query that is the whole of it, or its beginning, comes first
	Of     Why    // what it is, for a client that says why something was found
	Show   string // the text as it is written, for the same
}

// Why is what a document was found by, where that is not plain from its name.
type Why uint8

const (
	ByName Why = iota
	ByOtherName
	ByPerson
	ByCharacter
	ByGenre
	ByText
)

// Doc is one thing that can be found.
type Doc struct {
	ID     string
	Fields []Field
}

// Hit is a document that fits a query.
type Hit struct {
	Doc   int     // its place in the documents the index was made of
	Score float64 // 0 to a little over 1
	// Why and Field: what the word of the query that counted least was found in, of those
	// its own name does not have (ByName when it has them all).
	Why   Why
	Field int
}

// Limits of a query: what comes after them is not looked for.
const (
	MaxQueryBytes = 200
	MaxQueryWords = 12
)

type posting struct {
	doc    int32
	field  uint8
	weight uint8 // Field.Weight in 255ths
	joined bool  // two words of the text written as one ("one republic" for "onerepublic")
}

type word struct {
	text  string
	runes int
	mask  uint64 // which letters it has: two words an edit apart differ in two at most
	posts []posting
	docs  int // how many documents have it as a word of their own
}

type name struct {
	text   string
	weight float64
}

// Index is a set of documents made ready to be searched.
type Index struct {
	docs  []Doc
	names [][]name // each document's names, for "the whole name" and "begins with"
	words []word   // sorted by text
	at    map[string]int
}

// New makes an index of the documents. Field texts must be folded.
func New(docs []Doc) *Index {
	ix := &Index{docs: docs, names: make([][]name, len(docs)), at: map[string]int{}}
	add := func(text string, p posting) {
		i, ok := ix.at[text]
		if !ok {
			i = len(ix.words)
			ix.at[text] = i
			ix.words = append(ix.words, word{text: text, runes: utf8.RuneCountInString(text), mask: letters(text)})
		}
		w := &ix.words[i]
		if n := len(w.posts); n > 0 && w.posts[n-1].doc == p.doc && w.posts[n-1].field == p.field && w.posts[n-1].joined == p.joined {
			return // the same word again in the same text
		}
		if !p.joined && (len(w.posts) == 0 || w.posts[len(w.posts)-1].doc != p.doc) {
			w.docs++
		}
		w.posts = append(w.posts, p)
	}
	for d, doc := range docs {
		for f, field := range doc.Fields {
			if f > math.MaxUint8 {
				break
			}
			p := posting{doc: int32(d), field: uint8(f), weight: uint8(math.Round(clamp(field.Weight) * 255))}
			parts := strings.Fields(field.Text)
			for i, t := range parts {
				add(t, p)
				if n, ok := numerals[t]; ok {
					add(n, p)
				}
				if field.Weight >= joinedFrom && i+1 < len(parts) {
					j := p
					j.joined = true
					add(t+parts[i+1], j)
				}
			}
			if field.Name && field.Text != "" {
				ix.names[d] = append(ix.names[d], name{strings.Join(parts, " "), clamp(field.Weight)})
			}
		}
	}
	slices.SortFunc(ix.words, func(a, b word) int { return strings.Compare(a.text, b.text) })
	for i := range ix.words {
		ix.at[ix.words[i].text] = i
	}
	return ix
}

// Len is how many documents the index holds.
func (ix *Index) Len() int { return len(ix.docs) }

// ID is a hit's document's id.
func (ix *Index) ID(h Hit) string { return ix.docs[h.Doc].ID }

// Found is the text a hit was found by (see Hit.Why), as it is written.
func (ix *Index) Found(h Hit) string { return ix.docs[h.Doc].Fields[h.Field].Show }

// joinedFrom: only names are also kept with two words written as one; a description would
// double the index for nothing.
const joinedFrom = 0.5

// numerals: a season or a sequel is written either way ("Rocky II", "rocky 2").
var numerals = map[string]string{
	"ii": "2", "iii": "3", "iv": "4", "vi": "6", "vii": "7", "viii": "8", "ix": "9",
	"2": "ii", "3": "iii", "4": "iv", "6": "vi", "7": "vii", "8": "viii", "9": "ix",
}

// soft words say little: they help one thing past another that also fits, and are never
// missed. (Words of what is asked FOR, "the opening of …", as well as the small ones.)
var soft = func() map[string]bool {
	m := map[string]bool{}
	for _, w := range strings.Fields(`a an the and or of in on at to for from by with is it s that this my me
		song songs music track album artist band lyrics official video audio hd
		show shows series anime movie movies film films tv season seasons episode episodes ep eps part cour
		op ed opening ending openings endings intro outro theme ost soundtrack
		one where what who when watch play find feat ft featuring vs
		dub dubbed sub subbed subs english eng full new latest`) {
		m[w] = true
	}
	return m
}()

// term is one word of a query.
type term struct {
	text  string
	runes int
	mask  uint64
	need  float64 // how much the query loses without it
	soft  bool
}

// How well a word of the library fits a word of the query (1: it is that word).
const (
	fitPrefix = 0.92 // the beginning of it ("apoth"), at best
	fitPlural = 0.90 // but for its last s
	fitJoined = 0.95 // two words written as one, or one as two
	fitInside = 0.60 // somewhere in it
	fitOneOff = 0.78 // a letter wrong, missing, too many, or two the wrong way round
	fitTwoOff = 0.62
)

const (
	softNeed = 0.12
	// enough of a query that must be found, once letters may be wrong and words too many.
	enough = 0.55
	// A result this much weaker than the best one is not what was meant.
	besideBest = 0.62
	// With words of the query missing, what is left must be worth this much, and found in
	// names: two small words of a description are no answer.
	partly = 0.35
	// weak: the best plain result was found only in descriptions, or names of people: look
	// for a name with a letter wrong as well.
	weak = 0.7
)

// Search answers a query (folded) with at most limit documents, best first; keep says
// which documents may be answered (nil: any).
func (ix *Index) Search(query string, limit int, keep func(doc int) bool) []Hit {
	terms := ix.terms(query)
	if len(terms) == 0 || limit <= 0 {
		return nil
	}
	whole := joinTerms(terms)
	// First as typed: every word that says something is there, spelled so. Only when that
	// finds nothing, or nothing by its name, may letters be wrong and words be missing: a
	// search that is right is never watered down with what is only near it.
	hits := ix.look(terms, whole, false, keep)
	if len(hits) == 0 || hits[0].Score < weak {
		loose := ix.look(terms, whole, true, keep)
		hits = better(hits, loose)
	}
	if len(hits) == 0 {
		return nil
	}
	floor := hits[0].Score * besideBest
	n := 0
	for n < len(hits) && n < limit && hits[n].Score >= floor {
		n++
	}
	return hits[:n]
}

// terms splits a query into its words and says what each is worth.
func (ix *Index) terms(query string) []term {
	parts := strings.Fields(cut(query))
	if len(parts) > MaxQueryWords {
		parts = parts[:MaxQueryWords]
	}
	var out []term
	hard := false
	for i, t := range parts {
		if slices.Contains(parts[:i], t) {
			continue
		}
		tm := term{text: t, runes: utf8.RuneCountInString(t), mask: letters(t)}
		// "season 1", "part 2": the number belongs to the word before it.
		numbered := i > 0 && isNumber(t) && (soft[parts[i-1]] && !isNumber(parts[i-1]) && countable[parts[i-1]])
		tm.soft = soft[t] || numbered || seasonCode(t)
		tm.need = ix.rarity(t)
		if tm.soft {
			tm.need = softNeed
		} else {
			hard = true
		}
		out = append(out, tm)
	}
	if !hard { // "the one", "it", "2 op": then its small words are what is looked for
		for i := range out {
			out[i].soft = false
			out[i].need = ix.rarity(out[i].text)
		}
	}
	return out
}

var countable = map[string]bool{"season": true, "seasons": true, "episode": true, "episodes": true, "ep": true, "part": true, "cour": true, "op": true, "ed": true, "opening": true, "ending": true}

// rarity is what a word is worth: 1 for one few documents have (or none), less for one
// that is everywhere.
func (ix *Index) rarity(t string) float64 {
	i, ok := ix.at[t]
	if !ok || len(ix.docs) < 2 {
		return 1
	}
	share := float64(ix.words[i].docs) / float64(len(ix.docs))
	return 1 - 0.6*math.Sqrt(clamp(share))
}

// found is what one document has of a query so far.
type found struct {
	fit   [MaxQueryWords]float32 // how well its best word fits each term, times its field's weight
	plain [MaxQueryWords]float32 // the same without the field's weight
	field [MaxQueryWords]uint8
	named uint32 // which terms its own name has, however well another text fits them
}

func (ix *Index) look(terms []term, whole string, loose bool, keep func(int) bool) []Hit {
	all := map[int32]*found{}
	note := func(p posting, k int, fit float64) {
		if keep != nil && !keep(int(p.doc)) {
			return
		}
		f := all[p.doc]
		if f == nil {
			f = &found{}
			all[p.doc] = f
		}
		if ix.docs[p.doc].Fields[p.field].Of == ByName {
			f.named |= 1 << k
		}
		if v := float32(fit * float64(p.weight) / 255); v > f.fit[k] {
			f.fit[k], f.plain[k], f.field[k] = v, float32(fit), p.field
		}
	}
	for k, t := range terms {
		for i := range ix.words {
			w := &ix.words[i]
			fit := ix.fit(t, w, loose, k == len(terms)-1)
			if fit <= 0 {
				continue
			}
			misspelled := loose && ix.fit(t, w, false, k == len(terms)-1) == 0
			for _, p := range w.posts {
				v := fit
				if p.joined {
					if w.text != t.text && !misspelled {
						continue // a part of two joined words is found as a part of one of them
					}
					v *= fitJoined
				}
				if misspelled && (float64(p.weight)/255 < joinedFrom || t.runes < halfFrom && ix.docs[p.doc].Fields[p.field].Of == ByOtherName) {
					continue // near a word of a description, or a short one of another language, is near nothing
				}
				note(p, k, v)
			}
		}
	}
	// Two words of the query that are one in the library ("one republic" for OneRepublic).
	for k := 0; k+1 < len(terms); k++ {
		j := term{text: terms[k].text + terms[k+1].text}
		j.runes, j.mask = terms[k].runes+terms[k+1].runes, terms[k].mask|terms[k+1].mask
		if j.runes < 4 {
			continue
		}
		for i := range ix.words {
			w := &ix.words[i]
			fit := ix.fit(j, w, loose, k+1 == len(terms)-1)
			if fit < fitTwoOff {
				continue
			}
			for _, p := range w.posts {
				if !p.joined && float64(p.weight)/255 >= joinedFrom {
					note(p, k, fit*fitJoined)
					note(p, k+1, fit*fitJoined)
				}
			}
		}
	}
	total := 0.0
	for _, t := range terms {
		total += t.need
	}
	hits := make([]Hit, 0, min(len(all), 256))
	for d, f := range all {
		sum, have, named, missing := 0.0, 0.0, false, false
		hit := Hit{Doc: int(d)}
		worst, least := 2.0, 2.0
		for k, t := range terms {
			if f.fit[k] <= 0 {
				if !loose && !t.soft {
					have = -1
					break
				}
				missing = missing || !t.soft
				continue
			}
			sum += t.need * float64(f.fit[k])
			have += t.need * float64(f.plain[k])
			if !t.soft {
				named = true
				fd := ix.docs[d].Fields[f.field[k]]
				worst = min(worst, fd.Weight)
				if f.named&(1<<k) == 0 && fd.Weight < least {
					least, hit.Why, hit.Field = fd.Weight, fd.Of, int(f.field[k])
				}
			}
		}
		if have < 0 || !named || (loose && have/total < enough) {
			continue
		}
		hit.Score = sum/total*0.8 + 0.2*ix.nameFit(int(d), terms, whole)
		if missing && (hit.Score < partly || worst < joinedFrom) {
			continue
		}
		hits = append(hits, hit)
	}
	slices.SortFunc(hits, order)
	return hits
}

func order(a, b Hit) int {
	if c := cmp.Compare(b.Score, a.Score); c != 0 {
		return c
	}
	return cmp.Compare(a.Doc, b.Doc) // the order the documents were given in
}

// nameFit says how much of the document's name the query is: 1 for the whole of it, more
// for a beginning than for a word in the middle ("psych" is Psych before Psych 2).
func (ix *Index) nameFit(d int, terms []term, whole string) float64 {
	best := 0.0
	for _, n := range ix.names[d] {
		name, v := n.text, 0.0
		switch {
		case name == whole:
			v = 1
		case strings.HasPrefix(name, whole):
			v = 0.6 + 0.3*float64(len(whole))/float64(len(name))
		case strings.Contains(name, " "+whole):
			v = 0.5 + 0.3*float64(len(whole))/float64(len(name))
		default:
			// How many of the name's own words the query has.
			words := strings.Fields(name)
			has := 0
			for _, w := range words {
				for _, t := range terms {
					if t.text == w || (t.runes >= 3 && strings.HasPrefix(w, t.text)) || (t.runes >= fuzzyFrom && offBy(t.text, w, 1) == 1) {
						has++
						break
					}
				}
			}
			v = 0.6 * float64(has) / float64(len(words))
		}
		best = max(best, v*n.weight)
	}
	return best
}

// fuzzyFrom: a shorter word with a letter wrong is another word. halfFrom: the same for
// one that is also not typed to its end ("apoth" is not "anoth…"). twoFrom: the same for
// two letters wrong ("beatles" is not "battles").
const (
	fuzzyFrom = 4
	halfFrom  = 7
	twoFrom   = 8
)

// fit says how well a word of the library fits a word of the query, 0 not at all. last:
// it is the query's last word, which may not be typed to its end yet.
func (ix *Index) fit(t term, w *word, loose, last bool) float64 {
	if t.text == w.text {
		return 1
	}
	if t.runes < w.runes && strings.HasPrefix(w.text, t.text) {
		if w.runes == t.runes+1 && w.text[len(w.text)-1] == 's' {
			return fitPlural
		}
		if t.runes == 1 && !last && !wide(t.text) {
			return 0 // "a" is not every word that begins with it
		}
		v := fitPrefix - 0.2*(1-float64(t.runes)/float64(w.runes))
		if !last {
			v -= 0.05
		}
		return v
	}
	if t.runes == w.runes+1 && t.runes > 3 && t.text[len(t.text)-1] == 's' && t.text[:len(t.text)-1] == w.text {
		return fitPlural
	}
	if one, ok := strings.CutSuffix(t.text, "ys"); ok && loose && len(one) >= 3 && w.text == one+"ies" {
		return fitOneOff // "diarys"
	}
	if (t.runes >= 3 || wide(t.text)) && t.runes < w.runes && strings.Contains(w.text, t.text) {
		return fitInside
	}
	if !loose || t.runes < fuzzyFrom || isNumber(t.text) || isNumber(w.text) {
		return 0
	}
	most := 1
	if t.runes >= twoFrom {
		most = 2
	}
	// Two words an edit apart have the same letters but for two at most: tells nearly all
	// of them apart without looking at their order.
	if differ(t.mask, w.mask) > 2*most && !(w.runes > t.runes && differOneWay(t.mask, w.mask) <= most) {
		return 0
	}
	if d := w.runes - t.runes; d >= -most && d <= most {
		if n := offBy(t.text, w.text, most); n > 0 {
			return offFit(n, t.text, w.text)
		}
	}
	// Half typed AND a letter wrong ("apothacar"): against the word's beginning.
	if w.runes > t.runes && t.runes >= halfFrom {
		if n := offByStart(t.text, w.text, most); n > 0 {
			return offFit(n, t.text, w.text) * 0.92
		}
	}
	return 0
}

func offFit(n int, a, b string) float64 {
	v := fitOneOff
	if n > 1 {
		v = fitTwoOff
	}
	ra, _ := utf8.DecodeRuneInString(a)
	rb, _ := utf8.DecodeRuneInString(b)
	if ra != rb {
		v -= 0.1 // the first letter is the one people get right
	}
	return v
}

// better joins two answers to one query, each document with its better score.
func better(a, b []Hit) []Hit {
	at := make(map[int]int, len(a))
	out := slices.Clone(a)
	for i, h := range out {
		at[h.Doc] = i
	}
	for _, h := range b {
		if i, ok := at[h.Doc]; !ok {
			out = append(out, h)
		} else if h.Score > out[i].Score {
			out[i] = h
		}
	}
	slices.SortFunc(out, order)
	return out
}

func joinTerms(terms []term) string {
	parts := make([]string, len(terms))
	for i, t := range terms {
		parts[i] = t.text
	}
	return strings.Join(parts, " ")
}

func clamp(v float64) float64 { return min(1, max(0, v)) }

func cut(s string) string {
	if len(s) <= MaxQueryBytes {
		return s
	}
	n := MaxQueryBytes
	for n > 0 && !utf8.RuneStart(s[n]) {
		n--
	}
	return s[:n]
}

func isNumber(s string) bool {
	for _, r := range s {
		if !unicode.IsDigit(r) {
			return false
		}
	}
	return s != ""
}

// wide: written in a script that puts no spaces between words, so that a part of a "word"
// is a word ("花" in "花になって").
func wide(s string) bool {
	r, _ := utf8.DecodeRuneInString(s)
	return unicode.In(r, unicode.Han, unicode.Hiragana, unicode.Katakana, unicode.Hangul, unicode.Thai)
}

func letters(s string) uint64 {
	var m uint64
	for _, r := range s {
		switch {
		case r >= 'a' && r <= 'z':
			m |= 1 << (r - 'a')
		case r >= '0' && r <= '9':
			m |= 1 << (26 + r - '0')
		default:
			m |= 1 << (36 + uint32(r)%28)
		}
	}
	return m
}
