package music

import (
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// mixPool: ten artists of ten songs. a0 to a4 play rock in the 1990s, a5 to a9 pop in the 2010s.
func mixPool() []RadioSong {
	var pool []RadioSong
	for a := 0; a < 10; a++ {
		genre, year := "rock", 1990
		if a >= 5 {
			genre, year = "pop", 2010
		}
		for n := 0; n < 10; n++ {
			pool = append(pool, rs(fmt.Sprintf("a%d-%d", a, n), fmt.Sprintf("a%d", a), year+n, genre))
		}
	}
	return pool
}

var mixTestNames = mixNames{artist: strings.ToUpper, genre: strings.ToUpper}

func mixByID(mixes []Mix, id string) *Mix {
	for i := range mixes {
		if mixes[i].ID == id {
			return &mixes[i]
		}
	}
	return nil
}

func TestMixesFollowWhatIsListenedTo(t *testing.T) {
	now := time.Date(2026, 12, 30, 12, 0, 0, 0, time.UTC)
	plays := map[string]store.MusicPlayed{}
	for n := 0; n < 10; n++ {
		plays[fmt.Sprintf("a7-%d", n)] = store.MusicPlayed{Plays: 30, LastAt: now.Add(-24 * time.Hour)}
		plays[fmt.Sprintf("a2-%d", n)] = store.MusicPlayed{Plays: 9, LastAt: now.Add(-100 * 24 * time.Hour)} // left alone since
		plays[fmt.Sprintf("a3-%d", n)] = store.MusicPlayed{Plays: 1, LastAt: now.Add(-100 * 24 * time.Hour)} // heard once: not one to go back to
	}
	lately := []string{"a7-3", "a7-1", "a7-0", "a7-2", "a7-4", "a7-5", "a7-6", "a7-7"}
	mixes := mixesOf(mixPool(), plays, lately, mixTestNames, now, 1)

	// What is played now first, then one of each kind before a second of any.
	var kinds []string
	for _, m := range mixes {
		kinds = append(kinds, m.Kind)
		if len(m.Songs) < mixLeast || len(m.Songs) > mixLength {
			t.Errorf("%s has %d songs", m.ID, len(m.Songs))
		}
		seen := map[string]bool{}
		for _, id := range m.Songs {
			if seen[id] {
				t.Errorf("%s has %s twice", m.ID, id)
			}
			seen[id] = true
		}
	}
	if got, want := strings.Join(kinds[:7], " "), "repeat artist genre rewind decade unheard artist"; got != want {
		t.Errorf("the mixes are %q, want %q", got, want)
	}
	if got := strings.Join(mixByID(mixes, "repeat").Songs, " "); got != strings.Join(lately, " ") {
		t.Errorf("on repeat: %s", got)
	}
	if mixes[1].ID != "artist-a7" || mixes[2].ID != "genre-pop" || mixes[4].ID != "decade-2010" {
		t.Errorf("not around what is played most: %s, %s, %s", mixes[1].ID, mixes[2].ID, mixes[4].ID)
	}
	rewind := mixByID(mixes, "rewind")
	if len(rewind.Songs) != 10 {
		t.Errorf("rewind has %d songs, want a2's ten", len(rewind.Songs))
	}
	for _, id := range rewind.Songs {
		if !strings.HasPrefix(id, "a2-") {
			t.Errorf("rewind has %s", id)
		}
	}
	for _, id := range mixByID(mixes, "unheard").Songs {
		if plays[id].Plays > 0 {
			t.Errorf("never played has %s, played %d times", id, plays[id].Plays)
		}
	}

	// The same day is the same mixes; another day's differ.
	same := func(a, b []Mix) bool { return fmt.Sprint(a) == fmt.Sprint(b) }
	if !same(mixes, mixesOf(mixPool(), plays, lately, mixTestNames, now, 1)) {
		t.Error("one day, two sets of mixes")
	}
	if same(mixes, mixesOf(mixPool(), plays, lately, mixTestNames, now, 2)) {
		t.Error("the next day has the same mixes")
	}
}

// One artist's catalog is not a genre's mix: no more than a fifth of it while there are others.
func TestAMixIsNotOneArtist(t *testing.T) {
	pool := mixPool()
	plays := map[string]store.MusicPlayed{}
	for n := 0; n < 60; n++ {
		id := fmt.Sprintf("big-%d", n)
		pool = append(pool, rs(id, "big", 2015, "pop"))
		plays[id] = store.MusicPlayed{Plays: 50}
	}
	m := mixByID(mixesOf(pool, plays, nil, mixTestNames, time.Now(), 3), "genre-pop")
	big := 0
	for _, id := range m.Songs {
		if strings.HasPrefix(id, "big-") {
			big++
		}
	}
	if big != mixLength/5 {
		t.Errorf("%d of %d songs are by one artist", big, len(m.Songs))
	}
}

func TestMixesOfASmallOrUnheardLibrary(t *testing.T) {
	if got := mixesOf(mixPool()[:5], nil, nil, mixTestNames, time.Now(), 1); len(got) != 0 {
		t.Errorf("five songs made %d mixes", len(got))
	}
	// Nothing played yet: mixes of what is there, but none that says "never played" (all of it is).
	for _, m := range mixesOf(mixPool(), nil, nil, mixTestNames, time.Now(), 1) {
		if m.Kind == "unheard" || m.Kind == "repeat" || m.Kind == "rewind" {
			t.Errorf("a library nobody played has %q", m.ID)
		}
	}
}
