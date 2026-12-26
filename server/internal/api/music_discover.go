package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Music Discover (docs/api/music-discover.md): songs the library does not have, suggested
// by a music source the owner set up, and the getting of one song at a time. What is
// shown, and every rule of it, is the musicdiscover package's; these are its routes.

// startMusicDiscover makes the service and starts its background work (which ends with ctx).
func (s *Server) startMusicDiscover(ctx context.Context) {
	s.musicDiscover = musicdiscover.New(s.store, s.music, s.cfg, filepath.Join(s.cfg.CacheDir(), "music", "discover"))
	// A song arrived: the music folders are read now (the same pass the scanner makes by
	// itself every ten minutes), and what follows a scan (the imported history's listens
	// of the new song, its loudness) is done behind it.
	s.musicDiscover.Scan = func(ctx context.Context) {
		if err := s.music.Scan(ctx, false); err != nil && ctx.Err() == nil {
			slog.Warn("music: the scan for a song that arrived failed", "err", err)
		}
		startingUp.Add(1)
		safe.Work("music: after a song arrived", func() {
			defer startingUp.Done()
			s.music.AfterScan(ctx, false, false)
		})
	}
	s.musicDiscover.Start(ctx)
}

// refParam is a name of the source's (a ref, a picture key) from the path, as it was
// before it was escaped for the address. What it may be is the source client's to say.
func refParam(r *http.Request, name string) string {
	v := chi.URLParam(r, name)
	if strings.Contains(v, "%") {
		if plain, err := url.PathUnescape(v); err == nil {
			return plain
		}
	}
	return v
}

// musicSourceError answers a request that the music source, or the lack of one, let
// down. Each answer has a name (docs/api/music-discover.md, "Refusals by name"); what
// the source itself said is in the log, not in the answer.
func (s *Server) musicSourceError(w http.ResponseWriter, r *http.Request, err error) {
	var later *musicsource.Later
	var has *musicdiscover.InLibrary
	var many *store.TooManyGets
	switch {
	case errors.Is(err, musicdiscover.ErrNoSource):
		writeErrorCode(w, http.StatusNotFound, "no_source", "No music source is set up on this server.")
	case errors.As(err, &has):
		fault.Write(w, http.StatusConflict, map[string]any{"error": "That song is already in the library.", "code": "in_library", "trackId": has.TrackID})
	case errors.As(err, &many):
		words, which := fmt.Sprintf("%d songs are being fetched for you already. Wait for one to arrive.", many.Limit), "at_once"
		if many.Day {
			words, which = fmt.Sprintf("That is %d songs within a day. More tomorrow.", many.Limit), "per_day"
		}
		fault.Write(w, http.StatusTooManyRequests, map[string]any{"error": words, "code": "too_many_gets", "limit": which})
	case errors.Is(err, musicdiscover.ErrUnknownSong):
		writeErrorCode(w, http.StatusNotFound, "unknown_song", "That suggestion is not known any more. Open Discover again.")
	case errors.Is(err, musicdiscover.ErrNoSuchGet):
		writeErrorCode(w, http.StatusNotFound, "not_found", "No such request.")
	case errors.Is(err, musicsource.ErrNotFound):
		writeErrorCode(w, http.StatusNotFound, "not_found", "The music source does not know that.")
	case errors.Is(err, musicdiscover.ErrCannot), errors.Is(err, musicdiscover.ErrCannotFetch), errors.Is(err, musicsource.ErrUnsupported):
		writeErrorCode(w, http.StatusNotImplemented, "source_cannot", "The music source cannot do that.")
	case errors.Is(err, store.ErrTooManyHidden):
		writeErrorCode(w, http.StatusConflict, "too_many_hidden", "That is as many suggestions as can be hidden.")
	case errors.As(err, &later):
		secs := int(later.RetryAfter.Seconds()) + 1
		w.Header().Set("Retry-After", strconv.Itoa(secs))
		writeErrorCode(w, http.StatusServiceUnavailable, "source_later", "The music source is holding back for now. Try again later.")
	case errors.Is(err, musicsource.ErrKey):
		slog.Warn("music discover: the source refused the key", "route", routeOf(r))
		writeErrorCode(w, http.StatusBadGateway, "source_key", "The music source refuses this server's key.")
	case ownFailure(err):
		serverError(w, r, err)
	default:
		ref := fault.Ref() // the source's own words are in the log under it, not in the answer
		if r.Context().Err() == nil {
			slog.Warn("music discover: the source did not answer", "ref", ref, "route", routeOf(r), "err", err)
		}
		fault.Write(w, http.StatusBadGateway, map[string]any{"error": "The music source did not answer. Try again in a moment.", "code": "source_away", "ref": ref})
	}
}

// GET /v1/music/discover -> {source, making, rows, gets, limits}: the profile's rows, its
// gets and how many more it may ask for. Never waits for the source: with rows still
// being made it says making, and is asked again.
func (s *Server) musicDiscoverRows(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	page, err := s.musicDiscover.Rows(r.Context(), p.ScopeID)
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, page)
}

// GET /v1/music/discover/search?q= -> {songs, albums, artists, here}: what the source
// finds that the library lacks, and the library's own songs among what it found.
func (s *Server) musicDiscoverSearch(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	q := r.URL.Query().Get("q")
	if len(q) > maxSearchLen {
		writeError(w, 400, "that is too long to search for")
		return
	}
	found, err := s.musicDiscover.Search(r.Context(), p.ScopeID, q)
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, found)
}

// GET /v1/music/discover/artists/{ref} -> {artist, songs, albums, singles, similar}
func (s *Server) musicDiscoverArtist(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	page, err := s.musicDiscover.Artist(r.Context(), p.ScopeID, refParam(r, "ref"))
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, page)
}

// GET /v1/music/discover/albums/{ref} -> {album, songs}
func (s *Server) musicDiscoverAlbum(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	page, err := s.musicDiscover.Album(r.Context(), p.ScopeID, refParam(r, "ref"))
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, page)
}

// GET /v1/music/discover/songs/{ref}/similar -> {song, items}: "More like this" of a song
// that was shown.
func (s *Server) musicDiscoverSimilar(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	page, err := s.musicDiscover.Similar(r.Context(), p.ScopeID, refParam(r, "ref"))
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, page)
}

// GET /v1/music/discover/gets -> {gets, limits}: the profile's gets (the ones under way,
// and the ones that ended of late), each with the library's song once it is there. What
// a page asks while one of them is under way.
func (s *Server) musicDiscoverGets(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if !s.musicDiscover.Configured() {
		s.musicSourceError(w, r, musicdiscover.ErrNoSource)
		return
	}
	gets, limits, err := s.musicDiscover.Gets(r.Context(), p.ScopeID)
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	writeTagged(w, r, map[string]any{"gets": gets, "limits": limits})
}

// POST /v1/music/discover/gets {ref, title?, artists?, album?, seconds?, art?} -> the get.
// 202 when it was asked for now, 200 when the profile was getting that song already. The
// song is named by its ref; the other fields are what the app shows of it, used only
// when the server no longer remembers the card.
func (s *Server) musicDiscoverGet(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		Ref string `json:"ref"`
		musicdiscover.Said
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body")
		return
	}
	got, made, err := s.musicDiscover.Get(r.Context(), p.ScopeID, body.Ref, &body.Said)
	if err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	status := http.StatusOK
	if made {
		status = http.StatusAccepted
		slog.Info("music discover: a song was asked for", "title", got.Title, "artist", got.Artist, "user", p.User.Name)
	}
	writeJSON(w, status, got)
}

// DELETE /v1/music/discover/gets/{id} -> 204: takes a get off the profile's list (one
// under way is given up). A song that arrived stays in the library.
func (s *Server) musicDiscoverGiveUp(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if err := s.musicDiscover.GiveUp(r.Context(), p.ScopeID, chi.URLParam(r, "id")); err != nil {
		s.musicSourceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// POST /v1/music/discover/hide {kind, title, artists?, undo?} -> 204: "Not interested" in
// a song, an album or an artist (undo: shown again).
func (s *Server) musicDiscoverHide(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	var body struct {
		Kind    string   `json:"kind"`
		Title   string   `json:"title"`
		Artists []string `json:"artists"`
		Undo    bool     `json:"undo"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body")
		return
	}
	if err := s.musicDiscover.Hide(r.Context(), p.ScopeID, body.Kind, body.Title, body.Artists, !body.Undo); err != nil {
		if errors.Is(err, store.ErrTooManyHidden) {
			s.musicSourceError(w, r, err)
			return
		}
		refuse(w, r, 400, err) // (what is wrong with what was sent, in the service's own words)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// GET /v1/music/discover/art/{key}[?w=<px>]: the picture of a card, from the server's own
// copy of it (read from the source the first time). ?w= resizes, never enlarges, to one
// of the server's widths. The browser's media cookie opens it (cookieRoutes).
func (s *Server) musicDiscoverArt(w http.ResponseWriter, r *http.Request) {
	path, err := s.musicDiscover.Picture(r.Context(), refParam(r, "key"))
	if err != nil {
		writeError(w, 404, "no such picture")
		return
	}
	if width, _ := strconv.Atoi(r.URL.Query().Get("w")); width > 0 {
		variant := fmt.Sprintf("%s.w%d.jpg", path, snapWidth(width))
		if variantFresh(variant, path) || musicCovers.smaller(r.Context(), path, variant, snapWidth(width)) {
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
	// Always the server's own JPEG (musicdiscover/pictures.go), whatever the source sent.
	w.Header().Set("Content-Type", "image/jpeg")
	// Kept a week by the one client: a key's picture is the source's to change.
	w.Header().Set("Cache-Control", "private, max-age=604800")
	http.ServeContent(w, r, "", fi.ModTime(), f)
}

// ---- the source's settings (admin) ----

// musicSourceSettings is what the admin is told of the source: its address, whether a key
// is saved (masked), and what it last said it is.
func (s *Server) musicSourceSettings() map[string]any {
	cfg := s.musicDiscover.Settings()
	out := map[string]any{"url": cfg.URL, "apiKey": maskIf(cfg.APIKey), "configured": s.musicDiscover.Configured(), "on": s.musicDiscover.On()}
	return out
}

// GET /v1/settings/music-source -> {url, apiKey (masked), configured, on}
func (s *Server) musicSourceGet(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	writeJSON(w, 200, s.musicSourceSettings())
}

// PUT /v1/settings/music-source {url, apiKey} -> the same as GET. A masked key keeps the
// saved one, for the saved address only. An empty address takes the source away.
func (s *Server) musicSourcePut(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var body musicsource.Config
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body")
		return
	}
	cur := s.musicDiscover.Settings()
	body.URL, body.APIKey = strings.TrimSpace(body.URL), strings.TrimSpace(body.APIKey)
	if body.URL == "" {
		body.APIKey = ""
	} else {
		if !musicsource.ValidURL(body.URL) {
			writeError(w, 400, "The address must start with http:// or https://, and be an address alone.")
			return
		}
		// The saved key is kept only for the saved address: kept for a new one, it would
		// be sent to whatever answers there.
		if body.APIKey == maskedKey {
			if !musicdiscover.SameAddress(body.URL, cur.URL) || cur.APIKey == "" {
				writeError(w, 400, "Type the key again: the address changed.")
				return
			}
			body.APIKey = cur.APIKey
		}
		if body.APIKey == "" || len(body.APIKey) > 512 {
			writeError(w, 400, "A key is needed: the one the music source was set up with.")
			return
		}
	}
	if err := s.musicDiscover.Save(r.Context(), body); err != nil {
		serverError(w, r, err)
		return
	}
	slog.Info("music discover: the source's settings were saved", "url", body.URL)
	writeJSON(w, 200, s.musicSourceSettings())
}

// POST /v1/settings/music-source/test {url, apiKey} -> {name, version, protocol, can}: asks
// the address what it is. A masked key tests the saved one, at the saved address only.
func (s *Server) musicSourceTest(w http.ResponseWriter, r *http.Request) {
	if !s.requireAdmin(w, r) {
		return
	}
	var body musicsource.Config
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10)).Decode(&body); err != nil {
		writeError(w, 400, "bad body")
		return
	}
	body.URL, body.APIKey = strings.TrimSpace(body.URL), strings.TrimSpace(body.APIKey)
	cur := s.musicDiscover.Settings()
	if body.APIKey == maskedKey {
		// The saved key only goes to the saved address (a test against another one would
		// send it there).
		if !musicdiscover.SameAddress(body.URL, cur.URL) {
			writeError(w, 400, "Type the key again to test a different address.")
			return
		}
		body.APIKey = cur.APIKey
	}
	if !musicsource.ValidURL(body.URL) || body.APIKey == "" {
		writeError(w, 400, "An address that starts with http:// or https://, and a key, are needed.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	about, err := s.musicDiscover.Test(ctx, body)
	var later *musicsource.Later
	var failed *musicsource.Failed
	switch {
	case err == nil:
		can := []string{}
		for _, what := range []string{"similar", "resolve", "search", "artist", "album", "art", "fetch"} {
			if about.Does(what) {
				can = append(can, what)
			}
		}
		writeJSON(w, 200, map[string]any{"name": about.Name, "version": about.Version, "protocol": about.Protocol, "can": can})
		return
	case errors.Is(err, musicsource.ErrKey):
		writeErrorCode(w, http.StatusBadGateway, "source_key", "It answers, and refuses this key.")
	case errors.As(err, &later):
		writeErrorCode(w, http.StatusBadGateway, "source_later", "It answers, and is holding back for now.")
	case errors.As(err, &failed), errors.Is(err, musicsource.ErrNotFound), errors.Is(err, musicsource.ErrUnsupported):
		writeErrorCode(w, http.StatusBadGateway, "not_a_source", "Something answers there, but not as a music source does.")
	default:
		writeErrorCode(w, http.StatusBadGateway, "source_away", "Nothing answers at that address.")
	}
	// What it really said is for the log: the answer of an address somebody typed is
	// not passed on.
	slog.Warn("music discover: a test of a source's address failed", "err", err)
}
