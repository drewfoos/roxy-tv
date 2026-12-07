# Security: what Roxy does, and what it leaves to you

Roxy Server is written for a home: a few people, a library the owner collected, a network
the owner runs. This page says what the server defends by itself, where its defences end,
and what is yours to arrange.

## First-time setup

A new server has no account. The first person to open the app or the web page creates the
admin, and two things are asked of them:

- **They come from the home network.** The connection's own address has to be private
  (forwarding headers count only from `ROXY_TRUSTED_PROXIES`, and a public address
  anywhere in them fails).
- **They know the setup code.** The server makes one when it starts without an account,
  and writes it into its log and into `setup-code.txt` in its data folder
  (`docker compose logs roxy`). The wizard asks for it.

The address alone does not show who somebody is. A guest on the Wi-Fi has a private
address; and wherever the client's real address is hidden from the server (Docker Desktop
hands every client over from its own gateway, a plain TCP tunnel from the internet arrives
from the tunnel's local end) everybody has one. Only the owner can read the server's log.

Ten wrong codes and a new one is made. Once the admin exists the code and its file are
gone and setup is closed for good. `ROXY_ADMIN_PASSWORD` creates the admin at start
instead, with no wizard and no code.

## Sign-in and transport

- Passwords are bcrypt hashes; sign-in is throttled per address and per name; every
  sign-in is a device with its own token, which the owner can end.
- **Roxy serves plain HTTP.** On the home network and over a VPN such as Tailscale that
  is the usual arrangement, and it means what it says: on the home network a password
  travels unencrypted, readable by whoever can watch that network. A VPN encrypts the
  path itself.
- **Do not publish the port to the internet as it is.** Put a reverse proxy with HTTPS
  in front and name it in `ROXY_TRUSTED_PROXIES`, or reach the server over a VPN.
  Behind HTTPS the server sends `Strict-Transport-Security`, and the browser's cookie is
  marked `Secure`.
- The apps do not send a login by plain HTTP to an address outside the private ranges.
  The web page cannot know as much about its own address, so it warns above the form
  instead, and the server logs a warning each time a password arrives unencrypted from
  outside the private networks.

## The web app and its token

The web app keeps its sign-in token in the browser's local storage and sends it as a
header. A script running in the page could read local storage, so the defence is that
no foreign script runs there:

- the Content-Security-Policy allows scripts from the server only (no inline script, no
  `eval` in the page; the subtitle renderer's worker alone may build functions);
- the app never builds HTML from data (no `innerHTML`; a test fails if one appears);
- files a library can carry (fonts, subtitles, pictures) are served as data: fixed
  content types, `nosniff`, and a sandbox policy on attachments;
- links out are built by the server from provider ids on fixed `https://` prefixes.

### The cookie

What a page has the browser load by itself (a poster in an `<img>`, a song in an
`<audio>`) cannot carry a header, so the browser also holds a cookie. **The cookie is
not the token**, and this is why:

A browser sends a cookie to every port of the host it came from; cookies do not know
ports (RFC 6265, 8.5). A home server is one address with a dozen web services on it,
and each of them is sent the others' cookies in its request headers. The cookie used to
carry the sign-in token itself, accepted for any `GET`: every other service at the same
address, and anything that reads its logs or takes it over, was handed a token for the
whole account, changes and admin rights included. (This is also why "keep the token in
a cookie and nowhere else" is not the cure it looks like for a script reading local
storage: on a shared address the cookie is the wider leak. An earlier version of this
page proposed it.)

The cookie now holds a value of its own:

- it opens six routes, for reading: an item's pictures, a profile's avatar, a
  seek-preview sheet, a music cover and a song. Which request is one of them is decided
  by the route the router matched, not by the look of the path. Films are not among
  them: a video's address carries a media token for that one file;
- it is not accepted as a token anywhere, and cannot be turned into one or renewed by
  itself: it is signed for the sign-in it belongs to, and ends when that device is
  signed out or the password changes;
- it is `HttpOnly`, `SameSite=Strict`, limited to `/v1`, and `Secure` behind HTTPS;
- every answer carries `Cross-Origin-Resource-Policy: same-origin`, so a page served
  from another port cannot show Roxy's pictures or play its songs through the cookie
  the browser would send along.

What is left: another service at the same address still sees the cookie, and could use
it to read those six kinds of thing until the device is signed out. Giving Roxy a host
name of its own (a reverse proxy) ends that too.

A browser that still holds the old cookie is told to drop it at its first request, and
signing out removes what a profile left in the browser: its queue and the listens not
yet sent.

## Media files and ffmpeg

Media comes from wherever the owner got it, and reading it is ffmpeg's job: a large
parser of many formats, in which holes are found every year. Roxy never links it; every
use is a child process, and each is held like this:

- inputs are opened from disk only (`-protocol_whitelist file,pipe`), so a file that is
  really a playlist cannot make the server fetch addresses;
- a file is read as a kind of media file and as nothing else (`-format_whitelist`): a
  film as one of the containers video comes in, a song as one of the kinds of audio
  file, a subtitle file handed to ffmpeg as Matroska, SAMI or MicroDVD. Left to itself
  ffmpeg decides what a file is by looking inside it, whatever it is called, and some
  of what it knows are scripts that name other files to read. A two-line "film.mkv"
  (`ffconcat version 1.0`, `file data.nfo`) was read as a film whose picture is the
  file `data.nfo` drawn as a screen of text: with `data.nfo` a link out of the
  library, anybody signed in could play the film and read the file off the picture.
  The same with `data.ub` gave a "song" whose sound is that file's bytes as samples,
  which, asked for as FLAC, is the file itself; the server's database came out that
  way. The script's own file passes every check: it is an ordinary file in the media
  folder. Getting it there takes somebody who can write in a media folder (the link
  must be made there too), which is why what is put in a media folder, and by whom,
  still matters;
- every run has a time limit; what ffprobe says about a file is read up to 8 MB and a
  picture copied out of a file up to what a cover may be, a conversion's file stops at
  2 GB, and the output of the runs that are read whole is capped;
- the library is mounted read-only, and a file is sent only if it is a regular file
  whose real place is inside a media folder. For songs and lyrics files that is
  checked of the file that was opened, not of its name a moment before (a name can be
  swapped for a link in between by somebody who can write in the folder), and a pipe
  or a device with a file's name is not opened at all;
- the server's own data folder cannot be made a media folder (nor a folder around it):
  that would put the database among the media. Nor can the system's own folders
  (`/proc`, `/sys`, `/dev`, `/etc`, where its programs are), by their names, through a
  link, or wherever a filesystem the kernel makes up is mounted: an admin of Roxy is not
  root on the machine;
- a file that is a hard link to something else on the same disk cannot be told from
  that thing (it *is* that thing): what may be put into a media folder, and by whom, is
  the owner's to decide. Download managers hard-link into libraries as a matter of
  course, so refusing such files is no answer;
- the server, and ffmpeg with it, runs as an ordinary user (`PUID`/`PGID`), and the
  container forbids regaining privileges (`no-new-privileges`).

### The fence

Naming what a file may be read as closes the door that was found open. Behind the door
there is now a wall: on Linux every ffmpeg and ffprobe the server starts is confined by
the kernel (Landlock) before it reads a byte. The server's own program is started as a
small helper that puts the rules on itself and then becomes ffmpeg. Inside:

- it reads the media folders, and the system's files it needs to run;
- it writes in the server's cache folder, where its results go, and nowhere else (its
  temporary files go there too; `/tmp` and `/dev/shm` are closed);
- it cannot read the rest of the data folder: the database, the keys;
- of `/dev` it has the few devices every program uses and the ones a GPU is driven
  through;
- it cannot open a TCP connection, signal another process, or look into one (the
  server's own environment is read through `/proc`, which the fence refuses);
- and fence or no fence, it is not given the server's settings: every `ROXY_` variable
  is taken out of its environment.

So a file that talks ffmpeg into opening something, or takes it over through a hole in
one of its parsers, gets what a media file could already get. The script that showed a
file of keys as a film's picture is refused by the kernel with nothing said about
formats at all (a test runs exactly that).

The server says at start whether the fence is up (`ffmpeg is fenced in`), after trying
it with ffmpeg itself. It needs a kernel with Landlock (5.13 or later, switched on) and
a container that lets its three system calls through (Docker's default does). Where it
cannot be put up the server says so and runs ffmpeg as before. `ROXY_FFMPEG_FENCE=off`
turns it off: for finding out whether it is what stops a GPU from working, which is the
one thing it has not been tried with on every kind of hardware.

What is still true: ffmpeg runs as the same user as the server. Keeping the image
current remains the defence against a hole that gets past the kernel's rules.

## What leaves the house

The server asks outside services about what is in the library only for what the owner
set up: TMDB, AniList and fanart.tv for films and series (titles, for their pictures and
descriptions), and, when `ROXY_LYRICS_ONLINE` is turned on, lrclib.net for lyrics (a
song's name, artist, album and length, for songs that have no lyrics of their own). The
lyrics look-up is off unless it is turned on.

## Conversions

A conversion (a transcode, a remux, a song converted for a phone) is an ffmpeg run, the
most a request can cost. They have limits of their own, apart from the API's rate limit:

- the server runs 4 transcodes, 8 remuxes and 2 song conversions at once;
- one device has at most half of them (2 transcodes, 4 remuxes): its next one ends its
  oldest (a player has left that one behind), so no device can hold every place;
- transcode and remux starts are counted per device: 30 at once, then one a second;
- song conversions wait in a queue of 32, of which one person may hold 6 (whatever
  number of devices they are signed in on); one that nobody waits for any more is
  dropped before it starts. Past the limits the answer is `429` with `Retry-After`;
- a stream whose player stops reading is ended after ten minutes, or at once when the
  same device asks for its next. The same holds for everything else the server sends: a
  film or a song sent as it is, a picture, an answer. A write that has waited ten
  minutes for its reader is given up and the connection closed (a paused player asks
  again from where it was);
- one caller has at most 64 requests under way at a time, whatever they are for.

## What a hostile file or request can cost

Music comes from wherever the owner got it, and anybody with an account can ask. The
limits that keep one file or one caller from taking the server down:

- tags: a title, an artist or an album is kept up to 1000 bytes, lyrics in a tag up to
  1 MB (a tag can be made hundreds of megabytes long);
- lyrics: at most 5000 lines, a line sung at most 32 times, 256 KB of words in all (a
  line comes back once for each time mark in front of it: one line with a hundred
  thousand marks was fifty gigabytes on its way out);
- covers: 8000 pixels a side and 40 megapixels at most, read from the header before
  anything is decoded; smaller copies are made two at a time, each once however many
  ask together, and a picture that cannot be made smaller is not tried again;
- a search is looked for by its first 200 bytes and 8 words;
- a profile has at most 500 playlists of at most 10,000 songs each, and the log of
  listens keeps a profile's newest 100,000.

- a file that could not be read as a song, converted, or drawn as a waveform is not
  tried again at every pass and every request (each try is an ffmpeg run): it is left
  alone until it changes, or for six hours;
- the web player loads a song whole into memory, to join it to the next without a gap,
  only when the server has measured how long the song really is, and by that length. A
  file states its own length in its header and the header can say anything: three
  minutes over hours of silence had the browser ask for gigabytes and the tab die. A
  decode a tab did not survive is noted, and that song is not decoded in that browser
  again.

A failure of the server's own (the database, the disk) is answered with a reference
and nothing else; what failed is in the server's log under that reference. The error's
own text used to be the answer.

## Keeping what Roxy is built from current

- **Dependabot** opens a pull request once a month for new releases of the Go modules, the web app's
  packages, the Android app's libraries, the Docker base images and the CI actions.
- The **Security** workflow runs every week and on every change to a lock file:
  `govulncheck` (the Go standard library and modules, as far as the server's code
  reaches them), `npm audit` (what ships in the web app), and a scan of the built server
  image's system packages, the ffmpeg build among them.
- `server/go.mod` names the oldest Go patch release the server may be built with; the
  Docker build fails on an older one rather than ship its holes.
- The Android app's player library (mpv, ffmpeg and libass, built from pinned sources by
  `apps/android/tools/libmpv-build`) is not covered by any scanner: its versions are
  raised by hand, in `recipe.patch`.

## Reporting a problem

For something that should not be public yet, use GitHub's private vulnerability report
on the repository (Security → Report a vulnerability) where it is offered; otherwise open
an issue that says only that you have something to report. Anything else: an issue.
