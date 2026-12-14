package api

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Playlists (docs/api/music.md): a profile's own lists of songs. Another profile's list
// is not there (404), whoever asks.

type playlistBody struct {
	Name     *string  `json:"name"`
	TrackIDs []string `json:"trackIds"`
	// EntryIDs: the playlist's entries in the order they should be in (PUT .../order), or
	// the entries to take out (POST .../remove).
	EntryIDs []int64 `json:"entryIds"`
}

func readPlaylistBody(w http.ResponseWriter, r *http.Request) (playlistBody, bool) {
	var b playlistBody
	// A playlist of the largest size, named in full, is under a megabyte.
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return b, false
	}
	if len(b.TrackIDs) > store.MaxPlaylistEntries || len(b.EntryIDs) > store.MaxPlaylistEntries {
		writeErrorCode(w, 400, "too_many_songs", "too many songs for one request")
		return b, false
	}
	return b, true
}

// GET /v1/music/playlists -> {playlists}: the profile's, the one changed last first.
func (s *Server) musicPlaylists(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	lists, err := s.store.ListMusicPlaylists(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"playlists": lists})
}

// POST /v1/music/playlists {name, trackIds?} -> playlist
func (s *Server) musicCreatePlaylist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	b, ok := readPlaylistBody(w, r)
	if !ok {
		return
	}
	name := ""
	if b.Name != nil {
		name = store.CleanPlaylistName(*b.Name)
	}
	if name == "" {
		writeError(w, 400, "a playlist needs a name")
		return
	}
	list, err := s.store.CreateMusicPlaylist(r.Context(), p.ScopeID, name, b.TrackIDs)
	if errors.Is(err, store.ErrTooManyPlaylists) {
		writeErrorCode(w, 400, "too_many_playlists", "that is as many playlists as a profile has ("+strconv.Itoa(store.MaxPlaylists)+"); delete one first")
		return
	}
	if errors.Is(err, store.ErrPlaylistFull) {
		writeErrorCode(w, 400, "playlist_full", "that is more songs than a playlist holds ("+strconv.Itoa(store.MaxPlaylistEntries)+")")
		return
	}
	if errors.Is(err, store.ErrTooManyPlaylistEntries) {
		writeErrorCode(w, 400, "playlists_full", playlistsFull)
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 201, list)
}

// GET /v1/music/playlists/{id}?limit=&offset= -> {playlist, tracks, total}: the songs in
// the list's order, each with its entryId. All of them, or with limit a page (a full list
// is ten thousand songs: megabytes in one answer); total is how many the list has.
func (s *Server) musicPlaylist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	id := chi.URLParam(r, "id")
	list, err := s.store.GetMusicPlaylist(r.Context(), p.ScopeID, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if list == nil {
		writeError(w, 404, "playlist not found")
		return
	}
	limit := min(max(queryInt(r, "limit", 0), 0), musicPageMax)
	entries, err := s.store.MusicPlaylistPage(r.Context(), p.ScopeID, id, limit, queryInt(r, "offset", 0))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if entries == nil {
		entries = []model.PlaylistEntry{}
	}
	writeTagged(w, r, map[string]any{"playlist": list, "tracks": entries, "total": list.TrackCount})
}

// playlistsFull is said when a profile's playlists hold as many songs as they may together.
var playlistsFull = "that is more songs than a profile's playlists hold together (" + strconv.Itoa(store.MaxPlaylistEntriesInAll) + "); take some out first"

// playlistChanged answers a change to a playlist with the playlist as it is now; after
// songs were added, also with `added`: the new entries in order, each `{entryId, trackId}`
// (none when no song asked for is there).
func (s *Server) playlistChanged(w http.ResponseWriter, r *http.Request, scope, id string, found bool, err error, added ...model.PlaylistPlace) {
	switch {
	case errors.Is(err, store.ErrPlaylistFull):
		writeErrorCode(w, 400, "playlist_full", "that is more songs than a playlist holds ("+strconv.Itoa(store.MaxPlaylistEntries)+")")
	case errors.Is(err, store.ErrTooManyPlaylistEntries):
		writeErrorCode(w, 400, "playlists_full", playlistsFull)
	case err != nil:
		serverError(w, r, err)
	case !found:
		writeError(w, 404, "playlist not found")
	default:
		list, err := s.store.GetMusicPlaylist(r.Context(), scope, id)
		if err != nil {
			serverError(w, r, err)
			return
		}
		if list == nil { // deleted (from another device) between the adding and this reading
			writeError(w, 404, "playlist not found")
			return
		}
		if added != nil {
			writeJSON(w, 200, struct {
				*model.MusicPlaylist
				Added []model.PlaylistPlace `json:"added"`
			}{list, added})
			return
		}
		writeJSON(w, 200, list)
	}
}

// PATCH /v1/music/playlists/{id} {name} -> playlist
func (s *Server) musicRenamePlaylist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	b, ok := readPlaylistBody(w, r)
	if !ok {
		return
	}
	name := ""
	if b.Name != nil {
		name = store.CleanPlaylistName(*b.Name)
	}
	if name == "" {
		writeError(w, 400, "a playlist needs a name")
		return
	}
	id := chi.URLParam(r, "id")
	found, err := s.store.RenameMusicPlaylist(r.Context(), p.ScopeID, id, name)
	s.playlistChanged(w, r, p.ScopeID, id, found, err)
}

// DELETE /v1/music/playlists/{id} -> 204. The songs themselves stay.
func (s *Server) musicDeletePlaylist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	found, err := s.store.DeleteMusicPlaylist(r.Context(), p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if !found {
		writeError(w, 404, "playlist not found")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/music/playlists/{id}/tracks {trackIds} -> playlist: the songs are added at
// the end, in the order given. A song already in the list is added again (its entry is
// its own): a client that wants no doubles leaves them out.
func (s *Server) musicPlaylistAdd(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	b, ok := readPlaylistBody(w, r)
	if !ok {
		return
	}
	id := chi.URLParam(r, "id")
	places, found, err := s.store.AddToMusicPlaylistPlaces(r.Context(), p.ScopeID, id, b.TrackIDs)
	s.playlistChanged(w, r, p.ScopeID, id, found, err, places...)
}

// POST /v1/music/playlists/{id}/remove {entryIds} -> playlist: those entries are taken out.
func (s *Server) musicPlaylistRemove(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	b, ok := readPlaylistBody(w, r)
	if !ok {
		return
	}
	id := chi.URLParam(r, "id")
	found, err := s.store.RemoveFromMusicPlaylist(r.Context(), p.ScopeID, id, b.EntryIDs)
	s.playlistChanged(w, r, p.ScopeID, id, found, err)
}

// PUT /v1/music/playlists/{id}/order {entryIds} -> playlist: the entries in the order
// given. Entries the order leaves out keep their order after the ones it names.
func (s *Server) musicPlaylistOrder(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	b, ok := readPlaylistBody(w, r)
	if !ok {
		return
	}
	id := chi.URLParam(r, "id")
	found, err := s.store.OrderMusicPlaylist(r.Context(), p.ScopeID, id, b.EntryIDs)
	s.playlistChanged(w, r, p.ScopeID, id, found, err)
}
