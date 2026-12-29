package api

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"image/jpeg"
	"io"
	"log/slog"
	"math/rand"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/imaging"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Music (docs/api/music.md). Songs are read from music folders by their tags; an album
// is listed once two of its songs are there, and plays and favourites are per profile.

// musicScanEvery is how often the music folders are looked at again for new, changed and
// removed files. A pass over an unchanged library only lists its folders.
const musicScanEvery = 10 * time.Minute

// musicConvertedMax is how much room converted songs may take (the longest unused go first).
// maxGenreLen is the longest genre name asked for: the longest a tag may be (music/tags.go).
const maxGenreLen = 1000

const musicConvertedMax = 2 << 30

// musicPageMax is the most rows (songs, albums, artists) one request lists. (A variable
// for the tests' sake: they try the rule with a page of two, not with a thousand files.)
var musicPageMax = 1000

// musicPage is ?limit= and ?offset= of a list. A request lists at most musicPageMax rows,
// which is also what one that names no limit (or 0, or more) is given: every list is read
// the same way, in pages against the total it states. Albums and artists used to come all
// at once however many there were.
func musicPage(r *http.Request) (limit, offset int) {
	limit = queryInt(r, "limit", musicPageMax)
	if limit == 0 || limit > musicPageMax {
		limit = musicPageMax
	}
	return limit, queryInt(r, "offset", 0)
}

// musicCount is the library's two counters as they were before something was read: n
// moves with every change to the music, shape only with what can change which rows a list
// has and their order (store.MusicShape).
type musicCount struct{ n, shape int64 }

// musicVersion reads the library's counters for a list about to be read. Before the
// list, never after: a change made while the page is read then shows as a move by the next
// page (the client reads again), and never the other way round.
func (s *Server) musicVersion(w http.ResponseWriter, r *http.Request) (musicCount, bool) {
	n, shape, err := s.store.MusicVersions(r.Context())
	if err != nil {
		serverError(w, r, err)
		return musicCount{}, false
	}
	return musicCount{n, shape}, true
}

// GET /v1/music/version -> {version, shape, marks, scanning}: the counters a client that
// keeps what it read compares before reading again. version moves with every change to
// the songs, albums and artists; shape with those of them that can change which rows a
// list has or their order (what a paged read compares between its pages); marks with
// every change to what the caller's profile noted (favourites, plays, playlists).
// version and marks where they were: nothing to read.
func (s *Server) musicVersionOf(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	marks, err := s.store.MusicMarksVersion(r.Context(), p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"version": version.n, "shape": version.shape, "marks": marks, "scanning": s.music.Status().Scanning})
}

// musicMarksHeader names the header a write of what a profile noted is answered with: the
// profile's marks counter (GET /v1/music/version) as it is after the write. A client that
// keeps lists sees marks move after its own favourite or playlist change, and could not
// tell that from another device's change without asking again.
const musicMarksHeader = "Roxy-Music-Marks"

// sayMarks answers a music write with the profile's marks as they are after it.
func (s *Server) sayMarks(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		next(&marksWriter{ResponseWriter: w, r: r, s: s}, r)
	}
}

type marksWriter struct {
	http.ResponseWriter
	r    *http.Request
	s    *Server
	said bool
}

func (m *marksWriter) WriteHeader(code int) {
	if !m.said {
		m.said = true
		if p := auth.PrincipalFrom(m.r.Context()); code < 300 && p != nil && p.ScopeID != "" {
			if n, err := m.s.store.MusicMarksVersion(m.r.Context(), p.ScopeID); err == nil {
				m.Header().Set(musicMarksHeader, strconv.FormatInt(n, 10))
			}
		}
	}
	m.ResponseWriter.WriteHeader(code)
}

func (m *marksWriter) Write(b []byte) (int, error) {
	if !m.said {
		m.WriteHeader(http.StatusOK)
	}
	return m.ResponseWriter.Write(b)
}

func (m *marksWriter) Unwrap() http.ResponseWriter { return m.ResponseWriter }

func queryInt(r *http.Request, name string, def int) int {
	n, err := strconv.Atoi(r.URL.Query().Get(name))
	if err != nil || n < 0 {
		return def
	}
	return n
}

// What a search may be: its length and how many words of it are looked for. Every word
// is one more pass over every song (and artist, and album), and a thousand of them were
// an error from the database; nobody types more than a title and a name.
const (
	maxSearchLen   = 200
	maxSearchWords = 8
)

// musicQuery is what a request searches for (?q=), as it is looked for: without case or
// accents, its first maxSearchLen bytes and its first maxSearchWords words.
func musicQuery(r *http.Request) string {
	q := r.URL.Query().Get("q")
	if len(q) > maxSearchLen {
		cut := maxSearchLen
		for cut > 0 && !utf8.RuneStart(q[cut]) {
			cut--
		}
		q = q[:cut]
	}
	words := strings.Fields(music.Fold(q))
	if len(words) > maxSearchWords {
		words = words[:maxSearchWords]
	}
	return strings.Join(words, " ")
}

// musicDir is ?dir=: "asc" or "desc" turns a sort around; anything else is the sort's own way.
func musicDir(r *http.Request) string {
	switch d := r.URL.Query().Get("dir"); d {
	case "asc", "desc":
		return d
	}
	return ""
}

// musicGenre is ?genre=, a genre's name (at most what a tag would hold).
func musicGenre(r *http.Request) string {
	g := r.URL.Query().Get("genre")
	// A genre's name may be as long as a tag (it is listed by /genres as it is). Longer
	// than any tag, it is no genre: a name nothing has. It was dropped as "no filter", and
	// the whole library came back as that genre's.
	if len(g) > maxGenreLen {
		return "\x00"
	}
	return g
}

// musicSeed is ?seed= for sort=random: the same seed is the same order, so a random list
// can be read in pages. Without one (or with one that is no number) a new order is drawn,
// and the answer says which (see withSeed).
func musicSeed(r *http.Request) int64 {
	if v := r.URL.Query().Get("seed"); v != "" {
		if n, err := strconv.ParseInt(v, 10, 64); err == nil && n >= 0 {
			// No larger than a number every client can hold: the seed is said back as a
			// JSON number, and one past 2^53 came back to a JavaScript client as another
			// number, which named another order for its second page.
			return n & (1<<53 - 1)
		}
	}
	return rand.Int63n(1 << 31)
}

// withSeed adds the seed to a list sorted at random, for the next page of the same order.
func withSeed(r *http.Request, seed int64, body map[string]any) map[string]any {
	if r.URL.Query().Get("sort") == "random" {
		body["seed"] = seed
	}
	return body
}

func queryFlag(r *http.Request, name string) bool {
	v := r.URL.Query().Get(name)
	return v == "1" || v == "true"
}

// musicEntry is one tile of "recently added": an album, or a song that stands alone.
type musicEntry struct {
	Album *model.MusicAlbum `json:"album,omitempty"`
	Track *model.MusicTrack `json:"track,omitempty"`
}

// recentlyAddedMax is how many tiles "recently added" holds.
const recentlyAddedMax = 30

// recentlyAdded lists what came in last, newest first. An album that arrived is one
// entry, not one per song (twenty songs copied in together would fill the row with one
// cover); a song that is not part of a listed album stands by itself.
func (s *Server) recentlyAdded(ctx context.Context, scope string) ([]musicEntry, error) {
	tracks, _, err := s.store.ListMusicTracks(ctx, scope, store.MusicTrackQuery{Sort: "added", Limit: 400})
	if err != nil {
		return nil, err
	}
	var ids []string
	seen := map[string]bool{}
	for _, t := range tracks {
		if t.AlbumID != "" && !seen[t.AlbumID] {
			seen[t.AlbumID] = true
			ids = append(ids, t.AlbumID)
		}
	}
	albums := map[string]*model.MusicAlbum{}
	if len(ids) > 0 {
		// Only albums that are listed as albums (two songs or more) come back.
		list, _, err := s.store.ListMusicAlbums(ctx, scope, store.MusicAlbumQuery{IDs: ids})
		if err != nil {
			return nil, err
		}
		for i := range list {
			albums[list[i].ID] = &list[i]
		}
	}
	out := []musicEntry{}
	shown := map[string]bool{}
	for i := range tracks {
		if len(out) >= recentlyAddedMax {
			break
		}
		t := &tracks[i]
		if al := albums[t.AlbumID]; al != nil {
			if !shown[al.ID] {
				shown[al.ID] = true
				out = append(out, musicEntry{Album: al})
			}
			continue
		}
		out = append(out, musicEntry{Track: t})
	}
	return out, nil
}

// GET /v1/music -> {counts, scanning, recentlyAdded, recentlyPlayed, mostPlayed}
// The Music page's first screen. counts.tracks is 0 on a server with no music: clients
// then show no Music section at all. recentlyAdded is a list of {album} or {track}.
func (s *Server) musicHome(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	marks, err := s.store.MusicMarksVersion(ctx, p.ScopeID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	counts, err := s.store.MusicCounts(ctx)
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The three lists are always there: a client with typed answers reads the server
	// with no music too (it is the answer that tells it to show no Music at all).
	out := map[string]any{"counts": counts, "scanning": s.music.Status().Scanning, "version": version.n, "shape": version.shape, "marks": marks,
		"recentlyAdded": []musicEntry{}, "recentlyPlayed": []model.MusicTrack{}, "mostPlayed": []model.MusicTrack{}}
	if counts.Tracks > 0 {
		added, err := s.recentlyAdded(ctx, p.ScopeID)
		if err != nil {
			serverError(w, r, err)
			return
		}
		if added != nil {
			out["recentlyAdded"] = added
		}
		for name, q := range map[string]store.MusicTrackQuery{
			"recentlyPlayed": {Sort: "recent", Limit: 20},
			"mostPlayed":     {Sort: "plays", Played: true, Limit: 20},
		} {
			tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, q)
			if err != nil {
				serverError(w, r, err)
				return
			}
			out[name] = orEmptyTracks(tracks)
		}
	}
	writeTagged(w, r, out)
}

func orEmptyTracks(t []model.MusicTrack) []model.MusicTrack {
	if t == nil {
		return []model.MusicTrack{}
	}
	return t
}

func orEmptyAlbums(a []model.MusicAlbum) []model.MusicAlbum {
	if a == nil {
		return []model.MusicAlbum{}
	}
	return a
}

func orEmptyArtists(a []model.MusicArtist) []model.MusicArtist {
	if a == nil {
		return []model.MusicArtist{}
	}
	return a
}

// POST /v1/music/tracks/lookup {ids} -> {total, tracks, version, shape}: the songs of
// these ids that are there, in the order asked (what GET /v1/music/tracks?ids= answers).
// Ids in a body: a thousand of them in an address are 37 KB of it, more than a proxy in
// front of the server may take.
func (s *Server) musicTracksLookup(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		IDs []string `json:"ids"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&body); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	query := store.MusicTrackQuery{}
	for _, id := range body.IDs {
		if id = strings.TrimSpace(id); id != "" {
			query.IDs = append(query.IDs, id)
		}
	}
	if len(query.IDs) > musicPageMax {
		writeErrorCode(w, 400, "too_many_ids", "too many ids: at most "+strconv.Itoa(musicPageMax)+" a request")
		return
	}
	if len(query.IDs) == 0 {
		query.IDs = []string{""} // (an id no song has: none asked for, none answered)
	}
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	tracks, total, err := s.store.ListMusicTracks(r.Context(), p.ScopeID, query)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"total": total, "tracks": orEmptyTracks(tracks), "version": version.n, "shape": version.shape})
}

// GET /v1/music/tracks?sort=&q=&artist=&album=&favorite=1&played=1&ids=a,b&limit=&offset=
// -> {total, tracks, version}
func (s *Server) musicTracks(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query()
	limit, offset := musicPage(r)
	query := store.MusicTrackQuery{
		ArtistID: q.Get("artist"), AlbumID: q.Get("album"), Favorite: queryFlag(r, "favorite"), Played: queryFlag(r, "played"),
		Search: musicQuery(r), Sort: q.Get("sort"), Dir: musicDir(r), Seed: musicSeed(r),
		Genre: musicGenre(r), YearFrom: queryInt(r, "yearFrom", 0), YearTo: queryInt(r, "yearTo", 0),
		Limit: limit, Offset: offset,
	}
	if q.Has("ids") {
		for _, id := range strings.Split(q.Get("ids"), ",") {
			if id = strings.TrimSpace(id); id != "" {
				query.IDs = append(query.IDs, id)
			}
		}
		// "Which of these are still there?" asked with none to name is answered "none":
		// ids= with nothing in it was no filter, and the whole library came back.
		if len(query.IDs) == 0 {
			query.IDs = []string{""} // (an id no song has)
		}
		// More than a page of them is said, not cut short: a client that asked for 1200
		// songs and was given the first 1000 would take the other 200 for removed.
		if len(query.IDs) > musicPageMax {
			writeErrorCode(w, 400, "too_many_ids", "too many ids: at most "+strconv.Itoa(musicPageMax)+" a request")
			return
		}
	}
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	tracks, total, err := s.store.ListMusicTracks(r.Context(), p.ScopeID, query)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, withSeed(r, query.Seed, map[string]any{"total": total, "tracks": orEmptyTracks(tracks), "version": version.n, "shape": version.shape}))
}

// musicTrackFromURL finds the track a request names, for the caller's profile.
func (s *Server) musicTrackFromURL(w http.ResponseWriter, r *http.Request) (*model.MusicTrack, *model.Principal) {
	p := userFrom(w, r)
	if p == nil {
		return nil, nil
	}
	t, err := s.store.GetMusicTrack(r.Context(), p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return nil, nil
	}
	if t == nil {
		writeError(w, 404, "song not found")
		return nil, nil
	}
	return t, p
}

// GET /v1/music/tracks/{id} -> track
func (s *Server) musicTrack(w http.ResponseWriter, r *http.Request) {
	if t, _ := s.musicTrackFromURL(w, r); t != nil {
		writeTagged(w, r, t)
	}
}

// lyricsFinder is what looks lyrics up online for songs that have none: nothing at all
// unless the owner turned it on (ROXY_LYRICS_ONLINE). The look-up names the song to a
// service outside the house, and that is the owner's to decide.
func lyricsFinder(cfg *config.Config) *music.LyricsFinder {
	if !cfg.LyricsFetch {
		return nil
	}
	return music.NewLyricsFinder()
}

// GET /v1/music/tracks/{id}/waveform -> {levels: [0..255, ...]}: the song's shape, how
// loud it is from its start to its end in music.WaveBuckets steps, for a seek bar drawn
// as the song. Read from the file the first time it is asked for (a fraction of a
// second) and kept. 404 when the file gives none.
func (s *Server) musicWaveform(w http.ResponseWriter, r *http.Request) {
	t, _ := s.musicTrackFromURL(w, r)
	if t == nil {
		return
	}
	real, ok := mediaFile(w, r, t.Path)
	if !ok {
		return
	}
	st, err := os.Stat(real)
	if err != nil || s.musicWaves == nil {
		writeError(w, 404, "no shape for this song")
		return
	}
	levels, err := s.musicWaves.Of(r.Context(), t.ID, real, st.Size(), st.ModTime().Unix(), t.DurationMs)
	if err != nil {
		switch {
		case r.Context().Err() != nil:
		case errors.Is(err, music.ErrWaveBusy):
			// Not "this song has no shape": there is none now, and may be one later.
			w.Header().Set("Retry-After", "60")
			writeErrorCode(w, http.StatusServiceUnavailable, "waveform_busy", "the song's shape cannot be made right now; try again in a while")
		default:
			writeError(w, 404, "no shape for this song")
		}
		return
	}
	out := make([]int, len(levels))
	for i, v := range levels {
		out[i] = int(v)
	}
	// Kept like the lists, asked about before use: the address names the song, not its
	// file, and a replaced file's old shape was shown for up to an hour.
	writeTagged(w, r, map[string]any{"levels": out})
}

// GET /v1/music/tracks/{id}/lyrics -> {source, synced, lines: [{ms, text}]}; 404 when the
// song has none. A lyrics file beside the song ("Song.lrc", "Song.elrc", "Song.en.lrc",
// then "Song.txt": music.LyricsFiles) comes before the words the audio file carries.
func (s *Server) musicLyrics(w http.ResponseWriter, r *http.Request) {
	t, _ := s.musicTrackFromURL(w, r)
	if t == nil {
		return
	}
	for _, f := range music.LyricsFiles(t.Path) {
		// Read as what it is, not as what its name says: a link out of the media folders,
		// a pipe or a device with a lyrics file's name is passed over (the song may have
		// other lyrics), and the file read is the one that was checked.
		b, err := safefs.ReadMedia(f.Path, music.MaxLyricsFile)
		if err != nil {
			slog.Debug("music: lyrics file passed over", "track", t.ID, "kind", f.Kind, "err", err)
			continue
		}
		if text, ok := music.LyricsText(b); ok {
			if l := music.ParseLyrics(text, f.Kind); len(l.Lines) > 0 {
				writeTagged(w, r, l)
				return
			}
		}
	}
	if l := music.ParseLyrics(t.LyricsText, "embedded"); len(l.Lines) > 0 {
		writeTagged(w, r, l)
		return
	}
	// None of its own: the ones found online, where looking there is turned on.
	if l := music.ParseLyrics(t.LyricsOnline, "online"); len(l.Lines) > 0 {
		writeTagged(w, r, l)
		return
	}
	writeError(w, 404, "this song has no lyrics")
}

// GET|HEAD /v1/music/tracks/{id}/stream[?format=opus|mp3|aac|flac&bitrate=<kbit/s>][?seek=frames]:
// the audio file as it is, or (with format) converted, both with HTTP ranges. A converted
// song is made whole before the first byte is sent and kept, so it can be sought in like
// any file; the first request for it waits for the conversion (a second or two a song).
// seek=frames: an MP3 is sent with an ID3 tag of a seek table in front (the file as it is
// for anything else, and for an MP3 no table can be made for).
func (s *Server) musicStream(w http.ResponseWriter, r *http.Request) { s.sendSong(w, r, false) }

// GET|HEAD /v1/music/tracks/{id}/download[?format=&bitrate=]: the same bytes as the
// stream (the file as it is, or converted), sent to be kept: as an attachment named for
// the song ("Artist - Title.flac"), not for the file it happens to be on the server.
func (s *Server) musicDownload(w http.ResponseWriter, r *http.Request) { s.sendSong(w, r, true) }

func (s *Server) sendSong(w http.ResponseWriter, r *http.Request, download bool) {
	t, _ := s.musicTrackFromURL(w, r)
	if t == nil {
		return
	}
	ctype, name := audioMime(t.Container, t.Codec), filepath.Base(t.Path)
	if download {
		name = songFileName(t, 0) + filepath.Ext(t.Path)
	}
	var file *os.File
	var validator string                                           // a converted copy's (see below); the file's own time and size otherwise
	var changed time.Time                                          // when what is sent last changed
	sent := activity.Stream{Method: activity.Direct, ItemID: t.ID} // how it goes out, for "Now playing"
	if format := r.URL.Query().Get("format"); format != "" && format != "original" {
		f, err := music.ParseAudioFormat(format, r.URL.Query().Get("bitrate"))
		if err != nil {
			refuse(w, r, 400, err)
			return
		}
		path, ok := mediaFile(w, r, t.Path)
		if !ok {
			return
		}
		// The file as it is now, not as the library last read it. Until the next look at
		// the folders a replaced file was converted and kept under the old file's name
		// (or the old file's copy was sent for it), and a player holding part of the old
		// copy asked for the rest of "the same" and was given a range of other bytes.
		src := music.Source{TrackID: t.ID, Path: path, Size: t.Size, Mtime: t.Mtime, SampleRate: t.SampleRate, Channels: t.Channels}
		if fi, serr := os.Stat(path); serr == nil {
			src.Size, src.Mtime = fi.Size(), fi.ModTime().UnixNano()
		}
		converted, err := s.musicTC.File(r.Context(), songClient(r), src, f)
		if err != nil {
			if r.Context().Err() != nil {
				return // the player left; a conversion that had begun goes on for the next request
			}
			if errors.Is(err, music.ErrBusy) {
				// More songs asked for at once than a player asks for (see Transcoder.MaxPending).
				w.Header().Set("Retry-After", "3")
				writeErrorCode(w, http.StatusTooManyRequests, "conversions_busy", "too many songs are being converted; try again in a moment")
				return
			}
			// The file's doing, not a passing one: asking again gets the same answer, and
			// a player goes on with the file as it is. The code says so to a program; the
			// reference finds the reason in the log.
			ref := errorRef()
			if !errors.Is(err, music.ErrCannotConvert) { // said once, when it was tried
				slog.Warn("music: conversion failed", "ref", ref, "track", t.ID, "format", f.Codec, "err", err)
			}
			fault.Write(w, 500, map[string]any{"error": "This song could not be converted (reference " + ref + ").", "code": "cannot_convert", "ref": ref})
			return
		}
		ctype = f.Mime()
		sent.Method, sent.Format, sent.BitrateK = activity.Convert, f.Codec, f.BitrateK
		name = strings.TrimSuffix(name, filepath.Ext(name)) + "." + f.Ext()
		// The server's own file, in its own cache.
		if file, err = os.Open(converted); err != nil {
			// Taken out of the cache in the moment between being handed over and being
			// opened: asked for once more (it is made again, or found again).
			if again, aerr := s.musicTC.File(r.Context(), songClient(r), src, f); aerr == nil {
				converted = again
				file, err = os.Open(converted)
			}
			if err != nil {
				serverError(w, r, err) // the server's own copy, in its own cache
				return
			}
		}
		// What the copy is known by, to a player that asks "the same as before?" or for a
		// range of what it has part of: the copy's name (the song as its file is, the
		// format, the bitrate) and the song file's own time. The copy's time on disk is
		// when it was last USED (that is how the oldest are picked to go), so it changed
		// with every request, and a player that asked for the rest of a song it had half
		// of was sent the whole song again.
		validator = strings.TrimSuffix(filepath.Base(converted), filepath.Ext(converted))
		changed = time.Unix(0, src.Mtime)
	} else {
		// The song's own file: opened and then checked, so that what is sent is what was
		// checked (see safefs.OpenMedia).
		var ok bool
		if file, ok = openMediaFile(w, r, t.Path); !ok {
			return
		}
		if notMedia(w, r, file) {
			file.Close()
			return
		}
	}
	f := file
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Accept-Ranges", "bytes")
	var body io.ReadSeeker = f
	if validator == "" {
		validator, changed = fmt.Sprintf("%x-%x", fi.ModTime().UnixNano(), fi.Size()), fi.ModTime()
		// ?seek=frames: an MP3 with a seek table at every frame in front of it, for a player
		// that finds places in an MP3 by its Xing table, which in a file of varying bitrate
		// puts a seek up to two seconds from where the player says it is (music/mp3seek.go).
		// Other bytes than the file's: known by a validator of their own.
		if !download && r.URL.Query().Get("seek") == "frames" && t.Container == "mp3" {
			key := fmt.Sprintf("%s|%s", t.Path, validator)
			if head := mp3SeekHeads.Of(key, func() ([]byte, error) { return music.MP3SeekHead(f, fi.Size()) }); head != nil {
				body = music.NewPrefixed(head, f, fi.Size())
				validator += "-frames1"
			}
		}
	}
	w.Header().Set("ETag", `"`+validator+`"`)
	// Asked again each time, and answered "the same" from the validator: the address
	// names the song, and a song's file can be replaced by another copy. Kept for an
	// hour unasked, a browser played the old file against the new one's facts (its
	// measured length among them, which the player goes by).
	w.Header().Set("Cache-Control", "private, no-cache")
	if download {
		w.Header().Set("Content-Disposition", contentDisposition("attachment", name))
	} else {
		w.Header().Set("Content-Disposition", contentDisposition("inline", name))
		// A player reading the song (not a copy being saved, and not a question about it):
		// how it is being sent shows on the owner's "Now playing" page.
		if r.Method == http.MethodGet {
			defer s.board.Opened(playDevice(auth.PrincipalFrom(r.Context())), sent)()
		}
	}
	http.ServeContent(w, r, name, changed, body)
}

// mp3SeekHeads keeps the seek tables made lately (see ?seek=frames above): a player asks
// for a song in several requests, and each would else walk the whole file again.
var mp3SeekHeads = music.NewSeekHeads(64)

// songClient names who a song's conversion is for: the person. A video's conversion is
// counted by device, which is right for one playing at a time; here a person's share of
// the queue is what is limited, and a person can sign in as many devices as they like:
// counted by device, each of them had a share of its own and a few sign-ins filled the
// queue for everybody.
func songClient(r *http.Request) string {
	if p := auth.PrincipalFrom(r.Context()); p != nil && p.UserID != "" {
		return "user|" + p.UserID
	}
	return conversionClient(r)
}

// audioMime names an audio file's type for a browser's player.
func audioMime(container, codec string) string {
	switch container {
	case "mp3":
		return "audio/mpeg"
	case "flac":
		return "audio/flac"
	case "m4a", "m4b", "mp4":
		return "audio/mp4"
	case "aac":
		return "audio/aac"
	case "ogg":
		return "audio/ogg"
	case "opus":
		return "audio/ogg"
	case "wav":
		return "audio/wav"
	case "aiff":
		return "audio/aiff"
	case "wma":
		return "audio/x-ms-wma"
	case "mka":
		return "audio/x-matroska"
	}
	return "application/octet-stream"
}

// POST /v1/music/tracks/{id}/played {at} -> {playCount, counted}. A player sends it once
// per listen, when half the song (or four minutes) has been played. `at` is when the
// player counted it (Unix milliseconds; now when left out): it names the listen, so the
// same report sent again after a lost answer is not a second listen, and a report kept
// while the server was away keeps its own time.
func (s *Server) musicPlayed(w http.ResponseWriter, r *http.Request) {
	t, p := s.musicTrackFromURL(w, r)
	if t == nil {
		return
	}
	var b struct {
		At int64 `json:"at"`
	}
	// No body is "now". A body that cannot be read is said to be so: taken as "now" too,
	// the same report sent again (after a lost answer) was a second listen each time.
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024)).Decode(&b); err != nil && !errors.Is(err, io.EOF) {
		writeError(w, 400, "invalid request body")
		return
	}
	now := time.Now()
	at := now
	if b.At > 0 {
		at = time.UnixMilli(b.At)
		// A clock that is ahead cannot put a listen in the future; one that is far behind
		// (or a report kept for months) is taken as now.
		if at.After(now.Add(2*time.Minute)) || at.Before(now.Add(-musicPlayMaxAge)) {
			at = now
		}
	}
	// The time as the player gave it tells this report from another, whatever it was kept as.
	counted, err := s.store.RecordMusicPlay(r.Context(), p.ScopeID, t.ID, at, max(b.At, 0))
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The count as it stands now (two reports at once from two devices both said "one
	// more than before").
	count := t.PlayCount
	if now, err := s.store.GetMusicTrack(r.Context(), p.ScopeID, t.ID); err == nil && now != nil {
		count = now.PlayCount
	}
	writeJSON(w, 200, map[string]any{"playCount": count, "counted": counted})
}

// POST /v1/music/playing {trackId, state: playing | paused | stopped, positionMs, player?, seq?} -> 204.
// What a music player is doing, for the owner's "Now playing" page and nothing else (a
// listen is counted by .../played). A player says so when a song starts, when it is
// paused or goes on, when it stops, and every quarter of a minute while it plays (one
// that falls silent is shown paused after 35 seconds and dropped after 3 minutes).
// "stopped" needs no trackId: it ends whatever the device was listening to. A player that
// names itself (player) and numbers its reports (seq) has them taken in the order it made
// them, and its stop ends only what it plays itself (activity.Board).
func (s *Server) musicPlaying(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		TrackID    string `json:"trackId"`
		State      string `json:"state"`
		PositionMs int64  `json:"positionMs"`
		// Player and Seq put a player's reports in the order it made them (optional: see
		// activity.Report).
		Player string `json:"player"`
		Seq    int64  `json:"seq"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	if len(body.Player) > 64 || body.Seq < 0 {
		writeError(w, 400, "player is at most 64 characters, and seq a number that grows")
		return
	}
	if body.State != "playing" && body.State != "paused" && body.State != "stopped" {
		writeError(w, 400, "state must be playing, paused or stopped")
		return
	}
	if body.State == "stopped" {
		if p.DeviceID != "" {
			s.board.StopMusic(p.DeviceID, body.Player, body.Seq)
		}
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if body.TrackID == "" {
		writeError(w, 400, "trackId is needed")
		return
	}
	t, err := s.store.GetMusicTrack(r.Context(), p.ScopeID, body.TrackID)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if t == nil {
		writeError(w, 404, "song not found")
		return
	}
	if p.DeviceID != "" { // (an API key plays nothing)
		paused := body.State == "paused"
		at := min(max(body.PositionMs, 0), max(t.DurationMs, 0))
		s.board.Report(p.DeviceID, activity.Report{Music: true, UserID: p.UserID, ScopeID: p.ScopeID, ItemID: t.ID, PositionMs: at, Paused: &paused, Player: body.Player, Seq: body.Seq})
	}
	w.WriteHeader(http.StatusNoContent)
}

// playsCursor names a listen as a place in the log, for ?before= (opaque to clients).
func playsCursor(p store.MusicPlay) string {
	return base64.RawURLEncoding.EncodeToString([]byte(p.At.UTC().Format(time.RFC3339Nano) + "|" + strconv.FormatInt(p.Reported, 10) + "|" + p.TrackID))
}

func parsePlaysCursor(v string) (store.MusicPlay, bool) {
	b, err := base64.RawURLEncoding.DecodeString(v)
	if err != nil {
		return store.MusicPlay{}, false
	}
	parts := strings.SplitN(string(b), "|", 3)
	if len(parts) != 3 {
		return store.MusicPlay{}, false
	}
	at, err := time.Parse(time.RFC3339Nano, parts[0])
	reported, err2 := strconv.ParseInt(parts[1], 10, 64)
	if err != nil || err2 != nil || parts[2] == "" {
		return store.MusicPlay{}, false
	}
	return store.MusicPlay{At: at, Reported: reported, TrackID: parts[2]}, true
}

// GET /v1/music/plays?limit=&before=&since=&track= -> {plays: [{at, track}], next}
// The profile's listening log, the latest listen first: every listen that was counted,
// with its time. A song listened to five times is there five times. next, when there is
// more, is what to send as before= for the page after this one (the list is read by
// place, so listens made meanwhile do not shift it); since (a time) bounds it to "from
// then on"; track to one song.
func (s *Server) musicPlays(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query()
	limit, _ := musicPage(r)
	query := store.MusicPlaysQuery{Limit: limit, TrackID: q.Get("track")}
	if v := q.Get("before"); v != "" {
		at, ok := parsePlaysCursor(v)
		if !ok {
			writeError(w, 400, "before must be the next of the page before")
			return
		}
		query.Before = at
	}
	if v := q.Get("since"); v != "" {
		at, err := time.Parse(time.RFC3339, v)
		if err != nil {
			writeError(w, 400, "since must be a time (2026-01-31T00:00:00Z)")
			return
		}
		query.Since = at
	}
	ctx := r.Context()
	plays, more, err := s.store.ListMusicPlays(ctx, p.ScopeID, query)
	if err != nil {
		serverError(w, r, err)
		return
	}
	// The songs, each read once however often it was listened to.
	var ids []string
	seen := map[string]bool{}
	for _, pl := range plays {
		if !seen[pl.TrackID] {
			seen[pl.TrackID] = true
			ids = append(ids, pl.TrackID)
		}
	}
	byID := map[string]*model.MusicTrack{}
	if len(ids) > 0 {
		tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, store.MusicTrackQuery{IDs: ids})
		if err != nil {
			serverError(w, r, err)
			return
		}
		for i := range tracks {
			byID[tracks[i].ID] = &tracks[i]
		}
	}
	type play struct {
		At    time.Time         `json:"at"`
		Track *model.MusicTrack `json:"track"`
	}
	out := make([]play, 0, len(plays))
	for _, pl := range plays {
		if t := byID[pl.TrackID]; t != nil {
			out = append(out, play{At: pl.At, Track: t})
		}
	}
	body := map[string]any{"plays": out}
	if more {
		body["next"] = playsCursor(plays[len(plays)-1])
	}
	writeTagged(w, r, body)
}

// musicPlayMaxAge is how old a kept listen may be and still be dated as the player says.
const musicPlayMaxAge = 30 * 24 * time.Hour

// GET /v1/music/artists?q=&guests=1&favorite=1&limit=&offset= -> {total, artists, version}
// The artists who lead at least one song; guests=1 adds those who only appear on others'.
func (s *Server) musicArtists(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	seed := musicSeed(r)
	limit, offset := musicPage(r)
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	artists, total, err := s.store.ListMusicArtists(r.Context(), p.ScopeID, store.MusicArtistQuery{
		Search: musicQuery(r), Guests: queryFlag(r, "guests"), Favorite: queryFlag(r, "favorite"), Genre: musicGenre(r),
		Sort: r.URL.Query().Get("sort"), Dir: musicDir(r), Seed: seed,
		Limit: limit, Offset: offset,
	})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, withSeed(r, seed, map[string]any{"total": total, "artists": orEmptyArtists(artists), "version": version.n, "shape": version.shape}))
}

// GET /v1/music/artists/{id} -> {artist, tracks, albums}: every song the artist is
// credited on (most played first, then by title) and their albums, newest first.
func (s *Server) musicArtist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	a, err := s.store.GetMusicArtist(ctx, p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if a == nil {
		writeError(w, 404, "artist not found")
		return
	}
	// One who only is an album's artist ("Various Artists" over a compilation) leads no
	// song, and the album links to them: their page is their albums. Not there is only
	// one with neither.
	if a.TrackCount == 0 {
		albums, _, err := s.store.ListMusicAlbums(ctx, p.ScopeID, store.MusicAlbumQuery{ArtistID: a.ID, Singles: true, Limit: 1})
		if err != nil {
			serverError(w, r, err)
			return
		}
		if len(albums) == 0 {
			writeError(w, 404, "artist not found")
			return
		}
	}
	// A page of each at most, as every list: the artist's trackCount says when there are
	// more songs than came, and /v1/music/tracks?artist= reads on.
	tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, store.MusicTrackQuery{ArtistID: a.ID, Sort: "plays", Limit: musicPageMax})
	if err != nil {
		serverError(w, r, err)
		return
	}
	// Albums of one song are listed among the songs of whoever leads them. One who leads
	// none has only their albums: all of them are listed (the page was there, and empty,
	// when every album of theirs had one song).
	albums, _, err := s.store.ListMusicAlbums(ctx, p.ScopeID, store.MusicAlbumQuery{ArtistID: a.ID, Sort: "year", Singles: a.TrackCount == 0, Limit: musicPageMax})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"artist": a, "tracks": orEmptyTracks(tracks), "albums": orEmptyAlbums(albums)})
}

// GET /v1/music/albums?q=&artist=&sort=&favorite=1&singles=1&limit=&offset= -> {total, albums, version}
func (s *Server) musicAlbums(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query()
	seed := musicSeed(r)
	limit, offset := musicPage(r)
	version, ok := s.musicVersion(w, r)
	if !ok {
		return
	}
	albums, total, err := s.store.ListMusicAlbums(r.Context(), p.ScopeID, store.MusicAlbumQuery{
		ArtistID: q.Get("artist"), Search: musicQuery(r), Favorite: queryFlag(r, "favorite"), Singles: queryFlag(r, "singles"),
		Genre: musicGenre(r), YearFrom: queryInt(r, "yearFrom", 0), YearTo: queryInt(r, "yearTo", 0),
		Sort: q.Get("sort"), Dir: musicDir(r), Seed: seed, Limit: limit, Offset: offset,
	})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, withSeed(r, seed, map[string]any{"total": total, "albums": orEmptyAlbums(albums), "version": version.n, "shape": version.shape}))
}

// How many songs a radio is: what one asked for without a number gets, and the most.
// (Variables for the tests' sake, as musicPageMax.)
var (
	radioDefault = 50
	radioMax     = 200
)

// GET /v1/music/radio?track=<id> | artist=<id> | album=<id> [&limit=&seed=] -> {tracks, seed}
// A run of songs that go with a song, an artist or an album (music/radio.go): made from
// the library's own tags, the closest first with chance mixed in. A song's radio starts
// with that song. seed is the number the mixing went by: the same number is the same
// radio, and without one a number is drawn and named in the answer.
func (s *Server) musicRadio(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query()
	track, artist, album := q.Get("track"), q.Get("artist"), q.Get("album")
	named := 0
	for _, v := range []string{track, artist, album} {
		if v != "" {
			named++
		}
	}
	if named != 1 {
		writeError(w, 400, "a radio is made from one thing: name one of track, artist and album")
		return
	}
	limit := queryInt(r, "limit", radioDefault)
	if limit == 0 {
		limit = radioDefault
	}
	if limit > radioMax {
		limit = radioMax
	}
	ctx := r.Context()
	pool, err := s.music.RadioPool(ctx)
	if err != nil {
		serverError(w, r, err)
		return
	}
	var seed music.RadioSeed
	switch {
	case track != "":
		found := false
		for _, song := range pool {
			if song.ID == track {
				seed, found = music.SeedOfSong(song), true
				break
			}
		}
		if !found {
			writeError(w, 404, "song not found")
			return
		}
	case artist != "":
		// The songs they lead say what they play; someone who only ever is a guest is
		// known by the songs they are a guest on.
		var led, on []music.RadioSong
		for _, song := range pool {
			if song.Artist == artist {
				led = append(led, song)
				continue
			}
			for _, a := range song.Credits {
				if a == artist {
					on = append(on, song)
					break
				}
			}
		}
		if len(led) == 0 {
			led = on
		}
		lead := artist
		if len(led) == 0 {
			// One who only is an album's artist ("Various Artists") has a page and a menu
			// on it: their radio starts from what their albums hold.
			theirs, _, err := s.store.ListMusicAlbums(r.Context(), p.ScopeID, store.MusicAlbumQuery{ArtistID: artist, Singles: true, Limit: musicPageMax})
			if err != nil {
				serverError(w, r, err)
				return
			}
			of := map[string]bool{}
			for _, a := range theirs {
				of[a.ID] = true
			}
			for _, song := range pool {
				if of[song.Album] {
					led = append(led, song)
				}
			}
			lead = "" // (nobody's songs: the artists on those albums are each their own)
		}
		if len(led) == 0 {
			writeError(w, 404, "artist not found")
			return
		}
		seed = music.SeedOfSongs(led, lead, "")
	default:
		var songs []music.RadioSong
		for _, song := range pool {
			if song.Album == album {
				songs = append(songs, song)
			}
		}
		if len(songs) == 0 {
			writeError(w, 404, "album not found")
			return
		}
		// Its artist, when its songs are all led by one.
		lead := songs[0].Artist
		for _, song := range songs {
			if song.Artist != lead {
				lead = ""
				break
			}
		}
		seed = music.SeedOfSongs(songs, lead, album)
	}
	number := musicSeed(r)
	ids := music.Radio(pool, seed, limit, number)
	// As the caller's profile sees them (its favourites, its plays), in the radio's order.
	tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, store.MusicTrackQuery{IDs: ids})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"tracks": orEmptyTracks(tracks), "seed": number})
}

// GET /v1/music/genres -> {genres: [{name, trackCount, albumCount}]}, by name: the genres
// the songs' tags name.
func (s *Server) musicGenres(w http.ResponseWriter, r *http.Request) {
	if userFrom(w, r) == nil {
		return
	}
	// With the state of the library the list is of, which is not always the state it is in
	// now (store.ListMusicGenresAt): a client that kept the list under today's count would
	// not ask again when the list catches up.
	genres, version, shape, err := s.store.ListMusicGenresAt(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"genres": genres, "version": version, "shape": shape})
}

// GET /v1/music/albums/{id} -> {album, tracks} in disc and track order.
func (s *Server) musicAlbum(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	a, err := s.store.GetMusicAlbum(ctx, p.ScopeID, chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err)
		return
	}
	if a == nil {
		writeError(w, 404, "album not found")
		return
	}
	tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, store.MusicTrackQuery{AlbumID: a.ID, Sort: "album", Limit: musicPageMax})
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"album": a, "tracks": orEmptyTracks(tracks)})
}

// GET /v1/music/search?q= -> {artists, albums, tracks}: a few of each, best first. The
// words may be in any order, misspelled, half typed or one too many (search.go).
func (s *Server) musicSearch(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	q := musicQuery(r)
	if q == "" {
		writeTagged(w, r, map[string]any{"artists": []model.MusicArtist{}, "albums": []model.MusicAlbum{}, "tracks": []model.MusicTrack{}, "corrected": ""})
		return
	}
	found, err := s.findMusic(ctx, p.ScopeID, q)
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"artists": orEmptyArtists(found.artists), "albums": orEmptyAlbums(found.albums), "tracks": orEmptyTracks(found.songs), "corrected": found.corrected})
}

// GET /v1/music/art/{hash}[?w=<px>]: a cover picture. The address names the picture's
// own bytes, so what it shows never changes and a client may keep it for good. ?w=
// resizes (never enlarges) to one of a few fixed widths.
func (s *Server) musicArt(w http.ResponseWriter, r *http.Request) {
	sendArt(w, r, s.music.Art(), s.coverAsked(musicCoverAsk))
}

// sendArt answers a kept picture by the hash in the address. asked, when given, is told
// each width that is asked for (the covers of music and manga are made ahead at those).
func sendArt(w http.ResponseWriter, r *http.Request, from *music.ArtStore, asked func(width int)) {
	hash := chi.URLParam(r, "hash")
	if !music.ValidArtHash(hash) {
		writeError(w, 404, "no such picture")
		return
	}
	path := from.Path(hash)
	if _, err := os.Stat(path); err != nil {
		writeError(w, 404, "no such picture")
		return
	}
	if width, _ := strconv.Atoi(r.URL.Query().Get("w")); width > 0 {
		width = snapWidth(width)
		if asked != nil {
			asked(width)
		}
		variant := coverCopy(path, width)
		// A picture that cannot be made smaller (a file whose header reads as an image
		// and whose body does not decode: a cover saved with a bad checksum), or that is
		// no larger than what is asked for, is sent as it is: a browser is more forgiving
		// than the decoder here, and one that is not shows its placeholder.
		if variantFresh(variant, path) || musicCovers.smaller(r.Context(), path, variant, width) {
			path = variant
		}
	}
	f, err := os.Open(path)
	if err != nil {
		writeError(w, 404, "no such picture")
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		serverError(w, r, err)
		return
	}
	ctype := "image/jpeg"
	head := make([]byte, 512)
	if n, _ := f.Read(head); n > 0 {
		if t := http.DetectContentType(head[:n]); strings.HasPrefix(t, "image/") {
			ctype = t
		}
		_, _ = f.Seek(0, 0)
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", "private, max-age=31536000, immutable") // signed-in only: no shared cache
	http.ServeContent(w, r, "", fi.ModTime(), f)
}

// musicCovers makes the smaller copies of cover pictures.
var musicCovers = newCoverResizer(2)

// coverResizer makes a smaller copy of a picture: each copy once, however many ask for it
// at the same moment, and only a few pictures at a time. A cover may be 40 megapixels (a
// few hundred megabytes while it is being made smaller), the pictures of a page are all
// asked for together, and nothing limits how often they are asked for: before this every
// request that found no copy read, decoded and resized the picture for itself, and one
// that could not be decoded was tried again at every request.
type coverResizer struct {
	slots chan struct{}
	mu    sync.Mutex
	doing map[string]chan struct{} // the copies being made now, by their file
	// asIs: copies that are not to be made (no smaller than the picture, or it does not
	// decode), each with the time its picture was written then: an item's picture is
	// replaced in its place by a refresh, and the new one is looked at anew.
	asIs map[string]time.Time
}

func newCoverResizer(atOnce int) *coverResizer {
	return &coverResizer{slots: make(chan struct{}, atOnce), doing: map[string]chan struct{}{}, asIs: map[string]time.Time{}}
}

// writtenAt is when a file was written (the zero time when it cannot be said).
func writtenAt(path string) time.Time {
	if fi, err := os.Stat(path); err == nil {
		return fi.ModTime()
	}
	return time.Time{}
}

// coverMemory is how many pictures-not-to-be-resized are remembered before the list is begun again.
const coverMemory = 20000

// smaller reports whether variant, a copy of original no wider than width, is there to be
// sent (made now if need be). False: send the original.
func (c *coverResizer) smaller(ctx context.Context, original, variant string, width int) bool {
	written := writtenAt(original)
	for {
		c.mu.Lock()
		if at, ok := c.asIs[variant]; ok && at.Equal(written) {
			c.mu.Unlock()
			return false
		}
		wait, busy := c.doing[variant]
		if !busy {
			wait = make(chan struct{})
			c.doing[variant] = wait
			c.mu.Unlock()
			break
		}
		c.mu.Unlock()
		// Somebody is making this very copy: theirs is waited for.
		select {
		case <-wait:
			if variantFresh(variant, original) {
				return true
			}
		case <-ctx.Done():
			return false
		}
	}
	made, keep := false, false
	defer func() {
		c.mu.Lock()
		if keep {
			if len(c.asIs) >= coverMemory {
				c.asIs = map[string]time.Time{}
			}
			c.asIs[variant] = written
		}
		close(c.doing[variant])
		delete(c.doing, variant)
		c.mu.Unlock()
	}()
	select {
	case c.slots <- struct{}{}:
		defer func() { <-c.slots }()
	case <-ctx.Done():
		return false
	}
	if variantFresh(variant, original) {
		return true
	}
	err := resizeSmaller(original, variant, width)
	switch {
	case err == nil:
		made = true
	case errors.Is(err, errNoSmaller):
		keep = true
	default:
		keep = true
		slog.Debug("music: cover not resized, sent as it is", "file", filepath.Base(original), "err", err)
	}
	return made
}

// errNoSmaller: the picture is no wider than the copy asked for.
var errNoSmaller = errors.New("the picture is no larger than that")

// resizeSmaller is resizeToFile for a copy that is smaller than the picture; a picture no
// wider than width gets none (a "resized" copy of it was the whole picture encoded again,
// one more file for each width asked for).
func resizeSmaller(src, dst string, width int) error {
	data, err := os.ReadFile(src)
	if err != nil {
		return err
	}
	cfg, _, err := imaging.CheckConfig(data) // the header alone: refuses decompression bombs
	if err != nil {
		return err
	}
	if cfg.Width <= width {
		// No wider than asked: sent as it is, unless it is not a JPEG. Covers are often PNGs
		// (510 KB at 1280 px, where the same picture as a JPEG is 103 KB): a JPEG copy at its
		// own size is made when it is the lighter. A copy that is to be a PNG (a logo, which
		// keeps its transparency) is the picture itself.
		if bytes.HasPrefix(data, []byte{0xFF, 0xD8, 0xFF}) || strings.HasSuffix(dst, ".png") {
			return errNoSmaller
		}
		if coverResizing != nil {
			coverResizing()
		}
		return lighterAsJPEG(data, dst)
	}
	if coverResizing != nil {
		coverResizing()
	}
	return resizeToFile(src, dst, width)
}

// lighterAsJPEG writes a picture as a JPEG at its own size when that is lighter than it is
// (errNoSmaller when it is not: the picture is sent as it is).
func lighterAsJPEG(data []byte, dst string) error {
	img, _, err := imaging.Decode(data) // refuses decompression bombs
	if err != nil {
		return err
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: 85}); err != nil {
		return err
	}
	if buf.Len() >= len(data) {
		return errNoSmaller
	}
	return safefs.WriteFileAtomic(dst, buf.Bytes(), 0o644)
}

// coverResizing, when a test sets it, is called as a picture is about to be decoded.
var coverResizing func()

// POST|DELETE /v1/music/favorites/{kind}/{id} -> 204. kind is track, album or artist.
func (s *Server) musicFavorite(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	kind, id := chi.URLParam(r, "kind"), chi.URLParam(r, "id")
	// What is there to be shown: a song whose file went (kept, hidden, for a while), or an
	// album left with nothing but such songs, is as good as not there, and a mark on it
	// would be a favourite nobody can see or take back.
	ok, err := s.store.MusicPresent(r.Context(), kind, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if !ok {
		writeError(w, 404, "not found")
		return
	}
	if err := s.store.SetMusicFavorite(r.Context(), p.ScopeID, kind, id, r.Method == http.MethodPost); err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// ---- music folders (admin) ----

// GET /v1/music/folders -> {folders: [{id, name, root, reachable, tracks}], scan}
func (s *Server) musicFolders(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	folders, err := s.store.MusicFolders(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	counts, err := s.store.MusicFolderTrackCounts(r.Context())
	if err != nil {
		serverError(w, r, err)
		return
	}
	type out struct {
		model.MusicFolder
		Reachable bool `json:"reachable"`
		Tracks    int  `json:"tracks"`
	}
	list := make([]out, 0, len(folders))
	for _, f := range folders {
		list = append(list, out{MusicFolder: f, Reachable: isDir(f.Root), Tracks: counts[f.ID]})
	}
	writeJSON(w, 200, map[string]any{"folders": list, "scan": s.music.Status(), "loudness": s.musicLoudness(r)})
}

// POST /v1/music/folders {path, name} -> folder (and a scan starts)
func (s *Server) musicAddFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var b struct {
		Path string `json:"path"`
		Name string `json:"name"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&b); err != nil {
		writeError(w, 400, "invalid request body")
		return
	}
	root, err := s.checkNewMusicRoot(r.Context(), b.Path)
	if err != nil {
		refuse(w, r, 400, err)
		return
	}
	f := &model.MusicFolder{Name: strings.TrimSpace(b.Name), Root: root}
	if f.Name == "" {
		f.Name = filepath.Base(root)
	}
	if err := s.store.CreateMusicFolder(r.Context(), f); err != nil {
		serverError(w, r, err)
		return
	}
	_ = s.store.SetRootRemoved(r.Context(), root, false)
	library.GuardMediaRoots(r.Context(), s.store, s.cfg.MediaRoots)
	slog.Info("music folder added", "name", f.Name, "root", root)
	startingUp.Add(1)
	safe.Work("music scan", func() { s.musicScanNow(false) })
	writeJSON(w, 201, f)
}

// DELETE /v1/music/folders/{id} -> 204. The folder leaves the library; the files stay on
// disk, and its songs are kept hidden for a month (store.DeleteMusicFolder).
func (s *Server) musicRemoveFolder(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	id, err := strconv.ParseInt(chi.URLParam(r, "id"), 10, 64)
	if err != nil {
		writeError(w, 404, "folder not found")
		return
	}
	f, err := s.store.GetMusicFolder(r.Context(), id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	if f == nil {
		writeError(w, 404, "folder not found")
		return
	}
	if err := s.store.DeleteMusicFolder(r.Context(), id); err != nil {
		serverError(w, r, err)
		return
	}
	// The pictures only its songs showed are unused on purpose now (see ArtStore.Sweep).
	s.music.FolderRemoved()
	// Remembered, so that ROXY_MUSIC_ROOTS does not bring it back at the next start.
	_ = s.store.SetRootRemoved(r.Context(), f.Root, true)
	library.GuardMediaRoots(r.Context(), s.store, s.cfg.MediaRoots)
	slog.Info("music folder removed (files untouched)", "name", f.Name, "root", f.Root)
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/music/scan {force} -> 202: look at the music folders now (force reads every
// file again). GET /v1/music/scan -> what the scanner is doing and what it last found.
func (s *Server) musicScan(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	if r.Method == http.MethodGet {
		writeJSON(w, 200, struct {
			music.Status
			Loudness map[string]any `json:"loudness"`
		}{s.music.Status(), s.musicLoudness(r)})
		return
	}
	var b struct {
		Force bool `json:"force"`
	}
	_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024)).Decode(&b)
	startingUp.Add(1)
	safe.Work("music scan", func() { s.musicScanNow(b.Force) })
	w.WriteHeader(http.StatusAccepted)
}

// musicScanNow reads the music folders and then measures what is new for loudness. (Its
// caller counts it in startingUp before it starts it.)
func (s *Server) musicScanNow(force bool) {
	defer startingUp.Done()
	// Until the server stops, as the pass that runs by itself: on a context of its own
	// it went on reading, measuring and writing into a database being closed.
	ctx := s.life()
	if err := s.music.Scan(ctx, force); err != nil {
		slog.Warn("music: scan failed", "err", err)
	}
	s.music.AfterScan(ctx, false, false)
}

// musicLoudness says how far the loudness measuring is: {measured, total, measuring}.
func (s *Server) musicLoudness(r *http.Request) map[string]any {
	measured, total, _ := s.store.MusicLoudnessCounts(r.Context())
	return map[string]any{"measured": measured, "total": total, "measuring": s.music.Measuring()}
}

// checkNewMusicRoot: an existing, readable folder that is not already a music folder,
// inside one, or around one.
func (s *Server) checkNewMusicRoot(ctx context.Context, path string) (string, error) {
	path = strings.TrimSpace(path)
	if path == "" || !filepath.IsAbs(path) {
		return "", errors.New("pick a folder (a full path like /data/media/music)")
	}
	root := filepath.Clean(path)
	st, err := os.Stat(root)
	if err != nil {
		return "", errors.New("the server can't see that folder: " + friendlyFSError(err))
	}
	if !st.IsDir() {
		return "", errors.New("that is a file, not a folder")
	}
	if _, err := os.ReadDir(root); err != nil {
		return "", errors.New("the server can't read that folder: " + friendlyFSError(err))
	}
	if err := notSystemFolder(root); err != nil {
		return "", err
	}
	if err := s.notOwnFolder(root); err != nil {
		return "", err
	}
	folders, err := s.store.MusicFolders(ctx)
	if err != nil {
		return "", err
	}
	for _, f := range folders {
		switch {
		case f.Root == root:
			return "", errors.New("that folder is already the music folder \"" + f.Name + "\"")
		case within(root, f.Root):
			return "", errors.New("that folder is inside the music folder \"" + f.Name + "\", which already reads it")
		case within(f.Root, root):
			return "", errors.New("the music folder \"" + f.Name + "\" is inside that folder; remove it first or pick a different folder")
		}
	}
	return root, nil
}
