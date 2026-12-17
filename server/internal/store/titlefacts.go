package store

import (
	"context"
	"sync"
)

// A title's card says what the files under it hold: its audio languages (a series': its
// episodes' together) and, for a series, how many episodes it has. Worked out from every
// episode's files on every list, it was most of what Browse and Home's rows cost: 21 of
// 25 ms for a library of 111 titles. What is worked out is kept for as long as everything
// it is read from stands: the items (items_version, counted by triggers on every change
// to an items row) and their files' sources and streams (counted here).
//
// EVERY function that writes media_sources or media_streams calls mediaChanged, after its
// write (a deferred call does). A test reads the store's source and fails on one that
// does not (TestEveryWriteToAMediaTableIsCounted).

// mediaChanged says that a file's source or streams were written.
func (s *Store) mediaChanged() { s.media.Add(1) }

// titleFacts is what is kept, with the two counts it was read at. A title asked for and
// found to have none is kept as none (an empty list, -1 episodes).
type titleFacts struct {
	mu        sync.Mutex
	items     int64
	media     uint64
	languages map[string][]string
	episodes  map[string]int
}

// maxTitleFacts: past this many titles kept, all are let go (a library has hundreds).
const maxTitleFacts = 50000

// at makes the kept facts those of these counts (they only grow): false when they are
// older than what is kept, and then nothing is kept or answered from what is.
func (f *titleFacts) at(items int64, media uint64) bool {
	if items < f.items || media < f.media {
		return false
	}
	if items != f.items || media != f.media || f.languages == nil || len(f.languages)+len(f.episodes) > maxTitleFacts {
		f.items, f.media = items, media
		f.languages, f.episodes = map[string][]string{}, map[string]int{}
	}
	return true
}

// TitleFacts: per title, its audio languages (titles with none are absent), and per
// series, its episodes in the library (series with none are absent).
type TitleFacts struct {
	Languages map[string][]string
	Episodes  map[string]int
}

// TitleFactsFor is AudioLanguagesFor(titles) and EpisodeCountsFor(series), each title
// worked out once for as long as nothing it is read from changes: a list read again (a
// page opened again, the next minute's Home) costs one statement.
func (s *Store) TitleFactsFor(ctx context.Context, titles, series []string) (TitleFacts, error) {
	out := TitleFacts{Languages: map[string][]string{}, Episodes: map[string]int{}}
	if len(titles) == 0 && len(series) == 0 {
		return out, nil
	}
	// The counts first, then the facts: a change made meanwhile leaves newer facts under
	// older counts, which the next call lets go. Never older facts under newer counts.
	media := s.media.Load()
	items, err := s.ItemsVersion(ctx)
	if err != nil {
		return out, err
	}
	f := &s.facts
	f.mu.Lock()
	keep := f.at(items, media)
	var needLangs, needEps []string
	for _, id := range titles {
		if l, ok := f.languages[id]; ok && keep {
			if len(l) > 0 {
				out.Languages[id] = append([]string(nil), l...) // the caller's own: the kept one stays as read
			}
		} else {
			needLangs = append(needLangs, id)
		}
	}
	for _, id := range series {
		if n, ok := f.episodes[id]; ok && keep {
			if n >= 0 {
				out.Episodes[id] = n
			}
		} else {
			needEps = append(needEps, id)
		}
	}
	f.mu.Unlock()
	var langs map[string][]string
	var eps map[string]int
	if len(needLangs) > 0 {
		if langs, err = s.AudioLanguagesFor(ctx, needLangs); err != nil {
			return out, err
		}
	}
	if len(needEps) > 0 {
		if eps, err = s.EpisodeCountsFor(ctx, needEps); err != nil {
			return out, err
		}
	}
	f.mu.Lock()
	keep = keep && f.items == items && f.media == media
	for _, id := range needLangs {
		l := langs[id]
		if len(l) > 0 {
			out.Languages[id] = l
		}
		if keep {
			f.languages[id] = append([]string{}, l...)
		}
	}
	for _, id := range needEps {
		n, ok := eps[id]
		if ok {
			out.Episodes[id] = n
		} else {
			n = -1
		}
		if keep {
			f.episodes[id] = n
		}
	}
	f.mu.Unlock()
	return out, nil
}
