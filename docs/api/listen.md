# Podcasts and audiobooks (v1)

The listening part of the native API (`native.md` has the rules that hold everywhere). Every
route here needs a signed-in user; what is followed, heard, next in line and how fast belong to
the profile named by `X-Roxy-Profile`. The shows and the books themselves are the server's:
what one profile added, another finds there.

## How it works

- **A podcast is its feed** (RSS or Atom), at an address of its host's. The server asks for it
  about as often as the show has something new (an hour to a day), only for shows somebody
  follows, and a feed that does not answer is asked less and less often. A show nobody follows
  any more, and of which nothing was begun, goes after a week.
- **The sound is a copy.** An episode's address is not one file: half of the hosts looked at
  put other adverts in for every listener, minutes apart in length, so a place in one copy is
  another place in the next. The server fetches an episode once, when somebody plays or keeps
  it, sends it on while it still comes in, and every device of the house plays that copy. Up to
  10 GB of them are kept; the ones longest unused go first, never one that is being heard.
- **A place** is kept in milliseconds together with how long the copy was. When the copy was
  fetched anew and is shorter, the place is moved back by the difference: some words twice,
  none left out.
- **Free audiobooks** come from LibriVox's recordings at archive.org: found by name, taken in by
  one tap, and fetched file by file as they are heard.
- **The owner's own audiobooks** are read from folders an admin adds (or
  `ROXY_AUDIOBOOK_ROOTS`, comma separated, on first start), looked at every ten minutes and
  never written to. `.mp3`, `.m4b`, `.m4a`, `.mp4`, `.aac`, `.flac`, `.ogg`, `.opus` and `.wav`
  are read.
  - A folder is one book when its folders are all discs (`CD 1`, `Disc 2`, `Part 3`), or when it
    holds more chapters than whole books and further folders. An `.m4b`, or a file over 200 MB,
    is a book by itself, unless its name says it is a part of one (`Part 1`, `1 of 3`). A file
    at the top is a book by itself.
  - What a book is called is in its tags (album, album artist, composer or narrator as the
    reader, series, date), and where those say nothing, in the names: `Author/Title`,
    `Author/Series/Book 2 - Title (1965)`, `Author - Title`.
  - Its chapters are those in its files, else each file is one. Its cover is a picture beside it
    (`cover`, `folder`, `front`, else the largest), else the one in its files.
  - A book that is moved keeps everybody's place in it. One that is gone is hidden, and kept for
    90 days. A folder that cannot be read, or is suddenly another, empty one, changes nothing
    (`leftAlone` in the scan's words).
- **Nobody is told who listens.** The apps never speak to a podcast's host: the server does, as
  `Roxy/1.0`, with nothing of the listener's in it. Covers come through the server too.
- **A feed's address is a secret.** A paid podcast's has its key in it. No answer holds
  the one a show here is read from, except the exported list, which is asked for to take them
  away; and no log line does.

## Shapes

`show`: `{id, title, author?, link?, language?, image?, serial?, episodes, latestAt?, following,
new?, trouble?, readAt?}`. `image` is a key for `/v1/listen/art/{key}`. `serial`: it is heard
from its beginning. `trouble` is why its feed could not be read the last time: `gone`,
`missing`, `locked`, `no_feed`, `too_large` or `away`; what was known stays.

`item`, an episode or a book: `{id, kind, title, showId?, showTitle?, author?, reader?, series?,
seriesPart?, year?, language?, image?, publishedAt?, addedAt?, season?, number?, part?,
lengthMs?, measured?, place?}`. `kind` is `episode` or `book`; `part` is `trailer` or `bonus`.
`lengthMs` is the file's own once `measured`, and before that what the feed says (which may be
minutes off). `place` is `{positionMs, ofMs?, finished?, heardAt}`.

`block`, of notes: `{kind: p|h|li, spans: [{text, href?, atMs?, bold?}]}`. Notes are never sent
as HTML. `atMs` is a time written in them (`12:34`), to go to by a tap.

## Routes

| Route | Answer |
|---|---|
| `GET /v1/listen` | `{continue, next, new, shows, books}`: what was begun (20), what is next in line, the newest unheard episodes of what the profile follows (100, of the last 30 days), the shows it follows, the books there are. All but `shows` are items |
| `GET /v1/listen/find?q=` | `{shows: [{title, author?, image?, genre?, episodes?, latestAt?, feed, showId?}], books: [{title, author?, image?, lengthMs?, language?, ref, bookId?}], showsError?, booksError?}`. Without `q`: what is heard most. `showId` and `bookId` are of those here already; `showsError` and `booksError` say that the place asked did not answer |
| `POST /v1/listen/shows` | `{url, follow?}` -> `{id}`. `url` is what `find` calls `feed`, or any address: of a feed, or of a page that names its feed |
| `GET /v1/listen/shows/{id}` | `{show, about: [block], choices}` |
| `GET /v1/listen/shows/{id}/episodes` | `{episodes: [item], total}`. `?offset=&limit=` (at most 200, 50 when left out), `q=` words in the title, `order=oldest\|newest` (newest when left out), `unfinished=1` |
| `POST /v1/listen/shows/{id}/refresh` | `{show}`, its feed read anew when that was not done within 15 minutes (`?now=1`: whenever). A feed that fails is not a failure of this call: see the show's `trouble` |
| `PUT`, `DELETE /v1/listen/shows/{id}/follow` | 204 |
| `POST /v1/listen/books` | `{ref}` -> `{id}`: takes a free book in |
| `DELETE /v1/listen/books/{id}` | 204: takes a free book out again. 404 for a book out of a folder: it goes with its files |
| `GET /v1/listen/items/{id}` | The item, and `{link?, free?, files: [{id, startMs, lengthMs?, type?, size?}], chapters: [{startMs, title}], notes: [block], choices}`. A book's `files` follow each other; `startMs` is where each begins in the whole. `free`: a book that was taken in, and can be taken out again |
| `PUT /v1/listen/items/{id}/place` | `{positionMs, ofMs?, finished?, agoMs?, state?}` -> the place as it is known now. Left out, `finished` is told by how little is left. `agoMs` says how long ago that was (a phone that was offline): when something later is known, that one stays and is the answer. `state` (`playing`, `paused`, `stopped`) is for `/v1/sessions/active` |
| `DELETE /v1/listen/items/{id}/place` | 204: not begun |
| `PUT /v1/listen/next` | `{ids}` -> `{next: [item]}`: the line as it is ordered now (at most 500) |
| `POST /v1/listen/next` | `{id, first?}` -> `{next}`: one more, at its end or its front |
| `DELETE /v1/listen/next/{id}` | `{next}` |
| `PATCH /v1/listen/choices/{id}` | `{speed?, skipStartMs?, skipEndMs?, oldestFirst?}` -> all of them: how the profile hears that show or book. `speed` is 0.5 to 3.5, and 0 is as the rest; at most ten minutes are left out at the start and the end |
| `GET`, `HEAD /v1/listen/files/{id}` | The sound, with byte ranges. One not fetched yet is sent on while it comes in; a range past what is here waits for it. `?download=1` to save it; `?seek=frames` as for songs (`music.md`) |
| `GET /v1/listen/art/{key}?w=<px>` | A cover. It may be kept for good |
| `GET /v1/listen/export` | The shows the profile follows, as an OPML file for another app |
| `POST /v1/listen/import` | An OPML file -> `{shows: [{title, url}]}`. Nothing is added by it: a client adds them one at a time, so it can say how far it is and which ones failed |

Admin:

| Route | Answer |
|---|---|
| `GET /v1/listen/folders` | `{folders: [{id, name, root, reachable, books}], scan}` |
| `POST /v1/listen/folders` | `{path}` -> the folder, and it is read. 400 for one inside another folder of the server's |
| `DELETE /v1/listen/folders/{id}` | 204. The files stay, and so do the places, for when it is added again |
| `GET`, `POST /v1/listen/scan` | What the reading of the folders does; read them now |

A browser's `<img>` and `<audio>` open covers and sound with its cookie (`docs/SECURITY.md`).
The refusals are in `errors.md`, "Podcasts and audiobooks".

## A player's rules

- **Ask for the item again once its sound has begun** when it was not `measured`: its length and
  its chapters are the copy's own from then on.
- **Say where it is** every ten seconds while it plays (a phone with its screen off: every
  thirty), and when it is paused, moved or closed.
  Take the place the answer has when it is a later one than your own.
- **Going on after a pause** begins a little earlier, so the sentence is not lost: 0.8 seconds,
  3 after a minute, 15 after an hour, 30 after a day. Never further back than where the
  listener moved to by hand.
- **The speed** is the show's or the book's, else the profile's own on that device. The pitch
  stays.
- **What is sent a moment later names its profile** (`X-Roxy-Profile`): a speed waits for the next
  press before it is sent, a place for the one before it, and another profile may have been
  chosen by then. One show's speed is not let go of for another's. Until the server has
  answered for it, it goes over the speed in an item's answer, and so it does in the answer to
  what was asked for before then: either may be from before it was saved. Nothing waits for it.
- **The last press counts**, also the one on what plays already: another item that is still on
  its way is let go of then. An item that ends while another one is on its way is followed by
  that one, not by the next in line.
