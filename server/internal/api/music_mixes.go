package api

import (
	"net/http"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/store"
)

// musicMixInfo is a mix as a tile shows it.
type musicMixInfo struct {
	ID         string   `json:"id"`
	Kind       string   `json:"kind"`
	Name       string   `json:"name"`
	Note       string   `json:"note"`
	TrackCount int      `json:"trackCount"`
	Art        []string `json:"art"` // a few of its songs' pictures, three at most
}

// mixCovers is how many pictures a mix names, and mixLook among how many of its first
// songs they are looked for.
const (
	mixCovers = 3
	mixLook   = 12
)

func mixInfo(m music.Mix, songs []model.MusicTrack, used map[string]bool) musicMixInfo {
	out := musicMixInfo{ID: m.ID, Kind: m.Kind, Name: m.Name, Note: m.Note, TrackCount: len(m.Songs), Art: []string{}}
	// Pictures no mix before it shows come first: a favourite song is in most of them.
	for _, again := range []bool{false, true} {
		for _, t := range songs {
			if len(out.Art) == mixCovers {
				break
			}
			if t.Art == "" || used[t.Art] != again || has(out.Art, t.Art) {
				continue
			}
			out.Art = append(out.Art, t.Art)
		}
	}
	for _, a := range out.Art {
		used[a] = true
	}
	return out
}

func has(list []string, v string) bool {
	for _, x := range list {
		if x == v {
			return true
		}
	}
	return false
}

// GET /v1/music/mixes -> {mixes: [{id, kind, name, note, trackCount, art}]}: runs of songs
// made for the profile (music/mixes.go), the same ones all day. None in a library too
// small to make one from.
func (s *Server) musicMixes(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	mixes, err := s.music.Mixes(r.Context(), p.ScopeID, time.Now())
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The first songs of all of them, read at once for their pictures.
	var ids []string
	for _, m := range mixes {
		ids = append(ids, m.Songs[:min(len(m.Songs), mixLook)]...)
	}
	by := map[string]model.MusicTrack{}
	if len(ids) > 0 {
		tracks, _, err := s.store.ListMusicTracks(r.Context(), p.ScopeID, store.MusicTrackQuery{IDs: ids})
		if err != nil {
			serverError(w, r, err)
			return
		}
		for _, t := range tracks {
			by[t.ID] = t
		}
	}
	out := make([]musicMixInfo, 0, len(mixes))
	used := map[string]bool{}
	for _, m := range mixes {
		var songs []model.MusicTrack
		for _, id := range m.Songs[:min(len(m.Songs), mixLook)] {
			if t, ok := by[id]; ok {
				songs = append(songs, t)
			}
		}
		out = append(out, mixInfo(m, songs, used))
	}
	writeTagged(w, r, map[string]any{"mixes": out})
}

// GET /v1/music/mixes/{id} -> {mix, tracks}: one of them, with its songs in their order.
func (s *Server) musicMix(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	mixes, err := s.music.Mixes(r.Context(), p.ScopeID, time.Now())
	if err != nil {
		serverError(w, r, err)
		return
	}
	id := chi.URLParam(r, "id")
	for _, m := range mixes {
		if m.ID != id {
			continue
		}
		tracks, _, err := s.store.ListMusicTracks(r.Context(), p.ScopeID, store.MusicTrackQuery{IDs: m.Songs})
		if err != nil {
			serverError(w, r, err)
			return
		}
		writeTagged(w, r, map[string]any{"mix": mixInfo(m, tracks, map[string]bool{}), "tracks": orEmptyTracks(tracks)})
		return
	}
	writeError(w, 404, "mix not found")
}
