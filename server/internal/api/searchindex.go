package api

import (
	"context"
	"log/slog"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/search"
	"github.com/roxy-media/roxy/server/internal/store"
)

// How much a word counts by where it stands: a name before the people, those before a
// description. (search.Search takes a result found by its name before all others.)
const (
	inName      = 1.0
	inOtherName = 0.92
	inArtist    = 0.85
	inGenre     = 0.78
	inPeople    = 0.7
	inAlbum     = 0.6
	inShow      = 0.55
	inFacts     = 0.45
	inText      = 0.3
)

// A cast is read this far: the people a title is known by, not everyone in one episode.
const searchPeople = 40

func titleDocs(titles []store.SearchTitle) []search.Doc {
	docs := make([]search.Doc, len(titles))
	for i, t := range titles {
		f := []search.Field{{Text: music.Fold(t.Title), Weight: inName, Name: true}}
		for _, n := range t.OtherNames {
			f = append(f, search.Field{Text: music.Fold(n), Weight: inOtherName, Name: true, Of: search.ByOtherName, Show: n})
		}
		f = append(f, search.Field{Text: music.Fold(strings.Join(t.Genres, " ")), Weight: inGenre, Of: search.ByGenre})
		for _, n := range upTo(t.Roles, searchPeople) {
			f = append(f, search.Field{Text: music.Fold(n), Weight: inPeople, Of: search.ByCharacter, Show: n})
		}
		for _, n := range upTo(t.People, searchPeople) {
			f = append(f, search.Field{Text: music.Fold(n), Weight: inPeople, Of: search.ByPerson, Show: n})
		}
		facts := t.Studio
		if t.Year > 0 {
			facts += " " + strconv.Itoa(t.Year)
		}
		f = append(f, search.Field{Text: music.Fold(facts), Weight: inFacts, Of: search.ByText},
			search.Field{Text: music.Fold(t.Tagline + " " + t.Overview), Weight: inText, Of: search.ByText})
		docs[i] = search.Doc{ID: t.ID, Fields: f}
	}
	return docs
}

func episodeDocs(eps []store.SearchEpisode, titles []store.SearchTitle) []search.Doc {
	shows := make(map[string][]search.Field, len(titles))
	for _, t := range titles {
		f := []search.Field{{Text: music.Fold(t.Title), Weight: inShow, Of: search.ByOtherName}}
		for _, n := range upTo(t.OtherNames, 12) {
			f = append(f, search.Field{Text: music.Fold(n), Weight: inShow, Of: search.ByOtherName})
		}
		shows[t.ID] = f
	}
	docs := make([]search.Doc, len(eps))
	for i, e := range eps {
		f := make([]search.Field, 0, 1+len(shows[e.SeriesID]))
		f = append(f, search.Field{Text: music.Fold(e.Title), Weight: inName, Name: true})
		docs[i] = search.Doc{ID: e.ID, Fields: append(f, shows[e.SeriesID]...)}
	}
	return docs
}

func songDocs(songs []store.SearchSong) []search.Doc {
	docs := make([]search.Doc, len(songs))
	for i, t := range songs {
		f := []search.Field{{Text: music.Fold(t.Title), Weight: inName, Name: true}}
		names := t.Artists
		if len(names) == 0 {
			names = []string{t.Artist}
		}
		for _, n := range names {
			f = append(f, search.Field{Text: music.Fold(n), Weight: inArtist, Name: true, Of: search.ByPerson})
		}
		f = append(f, search.Field{Text: music.Fold(t.Album), Weight: inAlbum, Of: search.ByOtherName},
			search.Field{Text: music.Fold(t.AlbumArtist), Weight: inAlbum, Of: search.ByPerson},
			search.Field{Text: music.Fold(strings.Join(t.Genres, " ")), Weight: inFacts, Of: search.ByGenre})
		if t.Year > 0 {
			f = append(f, search.Field{Text: strconv.Itoa(t.Year), Weight: inFacts, Of: search.ByText})
		}
		docs[i] = search.Doc{ID: t.ID, Fields: f}
	}
	return docs
}

func albumDocs(albums []store.SearchAlbum) []search.Doc {
	docs := make([]search.Doc, len(albums))
	for i, a := range albums {
		docs[i] = search.Doc{ID: a.ID, Fields: []search.Field{
			{Text: music.Fold(a.Title), Weight: inName, Name: true},
			{Text: music.Fold(a.Artist), Weight: inArtist, Name: true, Of: search.ByPerson},
			{Text: strconv.Itoa(a.Year), Weight: inFacts, Of: search.ByText},
		}}
	}
	return docs
}

func artistDocs(artists []store.SearchArtist) []search.Doc {
	docs := make([]search.Doc, len(artists))
	for i, a := range artists {
		docs[i] = search.Doc{ID: a.ID, Fields: []search.Field{{Text: music.Fold(a.Name), Weight: inName, Name: true}}}
	}
	return docs
}

func upTo[T any](list []T, n int) []T { return list[:min(len(list), n)] }

// kept is something worked out from the library that stands until the library changes: an
// index of all its songs takes a moment to make, and a search is asked for at every key.
type kept[T any] struct {
	mu      sync.Mutex
	version string
	value   *T
	took    time.Duration
	at      time.Time
	making  bool
}

// Making an index again waits: while a scan adds files the library changes every second.
const (
	quickEnough = 60 * time.Millisecond // made anew at once, on the request that needs it
	restBetween = 20                    // else at most one part in so many of the time goes into making it
)

// get answers the value for version, made now when there is none or making it is quick;
// else the one before, while a new one is made behind it.
func (k *kept[T]) get(ctx context.Context, what, version string, make func(context.Context) (*T, error)) (*T, error) {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.value != nil && k.version == version {
		return k.value, nil
	}
	if k.value == nil || k.took < quickEnough {
		// (Under the lock: others that ask meanwhile want this same one.)
		err := k.fill(ctx, version, make)
		return k.value, err
	}
	if !k.making && time.Since(k.at) > restBetween*k.took {
		k.making = true
		safe.Go("search: "+what, func() {
			start := time.Now()
			v, err := make(context.WithoutCancel(ctx))
			k.mu.Lock()
			defer k.mu.Unlock()
			k.making = false
			if err != nil {
				slog.Warn("search: the index could not be made anew", "of", what, "err", err)
				return
			}
			k.value, k.version, k.took, k.at = v, version, time.Since(start), time.Now()
		})
	}
	return k.value, nil
}

func (k *kept[T]) fill(ctx context.Context, version string, make func(context.Context) (*T, error)) error {
	start := time.Now()
	v, err := make(ctx)
	if err != nil {
		if k.value != nil && ctx.Err() == nil {
			slog.Warn("search: the index could not be made anew", "err", err)
			return nil // the one before is better than none
		}
		return err
	}
	k.value, k.version, k.took, k.at = v, version, time.Since(start), time.Now()
	return nil
}
