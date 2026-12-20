# ADR-0005: Ingest is driven by Sonarr/Radarr webhooks and IDs, not filename parsing

Status: accepted, 2026-10-13. Partly superseded: much of it was not built as decided, and
`POST /Library/Media/Updated` went with the Jellyfin-compatible API (ADR-0008). What Roxy
does is under "What was built" at the end (2026-12-20).

## Context

Jellyfin and Plex both discover files by walking the filesystem and parsing names with
regexes, then match them against metadata providers. For anime this is where absolute
numbering, season splits and wrong-show matches come from, and why Shokofin exists.

In this pipeline every file arrives through Sonarr or Radarr, which already know the
TVDb/TMDb/IMDb IDs, season and episode numbers (and, for Sonarr, MAL and AniList IDs),
and emit a webhook with the final path on import, upgrade, rename and delete.

## Decision

- The Sonarr/Radarr generic Webhook connect is the primary ingest source. Items are
  created and keyed from the IDs in the payload; the file is attached from the path.
- `POST /Library/Media/Updated` (the built-in Emby/Jellyfin connect) is also supported.
- A filesystem watcher handles Bazarr sidecars and manual drops.
- An hourly reconciliation poll against the arr `/api/v3` endpoints repairs missed events.
- Filename regexes (TRaSH tokens) are a fallback for manual drops only.
- AniDB/AniList/MAL IDs are resolved via a locally cached Fribb/anime-lists mapping.

## Consequences

- Near-zero mismatch risk; metadata providers only fetch, they never guess.
- Aired, absolute and AniDB numbering can all be stored because the mapping is known.
- Roxy depends on the arr apps for discovery. A library not managed by Sonarr/Radarr gets
  the fallback path and the weaker guarantees that come with it.
- Ingest is idempotent and auditable (`ingest_events` table) so webhooks can be replayed.

## What was built (2026-12-20)

- **The Webhook connection is the notice, but not the identity.** Sonarr's and Radarr's
  generic Webhook connection tells Roxy about imports, upgrades, renames and deletes, file
  by file (`docs/api/arr-webhooks.md`). Items are not created or keyed from the ids in
  the payload: a file is identified as a scan identifies it (ids in its folder or file
  name, an `.nfo`, then a search by name and year). Keeping the arr's ids is an open
  idea (the interop audit's ECO-11).
- **No Jellyfin endpoint.** `POST /Library/Media/Updated` was removed with the
  Jellyfin-compatible API (ADR-0008). The arr's "Emby / Jellyfin" connection pointed at
  Roxy gets `404`, so its Test fails.
- **No reconciliation poll.** What a missed notice leaves out is found by the folder
  watcher (a scan of the libraries 30 s after the folders go quiet), the scan at start, a
  full scan when none has run for 12 hours, and, for titles requested through Roxy, the
  request tracker.
- **Names are the main path, not a fallback.** The watcher and the scans read every
  library, managed by the arr apps or not, by folder and file names.
- **No anime-lists mapping.** Anime are matched through the metadata providers (TMDB and
  AniList).
- **No `ingest_events`.** The table exists and is never written; notices and their
  outcomes are kept in `webhook_events` (the newest 500), shown on the Webhooks page.
  They are not replayed.
