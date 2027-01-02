# Errors: every code, and what a client says

One table for every refusal and failure the server names, and the words Roxy's clients
show for each: the same words on the web, the phone and the TV. A client goes by the
`code`; the server's own `error` is a sentence for people and may change.

## The shape of an error

An error is JSON:

```json
{"error": "words for people", "code": "file_gone", "ref": "6004615f"}
```

| Field | When | What |
|---|---|---|
| `error` | always | A sentence for people. It never holds a key, a token, a path on the server's disk or an address of its network. |
| `code` | when a client may want to tell this answer from another of the same status | One of the codes below. It does not change. |
| `ref` | the server's own failures, a refused play, another service's failure | The reference the server's log has the real cause under (`docker logs roxy \| grep ref=6004615f`). Show it small under the words: "Reference 6004615f". |
| `reason` | `unauthorized` | Why this device was signed out, when the server knows (below). |
| `upstream` | `upstream_*` | Which service: `sonarr`, `radarr`, `tmdb`, `anilist`. |
| `detail` | `upstream_*`, to an admin only | The other service's own words, for the server's owner. |
| `limit`, `trackId`, `api` | `too_many_gets`, `in_library`, `client_too_old` | As their rows say. |

Headers:
- `X-Roxy-Code` and `X-Roxy-Ref` carry the `code` and the `ref` too, for a reader that
  sees no body: a `HEAD`, a player that only reads the status (WP-16).
- `Retry-After` (seconds) is on every refusal that asking again later can cure: wait that
  long, then ask again by yourself, a few times, before you say anything.

An answer that is not JSON (an HTML page) is not Roxy's: a proxy or another server
answered. Say the server cannot be reached, not what the page says.

A failure with no `code` (an older server, or a plain refusal such as "a profile name is
required"): show the server's `error` for a 4xx, and the `server_error` words for a 5xx.
A code a client does not know yet: show the server's `error`.

## How clients word them

The words below are what a person sees. `R` is the reference, shown small under the words
as "Reference R". Where a row says "quietly", the client asks again by itself after
`Retry-After` and says nothing unless that fails too. "The server's owner" is whoever runs
the server (an admin): an admin is shown the words an admin can act on where a row has
them.

### Signed in or not

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `unauthorized` | 401 | No sign-in, one the server does not know, or one it ended. With `reason` when it ended it (next table). | With no `reason`: "You're signed out. Sign in again." | Sign in again (the client keeps the user name typed). |
| `profile_gone` | 409, with `X-Roxy-Profile-Gone: 1` | The profile this device uses was deleted on another device. | "That profile no longer exists. Choose a profile." | Choose a profile ("Who's watching?"). |
| `client_too_old` | 426 | The app is older than this server takes (`api: {level, minClient}`). | "This app is too old for this server. Update the app." | Update the app. |
| `too_many_wrong_passwords` | 429, `Retry-After` | Too many wrong passwords at the sign-in or at Change password. | "Too many wrong passwords. Try again in {wait}." ({wait} from `Retry-After`) | Wait, and check the password. |
| `link_expired` | 404 | A sign-in code the server does not know: it lived its ten minutes, was used, or the server restarted. | TV: "That code expired. Here's a new one." (the TV asks for a new code by itself). Phone and web: "This code has expired. Ask the TV for a new one." | Use the new code. |
| `setup_code` | 403 | First-time setup with a wrong setup code. | The server's `error` (it says where the code is). | Find the code in the server's log. |

The `reason` of `unauthorized`:

| `reason` | When | What a client says |
|---|---|---|
| `removed` | Signed out from Devices on another device, or by an admin. | "This device was signed out from another device. Sign in again." |
| `password` | The account's password was changed or reset. | "You were signed out because the password was changed. Sign in with the new password." |
| `idle` | Nobody used this device for six months. | "You were signed out because this device wasn't used for six months. Sign in again." |
| `signed_out` | This device signed itself out (another tab, a second copy of the app). | "You signed out on this device. Sign in again." |
| `account_disabled` | An admin turned the account off. | "This account has been turned off. Ask the server's owner." |
| `account_deleted` | An admin deleted the account. | "This account no longer exists on this server." |

A reason is kept 30 days; after that the device gets `unauthorized` with none.

### The server's own failures

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `server_error` | 500 | Something of the server's own failed (its database, its disk, a program it runs, a handler that panicked). The log has what, under `ref`. | "Roxy had a problem{ doing X}. Try again in a moment." + "Reference R" | Try again; if it goes on, give the owner the reference. |
| `disk_full` | 500 | The server's disk is full: nothing can be saved. | "The server's disk is full, so this wasn't saved. The server's owner needs to make room." + "Reference R" | Tell the server's owner. |
| `busy` | 500 (its database held by another program) or 429 (too many sign-in codes waiting), `Retry-After` | The server cannot take this right now. | Quietly; then "Roxy is busy. Try again in a moment." | Try again later. |

### Busy and limits that pass

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `rate_limited` | 429, `Retry-After` | More calls than the limit a second (also the diagnostics reports). | Quietly; then "Roxy is getting too many requests from this device. Try again in a moment." | Wait. |
| `too_many_at_once` | 429, `Retry-After` | The device (or the account) has as many requests under way as it may. | Quietly; then as `rate_limited`. | Wait. |
| `body_timeout` | 408 | A piece of an imported history stopped arriving before its end. | Quietly sends that piece again; then "The upload stopped. Try again." | Try again. |
| `poll_replaced` | 409 | A newer "Play on" poll of this device took this one's place. | Nothing (the player polls again after a moment). | Nothing. |
| `check_running` | 409 | A check of the database is already running. | "A check of the database is already running." | Wait for it. |

### Playing a video or a song

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `file_gone` | 404 | The file is no longer on the server, or the library no longer has this video (it was replaced or removed). | "This video is no longer on the server." (a song: "This song is no longer on the server.") No "Try again". | Go back; the library has the new copy if it was replaced. |
| `file_replaced` | 403 | Another file is under this one's name by now, and the media token was made for the old one (it was replaced while it played). | Quietly: a new token, the item read again (its tracks and length are the new file's), and the new file opened at the same place, with "This video was replaced on the server. Playing the new file." | Nothing. |
| `file_unreadable` | 403 | The file is there and the server cannot read it, or it lies outside the media folders. | "The server can't read this file. The server's owner can see why." + "Reference R" | Tell the server's owner. |
| `not_media` | 415 | What is in the file's place is not a video or a song (a program, an archive). | "This file isn't a video or a song any more. The server's owner can see why." + "Reference R" | Tell the server's owner. |
| `conversions_full` | 503, `Retry-After` | Every place for a conversion (or a remux) is taken by other viewers. | Quietly; then "The server is converting as many videos as it can. Try again when one ends, or choose Original quality." | Wait, or play the original. |
| `too_many_conversions` | 429, `Retry-After` | This device starts conversions faster than a player does. | Quietly; then "This device started too many videos at once. Wait a moment." | Wait. |
| `conversions_busy` | 429, `Retry-After` | As many song conversions are waiting as may. | Quietly; then play the song's own file: "Playing the original file: Roxy is busy converting." | Nothing. |
| `cannot_convert` | 500 | The song cannot be converted (asking again gets the same answer). The log has why, under `ref`. | "This song can't be converted, so its original file plays." | Nothing. |
| `waveform_busy` | 503, `Retry-After` | The song's shape cannot be made now. | Nothing: a plain seek bar. | Nothing. |
| `downloads_busy` | 429, `Retry-After` | As many archives are being sent as may be. | "Too many downloads are under way. Try again when one has finished." | Wait. |

The server logs `file_gone`, `file_replaced`, `file_unreadable`, `not_media`, `conversions_full` and
`too_many_conversions` with their `ref`, as `play refused` (`docker logs roxy | grep "play
refused"`): once a minute for the same device and address, so a player that tries again
and again gets the reference of that one line. An app that could not start a video
says so in its start report (`POST /v1/diagnostics/start` with `failed`, the code or its
own word for why, and `ref`, the refusal's reference), which goes to the same log.

### Not set up

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `discover_not_set_up` | 503 | The server has no TMDB key: Discover, its requests and their settings. | "Discover isn't set up on this server yet." An admin: "Discover needs a TMDB key: add one under Account → Server." | The owner adds a TMDB key. |
| `requests_not_set_up` | 412 | No Sonarr (series) or Radarr (films) to send a request to. | "Requests aren't set up on this server yet." An admin: "Connect Sonarr and Radarr under Account → Server." | The owner connects them. |
| `no_source` | 404 | No music source is set up (Music Discover). | "Music Discover isn't set up on this server." | The owner sets a music source up. |

### Another service

The server asked another service and it let the request down. Never the server's own
failure: the server's owner looks at that service, not at Roxy.

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `upstream_away` | 502 | The service did not answer: its address, the network, a timeout. `upstream` names it. | "{Service} isn't answering. Try again later." + "Reference R". An admin: "{Service} isn't answering. Check its address under Account → Server." | Try again later; the owner checks the service. |
| `upstream_key` | 502 | The service refused the server's key. | "{Service} refused the server's key. The server's owner needs to enter it again." An admin: the same, and where. | The owner enters the key again. |
| `upstream_error` | 502 | The service answered with an error of its own, or with something the server could not read. | "{Service} couldn't do this. The server's owner can see why." + "Reference R". An admin: the server's `error`, and `detail`. | Tell the owner; an admin reads `detail`. |
| `source_away` | 502 | The music source did not answer. | "The music source isn't answering. Try again in a moment." | Try again later. |
| `source_key` | 502 | The music source refuses the server's key. | "The music source refuses the server's key. The server's owner needs to fix it." | The owner fixes the key. |
| `source_later` | 503, `Retry-After` | The music source is holding back for now. | "The music source is holding back for now. Try again later." | Try again later. |
| `not_a_source` | 502 | Something answers at the music source's address, but not as a music source does (Account page test). | The server's `error`. | The owner checks the address. |
| `source_cannot` | 501 | The music source cannot do that. | "The music source can't do that." | Nothing. |
| `trakt_key` | 400 | The key typed for comments is not a Trakt Client ID, or Trakt refuses it. | The server's `error`. | Enter the Client ID again. |

{Service} is `upstream` as people write it: Sonarr, Radarr, TMDB, AniList; with no
`upstream`: "A service the server uses".

A failed Discover request keeps the request app's own words as its `error` for admins.
Everyone else reads "The request could not be sent. The server's owner can see why
(reference R).", and every reader gets the reference as the request's `errorRef`.

### Limits of what is saved

| Code | Status | When | What a client says |
|---|---|---|---|
| `too_many_profiles` | 400 | The account has as many profiles as one may (6). | "An account has at most 6 profiles. Remove one to add another." |
| `not_a_title` | 400 | Only a show or a film can be on the Watchlist. | "Only a show or a film can be on the Watchlist." |
| `too_many_ids` | 400 | More than 1000 ids in one request. | The server's `error`. |
| `too_many_songs` | 400 | More songs in one playlist request than a playlist holds. | "That's more songs than a playlist holds." |
| `too_many_playlists` | 400 | The profile has 500 playlists. | "You have as many playlists as a profile can have. Delete one to make another." |
| `playlist_full` | 400 | The playlist would hold more than 10 000 entries. | "That playlist is full." |
| `playlists_full` | 400 | The profile's playlists would hold more than 100 000 entries together. | "Your playlists are full. Remove some songs first." |
| `too_many_entries` | 400 | More than 5000 entries of an imported history in one request. | The server's `error`. |
| `import_full` | 400 | The profile keeps 500 000 entries of imported history. | "That's as much listening history as a profile keeps." |
| `too_many_aliases` | 400 | The profile has said 1000 names of its imported history are artists. | The server's `error`. |
| `unknown_artist` | 404 | The artist a name of the imported history is said to be is not in the library. | "That artist isn't in the library." |
| `unknown_time_zone` | 400 | The time zone a year in music is asked in has no such name. | The server's `error`. |

### Music Discover

| Code | Status | When | What a client says |
|---|---|---|---|
| `in_library` | 409 | That song is already in the library (`trackId`). | "That song is already in your library." (play it) |
| `too_many_gets` | 429 | `limit` is `at_once` (as many songs are being fetched as may be) or `per_day`. | The server's `error`. |
| `unknown_song` | 404 | The suggestion is not known any more. | "That suggestion isn't there any more. Open Discover again." |
| `too_many_hidden` | 409 | As many suggestions are hidden as can be. | "That's as many suggestions as can be hidden." |
| `not_found` | 404 | No such get, or the music source does not know that; also a path the server does not serve (`/v1/…` and the web's). | The server's `error`. |

### Podcasts and audiobooks

What is heard is fetched from its own server, which may let Roxy down: never the server's
own failure (`listen.md`).

| Code | Status | When | What a client says | What a person can do |
|---|---|---|---|---|
| `listen_address` | 400 | What was typed is not an address. | "That isn't an address. A podcast's looks like https://example.com/feed.xml." | Type the feed's address, or find the podcast by its name. |
| `listen_no_podcast` | 422 | What is at the address is no podcast's feed (a web page, as a rule). | "There's no podcast at that address." | Look for the feed's own address. |
| `listen_gone` | 404 | The podcast's server says it does not have that, or not any more. | "Its server doesn't have this any more." | Nothing. |
| `listen_locked` | 422 | The podcast's server asks for a sign-in or refuses Roxy. | "Its server doesn't let Roxy in. If it's a paid podcast, its address may have changed." | Take the feed's address from the podcast's own page again. |
| `listen_too_large` | 422 | A feed or an episode is larger than the server takes. | "What's at that address is too large." | Nothing. |
| `listen_away` | 502 | The podcast's server (or the library of free books) did not answer, or failed. | "Its server isn't answering. Try again in a moment." | Try again later. |
| `listen_no_sound` | 422 | What was sent for an episode is not sound the server knows. | "What its server sends can't be played." | Nothing. |
| `listen_book_gone` | 404 | The library of free books does not have that book any more. | "That book isn't there any more." | Choose another. |
| `listen_no_list` | 422 | The file sent is not a list of podcasts (OPML). | "That isn't a list of podcasts. Another app calls it an OPML file." | Export the list from the other app again. |

## For whoever adds a code

A new code goes into this table, in the same commit: `TestEveryCodeIsInTheTableOfWords`
(`server/internal/api`) fails on a code the server writes that is not here, and on one
here that it does not write. Write it as a constant, or as the literal third argument of
`writeErrorCode`. The words of the "What a client says" column are the clients' (the
web's `api/words.ts`, the app's `api/ErrorWords.kt`, which `ErrorWordsTableTest` holds to this table): change them here first.
