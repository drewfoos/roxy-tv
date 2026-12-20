package music

import (
	"context"
	"strings"

	"github.com/roxy-media/roxy/server/internal/store"
)

// Whether the library has a song that something else names (a suggestion of a music
// source, a song that was just fetched): answered by the imported history's own matcher
// (imported.go), so that "the library has it" means one thing everywhere: a song of the
// same bare title that credits one of the artists, under the names the profile's history
// taught it. Never by a title alone.

// LibraryMatcher finds songs, artists and releases of the library by what another
// service calls them. It is made for one state of the library (Service.LibraryMatcher
// keeps it until the library's songs change) and is not changed after: WithNames
// answers a copy.
type LibraryMatcher struct {
	m      *matcher
	albums map[string][][]string // an album's folded bare title -> the keys of its artist, an album each
}

// LibraryMatcher is the matcher for the library as it is. It is kept until the songs
// change (the library's shape counter): two statements to make, one to find it unchanged.
func (s *Service) LibraryMatcher(ctx context.Context) (*LibraryMatcher, error) {
	_, shape, err := s.store.MusicVersions(ctx)
	if err != nil {
		return nil, err
	}
	s.matchMu.Lock()
	if s.matchKept != nil && s.matchShape == shape {
		kept := s.matchKept
		s.matchMu.Unlock()
		return kept, nil
	}
	s.matchMu.Unlock()
	tracks, err := s.store.MusicTracksToMatch(ctx)
	if err != nil {
		return nil, err
	}
	albums, err := s.store.MusicAlbumsToMatch(ctx)
	if err != nil {
		return nil, err
	}
	lm := &LibraryMatcher{m: newMatcher(tracks), albums: map[string][][]string{}}
	for _, a := range albums {
		key := Fold(bareTitle(a.Title))
		lm.albums[key] = append(lm.albums[key], nameKeys(a.Artist))
	}
	s.matchMu.Lock()
	s.matchKept, s.matchShape = lm, shape
	s.matchMu.Unlock()
	return lm, nil
}

// ImportNames are the names a profile's imported history gives artists of the library
// (米津玄師 for Kenshi Yonezu): the ones its entries taught (learnAliases) and, before
// them, the ones the profile said itself. Both sides folded. A walk over the whole
// history: asked for when a profile's rows are made, not at every request.
func (s *Service) ImportNames(ctx context.Context, lm *LibraryMatcher, scope string) (map[string]string, error) {
	ev := aliasEvidence{}
	if err := s.eachImportedPage(ctx, scope, func(page []store.MusicImportedEntry) error {
		for _, e := range page {
			lm.m.note(ev, e)
		}
		return nil
	}); err != nil {
		return nil, err
	}
	names := ev.learnAliases()
	said, err := s.ImportAliases(ctx, scope)
	if err != nil {
		return nil, err
	}
	for name, artist := range said {
		names[Fold(name)] = Fold(artist)
	}
	return names, nil
}

// WithNames is the matcher with a profile's names for artists (ImportNames).
func (lm *LibraryMatcher) WithNames(names map[string]string) *LibraryMatcher {
	if len(names) == 0 {
		return lm
	}
	return &LibraryMatcher{m: lm.m.withAliases(names), albums: lm.albums}
}

// credits are the forms a song's artists are tried in: all of them as one credit, then
// each alone (the library may credit any one of them).
func credits(artists []string) []string {
	out := make([]string, 0, len(artists)+1)
	if len(artists) > 1 {
		out = append(out, strings.Join(artists, ", "))
	}
	return append(out, artists...)
}

// Song is the song of the library that a title and its artists name: its id, or "" when
// there is none or the library has several recordings the title does not tell apart.
// has says whether the library has the song at all (also when it cannot say which).
func (lm *LibraryMatcher) Song(title string, artists []string) (id string, has bool) {
	forms := credits(artists)
	for _, a := range forms {
		if id := lm.m.match(title, a); id != "" {
			return id, true
		}
	}
	return "", len(lm.Songs(title, artists)) > 0
}

// Songs are all the songs of the library a title and its artists may name: every
// recording of that bare title, of the same kind, that credits one of them.
func (lm *LibraryMatcher) Songs(title string, artists []string) []string {
	seen := map[string]bool{}
	var out []string
	for _, a := range credits(artists) {
		named := splitArtists(a)
		keys := append(channelKeys(a), lm.m.aliasOf(a)...)
		if len(named) > 1 {
			keys = append(keys, nameKeys(named[0])...)
			keys = append(keys, lm.m.aliasOf(named[0])...)
		}
		for _, c := range lm.m.creditedBy(title, keys, nameWords(a)) {
			if !seen[c.id] {
				seen[c.id] = true
				out = append(out, c.id)
			}
		}
	}
	return out
}

// HasArtist says whether the library credits an artist of this name (or of the name the
// profile's history gives them).
func (lm *LibraryMatcher) HasArtist(name string) bool {
	for _, k := range append(nameKeys(name), lm.m.aliasOf(name)...) {
		if lm.m.artistKeys[k] {
			return true
		}
	}
	return false
}

// HasRelease says whether the library has an album or a single of this title by one of
// these artists: an album of that bare title by them, or a song of that title that
// credits them (a single is its song).
func (lm *LibraryMatcher) HasRelease(title string, artists []string) bool {
	if _, has := lm.Song(title, artists); has {
		return true
	}
	theirs := map[string]bool{}
	for _, a := range artists {
		for _, k := range append(nameKeys(a), lm.m.aliasOf(a)...) {
			theirs[k] = true
		}
	}
	for _, by := range lm.albums[Fold(bareTitle(title))] {
		for _, k := range by {
			if theirs[k] {
				return true
			}
		}
	}
	return false
}

// SongKey names a song whoever names it: its bare title and its first artist, folded.
// "Europapa (Official Video)" by "Joost" and "Europapa" by Joost and a guest are one key.
func SongKey(title string, artists []string) string {
	first := ""
	for _, a := range artists {
		if named := splitArtists(a); len(named) > 0 {
			first = named[0]
			break
		}
	}
	return Fold(bareTitle(title)) + "\x1f" + Fold(first)
}

// ArtistKey names an artist whoever names them.
func ArtistKey(name string) string { return Fold(name) }

// SplitCredit are the artists one credit names ("A & B", "A feat. B").
func SplitCredit(credit string) []string { return splitArtists(credit) }
