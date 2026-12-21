# Moving from Jellyfin, Plex or Kodi

Roxy reads a library as it already is: the same folders and names, and the `.nfo` files,
pictures and subtitle files beside the media. Nothing needs renaming. Roxy never writes into
the library, so it can run beside the server you have now, reading the same files, until you
decide.

This page says how to set that up, what Roxy reads, what it does differently on purpose, and
what it cannot do yet. It comes from a comparison of Roxy with Jellyfin 12.4, Plex 1.43 and
Kodi 21/22 on test libraries built from each one's documented conventions (December 2026).

## Running Roxy beside your old server

### The same folders, read-only

Mount your media into Roxy's container read-only, and name each library folder in
`ROXY_MEDIA_ROOTS` (or add the folders in the setup wizard or Account → Library):

```yaml
    volumes:
      - ./config/roxy:/config
      - /srv/media:/data:ro        # the folders your old server reads
    environment:
      ROXY_MEDIA_ROOTS: "/data/movies,/data/tv,/data/anime"
      ROXY_MUSIC_ROOTS: "/data/music"
```

- **One folder per library.** A library is one folder; a show split over two folders or two
  drives shows as two titles (see "Not supported yet").
- **Films or shows.** A folder with "movie" or "film" in its name starts as a film library,
  any other as shows; you can change it on the Library page.
- **Same paths are not needed.** Roxy does not need to see the files at the paths your old
  server or Sonarr and Radarr see them.
- **The first scan.** Roxy reads every file once with ffprobe and fetches posters and
  descriptions from TMDB (and AniList for anime): for a large library this takes a while, and
  both servers reading the same disk slow each other down.

### Ports

Roxy listens on **8096**: TCP for the web app and the API, UDP for the apps' "who is Roxy?"
broadcast on the home network.

| Server | Its ports |
|---|---|
| Jellyfin | 8096 (HTTP), 8920 (HTTPS), 7359/udp (discovery), 1900/udp (DLNA) |
| Plex | 32400, 32410-32414/udp (GDM), 1900/udp (DLNA) |
| Kodi | 8080 (web and JSON-RPC), 9090, 9777/udp |
| Roxy | 8096, 8096/udp |

Only Jellyfin clashes. Beside it, publish Roxy on another host port in the compose file:

```yaml
    ports:
      - "8097:8096"
      - "8096:8096/udp"            # Jellyfin uses 7359/udp, so this one is free
```

Roxy's phone and TV apps look for a server on 8096 and on 8097, and tell Roxy from Jellyfin
by its answer (`GET /v1/system/info` says `"product": "roxy"`). Docker's port mapping does
not pass broadcasts, so on a bridge network the apps find Roxy by that sweep; `network_mode:
host` lets the broadcast through too.

## Sonarr and Radarr

Roxy is told about imports by a **Webhook** connection, not by the arr's "Emby / Jellyfin",
"Plex Media Server" or "Kodi" connection:

1. In Roxy: Account → Webhooks → **New key for Sonarr** (and one for Radarr). Copy the key.
2. In Sonarr: Settings → Connect → + → **Webhook**. URL
   `http://<roxy-host>:<port>/v1/webhooks/sonarr`, method POST, a header `X-Api-Key` with
   the key, and the import, upgrade, rename and delete triggers. The same in Radarr with
   `/v1/webhooks/radarr`.
3. Test, then Save.

- **Keep the old connections.** Your Jellyfin, Plex or Kodi connection keeps telling the old
  server; the arr sends to each connection.
- **Don't re-point the Jellyfin connection at Roxy.** Roxy is not a Jellyfin server: it
  answers that connection with 404, so its Test fails at once.
- **What the Webhook connection gives.** It tells Roxy which file came in and for which
  episodes, what an upgrade replaced (watch state follows to the new file) and where a rename
  moved a file (history follows it).
- **Paths.** Usually nothing to set: Roxy finds the arr's path by its longest tail under a
  library folder, across containers, Windows drive letters and network shares. Details and
  the payloads: [api/arr-webhooks.md](api/arr-webhooks.md).
- **Bazarr needs nothing.** Roxy's folder watcher sees new subtitle files.
- **Lidarr has no connection to Roxy.** Roxy looks at the music folders every 10 minutes.
- **Without a webhook.** The folder watcher finds new files 30 seconds after the folders go
  quiet. A network share changed from another machine sends no events: such changes wait
  for the full scan every 12 hours, or Account → Library → "Scan for new files".

## What Roxy reads

"Yes" is what the comparison found working; "partly" and "no" say what is missing.

### Folders and names

| Layout | Roxy |
|---|---|
| `Film (Year)/Film (Year).mkv`, a film loose in the library folder, a film inside a grouping folder (`Marvel/…`) | yes |
| `Show (Year)/Season 01/…`, `Season 00` / `Specials`, flat shows with no season folders | yes |
| `S01E01`, `1x01`, `s01e01-e03` and other multi-episode files, date-named episodes, absolute numbers in season folders | yes |
| Provider ids in names: `{tmdb-…}`, `{imdb-…}`, `{tvdb-…}`, `[tmdbid-…]`, `[imdbid-…]`, `[tvdbid-…]` | yes |
| The same id in two libraries (a "4K" library beside the main one) | yes: a title in each |
| Versions in one folder (`Film - 2160p.mkv`, `Film [4K].mkv`), with their labels | yes |
| Extras: Plex's eight folders and suffixes (`Trailers/`, `-trailer`, `-behindthescenes`, …), Jellyfin's (`extras/`, `trailer.mp4`, `-clip`, …), show-level extras | yes |
| Specials numbered from 01 in a `Specials` or `OVA` folder | yes |
| Release tags in round or square brackets on a show folder (`[Group] Show (BD 1080p)`) | yes: not part of the name |
| Unicode names, decomposed (macOS) names, Latin-1 names, upper-case extensions | yes |
| `.ignore` (Jellyfin), `.nomedia` (Kodi), `.roxyignore` | yes |
| Plex editions `{edition-Director's Cut}`, in the film's own folder, flat in the library folder or a folder per edition | yes: versions of one film, named by their edition |
| Episode versions (`S01E01 - 1080p.mkv`, `S01E01 - Extended.mkv`) | yes, with their labels |
| Season extras (in a season folder) | yes: kept with the season, listed on the show's page |
| Loose `OVA`, `SP01`, `12.5`, `01-02`, `NCOP` files in a show folder, and a release's `SPs`, `NC`, `Menus` folders | yes: they stay with their show |
| Stacked parts (`cd1`/`cd2`, `pt1`/`pt2`, `part a`/`part b`, split episodes) | partly: every part can be played, as an entry of its own; they are not played as one item yet |
| `.plexignore` | yes |
| `.plexmatch` | no |
| Season and episode words in Japanese, Chinese and Korean (`第2季`, `第2期`, `シーズン2`, `시즌 2`, `第02話`, full-width digits) | yes |
| Disc folders (`VIDEO_TS`, `BDMV`) and `.iso` | no: skipped, shown as not supported |

### `.nfo` files and pictures

| What | Roxy |
|---|---|
| `movie.nfo`, `<file>.nfo`, `tvshow.nfo`, `season.nfo`, episode `.nfo` (UTF-8, UTF-16, Windows code pages) | yes |
| Ids: `<uniqueid>`, `<tmdbid>`, `<imdbid>`, `<imdb_id>`, `<id>` with `<episodeguide>` | yes |
| Title, sort title, plot, tagline, year, premiered, genres, status | yes |
| Age rating `<mpaa>` | yes, without what tools write around it (`Rated PG-13`, `US:PG-13`) |
| Ratings `<ratings>` (the default one, with its votes), else `<rating>` | yes |
| An `.nfo` without ids, or with `<lockdata>` | yes: it is the metadata, nothing is looked up |
| Cast and crew (`<actor>`, `<director>`, `<credits>`) | partly: the `.nfo`'s cast is shown where TMDB has none, with its directors and writers; no actor photos from `.actors/` |
| `<tag>`, `<set>`, all `<studio>`s | no: one studio is kept |
| Film posters: `poster`, `folder`, `cover`, `default`, `movie`, `<file>-poster`, and the film's own name (`Film (2010).jpg`, `.tbn`) | yes |
| Backdrops `fanart`, `backdrop`, `background`, `art`, `<file>-fanart`; logos `clearlogo`, `logo` | yes |
| Show posters `poster`, `show`; season posters `seasonNN-poster`, `season-specials-poster`, `season-all-poster`, and a poster inside the season's own folder | yes |
| Episode pictures `<file>-thumb`, `<file>.tbn`, `<file>.jpg` | yes |
| Local pictures over the providers'; a picture picked in Roxy over both | yes |
| Banner, clear art, landscape, disc art, several backdrops (`extrafanart/`), theme music, covers embedded in a video file | no (one backdrop is shown) |
| An `.nfo` or picture changed by your old server or a tool | yes: picked up by the next scan |

### Subtitles and audio

| What | Roxy |
|---|---|
| Sidecars named as Jellyfin and Plex document them: `Film.en.srt`, `Film.en.forced.srt`, `Film.en.sdh.srt`, `.cc`, `.hi`, `.default`, `.foreign` | yes |
| SRT, ASS/SSA, WebVTT, PGS (`.sup`), VobSub (`.idx`/`.sub`), MKS, SAMI | yes |
| Languages as two- or three-letter codes, names and regions (`pt-BR`, `zh-Hant`, `es-419`, `sr-Latn`), Bazarr's `pb`, `zt`, `ea` and names like `Portuguese (Brazil)` | yes; a word Roxy cannot read as a language is never turned on by itself |
| Subtitles and audio inside the file, with their forced, default and hearing-impaired flags | yes |
| Kodi's `Film-fr.srt`, `Film fr.srt`, `Film_fr.srt`, `.impaired` | yes |
| Subtitles in a `.zip` | no |
| `Subs/` or `Subtitles/` folders beside the video | yes |
| Recordings and camera files (`.ts`, `.m2ts`, `.tp`, `.trp`, `.rec`, `.nuv`, `.evo`, `.mxf`) | yes; in a browser a recording is repackaged, not converted, where it can be |
| HDR10 and HLG said only inside the video stream | yes |
| Audio in separate files (`Film.en.ac3`) | no |
| Chapters | yes: a list in the player, marks on the seek bar, next and previous chapter; no pictures of them |

### Music

| What | Roxy |
|---|---|
| ID3v2.3/2.4, Vorbis comments, APEv2, MP4 and WMA tags, several artists per tag, compilations, disc numbers | yes |
| MusicBrainz recording, release and release-group ids (albums of the same name kept apart) | yes |
| ReplayGain from tags, Opus R128; Roxy also measures loudness itself | yes |
| Lyrics in the file, `<song>.lrc`, `<song>.txt`, `<song>.elrc`, `<song>.<language>.lrc`, ID3 SYLT | yes |
| Album pictures `cover`, `folder`, `front`, `album`, `jacket`, `albumart`, `poster`, `default`, `thumb`, or embedded | yes |
| Artist pictures by Jellyfin's and Kodi's names in the artist's folder, at any depth (`Genre/Artist/Album`) | yes |
| Untagged files in `Artist/Album/NN - Title` | yes: artist, album and number from the folders and the name |
| Disc folders with no disc tags | partly: the discs' tracks interleave |
| CUE sheets, `.m3u`/`.m3u8`/`.pls` playlists, `artist.nfo`/`album.nfo`, composers | no |
| `.m4b`, `.tta`, `.mpc`, `.tak`, `.dff` | no |

## Different on purpose

- **Roxy never writes into your library.** No `.nfo`, pictures or lyrics are saved beside
  the media; what you change in Roxy is kept in its own database. That is what makes it safe
  to run beside another server, and to mount the media read-only.
- **An `.nfo` with ids is looked up, and its own fields win** (as in Jellyfin). Kodi takes a
  full `.nfo` as it is and looks nothing up; in Roxy that is an `.nfo` without ids, or with
  `<lockdata>`.
- **A subtitle in another language is never turned on by itself**, even when the file marks
  it default. Your language first, then a track with no language stated.
- **The same film in two folders is two titles**, not one with two versions (versions are
  files in one folder).
- **Folder symlinks are not followed, and links out of a library are refused.** File links
  inside a library are followed.
- **`.strm` files are not played.** The server would have to fetch whatever address they
  name.
- **`sample` files are skipped.**
- **Albums go by their tags.** "Album (Disc 2)" is an album of its own; disc tags join
  discs.
- **Matroska ordered chapters are not followed.** Episodes that link their opening and
  ending from other files play without them.
- **No Jellyfin or Plex API.** Their apps cannot connect to Roxy: use Roxy's web, phone and
  TV apps. Roxy answers their addresses with 404, and Sonarr's and Radarr's
  Jellyfin/Plex/Kodi connections with it too. The reasons are in
  [adr/0008](adr/0008-remove-jellyfin-compat-and-harden-auth.md): a second way to sign in,
  and account tokens in every media address.
- **No DLNA.** It has no sign-in.
- **One backdrop a title.** Several are read as one.

## Not supported yet

- **Watch history import.** Roxy starts with no history: watched episodes, resume points
  and favourites in Jellyfin, Plex or Kodi are not brought in. Only music listens come in,
  from a Google Takeout of YouTube Music (Account → Listening History).
- **Trakt sync.** Trakt is read for episode comments only.
- **Subsonic.** Music apps that speak it (Symfonium, Feishin, DSub) cannot connect.
- **Episode orders.** Roxy numbers episodes in TMDB's aired order. Absolute-order anime in
  one season (`S01E101`), DVD or story orders, `<displayorder>` and TMDB episode groups are
  not followed: an absolute number past the length of TMDB's first season gets no title or
  picture.
- **Several folders in one library**, and a show over two folders or drives.
- **Disc folders and images** (`VIDEO_TS`, `BDMV`, `.iso`).
- **External audio files.**
- **Stacked parts** played as one film or episode.
- **Collections** (`<set>`, box sets), video playlists, ratings of your own.

Favourites move as the Watchlist does: it holds shows and films. A favourite episode, season
or extra is not kept (the API refuses one: `not_a_title`).
