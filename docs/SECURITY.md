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

A server whose database went missing is not a new server: when the data folder has no
`roxy.db` but holds a copy the server made of it before an upgrade (`roxy.db.before-*`),
the start is refused with the copies named, instead of a new, empty database being made
there with setup open again. Put the database back, or move the copies away to start a
new server in that folder on purpose.

## A forgotten password

Nothing over the network resets a password without the old one: an admin can give
another account a new one (Users), and that is all a request can do. For the only admin,
or for anyone, there is a command on the server's own machine:

    docker exec -it -u roxy roxy roxy reset-password <account>

It prints a new password made for the account, and signs the account out of every
device in the same change (a running server stops taking those devices within ten
seconds). With `--stdin` it takes the first line of standard input as the password
instead, and prints none (`docker exec -i -u roxy roxy roxy reset-password <account>
--stdin`). A name it does not know is answered with the names there are. Being able to
run it there is the proof of ownership, as reading the setup code is; `-u roxy` runs it as
the server's own user, so nothing beside the database is made as another. Without Docker
it is `roxy reset-password <account>` with the server's `ROXY_DATA_DIR`. A wait the
server put on sign-ins from your address after wrong passwords (at most 15 minutes) still
runs out as it would have.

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
- Name every proxy a request passes in `ROXY_TRUSTED_PROXIES` (a tunnel's or a CDN's
  addresses as well as nginx's), and only them: `X-Forwarded-For` is read from its end,
  past those addresses, and the first one that is not one of them is the client. An entry
  the server cannot read as an address or a network is named in its log at start.
- The apps do not send a login by plain HTTP to an address outside the private ranges.
  The web page cannot know as much about its own address, so it warns above the form
  instead, and the server logs a warning each time a password arrives unencrypted from
  outside the private networks.

### Behind a reverse proxy

What to set in the proxy (nginx's names; Caddy and Traefik have the same settings):

- **Buffering off for streams.** Roxy sends `X-Accel-Buffering: no` with every stream,
  conversion, song, archive and long poll, which nginx goes by with nothing set on its
  side; another proxy needs it set (`proxy_buffering off;`, or Traefik's buffering
  middleware left out). A buffering proxy reads a conversion to its end for a player
  that has paused: the pipe that holds ffmpeg back is then the proxy's disk.
- **Timeouts of 10 minutes** for reading from Roxy and sending to the player
  (`proxy_read_timeout 600s; send_timeout 600s;`), if a paused player is to keep its
  stream: Roxy keeps a stream whose player reads nothing for 10 minutes, nginx's default
  is 60 seconds. (A player opens a cut stream again where it was, so shorter only costs a
  moment when play resumes.) "Play on" waits 25 seconds for a command: any timeout above
  that suits it.
- **Uploads**: `client_max_body_size 32m;` (Roxy's own cap on a request's body; nginx's
  default of 1 MB refuses a picture uploaded for a title and a piece of an imported
  listening history, up to 8 MB), and `proxy_request_buffering off;` so a slow upload
  reaches Roxy as it comes.
- **Logs**: Roxy Web puts a media token in a video's address (`?mt=`): it opens that one
  file for a day, for that device. Leave query strings out of the proxy's access log, or
  write the log without them (nginx: a `log_format` with `$uri` in place of
  `$request_uri`).
- Name the proxy in `ROXY_TRUSTED_PROXIES` (above), or every client is the proxy's one
  address: one person's wrong passwords then hold everybody's sign-in back, and the rate
  limit counts everybody as one client.
- No WebSocket set-up is needed: "Play on" is a long poll.

## The web app and its token

The web app keeps its sign-in token in the browser's local storage and sends it as a
header. A script running in the page could read local storage, so the defence is that
no foreign script runs there:

- the Content-Security-Policy allows scripts from the server only (no inline script, no
  `eval` anywhere: the subtitle renderer's worker runs under the same policy, and only
  WebAssembly may be compiled);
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

- it opens a short list of routes, for reading: an item's pictures, a profile's avatar,
  a seek-preview sheet, a music cover, a manga's cover or page, a song, a podcast's
  or a book's cover and sound, and a song, an album or a playlist saved
  as a file (a browser saves by going to an address). Which request is one of them is decided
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
it to read those kinds of thing (whole albums among them, and a playlist whose id it
knows) until the device is signed out. Giving Roxy a host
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
there is a wall: on Linux every ffmpeg and ffprobe the server starts is confined by the
kernel before it reads a byte. The server's own program is started as a small helper
that puts the rules on itself and then becomes ffmpeg. There are two layers, and
neither leans on the other.

**Files** (Landlock; any kernel from 5.13):

- it reads the media folders, and the programs and libraries it is made of. Those are
  named one by one (`/usr/lib`, `/usr/bin`, `/usr/share` and their like): not `/usr`
  and `/opt` as wholes, where other programs keep things;
- it writes in the server's cache folder, where its results go, and nowhere else (its
  home, its cache and its temporary files are all there; `/tmp` and `/dev/shm` are
  closed);
- **the data folder stays out wherever it is.** Landlock can only let folders in, so a
  folder that is let in and happens to hold the data folder (a server installed under
  `/usr/local`, a data folder inside a media folder) is let in piece by piece around
  the way down to it;
- of `/etc` it has the handful of settings libraries read to find each other and to
  draw text (the linker's cache, the fonts' and the GPU drivers' settings, the time
  zone), not the folder;
- of `/proc` it has its own entry and facts about the machine (`cpuinfo`, `meminfo`
  and the like). **Not `/proc` as a whole**, as the first version had it: no other
  process's command line, open files or environment can be read, by the path itself
  and not only because the kernel also refuses a fenced process a look into one
  outside the fence. (Its own entry includes its own mount table.)
- of `/dev` it has the few devices every program uses and the ones a GPU is driven
  through;
- an ffmpeg installed outside the system's folders brings its own folder in, or, where
  it sits in a home folder or in `/tmp`, only itself.

**System calls** (seccomp; the same on every kernel that has the first layer, on
x86-64 and ARM):

- no socket that reaches a network: no TCP, no UDP, no raw socket; and no local socket
  either, which is how a program talks to another one on the same machine;
- a signal only to itself; no tracing of, no reading from and no handle on another
  process;
- none of the kernel's keyrings, no tracing or profiling, no io_uring (which opens
  sockets by another door), no truncating a file by its name.

What Landlock itself can stop on the network and between processes depends on how new
the kernel is (TCP from its fourth version, signals from its sixth, UDP on few kernels
at all). The fence does not rest on that: with Landlock's own network and signal rules
taken off, which is what an older kernel amounts to, a test still sees every one of
those attempts refused. Where a kernel has them they are put on as well.

**Its environment** is made, not inherited. ffmpeg gets the few variables a media
program and a GPU's libraries read (`PATH`, the language and time zone,
`LD_LIBRARY_PATH`, `LIBVA_*`, `MESA_*`, `NVIDIA_*` and their like), by name, and none of
the rest: not the server's own settings, and not whatever else the machine's owner
keeps in the environment for something else. The first version took the server's own
`ROXY_` variables out and handed on everything else. A GPU whose libraries need a
variable that is not on the list is given it with `ROXY_FFMPEG_ENV=NAME,OTHER`.

So a file that talks ffmpeg into opening something, or takes it over through a hole in
one of its parsers, gets what a media file could already get. The script that showed a
file of keys as a film's picture is refused by the kernel with nothing said about
formats at all (a test runs exactly that).

**The fence is required.** A wall that is silently missing protects nothing, and its
owner believes it does. `ROXY_FFMPEG_FENCE` is:

- `require` (the default on Linux): the server tries the fence with ffmpeg itself at
  its start, and **does not start without it**; the error says why and what to set.
  Should anything still ask for a run with the fence down, the run is not started;
- `auto`: the fence where the system can do it. Where it cannot (a kernel without
  Landlock, a container that keeps its system calls out), the server says so at
  `ERROR` in its log at every start and on the admin's Transcoding page, and runs
  ffmpeg unfenced. This is the setting for a NAS with an old kernel, chosen knowingly;
- `off`: no fence, by the owner's word, said in the same two places.

One run is never half-fenced: a helper that cannot put every rule on exits without
starting ffmpeg.

**GPUs.** The encoder test at the server's start runs inside the fence, so an encoder
is only ever used if it works there. One that does not is tested once more outside
(with a picture ffmpeg draws itself, never a file): if it works out there, the fence is
what keeps it out, and the log (`ERROR`) and the admin's page say exactly that, so "no
hardware encoding" is never a guess between a GPU that is not there and a fence in its
way. The fence does not come down for it by itself. This has been run with stand-ins
for a GPU that needs something the fence withholds; it has **not** been run with every
kind of real hardware, which is why it reports instead of assuming.

What is still true: ffmpeg runs as the same user as the server. Keeping the image
current remains the defence against a hole that gets past the kernel's rules. On the
other kinds of machine than x86-64 and ARM there is no system-call layer (the server
says so), and off Linux there is no fence at all.

## Finding the server on the network

The apps find a server on the home network by a probe to UDP port 8096
(`ROXY_DISCOVERY_PORT`; 0 turns it off). The answer names the server, its version and
its address on the home network, and it goes only to a sender on a private network,
link-local, Tailscale's range (`100.64.0.0/10`) or the machine itself; a probe from
anywhere else is not answered. (A UDP answer goes to whatever address the probe names as
its sender: answered from the internet, a forwarded port would make the server send
answers fifteen times the probe's size to anyone named.) There is no reason to forward
UDP 8096.

## What leaves the house

The server asks outside services about what is in the library only for what the owner
set up: TMDB, AniList and fanart.tv for films and series (titles, for their pictures and
descriptions), and, when `ROXY_LYRICS_ONLINE` is turned on, lrclib.net for lyrics (a
song's name, artist, album and length, for songs that have no lyrics of their own). The
lyrics look-up is off unless it is turned on.

**A music source** (music Discover, `docs/api/music-source.md`) is a service the owner
sets up themselves, on their own network, and nothing is asked of one until an address
and a key are entered. It is told the songs it is asked about: the title, artists, album
and length of songs the profiles play (to suggest songs like them), the songs of an
imported listening history that the library lacks, what is searched for on the Discover
pages, and the name of the profile that asks for a song. Where the source itself gets
its answers from is the source's own business, and the owner's: Roxy talks to that one
address and nowhere else for it. The apps never load anything from a source or from
wherever a source has its pictures: every picture is fetched by the server, decoded,
and served as the server's own copy.

What holds a source to its place:

- the key goes out in a header to the saved address only, never in an address, an error
  or a log line; no redirect is followed (the key would follow it); the saved key is
  used again only for the address it was saved for, in a save and in a test alike;
- every answer is read to a size (2 MB; a picture 8 MB), its lists to 200 items, its
  strings to 300 bytes without control characters; the names a source gives its things
  (refs, picture keys, fetch ids) are a few plain characters or the item is dropped, so
  nothing a source says is ever a path, an address or a piece of a page;
- a picture is asked for only when the source itself named its key on a card the server
  sent, once; its header is read before anything is decoded (4096 pixels a side at
  most), and what is kept is a JPEG encoded here, not the bytes that came; nothing is
  kept with under 5 GB free;
- a song a source fetched is found by the server's own scan of its music folders, by the
  song's tags: no path a source names is opened, and the file passes the same checks as
  any other (a file that begins as a program is never added);
- nothing ever asks a source to delete a song that arrived;
- what a source said when it failed goes to the server's log, not into an answer.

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
- one device has at most 64 requests under way at a time, whatever they are for, and
  one account at most 192 on all its devices together (by device alone it was no limit
  for somebody with a password: every sign-in is a new device). A request past that
  waits up to two seconds for one to end before it is refused, and at most 256 of a
  device's wait: what is bounded is the work under way, and a wait costs a goroutine.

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
- manga: an archive is read in memory, a page at a time and never unpacked to disk; it has at
  most 20,000 entries and 8,000 pages, a page is at most 64 MB unpacked whatever its header
  says, and a RAR that wants a dictionary over 64 MB is refused. Six pages are unpacked at
  once and two small copies made. A page is sent only when its bytes are a picture's, with
  a policy that lets it run nothing;
- podcasts: anybody with an account may name an address for the server to fetch. Only public
  addresses are reached, decided by the address really dialled, at each redirect again (so no
  name that points into the house, and no redirect there), and nothing of the answer is shown unless it is a feed, a picture or sound. A feed is read up to
  a set size and number of episodes, a file up to 4 GB and only what begins as sound is kept;
  three are fetched at once, all copies together take at most 10 GB and never the disk's last
  room. Notes come from strangers: they are sent as plain paragraphs, never as HTML. A feed's
  address may hold a paying listener's key: it is in no answer but the exported list, and in no
  log line (nor is a redirect's, which may hold the house's own public address);
- a search is looked for by its first 200 bytes and 8 words;
- a profile has at most 500 playlists of at most 10,000 songs each and of 100,000
  songs together (the list of a profile's playlists looks at every entry of them),
  and the log of listens keeps a profile's newest 100,000;
- a notice from Sonarr or Radarr (`/v1/webhooks/*`, an integration key's or an admin's)
  is read up to 16 MB: a rename of a long-running show carries about a kilobyte for each
  file, and 1 MB refused one of about 970 files. A notice over 1 MB is read and handled
  one at a time, so however many come at once, one such body is held; and it is seen
  through when the sender stops waiting (it is minutes of work), ending only with the
  server;
- a history brought in from elsewhere is sent at most 5000 entries a request (8 MB),
  a title kept up to 300 bytes and an artist up to 200, and a profile keeps at most
  500,000 entries of it;
- music Discover: a profile has at most 3 songs being fetched at once and may ask for 50
  within a day (one taken off its list still counts: asking and taking back is no way
  round it); the same song asked for twice is one fetch; a profile hides at most 5000
  suggestions; the source is asked how its fetches stand only while one is under way,
  and a fetch the source says nothing of for six hours fails.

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
