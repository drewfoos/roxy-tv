package api

import (
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
)

// GET /v1/sources/{id}/token -> {token, expiresAt}: a media token for this source, for
// the URL a player opens (?mt=<token>), so the account token never goes into a URL. It is
// for the file that is there now: see anotherFile.
func (s *Server) mediaToken(w http.ResponseWriter, r *http.Request) {
	p := userFrom(w, r)
	if p == nil {
		return
	}
	if p.MediaSource != "" {
		writeError(w, 403, "a media token cannot mint tokens")
		return
	}
	src, err := s.store.GetSource(r.Context(), chi.URLParam(r, "id"))
	if err != nil {
		serverError(w, r, err) // the database's failure, not a file gone
		return
	}
	if src == nil {
		sourceGone(w, r)
		return
	}
	tok, exp, err := s.authSvc.NewMediaToken(r.Context(), src.ID, p.UserID, p.DeviceID, fileNow(src))
	if err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"token": tok, "expiresAt": exp.UTC().Format(time.RFC3339)})
}

// fileID says which file this is: its size and the second it was written. (Whole seconds:
// some file systems round a time once it is read back from the disk, and the same file must
// not look like another.)
func fileID(fi os.FileInfo) string {
	return strconv.FormatInt(fi.Size(), 36) + "-" + strconv.FormatInt(fi.ModTime().Unix(), 36)
}

// fileNow is the fileID of a source's file as it is on the disk now, whatever the library
// read of it; empty when it cannot be looked at (the stream says why, when it is asked for).
func fileNow(src *model.MediaSource) string {
	if len(src.Parts) == 0 {
		return ""
	}
	at, err := safefs.MediaPath(src.Parts[0].Path)
	if err != nil {
		return ""
	}
	fi, err := os.Stat(at)
	if err != nil {
		return ""
	}
	return fileID(fi)
}

// anotherFile refuses a media token that was made for another file than the one that is
// about to be sent: the file was replaced under its own name while it played. Every
// client asks for a new token on a 403, and that one opens the new file, from its beginning,
// where a player that read on had half of each. (Not 401: FFmpeg says nothing of a 401 it has
// no answer to, and the app took it for a server that is not there.)
func anotherFile(w http.ResponseWriter, r *http.Request, fi os.FileInfo) bool {
	p := auth.PrincipalFrom(r.Context())
	if p == nil || p.MediaFile == "" || p.MediaFile == fileID(fi) {
		return false
	}
	refuseStart(w, r, http.StatusForbidden, codeFileReplaced, "This video was replaced on the server while it played.", 0, "file", fi.Name())
	return true
}

// anotherFileAt is anotherFile for a file that is handed on by its name (a conversion).
func anotherFileAt(w http.ResponseWriter, r *http.Request, path string) bool {
	fi, err := os.Stat(path)
	return err == nil && anotherFile(w, r, fi)
}
