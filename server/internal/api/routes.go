package api

import (
	"context"
	"net/http"

	"github.com/go-chi/chi/v5"
)

// Two rules go by which route a request is for: whether it is counted against the API's
// rate limit, and whether the browser's media cookie may open it. Both used to go by the
// look of the path ("has /images/ in it", "ends in /stream"), on the path as decoded,
// while the router matches the path as sent: /v1/music/artists/trickplay looked like a
// seek-preview picture and was never counted, and so did a track id with %2Fimages%2F
// in it. They now go by the route the router itself matches, named in full below.

// cookieRoutes is everything the media cookie opens: what a page has the browser load
// by itself, where no header can be added. Pictures and a song, and a song, an album or
// a playlist saved as a file (a download is the browser going to an address); reads
// only. Films are not here: a video's address carries a media token for that one file
// (?mt=).
var cookieRoutes = map[string]bool{
	"GET /v1/items/{id}/images/{type}":      true, // posters, backdrops, logos, stills
	"GET /v1/me/profiles/{id}/avatar":       true,
	"GET /v1/sources/{id}/trickplay/{n}":    true, // seek-preview sheets (a CSS background)
	"GET /v1/music/art/{hash}":              true,
	"GET /v1/music/discover/art/{key}":      true, // the picture of a suggestion (the server's own copy)
	"GET /v1/music/tracks/{id}/stream":      true, // <audio>, and the player's own read of a song
	"HEAD /v1/music/tracks/{id}/stream":     true,
	"GET /v1/music/tracks/{id}/download":    true, // "Download" in a song's menu
	"HEAD /v1/music/tracks/{id}/download":   true,
	"GET /v1/music/albums/{id}/download":    true,
	"GET /v1/music/playlists/{id}/download": true,
	"GET /v1/listen/art/{key}":              true, // a podcast's or a book's cover (the server's own copy)
	"GET /v1/listen/files/{id}":             true, // <audio>
	"HEAD /v1/listen/files/{id}":            true,
	"GET /v1/manga/art/{hash}":              true,
	"GET /v1/manga/backs/{name}":            true, // a sheet of books' backs (a CSS background)
	"GET /v1/manga/volumes/{id}/pages/{n}":  true,
}

// unmeteredRoutes are outside the API's rate limit: media read in ranges like a film, or
// asked for a hundred at a time like a page of covers. What costs an ffmpeg run has
// limits of its own (see conversions), and every caller has a limit on how much it may
// have under way at once (see inflight.go).
var unmeteredRoutes = map[string]bool{
	"GET /v1/stream/{id}":                      true,
	"HEAD /v1/stream/{id}":                     true,
	"GET /v1/items/{id}/images/{type}":         true,
	"GET /v1/sources/{id}/trickplay":           true,
	"GET /v1/sources/{id}/trickplay/{n}":       true,
	"GET /v1/sources/{id}/attachments/{index}": true,
	"GET /v1/sources/{id}/subtitles/{index}":   true,
	"GET /v1/music/art/{hash}":                 true,
	"GET /v1/music/discover/art/{key}":         true, // a page of suggestions asks for all its pictures at once
	"GET /v1/music/tracks/{id}/stream":         true,
	"HEAD /v1/music/tracks/{id}/stream":        true,
	// A song saved as a file is the stream's bytes, read in ranges by whatever saves it.
	// (An album's or a playlist's archive is one request and is counted like any other:
	// left out, an archive that was refused could be asked for without end.)
	"GET /v1/music/tracks/{id}/download":   true,
	"HEAD /v1/music/tracks/{id}/download":  true,
	"GET /v1/listen/art/{key}":             true,
	"GET /v1/listen/files/{id}":            true,
	"HEAD /v1/listen/files/{id}":           true,
	"GET /v1/manga/art/{hash}":             true,
	"GET /v1/manga/backs/{name}":           true,
	"GET /v1/manga/volumes/{id}/pages/{n}": true, // a reader asks for some pages ahead of the one it shows
}

// unbufferedRoutes are answers a reverse proxy must pass on as they come
// (X-Accel-Buffering: no, which nginx goes by answer by answer, with nothing set on its
// side): a stream, a conversion, a song, an archive made as it is sent, a long poll.
// Behind nginx with its defaults a conversion was read to its end into the proxy's
// temporary file for a player that had taken 2 MB and paused (a whole film in 62 s):
// the pipe that holds ffmpeg back while a player is paused only works if nothing in
// between swallows what it is sent.
var unbufferedRoutes = map[string]bool{
	"GET /v1/stream/{id}":                   true,
	"HEAD /v1/stream/{id}":                  true,
	"GET /v1/sources/{id}/transcode":        true,
	"GET /v1/sources/{id}/remux":            true,
	"GET /v1/music/tracks/{id}/stream":      true, // (and its conversions: ?format=)
	"HEAD /v1/music/tracks/{id}/stream":     true,
	"GET /v1/music/tracks/{id}/download":    true,
	"HEAD /v1/music/tracks/{id}/download":   true,
	"GET /v1/music/albums/{id}/download":    true,
	"GET /v1/music/playlists/{id}/download": true,
	"GET /v1/listen/files/{id}":             true, // (a fetched one is sent on as it comes in)
	"HEAD /v1/listen/files/{id}":            true,
	"GET /v1/apps/{app}/download":           true,
	"GET /v1/sessions/commands":             true, // long polls
	"GET /v1/link/{code}/wait":              true,
}

// noProxyBuffering asks a reverse proxy in front not to buffer the answers of
// unbufferedRoutes (docs/SECURITY.md, "Behind a reverse proxy").
func noProxyBuffering(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if unbufferedRoutes[routeOf(r)] {
			w.Header().Set("X-Accel-Buffering", "no")
		}
		next.ServeHTTP(w, r)
	})
}

type routeKey struct{}

// withRoute finds, once a request, the route the router will hand it to ("GET
// /v1/music/tracks/{id}/stream"; "" when there is none) and keeps it with the request.
// It asks the router itself, with the path the router goes by.
func withRoute(root chi.Routes) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), routeKey{}, matchedRoute(root, r))))
		})
	}
}

func matchedRoute(root chi.Routes, r *http.Request) string {
	path := r.URL.RawPath // as chi does: the path as it was sent, when that differs
	if path == "" {
		path = r.URL.Path
	}
	tctx := chi.NewRouteContext()
	if !root.Match(tctx, r.Method, path) {
		return ""
	}
	return r.Method + " " + tctx.RoutePattern()
}

// routeOf is the request's route as withRoute found it.
func routeOf(r *http.Request) string {
	route, _ := r.Context().Value(routeKey{}).(string)
	return route
}

// cookieRoute: may the media cookie open this request? (auth.Service.CookieRoute)
func cookieRoute(r *http.Request) bool { return cookieRoutes[routeOf(r)] }
