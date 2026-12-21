package arr

import "strings"

// Error is a failure to get what was asked of Sonarr or Radarr. Its text is what it
// always was: the log and the server's owner read it, and it names what the owner needs
// (the address asked, the app's own words, a path on its disk). Kind says which of a few
// it is, so that everyone else can be told "Sonarr is not answering" in its place, never
// an address of the home network or a folder of the media disk (docs/api/errors.md).
type Error struct {
	App     string // the client's name: "sonarr" or "radarr"
	Kind    string // KindAway, KindKey, KindRefused or KindUnreadable
	Status  int    // KindRefused: the app's HTTP status
	Message string // KindRefused: the app's own words, one line ("(no details)" when it gave none)
	text    string
	err     error
}

// The kinds of Error.
const (
	KindAway       = "away"       // nothing answered: the address, the network, a timeout
	KindKey        = "key"        // it answered, and refused the API key
	KindRefused    = "refused"    // it answered with an error of its own
	KindUnreadable = "unreadable" // it answered with something that is not what it said it would
)

func (e *Error) Error() string { return e.text }
func (e *Error) Unwrap() error { return e.err }

// Title is the app's name as a person writes it: "Sonarr".
func (e *Error) Title() string { return Title(e.App) }

// Title is a client's name as a person writes it ("sonarr" -> "Sonarr").
func Title(app string) string {
	if app == "" {
		return ""
	}
	return strings.ToUpper(app[:1]) + app[1:]
}
