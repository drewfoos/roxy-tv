package api

import (
	"errors"
	"log/slog"
	"net"
	"net/http"
	"net/url"

	"github.com/roxy-media/roxy/server/internal/arr"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/fault"
)

// The codes of another service the server asked that let it down (docs/api/errors.md):
// Sonarr, Radarr, TMDB, AniList. Never the server's own failure (server_error), whose
// owner looks at the server; for these the owner looks at the other service.
const (
	codeUpstreamAway  = "upstream_away"  // it did not answer: its address, the network, a timeout
	codeUpstreamKey   = "upstream_key"   // it answered, and refused the server's key
	codeUpstreamError = "upstream_error" // it answered with an error of its own, or with nothing readable
)

// upstreamOf says whether err is a failure of another service the server asked, and
// which (app: "sonarr", "radarr", or "" when only the connection says so) and of what
// kind (arr.KindAway, KindKey, KindRefused, KindUnreadable).
func upstreamOf(err error) (app, kind string, ok bool) {
	var ae *arr.Error
	if errors.As(err, &ae) {
		return ae.App, ae.Kind, true
	}
	var ue *url.Error
	var oe *net.OpError
	var de *net.DNSError
	if errors.As(err, &ue) || errors.As(err, &oe) || errors.As(err, &de) {
		return "", arr.KindAway, true
	}
	return "", "", false
}

// upstreamFailed answers a request that another service let down: 502 with the kind's
// code, the service's name (`upstream`) and a reference; the service's own words go to the
// log under the reference. Its words are for anyone: "Sonarr is not answering", never
// the address asked (a home network's), the network's own error or a path on the media
// disk, which a request app's refusal can name. The server's owner (an admin) gets that
// text too, in `detail`, and a refusal's own reason in the words: it is the owner's to
// act on (EC-5, EC-6; D2: the raw text is for the log and the admins).
func upstreamFailed(w http.ResponseWriter, r *http.Request, err error) {
	app, kind, _ := upstreamOf(err)
	ref := fault.Ref()
	if r.Context().Err() == nil {
		slog.Warn("request failed: another service let it down", "ref", ref, "route", routeOf(r), "upstream", app, "kind", kind, "err", err)
	}
	p := auth.PrincipalFrom(r.Context())
	admin := p != nil && p.IsAdmin
	name := arr.Title(app)
	if name == "" {
		name = "A service the server uses"
	}
	owner := " The server's owner can see why (reference " + ref + ")."
	var code, words string
	switch kind {
	case arr.KindKey:
		code, words = codeUpstreamKey, name+" refused the server's API key."
		if admin {
			words += " Enter its key again under Account → Server."
		} else {
			words += owner
		}
	case arr.KindRefused, arr.KindUnreadable:
		code, words = codeUpstreamError, name+" could not do this."
		var ae *arr.Error
		if admin && errors.As(err, &ae) && kind == arr.KindRefused && ae.Message != "" && ae.Message != "(no details)" {
			words = name + " refused this: " + ae.Message
		} else if kind == arr.KindUnreadable {
			words = name + " answered with something the server could not read."
		}
		if !admin {
			words += owner
		}
	default:
		code, words = codeUpstreamAway, name+" is not answering."
		if admin {
			words += " Check its address under Account → Server, and that the server can reach it."
		} else {
			words += " Try again later." + owner
		}
	}
	body := map[string]any{"error": cleanError(words), "code": code, "ref": ref}
	if app != "" {
		body["upstream"] = app
	}
	if admin {
		body["detail"] = cleanError(err.Error())
	}
	fault.Write(w, http.StatusBadGateway, body)
}
