# Music (v1)

The music part of the native API (`native.md` has the rules that hold everywhere: auth,
JSON, camelCase, ISO-8601 times, milliseconds for durations). Every route here needs a
signed-in user; plays, favourites and playlists belong to the profile named by
`X-Roxy-Profile`.

Songs the library does **not** have (suggestions from a music source the owner set up,
and the getting of one) are [music-discover.md](music-discover.md).

## How music is read

- **Folders.** An admin adds music folders (Library settings, or `ROXY_MUSIC_ROOTS`,
  comma separated, on first start). They are separate from the video libraries.
- **A song is a file.** Every audio file (`mp3 flac m4a aac ogg oga opus wav aiff aif wma
  ape wv dsf mka`) is one song, named by its **tags**: where the file sits and what it is
  called do not matter, except that a file without an artist tag takes the name of the
  top folder it is in, and one without a title takes its file name.
- **Artists.** An artist tag may name several artists (`A feat. B`, `A, B & C`, `A; B`,
  `A • B`). Each is credited, the main one first, and the song is listed on the page of
  each. A name is kept whole when the library knows it as one artist (it is the name of
  an artist folder, or some file is tagged with it alone), so "Tyler, The Creator" is
  not two artists; a folder deeper down (`Genres/Pop/Peter, Bjorn and John/`) keeps the
  name whole when the song's artist or album-artist tag is that name. When one of the
  credited artists is the one whose folder (right under the music folder) the file is
  in, that artist leads. A tag of several values (an ID3v2.4 list, a FLAC's several
  ARTIST fields) is shown as `A & B`; an ID3v2.3 ARTISTS written as `A/B` (Picard) is
  split when its MusicBrainz artist ids count as many names, or, with no ids, when
  every name is an artist the library knows and the whole (`AC/DC`) is not.
- **Albums.** An album is its album artist plus its title. It is **listed once two of its
  songs are there**: a library of single songs is not a wall of one-song albums. A lone
  song still says which album it is from (`album`, `albumId`), and that album can be
  opened.
- **The same song.** A song is known by its main artist and title. A file that is moved,
  renamed or replaced by another copy of the same song (an MP3 by a FLAC) keeps the
  song's id, play counts and favourite mark. A file that is gone is hidden, and its row
  kept for 30 days in case it comes back.
- **An empty folder changes nothing.** A music folder that cannot be read, or holds no
  audio at all where there were songs, is what an unmounted drive looks like: its songs
  stay listed and the scan says so (`leftAlone`).
- **Pictures.** A song's picture is the one in the file; without one, its album's. An
  album's is `cover.*`, `folder.*`, `front.*`, `album.*`, `jacket.*`, `albumart.*`,
  `poster.*`, `default.*` or `thumb.*` (in that order) in a folder that holds that album
  and nothing else, else the picture most of its songs carry. An artist's is `artist.*`,
  `folder.*`, `poster.*`, `cover.*`, `jacket.*`, `default.*`, `albumart.*` or `thumb.*` in
  their folder, wherever it is (`Genre/Artist/Album/`): the folder that holds all their
  albums and nothing of anyone else's (`artist.*` alone in a folder with songs in it);
  else the picture of their newest song. Pictures are kept once each, under the hash of
  their bytes.
- **Untagged files.** A file with no tags is named by its file (`07 - Song.mp3` is
  "Song") and filed under its artist folder. In `Artist/Album/` with other songs it is on
  that album (`Album (1999)`: its year; `Album/CD2/`: disc 2), numbered as its name
  begins; a folder named as one for songs of no album (`Unknown Album`) gives none.
- **Lyrics.** Beside `Song.mp3`: `Song.lrc`, `Song.elrc`, `Song.<language>.lrc` (`Song.en.lrc`,
  `Song.pt-BR.lrc`; by name), then `Song.txt` and `Song.<language>.txt`; else the lyrics
  the audio file carries (an MP3's synchronised SYLT frame before words without times).
  A file or a tag that holds an address and nothing sung (what a
  release group writes there in place of lyrics: `www.t.me/…`) is not lyrics: the song
  counts as having none, and a line like that among real lyrics is left out.
- **Lyrics found online** (`ROXY_LYRICS_ONLINE=1`, off by default). Songs with no lyrics
  of their own are looked up at lrclib.net after a scan, one every 0.7 s: first by name,
  artist, album and length, then by the song's plain name (without "(2012 Remaster)" and
  the like), taking the entry of the same name and length (within 3 s), a timed one
  before a plain one. An entry marked as having no words does not end the look (the
  mark is sometimes wrong for a song filed under its full release name, and the same
  recording under its plain name has its lyrics); a song whose own name says it has
  none ("Instrumental", "Karaoke", "Off Vocal") is asked about under that name only,
  so that the sung version's lyrics are never put on it. What is found is kept with the song; a song nothing was found for
  is asked about again after 30 days; four failed questions in a row end the pass until
  the next scan. The question names the song to a service outside the house, which is
  why it is the owner's to turn on. A song's own lyrics are always the ones shown.
- **Loudness.** After a scan the server measures each song it has not measured yet (EBU
  R 128 / BS.1770, from the audio itself, a few songs at a time beside the scan: about a
  second a song): its integrated loudness and its true peak. The peak is what the
  song's sound reaches, without damage in the file: one reading (a tenth of a second)
  more than 4 dB over full scale that stands more than 3 dB over the song's tenth-highest
  is a damaged frame decoding to a spike, and is left out (gone by, the clipping guard
  of a player turned the whole song, and its album, down by it). A file that changes
  (its date or its size) is measured again; one that cannot be decoded is given up on
  after three tries, until it changes. Twenty such files in a row make the server try
  the meter on a tone of its own: if that fails too, nothing is given up on and the
  measuring stops until the next pass. A file that cannot be *opened* is not counted as a try: a drive that is away
  costs no song anything, and twenty such files in a row leave that music folder for
  the next pass. Each folder is judged by itself: the songs on another drive are
  measured all the same. Nobody waits for a measurement, so it gives way: its ffmpeg
  runs at a low priority, and no new song is begun while a film is being transcoded.
- **An album's loudness is measured as if the album were one file**, not worked out from
  its songs' figures. The standard measures in blocks of 400 ms and leaves out the ones
  more than 10 LU under the level of the whole, and which those are depends on the whole
  album: a quiet interlude between loud songs is left out of the album, though it has a
  loudness of its own. So each song also keeps how loud its blocks are (counted by
  tenths of a LU, a few hundred bytes), and an album is measured from all its songs'
  blocks together. Checked against ffmpeg measuring three files joined into one: -20.7
  LUFS as one file, -20.6 from the blocks; the mean of the three songs' own figures
  over their lengths gives -22.4. An album has its figures once every song of it that is
  there is measured (a song given up on is left out and does not hold it back). Its true
  peak is the highest of its songs'.
- Folders are looked at again every ten minutes (only new and changed files are read),
  at start, and on request.

## Objects

**Track**

| Field | Meaning |
|---|---|
| `id` | stable for the song (see "The same song") |
| `title`, `artist` | the artist as tagged (`"Joost, Ski Aggu"`) |
| `artistId`, `artists` | the main artist, and everyone credited as `[{id, name}]`, the main one first |
| `albumId`, `album`, `albumArtist` | absent when the file names no album |
| `disc`, `track`, `year` | absent when unknown |
| `genres` | the genres the file's tag names, as it spells them (`"Pop, Dance; Disco"` is three); absent when it names none |
| `durationMs`, `size` | |
| `rev` | which file the song is, as a name to compare: it changes when the file behind the song is another one or was written anew (its size or the time it was written is another), and at no other time. A song that was measured, had lyrics found or was listened to keeps it. **A client that keeps a copy of a song's file compares `rev` and nothing else** to know whether its copy is still a copy of the library's file; it is not to be taken apart. |
| `container`, `codec`, `bitrate` (bits/s), `sampleRate`, `bitDepth`, `channels`, `lossless` | how the file is encoded |
| `art` | hash of the picture to show (the file's own, else its album's); absent for none |
| `lyrics` | `"lrc"`, `"txt"`, `"embedded"` or `"online"` (found online, the song having none of its own); absent when there are none |
| `gainTrack`, `gainAlbum` | ReplayGain in dB, as tagged; absent when not tagged. An R128 gain tag is read only from an Opus file (RFC 7845); in any other file it is no gain. An MP3's gain is also read from the APEv2 tag mp3gain writes at its end and from an ID3 RVA2 frame, where its ID3 tag names none |
| `gainTrackPeak`, `gainAlbumPeak` | the peak the file is tagged with beside each gain, in dBFS (20 log10 of ReplayGain's REPLAYGAIN_*_PEAK); absent when the file tags none |
| `loudness`, `peak` | measured by the server: integrated loudness in LUFS and true peak in dBTP (see "Loudness" for what is left out of the peak); absent until measured |
| `albumLoudness`, `albumPeak` | the loudness (LUFS) and true peak (dBTP) of the song's album measured as one; absent until every song of it is measured |
| `measuredMs` | how long the song really is, in ms: the sound the server got out of the file when it measured it. `durationMs` is what the file states of itself, and a file can state anything. Absent until the file as it is now has been measured. **A player that decodes a whole song into memory goes by this length, and decodes none without it.** |
| `favorite`, `playCount`, `lastPlayedAt` | the profile's |
| `addedAt` | when the song came in (the file's time for a library read for the first time) |

**Album**: `id`, `title`, `artistId`, `artist`, `year`, `art`, `trackCount`, `durationMs`,
`addedAt`, `favorite`, `genres` (its songs' genres, the one most of them have first; absent
for none), `playCount` and `lastPlayedAt` (the profile's listens to its songs, and the last
of them).

**Artist**: `id`, `name`, `art`, `trackCount` (songs credited on), `albumCount` (listed
albums), `favorite`, `playCount` and `lastPlayedAt` (the profile's listens to the songs the
artist is credited on).

**Genre**: `name`, `trackCount`, `albumCount` (listed albums with a song of it). A genre
is known by its name without regard to capitals (the letters A to Z; an accented letter
is its own), spaces, hyphens and underscores: "Hip-Hop", "hip hop" and "HipHop" are one
genre, named by the spelling most of its songs use, on the genre list and on an album
alike. Nothing else is folded ("R&B" and "RnB" are two). `genre=` on the lists takes any
of the spellings; a name with nothing left after folding ("-") is a genre nothing has,
not "every genre".

**Playlist**: `id`, `name`, `trackCount` and `durationMs` (of the songs whose files are
there), `art` (the pictures of its first songs, up to four different ones, for a cover),
`createdAt`, `updatedAt`.

**Playlist entry**: a track with `entryId`, the id of its place in the list. A song can
be in a playlist more than once; removing and ordering go by `entryId`, never by song.

## Reading

| Method | Path | Result |
|---|---|---|
| GET | `/v1/music` | `{counts: {tracks, albums, artists}, scanning, version, shape, marks, recentlyAdded, recentlyPlayed, mostPlayed}`. `version`, `shape` and `marks` are the counters of "Keeping what was read" below. `counts.tracks` is 0 on a server with no music: a client then shows no Music section (the three lists are there then too, empty). `recentlyAdded` is a list of `{album}` or `{track}` (an album that came in is one entry, not one per song); the other two are tracks. |
| GET | `/v1/music/version` | `{version, shape, marks, scanning}`: the library's two counters and the caller's profile's (see "Keeping what was read"). |
| GET | `/v1/music/tracks` | `{total, tracks, version, shape}`. `sort`: `title` (default), `artist`, `album` (by album, then disc and track), `added`, `plays`, `recent` (last played; only played songs), `favorited`, `duration`, `year`, `random`. Filters: `q`, `artist` (everything the artist is credited on), `album`, `genre`, `yearFrom`, `yearTo`, `favorite=1`, `played=1`, `ids=a,b` (those songs, in that order when no sort is given; a song that is not there is simply not in the answer, an id named twice comes once, `ids=` with no id in it lists nothing; more ids than a page holds is 400). `limit`, `offset` (see "Pages"). |
| POST | `/v1/music/tracks/lookup` | body `{ids: [...]}` -> `{total, tracks, version, shape}`: the songs of these ids that are there, in the order asked (what `ids=` answers), for a client whose ids do not fit an address: a thousand ids are 37 KB of one, and a proxy in front of the server may take 8. At most 1000 ids (400 `too_many_ids` past that); none is no songs. |
| GET | `/v1/music/tracks/{id}` | a track |
| GET | `/v1/music/artists` | `{total, artists, version, shape}`: the artists who lead at least one song. `guests=1` adds those who only appear on others' songs. `sort`: `name` (default), `plays`, `recent`, `tracks`, `albums`, `favorited`, `random`. `q`, `genre` (credited on a song of it), `favorite=1`, `limit`, `offset`. |
| GET | `/v1/music/artists/{id}` | `{artist, tracks, albums}`: the songs the artist is credited on (most played first, then last played, then by title) and their albums, newest first. One who leads no song and only is an album's artist ("Various Artists") has their albums listed, those of one song too. A page of each at most: when `tracks` came full, `/v1/music/tracks?artist=<id>&sort=plays` reads on. |
| GET | `/v1/music/albums` | `{total, albums, version, shape}`. `sort`: `title` (default), `added`, `year`, `artist`, `plays`, `recent`, `duration`, `tracks`, `favorited`, `random`. `q`, `artist`, `genre` (has a song of it), `yearFrom`, `yearTo`, `favorite=1`, `singles=1` (also albums only one song of which is there), `limit`, `offset`. |
| GET | `/v1/music/genres` | `{genres, version, shape}`, by name: every genre the songs that are there name (`{name, trackCount, albumCount, art}`; `art` is up to four of its songs' pictures, absent when they have none). `version` and `shape` are the state of the library the list is of: in a large library that is still changing (a scan, a measuring pass) the list can be some seconds behind, and then says an earlier state than the other lists do, so that a client that keeps it asks again. |
| GET | `/v1/music/radio` | `{tracks, seed}`: songs that go with one thing, named by exactly one of `track=<id>`, `artist=<id>`, `album=<id>` (none or two is 400; one that is not there 404). `limit` (default 50, at most 200), `seed`. See "Radio". |
| GET | `/v1/music/mixes` | `{mixes: [{id, kind, name, note, trackCount, art}]}`: runs of songs made for the profile. See "Mixes". Empty in a library too small to make one from. |
| GET | `/v1/music/mixes/{id}` | `{mix, tracks}`: one of them with its songs in their order; 404 when today has no such mix. |
| GET | `/v1/music/albums/{id}` | `{album, tracks}` in disc and track order (a page of songs at most; `/v1/music/tracks?album=<id>&sort=album` reads on) |
| GET | `/v1/music/search?q=` | `{artists, albums, tracks, corrected}`, a few of each, best first: words in any order, a letter wrong, half a word, a song's words with its artist's ("counting star one republic"); of songs that fit alike, the ones the profile plays most. `corrected` is the query as it was read when a word had to be read otherwise than it was typed ("countin starz" → "counting stars"), else `""`: say "Showing results for …". The first 200 bytes and 12 words are looked for. (The lists' own `q` finds only what has every word as it is typed, of 8 words.) |
| GET | `/v1/music/tracks/{id}/lyrics` | `{source, synced, lines: [{ms, text}]}`; 404 when the song has none. At most 5000 lines and 256 KB of words, a line at most 32 times (what is past that is left out). Synced lines are in time order (`ms` is when a line starts); unsynced lines all have `ms` 0. |
| GET | `/v1/music/tracks/{id}/waveform` | `{levels: [...]}`: the song's shape, 400 levels from 0 to 255 from its start to its end, for a seek bar drawn as the song. Read from the file the first time it is asked for (a fraction of a second: ffmpeg gives the level of each stretch) and kept under the file's size and time. The loudest stretch is 255 and silence 0; between them the song's own range is spread out (its quiet level is drawn at a quarter of the height), since most music is mastered within a few dB and in proportion every song would be a block. 404 when the file gives none; 503 `waveform_busy` with `Retry-After` when it cannot be made now (too many are being read, or this one's reading ran out of time): ask again later. |
| GET | `/v1/music/art/{hash}` | the picture. `?w=<px>` resizes (never enlarges) to one of the fixed widths posters use. The address names the picture's bytes, so it is sent `immutable`: keep it for good. |

**Which way round.** Every sort has its own way: names from A, the shortest, and the
newest, the most played, the last played and the last favourited first. `dir=asc` or `dir=desc`
turns it around (anything else is ignored). What settles the order among equals is not
turned with it, so an artist's songs stay in their album order whichever way the artists
run. What a sort cannot place comes last both ways: a song with no year, an album never
played. Every order ends in an id, so a list read in pages has every row once (as long as
the library does not change between the pages).

**Random.** `sort=random` is an order with no meaning that is the same every time it is
asked for with the same `seed` (a whole number), so it can be read in pages. Without a
seed one is drawn; the answer names it (`seed`) for the next page. A seed is a number of
at most 53 bits, which every client can hold as a JSON number: a larger one is cut to
that, and the answer says the seed that was used. It is not a shuffle to gamble on: it
is made from the ids.

**Mixes.** Up to 50 songs each, made from the library's own tags and the profile's own
listens (no service outside the house is asked): `repeat` (played most in the last 30
days), `rewind` (played at least three times and not for 60 days), `unheard`, and one to
four each of `artist`, `genre` and `decade`, around what the profile plays most. A kind
with fewer than eight songs is left out. They are the same all day (the server's day), so
a tile and the page behind it hold the same songs; `id` holds from day to day
(`artist-<artist id>`), its songs do not. `name` and `note` are English. `art` is up to
three pictures, ones no mix before it in the list shows where there are such.

**Years.** `yearFrom` and `yearTo` bound the year (either or both). A song or an album
with no year is in no range.

**Radio.** A run of songs that go with a song, an artist or an album, for "more like
this". It is made from the library's own tags and nothing else: who leads a song and who
plays on it, its genres, its year. No service outside the house is asked, so nothing
about the library leaves it; that also bounds how clever it is. A song is closer the more
it shares: the same lead artist most, then that artist as a guest on someone else's song,
then a guest or collaborator in common, then genres (several count for more than one),
then years (within 3, within 10), then the same album. The closest come first with chance
mixed in, so a radio is not the same list every time: `seed` is the number the mixing
went by, the same number gives the same radio (while the library does not change), and a
request without one draws a number and names it in the answer. A song's radio starts
with that song. No artist gets more than a fifth of the run (three songs at least) while
other songs that go with the seed are left, so a radio from one song of a band with two
hundred is not that band's catalog, and one artist's songs do not follow each other
where that can be helped. When what goes with the seed runs out, the songs held back for
that share come next, and songs with nothing in common fill up the end only after them:
in a library where little else is like the seed, a radio is mostly the seed's artist. An
artist who only is an album's artist has a radio too, from the songs of their albums. The
songs come as the caller's profile sees them (`favorite`, `playCount`).

**Pages.** Songs, albums and artists are all read the same way. A request lists at most
1000 rows; `limit` asks for fewer, and no `limit` (or 0, or more than 1000) is 1000.
`offset` is where the page starts, and `total` how many rows the whole list has: a client
reads pages until it holds `total` rows or a page comes empty. Each page carries
`shape` (below). When it differs between two pages of one read, the rows of the list or
their order changed in between, a row may have been skipped or have come twice, and the
read is started over: twice at most, then what was read is taken (and read again when
`shape` next moves). `shape` stands still while songs are measured or have lyrics found
(`version` moves with each of them, several times a second while a large library is
first read: a read that compared `version` between its pages would not finish before
the server has). A list in the order of the profile's own listens or favourites can also
change its order with `marks`; a client for which that matters compares `marks` too.

## Keeping what was read

A client that keeps lists (a phone app with its own database, a browser's cache) has
three ways to learn that what it holds is still right, from the cheapest to ask.

**Counters.** `GET /v1/music/version` answers `{version, shape, marks, scanning}`.

- `version` counts every change to the songs, albums and artists: a file added, changed,
  gone or back, a loudness measured, lyrics found. It is the same number the lists and
  `/v1/music` carry. Looking at the folders again and finding nothing different does not
  move it.
- `shape` counts those of them that can change which rows a list has or their order: a
  song, album or artist that comes or goes, and a change to anything of theirs but what
  is filled in later (a picture, a loudness, what was measured of a file, lyrics found
  online). The lists and `/v1/music` carry it beside `version`. It is what a read in
  pages compares between its pages (see "Pages"); a client that keeps lists still goes
  by `version` to know that something it shows may have changed.
- `marks` counts every change to what the caller's profile noted: a favourite, a listen,
  a playlist made, renamed or deleted, a song put in one, taken out or moved. One
  profile's marks never move another's.

`version` and `marks` where they were: nothing the client keeps has changed. `version` alone moved: the
library's lists are to be read again, and with them what the profile made of them (a
playlist or the favourites lose a song whose file went, and get it back, with `marks`
standing still). `marks` alone moved: only what the profile sees of the lists
(`favorite`, `playCount`, `lastPlayedAt`, the playlists). The numbers only grow, but
mean nothing else: compare them for equality. A database restored from a backup can go
back to a number seen before with other contents; a client that must be right after that
too goes by the validators below.

**Validators.** Every answer of the "Reading" table (but the picture, which names its
own bytes) and the two playlist reads carry `ETag`, made of the answer's
own bytes, and `Cache-Control: private, no-cache`. A client sends the tag back as
`If-None-Match` and is answered `304` with no body when what it holds is still what
would be sent. Browsers do this by themselves. The server works the answer out either
way; what is spared is the sending and the reading of it. The answer is a profile's own
(`Vary: Authorization, X-Roxy-Profile`): never keep one profile's under another's name.

**Songs that are gone.** A song whose file went is not in any list any more (the server
keeps it, hidden, for 30 days, in case the file comes back). A client that holds songs
(downloads, a kept queue) asks for them by `ids=`: those that come back are there, those
that do not are gone.

## Playing

| Method | Path | Result |
|---|---|---|
| GET, HEAD | `/v1/music/tracks/{id}/stream` | the audio file as it is, with HTTP ranges: a FLAC is sent as the FLAC it is. Roxy Web's `<audio>` asks with the media cookie. `Cache-Control: private, no-cache` with an `ETag`: the address names the song, whose file can be replaced, so a kept copy is asked about before it is used. `format=original` (or `format=` with nothing) is the file as it is too. |
| GET, HEAD | `/v1/music/tracks/{id}/stream?format=&bitrate=` | the song converted, with HTTP ranges like a file. `format`: `opus` (Ogg, default 128), `mp3` (192), `aac` (MP4, 192) or `flac` (16 bits, 48 kHz at most: for a lossless file the player has no decoder for). `bitrate` in kbit/s is taken to the nearest of 64, 96, 128, 160, 192, 256, 320 (Opus stops at 256). More than two channels become stereo. Any other `format` is 400. |
| GET, HEAD | `/v1/music/tracks/{id}/stream?seek=frames` | an MP3 as a player that finds places in it by its seek data should read it: the file's own bytes after an ID3v2.4 tag of the server's whose one frame, `MLLT`, holds a reference at every frame of sound (its place and its time, to the millisecond) and one where the last ends. Such a player reads the first ID3 tag of a file and steps over the next (the file's own), and prefers an `MLLT` frame to the Xing table, which puts a seek up to two seconds from where the player then says it is in a file of varying bitrate. Ranges as for a file; an `ETag` of its own (the file's, with `-frames1`). Anything that is not an MP3, an MP3 no table can be made for, a conversion and a download are what they would be without it. The Android app asks every MP3 so, and keeps an MP3 on the phone so. |
| GET, HEAD | `/v1/music/tracks/{id}/download` | the same bytes as the stream (`format` and `bitrate` as there), sent to be kept: `Content-Disposition: attachment` with a name made from the song (`Artist - Title.flac`), not from the file it is on the server. |
| GET | `/v1/music/albums/{id}/download` | the album as one ZIP archive: its songs as they are on the server, in a folder named for the album (`Artist - Album (2019)/03 - Title.flac`; `2-03 - ` on an album of several discs). |
| GET | `/v1/music/playlists/{id}/download` | the playlist as one ZIP: its songs in its order, each with its place (`Name/001 - Artist - Title.mp3`). Found among the profiles of whoever asks, whichever profile the request names. |
| POST | `/v1/music/tracks/{id}/played` | body `{at}` -> `{playCount, counted}` (no body: now; a body that cannot be read, or an `at` that is no whole number, is 400). Counts one listen. A player sends it **once per play, when half the song or four minutes has been heard** (time skipped over is not heard), with `at` = the time it counted it, Unix ms. |
| GET | `/v1/music/plays` | `{plays: [{at, track}], next?}`: the profile's listening log, the latest listen first; every listen that was counted, with its time (a song heard five times is there five times). `limit` as the lists; `before=<next>` is the page after the one that gave `next` (the log is read by place, so listens made meanwhile do not shift it; no `next`: that was the last page); `since=<time>` (RFC 3339) bounds it to listens at or after it; `track=<id>` to one song. Listens of songs whose files went are left out. |
| POST | `/v1/music/playing` | body `{trackId, state, positionMs, player?, seq?}` -> 204. `state` is `playing`, `paused` or `stopped`: what the player is doing, for the owner's "Now playing" page and nothing else (it counts no listen and keeps no place). 404 for a song that is not there; 400 for `playing` or `paused` with no `trackId`. `stopped` needs no `trackId`. See "Saying what plays". |
| POST, DELETE | `/v1/music/favorites/{kind}/{id}` | 204. `kind` is `track`, `album` or `artist`. 404 for what is not there to be shown: an id nothing has, a song whose file went, an album or an artist with no song left (an artist who only is an album's artist is there while the album has a song). What is marked is listed by `favorite=1`, an album of one song and a guest-only artist too. An album all of whose songs are given another album name (or an artist respelled on all of theirs) takes its mark along to the new id. |

**Saving as files.** A browser saves by going to the address, so the three download
routes open with the media cookie as the stream does. An archive is written as it is
read: its first bytes go out at once and it takes no room on the server, which also
means its size is not known beforehand (`Content-Length` is absent). Songs go into it
as they are, not compressed: each is written as "deflated" in blocks that hold it
unpacked (a few bytes more than the file), because a reader that unpacks an archive as
it arrives can find the end of a deflated file from the data and of a plainly stored one,
whose size comes after it, not at all. A song whose file cannot be read when its turn
comes is left out and named in `not included.txt` inside the archive. Names are made
safe for every file system (no `/ \ : * ? " < > |`, no more than 120 bytes); two songs
that would have one name are `Name.mp3` and `Name (2).mp3` (or the first number no file
of the archive has yet). A person has two archives being written at most and the server
six; past that the answer is `429` with `Retry-After`, given before anything is read
for the archive. The two archive routes are counted against the rate limit like any
request (a song's download and stream are not).

**Conversions have a queue with an end:** two run at a time, 32 may be waiting or
running, and one person (on however many devices) may have asked for 6 of those. Past either the answer
is `429` with `Retry-After` (a request for a conversion already on its way always joins
it). A conversion still waiting for its turn when nobody waits for it any more is not
made.

**Conversions** are made once and kept: the first request for a song in a format waits
until the whole file is converted (a few seconds), every later one is served from the
copy, so seeking in a converted song is as exact as in a file. The copies are a cache (2
GiB, the longest unused go first) and are made again when the song's file changes.
A song that cannot be converted answers `500 {"error", "code": "cannot_convert", "ref"}`:
as a rule the file's doing, so asking again gets the same answer (the server does not
try again for a while either), and a player goes on with the file as it is. (The same
answer is given when the server itself could not keep the copy, its cache not being
writable, or ran out of time; those are not remembered, and the next request tries
again.) A file whose number of channels the library does not know is still brought to
stereo at most. `ref` finds the reason
in the server's log.

**A listen is counted once.** `at` is what tells one report from another: a report sent
again with the same `at` (the answer to the first was lost) is the same listen, and
answers `counted: false` with the count as it stands. A player should keep a report it
could not deliver and send it later, unchanged. The time is kept as given unless it is
in the future or more than 30 days old; then the listen is dated when it arrived. A
report without `at` is always a listen of its own.

**Saying what plays.** The server's owner sees who is listening to what on the same page
as who is watching (`GET /v1/sessions/active`, `kind: "music"`). The server knows how a
song is sent from the stream requests; who plays what, and whether it plays or is paused,
only the player can say. A player sends `/v1/music/playing` when a song starts, when it
is paused and when it goes on, and again every 15 seconds while it plays (the Android
app every 30 with the phone's screen off); `stopped` when
its queue is emptied or its page or app closes. A player that falls silent is shown
paused after 70 seconds (a video player after 35) and dropped after 3 minutes; one that said it paused stays for 30
minutes. A queue that was only put back when the app opened, and not played since, is
nobody listening: say nothing until something plays. A device has one music session and
one for what it watches, so music in one tab does not end a film left paused in another.

Reports can arrive out of order: a page that closes sends `stopped` while its last report
is still on its way. A player that sends `player` (a name of its own, at most 64
characters: a browser tab has one, an app one a start) and `seq` (a number that grows
with each of its reports) has them taken in the order it made them: a report older than
that player's last, or made before its `stopped`, is ignored, and a `stopped` ends only
what that player plays (another tab of the same browser goes on). Without them a report
is taken as it comes.

**Levelling.** A player that wants songs as loud as each other turns each one by
`target - loudness` dB (Roxy Web's target is -14 LUFS), but never up by more than
`-peak` dB, where it would clip. Among other songs of its album it uses `albumLoudness`
and `albumPeak` instead: every song of the album is then turned by the same amount, so
the album keeps its own balance (held by each song's own peak, the loud songs would be
turned up less than the quiet ones). Without a measurement, `gainTrack` / `gainAlbum`
say how far the song is from -18 LUFS (ReplayGain); a song levelled by such a tag alone
is turned up no further than `-gainTrackPeak` / `-gainAlbumPeak` dB, and not at all when
the file tags no peak (the tag gain of a loud master, with nothing to hold it, turned it
up 9 dB into clipping).

**Covers and streams are not counted** against the limit on API calls: a page of tiles
asks for a hundred covers at once, and a song is read in ranges.

## Joins

How Roxy Web plays the songs of an album into each other, for whoever writes another
player on Web Audio. All of it was measured, not reasoned: a test album is one
continuous ramp cut into four files, every sample that comes out of the player is
recorded (an AudioWorklet on its output), and a sample that does not follow the one
before it is a break, counted to the sample.

- A song that follows another on its album (same disc, the next track number) is decoded
  into memory and put on the audio clock for the sample the one before it ends at. A
  32 s album then comes out as 32.000 s with no break, also in a tab that is not being
  looked at: what is on the audio clock does not depend on the page's timers.
- **A start must be asked for a little ahead.** `start(context.currentTime)` happens some
  blocks of sound later than the clock read on the page says (the audio thread is that
  far on), so the song ends later than reckoned and the next one comes in over its end:
  640 samples early in the measurement. Roxy Web asks for every start `baseLatency` + 20
  ms ahead (at most 300 ms).
- **A start must be on a sample.** Started at a time between two samples, a buffer is
  played between its samples for its whole length (each sample worked out from its two
  neighbours): no longer the file's own sound, and duller at the top. Start times and
  offsets are rounded to the output's sample rate.
- The first song of a run starts at once from an `<audio>` element, and the decoded song
  after it is put on the clock from the element's own time, three seconds before its end
  and again with every reading until 0.4 s before (a hidden tab gets one reading a
  second). Measured: 0 samples off in most tries, 10 to 24 samples (half a millisecond)
  in some. It comes off the clock again if the element stops to load, is paused by
  something else, or the sound output is taken away. After a seek or a pause the first
  song plays from memory as well, and its end is joined to the sample.
- Songs that do not follow each other on an album, and all songs with "Gapless albums"
  off, are joined by starting the next element when the current one ends: 481 samples
  (11 ms) of silence a join in Chromium.
- The next song is fetched for it once the line has room: the song playing has 8 s in
  hand, and comes at least twice as fast as it plays (see "A slow line"). Where it has
  not, the next song is an element as well, begun once all of this one has come.
- Memory: decoded sound is 8 bytes for every moment of stereo at the output's rate (23 MB
  a minute at 48 kHz). At most two songs are held, the one playing and the next; a song
  is let go the moment it is neither; songs are fetched and decoded one at a time; a
  song too long for the device's share (192 MB on a computer that does not say how much
  memory it has, 64 MB on a phone) is played from an element instead.

## A slow line

What Roxy Web and the Android app do where songs come slower than they play, for whoever
writes another player (`apps/web/src/music/slowLine.ts`, `SlowLine.kt`):

- How fast the song playing comes is measured by how much more of it is there each second,
  in its own time, over the last 10 s (the app: 20). Under four seconds of it say nothing,
  and three seconds in which nothing came begin it anew.
  (Chrome keeps some seconds of a song to itself and says them just before they play: where
  next to nothing came in the last 2 s against the speed measured, Roxy Web goes by what
  comes from when the song ran dry on.)
- Whatever is fetched beside the song playing gives way first, when that song has under 3 s
  in hand and comes slower than it plays.
- A song that runs dry and comes at less than 95% of its speed is asked for again as a
  conversion, from where it stands: the best of 320, 192, 128, 96 and 64 kbit/s that takes
  at most 80% of what the line was seen to carry. The songs after it are asked for so from
  their beginning, for 20 minutes; found too slow again after that, for twice as long,
  three hours at most. Another network, or another quality picked by hand, ends it. The
  listener is told once. It is the same play: a listen is counted once, over both parts.
- A song without sound is only taken for dead when nothing of it came for 15 s. (In a
  browser by the `progress` event: opened in its middle, `buffered` does not tell.)

## Playlists

A profile's own. Another profile's playlist is `404`, as one that does not exist.

| Method | Path | Result |
|---|---|---|
| GET | `/v1/music/playlists` | `{playlists}`, the one changed last first |
| POST | `/v1/music/playlists` | `{name, trackIds}` -> 201, the playlist. `trackIds` is optional (the songs it starts with, in that order). A name is at most 120 characters; one that is empty is 400. A profile has at most 500 playlists (400 past that), and they hold at most 100 000 entries together (400 past that, here and when adding). |
| GET | `/v1/music/playlists/{id}` | `{playlist, tracks, total}`: its entries in its order. Songs whose files are gone are left out, and come back with their file. All of them, or with `limit` (at most 1000) and `offset` a page of them; `total` is how many it has. |
| PATCH | `/v1/music/playlists/{id}` | `{name}` -> the playlist |
| DELETE | `/v1/music/playlists/{id}` | 204. The songs stay. |
| POST | `/v1/music/playlists/{id}/tracks` | `{trackIds}` -> the playlist, with `added`: the entries that were made, in order, each `{entryId, trackId}` (fewer than asked when some of the songs are not there; none of them there is `added: []`, not an error). Added at the end, in that order; a song already there is added again. A playlist holds at most 10 000 entries (400 past that). A playlist's cover (`art`) is made from its first 400 songs. |
| POST | `/v1/music/playlists/{id}/remove` | `{entryIds}` -> the playlist. Entries that are not in the list are ignored. |
| PUT | `/v1/music/playlists/{id}/order` | `{entryIds}` -> the playlist: the list in its new order. Entries not named keep their order, after the named ones. |

**What a write answers.** Every write of what a profile noted (a favourite, a listen, and
each of the playlist writes above) answers with the header `Roxy-Music-Marks`: the
profile's `marks` (see "Keeping what was read") as they are after the write. A client that
keeps lists and finds `marks` there the next time it looks knows the change was its own.

A song whose file is replaced by another copy of the same song stays in its playlists.

## A history brought in from elsewhere

A profile's listening history from another service, read from a Google Takeout (the file
`watch-history.html` of "YouTube and YouTube Music", Takeout's own default, or
`watch-history.json`). The client reads the file and sends its entries as the file has
them, in pieces: an entry of the JSON file as it is, an entry of the web page as a string,
the page's text from one `<p class="mdl-typography--title">` to the next (the page's
dates are read in English, in the zone it names); the server keeps each entry, and
matches it to a song of the library by its title and artist (what one side adds to a
title, "(Official Video)", "[Remastered]", "feat. X", "- Remastered 2009", is not held
against it; a channel's name may run the artist's words together or end in "VEVO"; a
video titled "Artist - Title" is matched by those; never a song by its title alone). When
the library has several recordings of a song by that artist ("Song", "Song (Live)"), the
one the entry's title names is taken, and none when the title does not tell them apart. An
entry that is a song is a listen of it when the next entry began late enough for the song
to have played half its length or four minutes (Takeout says when a song began, not how
long it played: this is an estimate); the newest entry is not one until a later import
shows it played long enough. A listen counted this way is one of the profile's listens, with the
time of the entry; matching again counts none twice. Entries that are no song of the
library are kept: a song that a scan brings in later takes its listens then.

| Method | Path | Result |
|---|---|---|
| GET | `/v1/music/import` | `{entries, listens, short, other, missing, misses, video}`: entries kept; of them, listens counted; songs played too briefly, or not known to have played long enough (`short`); songs of the main site not counted (`video` false); entries of the music service that are no song of the library (`missing`), and the 50 such songs played most (`misses`: `[{title, artist, plays}]`). |
| POST | `/v1/music/import/takeout` | `{entries}`: at most 5000 entries of the file, as the file has them (8 MB at most: of the web page, send 2000) -> `{read, added, skipped}`. `skipped`: advertisements, removed or private videos, other products' entries. `added`: entries not kept before (the same file sent again adds none). A profile keeps at most 500 000 entries (400 `import_full` past that). A piece on a slow line is taken while it keeps arriving (at least 1 KB a second on average past the first two minutes, no pause of two minutes); one that stops is `408 body_timeout`: send it again. |
| POST | `/v1/music/import/match` | `{video?}` -> the summary as above, with `added`: the listens that were new. `video` (when sent) says whether songs played on the main site count as well as the music service's, and is kept; turned off, the listens it counted go. |
| DELETE | `/v1/music/import` | `{listens}`: the import is taken back. The listens it counted go and the songs' counts are lowered by them (a song's last time played is then its newest listen left); the entries go. The players' own listens stay. |

| GET | `/v1/music/import/aliases` | `{aliases: [{name, artist, gone?}]}`: the names the profile said its history gives artists of the library; `gone`: the library has no artist of that name any more (renamed by a retag), and the name matches nothing until it is said again. |
| PUT | `/v1/music/import/aliases` | `{name, artistId}` -> the summary as above, with `added`: says the history's name (as the history writes it: "Lilas") is that artist of the library (by its id: 幾田りら), and matches again. `artistId` "" takes the word back; taken back or pointed elsewhere, the listens the name brought go or move with it. 404 `unknown_artist`; at most 1000 names a profile (400 `too_many_aliases`). The matching also learns such names by itself, when two different songs under one are one artist's alone; what the profile said goes first. |

| GET | `/v1/music/import/matches` | `{matches: [{title, artist, plays, track: {id, title, artist}}]}`: the entries taken for a song of the library under another title or another artist's name, played most first (at most 200): what to look at when a match seems wrong. |

A start matches the imported histories again only when the build's matching rules are not the ones they were last matched with; songs that a scan brings in are matched every time.

The writes that count or take back listens answer with `Roxy-Music-Marks`.

## A year in music

`GET /v1/music/wrapped?year=&tz=` -> the profile's year in music (Roxy Wrapped): `year`
(the current one when left out, or the last with listens while the current one has none),
`tz` the listener's time zone by its name
(`America/Chicago`; the server's own when left out: the days, the hours, the streaks and
where the year begins are counted in it; 400 `unknown_time_zone`). Its listens are the
profile's listens of the library's songs and, from an imported history, the entries that
are songs the library does not have (`notInLibrary`): such a song is known by its title and
artist, counts for its artist and among the songs (`id` left out), not for an album or a
genre, and its minutes are the year's average song.

`{year, years, listens, minutes, days, songs, artists, notInLibrary, topArtists, topSongs,
topAlbums, topGenres, missing, months, weekdays, hours, newArtists, newArtistsTop,
biggestDay?, streak?, first?}`: `years` the years with listens, the latest first; the tops
10 (albums and genres 5), an album only when two or more of its songs were heard;
`missing` the songs not in the library played most; `months` January first, `weekdays`
Monday first, `hours` 0-23; `newArtists` the artists first heard that year (never before,
in the library or elsewhere); `biggestDay` `{date, listens}` (the earliest of equals);
`streak` `{days, from, to}` the longest run of days with one or more; `first` `{title,
artist, at}` the year's first listen. An artist (`topArtists`, `newArtistsTop`) has `song`:
their song of the library played most that year (what the story plays under them).

## Refusals by name

An error is `{"error": "...", "code": "..."}` where a client may want to tell it from
another of the same status; the words are for people and may change, the codes do not.
The music's codes are below; every code of the server, with the words Roxy's clients
show for it and the `ref` and `Retry-After` that come with it, is in
[errors.md](errors.md).

| Status | `code` | What |
|---|---|---|
| 429 | `rate_limited` | more API calls than the limit a second (`Retry-After`) |
| 429 | `too_many_at_once` | the device (or the account) has as many requests under way as it may, and none ended while this one waited |
| 429 | `too_many_conversions` | the device starts conversions faster than a player does |
| 429 | `conversions_busy` | as many conversions are waiting as may wait |
| 429 | `downloads_busy` | as many archives are being sent as may be |
| 400 | `too_many_ids` | more than 1000 ids in one request |
| 400 | `too_many_songs` | more songs in one playlist request than a playlist holds |
| 400 | `too_many_playlists` | the profile has 500 playlists |
| 400 | `playlist_full` | the playlist would hold more than 10 000 entries |
| 400 | `playlists_full` | the profile's playlists would hold more than 100 000 entries together |
| 400 | `too_many_entries` | more than 5000 entries of an imported history in one request |
| 400 | `import_full` | the profile keeps 500 000 entries of imported history |
| 408 | `body_timeout` | a piece of an imported history stopped arriving before its end: the line, not the file; send it again |
| 404 | `unknown_artist` | the artist a name of the imported history is said to be is not in the library |
| 400 | `unknown_time_zone` | the time zone a year in music is asked in has no such name |
| 400 | `too_many_aliases` | the profile has said 1000 names of its imported history are artists |
| 500 | `cannot_convert` | the song cannot be converted (asking again gets the same answer) |
| 503 | `waveform_busy` | the song's shape cannot be made now (`Retry-After`): not "this song has none", which is 404 |

## Folders (admin)

| Method | Path | Result |
|---|---|---|
| GET | `/v1/music/folders` | `{folders: [{id, name, root, reachable, tracks}], scan, loudness}` |
| POST | `/v1/music/folders` | `{path, name}` -> the folder; a scan starts. Refused (400) for a path that is not a readable folder, is already a music folder, or is inside or around one. |
| DELETE | `/v1/music/folders/{id}` | 204. The folder leaves the library (the files stay). Its songs are hidden but kept for 30 days, with their listens, favourite marks and playlist places, as songs whose file is gone are: a folder that brings them back (the same folder added again, the music moved to another folder) takes them over; after that they go. |
| POST | `/v1/music/scan` | `{force}` -> 202. `force` reads every file again, not only new and changed ones. Loudness is measured after it. |
| GET | `/v1/music/scan` | `{scanning, startedAt, finishedAt, done, total, folders, error, loudness}`. `loudness` is `{measured, total, measuring}`: how many songs have a measured loudness. `folders` is what the last pass did in each: `{folderId, name, files, added, updated, moved, missing, removed, failed, leftAlone, problems}`. |

`GET /v1/library/browse` (the folder picker) also says how many audio files a folder
holds (`audio`), beside `videos`.

## Not there yet

Media tokens for players that cannot send a header or a cookie; a stream that starts
before its conversion is finished; shared playlists; a play queue kept by the server.
