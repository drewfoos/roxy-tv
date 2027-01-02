package api

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"sort"
	"strings"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"
)

// Who may use each route, for every route the router has. An admin's route is refused to
// an ordinary user (each handler says so itself: requireAdmin), a user's route to nobody
// signed in, an integration's (an API key's) to anything but its key; a public one is
// open. Those rules were tested on a list of seventeen routes picked by hand: a new route
// that forgot its requireAdmin, or that was put outside the signed-in group, failed no
// test. Here every route the router has is asked as nobody, as an ordinary user and with
// an API key, and must answer as the class named for it below; a route that is not named
// fails, so a new one is given its class when it is made.
//
// ROXY_PRINT_ROUTES=1 prints every route with the class its answers make it.
var routeClasses = map[string]string{}

func TestEveryRouteAnswersAsItsClass(t *testing.T) {
	w := newAuthWorld(t)
	for _, line := range strings.Split(strings.TrimSpace(routeClassesList), "\n") {
		f := strings.Fields(line)
		if len(f) == 3 {
			routeClasses[f[0]+" "+f[1]] = f[2]
		}
	}
	type route struct{ method, path string }
	var routes []route
	if err := chi.Walk(w.h.(chi.Routes), func(method, path string, _ http.Handler, _ ...func(http.Handler) http.Handler) error {
		routes = append(routes, route{method, strings.TrimSuffix(path, "/")})
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	sort.Slice(routes, func(i, j int) bool { return routes[i].path+routes[i].method < routes[j].path+routes[j].method })
	fill := strings.NewReplacer("{id}", "zz", "{type}", "poster", "{n}", "0", "{index}", "0", "{hash}", "0123456789abcdef0123456789abcdef01234567",
		"{code}", "ABCDEF", "{app}", "tv", "{source}", "sonarr", "{tmdbId}", "1", "{itemId}", "item1", "{device}", "zz", "{kind}", "track", "{ref}", "zz", "{key}", "zz")
	n := 0
	ask := func(method, path, who string) int {
		n++
		body := ""
		if method != "GET" && method != "HEAD" {
			body = "{}"
		}
		// A route that waits for something to say (the remote's commands) has made its
		// decision about who may by then: it is not waited out.
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		r := httptest.NewRequestWithContext(ctx, method, path, strings.NewReader(body))
		r.RemoteAddr = fmt.Sprintf("10.%d.%d.%d:5000", n/60000, n/250%250, n%250+1) // no address's limit is reached
		r.Header.Set("Content-Type", "application/json")
		switch who {
		case "user":
			r.Header.Set("Authorization", "Bearer "+w.aliceTok)
		case "key":
			r.Header.Set("X-Api-Key", w.apiKey)
		}
		rec := httptest.NewRecorder()
		w.h.ServeHTTP(rec, r)
		// A 401 is the sign-in's refusal only with its own code: a handler's own 401 (a
		// wrong password at the login) is an answer to somebody let in.
		if rec.Code == 401 && !strings.Contains(rec.Body.String(), `"code":"unauthorized"`) {
			return 499
		}
		return rec.Code
	}
	refused := func(code int) bool { return code == 401 || code == 403 }
	seen := map[string]bool{}
	for _, rt := range routes {
		// Signing out ends the user the others are asked as; it is the user's own route.
		if rt.method == "OPTIONS" || rt.method == "CONNECT" || rt.method == "TRACE" {
			continue
		}
		key := rt.method + " " + rt.path
		seen[key] = true
		path := fill.Replace(rt.path)
		var got string
		if rt.path == "/v1/auth/logout" {
			got = "user"
			if ask(rt.method, path, "nobody") != 401 {
				got = "public"
			}
		} else {
			nobody, user, apiKey := ask(rt.method, path, "nobody"), ask(rt.method, path, "user"), ask(rt.method, path, "key")
			switch {
			case !refused(nobody):
				got = "public"
			case user == 403:
				got = "admin"
			case user == 401 && !refused(apiKey):
				got = "key"
			case !refused(user):
				got = "user"
			default:
				got = fmt.Sprintf("odd(nobody %d, user %d, key %d)", nobody, user, apiKey)
			}
			// Who else gets in with an integration's API key.
			if got != "public" && got != "key" && !refused(apiKey) {
				got += "+key"
			}
		}
		if os.Getenv("ROXY_PRINT_ROUTES") != "" {
			fmt.Printf("%-6s %-55s %s\n", rt.method, rt.path, got)
			continue
		}
		want, named := routeClasses[key]
		switch {
		case !named:
			t.Errorf("%s answers as %q and has no class: name it in routeClassesList (public, user, admin, key, or user/admin+key)", key, got)
		case want != got:
			t.Errorf("%s answers as %q, its class is %q", key, got, want)
		}
	}
	for key := range routeClasses {
		if !seen[key] {
			t.Errorf("%s is named in routeClassesList but the router has no such route", key)
		}
	}
	if len(seen) < 150 {
		t.Errorf("only %d routes walked: is the walk still seeing the router?", len(seen))
	}
}

// routeClassesList is every route with its class: method, route, class.
const routeClassesList = `
GET    /healthz                                public
GET    /v1/apps/{app}/download                 user
GET    /v1/apps/{app}/latest                   user
GET    /v1/apps/{app}/profile                  user
POST   /v1/auth/cookie                         user
DELETE /v1/auth/keys/{id}                      admin
GET    /v1/auth/keys                           admin
POST   /v1/auth/keys                           admin
POST   /v1/auth/login                          public
POST   /v1/auth/logout                         user
GET    /v1/auth/me                             user
GET    /v1/avatars/search                      user
GET    /v1/avatars/suggested                   user
GET    /v1/comments/{id}/replies               user
DELETE /v1/devices/{id}                        user
GET    /v1/devices                             user
POST   /v1/diagnostics/crash                   user
POST   /v1/diagnostics/start                   user
GET    /v1/discover/browse                     user
GET    /v1/discover/genres                     user
POST   /v1/discover/request                    user
POST   /v1/discover/requests/retry             admin
POST   /v1/discover/requests/{id}/approve      admin
POST   /v1/discover/requests/{id}/decline      admin
POST   /v1/discover/requests/{id}/replace      admin
POST   /v1/discover/requests/{id}/search       user
DELETE /v1/discover/requests/{id}              user
GET    /v1/discover/requests                   user
GET    /v1/discover/search                     user
GET    /v1/discover/tv/{tmdbId}/films          user
GET    /v1/discover/tv/{tmdbId}/season/{n}     user
GET    /v1/discover/{type}/{tmdbId}/details    user
GET    /v1/discover/{type}/{tmdbId}/images/hero user
GET    /v1/discover/{type}/{tmdbId}/page       user
GET    /v1/discover/{type}/{tmdbId}            user
GET    /v1/discover                            user
GET    /v1/home                                user
POST   /v1/ingest/{source}                     admin+key
GET    /v1/items/{id}/comments                 user
GET    /v1/items/{id}/details                  user
GET    /v1/items/{id}/extras                   user
GET    /v1/items/{id}/identify                 admin
POST   /v1/items/{id}/identify                 admin
GET    /v1/items/{id}/images/{type}/candidates admin
GET    /v1/items/{id}/images/{type}            user
PUT    /v1/items/{id}/images/{type}            admin
PUT    /v1/items/{id}/metadata                 admin
GET    /v1/items/{id}/next                     user
POST   /v1/items/{id}/refresh                  admin
GET    /v1/items/{id}/page                     user
GET    /v1/items/{id}/related                  user
GET    /v1/items/{id}/sections                 user
GET    /v1/items/{id}/similar                  user
GET    /v1/items/{id}                          user
GET    /v1/items                               user
POST   /v1/legal/accept                        user
GET    /v1/legal/privacy                       public
GET    /v1/legal/status                        user
GET    /v1/legal/terms                         public
POST   /v1/libraries/scan                      admin
GET    /v1/libraries                           user
GET    /v1/library/browse                      admin
POST   /v1/library/folders/{id}/accept-empty   admin
DELETE /v1/library/folders/{id}                admin
PATCH  /v1/library/folders/{id}                admin
GET    /v1/library/folders                     admin
POST   /v1/library/folders                     admin
GET    /v1/library/manage                      admin
POST   /v1/library/refresh                     admin
POST   /v1/library/scan                        admin
POST   /v1/link/start                          public
POST   /v1/link/{code}/approve                 user
GET    /v1/link/{code}/qr.png                  public
GET    /v1/link/{code}/wait                    public
GET    /v1/link/{code}                         user
DELETE /v1/listen/books/{id}                   user
DELETE /v1/listen/folders/{id}                 admin
DELETE /v1/listen/items/{id}/place             user
DELETE /v1/listen/next/{id}                    user
DELETE /v1/listen/shows/{id}/follow            user
GET    /v1/listen                              user
GET    /v1/listen/art/{key}                    user
GET    /v1/listen/export                       user
GET    /v1/listen/files/{id}                   user
GET    /v1/listen/find                         user
GET    /v1/listen/folders                      admin
GET    /v1/listen/items/{id}                   user
GET    /v1/listen/scan                         admin
GET    /v1/listen/shows/{id}                   user
GET    /v1/listen/shows/{id}/episodes          user
HEAD   /v1/listen/files/{id}                   user
PATCH  /v1/listen/choices/{id}                 user
POST   /v1/listen/books                        user
POST   /v1/listen/folders                      admin
POST   /v1/listen/import                       user
POST   /v1/listen/next                         user
POST   /v1/listen/scan                         admin
POST   /v1/listen/shows                        user
POST   /v1/listen/shows/{id}/refresh           user
PUT    /v1/listen/items/{id}/place             user
PUT    /v1/listen/next                         user
PUT    /v1/listen/shows/{id}/follow            user
DELETE /v1/manga/folders/{id}                  admin
GET    /v1/manga                               user
GET    /v1/manga/art/{hash}                    user
GET    /v1/manga/backs/{name}                  user
GET    /v1/manga/folders                       admin
GET    /v1/manga/scan                          admin
GET    /v1/manga/series/{id}                   user
GET    /v1/manga/shelf                         user
GET    /v1/manga/volumes/{id}                  user
GET    /v1/manga/volumes/{id}/pages/{n}        user
PATCH  /v1/manga/series/{id}/choices           user
POST   /v1/manga/folders                       admin
POST   /v1/manga/read                          user
POST   /v1/manga/scan                          admin
PUT    /v1/manga/volumes/{id}/progress         user
DELETE /v1/me/continue/{itemId}                user
DELETE /v1/me/favorite/{itemId}                user
POST   /v1/me/favorite/{itemId}                user
GET    /v1/me/history                          user
POST   /v1/me/password                         admin
DELETE /v1/me/played/{itemId}                  user
POST   /v1/me/played/{itemId}                  user
POST   /v1/me/playing                          user
GET    /v1/me/profiles/{id}/avatar             user
DELETE /v1/me/profiles/{id}                    user
PATCH  /v1/me/profiles/{id}                    user
GET    /v1/me/profiles                         user
POST   /v1/me/profiles                         user
POST   /v1/me/progress                         user
GET    /v1/me/resume                           user
GET    /v1/music/albums/{id}/download          user
GET    /v1/music/albums/{id}                   user
GET    /v1/music/albums                        user
GET    /v1/music/art/{hash}                    user
GET    /v1/music/artists/{id}                  user
GET    /v1/music/artists                       user
GET    /v1/music/discover/albums/{ref}         user
GET    /v1/music/discover/art/{key}            user
GET    /v1/music/discover/artists/{ref}        user
DELETE /v1/music/discover/gets/{id}            user
GET    /v1/music/discover/gets                 user
POST   /v1/music/discover/gets                 user
POST   /v1/music/discover/hide                 user
GET    /v1/music/discover/search               user
GET    /v1/music/discover/songs/{ref}/similar  user
GET    /v1/music/discover                      user
DELETE /v1/music/favorites/{kind}/{id}         user
POST   /v1/music/favorites/{kind}/{id}         user
DELETE /v1/music/folders/{id}                  admin
GET    /v1/music/folders                       admin
POST   /v1/music/folders                       admin
GET    /v1/music/genres                        user
GET    /v1/music/import/aliases                user
PUT    /v1/music/import/aliases                user
POST   /v1/music/import/match                  user
GET    /v1/music/import/matches                user
POST   /v1/music/import/takeout                user
DELETE /v1/music/import                        user
GET    /v1/music/import                        user
POST   /v1/music/playing                       user
GET    /v1/music/mixes/{id}                    user
GET    /v1/music/mixes                         user
GET    /v1/music/playlists/{id}/download       user
PUT    /v1/music/playlists/{id}/order          user
POST   /v1/music/playlists/{id}/remove         user
POST   /v1/music/playlists/{id}/tracks         user
DELETE /v1/music/playlists/{id}                user
GET    /v1/music/playlists/{id}                user
PATCH  /v1/music/playlists/{id}                user
GET    /v1/music/playlists                     user
POST   /v1/music/playlists                     user
GET    /v1/music/plays                         user
GET    /v1/music/radio                         user
GET    /v1/music/scan                          admin
POST   /v1/music/scan                          admin
GET    /v1/music/search                        user
POST   /v1/music/tracks/lookup                 user
GET    /v1/music/tracks/{id}/download          user
HEAD   /v1/music/tracks/{id}/download          user
GET    /v1/music/tracks/{id}/lyrics            user
POST   /v1/music/tracks/{id}/played            user
GET    /v1/music/tracks/{id}/stream            user
HEAD   /v1/music/tracks/{id}/stream            user
GET    /v1/music/tracks/{id}/waveform          user
GET    /v1/music/tracks/{id}                   user
GET    /v1/music/tracks                        user
GET    /v1/music/version                       user
GET    /v1/music/wrapped                       user
GET    /v1/music                               user
GET    /v1/people/{tmdbId}                     user
GET    /v1/requests                            admin
POST   /v1/segments/detect                     admin
GET    /v1/search                              user
GET    /v1/sessions/active                     admin
GET    /v1/sessions/commands                   user
POST   /v1/sessions/players/{device}/command   user
GET    /v1/sessions/players                    user
POST   /v1/sessions/state                      user
GET    /v1/settings/addresses                  admin
PUT    /v1/settings/addresses                  admin
POST   /v1/settings/arr/test                   admin
GET    /v1/settings/arr                        admin
PUT    /v1/settings/arr                        admin
GET    /v1/settings/fanart                     admin
PUT    /v1/settings/fanart                     admin
POST   /v1/settings/music-source/test          admin
GET    /v1/settings/music-source               admin
PUT    /v1/settings/music-source               admin
GET    /v1/settings/tmdb                       admin
PUT    /v1/settings/tmdb                       admin
GET    /v1/settings/trakt                      admin
PUT    /v1/settings/trakt                      admin
GET    /v1/settings/transcoding                admin
PUT    /v1/settings/transcoding                admin
POST   /v1/setup/admin                         public
GET    /v1/setup                               public
GET    /v1/showcase/{n}                        public
GET    /v1/showcase                            public
GET    /v1/sources/{id}/attachments/{index}    user
GET    /v1/sources/{id}/fonts                  user
GET    /v1/sources/{id}/remux/start            user
GET    /v1/sources/{id}/remux                  user
GET    /v1/sources/{id}/subtitles/{index}      user
GET    /v1/sources/{id}/token                  user
GET    /v1/sources/{id}/transcode              user
GET    /v1/sources/{id}/trickplay/{n}          user
GET    /v1/sources/{id}/trickplay              user
GET    /v1/sources/{id}                        user
GET    /v1/stream/{id}                         user
HEAD   /v1/stream/{id}                         user
GET    /v1/subtitles/fallback-font             user
GET    /v1/subtitles/stand-in-font             user
GET    /v1/subtitles/stand-ins                 user
POST   /v1/system/database/check               admin
GET    /v1/system/database                     admin
GET    /v1/system/process                      admin
GET    /v1/system/info                         public
GET    /v1/system/transcoding                  user
DELETE /v1/users/{id}                          admin
PATCH  /v1/users/{id}                          admin
GET    /v1/users                               admin
POST   /v1/users                               admin
GET    /v1/webhooks/events                     admin
POST   /v1/webhooks/{source}                   admin+key
`
