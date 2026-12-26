# Music Discover (v1)

Songs, albums and artists the library does **not** have, and the getting of one song at
a time. Part of the native API ([native.md](native.md) has the rules that hold
everywhere; [music.md](music.md) is the library itself). Every route here needs a
signed-in user; rows, gets and hidden things belong to the profile named by
`X-Roxy-Profile`.

Roxy knows no catalogue of its own. What is suggested, and the fetching, come from **a
music source** the server's owner set up: a service on their own network that Roxy asks
at an address and with a key ([music-source.md](music-source.md) is its protocol). The
source only suggests and fetches. What is shown is decided by the server, for every
client alike:

- everything is checked against the library first, with the matcher the imported
  listening history uses (a song of the same bare title that credits one of the
  artists, under the names the profile's history taught it; never by a title alone);
- what the profile said it is not interested in is left out, and so is a song or an album
  of an artist it hid;
- a song the profile is getting carries its get, and one that arrived carries the
  library's own song.

**Is it there at all?** `GET /v1/auth/me` says `musicDiscover: true` once a source is set
and has answered. A client shows nothing of Discover otherwise (as `comments`).

## Objects

A **card** is one thing Discover shows. It is not a row of the library: it has no id of
the library's and no heart.

```
card   {kind: "song" | "album" | "artist",
        ref,            // the source's name for it: what a get or a page is asked by. Opaque.
        key,            // names the thing whoever suggests it: a get's key is its song's
        title,          // an artist's name, on an artist's card
        artists?: [{name, ref?}], album?: {title, ref?},
        seconds?, year?,
        release?: "album" | "single" | "ep", songs?: <how many>,     // an album's card
        art?,           // the key of its picture: GET /v1/music/discover/art/{art}
        why?,           // a few words: "like Bye Bye Bye", "played 19 times", "new from X"
        inLibrary?,     // on a page: the library has this album or artist
        get?: get,      // the profile's get of this song, when it has one on its list
        track?: track}  // the library's own song (music.md), when the song is in the library
```

An artist's or an album's `ref` is absent when the source has no page for it: then
there is nowhere to go.

```
get    {id, ref, key, title, artist, album?, seconds?, art?,
        state: "queued" | "fetching" | "later" | "done" | "failed" | "found",
        progress?,      // fetching: 0 to 1, where the source says
        reason?,        // failed or later: why, in a word
        message?,       // the same, for a person
        retryAt?,       // later: when the source tries again
        trackId?, track?,   // done or found: the library's song
        createdAt, updatedAt}
```

| `state` | |
|---|---|
| `queued` | asked for; the source has it waiting, or has not been told yet |
| `fetching` | being fetched (`progress`) |
| `later` | the source is holding back until `retryAt`; it tries again by itself |
| `done` | it arrived, was found in a music folder by a scan, and is `track` |
| `found` | the library came to have the song another way while the get waited: `track` |
| `failed` | `reason`: `not_found`, `refused`, `too_long`, `no_room`, `lost` (the source no longer knows the fetch), `unseen` (fetched, but in no music folder), `source_away`, `source_changed`, `unsupported`, `rejected`, or a word of the source's; `message` says it for a person |

`queued`, `fetching` and `later` are "under way". A get that ended stays on the profile's
list for a week, or until it is taken off.

## Reading

| Method | Path | Result |
|---|---|---|
| GET | `/v1/music/discover` | `{source, making, rows: [{key, title, items: [card]}], gets: [get], limits}` |
| GET | `/v1/music/discover/search?q=` | `{songs, albums, artists, here, canGet}`: what the source finds. Songs and albums the library has are left out; artists it has come last, `inLibrary`. `here` are the library's own songs (as `/v1/music/tracks` lists them) among what the source found: it knows a song by more than its name ("the opening of …"), so show the ones the library's own search did not find |
| GET | `/v1/music/discover/artists/{ref}` | `{artist, songs, albums, singles, similar, canGet}`: the top songs, albums and singles newest first, artists like them |
| GET | `/v1/music/discover/albums/{ref}` | `{album, songs, canGet}` in the album's order. There is no getting of an album: each song has its own get |
| GET | `/v1/music/discover/songs/{ref}/similar` | `{song, items, canGet}`: "More like this" of a song that was shown, by a row's rules |
| GET | `/v1/music/discover/art/{key}?w=` | a card's picture (JPEG) |

- **The rows** are made per profile and stand twelve hours; older ones are answered at
  once and made again behind the answer. `GET /v1/music/discover` **never waits for the
  source**: with rows still being made it says `making: true`, and is asked again (every
  two seconds is fine) until it does not. Rows appear as they are ready. A row with
  nothing left to suggest is not sent.

  | `key` | Title | From |
  |---|---|---|
  | `history` | From your history | songs the profile's imported listening history played three times or more that the library lacks (`why`: "played 19 times"); needs no call to the source to list |
  | `because:<track id>` | Because you listened to *X* | three rows, the *X* changing by the day: songs like one of the profile's most played of the last weeks or its newest hearts |
  | `more` | More from artists you play | this year's and last year's albums and singles of some of its top artists (`kind: "album"` cards) |
  | `like:<artist id>` | Artists like *X* | artists like one of those, that the library does not have (`kind: "artist"` cards) |

  Whether the library has a thing, whether the profile hid it and whether it is being
  fetched is looked at **at every request**: a card disappears, gains a `get` or becomes
  a `track` without the rows being made again. A thing is shown once on the page. A song
  longer than the source says it fetches is not suggested (in a row, or as "more like
  this"); on a page or in a search it is shown, and a get of it fails as `too_long`.
- **On an artist's and an album's page nothing is left out**: a song the library has is
  there with its `track` (show the library's own tile; it plays), an album or an artist
  it has says `inLibrary`.
- **`source`** is `{name?, problem?, canGet, canSearch}`. `problem` says why the source
  gave nothing when it was last asked: `away` (no answer), `key` (it refuses the
  server's key), `later` (it is holding back). The rows of before are still answered.
  `canGet: false` = the source suggests and does not fetch: show no Get. The answers of
  the search, of an artist's and an album's page and of "more like this" say `canGet`
  too, beside their cards.
- **`limits`** is `{atOnce, perDay, underWay, today}`: how many gets the profile may have
  under way and ask for within a day, and how many it has.
- **Answers carry an `ETag`** and answer `304` to `If-None-Match`, as the music lists do.
- **A picture** is the server's own copy, never the source's address: the server asks
  the source once, decodes the picture within bounds and keeps a JPEG of its own.
  `?w=` gives a copy no wider than one of the server's widths (`imaging.Widths`; ask at
  the width it is drawn, as for every picture). The browser's media cookie opens it
  (`<img>`), and it may be kept a week. Only a key the server itself sent on a card is
  served: anything else is `404`.

## Getting a song

| Method | Path | Result |
|---|---|---|
| POST | `/v1/music/discover/gets` | body `{ref, title?, artists?: [name], album?, seconds?, art?}` → the get. `202` when it was asked for now, `200` when the profile was getting that song already (the same get) |
| GET | `/v1/music/discover/gets` | `{gets, limits}`: the profile's list, the newest first |
| DELETE | `/v1/music/discover/gets/{id}` | `204`: off the list. One under way is given up. **A song that arrived stays in the library** |
| POST | `/v1/music/discover/hide` | body `{kind, title, artists?: [name], undo?}` → `204`: "Not interested" in a song, an album or an artist (`undo: true` shows it again) |

- **A song is named by its `ref`.** Send the card's `title`, `artists`, `album`, `seconds`
  and `art` with it: they are used only when the server no longer remembers the card
  (it was restarted since the card was read), and without them such a get is refused as
  `unknown_song`.
- The answer comes at once; the source is told behind it. **Ask `GET
  /v1/music/discover/gets` while a get is under way**: every 3 to 5 seconds while one is
  `queued` or `fetching`, once a minute while all of them are `later`, and not at all
  otherwise. The cards of `GET /v1/music/discover` and of the pages carry the same gets.
- **When one turns `done`** the song is in the library: `track` is the library's song as
  every music route sends it (play it, heart it, queue it), the library's counter
  (`GET /v1/music/version`) has moved, and the profile's imported history has attached
  its old listens to it. Show the card as the library's own tile, and say so once
  ("*Song* is in your library", with Play).
- **`failed`** offers the get again: asking for the song again replaces the failed get.
- **Who may get, and how many:** every profile; three under way at once and fifty asked
  for within a day (a get taken off the list still counts for the day).
- The server finds an arrived song by a scan of its music folders and by the song's
  tags. A source that saves somewhere the server does not read ends in `failed` /
  `unseen`.

## Refusals by name

An error is `{"error": "...", "code": "..."}`; the words are for people and may change,
the codes do not. What the source itself said is in the server's log, never in an
answer. Every code of the server, with the words Roxy's clients show for it, is in
[errors.md](errors.md).

| Status | `code` | What |
|---|---|---|
| 404 | `no_source` | no music source is set up on this server |
| 404 | `unknown_song` | the song asked for (or the song "more like this" is asked of) is not one the server remembers showing, and the request did not say what it is |
| 404 | `not_found` | the source does not know that artist or album; or the profile has no such get |
| 409 | `in_library` | the library has that song already; `trackId` is it, where the library can say which recording |
| 429 | `too_many_gets` | `limit: "at_once"` (as many gets under way as a profile may have) or `"per_day"` |
| 409 | `too_many_hidden` | the profile hid 5000 things |
| 501 | `source_cannot` | the source cannot do that (search, pages, fetching) |
| 503 | `source_later` | the source is holding back for now (`Retry-After`) |
| 502 | `source_key` | the source refuses the server's key |
| 502 | `source_away` | the source did not answer, or failed |

## The source's settings (admin)

| Method | Path | Result |
|---|---|---|
| GET | `/v1/settings/music-source` | `{url, apiKey, configured, on}`: the key masked as `••••••••`; `on` = it has answered |
| PUT | `/v1/settings/music-source` | body `{url, apiKey}` → the same. An empty `url` takes the source away |
| POST | `/v1/settings/music-source/test` | body `{url, apiKey}` → `{name, version, protocol, can: [..]}`: asks the address what it is, and saves nothing |

- `url` is an `http://` or `https://` address and nothing more (no user, no query).
- **The masked key stands for the saved one, for the saved address only**, in a save and
  in a test alike: with another address the answer is `400` and the key must be typed
  again. Kept for a new address, it would be sent to whatever answers there.
- A failed test is `502` with `source_key` (it answers, and refuses the key),
  `source_later`, `not_a_source` (something answers, but not as a source does) or
  `source_away` (nothing answers).
- A save asks the new source what it is before it answers (four seconds at most): `on`
  in the answer says whether it does, and `/v1/auth/me` says `musicDiscover` from that
  moment. A source that did not answer is saved all the same, and asked again every
  minute.
- Saving another address forgets what the old source said, and ends the gets that were
  under way as `failed` / `source_changed`: a ref and a fetch are one source's.
- `ROXY_MUSIC_SOURCE_URL` and `ROXY_MUSIC_SOURCE_KEY` in the environment are used while
  nothing is saved.

## Not there yet

Listening to a suggestion before keeping it; getting a better copy of a song that
arrived; general new releases and charts; approval of an ordinary account's gets.
