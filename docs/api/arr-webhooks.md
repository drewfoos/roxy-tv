# Sonarr / Radarr webhook contract (ingest input)

Roxy Server exposes `POST /v1/webhooks/sonarr` and `POST /v1/webhooks/radarr` (also
reachable at `/v1/ingest/sonarr` and `/v1/ingest/radarr`), configured in each app as a
generic **Webhook** connection with an API key in a header.

## Setting it up

1. In Roxy (web): Account → Webhooks → **New key for Sonarr** (and for Radarr). The key is
   shown once; copy it.
2. In Sonarr: Settings → Connect → + → Webhook. URL `http://<roxy-host>:<port>/v1/webhooks/sonarr`
   (the page shows it with a copy button), method POST, triggers On Import, On Upgrade,
   On Import Complete, On Rename, On Series Delete, On Episode File Delete and On Episode
   File Delete For Upgrade (the rest may be on too: they are logged). Add a header
   `X-Api-Key` with the key (or append `?api_key=<key>` to the URL). Same in Radarr with
   `/v1/webhooks/radarr` and the movie triggers.
3. Test, then Save. Both send a `Test` event, so Roxy's Recent notifications shows two.

Not the arr's "Emby / Jellyfin", "Plex Media Server" or "Kodi" connection: Roxy speaks
none of their APIs, and answers them `404` (so their Test fails at once, instead of
passing and every import after it failing). The Webhook connection says more than they
do anyway: which file, which episodes, what an upgrade replaced, what a rename moved.

Without a webhook, titles requested through Roxy still appear on their own (the request
tracker notices new files), and the folder watcher and the scans find everything else
(see "What catches a missed notice" below).

The payloads below come from the Sonarr/Radarr source (September 2026), checked against
real notices of Sonarr 4.0 and Radarr 6.4 (the interop audit of 2026-12-20). JSON is
camelCase; Roxy's decoder matches names case-insensitively all the same.

## Sonarr

`eventType`: `Test`, `Grab`, `Download` (import and upgrade), `Rename`, `SeriesAdd`,
`SeriesDelete`, `EpisodeFileDelete`, `Health`, `HealthRestored`, `ApplicationUpdate`,
`ManualInteractionRequired`.

A `Download` notice (abridged; what Roxy reads of it is listed under "What Roxy reads"):

```jsonc
{
  "eventType": "Download",
  "isUpgrade": false,
  "series": {
    "id": 12, "title": "...", "titleSlug": "...", "path": "/data/media/tv/Title (2020) [tvdbid-123]",
    "tvdbId": 123, "tmdbId": 456, "imdbId": "tt...", "tvMazeId": 0,
    "malIds": [111], "aniListIds": [222],
    "type": "anime", "year": 2020
  },
  "episodes": [
    { "id": 1, "episodeNumber": 1, "seasonNumber": 1, "title": "...", "airDateUtc": "...", "tvdbId": 999 }
  ],
  "episodeFile": {
    "id": 5, "relativePath": "Season 01/Title (2020) - S01E01 - 001 - Ep [..]-Grp.mkv",
    "path": "/data/media/tv/.../Season 01/....mkv",
    "quality": "WEBDL-1080p", "qualityVersion": 1, "releaseGroup": "Grp", "sceneName": "...",
    "size": 1400000000, "languages": [{"id":8,"name":"Japanese"}],
    "mediaInfo": { "audioChannels": 2.0, "audioCodec": "FLAC", "audioLanguages": ["jpn"], "height": 1080, "width": 1920,
                   "subtitles": ["eng"], "videoCodec": "x265", "videoDynamicRangeType": "" },
    "sourcePath": "/data/downloads/tv/..."
  },
  "deletedFiles": [ { "id": 4, "path": "...", "relativePath": "..." } ],   // present on upgrades
  "renamedEpisodeFiles": [ { "previousPath": "...", "path": "...", "relativePath": "..." } ]  // Rename only
}
```

Notes:

- `WebhookEpisode` has **no absolute number**; Roxy goes by season and episode, as the
  arr does.
- `mediaInfo` lacks bit depth; Roxy probes every file itself and does not read it.
- `SeriesDelete` / `EpisodeFileDelete` carry the series and file ids and paths.
- `deletedFiles` has two shapes. On `Download` it is the list of files an upgrade
  replaced. On `SeriesDelete` (and Radarr's `MovieDelete`) it is `true` or `false`: whether
  the title's files were deleted with it. `false` means the title was only taken out of
  the app and its files are still on disk, so Roxy keeps it (the event is logged as
  "kept"). Any other shape is rejected as a bad payload.

## Radarr

`eventType`: `Test`, `Grab`, `Download`, `Rename`, `MovieAdded`, `MovieDelete`,
`MovieFileDelete`, `Health`, `HealthRestored`, `ApplicationUpdate`, `ManualInteractionRequired`.

```jsonc
{
  "eventType": "Download",
  "isUpgrade": false,
  "movie": { "id": 7, "title": "...", "year": 2019, "folderPath": "/data/media/movies/Title (2019) [tmdbid-789]",
             "tmdbId": 789, "imdbId": "tt...", "releaseDate": "...", "tags": [] },
  "movieFile": { "id": 3, "relativePath": "Title (2019) [..]-Grp.mkv", "path": "/data/media/movies/.../....mkv",
                 "quality": "Bluray-1080p", "qualityVersion": 1, "releaseGroup": "Grp", "sceneName": "...",
                 "size": 9000000000, "mediaInfo": { ... }, "sourcePath": "..." },
  "deletedFiles": [ ... ],   // a list on upgrades; true / false on MovieDelete
  "renamedMovieFiles": [ { "previousPath": "...", "path": "..." } ]
}
```

## What Roxy reads

`eventType`, `isUpgrade`, `series.title` / `series.path`, `movie.title` /
`movie.folderPath`, `episodes[].seasonNumber` / `episodeNumber`, the `path` (or
`relativePath`) of `episodeFile`, `episodeFiles[]` and `movieFile`, `deletedFiles`, and
`renamedEpisodeFiles[]` / `renamedMovieFiles[]` (`previousPath`, `path`). Nothing else:
the ids in the payload (`tvdbId`, `tmdbId`, `imdbId`, …) are not used, and a title is
identified as a scan identifies it (ids in its folder or file name, an `.nfo`, then a
search by name and year).

A notice is read up to 16 MB (a rename of some 15,000 files: about a kilobyte each). One
over 1 MB is handled one at a time, and seen through when the arr stops waiting for the
answer.

## Handling matrix

| Event | Action |
|---|---|
| `Test` | 200, logged |
| `Grab` | logged; the request tracker looks at its downloads at once (as for every notice) |
| `Download` (import, upgrade, Sonarr's "Import Complete") | the files in `deletedFiles[]` (an upgrade) are removed first; then each file is added as a scan would add it (probed, subtitles and fonts read, the title identified, metadata fetched). Sonarr's episode list is used as the hint for a single file whose name does not say its episode. An upgrade keeps the episode's or film's watch state, play count and Watchlist place, and the old item id leads to the new one |
| `Rename` | for each file: the source at its previous path is dropped and the new path added, keeping the episode the old one had; watch history and item ids follow (a renamed folder: the old id leads to the new one) |
| `EpisodeFileDelete` / `MovieFileDelete` (also "for upgrade") | that source is removed; an item left with no file is pruned. Its leaving is noted for 30 days, so its history follows the file if it comes back |
| `SeriesDelete` / `MovieDelete` | `deletedFiles: true`: each file under the folder is removed once it is gone from the disk, looked at again 5 s, 30 s, 2, 10 and 30 minutes after the notice (the arr sends the notice before it deletes the folder, and says nothing more if that fails); a file still there stays playable. Nothing is removed while the library folder is away. History follows a removed file if it comes back. `deletedFiles: false`: nothing removed, the title stays |
| `SeriesAdd` / `MovieAdded` | logged; nothing is made until a file arrives |
| `Health*`, `ApplicationUpdate`, `ManualInteractionRequired` | 200, logged |
| anything else | 200, logged as ignored |

Every notice and its outcome is in Account → Webhooks → Recent notifications (`GET
/v1/webhooks/events`). A notice sent while Roxy is down is lost: the arr does not send it
again.

## What catches a missed notice

There is no polling of the arr apps. What finds what a notice did not say:

- **The folder watcher** (`ROXY_WATCH`, on by default; inotify on Linux): a change in a
  library folder (a file, a sidecar from Bazarr, a folder moved) starts a scan of the
  libraries once the folders have been quiet for 30 s (at most 5 minutes after the first
  change). A network share changed from another machine sends no events, and a folder
  the system refuses a watch is logged.
- **The scan at start** (`ROXY_SCAN_ON_START`, on by default) and **a full scan** whenever
  none has run for 12 hours (while the watcher is on).
- **The request tracker:** for a title requested through Roxy, files the arr reports and
  the library lacks are added as soon as its file count goes up.
- **By hand:** Account → Library → "Scan for new files".

Paths are the arr's own: they go through the arr settings' `pathMappings` first, then
the longest tail of the path found under a library folder (see `docs/api/native.md`,
"Webhooks").
