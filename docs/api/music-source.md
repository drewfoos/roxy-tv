# A music source (protocol v1)

Roxy's music Discover ([music-discover.md](music-discover.md)) shows songs the library does
not have and can get one of them. Roxy itself knows no catalogue and fetches nothing: it
asks **a music source**, a small service the server's owner runs on their own network, at
an address and with a key the owner entered (Account → Music source, or
`ROXY_MUSIC_SOURCE_URL` / `ROXY_MUSIC_SOURCE_KEY`), as it asks Sonarr and Radarr.

This page is what a source must answer. It names no catalogue and no way of fetching:
anything that can suggest songs like a song, and put one audio file with tags into a
music folder, can be a source. Roxy's client is `server/internal/musicsource`; a stand-in
source for tests is `server/internal/musicsource/sourcetest`.

## The rules both ways

- **HTTP, JSON both ways, UTF-8.** Every call carries the key in the header `X-Api-Key`.
- **Roxy follows no redirect**, gives a call 15 s (a resolve 30 s, a picture 20 s), and
  reads at most 2 MB of an answer (a picture: 8 MB), 200 items of a list and 300 bytes
  of a string. Control characters are taken out of every string. What a source says is
  text from outside: it is shown as text, and none of it is ever used as a path or an
  address.
- **A ref, a fetch id, a picture key** is a name of the source's own: 1 to 200 characters
  of `A-Z a-z 0-9` and `- _ . ~ : = @ + ,`, not beginning with a dot. They go into paths.
  Roxy never looks inside one, and hands back only names the source gave it. An item
  whose ref is anything else is dropped.
- **A refusal** is any status of 400 or more, with `{"error": "words for a person",
  "code": "name"}`. Roxy goes by:

  | Status | Meaning to Roxy |
  |---|---|
  | `401`, `403` | the key is wrong |
  | `429`, or any status with code `later` | the source is holding back; `"retryAfter": seconds` in the body or a `Retry-After` header says for how long (a minute when neither does) |
  | `404` | it does not know that |
  | `501`, or code `unsupported` | it cannot do that |
  | anything else | the source failed |

- **Pace.** Calls a page waits for (a search, an artist's page, a picture) are sent at
  once. Calls nobody waits for (rows made again behind the ones being shown) go one at a
  time, a second apart, and give way to the others. A source is free to pace itself
  further and to answer from what it kept.

## The shapes

Optional fields are marked `?`. Roxy's reader is lenient where two spellings are likely.

- **song**: `{"ref", "title", "artists": [{"name", "ref"?}], "album"?: {"title", "ref"?},
  "seconds"?, "year"?, "art"?}`. `art` is a key for `GET /v1/art/{key}`. An artist may be
  a plain string, and so may the album; a number may be digits in a string. An artist's
  or an album's `ref` is what its page is asked for by: without one, a card cannot lead
  there.
- **album**: `{"ref", "title", "artists": [...], "year"?, "kind"?: "album" | "single" | "ep",
  "songs"?: <how many>, "art"?}`
- **artist**: `{"ref", "name", "art"?}`
- **seed** (a song as Roxy names it to a source): `{"title", "artists": ["name", …],
  "album"?: "title", "seconds"?, "ref"?, "known"?: [{"service", "id"}]}`. `ref` is there
  when the song came from this source (a card's "More like this"). `known` is what a
  listening history the profile imported holds for the song: the id another service
  gave it, with `service` saying which kind of id it is (`"music"` or `"video"`), handed
  on as it is. A source that understands such an id need not search by name; one that
  does not ignores it.
- **fetch**: `{"id", "ref", "state": "waiting" | "fetching" | "done" | "failed" | "later",
  "progress"?: 0..1, "when"?: <RFC 3339: for later, when it tries again>, "reason"?: <one
  word>, "error"?: <words for a person>, "arrived"?: {"title", "artists": ["name", …],
  "album", "seconds", "codec"}}`.
  - `reason` is a word of letters, digits, `-` and `_`. Roxy has words of its own for
    `not_found`, `refused`, `later`, `too_long`, `no_room`; any other reason is shown with
    the source's `error`.
  - `arrived` is the song **as it was tagged**. Roxy finds it in its library by that title
    and those artists after a scan of its music folders (then by the title and artist
    the card showed). **So what a fetch writes must land inside one of Roxy's music
    folders, with tags.** Roxy opens no path a source names.

## The calls

| Call | Body or query | Answer |
|---|---|---|
| `GET /v1/about` | | `{"name", "version", "protocol": 1, "can": ["similar", "resolve", "search", "artist", "album", "art", "fetch"], "limits"?: {"seconds"}}`. Roxy asks only for what `can` names (`can` may also be an object of booleans). `limits.seconds` is the longest song the source fetches: Roxy leaves a longer one out of its rows. Anything else in the answer is passed over. |
| `POST /v1/similar` | `{"seeds": [seed], "limit": 50}` | `{"songs": [song]}`: songs like these |
| `POST /v1/resolve` | `{"songs": [seed]}`, at most 25 | `{"songs": [song or null]}`, the same length and order; `null` (or an entry without a ref) = the source does not know that song. Roxy keeps "not known" for a month: a source that could not look in time answers the whole call with `later` instead. A `later` of up to a minute is waited out and the same songs asked about again (three times at most), so a source may read at its own pace and answer the second asking from what it kept. |
| `GET /v1/search` | `?q=…&limit=20` | `{"songs": [song], "albums": [album], "artists": [artist]}` |
| `GET /v1/artists/{ref}` | | `{"artist": artist, "songs": [song], "albums": [album], "singles": [album], "similar": [artist]}`: the top songs; albums and singles newest first |
| `GET /v1/albums/{ref}` | | `{"album": album, "songs": [song]}` in the album's order. A song without artists, album or picture takes the album's. |
| `GET /v1/art/{key}` | `?w=640` | the picture's bytes (JPEG, PNG or WebP), about that wide. Roxy asks once a key, decodes it within bounds (4096 px a side at most), and keeps and serves a copy of its own making. |
| `POST /v1/fetches` | `{"ref", "by": "<the profile's name>"}` | any 2xx with `{"id"}`. The same ref asked again may answer the same id. |
| `GET /v1/fetches` | `?ids=a,b,c` | `{"fetches": [fetch]}`; an id the source does not know is left out (Roxy takes that fetch for lost) |
| `DELETE /v1/fetches/{id}` | | any 2xx. Roxy sends it only to give up a fetch that is **not done**, and only when no other profile waits for the same fetch. It never asks a source to take back a song that arrived. |

## What Roxy does with it

- **About** is asked when the address is saved and at each start, again every minute
  until it answers. Until then the apps are told nothing of Discover.
- **Rows** are made per profile and stand twelve hours: `similar` for three songs the
  profile plays, `resolve` for the songs of an imported history that the library lacks
  (fifty a making at most, each asked once, the answer kept in Roxy's database until the
  source's address changes) and to find where the source has an artist of the library,
  `artist` for some of its top artists. One making of a profile's rows is about a dozen
  calls. A song longer than `limits.seconds` is not suggested.
- **A get** is one `POST /v1/fetches`. While one is waiting or being fetched Roxy asks
  `GET /v1/fetches?ids=` every 5 s; once a minute while every one of them is `later`;
  and not at all otherwise. A source that does not answer keeps a get it has not taken
  waiting for half an hour before it fails, and one it has taken for six hours.
- **Limits** are Roxy's own (three gets under way a profile, fifty a day:
  [SECURITY.md](../SECURITY.md)); a source may have its own and say `later`.
- **Changing the source's address** forgets every ref Roxy kept and ends the gets that
  were under way: a ref and a fetch are one source's.
