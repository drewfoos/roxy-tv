package activity

import (
	"testing"
	"time"
)

func board() (*Board, *time.Time) {
	b := New()
	at := time.Date(2026, 11, 15, 12, 0, 0, 0, time.UTC)
	b.now = func() time.Time { return at }
	return b, &at
}

func yes() *bool { v := true; return &v }
func no() *bool  { v := false; return &v }

func TestAReportListsASession(t *testing.T) {
	b, _ := board()
	b.Report("tv", Report{UserID: "u", ScopeID: "p", ItemID: "ep1", SourceID: "s1", PositionMs: 80_000, DurationMs: 1_450_000})
	got := b.List()
	if len(got) != 1 || got[0].ItemID != "ep1" || got[0].PositionMs != 80_000 || got[0].Paused {
		t.Fatalf("got %+v", got)
	}
}

func TestAQuietSessionIsPausedThenGone(t *testing.T) {
	b, at := board()
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000})
	*at = at.Add(PlayingFor + time.Second)
	if got := b.List(); len(got) != 1 || !got[0].Paused {
		t.Fatalf("quiet past the reporting interval should show as paused: %+v", got)
	}
	*at = at.Add(QuietFor)
	if got := b.List(); len(got) != 0 {
		t.Fatalf("a session that went quiet without a word should be dropped: %+v", got)
	}
}

func TestASessionThatSaidPausedStaysListed(t *testing.T) {
	b, at := board()
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000, Paused: yes()})
	*at = at.Add(QuietFor + time.Minute)
	if got := b.List(); len(got) != 1 || !got[0].Paused {
		t.Fatalf("a paused player is still there after a few minutes: %+v", got)
	}
	*at = at.Add(PausedFor)
	if got := b.List(); len(got) != 0 {
		t.Fatalf("got %+v", got)
	}
}

func TestPlayingAgainAfterAPause(t *testing.T) {
	b, _ := board()
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000, Paused: yes()})
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000, Paused: no()})
	if got := b.List(); len(got) != 1 || got[0].Paused {
		t.Fatalf("got %+v", got)
	}
}

func TestSetStatePausesWithoutAPosition(t *testing.T) {
	b, at := board()
	b.Report("web", Report{UserID: "u", ItemID: "ep1", PositionMs: 5000})
	b.SetState("web", "ep2", true) // not what it plays
	if got := b.List(); got[0].Paused {
		t.Fatalf("got %+v", got)
	}
	b.SetState("web", "ep1", true)
	*at = at.Add(QuietFor + time.Minute)
	if got := b.List(); len(got) != 1 || !got[0].Paused || got[0].PositionMs != 5000 {
		t.Fatalf("paused, said so, and still listed at its position: %+v", got)
	}
	b.SetState("web", "ep1", false)
	if got := b.List(); got[0].Paused {
		t.Fatalf("got %+v", got)
	}
}

func TestStopEndsOnlyThatItem(t *testing.T) {
	b, _ := board()
	b.Report("tv", Report{UserID: "u", ItemID: "ep2", PositionMs: 1000})
	// The last report of the episode before can arrive after the next one started.
	b.Stop("tv", "ep1")
	if got := b.List(); len(got) != 1 {
		t.Fatalf("a stop for the item before must not end the one playing: %+v", got)
	}
	b.Stop("tv", "ep2")
	if got := b.List(); len(got) != 0 {
		t.Fatalf("got %+v", got)
	}
}

func TestANewItemReplacesTheSession(t *testing.T) {
	b, at := board()
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", SourceID: "s1", PositionMs: 1000, Audio: new(int)})
	started := *at
	*at = at.Add(time.Minute)
	b.Report("tv", Report{UserID: "u", ItemID: "ep2", PositionMs: 5000})
	got := b.List()
	if len(got) != 1 || got[0].ItemID != "ep2" || got[0].SourceID != "" || got[0].Audio != nil || !got[0].StartedAt.After(started) {
		t.Fatalf("the next item is a new session, with nothing kept from the last: %+v", got)
	}
}

func TestAReportWithoutDetailsKeepsThem(t *testing.T) {
	b, _ := board()
	sub := 4
	b.Report("tv", Report{UserID: "u", ScopeID: "p", ItemID: "ep1", SourceID: "s1", PositionMs: 1000, DurationMs: 9000, Subtitle: &sub})
	// The apps' "Play on" state names only the item and the position.
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 2000, Paused: no()})
	got := b.List()[0]
	if got.ScopeID != "p" || got.SourceID != "s1" || got.DurationMs != 9000 || got.Subtitle == nil || *got.Subtitle != 4 || got.PositionMs != 2000 {
		t.Fatalf("got %+v", got)
	}
}

func TestTheStreamMeetsTheSessionOnDeviceAndItem(t *testing.T) {
	b, _ := board()
	done := b.Opened("tv", Stream{Method: Transcode, ItemID: "ep1", SourceID: "s1", AudioIndex: -1, MaxHeight: 720, BitrateK: 4000, Encoder: "vaapi"})
	b.Opened("phone", Stream{Method: Direct, ItemID: "ep1", SourceID: "s1", AudioIndex: -1})()
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", SourceID: "s1", PositionMs: 1000})
	got := b.List()
	if len(got) != 1 || got[0].Stream == nil || got[0].Stream.Method != Transcode || got[0].Stream.Open != 1 {
		t.Fatalf("got %+v", got)
	}
	if b.Converting() != 1 {
		t.Fatalf("converting = %d", b.Converting())
	}
	done()
	if b.Converting() != 0 {
		t.Fatalf("converting after the stream ended = %d", b.Converting())
	}
	if got := b.List(); got[0].Stream == nil || got[0].Stream.Method != Transcode {
		t.Fatalf("a stream the player has finished reading is still how it got the file: %+v", got)
	}
}

func TestTheNewestStreamIsTheOneShown(t *testing.T) {
	b, at := board()
	b.Report("web", Report{UserID: "u", ItemID: "ep1", SourceID: "s1", PositionMs: 1000})
	old := b.Opened("web", Stream{Method: Direct, ItemID: "ep1", SourceID: "s1", AudioIndex: -1})
	*at = at.Add(time.Second)
	b.Opened("web", Stream{Method: Remux, ItemID: "ep1", SourceID: "s1", AudioIndex: 2})
	old() // the direct request ends after the remux began
	if got := b.List(); got[0].Stream.Method != Remux || got[0].Stream.Open != 1 {
		t.Fatalf("got %+v", got[0].Stream)
	}
}

func TestRangeRequestsAreOneStream(t *testing.T) {
	b, at := board()
	b.Report("web", Report{UserID: "u", ItemID: "ep1", SourceID: "s1", PositionMs: 1000})
	b.Opened("web", Stream{Method: Direct, ItemID: "ep1", SourceID: "s1", AudioIndex: -1})()
	opened := *at
	*at = at.Add(time.Minute)
	b.Opened("web", Stream{Method: Direct, ItemID: "ep1", SourceID: "s1", AudioIndex: -1})()
	st := b.List()[0].Stream
	if !st.OpenedAt.Equal(opened) || st.Open != 0 {
		t.Fatalf("got %+v", st)
	}
}

func TestAStreamOfAnotherVersionIsNotTheSessions(t *testing.T) {
	b, _ := board()
	b.Opened("phone", Stream{Method: Direct, ItemID: "film", SourceID: "extended", AudioIndex: -1})()
	b.Report("phone", Report{UserID: "u", ItemID: "film", SourceID: "theatrical", PositionMs: 1000})
	if got := b.List(); got[0].Stream != nil {
		t.Fatalf("got %+v", got[0].Stream)
	}
}

func TestForgetDropsTheDevice(t *testing.T) {
	b, _ := board()
	b.Opened("tv", Stream{Method: Transcode, ItemID: "ep1", SourceID: "s1"})
	b.Opened("tv2", Stream{Method: Transcode, ItemID: "ep1", SourceID: "s1"})
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000})
	b.Forget("tv")
	if got := b.List(); len(got) != 0 {
		t.Fatalf("got %+v", got)
	}
	if b.Converting() != 1 {
		t.Fatalf("another device's stream must stay: %d", b.Converting())
	}
}

func TestOldStreamsAreForgotten(t *testing.T) {
	b, at := board()
	b.Opened("phone", Stream{Method: Direct, ItemID: "ep1", SourceID: "s1"})()
	*at = at.Add(streamKept + time.Minute)
	b.Opened("phone", Stream{Method: Direct, ItemID: "ep2", SourceID: "s2"})()
	if len(b.streams) != 1 {
		t.Fatalf("streams kept: %d", len(b.streams))
	}
}

// A device has a session for what it watches and one for what it listens to: a film left
// paused in one tab is not ended by music playing in another, and each is ended by itself.
func TestMusicIsASessionOfItsOwn(t *testing.T) {
	b, _ := board()
	b.Report("pc", Report{UserID: "u", ItemID: "film", PositionMs: 5000, Paused: yes()})
	b.Report("pc", Report{Music: true, UserID: "u", ScopeID: "p", ItemID: "song-1", PositionMs: 1000, DurationMs: 200_000, Paused: no()})
	got := b.List()
	if len(got) != 2 || !got[0].Music || got[0].ItemID != "song-1" || got[0].Paused || got[1].Music || got[1].ItemID != "film" || !got[1].Paused {
		t.Fatalf("a paused film and a playing song on one device (the playing one first): %+v", got)
	}
	if got[0].DeviceID != "pc" || got[1].DeviceID != "pc" {
		t.Errorf("both are the device's: %+v", got)
	}

	// The next song replaces the song, not the film.
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song-2", PositionMs: 0, Paused: no()})
	if got = b.List(); len(got) != 2 || got[0].ItemID != "song-2" || got[1].ItemID != "film" {
		t.Fatalf("after the next song: %+v", got)
	}
	// The next film replaces the film, not the song.
	b.Report("pc", Report{UserID: "u", ItemID: "film-2", PositionMs: 0, Paused: no()})
	if got = b.List(); len(got) != 2 {
		t.Fatalf("after another film: %+v", got)
	}
	for _, s := range got {
		if s.Music != (s.ItemID == "song-2") || (!s.Music && s.ItemID != "film-2") {
			t.Errorf("after another film: %+v", got)
		}
	}

	// A pause said for the song pauses the song.
	b.SetState("pc", "song-2", true)
	for _, s := range b.List() {
		if s.Paused != s.Music {
			t.Errorf("after the song was paused: %+v", s)
		}
	}
	// A stop for whatever the device watches leaves what it listens to, and the other way round.
	b.Stop("pc", "")
	if got = b.List(); len(got) != 1 || !got[0].Music {
		t.Fatalf("after the video player closed: %+v", got)
	}
	b.Report("pc", Report{UserID: "u", ItemID: "film-3"})
	b.StopMusic("pc", "", 0)
	if got = b.List(); len(got) != 1 || got[0].Music {
		t.Fatalf("after the music stopped: %+v", got)
	}
	// A stop that names the song ends the song.
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song-3"})
	b.Stop("pc", "song-3")
	if got = b.List(); len(got) != 1 || got[0].ItemID != "film-3" {
		t.Fatalf("after a stop that named the song: %+v", got)
	}
	// Signed out: nothing of the device is left.
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song-4"})
	b.Forget("pc")
	if got = b.List(); len(got) != 0 {
		t.Fatalf("after the device was signed out: %+v", got)
	}
}

// How a song is being sent is found for its session as a film's is, and a song sent in
// another format is another stream than the same song as it is.
func TestASongsStream(t *testing.T) {
	b, _ := board()
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song"})
	done := b.Opened("pc", Stream{Method: Direct, ItemID: "song"})
	got := b.List()
	if len(got) != 1 || got[0].Stream == nil || got[0].Stream.Method != Direct || got[0].Stream.Open != 1 {
		t.Fatalf("a song being read: %+v", got)
	}
	done()
	other := b.Opened("pc", Stream{Method: Convert, ItemID: "song", Format: "opus", BitrateK: 128})
	defer other()
	got = b.List()
	if st := got[0].Stream; st == nil || st.Method != Convert || st.Format != "opus" || st.Open != 1 {
		t.Fatalf("the same song, now converted: %+v", got[0].Stream)
	}
	again := b.Opened("pc", Stream{Method: Convert, ItemID: "song", Format: "mp3", BitrateK: 128})
	defer again()
	if st := b.List()[0].Stream; st.Format != "mp3" || st.Open != 1 {
		t.Fatalf("and in another format: %+v", st)
	}
	// Converting a song is not converting a video: the count of transcodes is not moved.
	if n := b.Converting(); n != 0 {
		t.Errorf("transcodes counted while a song is converted: %d", n)
	}
}

// A music player's reports are taken in the order the player made them. They were taken
// as they came in: a page that closes sends "stopped" while its last report is still on
// its way, and when that one came second the song was back, for minutes; the last report
// of one song overtaking the first of the next showed the song before. And a stop ends
// only what its own player plays: one tab's stop took another tab's song away.
func TestMusicReportsAreTakenInTheOrderTheyWereMade(t *testing.T) {
	b := New()
	yes := false
	playing := func(player, song string, at int64) {
		b.Report("pc", Report{Music: true, UserID: "u", ItemID: song, Paused: &yes, Player: player, Seq: at})
	}
	now := func() string {
		got := b.List()
		if len(got) == 0 {
			return ""
		}
		if len(got) > 1 {
			t.Fatalf("more than one song on one device: %+v", got)
		}
		return got[0].ItemID
	}
	// The page closes: its stop overtakes its last report.
	playing("tab-1", "song-a", 1000)
	b.StopMusic("pc", "tab-1", 3000)
	playing("tab-1", "song-a", 2000)
	if now() != "" {
		t.Errorf("a report made before its player stopped, come after the stop: %q is playing", now())
	}
	// The player goes on later: that is news.
	playing("tab-1", "song-a", 4000)
	if now() != "song-a" {
		t.Errorf("a report made after the stop: %q is playing", now())
	}
	// The next song's first report is overtaken by the last of the song before.
	playing("tab-1", "song-b", 6000)
	playing("tab-1", "song-a", 5000)
	if now() != "song-b" {
		t.Errorf("the song before, reported late: %q is playing", now())
	}
	// A stop made before the last report ends nothing; one made after it does.
	b.StopMusic("pc", "tab-1", 5500)
	if now() != "song-b" {
		t.Errorf("a stop made before the last report: %q is playing", now())
	}
	// Another tab of the same browser takes over; the first tab's stop is not its stop.
	playing("tab-2", "song-c", 1) // (its own count)
	b.StopMusic("pc", "tab-1", 9000)
	if now() != "song-c" {
		t.Errorf("one tab's stop, with another tab playing: %q is playing", now())
	}
	b.StopMusic("pc", "tab-2", 2)
	if now() != "" {
		t.Errorf("the playing tab's own stop: %q is playing", now())
	}
	// A player that says neither who it is nor when (an older client) is taken as it comes.
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song-d", Paused: &yes})
	if now() != "song-d" {
		t.Errorf("a report with no player and no time: %q is playing", now())
	}
	b.StopMusic("pc", "", 0)
	if now() != "" {
		t.Errorf("a stop with no player and no time: %q is playing", now())
	}
	b.Report("pc", Report{Music: true, UserID: "u", ItemID: "song-d", Paused: &yes})
	if now() != "song-d" {
		t.Errorf("after it, a report with no player and no time: %q is playing", now())
	}
	// A stop is remembered against late reports for a while, not for good.
	at := time.Now()
	b.now = func() time.Time { return at }
	b.StopMusic("pc", "tab-3", 50000)
	at = at.Add(stopsKept + time.Second)
	playing("tab-3", "song-e", 40000)
	if now() != "song-e" {
		t.Errorf("a report long after a stop: %q is playing", now())
	}
}

// A player's stop is kept for a while against its late reports, and then forgotten,
// whatever happens next on the board. The stops were only forgotten when another player
// stopped: the last ones of an evening stayed until the server was started again, and a
// device that was signed out left its own behind.
func TestStopsAreForgottenWhenTheyAreTooOldToMatter(t *testing.T) {
	stops := func(b *Board) int {
		b.mu.Lock()
		defer b.mu.Unlock()
		return len(b.stopped)
	}
	yes := false
	for name, next := range map[string]func(b *Board){
		"the page of what is playing is looked at": func(b *Board) { b.List() },
		"another player reports": func(b *Board) {
			b.Report("tv", Report{Music: true, UserID: "u", ItemID: "song-z", Paused: &yes, Player: "tab-9", Seq: 1})
		},
		"a film is opened": func(b *Board) { b.Opened("tv", Stream{ItemID: "film"})() },
	} {
		b := New()
		at := time.Date(2026, 12, 14, 20, 0, 0, 0, time.UTC)
		b.now = func() time.Time { return at }
		for i := 0; i < 50; i++ {
			b.StopMusic("pc", "tab-"+string(rune('a'+i%26))+string(rune('a'+i/26)), int64(i+1))
		}
		if got := stops(b); got != 50 {
			t.Fatalf("%s: fifty players stopped, %d stops kept", name, got)
		}
		// While they are young they are kept: a late report is still held against them.
		at = at.Add(stopsKept - time.Second)
		next(b)
		if got := stops(b); got != 50 {
			t.Errorf("%s: before they were old, %d of 50 stops are kept", name, got)
		}
		at = at.Add(2 * time.Second)
		next(b)
		if got := stops(b); got != 0 {
			t.Errorf("%s: %d stops are still kept after they were too old to matter", name, got)
		}
	}
	// A device that is signed out takes its stops with it, and leaves the others'.
	b := New()
	b.StopMusic("pc", "tab-1", 5)
	b.StopMusic("pc", "tab-2", 6)
	b.StopMusic("phone", "app", 7)
	b.Forget("pc")
	if got := stops(b); got != 1 {
		t.Errorf("after the pc was signed out %d stops are kept, want the phone's alone", got)
	}
	// (And a report with the number of a report already taken is taken again: the same
	// news twice, which changes nothing but when it was last heard.)
	b.Report("phone", Report{Music: true, UserID: "u", ItemID: "song", Paused: &yes, Player: "app", Seq: 9})
	b.Report("phone", Report{Music: true, UserID: "u", ItemID: "song", Paused: &yes, Player: "app", Seq: 9})
	if got := b.List(); len(got) != 1 || got[0].ItemID != "song" {
		t.Errorf("the same report come twice: %+v", got)
	}
}

// A phone with its screen off reports its music every 30 s, not every 15: a report a
// few seconds late must not show the song as paused on Now Playing. A video player
// reports every 10 s and keeps the shorter limit.
func TestAQuietSongWaitsLongerThanAQuietVideo(t *testing.T) {
	b, at := board()
	b.Report("phone", Report{UserID: "u", ItemID: "song1", PositionMs: 1000, Music: true})
	b.Report("tv", Report{UserID: "u", ItemID: "ep1", PositionMs: 1000})
	*at = at.Add(40 * time.Second)
	paused := map[string]bool{}
	for _, s := range b.List() {
		paused[s.ItemID] = s.Paused
	}
	if paused["song1"] || !paused["ep1"] {
		t.Fatalf("40 s after their last reports: song paused %v (want false), video paused %v (want true)", paused["song1"], paused["ep1"])
	}
	*at = at.Add(MusicPlayingFor)
	for _, s := range b.List() {
		if s.ItemID == "song1" && !s.Paused {
			t.Fatalf("a song quiet past %s is shown as paused", MusicPlayingFor)
		}
	}
}
