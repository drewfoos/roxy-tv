package music

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/url"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/store"
)

// A history of listens brought in from a Google Takeout of the music service (the owner
// came from it: "importing YouTube history and data"): the file's entries are read here
// and kept by the store (store/music_imported.go); each is matched to a song of the
// library by its title and artist; the ones that are a song become listens of it. Matching
// is done again after a scan that brought songs in, so a song added later takes its old
// listens then.

// takeoutEntry is one entry of the history file of a Takeout (watch-history.json): what
// was played (title, titleUrl), on which of the two sites (header), whose it is
// (subtitles: the channel) and when (time, UTC).
type takeoutEntry struct {
	Header    string `json:"header"`
	Title     string `json:"title"`
	TitleURL  string `json:"titleUrl"`
	Time      string `json:"time"`
	Subtitles []struct {
		Name string `json:"name"`
	} `json:"subtitles"`
	Details []struct {
		Name string `json:"name"`
	} `json:"details"`
}

// Takeout's names for its two sites and for an advertisement.
const (
	takeoutMusic = "YouTube Music"
	takeoutVideo = "YouTube"
	takeoutAd    = "From Google Ads"
	// What an entry's title begins with ("Watched <title>"), and what a channel of songs
	// made by the service itself ends with ("<artist> - Topic").
	takeoutWatched = "Watched "
	takeoutTopic   = " - Topic"
)

// Longest a title or an artist read from a file is kept (a file is the owner's, but it
// is still a file sent over the network).
const (
	importedTitleMax  = 300
	importedArtistMax = 200
)

// ReadTakeout reads entries of a Takeout's history file. What cannot be a listen is left
// out and counted in skipped: an advertisement, a video that was removed (its entry names
// no video), another site's entry, an entry with no time.
func ReadTakeout(raw []json.RawMessage) (out []store.MusicImportedEntry, skipped int) {
	for _, r := range raw {
		var e takeoutEntry
		if json.Unmarshal(r, &e) != nil {
			skipped++
			continue
		}
		entry, ok := readTakeoutEntry(e)
		if !ok {
			skipped++
			continue
		}
		out = append(out, entry)
	}
	return out, skipped
}

func readTakeoutEntry(e takeoutEntry) (store.MusicImportedEntry, bool) {
	var service string
	switch e.Header {
	case takeoutMusic:
		service = "music"
	case takeoutVideo:
		service = "video"
	default:
		return store.MusicImportedEntry{}, false
	}
	for _, d := range e.Details {
		if d.Name == takeoutAd {
			return store.MusicImportedEntry{}, false
		}
	}
	video := videoOf(e.TitleURL)
	at, err := time.Parse(time.RFC3339Nano, e.Time)
	if video == "" || err != nil {
		return store.MusicImportedEntry{}, false
	}
	title := strings.TrimSpace(strings.TrimPrefix(e.Title, takeoutWatched))
	// A video gone private or removed is named by its address alone.
	if title == "" || strings.HasPrefix(title, "https://") || strings.HasPrefix(title, "http://") {
		return store.MusicImportedEntry{}, false
	}
	artist := ""
	if len(e.Subtitles) > 0 {
		artist = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(e.Subtitles[0].Name), takeoutTopic))
	}
	return store.MusicImportedEntry{
		Service: service, Video: video,
		Title: cut(title, importedTitleMax), Artist: cut(artist, importedArtistMax), At: at.UTC(),
	}, true
}

// videoOf is the id of the video an entry's address names ("…/watch?v=<id>"), or "".
func videoOf(address string) string {
	u, err := url.Parse(address)
	if err != nil {
		return ""
	}
	v := u.Query().Get("v")
	if len(v) != 11 {
		return ""
	}
	for _, r := range v {
		if !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' || r == '_') {
			return ""
		}
	}
	return v
}

// cut keeps at most n bytes of s, ending on a whole character.
func cut(s string, n int) string {
	if len(s) <= n {
		return s
	}
	for n > 0 && !utf8Start(s[n]) {
		n--
	}
	return s[:n]
}

func utf8Start(b byte) bool { return b&0xC0 != 0x80 }

// matcher finds the song of the library an imported entry is.
type matcher struct {
	byTitle  map[string][]matched // the folded bare title -> the songs with it
	duration map[string]int64     // song -> its length, ms
}

type matched struct {
	id      string
	title   string          // the whole title, folded
	version string          // the words that tell its release from another (versionWords)
	names   map[string]bool // every credited artist, folded, and run together
}

func newMatcher(tracks []store.MusicTrackToMatch) *matcher {
	m := &matcher{byTitle: map[string][]matched{}, duration: map[string]int64{}}
	for _, t := range tracks {
		names := map[string]bool{}
		for _, n := range append([]string{t.Artist}, t.Credits...) {
			for _, k := range nameKeys(n) {
				names[k] = true
			}
		}
		m.duration[t.ID] = t.DurationMs
		key := Fold(bareTitle(t.Title))
		m.byTitle[key] = append(m.byTitle[key], matched{id: t.ID, title: Fold(t.Title), version: versionWords(t.Title), names: names})
	}
	return m
}

// nameKeys are the forms an artist's name is compared in: folded ("ac dc"), and run
// together ("acdc"), which a channel's name often is ("ImagineDragonsVEVO").
func nameKeys(name string) []string {
	f := Fold(name)
	if f == "" {
		return nil
	}
	return []string{f, strings.ReplaceAll(f, " ", "")}
}

// channelKeys are the forms a channel's name is compared in: its own, and without what a
// channel adds to the artist's name ("VEVO", "Official", "Music").
func channelKeys(channel string) []string {
	keys := nameKeys(channel)
	if len(keys) == 0 {
		return nil
	}
	joined := keys[1]
	for _, end := range []string{"vevo", "official", "music", "tv"} {
		if trimmed := strings.TrimSuffix(joined, end); trimmed != joined && trimmed != "" {
			keys = append(keys, trimmed)
			joined = trimmed
		}
	}
	return keys
}

// bareTitle is a title without what tells one release of a song from another: words in
// brackets ("(Official Video)", "[Remastered]", "(feat. X)"), a guest named after "feat."
// or "ft.", and a version named after a dash ("- Remastered 2011", "- Radio Edit").
func bareTitle(title string) string {
	var b strings.Builder
	depth := 0
	for _, r := range title {
		switch r {
		case '(', '[', '{', '【':
			depth++
		case ')', ']', '}', '】':
			if depth > 0 {
				depth--
			}
		default:
			if depth == 0 {
				b.WriteRune(r)
			}
		}
	}
	bare := b.String()
	lower := asciiLower(bare) // (the same length as bare, byte for byte: the cuts below are made in both)
	for _, guest := range []string{" feat. ", " feat ", " ft. ", " ft ", " featuring "} {
		if i := strings.Index(lower, guest); i > 0 {
			bare, lower = bare[:i], lower[:i]
		}
	}
	for _, dash := range []string{" - ", " – ", " — "} {
		if i := strings.LastIndex(bare, dash); i > 0 {
			rest := Fold(bare[i+len(dash):])
			for _, w := range []string{"remaster", "version", "edit", "mono", "stereo", "single", "mix"} {
				if strings.Contains(rest, w) {
					bare = bare[:i]
					break
				}
			}
		}
	}
	if strings.TrimSpace(bare) == "" {
		return title
	}
	return bare
}

// asciiLower is s with A-Z in lower case and every other byte as it is.
func asciiLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 'a' - 'A'
		}
	}
	return string(b)
}

// splitArtists are the artists a credit names ("A & B", "A, B", "A x B", "A feat. B").
func splitArtists(credit string) []string {
	s := " " + credit + " "
	for _, sep := range []string{" & ", ", ", " x ", " X ", " and ", " feat. ", " ft. ", " featuring ", " with "} {
		s = strings.ReplaceAll(s, sep, "\x00")
	}
	var out []string
	for _, p := range strings.Split(s, "\x00") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// match is the song an entry is, or "". In turn: a song of the same bare title that
// credits the channel's artist (the music service's own entries name the song and its
// artist as the library does); and, for a video titled "Artist - Title", a song of that
// title that credits one of those artists. Never a song by its title alone: a library
// holds more than one "Home".
func (m *matcher) match(title, artist string) string {
	if id := m.byCredit(title, channelKeys(artist)); id != "" {
		return id
	}
	for _, dash := range []string{" - ", " – ", " — "} {
		if who, what, ok := strings.Cut(title, dash); ok {
			var keys []string
			for _, a := range splitArtists(who) {
				keys = append(keys, nameKeys(a)...)
			}
			if id := m.byCredit(what, keys); id != "" {
				return id
			}
		}
	}
	return ""
}

func (m *matcher) byCredit(title string, keys []string) string {
	var credited []matched
	for _, c := range m.byTitle[Fold(bareTitle(title))] {
		for _, k := range keys {
			if c.names[k] {
				credited = append(credited, c)
				break
			}
		}
	}
	return pickVersion(credited, title)
}

// pickVersion is the one of the songs (same bare title, same artist) that the entry's title
// names: the only one; the one whose whole title is the entry's; the one whose version
// words are the entry's ("Live", "Acoustic", "Remastered 2011", none for the plain song).
// Several that the title does not tell apart are none: a listen not counted is better than
// one counted for another recording.
func pickVersion(songs []matched, title string) string {
	if len(songs) <= 1 {
		if len(songs) == 1 {
			return songs[0].id
		}
		return ""
	}
	whole := Fold(title)
	var found string
	for _, c := range songs {
		if c.title == whole {
			if found != "" {
				return ""
			}
			found = c.id
		}
	}
	if found != "" {
		return found
	}
	words := versionWords(title)
	for _, c := range songs {
		if c.version == words {
			if found != "" {
				return ""
			}
			found = c.id
		}
	}
	return found
}

// versionWords are the words of a title that its bare title leaves out, folded and in
// order, without what a site adds to any upload ("Official Video", "Lyrics", "HD"): what
// tells a live or a remastered recording from the song.
func versionWords(title string) string {
	bare := map[string]bool{}
	for _, w := range strings.Fields(Fold(bareTitle(title))) {
		bare[w] = true
	}
	var out []string
	for _, w := range strings.Fields(Fold(title)) {
		if !bare[w] && !uploadWords[w] {
			out = append(out, w)
		}
	}
	return strings.Join(out, " ")
}

// uploadWords are what a site adds to the title of an upload, whatever recording it is.
var uploadWords = map[string]bool{
	"official": true, "video": true, "music": true, "audio": true, "lyric": true, "lyrics": true,
	"hd": true, "hq": true, "4k": true, "mv": true, "visualizer": true, "visualiser": true, "clip": true,
	"topic": true, "full": true, "explicit": true, "clean": true,
}

// listenNeeds is how long a song must have played to be a listen: half of it or four
// minutes, whichever comes first (the players' rule: api/music.go, musicPlayed).
func listenNeeds(durationMs int64) time.Duration {
	half := time.Duration(durationMs) * time.Millisecond / 2
	return min(half, 4*time.Minute)
}

// settleOne says what an entry of a history is: its song and whether it is a listen.
// Takeout says when a song began and not how long it played: a song is taken to have
// played until the next entry began ([next]), and is a listen when that was long enough;
// the newest entry has nothing after it, and is not a listen until a later import shows
// it played long enough. A listen stays one, except a song of the main site once the
// profile no longer counts those. changed is false when the entry stays as it was.
func (m *matcher) settleOne(e store.MusicImportedEntry, next *time.Time, videoToo bool) (store.MusicImportedEntry, bool) {
	out := e
	out.WasTrack, out.WasOutcome = e.TrackID, e.Outcome
	if e.Outcome == store.ImportedListen && e.TrackID != "" {
		if e.Service != "video" || videoToo {
			return e, false
		}
		out.Outcome = store.ImportedOther
		return out, true
	}
	out.TrackID = m.match(e.Title, e.Artist)
	switch {
	case out.TrackID == "":
		out.Outcome = store.ImportedMissing
	case e.Service == "video" && !videoToo:
		out.Outcome = store.ImportedOther
	case next == nil || next.Sub(e.At) < listenNeeds(m.duration[out.TrackID]):
		out.Outcome = store.ImportedShort
	default:
		out.Outcome = store.ImportedListen
	}
	return out, out.TrackID != e.TrackID || out.Outcome != e.Outcome
}

// settleImported settles a run of entries, oldest first (the last of them the newest).
func (m *matcher) settleImported(entries []store.MusicImportedEntry, videoToo bool) (changed []store.MusicImportedEntry) {
	for i, e := range entries {
		var next *time.Time
		if i+1 < len(entries) {
			next = &entries[i+1].At
		}
		if c, ok := m.settleOne(e, next, videoToo); ok {
			changed = append(changed, c)
		}
	}
	return changed
}

// importVideoKey is the setting that says a profile counts songs played on the main site
// too (a bool: off when not set).
func importVideoKey(scope string) string { return "music.import.video." + scope }

// ImportVideoToo says whether a profile counts the songs it played on the service's main
// site as listens, as well as the music service's.
func (s *Service) ImportVideoToo(ctx context.Context, scope string) (bool, error) {
	var on bool
	_, err := s.store.GetSetting(ctx, importVideoKey(scope), &on)
	return on, err
}

// SetImportVideoToo sets it.
func (s *Service) SetImportVideoToo(ctx context.Context, scope string, on bool) error {
	return s.store.SetSetting(ctx, importVideoKey(scope), on)
}

// MatchImported matches a profile's imported history to the library as it is and counts
// the listens it has; listens says how many were new.
func (s *Service) MatchImported(ctx context.Context, scope string) (listens int, err error) {
	tracks, err := s.store.MusicTracksToMatch(ctx)
	if err != nil {
		return 0, err
	}
	return s.matchImported(ctx, newMatcher(tracks), scope)
}

// importPage is how many entries a matching reads at a time. (A variable for the tests.)
var importPage = 2000

func (s *Service) matchImported(ctx context.Context, m *matcher, scope string) (int, error) {
	videoToo, err := s.ImportVideoToo(ctx, scope)
	if err != nil {
		return 0, err
	}
	listens := 0
	var changed []store.MusicImportedEntry
	settle := func() error {
		n, err := s.store.SettleMusicImported(ctx, scope, changed)
		listens += n
		changed = changed[:0]
		return err
	}
	// Read a page at a time, in order; an entry is settled once the one after it is read.
	var held *store.MusicImportedEntry
	var afterAt time.Time
	afterVideo := ""
	for {
		page, err := s.store.MusicImportedPage(ctx, scope, afterAt, afterVideo, importPage)
		if err != nil {
			return listens, err
		}
		for i := range page {
			if held != nil {
				if c, ok := m.settleOne(*held, &page[i].At, videoToo); ok {
					changed = append(changed, c)
				}
			}
			e := page[i]
			held = &e
		}
		if len(changed) >= importPage {
			if err := settle(); err != nil {
				return listens, err
			}
		}
		if len(page) < importPage {
			break
		}
		afterAt, afterVideo = page[len(page)-1].At, page[len(page)-1].Video
	}
	if held != nil {
		if c, ok := m.settleOne(*held, nil, videoToo); ok {
			changed = append(changed, c)
		}
	}
	return listens, settle()
}

// matchImportedAgain matches every profile's imported history that has entries no song
// was found for: a scan brought songs in.
func (s *Service) matchImportedAgain(ctx context.Context) error {
	scopes, err := s.store.MusicImportScopes(ctx)
	if err != nil || len(scopes) == 0 {
		return err
	}
	tracks, err := s.store.MusicTracksToMatch(ctx)
	if err != nil {
		return err
	}
	m := newMatcher(tracks)
	for _, scope := range scopes {
		n, err := s.matchImported(ctx, m, scope)
		if err != nil {
			return fmt.Errorf("profile %s: %w", scope, err)
		}
		if n > 0 {
			s.logImported(scope, n)
		}
	}
	return nil
}

func (s *Service) logImported(scope string, n int) {
	slog.Info("music: songs that came in took their imported listens", "profile", scope, "listens", n)
}
