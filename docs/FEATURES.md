# What Roxy does

The full feature list, server and apps. The short version is in the [README](../README.md).

## Roxy Server

(`server/`, Go 1.27, SQLite, jellyfin-ffmpeg run inside a fence)

### The video library

- Library scan of TRaSH-style folders (series/year/tvdb tag, SxxExx and absolute numbers,
  specials, sidecar subtitles, `S02E01v2`-style revisions, "<folder name> NN" files such as
  fan-edit arcs), ffprobe of every file, range-streamed direct play. The names Jellyfin's
  and Kodi's tests pin are read: an underscore beside SxxExx, "S3 E9" and "S01x02",
  "Show Season 2" and "[Group] Show (Season 2)" folders, seasons numbered by year,
  "- 12 END", sub-episodes (S01E01a), "Part III", episode ranges (capped at 50), dates
  written month first; a franchise folder ("Alien" holding Aliens) holds its films;
  trailers and samples named in the common ways are extras; "Bonus Features", "Disc 1",
  "CD1" and "Proof" folders inside a film's folder are not films; BDMV and VIDEO_TS
  folders are skipped; `.nomedia` is honoured.
- Libraries named the Plex and Jellyfin way: a title named with the same id in two
  libraries (a "4K" library beside the usual one) is a title in each, and a scan of one
  never touches the other's files; editions (`{edition-...}`), flat or in folders of their
  own, are versions of one film labelled by their names; split episodes (`pt1`/`pt2`,
  `Part 1`/`Part 2`) and films parted by letter are items of their own; an episode's
  versions (`S01E01 - 720p`, `- Extended`) keep their labels; a 3D or trailer-named version
  never plays by default; extras in a season's folder are the season's; `.plexignore` is
  honoured. Anime batches: OVA, SP and x.5 files and Specials, OVA and SPs folders are
  specials, NC and Menus folders and creditless openings are extras, release tags in round
  brackets leave the show's name, absolute ranges (`- 01-02`) are read, and so are the
  Japanese and Chinese season and episode words with full-width numbers.
- Kodi's .nfo files: read in UTF-8, UTF-16 and the Windows code pages, with ids from
  `<uniqueid>`, a URL, an episode guide (Kodi 16 and earlier, and Kodi 20's JSON), and
  Kodi 22's per-episode files for a multi-episode file; a release's stray .nfo is not the
  metadata. A title described only by its .nfo is never looked up online while its drive
  is away.
- Watch history follows files that are moved, renamed, remuxed and re-downloaded
  (departures kept 30 days and matched one to one; old ids lead to the new item). A title
  added again is dated by its file.
- A drive that is away never costs the library: a missing or empty root, a Docker stand-in
  folder with a few files written into it, a drive mounted inside a library, or a drive
  that goes mid-scan leaves every title as it was (a folder that really changed is
  confirmed by an admin). A library folder moved to another path is recognised as the same
  library. A full scan runs every 12 hours as a safety net under the file watcher, and
  folders the watcher cannot watch are logged.
- A file named as media that begins as a program, a script or an archive is never added,
  kept or sent.

### Metadata

- From TMDB and AniList with a local image cache and on-the-fly resizing (pictures made
  smaller a limited number at a time, one copy per size, a failure remembered); AniList
  sequel chains become seasons; missing and unaired episodes show as placeholders (an
  announced season or an episode with no air date yet reads "Not out yet"); age ratings
  are shown as issued (TV-Y7, TV-14, PG-13), with content reasons from TMDB or AniList
  tags; a series' cast is its whole run's (TMDB's aggregate credits); an anime's poster is
  AniList's unless it is small, then TMDB's; an art picker lets an admin choose any TMDB
  or fanart.tv banner, poster or logo, and the pick is locked against refreshes.
- Titles are ordered as people expect: "The" and "A" set aside, numbers by their size
  ("Part 2" before "Part 10"), accented letters with their base letter.
- Intro and outro markers from chapter markers, else by audio fingerprint across a season
  (Chromaprint, Intro Skipper's method); seek-preview thumbnails (trickplay), HDR ones
  tone-mapped and interlaced ones deinterlaced.
- A file's own chapters in the players: a list with where each starts, a gap in the seek
  bar where each begins, the name of the one that plays, next and previous (Shift+N and
  Shift+P on the web, channel or page up and down on a TV's remote).

### Playing and converting

- A Matroska file is sent as a player reads it in one pass (`?attachments=apart`): its
  fonts apart from its video (by their content at `/v1/sources/{id}/fonts`), so a file
  carrying megabytes of fonts starts as fast as one with none and each font is fetched
  once, in the app and in the browser; and the Tags most files keep after the video are
  not pointed at, so no player goes to the end of the file and back before the first
  picture. An MP4's text subtitles are served as a file of their own, so a player never
  reads the video back and forth for them.
- What a file is, read once and kept: its streams and languages (subtitle languages told by
  their text when a track is mislabelled), the picture's shape as shown, HDR10, HDR10+ and
  Dolby Vision (and Dolby Vision with no fallback), field order, each stream's bitrate
  (from mkvmerge's statistics when the container has none), the rate a display should be
  asked for, and whether the file ends before its header says. Files read by an older
  version of this are read again in the background.
- Subtitles: every text track of a file copied out in one read of it; a sidecar in another
  character set than UTF-8 is read in its language's code page; MicroDVD without a frame
  rate is timed at the video's; fallback fonts for Chinese, Japanese, Korean, Arabic and
  Thai for the web.
- Conversions for a lower quality or a browser that cannot play the file: H.264 with every
  subtitle track, font and chapter kept and audio chosen per track (5.1 kept where it can
  be), as Matroska or, for Firefox and Safari, fragmented MP4; the fonts apart for a player
  that has them already (`?attachments=apart`, so a restart at a far seek does not send
  them again), a quiet subtitle track never holding the first picture back, and every
  picture at its own time; on NVIDIA NVENC, Intel
  Quick Sync, VAAPI, AMD AMF or the CPU (CRF under the quality's rate as a ceiling; never
  more than the source can use). HDR is tone-mapped, interlaced video deinterlaced,
  surround made stereo or 7.1 made 5.1 held under full scale. A hardware encoder that stops
  working, or fails its test at start, is dropped for the CPU and tried again every 10
  minutes; an ffmpeg that sends nothing is ended and counted as such; when all conversion
  places are taken, one whose player stopped reading gives way to a new viewer.
- Every start of a video on a device can be timed (`player start` lines in the log: the
  file's facts, its fonts, the load, the first picture).

### Music

- Music folders read by their tags (`docs/api/music.md`), song first (an album is listed
  once two of its songs are there): multi-artist tags read whole (ID3v2.3/2.4, APEv2, MP4
  and Vorbis comments; Roxy reads the ones ffprobe garbles itself), artists told apart in
  joined tags (a "/" only where the file's own album artist says so), albums of one title
  kept apart by MusicBrainz release group, dates in any form, the original release year,
  covers kept once each (a square cover padded to a wide picture kept as the square),
  synced and plain lyrics (from the files, and optionally from lrclib.net), plays and
  favourites per profile, the file itself streamed (lossless stays lossless). A song keeps
  its history when its file is moved or replaced by a better copy, and a music folder
  removed or moved keeps its songs' listens, favourites and playlist places for 30 days.
- Playlists per profile (a song can be in one twice; entries are ordered and removed by
  their own id), a log of every listen (a report sent twice is one listen), loudness
  measured from the audio (EBU R 128, per song and per album, with true peaks; a gain
  read from tags never boosts past its peak), conversion on request (Opus, MP3, AAC,
  16-bit FLAC) made once, kept and served with ranges, a song's waveform, a radio made
  from the library's own tags, downloads of a song, an album or a playlist.
- A listening history brought in from a Google Takeout of YouTube Music (matched by title
  and a credited artist, never by title alone; taken back whole on request), and a yearly
  Wrapped (`GET /v1/music/wrapped`).
- Music Discover (`docs/api/music-discover.md`), when the owner sets up a music source
  (`docs/api/music-source.md`: an address and a key, as for the arr apps; Roxy itself
  knows no catalogue and fetches nothing): rows of songs the library lacks, per profile
  (from an imported history, like the songs it plays, new from its artists, artists like
  them), a search, an artist's and an album's page, "not interested", and the getting of
  one song at a time, which lands in a music folder and becomes the library's own song.
  Everything shown is checked against the library first; pictures are the server's own
  copies.

### Manga

- Manga folders (`docs/api/manga.md`): ZIP and RAR volumes read in place, never unpacked to
  disk; series, editions, extras, volume numbers and chapters from the names of folders,
  files and pages; long strips told from pages by their shape; descriptions, scores,
  covers and banners from AniList, matched by name and year.
- How far each profile is in each volume, kept when a file is moved or renamed; an older
  word never undoes a newer one. How each profile reads each series, its edition included.

### Podcasts and audiobooks

- Podcasts (`docs/api/listen.md`): found by name or added by address, read straight from
  their own feeds (RSS and Atom, paid ones too), kept up with about as often as each show has
  something new; notes as plain paragraphs with the times in them to go to, chapters from the
  feed, the file or the notes; shows taken over from another app and back by an OPML list.
- An episode is fetched once, sent on while it still comes in, and every device plays that
  copy: many hosts send each listener other adverts, and a place in one file is not the same
  place in the next.
- Your own audiobooks: folders of MP3, M4B, FLAC or Ogg files, read and never written to. Which
  files are one book (discs, chapters, parts) is told from the folders and the names, what it
  is called from its tags and then from them; chapters, covers and the place kept when a book
  is moved.
- Free audiobooks from LibriVox's recordings, found by name and fetched as they are heard.
- Per profile: what it follows, its place in everything, what is next in line, and the speed
  and the skipped start and end of each show. A place told late never undoes a newer one.

### Requests (Discover)

- Discover: trending, seasonal anime, search, filters, title pages with per-season and
  per-episode requests sent to Sonarr and Radarr, with live download status (progress,
  time left, stalled, failed with the reason, nothing found yet) and Search again / Try
  another release; until Sonarr and Radarr are connected the app offers to set them up.
  Sonarr and Radarr webhooks keep the library in step without a rescan. An anime's films
  are listed among its seasons from AniList's graph, with what is between the seasons
  requested with them.
- Requests go straight to Sonarr and Radarr. They are offered only once Sonarr
  or Radarr has a root folder and a quality profile chosen in the settings (an address and
  key alone, say from the environment, are not enough). Requests follow a hand-tuned arr
  setup rather than fighting it:
  - Anime goes to its own root folder and profile (series and films); anime are added as
    series type "standard" by default, with a setting for "anime". An optional older-anime
    profile catches shows that first aired before 2010 and have ended, which often exist
    only as DVD or 480p releases.
  - New series are searched season by season, so season packs are found; Sonarr's own
    search on add (episode by episode) is never used, because the one stray episode it
    grabs blocks the pack.
  - A show Sonarr has but does not monitor is treated as kept by hand: the request is
    refused rather than turning on downloads for the whole series.
  - Any request can be removed by who asked or an admin, failed and declined ones too;
    a series Sonarr cannot know (no TVDB id) is refused at once, with the reason.
  - A finished import shows up in seconds, from the webhook or from the request tracker
    noticing the new files.
  - With Prowlarr configured (`ROXY_PROWLARR_URL`, `ROXY_PROWLARR_API_KEY`), Roxy finds
    the season releases whose names Sonarr cannot read (such as "(Season 1)"): it rewrites
    the name, has Sonarr score it, and pushes it only when it beats both Sonarr's best pack
    and its episode-by-episode result. Twice a day it looks again at finished seasons whose
    grabs were all sub-only, because dubs often land weeks after the subs and Sonarr never
    goes back to look. Sonarr still decides every push.
  - Status reads what is happening: a just-added series is "loading the episode list",
    a release grabbed a moment ago is queued, a complete season with one upgrade in
    flight is complete ("Upgrading S1 E2 to a better release").

### People, devices and watch state

- First-time setup like Jellyfin's, guarded: a new server has no accounts and writes a
  setup code into its log; whoever has the code creates the admin (account, TMDB key,
  media folders). After that the setup door is shut.
- Users with device tokens, profiles with AniList character avatars (saved per series by a
  slow background worker), per-profile watch state and favourites, a Home feed. Sign-in by
  phone: a TV or browser shows a QR code and a six-letter code, and a signed-in phone
  approves it; the sign-in page's poster wall comes from the server's own library.
- Continue Watching and a show's Play agree on what comes next: a rewatch starts only on a
  second viewing of a regular episode (a special or OVA watched after the finale never
  brings episode 1 back), an aired episode that has not arrived yet is waited for two
  weeks rather than skipped, anything untouched for a year drops off, and "Remove from
  Continue Watching" holds until the show is played again. A saved audio or subtitle choice
  is kept with its track's language and title, so a replaced file never gets another
  language.
- Device Management lists every device signed in with the login (online or not, what it
  is playing, home network / Tailscale / internet, the address only behind Show) and can
  sign any of them out; a device nobody has used for 180 days is signed out. "Play on"
  sends to a device's newest connection, and a device's other screens hear when its watch
  state changes.
- Saving settings from an older app never wipes a setting it does not know about.

### Running it and keeping it safe

- Security-audited (2026-11-03, again 2026-12-18): MKV attachments served only as fonts,
  symlinks out of the media folders refused at scan and serve, every ffmpeg started inside
  a fence (Landlock and seccomp: it reads system folders and the media, writes only the
  cache), ffmpeg inputs limited to local files, API keys good only for the webhook and
  ingest endpoints, `X-Forwarded-For` believed only from `ROXY_TRUSTED_PROXIES` (read past
  every trusted proxy), a rate limit that keeps nothing for a refused request and cannot
  be made to grow, capped headers and bodies, a strict CSP on the web app, device tokens
  that expire after 180 days unused, an account-wide slowdown on wrong passwords that never
  locks the owner out, a LAN discovery beacon that answers only the home network and
  Tailscale. (`docs/SECURITY.md`)
- The database (`docs/DATABASE.md`): copied before every upgrade and put back if a step
  fails, so the build from before runs on it; a build whose upgrade failed says why and
  waits instead of copying again in a loop; one server to a data folder; an empty or
  missing database beside the server's own copies is refused, not started anew. Commands:
  `roxy doctor` (is the database whole: changes nothing), `roxy restore` (a backup put back
  without an old log undoing it), `roxy migrate` (an upgrade rehearsed on a copy),
  `roxy reset-password` (a forgotten password, on the server's machine only).
- `/healthz?deep=1` says whether the server can work (the database writable, room on the
  disk, every library folder there, no upgrade left half-done), for a monitor. A crash in
  any background job is caught per item and the server goes on; the process's memory,
  goroutines and open files are on an admin page.
- LAN discovery (a UDP beacon on 8096), in-app APK updates (the package, its signing
  certificate and its sha256 checked), server-served Terms of Use and Privacy. (The
  Jellyfin-compatible API was removed; see ADR-0008.)

## Roxy Android app

(`apps/android/`, Kotlin, Jetpack Compose, libmpv (our own build: mpv 0.42 and FFmpeg with
our patches) for video, Media3 for music; minSdk 28, targetSdk 36; version 0.8.17)

- One APK with two layouts, shown on the launcher as **Roxy TV**: a phone layout and a TV
  layout (landscape, D-pad). The phone has a side for each part of Roxy (shows and movies,
  music, manga, podcasts and audiobooks), switched from the hat at the top left of every tab,
  each with its own bottom bar (Home / Discover / Browse / My Lists / Account; Home / Library /
  Playlists / Search; Home / Up Next / Library / Find); the TV has a side menu (Search,
  Home, My Lists, Discover, Browse, Music, Settings; Back opens it from any page and returns
  to where you were).
- Video player on libmpv with libass: a file's own fonts fetched apart and kept, about 50
  fallback fonts bundled, hardware decode for HEVC 10-bit, 4K HDR10 and AV1 where the
  device has it, software decode for Hi10P. Styled subtitles are rendered by a thread of
  their own, ahead of the picture where they can be, and a frame of them that has not
  changed is not rendered again: typesetting too heavy for a television's processor comes
  a moment late instead of holding the picture, and a sign of many layers reaches the GPU
  as one picture. On the phone the video plays at the top of the
  episode or movie page, which lies over the app: swipe the video down (or go back) and it
  docks as a small floating picture that keeps playing while the app is used, tap it to
  open it again. Turn the phone for full screen, swipe home for picture-in-picture. Skip
  intro / outro (at the segment's start), auto-skip, next-episode queue, and a seek bar
  with a picture of the place: a finger slides the dot along from where the video is and
  never makes it jump to the finger; on a television Left and Right look for a place over
  the video standing still, OK goes there and Back leaves the video where it was. There,
  Skip and the next episode's card stand in the bottom right corner, one at a time and
  never on the controls: the card counts down on its own "Play now", going to "Watch
  credits" stops the count, and Back puts either away without leaving the video.
- Tracks and timing: subtitles in the profile's language first, and never another language
  turned on by itself (dialogue before SDH, styled before plain); "Audio sync" per sound
  output and "Subtitle timing" per title, kept on the device.
- Sound on the TV: Dolby and DTS sent untouched to a soundbar that takes them, surround it
  cannot take encoded to Dolby Digital once; at another speed the sound is decoded instead;
  a refused stream is opened again at once, a soundbar switched off and on gets its sound
  back by itself, and a pause keeps what was queued.
- Connections: a Quality menu (the file itself, or a conversion lighter than it: 1080p light
  at 2 Mbit/s, 720p at 1.2, 480p at 0.6, larger ones for 4K films), each with what it takes
  of the line, and **Auto**, which the player starts with: the file itself at home, elsewhere
  what the link was last seen to have room for, down once to the best that fits when it gets
  slower, and up again when a better stream, opened beside the one that plays, comes in fast
  enough. Another quality is changed to while the film plays on: mpv opens the new stream
  ahead of the picture and goes over to it at a keyframe (our mpv patch). It follows the
  server between its addresses (home network, Tailscale) mid-episode; it pauses at the
  position while the server is away and carries on when it is back.
- Files it cannot play as they are: native HDR that will not open plays on the normal
  output, an interlaced file opens as a conversion (which deinterlaces), a file cut short
  ends where its bytes do and counts as watched; the display is asked for the file's real
  frame rate. A dark-mode switch or a keyboard connecting does not interrupt a video, and a
  paused video stays paused when Android ends the app in the background.
- Music on the phone: Home with mixes and rows (recent, most played, new), the Library
  (songs, albums, artists, genres), playlists (made, filled, reordered), search with recent
  searches, album, artist and playlist pages; the player with the song's own waveform to
  seek on, the queue (carried rows, shuffle, repeat, autoplay of similar songs at the end),
  hearts, a song's menu, synced lyrics in place of the cover, visualisers, backgrounds from
  the cover and seasonal themes; volume levelling (Off, Quiet, Normal) and 24-bit FLAC kept
  24-bit; songs kept on the phone for offline listening; Android Auto (covers, the heart
  and shuffle in the controls); a headset's Play picks the queue up after a reboot;
  Wrapped; the YouTube Music history from a Takeout zip.
- Podcasts and audiobooks on the phone: the web's pages and its player's rules (see "Roxy
  Web"), with a side, a bar and an open player of their own. Episodes and books are kept on
  the phone and play with the server away; where one is in them waits on the phone and is told
  later, each with when it was. It sounds with the screen off, with ten seconds back and thirty
  on in the notification, on the lock screen and for a headset's buttons, whose Play goes on
  with whatever sounded last, a song or an episode. Shows are added from Find, by an address,
  or from the file another app saves.
- On the TV: a Music section (the library, "now playing" with its queue or lyrics, the same
  queue, hearts and menus as the phone), and the launcher's Watch Next row kept in step with
  Continue Watching.
- Offline downloads (Netflix model): per episode, per season, or a whole title, with
  resume, Wi-Fi-only, a storage check, offline playback and progress that syncs later; a
  download whose file the library replaced starts again from the new file.
- The login screen lists servers found on the network; tap one to fill the address. A
  found server must advertise its own or a private / tailnet address, and the app pins the
  server it signed in to. Setup wizard on the phone and a separate one on the TV built for
  the remote.
- Survives server restarts: downloads wait and resume by range, progress is queued and sent
  later. Updates install only when the APK is this app, signed with the same certificate,
  newer, and matches the sha256 the server published.
- A film's page is a film's own, not a series' with one episode in it: its picture (upright on
  the phone, beside the words on the television), what it is, Play and what is left of it,
  Download on the phone, the story and who is in it, then what is like it and its extras; on
  the television all that is known about it stands at the foot.
- Browse on the phone: kinds as chips (All, Series, Movies), a filter of genres, sorts
  (Newest, A-Z, Year, Rating) over a poster grid.

Changes are proven by unit tests and drawn screens (Robolectric) and, for the player and
sound, by desktop builds of the app's own mpv; the phone layout runs on a high-end Android
phone and the TV layout on a budget Google TV, where the player's sound and picture are
checked by hand.

## Roxy Web

(`apps/web/`, TypeScript, React, Vite; started 2026-10-26)

- The computer client: Crunchyroll's layout at desktop width (`docs/design/roxy-look.md`),
  the same `/v1` API as the Android app, served by the server itself at `/`.
- First-time setup in the browser (the same steps as the phone), Device Management, card
  menus and hover panels with the synopsis on every row, rows that drag sideways.
- Film, series and Discover title pages after the app's film page: the art fades into the
  page with the logo, facts, story and buttons on it, and plain rows follow (cast by
  language, what is like it, extras, everything about it). A film's art fills the window; a
  series has a low banner that names the next episode, with its episodes on screen under it,
  as a row that opens there or all at once as a grid. One question to the server.
- Sign-in over a poster wall (password, or approve from a phone), "Who's watching?" as on
  the apps, Browse with a category list and genres, Discover with title pages, request
  status and download progress, and the Sonarr / Radarr settings for admins.
- Playback is the browser's own decoder: MKV, H.264 (8-bit and Hi10P), HEVC 10-bit (GPU),
  AV1 in Chrome and Edge; Firefox and Safari get fragmented MP4 (a remux, or a conversion
  where the browser cannot decode the codec); anything a browser cannot play starts as a
  conversion by itself. ASS/SSA rendered by jassub (libass in WebAssembly) with the file's
  fonts, fetched apart; plain subtitles drawn with fallback fonts for Chinese, Japanese,
  Korean, Arabic and Thai, long lines wrapped, right-to-left lines laid out as such, sized
  to the window on 4:3 pictures; subtitle timing moved with Z and X and kept per title.
  Subtitles in the profile's language first, never another by itself; a forced track over
  audio in the viewer's language. A dropped stream is reopened where it was (and the
  player says so when it keeps dropping), the player waits for a server that is away, and a
  page left open past a day renews its media token. Verified in Chrome on every file in
  the test library, including the KonoSuba opening and ending karaoke, and in Firefox.
- Another quality is changed to without a break: the new stream opens behind the picture,
  from a few seconds ahead of the viewer, while the old one plays on, and takes its place
  when the film gets there; where nothing is left to play on, the last picture stands until
  the new one is up.
- **Auto**, the quality a browser starts with, follows what the connection carries, by the
  app's rules: seen on the video itself, down as soon as it must, up without anything to be
  seen of it. A quality picked by hand is played as picked.
- Music: a library by songs, artists, albums and playlists with search, and a player bar
  that stays across pages (queue, shuffle, repeat, media keys, synced lyrics). Sound goes
  through the browser, so through the system's own mixer. Everything can be played next,
  put at the end of the queue or added to a playlist from its menu (the three dots, or
  the right mouse button); the queue and a playlist are put in another order by dragging
  a row's handle (or the arrow keys on it). Songs that follow each other on an album are
  joined on the audio clock, to the sample (the next one is decoded ahead; other joins
  start the next element when the current one ends). Measured with a test album cut from
  one continuous signal, every output sample recorded: no break and no sample that is not
  the file's own with gapless on, 11 ms of silence a join with it off (`docs/api/music.md`,
  "Joins"). Two decoded songs are held at most. Volume levelling from the server's
  measurements, a streaming quality for slow connections, a visualizer (bars, mirror,
  wave, ring, and the Milkdrop pictures: the open-source butterchurn, fetched when
  picked) and a page that says how the song playing is sent and joined. A song has an
  address of its own (`/music/song/<id>`): it is what the address bar shows while "now
  playing" is open, and what "Copy link" gives. An equalizer for headphones (Playback
  settings, Equalizer): a headphone's correction picked from a short list, which are the
  open AutoEq project's results (MIT), or any AutoEq "Parametric EQ" or Equalizer APO
  setting pasted in; the filters are the Audio EQ Cookbook's, made for the rate the
  sound leaves at, with the curve of what they do drawn beside them. In "now playing" the
  line to seek on is the song's own shape (its quiet and loud parts, worked out by the
  server from the file), what has played bright and the rest dim. Lists are put in another
  order by carrying a row: it goes with the pointer and the others make room. Laid out
  for a phone, for the desktop and for very wide screens (up to fourteen tiles a row; an
  album's songs beside its cover, a list never wider than can be read across). A listen
  is counted from what was heard, kept until the server has it, and the queue with its
  place survives a reload and a change of profile. Wrapped (`/music/wrapped`) and the
  Listening History page that brings in a YouTube Music Takeout.
- Manga: a page that opens on what is being read, the library with search and five orders, a
  page for each series (its editions, its volumes with how far one is, the anime made from
  it when the library has it), and a reader over the whole window: one page, two pages or a
  long strip, right to left or left to right, whole page or full width, zoom by wheel,
  pinch or keys, a slider with a small picture of the page under it and marks where chapters
  begin, the next volume a press after the last page, keys for all of it. The pages ahead
  are loaded before they are turned to. A place the server did not take is kept in the
  browser and told later.
- The music's bar can be closed on every page: the music stops, and Undo brings the queue back.
- Manga on a slow line: the pages looked at come first, and at the size they are drawn at; zoomed in, the page as it is in its file.
- Podcasts and audiobooks: a page that opens on what was heard last, with what is new, what is
  next (put in order by hand), the shows, the books and what there is out there; a page for
  each show (its episodes fifty at a time, searched, the played ones left out, oldest or newest
  first) and for each episode and book (its chapters, its notes, and the player at its full
  size). One thing sounds at a time: a podcast stops the music, a song the podcast, and the bar
  at the foot is that of whichever was started last. Ten seconds back and thirty on, the line
  with a gap where a chapter begins, a speed for each show, a sleep timer (some minutes, the end
  of the chapter, the end) that gets quieter before it stops. After a pause it begins a little
  earlier, the longer ago the more; paused for a while, it goes to where another device left it
  and says so. A place the server did not take is kept in the browser and told later.
- On a phone the hat at the top left opens the list of Roxy's parts, as in the app.
- Home: a press anywhere on the big card opens the title.
- Manga, how it looks: volumes stand as books on a shelf, their backs cut from their covers
  and as thick as they have pages; one comes out and turns its cover under the mouse (or at
  a first tap), and a pressed cover becomes the page it opens on. Banners are drawn in ink
  and screentone and take their colour where the mouse is (WebGL; else the picture as it
  is). Pages turn over like paper, in the hand of the finger that turns them, or slide, or
  change at once; the light behind them takes their colours. Covers instead of books, and
  plain backgrounds, are a press away; where less motion is asked for nothing flies or turns.
