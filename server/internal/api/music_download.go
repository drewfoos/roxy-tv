package api

import (
	"archive/zip"
	"compress/flate"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"path/filepath"
	"strings"
	"sync"
	"unicode/utf8"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/fakefile"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// Saving music as files: a song (music.go: the stream's bytes as an attachment), and an
// album or a playlist as one ZIP archive of the songs as they are on the server.
//
// An archive is written as it is read: nothing is gathered first, so its first bytes go
// out at once and an album of any size costs the server no room. The songs are stored in
// it, not compressed (compressed sound does not get smaller). Its size cannot be said
// beforehand without reading every song twice, so a browser shows how much has come,
// not how much is left.

// Archives being written at once: each reads whole files off the disk for as long as the
// download takes. Two a person, six in all; past that the answer is 429.
const (
	zipPerPerson = 2
	zipInAll     = 6
)

type zipSlots struct {
	mu     sync.Mutex
	by     map[string]int
	in     int
	person int
	all    int
}

func newZipSlots() *zipSlots {
	return &zipSlots{by: map[string]int{}, person: zipPerPerson, all: zipInAll}
}

// take reserves a place for who; the returned func gives it back. ok is false when who
// (or everybody together) has as many archives going as may.
func (z *zipSlots) take(who string) (release func(), ok bool) {
	z.mu.Lock()
	defer z.mu.Unlock()
	if z.in >= z.all || z.by[who] >= z.person {
		return nil, false
	}
	z.in++
	z.by[who]++
	return func() {
		z.mu.Lock()
		defer z.mu.Unlock()
		z.in--
		if z.by[who]--; z.by[who] <= 0 {
			delete(z.by, who)
		}
	}, true
}

// fileNameMax is how long a name written into an archive or a download may be, in bytes
// (file systems take 255; the number, the folder and the ending need room too).
const fileNameMax = 120

// safeFileName makes a title a file name that every system takes: nothing that is a path
// (no slash of either kind), none of the signs Windows refuses, no control characters,
// no dot or space at its ends, and not too long. A title with nothing left is "untitled".
func safeFileName(s string) string {
	s = strings.Map(func(r rune) rune {
		switch {
		case r == '\t' || r == '\n' || r == '\r':
			return ' ' // a break between words stays one
		case r < 0x20 || r == 0x7f:
			return -1
		case strings.ContainsRune(`/\:*?"<>|`, r):
			return '_'
		}
		return r
	}, s)
	s = strings.Join(strings.Fields(s), " ")
	if len(s) > fileNameMax {
		cut := fileNameMax
		for cut > 0 && !utf8.RuneStart(s[cut]) {
			cut--
		}
		s = s[:cut]
	}
	s = strings.Trim(s, " .")
	if s == "" {
		return "untitled"
	}
	return s
}

// songFileName names a song's file, without its ending: "Artist - Title", and with a
// place in a list in front of it when it has one ("03 - Artist - Title").
func songFileName(t *model.MusicTrack, place int) string {
	name := t.Title
	if t.Artist != "" {
		name = t.Artist + " - " + t.Title
	}
	if place > 0 {
		return safeFileName(fmt.Sprintf("%03d - %s", place, name))
	}
	return safeFileName(name)
}

// albumFileName names a song inside its album's folder: its number and its title ("03 -
// Title"), with the disc in front of the number on an album of several ("2-03 - Title").
// The artist is in the name only when it is not the album's (a compilation).
func albumFileName(t *model.MusicTrack, discs bool) string {
	name := t.Title
	if t.Artist != "" && t.AlbumArtist != "" && !strings.EqualFold(t.Artist, t.AlbumArtist) {
		name = t.Artist + " - " + t.Title
	}
	switch {
	case t.Track > 0 && discs && t.Disc > 0:
		name = fmt.Sprintf("%d-%02d - %s", t.Disc, t.Track, name)
	case t.Track > 0:
		name = fmt.Sprintf("%02d - %s", t.Track, name)
	}
	return safeFileName(name)
}

// zipEntry is one song of an archive: the name it has there (without its ending) and
// where it is on the server.
type zipEntry struct {
	name string
	path string
}

// GET /v1/music/albums/{id}/download: the album's songs as they are, in one ZIP, in a
// folder named for the album ("Artist - Album (2019)").
func (s *Server) musicAlbumDownload(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	release, ok := s.zipSlot(w, r, p)
	if !ok {
		return
	}
	defer release()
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
	tracks, _, err := s.store.ListMusicTracks(ctx, p.ScopeID, store.MusicTrackQuery{AlbumID: a.ID, Sort: "album"})
	if err != nil {
		serverError(w, r, err)
		return
	}
	discs := false
	for i := range tracks {
		if tracks[i].Disc > 1 {
			discs = true
		}
	}
	entries := make([]zipEntry, 0, len(tracks))
	for i := range tracks {
		entries = append(entries, zipEntry{albumFileName(&tracks[i], discs), tracks[i].Path})
	}
	folder := a.Title
	if a.Artist != "" {
		folder = a.Artist + " - " + a.Title
	}
	if a.Year > 0 {
		folder += fmt.Sprintf(" (%d)", a.Year)
	}
	s.sendZip(w, r, safeFileName(folder), entries)
}

// GET /v1/music/playlists/{id}/download: the playlist's songs in its order, in one ZIP,
// each named with its place ("001 - Artist - Title").
//
// The playlist is found among the profiles of whoever asks, not by the profile the
// request names: a download is the browser going to an address, with the login's cookie
// and no header to name a profile with.
func (s *Server) musicPlaylistDownload(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	release, ok := s.zipSlot(w, r, p)
	if !ok {
		return
	}
	defer release()
	ctx := r.Context()
	id := chi.URLParam(r, "id")
	scope, err := s.store.MusicPlaylistProfile(ctx, p.UserID, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	var list *model.MusicPlaylist
	if scope != "" {
		if list, err = s.store.GetMusicPlaylist(ctx, scope, id); err != nil {
			serverError(w, r, err)
			return
		}
	}
	if list == nil {
		writeError(w, 404, "playlist not found")
		return
	}
	tracks, err := s.store.MusicPlaylistEntries(ctx, scope, id)
	if err != nil {
		serverError(w, r, err)
		return
	}
	entries := make([]zipEntry, 0, len(tracks))
	for i := range tracks {
		entries = append(entries, zipEntry{songFileName(&tracks[i].MusicTrack, i+1), tracks[i].Path})
	}
	s.sendZip(w, r, safeFileName(list.Name), entries)
}

// zipSlot takes the asker's place among the archives being written, before anything is
// read for one: the lists an archive is made of (ten thousand songs of a playlist) were
// read first and the place asked for after, so an archive that was refused cost as much
// as one that was written. ok is false when it was refused (and answered).
func (s *Server) zipSlot(w http.ResponseWriter, r *http.Request, p *model.Principal) (release func(), ok bool) {
	who := "user|" + p.UserID
	if p.UserID == "" {
		who = conversionClient(r)
	}
	release, ok = s.zips.take(who)
	if !ok {
		w.Header().Set("Retry-After", "30")
		writeErrorCode(w, http.StatusTooManyRequests, "downloads_busy", "too many downloads are under way; try again when one has finished")
	}
	return release, ok
}

// sendZip writes entries as a ZIP named name ("name.zip", its songs in a folder of that
// name). A song whose file cannot be opened (gone since the list was read, or led out of
// the media folders by a link) is left out and named in "not included.txt", rather
// than the whole archive failing at its last song.
func (s *Server) sendZip(w http.ResponseWriter, r *http.Request, name string, entries []zipEntry) {
	if len(entries) == 0 {
		writeError(w, 404, "there are no songs to download")
		return
	}
	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Content-Disposition", contentDisposition("attachment", name+".zip"))
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(200)

	zw := zip.NewWriter(w)
	// Songs are compressed already, so nothing is gained by compressing them again. They
	// are still written as "deflated", in blocks that hold them as they are: an archive
	// is written before its files' sizes are known, and a reader that unpacks it as it
	// arrives (a phone app saving it) can find the end of a deflated file from the data
	// itself and of a plainly stored one not at all.
	zw.RegisterCompressor(zip.Deflate, func(out io.Writer) (io.WriteCloser, error) { return flate.NewWriter(out, flate.NoCompression) })
	used := map[string]bool{}
	var left []string
	for _, e := range entries {
		if r.Context().Err() != nil {
			return // nobody is reading any more
		}
		ext := strings.ToLower(filepath.Ext(e.path))
		file := e.name + ext
		// Two songs of one name (the same song twice in a playlist) are two files: the
		// second is "name (2)", or the first number no file has yet (a song may be called
		// "name (2)" itself, and what unpacks the archive would write one over the other).
		for n := 2; used[strings.ToLower(file)]; n++ {
			file = fmt.Sprintf("%s (%d)%s", e.name, n, ext)
		}
		used[strings.ToLower(file)] = true
		f, _, err := safefs.OpenMedia(e.path)
		if err != nil {
			left = append(left, file)
			continue
		}
		// A song's file replaced by a program or an archive since the library read it is
		// left out, as a file that cannot be read is (see notMedia).
		if err := fakefile.CheckOpen(f); err != nil {
			slog.Warn("music: left a file that is not media out of an archive", "file", e.path, "err", err)
			f.Close()
			left = append(left, file)
			continue
		}
		fi, err := f.Stat()
		if err != nil || !fi.Mode().IsRegular() {
			f.Close()
			left = append(left, file)
			continue
		}
		hdr := &zip.FileHeader{Name: name + "/" + file, Method: zip.Deflate, Modified: fi.ModTime()}
		hdr.SetMode(0o644)
		out, err := zw.CreateHeader(hdr)
		if err == nil {
			_, err = io.Copy(out, f)
		}
		f.Close()
		if err != nil {
			// The reader left, or the disk failed half way through a song: what was sent
			// cannot be taken back, and an archive that ends here is seen as broken.
			if r.Context().Err() == nil {
				slog.Warn("music: a download stopped", "archive", name, "err", err)
			}
			return
		}
	}
	if len(left) > 0 {
		if out, err := zw.Create(name + "/not included.txt"); err == nil {
			fmt.Fprintf(out, "These songs could not be read on the server and are not in this archive:\r\n\r\n%s\r\n", strings.Join(left, "\r\n"))
		}
	}
	if err := zw.Close(); err != nil && r.Context().Err() == nil {
		slog.Warn("music: a download did not end well", "archive", name, "err", err)
	}
}
