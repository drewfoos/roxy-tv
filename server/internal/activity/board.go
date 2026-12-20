// Package activity is "Now playing" for the server's owner: who is watching what right
// now, on which device, and how the server is sending it (the file as it is, repackaged,
// or converted). Jellyfin's dashboard shows the same on its "Active devices" cards.
//
// It is fed from two sides. Players report where they are (POST /v1/me/progress every
// ten seconds, and the apps' "Play on" state), which says who, what and where. The
// stream handlers report what they are sending (direct, remux, transcode), which says
// how. The two meet on the device and the item.
//
// Everything lives in memory: a restart forgets it, and the next report or stream
// request brings it back.
package activity

import (
	"sort"
	"sync"
	"time"
)

// How the server is sending a file.
const (
	Direct    = "direct"    // the file as it is, by byte range
	Remux     = "remux"     // video copied into a new container, audio copied or converted
	Transcode = "transcode" // video re-encoded
	Convert   = "convert"   // a song sent in another format than its file's (music only)
)

const (
	// PlayingFor: a session whose last report is this recent is playing, unless the report
	// itself said paused. Players report every 10 s; three missed reports is not playing.
	PlayingFor = 35 * time.Second
	// MusicPlayingFor: the same for a song. Music players report every 15 s, and the
	// Android app every 30 s with the phone's screen off: two missed reports and some
	// slack, so a report a few seconds late does not show a playing song as paused.
	MusicPlayingFor = 70 * time.Second
	// PausedFor: how long a session that said it paused stays listed.
	PausedFor = 30 * time.Minute
	// QuietFor: how long a session that just went quiet stays listed (as paused). It never
	// said it paused or stopped: a closed lid, a lost connection, an app that does not say.
	QuietFor = 3 * time.Minute
	// streamKept: a stream nobody is reading and no session points at is forgotten after this.
	streamKept = 6 * time.Hour
)

// Report is what a player says about itself.
type Report struct {
	// Music: the item is a song. A device has a session for what it watches and one for
	// what it listens to: a film left paused in one tab is not ended by music in another.
	Music   bool
	UserID  string
	ScopeID string // the profile; "" leaves the session's as it was
	ItemID  string
	// SourceID is the version playing; "" leaves the session's as it was.
	SourceID   string
	PositionMs int64
	DurationMs int64 // 0 when the player did not say
	// Audio and Subtitle are the tracks the viewer picked (stream indexes; Subtitle -1 =
	// off); nil when the player did not say, which leaves the session's as they were.
	Audio    *int
	Subtitle *int
	// Paused is nil when the player does not say (older apps): the session then counts as
	// playing while its reports keep coming.
	Paused *bool
	// Player and Seq put a music player's reports in the order it made them: which player
	// of the device says so (a browser tab has its own), and a number that grows with each
	// of its reports. "" and 0 when the player does not say.
	Player string
	Seq    int64
}

// Stream is one way the server is sending an item to a device.
type Stream struct {
	Method   string `json:"method"`
	ItemID   string `json:"-"`
	SourceID string `json:"-"`
	// AudioIndex is the audio track the stream carries (a remux or a web transcode carry
	// one); -1 when it carries them all.
	AudioIndex int `json:"-"`
	// Web: made for a browser (one audio track, converted unless browsers decode it).
	Web bool `json:"-"`
	// Format: what a song is converted to ("opus", "mp3"); "" for a file sent as it is.
	Format string `json:"-"`
	// Transcodes: the height and video bitrate asked for (0 = the source's) and the encoder.
	MaxHeight int    `json:"-"`
	BitrateK  int    `json:"-"`
	Encoder   string `json:"-"`
	// Open counts the requests being answered right now (a remux or transcode is one long
	// request; direct play is many short ones).
	Open     int       `json:"-"`
	OpenedAt time.Time `json:"-"`
	LastAt   time.Time `json:"-"`
}

// Session is one device playing one item.
type Session struct {
	Music      bool // a song (Report.Music)
	DeviceID   string
	UserID     string
	ScopeID    string
	ItemID     string
	SourceID   string
	PositionMs int64
	DurationMs int64
	Audio      *int
	Subtitle   *int
	Paused     bool
	StartedAt  time.Time
	ReportedAt time.Time
	// Stream is how the item is reaching the device; nil when no stream request for it has
	// been seen (the server restarted mid-play, or the player has the whole file buffered).
	Stream *Stream
}

type session struct {
	Session
	saidPaused bool   // the last report carried Paused
	player     string // the player that reported last (music), and
	seq        int64  // the number of that report
}

// stopMark is the number of the report in which a music player said it had stopped, and
// when that came.
type stopMark struct {
	seq  int64
	seen time.Time
}

// stopsKept is how long a player's stop is remembered against its late reports.
const stopsKept = 10 * time.Minute

// Board holds the sessions and streams.
type Board struct {
	mu       sync.Mutex
	sessions map[string]*session // by device and kind (sessionKey)
	streams  map[string]*Stream  // by device + item
	stopped  map[string]stopMark // by device and player: its last "stopped" (music)
	now      func() time.Time
}

func New() *Board {
	return &Board{sessions: map[string]*session{}, streams: map[string]*Stream{}, stopped: map[string]stopMark{}, now: time.Now}
}

func streamKey(deviceID, itemID string) string { return deviceID + "\x00" + itemID }

// sessionKey names a device's session of one kind: what it watches, or what it listens to.
func sessionKey(deviceID string, music bool) string {
	if music {
		return deviceID + "\x00music"
	}
	return deviceID
}

// kinds lists both of a device's session keys.
func kinds(deviceID string) [2]string {
	return [2]string{sessionKey(deviceID, false), sessionKey(deviceID, true)}
}

// Report records where a player is. A device plays one thing of a kind at a time: a report
// for another film replaces the session of the film, one for another song that of the song.
func (b *Board) Report(deviceID string, r Report) {
	if b == nil || deviceID == "" || r.ItemID == "" {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	key := sessionKey(deviceID, r.Music)
	s := b.sessions[key]
	// A music player's reports are taken in the order it made them, not the order they
	// came in. A page that closes sends "stopped" while its last report is still on its
	// way: when that one came second the song was back on the page of what is playing,
	// for minutes; and the last report of one song overtaking the first of the next
	// showed the song before.
	if r.Music && r.Seq > 0 {
		b.forgetOldStops(now)
		if m, ok := b.stopped[deviceID+"\x00"+r.Player]; ok && r.Seq <= m.seq && now.Sub(m.seen) < stopsKept {
			return
		}
		if s != nil && s.player == r.Player && s.seq > r.Seq {
			return
		}
	}
	if s == nil || s.ItemID != r.ItemID || b.gone(s, now) {
		s = &session{Session: Session{Music: r.Music, DeviceID: deviceID, ItemID: r.ItemID, StartedAt: now}}
		b.sessions[key] = s
	}
	s.UserID = r.UserID
	if r.ScopeID != "" {
		s.ScopeID = r.ScopeID
	}
	if r.SourceID != "" {
		s.SourceID = r.SourceID
	}
	if r.DurationMs > 0 {
		s.DurationMs = r.DurationMs
	}
	if r.Audio != nil {
		s.Audio = r.Audio
	}
	if r.Subtitle != nil {
		s.Subtitle = r.Subtitle
	}
	s.PositionMs = r.PositionMs
	s.ReportedAt = now
	s.saidPaused = r.Paused != nil
	s.Paused = r.Paused != nil && *r.Paused
	s.player, s.seq = r.Player, r.Seq
}

// SetState records that a player paused or went on, when it has no new position to give.
// Ignored when the device is not playing that item.
func (b *Board) SetState(deviceID, itemID string, paused bool) {
	if b == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	for _, key := range kinds(deviceID) {
		if s := b.sessions[key]; s != nil && s.ItemID == itemID && !b.gone(s, now) {
			s.Paused, s.saidPaused, s.ReportedAt = paused, true, now
		}
	}
}

// Stop ends a device's session: the player closed. itemID "" ends whatever it watches; a
// stop for an item the device has already moved on from is ignored.
func (b *Board) Stop(deviceID, itemID string) {
	if b == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if itemID == "" {
		delete(b.sessions, sessionKey(deviceID, false))
		return
	}
	for _, key := range kinds(deviceID) {
		if s := b.sessions[key]; s != nil && s.ItemID == itemID {
			delete(b.sessions, key)
		}
	}
}

// StopMusic ends whatever a device listens to (its queue was emptied, its page closed).
// player and seq are the Report's: a stop that names its player ends only what that
// player plays (with two tabs of one browser, one tab's stop took the other's song off
// the page of what is playing until its next report), and one made before that player's
// last report is the older word and ends nothing.
func (b *Board) StopMusic(deviceID, player string, seq int64) {
	if b == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	if seq > 0 {
		b.forgetOldStops(now)
		if m, ok := b.stopped[deviceID+"\x00"+player]; !ok || seq > m.seq {
			b.stopped[deviceID+"\x00"+player] = stopMark{seq: seq, seen: now}
		}
	}
	key := sessionKey(deviceID, true)
	if s := b.sessions[key]; s != nil {
		if player != "" && s.player != "" && s.player != player {
			return
		}
		if seq > 0 && s.player == player && s.seq > seq {
			return
		}
	}
	delete(b.sessions, key)
}

// Forget drops everything about a device (it was signed out).
func (b *Board) Forget(deviceID string) {
	if b == nil {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, key := range kinds(deviceID) {
		delete(b.sessions, key)
	}
	for k := range b.streams {
		if len(k) > len(deviceID) && k[:len(deviceID)+1] == deviceID+"\x00" {
			delete(b.streams, k)
		}
	}
	// (Its players' stops too: a device that is signed out reports nothing more.)
	for k := range b.stopped {
		if len(k) > len(deviceID) && k[:len(deviceID)+1] == deviceID+"\x00" {
			delete(b.stopped, k)
		}
	}
}

// forgetOldStops drops the stops that are too old to be held against a late report.
// Called under the lock, wherever the board is looked at or told something: they were
// only dropped when another player stopped, so the last ones of an evening stayed until
// the server was started again.
func (b *Board) forgetOldStops(now time.Time) {
	for k, m := range b.stopped {
		if now.Sub(m.seen) >= stopsKept {
			delete(b.stopped, k)
		}
	}
}

// Opened records a stream request being answered and returns what to call when the
// answer ends. The newest way an item is sent to a device is the one shown: a player
// that changes quality opens a new stream and lets the old one go.
func (b *Board) Opened(deviceID string, st Stream) (done func()) {
	if b == nil || deviceID == "" || st.ItemID == "" {
		return func() {}
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	b.prune(now)
	key := streamKey(deviceID, st.ItemID)
	cur := b.streams[key]
	if cur == nil || !sameStream(cur, &st) {
		st.Open, st.OpenedAt = 0, now
		cur = &st
		b.streams[key] = cur
	}
	cur.Open++
	cur.LastAt = now
	return func() {
		b.mu.Lock()
		defer b.mu.Unlock()
		if cur.Open > 0 {
			cur.Open--
		}
		cur.LastAt = b.now()
	}
}

func sameStream(a, b *Stream) bool {
	return a.Method == b.Method && a.SourceID == b.SourceID && a.AudioIndex == b.AudioIndex && a.Web == b.Web && a.MaxHeight == b.MaxHeight && a.BitrateK == b.BitrateK && a.Encoder == b.Encoder && a.Format == b.Format
}

// gone: the session has been quiet too long to list.
func (b *Board) gone(s *session, now time.Time) bool {
	quiet := now.Sub(s.ReportedAt)
	if s.saidPaused && s.Paused {
		return quiet > PausedFor
	}
	return quiet > QuietFor
}

// prune forgets streams nobody reads and no session points at, and the stops that are
// too old to matter. Called under the lock.
func (b *Board) prune(now time.Time) {
	b.forgetOldStops(now)
	for k, st := range b.streams {
		if st.Open == 0 && now.Sub(st.LastAt) > streamKept {
			delete(b.streams, k)
		}
	}
}

// List is the sessions to show, the playing ones first, then the most recently started.
func (b *Board) List() []Session {
	if b == nil {
		return nil
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	now := b.now()
	b.forgetOldStops(now)
	out := []Session{}
	for key, s := range b.sessions {
		if b.gone(s, now) {
			delete(b.sessions, key)
			continue
		}
		v := s.Session
		// Quiet past the reporting interval and it never said why: shown as paused.
		limit := PlayingFor
		if v.Music {
			limit = MusicPlayingFor
		}
		if !v.Paused && now.Sub(s.ReportedAt) > limit {
			v.Paused = true
		}
		if st := b.streams[streamKey(s.DeviceID, s.ItemID)]; st != nil && (s.SourceID == "" || st.SourceID == s.SourceID) {
			c := *st
			v.Stream = &c
		}
		out = append(out, v)
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Paused != out[j].Paused {
			return !out[i].Paused
		}
		if !out[i].StartedAt.Equal(out[j].StartedAt) {
			return out[i].StartedAt.After(out[j].StartedAt)
		}
		if out[i].DeviceID != out[j].DeviceID {
			return out[i].DeviceID < out[j].DeviceID
		}
		return !out[i].Music && out[j].Music
	})
	return out
}

// Converting counts the transcodes being sent right now.
func (b *Board) Converting() int {
	if b == nil {
		return 0
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	n := 0
	for _, st := range b.streams {
		if st.Method == Transcode {
			n += st.Open
		}
	}
	return n
}
