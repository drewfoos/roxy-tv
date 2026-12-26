package search

import (
	"strings"
	"unicode/utf8"
)

// Corrected is the query with its misspelled words written as the hit has them
// ("apothacary diaries" -> "apothecary diaries"), or "" when none of its words had to be
// read otherwise than it was typed. Half a word is not a misspelled one.
func (ix *Index) Corrected(query string, h Hit) string {
	terms := ix.terms(query)
	changed := false
	out := make([]string, 0, len(terms))
	for k, t := range terms {
		best, as, full := 0.0, "", t.text
		plain := t.soft
		for _, f := range ix.docs[h.Doc].Fields {
			if plain {
				break
			}
			parts := strings.Fields(f.Text)
			for i, p := range parts {
				w := word{text: p, runes: utf8.RuneCountInString(p), mask: letters(p)}
				if ix.fit(t, &w, false, k == len(terms)-1) > 0 {
					plain = true
					if k < len(terms)-1 && strings.HasPrefix(p, t.text) {
						full = p
					}
					break
				}
				if f.Weight < joinedFrom {
					continue // (as in look: near a word of a description is near nothing)
				}
				if v := ix.fit(t, &w, true, k == len(terms)-1); v > best {
					best, as = v, p
				}
				if i+1 < len(parts) {
					j := p + parts[i+1]
					jw := word{text: j, runes: utf8.RuneCountInString(j), mask: letters(j)}
					if j == t.text {
						plain = true
						break
					}
					if v := ix.fit(t, &jw, true, k == len(terms)-1) * fitJoined; v > best {
						best, as = v, p+" "+parts[i+1]
					}
				}
			}
		}
		if plain || best == 0 {
			out = append(out, full)
			continue
		}
		changed = true
		out = append(out, as)
	}
	if !changed {
		return ""
	}
	return strings.Join(out, " ") // (written anew, a word that was left short is written out)
}
