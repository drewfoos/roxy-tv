package musicdiscover

import (
	"crypto/sha256"
	"encoding/hex"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Named is an artist (or an album) as the source names it: the name, and its ref where
// the source has a page for it.
type Named struct {
	Name string `json:"name"`
	Ref  string `json:"ref,omitempty"`
}

// AlbumOf is the album a song is on.
type AlbumOf struct {
	Title string `json:"title"`
	Ref   string `json:"ref,omitempty"`
}

// Card is one thing Discover shows: a song, an album (or a single, or an EP) or an artist
// that the source suggests. It is not a row of the library: it has no id of the
// library's and no heart. A song that is in the library after all (on an artist's or an
// album's page, or once its get arrived) carries Track, the library's own song.
type Card struct {
	Kind string `json:"kind"` // "song", "album" or "artist"
	// Ref is the source's name for it: what a get, an artist's page or an album's page
	// is asked for by. Opaque.
	Ref string `json:"ref"`
	// Key names the thing whoever suggests it (a song on two cards, under two refs, has
	// one key): a get carries the key of its song.
	Key     string   `json:"key"`
	Title   string   `json:"title"` // an artist's name, on an artist's card
	Artists []Named  `json:"artists,omitempty"`
	Album   *AlbumOf `json:"album,omitempty"`
	Seconds int      `json:"seconds,omitempty"`
	Year    int      `json:"year,omitempty"`
	// Release, Songs: of an album's card, "album", "single" or "ep", and how many songs.
	Release string `json:"release,omitempty"`
	Songs   int    `json:"songs,omitempty"`
	// Art is the key of its picture: GET /v1/music/discover/art/{key}.
	Art string `json:"art,omitempty"`
	// Why says, in a few words, why it is suggested ("like Bye Bye Bye", "played 19 times").
	Why string `json:"why,omitempty"`
	// InLibrary: the library has it (an album or an artist on a page; a song then
	// carries Track instead).
	InLibrary bool `json:"inLibrary,omitempty"`
	// Get is the profile's get of this song, when it has one on its list.
	Get *Get `json:"get,omitempty"`
	// Track is the library's own song, when the song is in the library.
	Track *model.MusicTrack `json:"track,omitempty"`
	// track is the id of that song, until it is read (view.fill).
	track string
}

// names are the names of a card's artists.
func (c *Card) names() []string {
	out := make([]string, 0, len(c.Artists))
	for _, a := range c.Artists {
		out = append(out, a.Name)
	}
	return out
}

// credit is a card's artists as one line.
func (c *Card) credit() string { return strings.Join(c.names(), ", ") }

// publicKey is a key as the apps see it: a short name of it, with none of its text (the
// key itself holds a control character, and nothing needs to read it).
func publicKey(kind, key string) string {
	sum := sha256.Sum256([]byte(kind + "\x1f" + key))
	return hex.EncodeToString(sum[:8])
}

// songKeyOf, artistKeyOf, releaseKeyOf are the keys things are hidden and matched by.
func songKeyOf(title string, artists []string) string { return music.SongKey(title, artists) }

func named(in musicsource.NamedList) []Named {
	out := make([]Named, 0, len(in))
	for _, a := range in {
		out = append(out, Named{Name: a.Name, Ref: a.Ref})
	}
	return out
}

// songCard is a song of the source as a card.
func songCard(s musicsource.Song) Card {
	c := Card{Kind: "song", Ref: s.Ref, Title: s.Title, Artists: named(s.Artists), Seconds: int(s.Seconds), Year: int(s.Year), Art: s.Art}
	if s.Album != nil {
		c.Album = &AlbumOf{Title: s.Album.Title, Ref: s.Album.Ref}
	}
	c.Key = publicKey("song", songKeyOf(c.Title, c.names()))
	return c
}

func albumCard(a musicsource.Album) Card {
	c := Card{Kind: "album", Ref: a.Ref, Title: a.Title, Artists: named(a.Artists), Year: int(a.Year), Release: a.Kind, Songs: int(a.Songs), Art: a.Art}
	c.Key = publicKey("album", songKeyOf(c.Title, c.names()))
	return c
}

func artistCard(a musicsource.Artist) Card {
	return Card{Kind: "artist", Ref: a.Ref, Title: a.Name, Art: a.Art, Key: publicKey("artist", music.ArtistKey(a.Name))}
}

// hiddenKey is the key a card is hidden by, in its kind.
func hiddenKey(c *Card) string {
	if c.Kind == "artist" {
		return music.ArtistKey(c.Title)
	}
	return songKeyOf(c.Title, c.names())
}

// seedOf is a card as a seed for the source: its facts, and its ref (it came from there).
func seedOf(c Card) musicsource.Seed {
	seed := musicsource.Seed{Title: c.Title, Artists: c.names(), Seconds: c.Seconds, Ref: c.Ref}
	if c.Album != nil {
		seed.Album = c.Album.Title
	}
	return seed
}

// Get is a profile's get of a song, as the apps see it.
type Get struct {
	ID string `json:"id"`
	// Ref, Key: the song's name at the source and its key (a card's Key).
	Ref     string `json:"ref"`
	Key     string `json:"key"`
	Title   string `json:"title"`
	Artist  string `json:"artist"`
	Album   string `json:"album,omitempty"`
	Seconds int    `json:"seconds,omitempty"`
	Art     string `json:"art,omitempty"`
	// State: "queued", "fetching", "later" (the source holds back until RetryAt), "done"
	// (TrackID is the song), "failed" (Reason says why), "found" (the library came to
	// have it another way: TrackID).
	State string `json:"state"`
	// Progress: how far a fetch is, 0 to 1, where the source says.
	Progress float64 `json:"progress,omitempty"`
	// Reason is why it failed or waits, in a word; Message the same for a person.
	Reason  string     `json:"reason,omitempty"`
	Message string     `json:"message,omitempty"`
	RetryAt *time.Time `json:"retryAt,omitempty"`
	TrackID string     `json:"trackId,omitempty"`
	// Track is the library's song once it is there.
	Track     *model.MusicTrack `json:"track,omitempty"`
	CreatedAt time.Time         `json:"createdAt"`
	UpdatedAt time.Time         `json:"updatedAt"`
}

func (s *Service) getOut(g store.MusicGet) Get {
	out := Get{ID: g.ID, Ref: g.Ref, Key: publicKey("song", g.SongKey), Title: g.Title, Artist: g.Artist, Album: g.Album, Seconds: g.Seconds, Art: g.Art,
		State: g.State, Reason: g.Reason, RetryAt: g.RetryAt, TrackID: g.TrackID, CreatedAt: g.CreatedAt, UpdatedAt: g.UpdatedAt}
	if g.State == store.GetFailed || g.State == store.GetLater {
		out.Message = reasonWords(g.Reason, g.Message)
	}
	if g.State == store.GetFetching {
		s.mu.Lock()
		out.Progress = s.progress[g.ID]
		s.mu.Unlock()
	}
	return out
}

// reasonWords says a reason for a person: Roxy's own words for the reasons it knows, else
// the source's (text from outside, cut and cleaned where it was read; shown as text).
func reasonWords(reason, said string) string {
	switch reason {
	case "not_found":
		return "The source could not find this song."
	case "refused", "later":
		return "The source is being held back where it gets songs. It will try again later."
	case "too_long":
		return "That is too long to be a song."
	case "no_room":
		return "There is no room left for it."
	case "lost":
		return "The source no longer knows of this request. Try again."
	case "unseen":
		return "It was fetched, but did not show up in a music folder. Does the source save into one of Roxy's music folders?"
	case "source_away":
		return "The source did not answer."
	case "source_changed":
		return "The music source was changed while this was being fetched. Try again."
	case "unsupported":
		return "The source cannot fetch songs."
	}
	if said != "" {
		return said
	}
	return "The source could not fetch it."
}
