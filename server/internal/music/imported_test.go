package music

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/store"
)

// An entry of a Takeout's history file is read as what was played, where, by whom and
// when; what cannot be a listen is left out and counted.
func TestReadTakeout(t *testing.T) {
	raw := []json.RawMessage{
		// The music service's own entry of a song: the channel is "<artist> - Topic".
		json.RawMessage(`{"header":"YouTube Music","title":"Watched Shrek","titleUrl":"https://music.youtube.com/watch?v=abcdefghijk","subtitles":[{"name":"Joost - Topic","url":"https://www.youtube.com/channel/x"}],"time":"2024-03-01T12:34:56.789Z","products":["YouTube"]}`),
		// The main site's.
		json.RawMessage(`{"header":"YouTube","title":"Watched Song (Official Video)","titleUrl":"https://www.youtube.com/watch?v=ABCDEFGHIJ_","subtitles":[{"name":"ArtistVEVO"}],"time":"2024-03-01T13:00:00Z"}`),
		// An advertisement.
		json.RawMessage(`{"header":"YouTube","title":"Watched Buy this","titleUrl":"https://www.youtube.com/watch?v=aaaaaaaaaaa","time":"2024-03-01T13:01:00Z","details":[{"name":"From Google Ads"}]}`),
		// A removed video: no address.
		json.RawMessage(`{"header":"YouTube","title":"Watched a video that has been removed","time":"2024-03-01T13:02:00Z"}`),
		// A private one: named by its address.
		json.RawMessage(`{"header":"YouTube Music","title":"Watched https://music.youtube.com/watch?v=bbbbbbbbbbb","titleUrl":"https://music.youtube.com/watch?v=bbbbbbbbbbb","time":"2024-03-01T13:03:00Z"}`),
		// No time; another product; an address with no video; not an entry at all.
		json.RawMessage(`{"header":"YouTube Music","title":"Watched X","titleUrl":"https://music.youtube.com/watch?v=ccccccccccc"}`),
		json.RawMessage(`{"header":"Google Play Music","title":"Listened to X","titleUrl":"https://music.youtube.com/watch?v=ddddddddddd","time":"2024-03-01T13:04:00Z"}`),
		json.RawMessage(`{"header":"YouTube","title":"Watched X","titleUrl":"https://www.youtube.com/watch?v=short","time":"2024-03-01T13:05:00Z"}`),
		json.RawMessage(`"not an entry"`),
	}
	got, skipped := ReadTakeout(raw)
	if skipped != 7 || len(got) != 2 {
		t.Fatalf("read %d, skipped %d: %+v", len(got), skipped, got)
	}
	want := store.MusicImportedEntry{Service: "music", Video: "abcdefghijk", Title: "Shrek", Artist: "Joost", At: time.Date(2024, 3, 1, 12, 34, 56, 789000000, time.UTC)}
	if got[0] != want {
		t.Errorf("the music service's entry: %+v, want %+v", got[0], want)
	}
	if got[1].Service != "video" || got[1].Video != "ABCDEFGHIJ_" || got[1].Title != "Song (Official Video)" || got[1].Artist != "ArtistVEVO" {
		t.Errorf("the main site's entry: %+v", got[1])
	}
	// A title past its length is cut on a whole character.
	long := "x" + strings.Repeat("é", importedTitleMax) // (the limit falls inside an "é")
	b, _ := json.Marshal(map[string]any{"header": "YouTube Music", "title": "Watched " + long, "titleUrl": "https://music.youtube.com/watch?v=abcdefghijk", "time": "2024-03-01T12:00:00Z"})
	if got, _ := ReadTakeout([]json.RawMessage{b}); len(got) != 1 || len(got[0].Title) > importedTitleMax || !strings.HasPrefix(long, got[0].Title) || !utf8.ValidString(got[0].Title) {
		t.Errorf("a long title: %d bytes", len(got[0].Title))
	}
}

// An entry is matched to a song of the library by its title and artist, forgiving what
// one site or the other adds to a title, and never by its title alone.
func TestImportedEntriesAreMatchedToSongs(t *testing.T) {
	m := newMatcher([]store.MusicTrackToMatch{
		{ID: "shrek", Title: "Shrek", Artist: "Joost", Credits: []string{"Joost"}},
		{ID: "home-a", Title: "Home", Artist: "Artist A", Credits: []string{"Artist A"}},
		{ID: "remaster", Title: "Old Song (Remastered 2011)", Artist: "The Band", Credits: []string{"The Band"}},
		{ID: "guest", Title: "Duet (feat. Guest Star)", Artist: "Lead", Credits: []string{"Lead", "Guest Star"}},
		{ID: "dragons", Title: "Believer", Artist: "Imagine Dragons", Credits: []string{"Imagine Dragons"}},
		{ID: "accents", Title: "Fryslân", Artist: "Björk", Credits: []string{"Björk"}},
		{ID: "dash", Title: "Here Comes The Sun - Remastered 2009", Artist: "The Beatles", Credits: []string{"The Beatles"}},
		{ID: "feat", Title: "Outside feat. Someone", Artist: "Lead Two", Credits: []string{"Lead Two", "Someone"}},
	})
	for _, c := range []struct{ title, artist, want string }{
		{"Shrek", "Joost", "shrek"},                                          // the music service's own entry
		{"shrek", "JOOST", "shrek"},                                          // as folded
		{"Home", "Artist A", "home-a"},                                       //
		{"Home", "Artist B", ""},                                             // another's "Home"
		{"Old Song", "The Band", "remaster"},                                 // the library's title says more
		{"Old Song (Official Audio)", "The Band", "remaster"},                // the site's says more
		{"Duet", "Lead", "guest"},                                            // a guest in the library's title
		{"Duet", "Guest Star", "guest"},                                      // under the guest's own channel
		{"Believer (Official Music Video)", "ImagineDragonsVEVO", "dragons"}, // a channel's name run together
		{"Imagine Dragons - Believer (Lyrics)", "Some Label", "dragons"},     // "Artist - Title" on a stranger's channel
		{"Lead & Guest Star - Duet", "Music Channel", "guest"},               // two artists named
		{"Fryslan", "Bjork", "accents"},                                      // without the accents
		{"Here Comes The Sun", "The Beatles", "dash"},
		{"Outside", "Lead Two", "feat"}, // a guest named after "feat." with no brackets                        // a version after a dash
		{"Believer", "", ""},            // no artist: never by the title alone
		{"Something Else", "Joost", ""}, //
	} {
		if got := m.match(c.title, c.artist); got != c.want {
			t.Errorf("%q by %q: %q, want %q", c.title, c.artist, got, c.want)
		}
	}
}

// Takeout says when a song began, not how long it played: one followed by the next before
// it could be a listen (half of it or four minutes) is not one. A song of the main site is
// not counted unless the profile asked for those. A listen stays one.
func TestImportedEntriesAreListensWhenTheyPlayedLongEnough(t *testing.T) {
	m := newMatcher([]store.MusicTrackToMatch{
		{ID: "short", Title: "Short", Artist: "A", DurationMs: 200_000}, // a listen at 100 s
		{ID: "long", Title: "Long", Artist: "A", DurationMs: 900_000},   // a listen at 4 minutes
	})
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	at := func(s int) time.Time { return t0.Add(time.Duration(s) * time.Second) }
	entries := []store.MusicImportedEntry{
		{Service: "music", Title: "Short", Artist: "A", At: at(0)},                                                   // next at 60 s: skipped
		{Service: "music", Title: "Short", Artist: "A", At: at(60)},                                                  // next at 170 s: a listen
		{Service: "music", Title: "Long", Artist: "A", At: at(170)},                                                  // next at 400 s (230 s): skipped
		{Service: "music", Title: "Long", Artist: "A", At: at(400)},                                                  // next at 700 s (300 s): a listen
		{Service: "music", Title: "Nothing", Artist: "Z", At: at(700)},                                               // no such song
		{Service: "video", Title: "Short", Artist: "A", At: at(1000)},                                                // the main site
		{Service: "music", Title: "Long", Artist: "A", At: at(1200), Outcome: store.ImportedListen, TrackID: "long"}, // a listen already (by today's look it would be too short)
		{Service: "music", Title: "Long", Artist: "A", At: at(1400)},                                                 // the last: a listen
	}
	outcomes := func(changed []store.MusicImportedEntry) map[time.Time]string {
		out := map[time.Time]string{}
		for _, e := range changed {
			out[e.At] = e.TrackID + ":" + e.Outcome
		}
		return out
	}
	got := outcomes(m.settleImported(entries, false))
	for s, want := range map[int]string{0: "short:short", 60: "short:listen", 170: "long:short", 400: "long:listen", 1000: "short:other", 1400: "long:listen"} {
		if got[at(s)] != want {
			t.Errorf("the entry at %d s: %q, want %q", s, got[at(s)], want)
		}
	}
	if _, ok := got[at(700)]; ok {
		t.Errorf("an entry that stays as it was is written again: %q", got[at(700)])
	}
	if _, ok := got[at(1200)]; ok {
		t.Error("a listen was looked at again")
	}
	if got := outcomes(m.settleImported(entries, true)); got[at(1000)] != "short:listen" {
		t.Errorf("the main site's song, asked for: %q", got[at(1000)])
	}
}

// What an import comes to, against the library of a scan: the listens are counted once
// however often the file is read, the songs not in the library are listed by how often
// they were played, a song that comes later takes its listens at the next scan, and the
// import can be taken back.
func TestAnImportedHistoryBecomesListens(t *testing.T) {
	l := newTestLib(t)
	l.put("Joost/Shrek.mp3", song{tags: tags("title", "Shrek", "artist", "Joost"), seconds: 120})
	l.scan(false)
	shrek := l.tracks()[0].ID
	l.markHeard(shrek, 1) // a listen of the player's own (and a heart)
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	entry := func(min int, title, artist string) store.MusicImportedEntry {
		return store.MusicImportedEntry{Service: "music", Video: "v" + title[:1] + "aaaaaaaaa", Title: title, Artist: artist, At: t0.Add(time.Duration(min) * time.Minute)}
	}
	history := []store.MusicImportedEntry{
		entry(0, "Shrek", "Joost"), entry(5, "Shrek", "Joost"), entry(10, "Gone", "Nobody"),
		entry(15, "Later Song", "Joost"), entry(20, "Gone", "Nobody"), entry(25, "Shrek", "Joost"),
	}
	importIt := func() int {
		t.Helper()
		if _, err := l.st.SaveMusicImported(l.ctx, l.scope, history); err != nil {
			t.Fatal(err)
		}
		n, err := l.svc.MatchImported(l.ctx, l.scope)
		if err != nil {
			t.Fatal(err)
		}
		return n
	}
	if n := importIt(); n != 3 {
		t.Errorf("listens counted: %d, want 3", n)
	}
	if n := importIt(); n != 0 {
		t.Errorf("the same file read again counted %d more", n)
	}
	if got := l.tracks()[0].PlayCount; got != 4 {
		t.Errorf("Shrek's plays: %d, want 4 (one of the player's, three imported)", got)
	}
	sum, err := l.st.MusicImportSummaryOf(l.ctx, l.scope, 10)
	if err != nil {
		t.Fatal(err)
	}
	if sum.Entries != 6 || sum.Listens != 3 || sum.Missing != 3 || len(sum.Misses) != 2 || sum.Misses[0] != (store.MusicImportMiss{Title: "Gone", Artist: "Nobody", Plays: 2}) {
		t.Errorf("the summary: %+v", sum)
	}

	// The song comes: the next scan gives it its listen.
	l.put("Joost/Later Song.mp3", song{tags: tags("title", "Later Song", "artist", "Joost"), seconds: 120})
	l.scan(false)
	l.svc.AfterScan(l.ctx, false, false)
	if got := l.track("Later Song").PlayCount; got != 1 {
		t.Errorf("the song that came later has %d plays, want 1", got)
	}

	// Taken back: the player's own listen stays, the imported ones go.
	n, err := l.st.ForgetMusicImported(l.ctx, l.scope)
	if err != nil || n != 4 {
		t.Fatalf("taken back: %d listens, %v", n, err)
	}
	if got := l.track("Shrek").PlayCount; got != 1 {
		t.Errorf("Shrek's plays after the import was taken back: %d, want 1", got)
	}
	if got := l.track("Later Song").PlayCount; got != 0 {
		t.Errorf("the later song's plays after the import was taken back: %d, want 0", got)
	}
	if left, _ := l.st.MusicPlayCount(l.ctx, l.scope, shrek); left != 1 {
		t.Errorf("Shrek's listens in the log: %d, want 1", left)
	}
	if sum, _ := l.st.MusicImportSummaryOf(l.ctx, l.scope, 10); sum.Entries != 0 {
		t.Errorf("entries left: %+v", sum)
	}
}
