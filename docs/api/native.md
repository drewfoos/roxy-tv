# Roxy native API (v1)

The API Roxy's own clients (Roxy TV app, Roxy Web) speak. It is deliberately small and
lenient: clients read the fields they need and ignore the rest, so the server can add fields
without breaking anyone. JSON, camelCase, ISO-8601 times, milliseconds for durations.

There is no Jellyfin-compatible surface any more (ADR-0008): Roxy's clients, Discover and
the Sonarr / Radarr webhooks all use this API.

## Auth

| Method | Path | Body / result |
|---|---|---|
| POST | `/v1/auth/login` | `{username, password, client, device, deviceId, version}` -> `{token, user: {id, name, isAdmin}, deviceId}` |
| GET | `/v1/auth/me` | `{id, name, isAdmin}` or `{apiKey: true, isAdmin: true}`. When the server knows more than one address of its own (`ROXY_ADVERTISE_URL`, plus `ROXY_OTHER_URLS` or the list saved under *Server addresses* below), also `addresses` (every URL this server answers at) and `serverId`: the app uses whichever address answers with that id. `comments: true` when the server shows episode comments ([comments.md](comments.md)): clients have the section only then. `musicDiscover: true` when a music source is set up and has answered ([music-discover.md](music-discover.md)): clients show music Discover only then |
| POST | `/v1/auth/logout` | revokes the calling device token, clears the media cookie, 204 |
| POST | `/v1/auth/cookie` | sets the media cookie `roxy_media` (HttpOnly, SameSite=Strict, Path=/v1, a year), 204; for Roxy Web, whose `<img>` and `<audio>` cannot send a header. Needs a device token: an API key, a media token or the cookie itself gets 403 / 401 |

- The cookie is **not the token**: its value is signed for the sign-in it was asked by and is
  refused as a Bearer token. It opens these routes and no other, for **GET and HEAD**:
  `/v1/items/{id}/images/{type}`, `/v1/me/profiles/{id}/avatar`,
  `/v1/sources/{id}/trickplay/{n}`, `/v1/music/art/{hash}`, `/v1/music/tracks/{id}/stream`,
  and what a browser saves by going to an address: `/v1/music/tracks/{id}/download`,
  `/v1/music/albums/{id}/download`, `/v1/music/playlists/{id}/download`.
  Everything else, and every change, needs the Bearer header (a video's address carries a
  media token, `?mt=`). It ends when its device is signed out. Why: a browser sends a cookie
  to every port of its host, so it must not be worth a whole account (docs/SECURITY.md).
- A failure of the server's own is `500 {"error": "...", "ref": "<8 hex>"}`: the text names the
  reference and nothing of what failed, which is in the server's log under `ref=`.
- A device with 64 requests already under way, or an account with 192 on all its devices,
  has the next wait for one of them to end, up to two seconds (a page that asks for more
  pictures than that at once loses none of them), and then gets `429` with `Retry-After`.
  At most 256 of a device's requests wait; one more is `429` at once.

- The token is an opaque 64-hex device token, stored hashed (SHA-256).
- Send it as `Authorization: Bearer <token>`. Media URLs a player fetches on its own carry
  a media token instead (`GET /v1/sources/{id}/token`, then `?mt=<token>`, or the header
  `X-Roxy-Media-Token`, which keeps it out of a player's log): one source, 24 hours, only
  its stream / transcode / remux / subtitles / attachments / trickplay. It is for the file
  that was there when it was made: replaced under its own name since, the file is refused
  with 403 (`file_replaced`), and a new token opens the new one (a player reading on would
  get half of each). See "Third-party clients" at the end.
- Passwords are bcrypt (cost 12). Wrong passwords are throttled per account and per address:
  5 free misses in 15 minutes, then 429 with `Retry-After` (30 s, doubling to 15 min).
- Integration API keys (`/v1/auth/keys`, for the arr webhooks) open `/v1/webhooks/*` and
  `/v1/ingest/*` and nothing else, as `X-Api-Key` or `?api_key=`; anywhere else a key is
  as good as none (401).
- Unauthenticated calls to anything but `system/info` and `auth/login` get
  `401 {"error": "...", "code": "unauthorized"}`, with `reason` when the server ended
  this device's sign-in itself (signed out from another device, a password changed, six
  months unused: [errors.md](errors.md)).
- Every error's codes, headers (`X-Roxy-Code`, `X-Roxy-Ref`, `Retry-After`) and the words
  clients show for each are in [errors.md](errors.md).

## Finding the server

Clients list servers on the login screen two ways at once: a UDP broadcast of the text
`who is roxy?` to port 8096, which the server answers with
`{id, name, product: "roxy", version, port, address, advertised}` (the client builds the
URL from the reply's source address and `port` unless `advertised` is true, when
`address` is `ROXY_ADVERTISE_URL`), and an HTTP sweep of the phone's subnet reading
`GET /v1/system/info` on 8096 and keeping replies whose `product` is `roxy`. The sweep
is the fallback for networks that drop broadcasts (Docker bridge, Wi-Fi client isolation).

## More like this

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/items/{id}/similar` | `{items: [Discover Item]}`: TMDB's recommendations for a library title (its "similar" list when there are none), library titles marked; empty when TMDB does not know the title. Kept in the database: read from TMDB once, and again behind the answer when it is over a week old. |

## People

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/people/{tmdbId}` | TMDB's person: `{tmdbId, name, biography, birthday, deathday, placeOfBirth, knownFor, photo, homepage, imdbId, credits: [Discover Item + character]}`. Credits are one per title, best known first; `libraryItemId` marks what the library has. Cached an hour. The cast on `/items/{id}/details` carries `tmdbId` to link here. |

## Sessions ("Play on")

The phone picks a player signed in to the same login and the server relays commands to
it; the player plays with its own engine (the TV app: libmpv + libass). In memory only.

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/sessions/commands?name=&client=&wait=&caps=` | A player's long poll: `{command}` or 204 after `wait` s (25 max). Polling keeps it listed; 60 s without a poll drops it. A device's newer poll ends its older one, which is answered `409 {"error": ..., "code": "poll_replaced"}` (wait a moment before polling again): commands go to the newest poll only, so a player whose network changed gets them on its new connection, not on the one it left (a command sent before its new poll came can still be lost with the old connection; the sender's handover confirms itself). `caps` (comma-separated, up to 8) says what it supports beyond the basics: `handoff` = it reports a play command's `handoff` back in its state. The server itself answers `{command: {type: "watchState"}}` when the profile the poll is for had something finished, marked (watched, unwatched, Watchlist) or taken off Continue Watching on another device: read Home and the lists again. Nudges do not pile up (one waits at most) and are not sent for plain progress reports; a player that does not know the word passes it by. |
| POST | `/v1/sessions/state` | `{itemId, title?, positionMs, paused, seq?, handoff?, handoffError?}`; `handoff` = the id of the handed-over play this player answered for this item, sent once playback has really started (the playback clock moving, a requested position reached), or with `handoffError` when it could not play it. Known limit: the clock also moves for audio alone, so a file whose video the player cannot decode but whose audio plays still counts as started (kept so, as audio-only playback is legitimate once music is supported); empty `itemId` = stopped. `seq` is the player's increasing number for its reports: one not newer than the last accepted is ignored (reports can overtake each other); omitted = always accepted |
| GET | `/v1/sessions/players` | `{players: [{deviceId, name, client, lastSeen, nowPlaying?, caps?}]}`, the login's other players. What a player says of itself is kept to a length, since other devices are shown it: `name` (and a command's `from`) 128 characters, `client` 64, `nowPlaying.title` and `handoffError` 256, `handoff` 64. A player that stopped polling is forgotten within a minute or two of going stale. |
| POST | `/v1/sessions/players/{device}/command` | `{type, itemId?, positionMs?, fromStart?, handoff?, seconds?, from?}`; `handoff` (on play) is an id the sender picks; a player with the `handoff` cap reports it back once it plays for it, which is how a handover is confirmed; `type` = play, pause, resume, toggle, seek, seekBy, next, stop. 202, or 404 when not connected |
| GET | `/v1/sessions/active` | Admin. `{sessions: [{id, kind, state, positionMs, durationMs, ageMs, startedAt, item?, track?, listen?, user, profile, device: {name, client, version, network}, play}], converting, convertingMax, encoder}`: everything playing from the server right now, every login's. `kind` is `video` (with `item`) `music` (with `track`, a music track as in `docs/api/music.md`) or `listen` (with `listen`, an episode of a podcast or a book as in `docs/api/listen.md`); a device can have one to watch and one to hear (a film left paused, and music), and the `id` of the one it hears ends in `:music`. `profile` is `{id, name, hasAvatar?, avatarKey?}`: ask for its picture only when it has one. `state` = playing or paused; `ageMs` is how long ago the position was reported. `play` = `{method, reason?, sending, container?, bitrate?, video?, audio?, subtitle?, subtitlesOff?}`; `method` is direct, remux or transcode, or for a song direct or convert (sent in another format than its file's; `audio.to` says which) (empty when no stream request has been seen); a track with `to` is converted, one without goes out as it is in the file. Built from progress reports, the players' state (`/v1/me/playing`, and `/v1/music/playing` for music) and the stream requests; held in memory. Device addresses are never included. |

`play` resumes from the saved position; a sender handing over mid-episode sets
`positionMs`, which the player saves first. `positionMs` or `fromStart: true` is a position the sender chose: a player that already has that item open jumps there instead of carrying on. Commands need a device login (not an API key). A command the player has not picked up within 30 s is dropped, and a player that comes back after going stale (60 s without a poll) starts with an empty queue, so nothing sent while it was away runs later.

## Library

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/system/info` | `{product: "roxy", id, name, version, api: {level, minClient}}` (see Compatibility); public, and what the login screen's network sweep reads |
| GET | `/v1/libraries` | `{libraries: [{id, name, kind, root, animeMode}]}` |
| POST | `/v1/libraries/scan` | async full rescan, 202 |
| GET | `/v1/library/manage` | admin: `{scanning, lastScanAt?, lastScanError?, titles, queue}`. `lastScanError` names each library the last full scan failed on (the others were still scanned); gone after a clean scan |
| GET | `/v1/items` | `{items: [Item], total}`; query below |
| GET | `/v1/items/{id}` | Item with `mediaSources`, each with its `chapters` (see Chapters) |
| GET | `/v1/sources/{id}` | MediaSource, with its `chapters` |

`/v1/items` query: `type=episode,movie,series,season` · `parent=<id>` · `recursive=1` ·
`library=<id>` · `sort=date_created|title|index` · `desc=1` · `limit` · `offset` ·
`include=sources` (attach `mediaSources` to each item).

Item: `{id, guid, libraryId, type, parentId?, title, sortTitle?, year?, overview?,
indexAired?, seasonAired?, indexAbsolute?, watchOrder?, runtimeMs?, providerIds?, dateCreated,
dateModified, seriesId? + seriesTitle? (episodes, list views), mediaSources?}` plus the
metadata, `images` and `userData` fields described below.

In a `/v1/items` list `sortTitle` is the key titles are ordered by: lower case, no accents,
no leading article ("The", "A", "An" followed by a space), every run of digits ten long
(an .nfo's sort title, where there is one, in the title's place). Order a list by it as
text; `sort=title` does, for a list that is read whole.

**The order a series is watched in.** An episode carries `watchOrder` (a number) when it
is asked for by itself or in a list of one show's episodes (a season's, or the whole
show's): its place in the order of watching, which is the season list
(`/v1/items/{id}/sections`) read from the top. Season 1's episodes, the OVAs that came out
before season 2, season 2, and so on; the specials at the list's foot (shorts, recaps,
undated ones, ones the library has no file of) after everything. A special whose `.nfo`
places it (before an episode, before or after a season) is exactly there. **A player's
"next episode" is the next playable episode by `watchOrder`**, not by season and number:
sort the show's episodes by it. The number says where an episode belongs, not how many
come before it, so it stays the same when episodes are added and may be kept (with a
download) and compared with numbers read later. Where any episode of a list has none (an
older server), sort by season with season 0 last, then by number.

The server's own answers follow the same order: Continue Watching offers, after a
finished episode, the next one in it (never one of the specials at the foot), and
`/v1/items/{series}/next` (what a show's Play means) goes on in it after the last
episode watched.

MediaSource: `{id, itemId, name?, container?, size, durationMs, bitrate?, versionLabel?,
isPrimary, parts[], streams[], attachments[], incomplete?, playableMs?}`. Streams carry `type` (`video|audio|subtitle`),
`codec`, `profile?`, `bitDepth?`, `width?`, `height?`, `fps?`, `displayRate?`, `variableRate?`, `rangeType?`
(`SDR|HDR10|HDR10+|HLG|DV`), `language?`, `detectedLanguage?`, `title?`, `isDefault`, `isForced`, `isExternal`,
`isTextFormat`. Attachments carry `index`, `filename`, `mime?`.

**A file cut short.** `incomplete: true` says the file ends before its own header says
(an interrupted copy, a download kept before it finished): a Matroska whose Segment runs
past the end of the file, an MP4 whose media box does. `playableMs` is then how far it
plays (the last cluster's last block, the last whole video sample), absent when that
could not be told; `durationMs` stays what the header says. A player that reaches the end
of such a file's bytes has reached its end: not a dropped connection to retry. The
server's own conversions and seek previews go no further than `playableMs`. Neither
field is there for a whole file, nor for one read before the server looked (it reads
every file again by itself after an upgrade, in the background).

**A video's display rate.** `fps` is the rate the file declares (its average): a Matroska
file whose frame duration was written in whole milliseconds declares 23.81 for 23.976
(29.97 as 30.303, 59.94 as 58.824). `displayRate` is the rate a display should be set to,
worked out by the server when it read the file: a standard rate (23.976 =
24000/1001, 24, 25, 29.97, 30, 47.952, 48, 50, 59.94, 60, 100, 119.88, 120) when the
file's statistics (Matroska `NUMBER_OF_FRAMES` over `DURATION`), its declared rate or the
times of its first 20 seconds of frames say so; else the rate its frames come at (a file
truly 42 ms a frame is 23.81). `variableRate: true` says the frames come at no one rate
(a file of 23.976 and 29.97 parts cut together, or one whose average over its whole
length is another rate than its start's): ask for no display mode. Neither is there for a
file read before the server worked them out (it reads every file again by itself after
an upgrade, in the background), nor for a stream that declares no rate: a player falls
back on its own reading then.

`detectedLanguage` (ISO 639-2/B) is sniffed from the text of subtitle tracks at ingest.
Clients should trust it over `language`: release groups mislabel tracks (two "Dialogue"
tracks both tagged `eng`, one of them Spanish, was found in the first real file tested).
It is absent for bitmap subtitles and for tracks too short to classify.

## Media

| Method | Path | Notes |
|---|---|---|
| GET/HEAD | `/v1/stream/{sourceId}` | the file, HTTP ranges honoured (`206`). `attachments=apart`: a Matroska file as a player reads it in one pass (see "The player's view of a Matroska file" below). Any other file, and a Matroska file with nothing to hide, is sent as it is, so every stream may be asked for this way. A player given this gets the fonts from `/fonts` below (mpv: as `sub-fonts-dir`). |
| GET | `/v1/sources/{id}/fonts` | `{"fonts": [{index, filename, size, sha256}]}`: the source's attachments that are fonts, by their content, so a client keeps each font once for every file that carries it. Each is served by the address below. |
| GET | `/v1/sources/{id}/attachments/{index}` | attachment bytes (fonts), extracted eagerly at scan; gzipped for a client that accepts it and asks for the whole font (about half the bytes) |
| GET | `/v1/sources/{id}/subtitles/{index}` | text subtitle track, always as UTF-8: a file that is UTF-8 byte for byte; one that is not is read as UTF-16 by its mark, else in the code page of the track's language (its tag, else `detectedLanguage`: Windows-1251 for Russian, CP949 for Korean, Shift JIS for Japanese, GBK/Big5 for Chinese, …), else as Windows-1252. Packed (`Content-Encoding: gzip`) for a client that says it accepts that, or that asks with `?packed=1` (a player that unpacks but does not say so; `Range: bytes=0-` is the whole file there); a request for a part, or with `If-Modified-Since`, gets the file as it is |
| GET | `/v1/subtitles/fallback-font?script=` | a font for the letters a renderer with only its own fonts lacks (the web's libass), by script: `cjk` (Chinese, Japanese, Korean; the default when no `script` is given), `arab` (Arabic), `thai` (Thai). Its family name is in `X-Roxy-Font-Family`. 404 when the server has none for the script, 400 for a script it does not know. The image has Droid Sans Fallback, Noto Sans Arabic UI and Noto Sans Thai UI |
| GET | `/v1/subtitles/stand-ins` | the fonts the server stands in for families a styled subtitle names and its file does not carry (the app's fontconfig aliases are the same table): `{"generic": "Liberation Sans", "standIns": [{"family": "Liberation Serif", "for": ["times new roman", "times", "serif", "georgia", "cambria"], "faces": ["regular", "bold", "italic", "boldItalic"]}, …]}`, only what this server has (a family without its regular face is left out); `generic` stands in for every family not named (absent when the server lacks it). The image has Liberation Sans, Serif and Mono, Carlito, DejaVu Sans and Wine's Tahoma, and as themselves the families the app has fonts of its own for: Roboto (its Thin, Light, Medium and Black each a family of its own, as Android finds them by full name) and the app's own Lato, Cabin, Open Sans and Open Sans SemiBold |
| GET | `/v1/subtitles/stand-in-font?family=&face=` | one face of a stand-in (`face`: `regular`, the default, `bold`, `italic`, `boldItalic`), its family in `X-Roxy-Font-Family`. 404 when the server does not have that face, 400 for a family or face not in its table |
| GET | `/v1/sources/{id}/transcode?height=&bitrate=&start=` | the source re-encoded, as a Matroska stream (see Transcoding). `light=1`: for a slow or a metered connection (see "Light streams" there). `attachments=apart`: no attachments in it (the player has the fonts from `/fonts` below, as for the file itself). `web=1` (Roxy Web) carries one audio track (`audio=<stream index>`, else the first) in a browser codec, no subtitles, and counts time from `start` (see "A browser stream's clock"); with `web=1`, `container=mp4` sends fragmented MP4 instead of Matroska (see "Streams for browsers"). |
| GET | `/v1/sources/{id}/remux?audio=&start=` | the video copied untouched with one audio track (`audio` = the track's stream index; AC3, E-AC3, DTS, TrueHD and PCM become AAC, the rest are copied), as Matroska with a clock of its own (see "A browser stream's clock"). For browsers, which cannot switch MKV audio tracks or decode those codecs. `container=mp4` sends fragmented MP4 instead (see "Streams for browsers"). Eight at a time, then 503. |

### The player's view of a Matroska file: `attachments=apart`

`GET /v1/stream/{sourceId}?attachments=apart` (ranges, HEAD and the same sign-in as the
stream itself) sends a Matroska file as a player reads it in one pass. It is the file,
byte for byte and of the same length, but for a few bytes of its head:

- **its attachments** (the subtitles' fonts, a cover picture) are a Void element of the
  same length, which a player steps over without reading, and the SeekHead's entries for
  them name nothing. A third of an anime library carries more than 5 MB of fonts ahead of
  the first frame (54 MB at most here), read at every open before the first picture;
- **the SeekHead's entries for Tags that lie after the clusters name nothing.** mkvmerge
  writes its statistics Tags after the last cluster (86% of the Matroska files here). A
  player reads at the open every element the SeekHead names but the Cues, so it went to
  the end of the file and back before the first picture: three connections instead of
  one. The Tags stay where they are; nobody is sent to them. Tags ahead of the clusters,
  Chapters, the Cues and a second SeekHead stay named.

A client asks for it **for every file it plays as it is** (not a remux, not a download,
which is the file; a conversion takes the same query and then carries no attachments at all:
see Transcoding): a file that is not Matroska, and a Matroska file with
neither attachments nor trailing Tags, is sent as it is under the file's own ETag, and a
server from before this view knew Tags sends the fonts apart alone, or the file. So the
query needs no knowledge of the file. What the view hides, the client gets elsewhere:
the fonts from `/v1/sources/{id}/fonts` (each once for every file that carries it), the
tracks' names and languages from the item's `mediaSources`. The view's ETag ends
`-apart-<name of what it hides>`: bytes kept of the file, or of a view that hid other
bytes, are never joined to it.

The view is made from the file's head alone (a few kilobytes, remembered while the file
stays the same). A file it cannot read with certainty (a SeekHead over 64 KB or 1,024
entries, an element that says it runs past the end of the file, patches that would
overlap) is sent as it is.

## Transcoding

`GET /v1/sources/{id}/transcode?height=720&bitrate=4000&start=300.5` (Bearer, or the
source's media token as `?mt=` or the `X-Roxy-Media-Token` header) streams the file re-encoded to H.264 at up
to `height` lines and `bitrate` kb/s of video, from `start` seconds, as **Matroska over a
plain 200 response** (no ranges, no length). It is for Roxy's own libmpv players, which
keep rendering ASS themselves: every subtitle track, font attachment and chapter is copied
as-is (MP4 `mov_text` becomes SRT), so it plays like direct play at a lower bitrate.

- `attachments=apart` (as for `/v1/stream`): the conversion carries **no attachments**,
  and the player takes the fonts from `/v1/sources/{id}/fonts` as it does for the file
  itself (mpv: `sub-fonts-dir`), keeping each by its content. Matroska puts attachments
  ahead of the first picture, and a conversion is begun again at every far seek,
  reconnect and change of quality: an episode's 44 MB of fonts took 25.5 s before the
  first picture on a 15 Mb/s link, 123.5 s at 3 Mb/s. Without the query every attachment
  is carried, as before (apps that do not ask keep working); a server from before the
  query ignores it and sends them (the fonts are then had twice, which does no harm). A
  web stream (`web=1`) carries none either way.
- A quiet subtitle track holds nothing back: the stream's muxer writes what it has once it
  holds a second of the film (`-max_interleave_delta 1000000`; ffmpeg's own 10 s held the
  first picture of every start and far seek until ten seconds were encoded behind a track
  that had nothing to say there). The picture's packets may come up to about two seconds
  after the sound's of the same time (the encoder's look-ahead); a player queues each
  track on its own.
- Every picture keeps the time it has in the file (the encoder counts in 1/90000 s, as a
  browser's conversion does), so the picture, the sound and the subtitles stay together:
  counted in whole frames from zero, a picture off that grid was moved up to half a frame.
- `height` names a quality the usual way (480, 720, 1080, 1440, 2160): the picture is
  fitted inside that height **and** the width a 16:9 picture of that height has, and is
  never made larger than the file. A film wider than 16:9 therefore gets fewer lines than
  the number says: "1440" of a 3840 x 1604 film is 2562 x 1070 (by height alone it would
  be 3448 x 1440, still 4K across). Clients name a file's size the same way, by
  `max(height, width * 9 / 16)`, and offer only the qualities below it.
- The encoder is chosen per conversion: the server times its hardware encoder and the
  software one once at start, and a picture the hardware cannot encode at least 1.5 times
  faster than it plays goes to the CPU when that is the quicker of the two (1440p of a 4K
  film on a small GPU). Now Playing shows the encoder each stream got.
- **Light streams** (`light=1`): a small rate for the picture's size (1080p at 2 Mb/s), for a
  slow or a metered connection. The CPU makes them wherever it is quick enough (at least
  three times faster than the film plays, by the speed measured at start) or quicker at it
  than the graphics card: x264 spends what a picture needs and looks better at these rates,
  where a card's encoder fills the rate it is given. Measured
  on eight films and shows (SSIM against the file), 1080p from the CPU at 2 Mb/s for the
  whole stream came within 0.008 of the card's 720p at 4.3, and 720p at 1.2 Mb/s within
  0.002 of the card's 480p at 1.65 or above it. On a server whose CPU is too slow for it
  the card makes the same rate, and a server from before the query ignores it and does so.
- Timestamps keep the file's clock (`-copyts`): the first frame of a stream started at
  300 s is at 300 s. Players set mpv `rebase-start-time=no` and take the duration from the
  source (`durationMs`), since the stream has none.
- Seeking inside what the player has buffered is local; anything else is a new request
  with a new `start`. Closing the connection stops the server's ffmpeg.
- Audio: every track stays (dub/sub switching is instant). At 720p and above, compact
  tracks (AAC, AC3, E-AC3, Opus, MP3 up to 640 kb/s) are copied, so 5.1 and soundbar
  passthrough survive; FLAC, TrueHD, DTS and PCM become AAC (5.1 at 384 kb/s, or stereo
  at 160 kb/s). At 480p-class settings (height 480 or less, or under 2.5 Mb/s: every
  light stream) every track is stereo AAC at 128 kb/s, and `bitrate` is the whole stream's:
  the sound comes out of it. A track folded to fewer channels (5.1 or more made
  stereo, 7.1 made 5.1) ends in a limiter at -1 dBFS: the fold sums channels, and its
  peaks went past full scale.
- HDR sources are tone-mapped to SDR (`tonemapx`) when the build has the filter.
- The picture is decoded on the CPU (the encoder may still be the GPU's) unless the GPU's
  decoder is used and is made for it: H.264 up to High and HEVC Main / Main 10 in 4:2:0.
  HEVC's range extensions (4:2:2, 4:4:4, 12-bit) and H.264 High 10 / 4:2:2 / 4:4:4 are
  never handed to a hardware decoder.
- At most 4 transcodes run at once (8 remuxes); one more gets `503`, unless one of them
  has waited 60 s for its player to read (paused with its buffer full, or gone without
  closing the connection): the one that has waited longest then ends and gives its place
  to the new one. A player that was only paused asks again when it plays on, as after any
  dropped connection.
- One device has at most half of each (2 transcodes, 4 remuxes). One more from the same
  device is not refused: it ends that device's oldest of the same film, else its oldest (a
  seek or a change of quality asks for the next stream before the old one has gone), so a player never has to wait for its own leftovers, and no
  device can take every place. A device's new one also ends at once its own that has
  waited 30 s for its player (a phone back on another network asks again; its old
  stream is not coming back).
- An ffmpeg that sends nothing for 30 s before its first bytes, or 60 s later, is ended
  and counted as its encoder failing: the encoder is tested again, and when nothing has
  gone out yet the CPU answers in the same response. The stream's head (its tracks, under a
  kilobyte) goes out with its first pictures and does not count as sent. A film a hardware
  encoder stood still over is converted by the CPU for the next 12 hours, also when the
  player left after waiting 10 s or more. A hardware encoder that failed its
  test (at start, or later) is tried again every 10 minutes while its device is there.
- Starts are counted per device: 30 at once, then one a second. Past that the answer is
  `429` with `Retry-After`; a player that seeks about stays far under it.
- The apps and the web offer 4K (`bitrate` 40000), 1440p (16000) and 1080p (8000), and as
  light streams 1080p light (2000), 720p (1200) and 480p (600), each named with the most it
  takes. The file itself is shown as its resolution and what it takes ("1080p, 6.5 Mbit/s":
  `size` over `durationMs`). Listed is only what is at least a fifth lighter than the file:
  the full ones for a picture smaller than the file's, the light ones up to its own size,
  held to a lower rate for a light file (down to 0.7 of their own). (720p took 4.3 Mb/s
  before: more than the file itself for four of five 1080p files of a real library.)
- A default (in the app one for Wi-Fi and one for mobile data) and a pick made on an
  earlier episode mean "no more than this": a file that takes no more plays as it is.
- On a connection too slow for the stream the app goes, once, to the best quality that fits
  what it measured the connection to bring, not down the list one by one: after the second
  stall, or 20 s of falling behind (5 s where the connection carries not even half), or when
  what is left of the stream will be gone in three seconds. A wait that begins with something
  the viewer did is not a stall, however long it takes: a seek, another subtitle or another
  sound (the player reads the file again for a track it had not read), the picture come back.
- **Auto** is what the app and the web start with (the web steps down in Auto only, the app
  with any quality from its settings). Both go by the same rules, with the same tests
  (`player/autoQuality.ts`, `player/AutoQuality.kt`: change both), and nothing is downloaded
  to measure a connection: what it carries is seen on the video itself.
  - A film begins with the file at home, and elsewhere with the best that fits three
    quarters of what the connection was last seen to carry (kept on the device for a day, in
    the app for each kind of address and network), or with 1080p light where nothing is known.
  - After 15 s without trouble (60 s where the connection is known to be slow, 180 s where
    nothing is seen of it) the next better one is opened **beside** the one that plays, 12 s
    ahead of the picture. It is gone over to only if it comes in 1.3 times faster than it
    plays; otherwise it is let go of and not tried again in that episode. Nothing is seen of it.
  - A quality picked in the menu ends it for that playback; "Auto" in the menu starts it again.
- **Another quality without a break:** clients open the new stream a few seconds ahead of the
  picture (`start=` of a conversion, the place in the file) while the old one plays on, and go
  over at one of its keyframes when enough of it is there. So one device has two streams for
  some seconds; the old connection is closed at the change. A paused film, one just sent
  elsewhere, or one with nothing left to play is opened again in place, as before.
- `GET /v1/system/transcoding` -> `{encoder, ffmpeg, fenced}`: the encoder in use (`nvenc`,
  `qsv`, `vaapi`, `amf` or `software`), ffmpeg's version (signed in only: the public
  `/v1/system/info` does not give it), and whether ffmpeg runs inside the fence.
- `GET /v1/system/database` (admin) -> what the database is doing since the server
  started: its size and files, the connections and the waits for them, the statements by
  what they cost (their text only, never a value given to one). `docs/DATABASE.md`.
- `POST /v1/system/database/check` (admin; `?deep=1` to read every index against its
  table as well) -> `{ok, deep, tookMs, build, checks: [{name, ok, skipped, detail, ms}]}`: a look at the
  database's health (its pages, rows that point at rows that are not there, the
  migrations applied, the schema, rows of the library that cannot be). `skipped` marks
  a check that could not be made (it is `ok` then, and `detail` says why); `build` is
  `"newer"` when a later build migrated the database (the schema is then not compared).
  It changes nothing, and is only ever run when asked for. One at a time: a second while one runs is
  `409 {"error": "...", "code": "check_running"}`.
- `GET /healthz` -> `{status: "ok", uptime}`: the process answers (Docker's health
  check). Its shape is kept for good. `GET /healthz?deep=1` says whether the server can
  do its work: `200 {"status": "ok"}`, or `503 {"status": "failing", "problems": [...]}`
  with a word for each thing wrong, in this order: `database` (it does not take a small
  write now, or its statements met trouble in the last 5 minutes: pages that do not
  read, errors from the disk, a database that cannot be written), `disk` (under 1 GB
  free where the data folder or the cache is, plus room for a copy of the database where
  the data folder is, or the database's writes fail for a full disk), `library` (a
  library's or a music folder's folder cannot be read, or the last scan left it alone
  as empty: an unmounted drive), `migration` (an upgrade of the database was begun and
  is not done). Never a path or an address. Public and open to any origin like
  `/healthz`; a few milliseconds; looks at the same moment share one look. For a
  monitor: keyword `"ok"` on the deep answer.
- `GET /v1/system/process` (admin) -> the server process as it is now: `{heapBytes,
  heldBytes, heapGoalBytes, memoryLimitBytes, rssBytes, goroutines, threads, openFiles,
  openFilesLimit, gcCycles, gcPauseMs, lastGc, procs, goVersion, startedAt,
  uptimeSeconds}`. `heldBytes` is all the memory the Go runtime holds and has not given
  back (what `GOMEMLIMIT` counts); `memoryLimitBytes` is `GOMEMLIMIT`, 0 when none is
  set; `rssBytes`, `threads` and `openFilesLimit` are 0 where the system does not say.
  The log says when `heldBytes` passes 80% of `GOMEMLIMIT` (1 GB without one), and when
  it is back under.

### Streams for browsers: `container=mp4`

`GET /v1/sources/{id}/remux?container=mp4` and `GET /v1/sources/{id}/transcode?web=1&container=mp4`
send the same stream as **fragmented MP4** (`Content-Type: video/mp4`) instead of Matroska.
`container=mkv` (or nothing) is Matroska, the default for everyone. Anything else is `400`,
and so is `container=mp4` without `web=1` (Roxy's own players' conversion carries every
subtitle track, font and chapter, which only Matroska holds).

- Why: Firefox (145 and later) waits for the WHOLE of a Matroska file before it plays, and
  a stream through a pipe has no whole: measured with Firefox 157 at 4 MB/s, a remux never
  started in 30 s (121 MB fetched) and a conversion started only once all of it had come
  (15.6 s); the same streams as fragmented MP4 played after 2.4 s (9.8 MB) and 1.1 s
  (4.5 MB). Chromium plays both containers alike. Roxy Web asks for MP4 in Firefox and
  Safari.
- What changes inside: the same video (copied, or converted to H.264), the same start
  and clock (below); fragments at every keyframe and at least every second
  (`-movflags frag_keyframe+…+default_base_moof -frag_duration 1000000`). Audio is copied
  into MP4 only when it is AAC or MP3 (every browser plays those from MP4); anything else
  becomes AAC (5.1 at 384 kb/s or stereo at 160 kb/s). HEVC copied into MP4 is tagged
  `hvc1` (Safari plays it only under that name).
- `GET /v1/sources/{id}/remux/start` is the same for both containers.

### A browser stream's clock

A browser's stream begins at zero, and the page adds the stream's zero back: the picture
of file time `t` is at `t - zero` in the stream, and its sound with it. What zero is:

| Stream | Zero | Written how |
|---|---|---|
| conversion (`transcode?web=1`), any `start` | `start` | every picture and sound at its own time counted from `start`, nothing shifted (`-avoid_negative_ts disabled`); the encoder counts time in 1/90000 s with each picture at its own (`-fps_mode vfr -enc_time_base:v 1:90000`), not in whole frames from `start` |
| remux, `start=0` | 0: the file's own clock | nothing shifted |
| remux, `start` > 0 | what `remux/start?start=` answers: the decode time of the keyframe the seek lands on, up to a GOP before `start` (two frames below zero in the first GOP) | shifted until that is zero (`-avoid_negative_ts make_zero`): a browser plays nothing from before zero, and the copied video begins before `start` |

Shifted to its first decode time, a stream with B-frames (nearly every file) has its first
picture two frames after zero. That is counted in the answer of `remux/start`; a
conversion and a remux from the start were shifted the same way with nothing to say so,
and the page's clock, subtitles and skip markers ran two frames (60-83 ms) ahead of the
picture there. Measured in Chrome and Firefox with films whose pictures carry their own
number: clock - picture is 0 ms in every stream now (a conversion with COPIED sound in
Firefox: up to one sound packet, 21 ms, late; see below).

As MP4 the header says where each track begins (an edit list, `delay_moov`) for the first
two rows; a remux from a point keeps the empty header written at once (`empty_moov`), in
which every track begins at its own first decode time. Firefox counts a stream from its
first sample, sound or picture: a stream from zero has one at zero (converted sound is cut
at `start` to the sample; from the start of the file both begin there), and a remux from
a point has its sound's first packet there. Copied sound cannot be cut inside a packet, so
a conversion that copies it (AAC or MP3, 720p-class and up) begins in Firefox at its first
packet or its first picture, whichever is earlier: up to 21 ms after `start`.

### Transcoding settings (admin)

- `GET /v1/settings/transcoding` -> `{hwAccel, encoder, options: [{id, label, available,
  suggested?}]}`. `hwAccel` is the saved choice (`auto` or one encoder), `encoder` what
  runs now. Every encoder is test-encoded once (a few seconds on the first call, cached
  after); `available` says which work. The `auto` option's label names what Auto picks on
  this server, e.g. `Auto (NVIDIA NVENC)`, and `suggested` carries its id.
  `fence` is how the fence around ffmpeg stands (docs/SECURITY.md): `{policy, up,
  landlock?, syscalls, why?, blocksHardware}`. `policy` is `require`, `auto` or `off`; `up`
  whether every ffmpeg run is confined; `why` why not; `syscalls` whether the system-call
  layer is on beside the file rules; `blocksHardware` the encoders of this machine that
  work outside the fence and not inside it (they are listed as not available). A client
  shows a server whose fence is not up as that, never as nothing.
- `PUT /v1/settings/transcoding` `{hwAccel}` -> same as GET. A hardware encoder that fails
  its test is refused with `422` and nothing is saved. The saved choice wins over
  `ROXY_HWACCEL` (which only sets the default); if the saved encoder is gone at startup
  (another machine, a container without the device) the server falls back to Auto.

## Metadata and images (Phase 1b contract)

Items gain, when a provider matched them: `overview`, `genres[]`, `tagline?`,
`communityRating?` (0-10), `officialRating?` ("TV-14"), `premiered?` (date), `status?`
(series: "Continuing" | "Ended" | "Upcoming"), `studio?`, `metadataRefreshedAt?`,
`providerIds` now including `imdb`, `anilist`, `mal`, `tvdb`, `tmdb`, and
`images: {poster?, backdrop?, logo?, thumb?}` whose values are relative URLs
`/v1/items/{id}/images/{type}`. Episodes get real titles, `overview`, `airDate?` (also
present as `premiered`) and a `thumb` still. Seasons get `poster`. Absent keys mean "no
image"; clients must render a placeholder and never 404-spam. The title of a matched
movie/series is the provider's (English where AniList has one), and a rescan does not
revert it.

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/items/{id}/images/{type}` | `type` = poster, backdrop, logo, thumb, hero (the vertical banner: a textless poster for the phone's banners, Home and the title pages; Kodi's `keyart` beside the media first, then TMDB's and fanart.tv's language-less renditions, set when one exists; the TV and the web keep the backdrop). Backdrops prefer textless renditions too, since the clients draw the logo over them, and among the best voted few one of 2500 px or more (they are drawn across the whole window). Served from the local cache (`data/cache/images/<item>/<type>.jpg`), `Cache-Control: public, max-age=86400`, 404 if none. Optional `?w=<px>` (never enlarges) returns a resized copy cached as `<type>.w<px>.jpg` (`.png` for a logo), at the step at or above it: 160, 320, 480, 640, 960, 1080, 1280, 1440, 1600, 1920, 2560, 3840. With `&h=<px>` as well the picture is drawn inside a box that wide and that high, and the copy is no larger than that needs: a square logo in a box of 560x236 is sent 320 px wide. Auth: Bearer, or in a browser the media cookie (see Auth). |
| POST | `/v1/items/{id}/refresh` | re-run metadata lookup for the item (its series when given a season/episode; children are refreshed with it), 202. 404 for an unknown item. |
| GET | `/v1/home` | `{rows: [{key, title, items: [Item]}]}` in display order: `continue` (resume list, empty for API keys; a show or film with nothing played for a year is left out, as is one removed with `DELETE /v1/me/continue/{itemId}` and not played since), `recentEpisodes` (latest 20 episodes by date added, one per series, each with `seriesId` + `seriesTitle`; fetch the series poster via `/v1/items/{seriesId}/images/poster`), `recentMovies` (20), `series` (all, by date added, 50), `movies` (all, 50). Each item carries `images` and `userData`, so the home screen needs one request. |

Providers: TMDB for movies and series (API key via `ROXY_TMDB_API_KEY`; disabled with
one log line when unset), AniList for anime (no key): it leads when the library has
`animeMode`, otherwise runs after TMDB as fallback, and is always consulted so a match
carries its `anilist` id. Lookup runs asynchronously after ingest (and sweeps every
series/movie after a full scan, skipping anything refreshed within 7 days) and uses
`providerIds` from the filename/webhook first, title + year search second; a search hit
is accepted only when the normalized title is close enough, so unmatched names stay
unmatched. TheTVDB is not called; TVDB ids from Sonarr are resolved through TMDB's
`/find`. AniList episode titles/thumbs come from its `streamingEpisodes` for the matched
entry (season 1); multi-season anime get later seasons from TMDB only, for now.

## Missing and unaired episodes (placeholders)

After a series is matched, the server creates **virtual** episodes (and seasons) for
every episode the provider lists that the library has no file for, so clients can show
Jellyfin-style gaps. Specials (season 0) placeholders are only created when the library
already has a Specials season with a real file, because provider specials lists are long
and mostly recaps.

- `isVirtual: true` marks a placeholder; `hasMedia` says whether any media source exists.
- `availability` on episodes and movies: `available` | `missing` | `unaired` (air date in
  the future). Clients render missing/unaired rows greyed with a badge and must not try
  to play them (`/v1/stream` would 404).
- Placeholders share the scanner's GUIDs, so when the file arrives the same row flips to
  real: ids, watch state and images are kept.
- `GET /v1/items?...&hasMedia=1` hides placeholders; `hasMedia=0` lists only them (a
  "wanted" view). `/v1/home` rows only ever contain real items.
- `GET /v1/items?...&favorites=1` restricts to the caller's favourites (the client's
  Watchlist; 401 without a user login).
- `/v1/home` → `continue` lists **one entry per show** (the most recently played
  episode of each series, plus movies) and carries `mediaSources` so the client can show
  Dub | Sub and play without another round trip. `/v1/me/resume` applies the same rule.
- Logos are stored and served as PNG (transparency kept); other images are JPEG. The
  image endpoint's `Content-Type` follows the file.
- Rate limiting: the JSON API allows 20 requests/s sustained with a burst of 60 per
  client (IP + token), answering `429` with `Retry-After: 1` beyond that. Media bytes
  (`/v1/stream`, images, trickplay, attachments, subtitles, music covers, a song's
  stream and its download) are exempt for callers that are signed in; an album's or a
  playlist's archive is one request and is counted. An address whose requests keep
  failing the sign-in (60 at once, then 20 a second) is answered `429` on the media routes
  too, before anything is looked up. The address as a whole has three times a client's
  burst and rate. Request headers past 64 KB are refused with `431`.
- Placeholders the provider stops listing are removed on the next refresh.

## Search

`GET /v1/search?q=` → `{titles, episodes, why, corrected}`: the library's series and films
that fit the words, best first, and its episodes, as `GET /v1/items` lists them. Words may
stand in any order, be typed half, have a letter wrong ("apothacary diarys") or be written
as one or as two ("spiderman"). A title is found by its name, its other names (its
original title and the ones it goes by elsewhere, asked of TMDB once per title), its
characters and cast, its genres and studio, and the words of its description.

- `why`: `{<title's id>: {by: "otherName" | "character" | "person", text}}`, for a title
  whose name does not say why it was found ("also called …", "with …"). One found by its
  name, a genre or its description is not in it.
- `corrected`: the query as it was read, when a word of the best answer had to be read
  otherwise than it was typed ("apothecary diaries"); `""` when it was taken as typed.
- A season or an episode asked for by its number ("frieren s2", "frieren s2e5", "frieren
  season 2 episode 5", "second season of frieren") is what `episodes` then holds; none
  when it is not in the library. Otherwise they are the episodes whose own title fits.
- An empty `q` finds nothing. The first 200 bytes and 12 words are looked for.
- An older server answers `404`: filter the list of titles instead.

## A title's page in one answer

`GET /v1/items/{id}/page[?audio=<lang>]`: everything the page of a film or a series shows,
in one answer.

- A film → `{item, partOf[], related[], similar[] | null, extras[], details | null}`: what
  `/v1/items/{id}`, `/related`, `/similar`, `/extras` and `/details?audio=` say.
- A series → `{item, seasons[], sections[], counts: {<season id>: n}, next | null,
  episodes: {parent, recursive, items[], total}, related[], partOf[], extras[],
  similar[] | null, details | null, discover | null}`: also what `/sections` and `/next`
  say, how many episodes each season has, and the title as Discover has it
  (`/v1/discover/tv/{tmdbId}`: the seasons the library lacks, the request).
  - `episodes` are those of the entry the page opens on: the one of the season list that
    holds `next`, else the first. `items` are what
    `GET /v1/items?type=episode&parent={parent}&include=sources&sort=index` lists
    (`recursive`: a series without seasons, all of them); for a film's entry, the film. A
    group of specials takes its rows from its season's. Fewer `items` than `total`: read
    the list by its own address, in pages.
  - `&episodes=<season id>`: a page read again names the season on its screen, and gets
    that one's episodes.
- It waits for nobody. `similar`, `details` or `discover` is `null` when TMDB (or AniList,
  for an anime's voice casts) was not asked yet: ask for that one by its own address, which
  waits. A series no provider knows (its names and seasons from `.nfo` files) has no
  `providerIds.tmdb`: its `similar` is `[]`, its `details` are there, and `discover` stays
  `null`: there is nothing to ask for.
- `404` for a season, an episode or an extra, and from an older server (a series: from one
  that knows only films' pages): ask for the parts by themselves.

`GET /v1/discover/{type}/{tmdbId}/page[?audio=<lang>]` → `{title, films | null, details |
null}`: the page of a title on Discover: what `/v1/discover/{type}/{tmdbId}`,
`/v1/discover/tv/{tmdbId}/films` and `/details` say. It waits only for a title TMDB was
never asked about, and then for its `title` alone.

A `title` or `discover` with `stale: true` holds facts more than three hours old, which are
being read again: show them, and ask `GET /v1/discover/{type}/{tmdbId}` behind them, which
waits for the new ones. A request is always decided by new ones.

The server reads what these pages need ahead of them: the library's titles and Discover's
front page, a minute after its start and as they come in, and makes the titles' pictures at
the sizes the pages ask for them at. So `null` is rare: a title added a moment ago, one
found by a search, or TMDB away.

## Details page

`GET /v1/items/{id}/details` (a season or episode id resolves to its series) →
`{item, facts: {files, bytes, video[], audio[], subtitles[], subFormats[]}, tmdb:
{originalTitle, firstAired, lastAired, status, episodes, seasons, runtimeMinutes,
networks[], companies[], countries[], languages[], keywords[], cast[{name, character,
photo}], homepage, tagline}, links: {tmdb, imdb, anilist, mal, tvdb}}`. The TMDB part
is kept in the database: read once, and again behind the answer when it is over a week
old. Profiles carry `avatarKey` (a hash of the picture's source); clients
put it on the avatar URL so a changed picture is never served from an image cache.

**People from the title's .nfo, and the crew.** The answer may also carry `cast: [{name,
character}]`: the actors the title's `.nfo` names (Kodi's `<actor>`), sent only when
`tmdb.cast` is empty (a title no provider knows: a home video, a fan edit; or a server with
no TMDB key). A client shows `tmdb.cast`, else `cast`, in its one cast section; these
members have no `tmdbId` and no `photo`. `directors[]` and `writers[]` are the ones the
`.nfo` names (`<director>`; `<credits>` and `<writer>`), else a film's from TMDB (its
director, its writing credits; a series has none from TMDB). The Discover details
(`/v1/discover/{type}/{tmdbId}/details`) carry TMDB's `directors[]` and `writers[]` the
same way.

**Voice casts (anime).** TMDB's cast of an anime is the Japanese one, which says nothing
to someone who watches the dub. For an anime series or film the answer may also carry
`casts: [{language, name, original, members: [{name, character, photo, tmdbId}]}]`
(`language` is ISO 639-2/T, `jpn` / `eng` / `fra` ...; `original` marks the language it was
made in; the original is first, then every dub AniList lists, by name) and `castLanguage`,
the cast to show first. They are read from AniList and kept a week.
`casts` is sent only when there are two or more to choose from; a client shows
`castLanguage`'s members in its one cast section, offers the others in a list beside the
heading ("English ▾"; the original is marked "(original)"), and without `casts` shows
`tmdb.cast` as before (which is never changed, so an older client is unaffected).

- `?audio=<code>` is the language the viewer listens in (`eng`, `en`, `jpn`, ...; English
  when left out). `castLanguage` is that language when AniList has its cast AND the
  library's copy has an audio track in it (a Discover title that is not in the library
  only needs the cast); otherwise the original.
- A dub's cast is listed only with at least 3 people; a dub AniList does not list is not
  there.
- AniList's people have no TMDB id: the server matches them to TMDB by name (the title's
  own TMDB credits first, then a person search that must match the name exactly). A member
  without a match has `tmdbId` 0 and no page to open. A call waits only for the casts a
  viewer is likely to look at (the original, English, `?audio`, the library copy's audio
  languages); the other languages are matched behind the answer and have `tmdbId` 0 until
  then.
- The first details call for a title waits up to 3 s for AniList and then answers without
  `casts`; the read finishes in the background and the next call has them. AniList or TMDB
  being away never fails the call.
- A series uses its own AniList entry, so a later season's new characters are not listed.

## Segments (skip intro / outro)

`MediaSource.segments[]`: `{type: intro | outro | recap | preview, startMs, endMs,
origin}`. Derived at ingest from the file's chapter markers (`origin: "chapters"`): among
55..125 s chapters starting within the first 4 minutes, the one closest to 90 s (the
length of nearly every TV anime OP/ED; a cold open can be 60..120 s too, so "first that
fits" is wrong) is the intro; the same rule over chapters starting in the last 5 minutes
gives the outro; a chapter of 45 s or less right after the outro is the preview. Movies (long chapters only) get none. `POST
/v1/libraries/scan?force=1` re-probes unchanged files, which is how existing items pick
segments up after a probe change. Planned origins: `fingerprint` (audio match across a
season for files without chapters) and `manual`.

## Chapters

`MediaSource.chapters[]`: `{startMs, title}`, the file's chapters as a viewer is offered
them (a list in the player, marks on the seek bar, next and previous chapter). Sent only
with one item (`GET /v1/items/{id}`) or one source (`GET /v1/sources/{id}`): never in a
list (`include=sources`, Home's rows), which a player does not open. Left out when there
are none.

- **What is in the list:** the file's own chapters as the probe reads them (ffprobe's list;
  a Matroska file's by its played edition), in order of their starts, one chapter a start.
  A chapter that plays from another file (Matroska segment linking: an opening kept once
  for a season) is not in the list: the file plays without it, by design. One that starts
  at or after the file's end is left out, one before 0 starts at 0. At most 500.
- **Two or more, or none:** a file with one chapter has none in the list (one chapter is
  the whole file).
- **`title`:** the file's own text, as plain text: valid UTF-8, no control characters (a
  line break or tab is a space), no direction overrides, runs of spaces as one, at most
  200 bytes. `""` when the file names none: a client shows "Chapter N" (N counted from 1).
  It is never markup: a client shows it as text.
- **A chapter's end** is the next one's start; the last one's is the file's end.
- **Files read before chapters were kept** (a server upgraded to this) get theirs in the
  background after the start: each file's chapter list alone is read, at the background's
  priority (tens of milliseconds a file), nothing else of it again. Until then, and for a
  file read again by an older build since, `chapters` is left out.

## Trickplay (seek-preview thumbnails)

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/sources/{id}/trickplay` | `200` manifest `{version, intervalMs, width, height, columns, rows, count, sheets, generatedAt}`; `202 {"status":"generating"}` after queueing (retry later); `404` unknown source. Sheets made by an older generator (a lower `version`, or none) are served as they are and remade in the background, under the same URLs |
| GET | `/v1/sources/{id}/trickplay/{n}` | sheet `n` (0-based), JPEG, immutable cache headers |

Generated server-side after ingest (one keyframe every 10 s, 320 px wide, 10×10 tiles
per sheet, `data/cache/trickplay/<source>/`) and swept for missing sources at startup.
Tile for time `t`: index `floor(t / intervalMs)` (at most `count - 1`), sheet
`index / (columns*rows)`, column `(index % per_sheet) % columns`, row
`(index % per_sheet) / columns`. The last sheet ends with the last row it uses (and a
sheet of one row with its last tile): a tile is where it would be on a whole sheet, so
take its place from the manifest, never from the picture's size. Sheets made before
2026-12-20 are whole, the unused tiles black.

## Related titles (franchise view)

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/items/{id}/related` | `{related: [RelatedEntry], partOf: [Item]}` |

`related` lists the provider's linked titles that are not seasons of this item: movies,
OVAs, side stories, spin-offs, alternative versions, summaries. Each entry has
`relation` (`movie | ova | special | side_story | spin_off | alternative | summary |
sequel | prequel | parent | other`), `provider` + `providerId`, `title`, `format`, `year`,
`inLibrary`, and either `item` (the library Item, with `userData`) or `posterUrl` (a
provider-hosted image for titles not in the library). `partOf` is the reverse link: the
library series whose relations include this item, so a movie page can show "Part of
KONOSUBA". Crossover relations (AniList `CHARACTER`) and source material are excluded.

Seasons: AniList models every TV season as its own entry; the server follows the
PREQUEL/SEQUEL chain so Season n maps to the n-th entry (`SeasonInfo.ProviderID`). When
AniList repeats one season's Crunchyroll episode list on another entry (a known data
problem), that season is marked untrusted and left to another provider (TMDB) to fill;
a forced refresh resets any wrong episode titles it wrote earlier. Numbering rule:
**the file's season/episode numbering is the truth**; the provider maps onto it, Specials
is only for files named `S00Exx`, and nothing is auto-moved.

## Watch state (native)

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/me/resume?limit=` | `{items: [Item]}` with `userData.positionMs > 0` and not played, most recent first (default 20) |
| POST | `/v1/me/progress` | `{itemId, positionMs, audioIndex?, subtitleIndex?, sourceId?, sourceSize?, durationMs?}` → 204. Marks played (and resets the position) once the version's ending starts (its earliest outro segment in the back 40 % of the runtime), else at >= 90 % of runtime. On a played item, a position past 30 s makes it in progress again (play count kept); a shorter one is ignored, so it stays played. `audioIndex` / `subtitleIndex` are the stream indexes chosen; omitted means unchanged, and `subtitleIndex: -1` means subtitles turned off (stored, so they stay off next time; any other negative is read as -1). `sourceId` and `sourceSize` (optional, send both) are the file playing: its version id and its size in bytes as the server gave them. The stream indexes are that file's: when the item has another file by now (replaced while it played: a player goes on with the one it has open) they choose nothing, the choice saved before stays, and only the position is taken; a renamed file is known by its size. Without `sourceId` the item's primary version is meant. A saved choice is read back as the same track of the file there is now: by language and title, for audio else by language. `durationMs` (optional) is the length of what plays, by which "watched" is decided when `sourceId` is gone. `at` (Unix ms, optional) marks a report made offline and sent later: it is dropped if the item saw activity after that time, and otherwise recorded with that time as `lastPlayedAt` (a time in the future counts as now). One exception: a finish that comes late counts although the item was begun elsewhere meanwhile, when the item was never watched before, that newer place is not past half its length and nobody marked it since (whoever began it could not know it was finished). `knewPlayed` (optional) says whether the sender's copy of the item had it as watched when this viewing began (a phone playing its download from what it last read): `false` on an item the server has as watched means it was finished elsewhere without the sender knowing, and a position that is not itself a finish then leaves it watched unless it is past half the item's length (with no length known, it stays watched); left out, a position past 30 s begins a rewatch as above. 404 for an unknown item. A `positionMs` of 0 or below changes no watch state (a resume point is never cleared by one). `state` (optional: playing, paused or stopped) says what the player is doing, for `/v1/sessions/active`; the position is saved the same either way. |
| POST | `/v1/me/playing` | `{itemId, state}` → 204. `state` = playing, paused or stopped: what the player is doing, sent when it has no new position to save with it (paused where it last reported, closed after its last report). Only `/v1/sessions/active` hears it; nothing is stored. |
| POST / DELETE | `/v1/me/played/{itemId}` | set / clear played, returns `{itemId, userData}`. On a series or season it applies to every episode beneath it, all or nothing. Setting played on an unplayed item counts one play now; an item already played keeps its `playCount` and `lastPlayedAt`, so marking a half-seen season watched does not count the seen half again. `?at=<unix ms>` (one item, POST only) is for a watched mark made offline and sent later: it is dropped if the item saw activity after that time and recorded with that time, as with `at` on `/v1/me/progress` (with the same exception for a first finish). |
| POST / DELETE | `/v1/me/favorite/{itemId}` | put a show or a film on the profile's Watchlist / take it off, returns `{itemId, userData}`. The Watchlist is titles: a POST for anything else (an episode, a season, an extra) is `400 {"error": ..., "code": "not_a_title"}` (an episode's menu saves its show, `seriesId`). A DELETE is taken for any item, so a favourite set on one before this rule can be cleared |
| DELETE | `/v1/me/continue/{itemId}` | "Remove from Continue Watching" → 204: an episode or season stands for its show, a show or film for itself. It stays off the profile's Continue Watching (and the resume list) until something of it is played again (a peek under the minimum resume point does not count). 400 for anything else, 404 for an unknown item. |

Every Item in a list, detail, home or resume response for a user token carries
`userData: {positionMs, played, playCount, isFavorite, lastPlayedAt?, audioIndex?,
subtitleIndex?}` (one batched query per response). `subtitleIndex: -1` means the viewer
turned subtitles off: start playback with none, never treat it as a stream index; absent
means no choice saved. `audioIndex` and a `subtitleIndex` of a track are the chosen track's
number in the item's primary version as it is now: the server keeps the track's language
and title with the choice, so after the file is replaced or its tracks move, the same track
is named by its new number, and the choice is left out when the file has no such track
(never another language at the old number). API-key callers get no `userData`,
and the `/v1/me/*` endpoints answer them 401.

## Profiles

Several viewers on one login (Netflix-style). Watch state, favourites, `/v1/me/resume`
and `/v1/home` are **per profile**. Clients send `X-Roxy-Profile: <id>` on every request;
without it the user's default profile is used. A profile that is not the caller's (deleted
on another device, or another login's) is refused: **409** with the header
`X-Roxy-Profile-Gone: 1` and `{"error": "...", "code": "profile_gone"}`; the client drops
its saved profile and shows "Who's watching?". The routes it needs for that still answer
(as the default profile) whatever the header says: `/v1/me/profiles*`, `/v1/auth/*`,
`/v1/me/password`, `/v1/avatars/*`, `/v1/apps/*`, `/v1/legal/*`, `/v1/link/*`,
`/v1/diagnostics/*`. Migration 0007 gave every
existing user a default profile that inherited their history. At most 6 per account.

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/me/profiles` | `{profiles: [Profile], current}`; `current` is the id this request resolved to |
| POST | `/v1/me/profiles` | `{name, avatarUrl?, avatarName?}` → 201 Profile |
| PATCH | `/v1/me/profiles/{id}` | `{name?, avatarUrl?, avatarName?}`; `avatarUrl: "-"` clears the picture |
| DELETE | `/v1/me/profiles/{id}` | 204; the last profile cannot be deleted, deleting the default promotes the oldest |
| GET | `/v1/me/profiles/{id}/avatar?w=` | the cached picture (JPEG), 404 when none. `w` (16 to 960) snaps up to the next of the fixed image widths (160, 320, 480, 640, 960); larger or absent serves the original |
| GET | `/v1/avatars/search?q=` | `{characters: [{id, name, image, series}]}` from AniList |
| GET | `/v1/avatars/suggested` | main cast of the library's series (up to 6 per show, cached an hour) |

`Profile: {id, name, isDefault, avatarName, hasAvatar, avatarUrl, createdAt}`. Avatars are
anime characters: `avatarUrl` on create/update must be an AniList CDN image (as returned
by the two `/v1/avatars` endpoints); the server caches a copy and serves it from
`/v1/me/profiles/{id}/avatar`. `/v1/auth/me` also returns `profileId`.

## Discover (requests)

TMDB through the server (the key stays there; posters are absolute `image.tmdb.org`
URLs the app loads directly). Every item carries `libraryItemId` when the library has
it (matched on the TMDB id) and `requestStatus` (`pending` | `sent` | `failed`) when
someone asked for it. Rows are cached 30 min, details 10 min, searches 5 min, and the
TMDB client has its own token bucket, so the app cannot hammer TMDB.

- `GET /v1/discover` → `{rows: [{key, title, items}], requestsEnabled: {tv, movie}}`.
  Rows: trending, new anime this season, popular anime, top rated anime, anime movies,
  popular movies, upcoming movies, popular series.
- `GET /v1/discover/search?q=` → `{items}` (TV and movies).
- `GET /v1/discover/{tv|movie}/{tmdbId}` → the item plus `tagline, status, seasons,
  episodes, runtimeMinutes, networks, tvdbId, imdbId, request, requestsEnabled`, and
  `hero` when TMDB has a poster with no words on it: the address of the title's vertical
  banner (the phone's banner; the TV and the web keep `backdrop`).
- `GET /v1/discover/{tv|movie}/{tmdbId}/images/hero?v=&w=` → that picture as a JPEG, from
  the server's own copy (chosen from the images that come with the details, kept longer
  than them, read from TMDB once; `?w=` as for an item's pictures). With the `?v=` the
  detail names, `Cache-Control: immutable`. 404 when the title has none.
- `POST /v1/discover/request` `{type, tmdbId}` → the request row. Sent to Sonarr
  (by TVDB id) or Radarr (by TMDB id) once that app is set up for requests: an address,
  a key, **and** a root folder and quality profile chosen in the settings (Account →
  Sonarr & Radarr). An address and key alone, say from the `ROXY_*` variables, do not
  turn requests on. Without it the request is refused with `412` and a message naming
  the app; the apps hide the Request button (admins get a link to the settings page).
  409 when the library already has it.
  - Anime (TMDB: Animation + Japanese) goes to the anime root folder and profile, on
    Sonarr and Radarr alike, with Sonarr's series type from the settings (`standard`
    by default). Older anime (Sonarr's lookup: first aired before 2010, status ended)
    goes to `oldAnimeQualityProfileId` when one is set; a long runner still airing keeps
    the anime profile.
  - A new series is added with Sonarr's own search on add **off** (it searches episode
    by episode, never matches a season pack, grabs one stray episode, and that file then
    blocks the pack as a downgrade). With `searchOnAdd` on, Roxy then sends a
    `SeriesSearch` for a whole-series request or a `SeasonSearch` per requested season.
  - A series Sonarr already has and monitors gets the requested seasons monitored and
    searched. One Sonarr has but does **not** monitor is kept by hand there (subtitles
    only, a few episodes): the request fails with "already in Sonarr and not monitored
    there (kept by hand)" and nothing in Sonarr changes.
- `GET /v1/discover/browse?type=tv|movie&sort=popular|top|newest|oldest|votes&genres=16,35&lang=ja&anime=1&yearFrom=&yearTo=&minRating=&status=airing|ended&page=`
  → `{items, page, totalPages}` (TMDB discover; cached 5 min per query; `anime` =
  Animation + Japanese original language). `GET /v1/discover/genres?type=` → `{genres}`.
- `GET /v1/discover/requests` → `{items}` (everyone's, newest first).
- `POST /v1/discover/requests/retry` (admin) → resend pending and failed requests now.
  A series TMDB has no TVDB id for is refused when it is asked for (Sonarr knows series by
  that id only) and never resent by itself; this route does try one saved earlier.

### Season layout

TMDB keeps many anime as one long season (The Apothecary Diaries: "Season 1, 60
episodes", every cours together), while TVDB, and so Sonarr, numbers them 1, 2, 3. When
TMDB has a "Seasons" episode group (production or air-date order) that splits the show
into more seasons and covers about the same episodes, the detail uses it:
`seasonLayout: "episodeGroup"` (else `"tmdb"`), `seasons` and
`GET /v1/discover/tv/{id}/season/{n}` follow the group, and season requests use those
numbers, which match Sonarr's. Specials (season 0) can be requested whole
(`seasons: [0]`) or one episode at a time.

### Download status

Once Sonarr / Radarr have a request, `GET /v1/discover/{type}/{tmdbId}` and every item of
`GET /v1/discover/requests` carry `download`:

```
{ "state": "downloading", "progress": 0.45, "timeLeftSec": 720,
  "message": "…the arr app's own words for a problem…",
  "have": 7, "wanted": 12, "upcoming": 1, "nextAir": "2026-11-03T15:00:00Z",
  "lastSearch": "2026-10-26T06:06:16Z",
  "items":  [{ "label": "S01E08", "release": "…", "state": "downloading", "progress": 0.45, "timeLeftSec": 720 }],
  "groups": [{ "state": "downloading", "label": "Season 1 · 5 episodes", "count": 5, "progress": 0.4 }] }
```

`state` is the most important of: `failed` (the arr's reason in `message` for the owner), `attention`
(downloaded but cannot be imported), `stalled` (an arr warning, paused in the client, or
no bytes for 10 minutes), `downloading`, `importing`, `queued`, `notFound` (searched,
nothing grabbed; the arr keeps looking), `searching`, `waiting` (not aired / released
yet; `nextAir`), `complete`. `have` / `wanted` count requested, aired episodes. While
the arr app replaces a failed release on its own, `message` says "Trying another
release: the last one failed (…)". `groups` folds `items` by state for display.

Sonarr's and Radarr's own words for a problem name folders of the media disk and the
download client's, so they are the owner's: the admin `GET /v1/requests` carries them,
and everywhere else (`message` of the status, its `items`, `episodes` and `groups`) a
user reads the state in Roxy's words instead: "The download failed. The server's owner
can see why.", "Trying another release: the last one failed." and so on. Roxy's own
words ("Sonarr is searching right now.", "No progress for 12 minutes.") reach everyone.

The server builds it from each title's own queue (`/queue/details`, unpaged, not the
first 10 queue records `/queue` returns), episodes (`hasFile`, `airDateUtc`, `lastSearchTime`)
and history (`downloadFailed`), every 10 s while something moves and every 2 min
otherwise, and at once when a Sonarr / Radarr webhook arrives.

When `have` goes up between two passes (an import finished), the server asks the arr
app for the title's files (`/episodefile?seriesId=`, or the movie's `movieFile`), maps
them to its own paths (the webhook resolver below) and adds the ones the library lacks.
A requested title therefore shows up within seconds even with no webhook set up; titles
added in Sonarr / Radarr directly need the webhook (or a scan).

`episodes` lists every requested episode still missing with its own `state`, `progress`,
`timeLeftSec`, `message`, `airDate` (waiting) and `canSearch` / `canRetry`; the same
object is on each episode of `GET /v1/discover/tv/{id}/season/{n}` as `download`.

- `POST /v1/discover/requests/{id}/search` `{episodes?: ["S1E3"]}` → `{ok}`: search again
  for what is missing, or just those episodes (anyone).
- `POST /v1/discover/requests/{id}/replace` `{episodes?}` (admin) → `{ok}`: remove the
  failed / stalled / unimportable downloads (all, or those episodes') from the client,
  blocklist those releases and let the arr app pick another.
- Both bodies are optional. No body, `{}`, or empty lists, means everything missing. Anything
  else must be valid: `null` (as the body or for a list; leave it out instead), malformed JSON, a blank or unrecognisable episode code (`S1E3`;
  `S01E03` is accepted and read as `S1E3`), a negative season, or more than 200 episodes /
  100 seasons is a 400 and nothing is searched or replaced.

Guards, so a button never piles onto work already under way (the server enforces them
and returns `409` with the reason; `canSearch` / `canRetry` tell the apps when to show
the buttons):

- No search for an episode (or movie) that is in the download client, even one that
  only just stalled; one the arr app is searching for right now (its running
  `EpisodeSearch` / `SeasonSearch` / `SeriesSearch` / `MissingEpisodeSearch` /
  `MoviesSearch` commands); or one searched in the last 10 minutes.
- No replacing a stalled download until it has been stalled for 10 minutes (it often
  recovers); failed and unimportable downloads can be replaced at once.
- Asking again for a season that is already requested searches its missing episodes
  under the same rules.
- `searching` is shown only while a search runs or right after the request; searched
  without a result is `notFound`.

`GET /v1/discover/{type}/{tmdbId}/details` → the "More details" page for a Discover title,
in the shape of `/v1/items/{id}/details` (TMDB cast, keywords, companies, dates, links;
`backdrop` is an absolute image URL). An anime carries `casts` / `castLanguage` and takes
`?audio=` as there.

Sonarr: a whole-series request sets `monitorNewItems: all` (seasons that air later are
fetched too); a request for some seasons sets `none`. Test connection reports the arr
version and whether it is one Roxy is tested with (Sonarr v4; Radarr v5, v6).

A test bench with real Sonarr / Radarr and a fake indexer and download client is in
`deploy/dev/arrsim/`.

### Seasons and requests

**Films of an anime series.** `GET /v1/discover/tv/{tmdbId}/films` → `{films: [{anilistId,
tmdbId?, title, year, date, poster, afterSeason, eligible, note?, libraryItemId?,
requestStatus?, inRadarr?, withRequest}], auto, requestsEnabled}`: the films AniList links to the show's
seasons, for the season list (`afterSeason`: the season number the film is shown after, `0`
before the first, `-1` apart from the seasons). The server alone decides, and every client
shows the same:
- `eligible`: the film may come along with a request for the series. Only when AniList's
  links (sequel / prequel, or a run of films joining two seasons) put it between two
  neighbouring seasons of this show, its full release date is between their starts, no
  link calls it a recap, a retelling, a side story or a spin-off, and TMDB's film is
  matched for certain. A release date alone never does it. Everything else is listed with
  a `note` saying why ("Side story", "After the latest season", …) and can be requested on
  its own (`POST /v1/discover/request {type: "movie", tmdbId}`) when it has a `tmdbId`.
- `withRequest`: the page's main Request button brings this film now (eligible, not in the
  library, not requested, not in Radarr, not declined before). Send those `tmdbId`s as
  `films: [...]` with the series request; ids the server would not have offered are
  ignored. Not allowed with `episodes` or for a movie (400).
- A request made with `films` remembers that films were asked for and which AniList
  seasons it covered (`filmAuto`, `filmSeasons` on the request row). Only such a request
  brings films announced later, and only those between two seasons it covered; a new
  season does not widen it until someone requests that season with its films. Requests
  made without `films` (every request from before this existed) never bring any. `auto`
  says the series' request is one that does.

A series detail carries `seasons: [{number, name, episodes, airDate, poster, have, known,
requested}]` (`have` = episodes with a file, `known` = files + placeholders). `POST
/v1/discover/request` takes `seasons: [n, …]` to ask for those only (empty = every season
the library lacks); a later request widens the existing one; seasons already complete are
refused. `GET /v1/discover/tv/{tmdbId}/season/{n}` → `{episodes: [{number, title,
overview, airDate, still, have}]}` marks which episodes the library holds, so a
half-complete season shows which half. Specials (TMDB season 0) appear last with
`special: true` and are requested one episode at a time: `POST /v1/discover/request`
`{type: "tv", tmdbId, episodes: ["S0E3"]}` (up to 12); the season-0 episode list carries
`requested` per episode. In Sonarr those episodes are monitored individually with an
EpisodeSearch. Sonarr gets per-season monitoring and a SeasonSearch per requested season (or
the seasons monitored on an already-added series). `requested_by` names the profile that
asked when the login is shared.

### Server addresses (admin)

The server's other addresses (its Tailscale one, a public name), saved on the server
(settings key `server_addresses`) so they are set once and every signed-in app learns
them from `/v1/auth/me`. `ROXY_OTHER_URLS`, when set, is used instead and the saved list
cannot be changed.

- `GET /v1/settings/addresses` → `{advertised, addresses, fromEnvironment}`: the home
  address (`ROXY_ADVERTISE_URL`, `""` when not set), the other addresses in force, and
  whether they come from `ROXY_OTHER_URLS`.
- `PUT /v1/settings/addresses` `{addresses: [..]}` replaces the whole list (`[]` clears
  it) → the same shape plus `checks: [{address, state}]`.
  - Each address is `scheme://host[:port]`: no path, query or sign-in details; at most 8.
    `https` anywhere; plain `http` only for a private, CGNAT (Tailscale) or link-local
    IP address or a `.ts.net` name. Loopback is refused. Stored in lower case.
  - Before saving, the server asks each address for `/v1/system/info` (4 s, no
    redirects, no credentials). `state`: `ok` (this server answered), `notRoxy`
    (something else answered), `unreachable` (nothing did), `other` (a **different**
    Roxy server answered).
  - `400` with nothing saved: a malformed address, or any address in state `other`.
    `notRoxy` and `unreachable` are saved and reported: an address meant for outside
    often cannot be reached from where the server runs. The apps compare the server id
    themselves before they use an address.
  - `409` when `ROXY_OTHER_URLS` is set.

### Sonarr / Radarr settings (admin)

The arr connection settings, saved on the server (settings key `arr`, migration 0010); the
`ROXY_SONARR_*` / `ROXY_RADARR_*` variables seed it when nothing is saved.

- `GET /v1/settings/arr` → `{sonarr, radarr, requestsEnabled}` with API keys masked as `••••••••`.
- `PUT /v1/settings/arr` `{sonarr: {url, apiKey, rootFolder, qualityProfileId,
  animeRootFolder, animeQualityProfileId, oldAnimeQualityProfileId, animeSeriesType,
  tags, animeTags, seasonFolders, searchOnAdd, externalUrl}, radarr: {url, apiKey,
  rootFolder, qualityProfileId, animeRootFolder, animeQualityProfileId, tags,
  minimumAvailability, searchOnAdd, externalUrl}, pathMappings}`.
  - The body is applied **over** the saved settings: a field left out keeps its value
    (an older app that has never heard of a setting does not wipe it). Clear a value by
    sending it empty or `0`, not `null`. A masked key keeps the saved one.
  - `animeSeriesType`: `standard` (default; SxxEyy names, like the rest of a library) or
    `anime` (absolute numbering). `oldAnimeQualityProfileId`: see requests above; `0` =
    the anime profile.
  - Saving rebuilds the clients and sends pending requests (also retried every 10 min).
- `POST /v1/settings/arr/test` `{kind, url, apiKey}` → `{version, appName, rootFolders,
  qualityProfiles, tags}` so the app can offer dropdowns.
- `DELETE /v1/discover/requests/{id}` → 204; the requester or an admin only.
  Any request, whatever became of it. Sonarr / Radarr keep what they were sent.

### Music source settings (admin)

`GET` / `PUT /v1/settings/music-source` and `POST /v1/settings/music-source/test`: the
address and key of the music source behind music Discover (settings key `music-source`;
`ROXY_MUSIC_SOURCE_URL` / `ROXY_MUSIC_SOURCE_KEY` are used while nothing is saved). The
key is masked, and the masked key stands for the saved one for the saved address only.
See [music-discover.md](music-discover.md), "The source's settings".

## Webhooks (Sonarr / Radarr → Roxy)

`POST /v1/webhooks/sonarr` and `/v1/webhooks/radarr` (also `/v1/ingest/…`) take the arr
apps' Webhook connection payloads (`docs/api/arr-webhooks.md`). Auth: an API key as
`X-Api-Key` or `?api_key=`, or an admin token. Handled: `Download` (deleted files
dropped, new file ingested), `Rename` (old source dropped, new path ingested),
`EpisodeFileDelete` / `MovieFileDelete`, `SeriesDelete` / `MovieDelete` (with
`deletedFiles: true`, each file under the folder once it is gone from the disk: the arr
sends the notice before it deletes, and a file it failed to delete stays; with `false`,
nothing), `Test`; the rest are logged. A notice is read up to 16 MB (a rename of some
15,000 files); one over 1 MB is handled one at a time, and seen through when the arr
stops waiting for the answer. Paths are the arr app's own: an explicit
`pathMappings: [{from, to}]` on the arr settings document is applied first (only the
one with the longest `from` that is the path or a folder above it, whatever the list
order), else the longest tail of the path that exists under a library root (or, for
removals, that the library knows) wins. A tail found under two roots (the same show
folder in two libraries) is used only when the folder above it in the arr path names one
of those roots; otherwise the notification is ignored rather than guessed. Folder
deletes match paths case-sensitively and on whole folder names. Every notification lands in `GET /v1/webhooks/events?limit=`
(admin) with its outcome. API keys: `GET/POST /v1/auth/keys`, `DELETE
/v1/auth/keys/{id}` (admin; the token is returned once on create). Both lists are
always arrays (`{"keys": []}`, `{"events": []}`), never `null`. Sonarr and Radarr send
a `Test` both on the connection's Test button and when it is saved, so two test events
after setting one up are expected.

## Legal

The Terms of Use and Privacy text live on the server so every device shows the same
version. `GET /v1/legal/terms` and `/v1/legal/privacy` (no auth) → `{doc, title,
version, body}`; `GET /v1/legal/status` → `{version, accepted, acceptedVersion}` for
the login; `POST /v1/legal/accept {version}` records acceptance (409 on a stale
version). The app requires the "I agree" checkbox on the sign-in screen and records the
acceptance after login; Account → About links both documents.

## Compatibility (an app and a server that do not match)

An app and a server are updated apart, so each says which API it speaks and the other
decides whether it can work with it. Both are whole numbers that only go up.

- The server states `api.level` (its own) and `api.minClient` (the oldest app level it
  still serves) in `GET /v1/system/info`. A server from before this rule states nothing,
  which counts as level 0.
- An app sends its level in the header `X-Roxy-Api` with every call. A caller that sends
  no header (the web app, which the server ships itself; scripts; apps from before this
  rule) is never refused.
- A call with a level below `api.minClient` gets `426` with
  `{"error": ..., "code": "client_too_old", "api": {level, minClient}}`. A `426` without
  that code is not the server's and says nothing.
- Never refused, whatever the level, so an old app can still say why and update itself:
  `/healthz`, `/v1/system/info`, `/v1/auth/login`, `/v1/auth/logout`, `/v1/auth/me` and
  everything under `/v1/apps/` (see App updates). **These keep their shape for good:** an
  app that cannot read them cannot be told to update.
- The app keeps two numbers of its own: its level and the oldest server level it works
  with. A server below that gets "The server needs updating"; an app below
  `api.minClient` gets "Update needed", with the server's own update one press away.

Raise `api.level` when the API gains something an app may need to know is there. Raise
`api.minClient` only when an older app would break or do harm, and only once a build
that speaks the new level is published under `/v1/apps/`.

## App updates

Self-hosted apps have no store, so Roxy Server is the update channel. After a build,
`apps/android/tools/publish-apk.sh -n "..."` copies the APK and its compilation profiles
(`.dm`, one per range of Android versions) into `<data>/apps/tv/` and writes `latest.json`
keyed by applicationId (debug and release tracked separately).

- `GET /v1/apps/tv/latest?package=<applicationId>` → `{versionCode, versionName, notes,
  publishedAt, size, sha256, url, profiles}`; 404 when nothing is published for that
  package. `profiles`: `[{minApi, maxApi, size, sha256, url}]`, only those whose file is
  present and whose checksum is recorded.
- `GET /v1/apps/tv/download?package=<applicationId>` → the APK (Bearer).
- `GET /v1/apps/tv/profile?package=<applicationId>&i=<n>` → the build's n-th profile.

The app checks once per launch (and at most every 6 h) after the session is validated,
compares `versionCode` with its own, and shows a bar above the bottom navigation:
Update downloads the APK (and the profile for its Android version) to its cache and installs
them together through a package installer session, so Android compiles the update ahead of
time while installing it and it runs smoothly from its first launch. Android asks to confirm
(and once to allow installs from Roxy). A profile must match its checksum and hold only a
profile; if it is refused or Android rejects the install with it, the APK installs alone.
The close button hides that build until a newer one appears.

## Third-party clients

What a player or an add-on that is not Roxy's own (a Kodi add-on, a TV app) needs, all
of it in this document:

- **Finding the server:** the UDP `who is roxy?` beacon on port 8096, or
  `GET /v1/system/info` (public; `product: "roxy"`), as under "Finding the server".
- **Signing in without a keyboard:** `POST /v1/link/start {client, device, deviceId,
  version}` (public) answers `{code, secret, url, expiresIn}`. Show `code`, or the QR of
  `url` (`GET /v1/link/{code}/qr.png?secret=`, 320 px). Somebody signed in opens it on a
  phone and approves the device. Meanwhile long-poll `GET /v1/link/{code}/wait?secret=`
  (up to 25 s a call): `{status: "pending"}` until `{status: "done", token, user,
  deviceId}`. A code lives ten minutes. Or sign in with a password: `POST /v1/auth/login`.
- **Every call:** the device token as `Authorization: Bearer <token>`, never in an
  address. It ends when the device is signed out, or after 180 days unused.
- **Playing a file:** `GET /v1/sources/{id}/token` answers `{token, expiresAt}`: a media
  token for that one source and the signed-in device, good for 24 hours. Send it as the
  header `X-Roxy-Media-Token` (it stays out of addresses a player writes to its log) or as
  `?mt=`. It opens that source's stream, conversions, subtitles, attachments and seek
  previews, and nothing else. An account token or an integration key in an address
  opens nothing.
- **Reporting what plays:** `POST /v1/me/progress`, `POST /v1/me/playing` and
  `POST /v1/me/played/{id}` (Watch state); "Play on" with `/v1/sessions/commands`.
- **Compatibility:** send `X-Roxy-Api: <level>` (see Compatibility). A caller without it
  is never refused, and is never told it is too old either.

Roxy is not a Jellyfin, Emby, Plex, Kodi or Subsonic server: an address outside `/v1`
that is not a page of the web app answers `404 {"error": ..., "code": "not_found"}`
(only a request whose `Accept` names `text/html`, a browser opening a page, gets the
page).

## Not yet (see ROADMAP)

Playback decision (`/v1/items/{id}/playback`), websocket events, HLS transcoding for
browsers and Cast, subtitle burn-in.
