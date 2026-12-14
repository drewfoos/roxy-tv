# Navidrome's persistence layer: what its source says (read 2026-12-13)

Read by a research agent from a shallow clone of master at `04b3139` (2026-12-13; latest
release v0.65.0), the releases API and PR bodies. I re-checked by hand: `go.mod` (no
Squirrel, no dbx), the `db/sqlb` package and its `SQL` type, the pool size and its comment,
the connection string, the comment in `db/optimize.go`, the retry constants and
`DevOffsetOptimize`. The rest is as reported.

## The premise has changed: Navidrome no longer uses Squirrel or dbx

`go.mod` on master has neither. In November and December 2026 both were replaced by an
in-house package, `db/sqlb` (about 1,600 lines without tests):

- **#6595 "replace squirrel with sqlb, a SQL builder with typed SQL text"**: "SQL text has
  its own type, `sqlb.SQL`. A string constant converts to it implicitly, but a string
  variable does not, so a runtime value can reach a query only as a bound `?` argument."
  A lint plugin (`tools/sqltext`) rejects `SQL(x)` unless `x` is a constant. The 0.64.0
  notes record a real SQL injection through the artist `role` sort and filter parameters
  (GHSA-hm54-32q6-3rcr); that this was the trigger is the agent's inference.
- **#6605 "replace dbx with a typed sqlb query runner"**: the row mapper "copies dbx's rules
  exactly (`db` tag or snake_case field name, embedded structs flattened, unknown columns
  dropped, `PostScan` called)". Listed side effects: "the `?` to `{:p0}` to `?` placeholder
  round trip on every query is gone", and reads now return row-iteration errors "which dbx
  dropped".
- Before that: Squirrel since about v0.14; dbx replaced beego/orm in v0.51.0.

Still there: `mattn/go-sqlite3` (cgo) with Go functions registered on every connection
(`SEEDEDRAND`, `SEEDHASH`, a natural-sort collation), and `pressly/goose` for migrations.

## The shared repository base (`persistence/sql_base_repository.go`, 521 lines)

- `newRepository[T](db, table, {filters, sorts})`; columns derived from the struct by
  reflection (`db` tags), embedded structs flattened, `PostScan()` / `PostValues()` hooks
  for the JSON columns (`participants`, `tags`).
- Shared: `newSelect` (limit, offset, sort, filters), a sort table per entity (an unknown
  sort key must be a plain identifier or is dropped: expressions only ever come from the
  table), `queryOne` / `queryAll` / `queryCursor`, a separate `count(distinct id)` query,
  `put` (UPDATE by id, INSERT when no row changed), `delete`, not-found mapping, the
  library filter for non-admins, and the per-user `annotation` join (one table keyed
  `(item_id, item_type, user_id)` for stars, ratings and play counts of every entity).
- On top of it, `mediafile` is 621 lines of which about 125 are declaration and the other
  500 its own queries; `album` is 497 lines with a handful of boilerplate functions. The
  base saves the sort and filter mapping, the count and the not-found handling; the domain
  queries are still handwritten SQL fragments.

## Connections, locking, transactions

- One `*sql.DB` for everything, `SetMaxOpenConns(max(4, NumCPU))`. Its comment: "It bounds
  concurrent *readers*: SQLite serializes writers on a single database-wide write lock, so
  more connections buy no write parallelism."
- Connection string: `cache=shared`, `_busy_timeout=15000`, `_journal_mode=WAL`,
  `_foreign_keys=on`, `synchronous=normal`. No prepared statements.
- **A read/write split was shipped and taken back.** Commit `55bff343` (2024-05-21,
  v0.53.0) "Optimize SQLite3 access. Mainly separate read access from write access";
  commit `3982ba72` (2024-11-18) "revert: separation of write and read DBs", with no
  reason in the message, the release notes or an issue. The split's connection string had
  `cache=shared`, `_txlock=immediate`, a 1 GB cache and a 5 s busy timeout.
- Transactions: `WithTx` binds a fresh set of repositories to the `*sql.Tx`. "Immediate"
  is simulated by a dummy write at the start ("Workaround to force the transaction to be
  upgraded to immediate mode to avoid deadlocks"). `WithTxRetry`: 3 retries at 5, 10, 15 s,
  only for SQLITE_BUSY; "the block has to be safe to rerun".
- "`database is locked` is both SQLITE_BUSY, which busy_timeout retries, and
  SQLITE_BUSY_SNAPSHOT, which it never can."

## Where their lock trouble came from (v0.64.0 to 0.64.2, #6201)

"Floods of `database is locked` errors, UI freezes and failed full scans" on slow storage:
a background artwork worker that wrote continuously, also during scans; one full `ANALYZE`
that "held the write lock for 26m41s" on a reporter's NAS; folder saves that were not
retried (a failed one "kept reading every remaining folder and threw the results away,
which took up to 40 minutes"). The fixes: one transaction a folder, the retry helper,
background writers paused during scans, `ANALYZE` one index at a time with pauses.

## Statistics and maintenance

- **`PRAGMA optimize` was replaced by a full `ANALYZE`** (#5740): it "runs its internal
  ANALYZE with a limited analysis budget that writes wrong `sqlite_stat1` entries for
  low-cardinality indexes. On a 96K-track library it claimed `(missing, library_id)`
  narrowed to about 2,000 rows when it matched the whole table. The planner then picked
  that index and sorted the full table per request, making paginated song listings about
  90x slower (5.5 seconds instead of milliseconds)."
- Runs after migrations that change the schema, after full scans, and from a 30-minute
  check when the last is older than 24 h; never beside a scan.
- No `VACUUM` and no explicit checkpoint in the server (the agent's grep).
- Backup by SQLite's online backup API, scheduled, with pruning; restore checks the tables
  and runs `quick_check`. A `doctor` command (integrity, foreign keys, search rebuild).

## Pagination, sorting, search

- Offset paging. Past `DevOffsetOptimize` (default 50,000) a list sorts row ids only and
  then loads the page; search always does (ids first, then the rows joined to the ordered
  page). The code's reason: "with those JOINs, large offsets degrade to O(offset) join
  probes — multi-second responses on 100k+ libraries". Reported: "flat at any offset,
  30-50x faster at deep offsets", "a full ~1M-track library sync about 20x faster".
- Counts are a separate query, with the per-user join dropped when no filter needs it
  ("up to ~9x faster list counts") and the library filter skipped for users who see every
  library ("~19x faster song counts on a 920K-track database").
- Seeded random: `ORDER BY SEEDEDRAND(?, id)`, a Go function registered on the connection,
  with the seed kept in a map in the process (a new one at offset 0, lost on restart);
  `SEEDHASH` is the stateless variant.
- Search: FTS5 with BM25 since v0.61, LIKE as the fallback for CJK.
- Indexes added per sort order; tests that each sort is covered by an index.

## Scanner

- Phases: walk and read tags (batches of 200, one transaction a folder), match missing
  tracks to new ones, refresh touched albums, import playlists, then cleaning up and
  statistics. Optionally a separate process (`DevExternalScanner`) for its memory.
- No single-writer lock and no reader pool: short transactions and the retry helper.

## Identities, moves, smart playlists, artwork

- A persistent id (PID) per track and album from a configurable list of tags (default
  track: `musicbrainz_trackid|albumid,discnumber,tracknumber,title`), hashed. A `missing`
  flag on rows whose file went; a later phase matches missing rows to new files by PID and
  rewrites the path on the old row, so the id, the annotations and the playlist places
  stay. Missing rows are never purged by default (`Scanner.PurgeMissing = never`).
- Smart playlists: rules as a JSON document on the playlist, turned into SQL by
  `criteria_sql.go` (1,312 lines), evaluated on read when older than 5 s (delete the
  playlist's rows, `INSERT … SELECT`). Speed work: "~160x faster on a real-world case with
  120 rules on a 323K-track library".
- Artwork: a file cache keyed by the same content hash the client holds as its ETag; since
  0.64 a background worker with its state in the database.

## Logging and errors

Every statement can be logged with its time, at Trace level only, **with its arguments**.
No slow-statement threshold. `sql.ErrNoRows` becomes `model.ErrNotFound`.

## Migrations

About 141 goose files (96 Go, 45 SQL), run at start with foreign keys off; a flag in a
key/value table tells the scanner a full rescan is owed; no copy before migrating (the
0.64.0 notes ask users to "back up your database before upgrading").

## Not verified

Why the read/write split was taken back; whether the driver honours `synchronous=normal`
without its underscore; the sizes of the benchmark fixtures; constraint-error mapping;
what counters a client can compare.
