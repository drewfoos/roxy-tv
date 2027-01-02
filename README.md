# Roxy TV

A self-hosted media server with its own Android TV, phone and web apps: films and shows
whose styled subtitles play the way they were made on every screen, without the server
transcoding, a music library with players of its own, podcasts and audiobooks, and a manga
reader.

![Roxy TV's Home on an Android TV: the hero for The Legend of Korra with Continue: S4 E13, the side menu, and Recently added](docs/images/tv-home.jpg)

*Roxy TV on a budget Google TV.*

## Why

Many foreign shows and films come with ASS/SSA subtitles, which do far more than put text
at the bottom of the screen:

- translate a shop sign, a text message or a letter right where it appears
- give each speaker their own colour, font and position
- run karaoke over a theme song, lighting up each syllable in time with the music

On most TVs and phones, Plex and Jellyfin can't draw these. The server does it instead:
it transcodes the whole video live and burns the subtitles into the picture, every time
you press play. That costs CPU or GPU, picture quality, seeking speed, and buffering when
the server can't keep up.

Roxy puts the subtitle renderer (libass) in every app: libmpv on Android phones and
Android TV, libass in WebAssembly in the browser, using the fonts packed inside the video
file. The original file plays untouched, and the server never transcodes for subtitles.
The fonts are sent once, apart from the video, so a file with megabytes of them starts as
fast as one without.

## What you get

### Films and shows

- **Android TV**: built for the remote. Continue Watching up front (and on the launcher's
  Watch Next row), skip intro and outro, next episode, scrubbing with preview thumbnails,
  Dolby and DTS passed to the soundbar (or encoded to Dolby Digital when it can't take a
  track), audio sync and subtitle timing you can move, sign-in by scanning a QR code with
  your phone.
- **Phone**: the player opens over the app; swipe it down and it keeps playing as a small
  floating picture while you browse. Turn for full screen, picture-in-picture, offline
  downloads whose progress syncs when you're back online, and a player that follows the
  server from your home network to Tailscale and back mid-episode.
- **Web**: open the server's address in Chrome, Edge, Firefox or Safari; nothing to
  install. Files a browser can't play are converted for it as it plays.
- **Everywhere**: a profile for each person in the house, progress that follows you between
  screens, audio and subtitle language preferences per profile (subtitles in your language
  first, and never another language turned on by itself), a quality option for slow
  connections (GPU conversion on NVIDIA, Intel or AMD), and a Discover tab that can send
  requests to Sonarr and Radarr.
- **Episode comments** (phone and web, optional): what people wrote about an episode at
  [Trakt](https://trakt.tv), under the episode, with spoilers covered. Off until you enter a
  Trakt API key of your own. Roxy uses Trakt but is not endorsed or certified by Trakt.

### Music

- **The library**: your music folders, read by their tags (artists, albums, compilations,
  multi-artist songs), with playlists per profile, favourites, a radio made from your own
  library, synced lyrics (from the files, and optionally from lrclib.net), volume levelling
  (EBU R 128), and a yearly Wrapped.
- **Phone**: a music side of its own, switched from the top left: the player with the song's
  own waveform to seek on, the queue, lyrics in place of the cover, visualisers and
  backgrounds, songs kept on the phone for offline listening, and Android Auto.
- **Android TV**: a Music section in the side menu.
- **Web**: a player with gapless playback, an equalizer, lyrics and Milkdrop.
- **Your history**: bring in your YouTube Music listening history from a Google Takeout, and
  Roxy matches it to your library.

### Manga

- **Your volumes** (`.cbz`, `.cbr`), a folder for each series, with covers, descriptions and
  scores from AniList; several editions of a series side by side.
- **A shelf of your own**: volumes stand as books, as thick as they have pages, and turn
  their cover when you reach for one.
- **A reader** on the web and the phone: pages that turn like paper, one page, two pages or one long strip, right to
  left or left to right, chapters, zoom, and your place kept per profile.

### Podcasts and audiobooks

- **Podcasts** found by name, added by address (paid ones too) or brought over from another
  app, read straight from their own feeds. Your server fetches them: no podcast host learns
  who listens.
- **Audiobooks**: your own (MP3, M4B, FLAC, Ogg), and LibriVox's free ones, found by name.
- **A place that is never lost**: the same one on every device, also when the connection or the
  browser went away in the middle; each show's own speed; chapters; notes with times to press;
  a sleep timer; and a line of what is next.
- On the web and in the phone app, where episodes and books are kept on the phone for the road.

The full list is in [docs/FEATURES.md](docs/FEATURES.md).

## Install

### Server (Docker)

You need a Linux machine with Docker. A GPU is optional and only used for the lower
quality options.

```
git clone https://github.com/drewfoos/roxy-tv.git
cd roxy-tv/deploy
```

Open `docker-compose.yml` and, under the `roxy` service, point the media volume at your
library and list its folders in `ROXY_MEDIA_ROOTS` (and your music folders in
`ROXY_MUSIC_ROOTS`, manga folders in `ROXY_MANGA_ROOTS`, audiobooks in
`ROXY_AUDIOBOOK_ROOTS`, or add them later in Library settings). Then build and start it:

```
docker compose up -d --build roxy                                                      # AMD / Intel GPU, or none
docker compose -f docker-compose.yml -f docker-compose.nvidia.yml up -d --build roxy   # NVIDIA
```

Open `http://<server address>:8096` from a computer on the same network (another server
already on 8096? publish a different host port in the compose file). The setup wizard asks
for the server's **setup code** (Roxy Server writes it into its log when it starts without
an account: `docker compose logs roxy`, or `setup-code.txt` in its config folder), creates
your admin account, asks for a free [TMDB](https://www.themoviedb.org/settings/api) API key
for posters and descriptions, and lets you pick the media folders.

Library folders follow the usual layout (`Show Name (Year)/Season 01/...`,
`Movie Name (Year)/...`), the same one Sonarr, Radarr, Plex and Jellyfin use; Kodi's .nfo
files are read where you have them. Coming from Jellyfin, Plex or Kodi, or running Roxy
beside one of them: [docs/MIGRATING.md](docs/MIGRATING.md).

### Apps

- **Web**: nothing to install; open the server's address.
- **Android phone and Android TV**: one APK for both. For now it is built from source, see
  [docs/DEVELOPING.md](docs/DEVELOPING.md); the server can then offer your builds to the
  installed apps as updates. Once installed, the app finds the server on your network.

## Running it

Roxy keeps everything in one SQLite database in its config folder, and is built to keep it:

- **Upgrades**: the database is copied before every upgrade and put back if a step fails,
  so the build from before the upgrade runs on it; a build whose upgrade failed says why
  and waits instead of restarting in a loop.
- **Health**: `/healthz` for "is it up", `/healthz?deep=1` for "can it work" (the database
  writable, room on the disk, every library folder there), for a monitor such as Uptime Kuma.
- **A drive that is away**: a missing, empty or stand-in library folder never removes your
  library; watch history follows files that are moved, renamed or replaced.
- **Commands** (with the container running):

  ```
  docker exec -u roxy roxy roxy doctor                        # is the database whole? changes nothing
  docker exec -it -u roxy roxy roxy reset-password <account>  # a forgotten password, from the server's machine only
  ```

  To put a backup back: stop the server (`docker compose stop roxy`), copy the backup into
  its config folder, run `docker compose run --rm roxy roxy restore /config/<backup>.tar.gz`
  and start it again. Never copy a database over by hand: an old write-ahead log beside it
  undoes the restore.

- **Safety**: ffmpeg runs fenced (it can read your media and write only its cache), and
  files that only pretend to be media are refused.
  [docs/SECURITY.md](docs/SECURITY.md) has the details, reverse proxies included.

## Documentation

- [docs/FEATURES.md](docs/FEATURES.md): everything the server and apps do.
- [docs/MIGRATING.md](docs/MIGRATING.md): moving from Jellyfin, Plex or Kodi, or running
  beside them: what Roxy reads of your library, Sonarr and Radarr, ports.
- [docs/DEVELOPING.md](docs/DEVELOPING.md): building from source, the repository layout,
  every setting.
- [docs/SECURITY.md](docs/SECURITY.md) and [docs/DATABASE.md](docs/DATABASE.md): how the
  server is kept safe, and how its database is kept whole (backups, restores, upgrades).
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/ROADMAP.md](docs/ROADMAP.md),
  [docs/adr/](docs/adr/): design and decisions.
- [docs/api/native.md](docs/api/native.md): the `/v1` API the apps speak
  ([comments](docs/api/comments.md), [music](docs/api/music.md), [manga](docs/api/manga.md),
  [podcasts and audiobooks](docs/api/listen.md)).
- [docs/research/](docs/research/): how Plex, Jellyfin and other players handle subtitles,
  with sources.

## License

[GPL-3.0](LICENSE).
