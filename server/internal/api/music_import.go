package api

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"sort"
	"strconv"
	"strings"

	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A profile's listening history brought in from a Google Takeout (music/imported.go).
// The page reads the history file in the browser and sends its entries as they are, in
// pieces (a history of years is larger than a request may be); the server reads them,
// keeps them, and matches them to the library when asked.

// importPiece is the most entries one request sends.
const importPiece = 5000

// importMisses is how many of the songs not in the library a summary lists.
const importMisses = 50

// GET /v1/music/import -> {entries, listens, short, other, missing, misses: [{title, artist, plays}], video, pending}
// What the profile's imported history came to.
func (s *Server) musicImport(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	s.writeImportSummary(w, r, p.ScopeID, nil)
}

func (s *Server) writeImportSummary(w http.ResponseWriter, r *http.Request, scope string, extra map[string]any) {
	sum, err := s.store.MusicImportSummaryOf(r.Context(), scope, importMisses)
	if err != nil {
		serverError(w, r, err)
		return
	}
	video, err := s.music.ImportVideoToo(r.Context(), scope)
	if err != nil {
		serverError(w, r, err)
		return
	}
	pending, err := s.music.ImportPending(r.Context(), scope)
	if err != nil {
		serverError(w, r, err)
		return
	}
	out := map[string]any{
		"entries": sum.Entries, "listens": sum.Listens, "short": sum.Short, "other": sum.Other,
		"missing": sum.Missing, "misses": sum.Misses, "video": video, "pending": pending,
	}
	for k, v := range extra {
		out[k] = v
	}
	writeJSON(w, 200, out)
}

// POST /v1/music/import/takeout {entries: [entry of watch-history.json, …]} -> {read, added, skipped}
// Entries of a Takeout's history file, as the file has them, at most importPiece a
// request. read: kept as entries that may be listens; added: of those, not kept before
// (a file sent again adds nothing); skipped: advertisements, removed videos, entries of
// other products.
func (s *Server) musicImportTakeout(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Entries []json.RawMessage `json:"entries"`
	}
	// A piece of entries as Takeout writes them is about 400 bytes an entry.
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<20)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	if len(b.Entries) > importPiece {
		writeErrorCode(w, 400, "too_many_entries", "send at most "+strconv.Itoa(importPiece)+" entries a request")
		return
	}
	entries, skipped := music.ReadTakeout(b.Entries)
	added, err := s.store.SaveMusicImported(r.Context(), p.ScopeID, entries)
	if errors.Is(err, store.ErrImportedFull) {
		writeErrorCode(w, 400, "import_full", "that is as much history as a profile keeps ("+strconv.Itoa(store.MaxMusicImported)+" entries)")
		return
	}
	if err == nil && added > 0 {
		err = s.music.ImportSent(r.Context(), p.ScopeID)
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]int{"read": len(entries), "added": added, "skipped": skipped})
}

// POST /v1/music/import/match {video?} -> the summary (as GET) and {added}
// Matches the profile's imported history to the library and counts its listens; added
// is how many listens were new. video (when sent) says whether songs played on the
// service's main site count too, from now on.
func (s *Server) musicImportMatch(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Video *bool `json:"video"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024)).Decode(&b); err != nil && !errors.Is(err, io.EOF) {
		writeError(w, 400, "invalid request body")
		return
	}
	if b.Video != nil {
		if err := s.music.SetImportVideoToo(r.Context(), p.ScopeID, *b.Video); err != nil {
			serverError(w, r, err)
			return
		}
	}
	added, err := s.music.MatchImported(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	s.writeImportSummary(w, r, p.ScopeID, map[string]any{"added": added})
}

// DELETE /v1/music/import -> {listens}
// Takes the profile's import back: the listens it counted go, and the entries.
func (s *Server) musicImportForget(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	n, err := s.store.ForgetMusicImported(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]int{"listens": n})
}

// GET /v1/music/import/aliases -> {aliases: [{name, artist}]}
// The names the profile said its history gives artists of the library.
func (s *Server) musicImportAliases(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	aliases, err := s.music.ImportAliases(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	type alias struct {
		Name   string `json:"name"`
		Artist string `json:"artist"`
		// The library has no artist of that name any more (renamed by a retag): the name
		// matches nothing until it is pointed at the artist again.
		Gone bool `json:"gone,omitempty"`
	}
	out := make([]alias, 0, len(aliases))
	for name, artist := range aliases {
		a, err := s.store.GetMusicArtist(r.Context(), p.ScopeID, music.ArtistID(artist))
		if err != nil {
			serverError(w, r, err)
			return
		}
		out = append(out, alias{name, artist, a == nil})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	writeJSON(w, 200, map[string]any{"aliases": out})
}

// PUT /v1/music/import/aliases {name, artistId} -> the summary (as GET /v1/music/import), with {added}
// Says that the name the history writes ("Lilas") is an artist of the library (by its id:
// 幾田りら), and matches the history again; artistId "" takes the word back. The listens
// the name brought go or move with it.
func (s *Server) musicImportSetAlias(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var b struct {
		Name     string `json:"name"`
		ArtistID string `json:"artistId"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	name := strings.TrimSpace(b.Name)
	if name == "" || len(name) > 200 {
		writeError(w, 400, "a name of 1 to 200 bytes is needed")
		return
	}
	artist := ""
	if b.ArtistID != "" {
		a, err := s.store.GetMusicArtist(r.Context(), p.ScopeID, b.ArtistID)
		if err != nil {
			serverError(w, r, err)
			return
		}
		if a == nil {
			writeErrorCode(w, 404, "unknown_artist", "no artist of the library has that id")
			return
		}
		artist = a.Name
	}
	err := s.music.SetImportAlias(r.Context(), p.ScopeID, name, artist)
	if errors.Is(err, music.ErrTooManyAliases) {
		writeErrorCode(w, 400, "too_many_aliases", "that is as many names as a profile may give artists ("+strconv.Itoa(music.MaxImportAliases)+")")
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The name's entries that are listens are matched again too: taken back or pointed
	// elsewhere, the listens it brought go or move with it.
	added, err := s.music.MatchImported(r.Context(), p.ScopeID, name)
	if err != nil {
		serverError(w, r, err)
		return
	}
	s.writeImportSummary(w, r, p.ScopeID, map[string]any{"added": added})
}

// GET /v1/music/import/matches -> {matches: [{title, artist, plays, track: {id, title, artist}}]}
// The profile's imported entries taken for a song of the library under another title or
// another artist's name, played most first (at most 200): what to look at when a match
// seems wrong (a name the profile said is in GET /v1/music/import/aliases).
func (s *Server) musicImportMatches(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	matches, err := s.music.ImportMatchesElsewhere(r.Context(), p.ScopeID, 200)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"matches": matches})
}
