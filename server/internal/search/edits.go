package search

import "math/bits"

func differ(a, b uint64) int       { return bits.OnesCount64(a ^ b) }
func differOneWay(a, b uint64) int { return bits.OnesCount64(a &^ b) }

// maxWord is the longest word whose letters are compared one by one; a longer one is found
// as it is written or not at all.
const maxWord = 48

// offBy says how many edits apart two words are (a letter changed, added, left out, or two
// neighbours swapped), 0 when they are more than most.
func offBy(a, b string, most int) int { return edits(a, b, most, false) }

// offByStart is offBy for the beginning of b that is nearest to a.
func offByStart(a, b string, most int) int { return edits(a, b, most, true) }

func edits(as, bs string, most int, start bool) int {
	var ab, bb [maxWord]rune
	a, ok := runesOf(as, ab[:0])
	if !ok {
		return 0
	}
	b, ok := runesOf(bs, bb[:0])
	if !ok {
		return 0
	}
	if start && len(b) > len(a)+most {
		b = b[:len(a)+most]
	}
	var r0, r1, r2 [maxWord + 1]int // the row two above, the one above, this one
	two, above, row := r0[:len(b)+1], r1[:len(b)+1], r2[:len(b)+1]
	for j := range above {
		above[j] = j
	}
	for i := 1; i <= len(a); i++ {
		row[0] = i
		low := i
		for j := 1; j <= len(b); j++ {
			c := 1
			if a[i-1] == b[j-1] {
				c = 0
			}
			v := min(above[j]+1, row[j-1]+1, above[j-1]+c)
			if i > 1 && j > 1 && a[i-1] == b[j-2] && a[i-2] == b[j-1] {
				v = min(v, two[j-2]+1)
			}
			row[j] = v
			low = min(low, v)
		}
		if low > most {
			return 0
		}
		two, above, row = above, row, two
	}
	n := above[len(b)]
	if start {
		for _, v := range above {
			n = min(n, v)
		}
	}
	if n > most {
		return 0
	}
	return n
}

func runesOf(s string, buf []rune) ([]rune, bool) {
	for _, r := range s {
		if len(buf) == maxWord {
			return nil, false
		}
		buf = append(buf, r)
	}
	return buf, true
}
