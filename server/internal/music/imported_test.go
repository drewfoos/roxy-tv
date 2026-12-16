package music

import (
	"encoding/json"
	"fmt"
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
		{ID: "plain", Title: "Twice", Artist: "Band", Credits: []string{"Band"}},
		{ID: "live", Title: "Twice (Live)", Artist: "Band", Credits: []string{"Band"}},
		{ID: "acoustic", Title: "Other Song (Acoustic)", Artist: "Band", Credits: []string{"Band"}},
		{ID: "unplugged", Title: "Other Song (Unplugged)", Artist: "Band", Credits: []string{"Band"}},
		{ID: "enemy-jid", Title: "Enemy", Artist: "Imagine Dragons, JID", Credits: []string{"Imagine Dragons", "JID"}},
		{ID: "enemy", Title: "Enemy", Artist: "Imagine Dragons", Credits: []string{"Imagine Dragons"}},
		{ID: "touch", Title: "Everytime We Touch", Artist: "Cascada", Credits: []string{"Cascada"}},
		{ID: "touch-aoki", Title: "Everytime We Touch", Artist: "Cascada x Steve Aoki", Credits: []string{"Cascada", "Steve Aoki"}},
		{ID: "inertia", Title: "INERTIA", Artist: "SawanoHiroyuki[nZk], Rei", Credits: []string{"SawanoHiroyuki[nZk]", "Rei"}},
		{ID: "legends", Title: "Legends Never Die (ft. Against The Current) [OFFICIAL AUDIO] | Worlds 2017 - League of Legends", Artist: "League of Legends", Credits: []string{"League of Legends"}},
		{ID: "misfit", Title: "Misfit Toys (from the series Arcane League of Legends)", Artist: "Pusha T", Credits: []string{"Pusha T"}},
		{ID: "kawaii", Title: "可愛くてごめん (feat. かぴ)", Artist: "HoneyWorks, capi", Credits: []string{"HoneyWorks", "capi"}},
		{ID: "echo-1", Title: "Echo (Live)", Artist: "Band", Credits: []string{"Band"}},
		{ID: "echo-2", Title: "Echo (Live) [Official]", Artist: "Band", Credits: []string{"Band"}},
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
		{"Outside", "Lead Two", "feat"},             // a guest named after "feat." with no brackets
		{"Twice", "Band", "plain"},                  // two recordings: the one the title names
		{"Twice (Live)", "Band", "live"},            //
		{"Twice (Official Video)", "Band", "plain"}, // what a site adds names no recording
		{"Twice [Live at Wembley]", "Band", ""},     // a recording the library does not have
		{"Other Song", "Band", ""},                  // two versions, neither named: none
		{"Other Song (Acoustic)", "Band", "acoustic"},
		{"Echo (Live) (HD)", "Band", ""}, // two the title does not tell apart: none
		// Found in a real history (2026-12-16):
		{"Everytime We Touch", "Cascada", "touch"},                                            // the one credited to Cascada alone
		{"Enemy", "Imagine Dragons", "enemy"},                                                 // (the one with a guest listed first in the library)
		{"Enemy", "Imagine Dragons & JID", "enemy-jid"},                                       //
		{"Everytime We Touch", "Steve Aoki", "touch-aoki"},                                    // the one that credits Steve Aoki
		{"INERTIA", "Hiroyuki SAWANO", "inertia"},                                             // the name's words in another order, run together
		{"INERTIA", "Hiroyuki Somebody", ""},                                                  //
		{"Legends Never Die", "League Of Legends", "legends"},                                 // what an upload adds after a bar
		{"Misfit Toys (from the series Arcane League of Legends)", "Release", "misfit"},       // a long title, one song's, under a name the library does not know
		{"Misfit Toys (from the series Arcane League of Legends)", "Joost", ""},               // under an artist the library knows: theirs, and not found
		{"Lemon Tree", "Release", ""},                                                         // a short title is many songs'
		{"Misfit Toys (from the series Arcane League of Legends)", "Samuel Kim", ""},          // under another's name: their cover
		{"Misfit Toys (from the series Arcane League of Legends) (Cover)", "Release", ""},     // (not the whole title)
		{"Legends Never Die (Remix)", "League Of Legends", ""},                                // a remix is another recording
		{"League of Legends - Legends Never Die (slowed down)", "DJ", ""},                     //
		{"Everytime We Touch", "Steve Aoki feat. Cascada", "touch-aoki"},                      // the first named is credited
		{"Everytime We Touch", "Somebody feat. Cascada", ""},                                  // the first named is no one of the song's
		{"Cascada & Steve Aoki - Everytime We Touch (Official Video)", "Label", "touch-aoki"}, // the one crediting both named
		{"可愛くてごめん (feat. かぴ)", "HoneyWorks meets Sphere", "kawaii"},                           // two artists in one name //                        // a version after a dash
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
		{Service: "music", Title: "Short", Artist: "A", At: at(0)},                                                     // next at 60 s: skipped
		{Service: "music", Title: "Short", Artist: "A", At: at(60)},                                                    // next at 170 s: a listen
		{Service: "music", Title: "Long", Artist: "A", At: at(170)},                                                    // next at 400 s (230 s): skipped
		{Service: "music", Title: "Long", Artist: "A", At: at(400)},                                                    // next at 700 s (300 s): a listen
		{Service: "music", Title: "Nothing", Artist: "Z", At: at(700)},                                                 // no such song
		{Service: "video", Title: "Short", Artist: "A", At: at(1000)},                                                  // the main site
		{Service: "music", Title: "Long", Artist: "A", At: at(1200), Outcome: store.ImportedListen, TrackID: "long"},   // a listen already (by today's look it would be too short)
		{Service: "video", Title: "Short", Artist: "A", At: at(1300), Outcome: store.ImportedListen, TrackID: "short"}, // the main site's, counted when it was asked for
		{Service: "music", Title: "Long", Artist: "A", At: at(1400)},                                                   // the newest: nothing says how long it played
	}
	outcomes := func(changed []store.MusicImportedEntry) map[time.Time]string {
		out := map[time.Time]string{}
		for _, e := range changed {
			out[e.At] = e.TrackID + ":" + e.Outcome
		}
		return out
	}
	got := outcomes(m.settleImported(entries, false))
	for s, want := range map[int]string{0: "short:short", 60: "short:listen", 170: "long:short", 400: "long:listen", 1000: "short:other", 1300: "short:other", 1400: "long:short"} {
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
	asked := outcomes(m.settleImported(entries, true))
	if asked[at(1000)] != "short:listen" {
		t.Errorf("the main site's song, asked for: %q", asked[at(1000)])
	}
	if _, ok := asked[at(1300)]; ok {
		t.Error("the main site's listen, still asked for, was looked at again")
	}
	// What the store is told it was: a listen taken back is named.
	for _, c := range m.settleImported(entries, false) {
		if c.At == at(1300) && (c.WasOutcome != store.ImportedListen || c.WasTrack != "short") {
			t.Errorf("the main site's listen no longer asked for: was %q %q", c.WasTrack, c.WasOutcome)
		}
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
	// (read two at a time: what is read in pages is settled as if read whole)
	was := importPage
	importPage = 2
	defer func() { importPage = was }()
	if n := importIt(); n != 2 {
		t.Errorf("listens counted: %d, want 2 (the newest entry says nothing of how long it played)", n)
	}
	if n := importIt(); n != 0 {
		t.Errorf("the same file read again counted %d more", n)
	}
	if got := l.tracks()[0].PlayCount; got != 3 {
		t.Errorf("Shrek's plays: %d, want 3 (one of the player's, two imported)", got)
	}
	sum, err := l.st.MusicImportSummaryOf(l.ctx, l.scope, 10)
	if err != nil {
		t.Fatal(err)
	}
	if sum.Entries != 6 || sum.Listens != 2 || sum.Short != 1 || sum.Missing != 3 || len(sum.Misses) != 2 || sum.Misses[0] != (store.MusicImportMiss{Title: "Gone", Artist: "Nobody", Plays: 2}) {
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
	if err != nil || n != 3 {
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

// takeoutPage is one entry of a Takeout's history as a web page, as watch-history.html has
// it: the head with the site's name, the body (the video, its channel, the date) and the
// caption cell with what it was and why it is there.
func takeoutPage(site, body, caption string) string {
	return TakeoutPageEntry + site + `<br></p></div><div class="content-cell mdl-cell mdl-cell--6-col mdl-typography--body-1">` + body +
		`</div><div class="content-cell mdl-cell mdl-cell--6-col mdl-typography--body-1 mdl-typography--text-right"></div>` +
		`<div class="content-cell mdl-cell mdl-cell--12-col mdl-typography--caption"><b>Products:</b><br>&emsp;YouTube<br>` + caption +
		`<b>Why is this here?</b><br>&emsp;This activity was saved to your Google Account.</div></div></div><div class="outer-cell mdl-cell mdl-cell--12-col mdl-shadow--2dp"><div class="mdl-grid"><div class="header-cell mdl-cell mdl-cell--12-col">`
}

// The history as a web page (Takeout's own default) is read as the JSON one is: an entry
// cut from the page is sent as text, and its site, video, title, channel and time come out
// of it; its time in the zone the page names.
func TestReadTakeoutAsAWebPage(t *testing.T) {
	str := func(s string) json.RawMessage { b, _ := json.Marshal(s); return b }
	raw := []json.RawMessage{
		str(takeoutPage("YouTube Music", `Watched&nbsp;<a href="https://music.youtube.com/watch?v=abcdefghijk">Rock &amp; Roll</a><br><a href="https://www.youtube.com/channel/UC1">Joost - Topic</a><br>Dec 15, 2025, 6:45:12`+" "+`PM CST<br>`, "")),
		str(takeoutPage("YouTube", `Watched <a href="https://www.youtube.com/watch?v=ABCDEFGHIJ_">Song (Official Video)</a><br><a href="https://www.youtube.com/channel/UC2">ArtistVEVO</a><br>4 Feb 2022, 16:20:56 GMT+05:30<br>`, "")),
		// An advertisement; a removed video (no link); a date in another language.
		str(takeoutPage("YouTube", `Watched <a href="https://www.youtube.com/watch?v=aaaaaaaaaaa">Buy this</a><br>Feb 4, 2022, 4:20:56 PM EST<br>`, `<b>Details:</b><br>&emsp;From Google Ads<br>`)),
		str(takeoutPage("YouTube", `Watched a video that has been removed<br>Feb 4, 2022, 4:20:56 PM EST<br>`, "")),
		str(takeoutPage("YouTube", `Vu <a href="https://www.youtube.com/watch?v=bbbbbbbbbbb">X</a><br>4 févr. 2022, 16:20:56 UTC<br>`, "")),
		str("not an entry of the page"),
	}
	got, skipped := ReadTakeout(raw)
	if skipped != 4 || len(got) != 2 {
		t.Fatalf("read %d, skipped %d: %+v", len(got), skipped, got)
	}
	want := store.MusicImportedEntry{Service: "music", Video: "abcdefghijk", Title: "Rock & Roll", Artist: "Joost", At: time.Date(2025, 12, 16, 0, 45, 12, 0, time.UTC)}
	if got[0] != want {
		t.Errorf("the music service's entry: %+v, want %+v", got[0], want)
	}
	if want := (store.MusicImportedEntry{Service: "video", Video: "ABCDEFGHIJ_", Title: "Song (Official Video)", Artist: "ArtistVEVO", At: time.Date(2022, 2, 4, 10, 50, 56, 0, time.UTC)}); got[1] != want {
		t.Errorf("the main site's entry: %+v, want %+v", got[1], want)
	}
}

// The zones a page's times are named in.
func TestTakeoutPageTimes(t *testing.T) {
	for text, want := range map[string]string{
		"Feb 4, 2022, 4:20:56 PM EET":    "2022-02-04T14:20:56Z",
		"Feb 4, 2022, 12:05:00 AM CDT":   "2022-02-04T05:05:00Z",
		"Feb 4, 2022, 12:05:00 PM PST":   "2022-02-04T20:05:00Z",
		"4 Feb 2022, 16:20:56 GMT+05:30": "2022-02-04T10:50:56Z",
		"4 Feb 2022, 16:20:56 GMT-6":     "2022-02-04T22:20:56Z",
		"Sept 4, 2022, 1:00:00 AM UTC":   "2022-09-04T01:00:00Z",
	} {
		at, ok := pageTime(text)
		if !ok || at.UTC().Format(time.RFC3339) != want {
			t.Errorf("%q: %v %v, want %s", text, at.UTC(), ok, want)
		}
	}
	for _, text := range []string{"4 févr. 2022, 16:20:56 UTC", "Feb 4, 2022", "yesterday"} {
		if _, ok := pageTime(text); ok {
			t.Errorf("%q was read as a time", text)
		}
	}
}

// A song followed by the next only long after it ended was where the listening stopped: it
// may have played to its end or been left after a few seconds, and is not counted.
func TestAnImportedSongBeforeAStopIsNotCounted(t *testing.T) {
	m := newMatcher([]store.MusicTrackToMatch{{ID: "song", Title: "Song", Artist: "A", DurationMs: 200_000}})
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	entries := []store.MusicImportedEntry{
		{Service: "music", Title: "Song", Artist: "A", At: t0},                                   // next 18 minutes later: a listen (200 s + a pause)
		{Service: "music", Title: "Song", Artist: "A", At: t0.Add(18 * time.Minute)},             // next 4 hours later: the listening stopped here
		{Service: "music", Title: "Song", Artist: "A", At: t0.Add(18*time.Minute + 4*time.Hour)}, // the newest
	}
	got := m.settleImported(entries, false)
	if len(got) != 3 || got[0].Outcome != store.ImportedListen || got[1].Outcome != store.ImportedShort || got[2].Outcome != store.ImportedShort {
		t.Errorf("outcomes: %+v", got)
	}
}

// A history that names an artist otherwise than the library does (the music service
// writes 米津玄師 where the files say Kenshi Yonezu) is matched once two of the songs it
// played under that name are that artist's alone; never from one title, and not when the
// name also played another artist's song.
func TestAnArtistsOtherNameIsLearnedFromTheHistory(t *testing.T) {
	m := newMatcher([]store.MusicTrackToMatch{
		{ID: "lemon", Title: "Lemon", Artist: "Kenshi Yonezu", Credits: []string{"Kenshi Yonezu"}},
		{ID: "kick", Title: "KICK BACK", Artist: "Kenshi Yonezu", Credits: []string{"Kenshi Yonezu"}},
		{ID: "pale", Title: "Pale Blue", Artist: "Kenshi Yonezu", Credits: []string{"Kenshi Yonezu"}},
		{ID: "crossing", Title: "Crossing Field", Artist: "LiSA", Credits: []string{"LiSA"}},
		{ID: "gurenge", Title: "Gurenge", Artist: "LiSA", Credits: []string{"LiSA"}},
		{ID: "home-1", Title: "Home", Artist: "One", Credits: []string{"One"}},
		{ID: "home-2", Title: "Home", Artist: "Two", Credits: []string{"Two"}},
	})
	entry := func(title, artist string) store.MusicImportedEntry {
		return store.MusicImportedEntry{Service: "music", Title: title, Artist: artist}
	}
	history := []store.MusicImportedEntry{
		entry("Lemon", "米津玄師"), entry("KICK BACK", "米津玄師"), entry("Lemon", "米津玄師"),
		// One title only: not enough to say.
		entry("Crossing Field", "織部里沙"),
		// A name whose songs are two artists': not one of them.
		entry("Gurenge", "Mixed"), entry("Pale Blue", "Mixed"), entry("Lemon", "Mixed"),
		// A title that is more than one artist's says nothing.
		entry("Home", "ホーム"), entry("Home", "ホーム"),
	}
	ev := aliasEvidence{}
	for _, e := range history {
		m.note(ev, e)
	}
	learned := ev.learnAliases()
	if len(learned) != 1 || learned[Fold("米津玄師")] != Fold("Kenshi Yonezu") {
		t.Fatalf("learned: %v", learned)
	}
	ma := m.withAliases(learned)
	for _, c := range []struct{ title, artist, want string }{
		{"Pale Blue", "米津玄師", "pale"},                // a third song, never seen before, under the learned name
		{"Lemon", "米津玄師", "lemon"},                   //
		{"Crossing Field", "織部里沙", ""},               // one title: not learned
		{"Gurenge", "Mixed", ""},                     //
		{"Home", "ホーム", ""},                          //
		{"米津玄師 - Lemon (MV)", "Some Label", "lemon"}, // "Artist - Title" under the learned name
	} {
		if got := ma.match(c.title, c.artist); got != c.want {
			t.Errorf("%q by %q: %q, want %q", c.title, c.artist, got, c.want)
		}
	}
	if m.match("Lemon", "米津玄師") != "" {
		t.Error("a matcher without the profile's learned names took them")
	}
}

// The names learned from a history are used when it is matched: its songs under the other
// name become listens.
func TestAnImportedHistoryUsesTheNamesItTeaches(t *testing.T) {
	l := newTestLib(t)
	l.put("Kenshi/Lemon.mp3", song{tags: tags("title", "Lemon", "artist", "Kenshi Yonezu"), seconds: 120})
	l.put("Kenshi/KICK BACK.mp3", song{tags: tags("title", "KICK BACK", "artist", "Kenshi Yonezu"), seconds: 120})
	l.scan(false)
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	var history []store.MusicImportedEntry
	for i, title := range []string{"Lemon", "KICK BACK", "Lemon", "KICK BACK"} {
		history = append(history, store.MusicImportedEntry{Service: "music", Video: fmt.Sprintf("v%010d", i), Title: title, Artist: "米津玄師", At: t0.Add(time.Duration(i*5) * time.Minute)})
	}
	if _, err := l.st.SaveMusicImported(l.ctx, l.scope, history); err != nil {
		t.Fatal(err)
	}
	if n, err := l.svc.MatchImported(l.ctx, l.scope); err != nil || n != 3 {
		t.Errorf("listens: %d, %v (want 3: the newest says nothing of how long it played)", n, err)
	}
}

// A start's first scan matches the imported histories again with the build's matching, so
// that a better one finds what an older one did not, with no import made again.
func TestAStartMatchesImportedHistoriesAgain(t *testing.T) {
	l := newTestLib(t)
	l.put("A/Song.mp3", song{tags: tags("title", "Song", "artist", "A"), seconds: 120})
	l.scan(false)
	t0 := time.Date(2024, 3, 1, 12, 0, 0, 0, time.UTC)
	var history []store.MusicImportedEntry
	for i := 0; i < 3; i++ {
		history = append(history, store.MusicImportedEntry{Service: "music", Video: fmt.Sprintf("v%010d", i), Title: "Song", Artist: "A", At: t0.Add(time.Duration(i*5) * time.Minute)})
	}
	if _, err := l.st.SaveMusicImported(l.ctx, l.scope, history); err != nil {
		t.Fatal(err)
	}
	l.svc.takeChanged() // nothing changed since: only the start's first look says to match
	l.svc.AfterScan(l.ctx, false, true)
	if got := l.track("Song").PlayCount; got != 2 {
		t.Errorf("plays after a start: %d, want 2", got)
	}
	// Matched with this build's rules, a start does not walk the history again: more of it
	// (sent and not matched) waits for a matching that has a reason.
	var more []store.MusicImportedEntry
	for i := 3; i < 6; i++ {
		more = append(more, store.MusicImportedEntry{Service: "music", Video: fmt.Sprintf("v%010d", i), Title: "Song", Artist: "A", At: t0.Add(time.Duration(i*5) * time.Minute)})
	}
	if _, err := l.st.SaveMusicImported(l.ctx, l.scope, more); err != nil {
		t.Fatal(err)
	}
	l.svc.takeChanged()
	l.svc.AfterScan(l.ctx, false, true)
	if got := l.track("Song").PlayCount; got != 2 {
		t.Errorf("a start with the same rules matched again: %d plays", got)
	}
	// Songs that came in are a reason.
	l.put("A/Other.mp3", song{tags: tags("title", "Other", "artist", "A"), seconds: 120})
	l.scan(false)
	l.svc.AfterScan(l.ctx, false, false)
	if got := l.track("Song").PlayCount; got != 5 {
		t.Errorf("after songs came in: %d plays, want 5", got)
	}
}
