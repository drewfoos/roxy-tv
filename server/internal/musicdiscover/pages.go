package musicdiscover

import (
	"context"
	"errors"
	"slices"
	"strings"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicsource"
)

// The pages behind the rows: a search at the source, an artist's page, an album's page,
// and the songs like a suggested song. Each is a call a page waits for (never in the
// background lane), kept for a while, and looked at against the library for the profile
// that asks. On these pages nothing is left out: a song the library has is shown as the
// library's own song, an album or an artist it has says so.

// ErrCannot: the source cannot do what the page needs.
var ErrCannot = errors.New("the music source cannot do that")

// FoundPage is what a search at the source found, for a profile. (CanGet, here and on
// the other pages: the source fetches songs, so a song's card has a Get.)
type FoundPage struct {
	Songs   []Card `json:"songs"`
	Albums  []Card `json:"albums"`
	Artists []Card `json:"artists"`
	// Here are the songs it found that the library has: the source knows songs by more
	// than their names (what they were in, a line of the words), and the library's own
	// search may not have found them.
	Here   []model.MusicTrack `json:"here"`
	CanGet bool               `json:"canGet"`
}

// canGet: the source said it fetches songs.
func (s *Service) canGet() bool {
	_, about, _ := s.source()
	return about.Does("fetch")
}

// Search asks the source for songs, albums and artists by words: the songs and albums
// the library lacks, and the artists (the ones it has say so, and come last).
func (s *Service) Search(ctx context.Context, scope, query string) (*FoundPage, error) {
	c, about, gen := s.source()
	if c == nil {
		return nil, ErrNoSource
	}
	if about != nil && !about.Does("search") {
		return nil, ErrCannot
	}
	query = strings.Join(strings.Fields(musicsource.Text(query)), " ")
	if query == "" {
		return &FoundPage{Songs: []Card{}, Albums: []Card{}, Artists: []Card{}, Here: []model.MusicTrack{}, CanGet: s.canGet()}, nil
	}
	key := music.Fold(query)
	found, ok := s.found.get(key, s.Now())
	if !ok {
		var err error
		found, err = c.Search(ctx, query, 20)
		s.heard(gen, err)
		if err != nil {
			return nil, err
		}
		s.found.put(key, found, s.Now())
	}
	v, err := s.viewOf(ctx, scope, s.namesOf(scope))
	if err != nil {
		return nil, err
	}
	var songs, albums, artists []Card
	for _, x := range found.Songs {
		songs = append(songs, songCard(x))
	}
	for _, x := range found.Albums {
		albums = append(albums, albumCard(x))
	}
	for _, x := range found.Artists {
		artists = append(artists, artistCard(x))
	}
	out := &FoundPage{Songs: []Card{}, Albums: []Card{}, Artists: []Card{}, Here: []model.MusicTrack{}, CanGet: s.canGet()}
	// (A song the library has is no song to get, also when the profile got it. A page that
	// was open while it arrived has its get's word.)
	var here []Card
	for _, c := range v.onPage(songs) {
		if !c.InLibrary {
			out.Songs = append(out.Songs, c)
		} else if !slices.ContainsFunc(here, func(h Card) bool { return h.track == c.track }) {
			here = append(here, c)
		}
	}
	for _, c := range v.onPage(albums) {
		if !c.InLibrary {
			out.Albums = append(out.Albums, c)
		}
	}
	var has []Card
	for _, c := range v.onPage(artists) {
		if c.InLibrary {
			has = append(has, c)
		} else {
			out.Artists = append(out.Artists, c)
		}
	}
	out.Artists = append(out.Artists, has...)
	if err := v.fill(ctx, s, scope, out.Songs, here); err != nil {
		return nil, err
	}
	for _, c := range here {
		if c.Track != nil {
			out.Here = append(out.Here, *c.Track)
		}
	}
	s.remember(out.Songs)
	s.remember(out.Albums)
	s.remember(out.Artists)
	return out, nil
}

// ArtistPage is an artist's page at the source, for a profile.
type ArtistPage struct {
	Artist  Card   `json:"artist"`
	Songs   []Card `json:"songs"`
	Albums  []Card `json:"albums"`
	Singles []Card `json:"singles"`
	Similar []Card `json:"similar"`
	CanGet  bool   `json:"canGet"`
}

// Artist is an artist's page: their top songs, their albums and singles, and artists
// like them.
func (s *Service) Artist(ctx context.Context, scope, ref string) (*ArtistPage, error) {
	c, about, gen := s.source()
	if c == nil {
		return nil, ErrNoSource
	}
	if about != nil && !about.Does("artist") {
		return nil, ErrCannot
	}
	page, err := s.artistPage(ctx, c, gen, ref)
	if err != nil {
		return nil, err
	}
	v, err := s.viewOf(ctx, scope, s.namesOf(scope))
	if err != nil {
		return nil, err
	}
	var songs, albums, singles, similar []Card
	for _, x := range page.Songs {
		songs = append(songs, songCard(x))
	}
	theirs := []Named{{Name: page.Artist.Name, Ref: page.Artist.Ref}}
	own := func(c Card) Card { // an album listed without its artist is the page's artist's
		if len(c.Artists) == 0 {
			c.Artists = theirs
			c.Key = publicKey("album", songKeyOf(c.Title, c.names()))
		}
		return c
	}
	for _, x := range page.Albums {
		albums = append(albums, own(albumCard(x)))
	}
	for _, x := range page.Singles {
		singles = append(singles, own(albumCard(x)))
	}
	for _, x := range page.Similar {
		similar = append(similar, artistCard(x))
	}
	out := &ArtistPage{Artist: artistCard(page.Artist), Songs: v.onPage(songs), Albums: v.onPage(albums), Singles: v.onPage(singles), Similar: v.onPage(similar), CanGet: s.canGet()}
	out.Artist.InLibrary = v.lm.HasArtist(page.Artist.Name)
	if err := v.fill(ctx, s, scope, out.Songs); err != nil {
		return nil, err
	}
	s.remember([]Card{out.Artist})
	for _, list := range [][]Card{out.Songs, out.Albums, out.Singles, out.Similar} {
		s.remember(list)
	}
	return out, nil
}

// AlbumPage is an album's page at the source, for a profile.
type AlbumPage struct {
	Album  Card   `json:"album"`
	Songs  []Card `json:"songs"`
	CanGet bool   `json:"canGet"`
}

// Album is an album's songs in their order, each with its own get: there is no getting
// of an album as a whole.
func (s *Service) Album(ctx context.Context, scope, ref string) (*AlbumPage, error) {
	c, about, gen := s.source()
	if c == nil {
		return nil, ErrNoSource
	}
	if about != nil && !about.Does("album") {
		return nil, ErrCannot
	}
	page, ok := s.albums.get(ref, s.Now())
	if !ok {
		var err error
		page, err = c.Album(ctx, ref)
		s.heard(gen, err)
		if err != nil {
			return nil, err
		}
		s.albums.put(ref, page, s.Now())
	}
	v, err := s.viewOf(ctx, scope, s.namesOf(scope))
	if err != nil {
		return nil, err
	}
	album := albumCard(page.Album)
	var songs []Card
	for _, x := range page.Songs {
		card := songCard(x)
		// A song listed without its artists or its album is the album's.
		if len(card.Artists) == 0 {
			card.Artists = album.Artists
			card.Key = publicKey("song", songKeyOf(card.Title, card.names()))
		}
		if card.Album == nil {
			card.Album = &AlbumOf{Title: album.Title, Ref: album.Ref}
		}
		if card.Art == "" {
			card.Art = album.Art
		}
		songs = append(songs, card)
	}
	out := &AlbumPage{Album: album, Songs: v.onPage(songs), CanGet: s.canGet()}
	out.Album.InLibrary = v.lm.HasRelease(album.Title, album.names())
	if err := v.fill(ctx, s, scope, out.Songs); err != nil {
		return nil, err
	}
	s.remember([]Card{out.Album})
	s.remember(out.Songs)
	return out, nil
}

// SimilarPage is the songs like a suggested song, for a profile.
type SimilarPage struct {
	Song   Card   `json:"song"`
	Items  []Card `json:"items"`
	CanGet bool   `json:"canGet"`
}

// Similar is "More like this" of a suggested song: the songs like it that the library
// lacks. The song is one that was shown (by its ref).
func (s *Service) Similar(ctx context.Context, scope, ref string) (*SimilarPage, error) {
	c, about, gen := s.source()
	if c == nil {
		return nil, ErrNoSource
	}
	if about != nil && !about.Does("similar") {
		return nil, ErrCannot
	}
	card, ok := s.shown("song", ref)
	if !ok {
		return nil, ErrUnknownSong
	}
	songs, ok := s.similar.get("ref:"+ref, s.Now())
	if !ok {
		var err error
		songs, err = c.Similar(ctx, []musicsource.Seed{seedOf(card)}, 50)
		s.heard(gen, err)
		if err != nil {
			return nil, err
		}
		s.similar.put("ref:"+ref, songs, s.Now())
	}
	v, err := s.viewOf(ctx, scope, s.namesOf(scope))
	if err != nil {
		return nil, err
	}
	var cards []Card
	for _, x := range songs {
		if x.Ref == ref {
			continue
		}
		like := songCard(x)
		like.Why = "like " + card.Title
		cards = append(cards, like)
	}
	// The same rules as a row: not what the library has, not what the profile hid.
	out := &SimilarPage{Song: card, Items: v.suggest(cards, map[string]bool{}, 50), CanGet: s.canGet()}
	if err := v.fill(ctx, s, scope, out.Items); err != nil {
		return nil, err
	}
	s.remember(out.Items)
	return out, nil
}
