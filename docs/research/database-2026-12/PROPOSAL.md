# Roxy's database layer: findings and a proposal

2026-12-13. Research, an audit of the store, and isolated prototypes, written before
anything was changed in the product. **Accepted on 2026-12-14: the decision is ADR-0009,
and the roadmap as accepted (with what was added at acceptance) is `docs/DATABASE.md`;
where section 10 below and that file differ, that file is right.** The notes on the two
projects and on the libraries are beside this one (`jellyfin.md`, `navidrome.md`,
`frameworks.md`). The raw output of every run and the prototype code are kept outside the
repository (they are 2 MB of benchmark logs and throwaway code); the last section names
them as they were filed.

## The short of it

1. **Keep handwritten SQL in one package. Do not put an ORM or a query builder under
   it.** The store already has what Jellyfin spent two releases getting to (all SQL in one
   layer, pages found by ids first, lookups in batches), and the ORM is where Jellyfin's
   year of regressions came from. Navidrome, the nearest project to Roxy, took Squirrel
   and dbx OUT this November and December and wrote 1,600 lines of its own. Of eight
   ways measured here (sqlc, Bun, Ent, GORM, Squirrel + dbx, sqlx, helpers of our own,
   the store as it is) no library was faster than the store's code; Squirrel + dbx were
   1.5 to 1.8 times slower on small operations and dbx gave two wrong answers without an
   error. The two real gains found (statements kept prepared, saves in one transaction)
   are techniques, not libraries. Section 3 has the measurements.
2. **Give the database one writing connection and a few read-only ones.** This is the one
   change with a large measured effect: under a mixed load on 100,000 songs, the reads'
   95th percentile went from 381 ms to 73 ms and the writes' from 143 ms to 1.1 ms; the
   whole server test suite passes with it switched on. It needs the log (WAL) emptied on
   purpose, which is measured too.
3. **Add a small infrastructure layer inside the store, not a framework**: one way to run
   a transaction, one way to read rows, one way to write a list of ids, typed columns for
   times and JSON, statements prepared once and kept, and a timer around the driver. It
   removes the two bug classes the audit found by counting (12 reads that never check they
   ended, 8 multi-write functions with no transaction). Written out as a prototype it is
   165 lines and runs within 4% of the store's speed (11% on one read, cause not
   isolated); keeping statements prepared behind it makes a point read and a song's
   save three and a half times quicker (133 → 39 µs, 465 → 127 µs), which needs no
   library.
4. **Fix four things the audit found that no architecture fixes by itself**: every
   signed-in request costs four statements, one of them a write, before its handler runs;
   the catalog refresh holds the writer for about a second; the item save is five separate
   commits; "continue watching" asks once per item.
5. **Make migrations restorable by the server itself** (a copy before migrating, put back
   on failure) and keep a generated picture of the whole schema in the repository.
6. **Gather the planner's statistics with a full ANALYZE.** The store's limited look
   (`PRAGMA optimize` with a budget of 400 rows) writes "401 rows" for every index whose
   first column has few values, which is the defect that made Navidrome's song lists
   ninety times slower. Here it is 13 indexes with wrong figures and one list a third
   slower; a full look takes 0.2 s at 100,000 songs (5.10).

Sections 4 and 10 say in what order and how each step is undone.

## 1. What Jellyfin did, and what of it is for Roxy

Full notes with sources: `jellyfin.md`. Read from the source of the 12.x line and of
10.11.11, the two blog posts, the docs and the release notes.

| What Jellyfin has | For Roxy? | Why |
|---|---|---|
| EF Core as the only way to the database, entities with relations, LINQ translated to SQL | No | They needed it for a second engine (PostgreSQL) and for plugins; Roxy has neither. Their query speed after the move was won back by hand: indexes, EXISTS rewritten as JOIN, filters moved into SQL, batched look-ups. An item list with a favourite filter still took 32-38 s at 190,000 items on 12.0-rc3 where "the underlying SQLite executes the equivalent query in milliseconds". |
| A provider interface that also owns maintenance, backup and restore | The second half | One engine needs no provider. That the layer which opens the database also owns checkpoints, statistics and the pre-migration copy is right, and Roxy's store already owns the first two. |
| Interceptors: PRAGMAs on every new connection; commands wrapped for locking and retry | The mechanism | Roxy sets its PRAGMAs in the connection string already. A wrapper around the driver is how to time every statement without touching a call site (prototype: +0.35 µs a statement). |
| Locking modes (none / optimistic retry on "database is locked" / one process-wide read-write lock) | No | They exist because many connections write. Their default is none, their own code warns the pessimistic one "can deadlock", and the blog traces the lock errors to a scheduling bug and "frankly unoptimized transactions". One writing connection has no writer to collide with. |
| One pool, readers and writers not separated | The opposite | Not separating them is why they need the above. SQLite in WAL mode lets any number of readers run beside one writer. |
| Short contexts, one transaction a save, bulk deletes as single statements | Yes | Roxy's saves are mostly so already; the exceptions are in section 2. |
| A list of values bound as ONE parameter | Yes | One statement text whatever the count, no splitting into parts of 500. Measured the same speed as a placeholder an id (section 5). |
| Maintenance kept out of scans; `wal_checkpoint(TRUNCATE)` around VACUUM; VACUUM with temp files on disk (in memory it "could get it OOM-killed"); ANALYZE only once there is data; at shutdown drain the pool, then truncate the log | Yes, all of it | Each is a lesson they paid for. Roxy has `PRAGMA optimize` at start and close and VACUUM only when a migration asks; the checkpoint handling becomes necessary with readers of their own. |
| Each migration declares the backups it needs; a file copy after a checkpoint; restored on failure, but not over a log that cannot be retired | Yes | Today the safety copy before a migration is made by hand. |
| A wide item table with a serialised `Data` column and delimited lists beside normalised copies | No | Roxy's tables are already normalised where it matters. |
| A 2,700-line repository split into services in 12.0 | Partly | `store/music.go` is 2,007 lines; splitting it by subject is housekeeping, not architecture. |

What I would not copy at all: the ORM, the provider abstraction, the locking modes, the
logical JSON backup (Roxy's file backup is restorable and tested), and migrations written
in two systems.

## 1b. Navidrome, set beside Roxy and beside this proposal

Full notes with sources: `navidrome.md` (master of 2026-12-13, v0.65.0).

**The premise first.** Navidrome used Squirrel (the builder) and dbx (running and
mapping) for years. It does not any more: `go.mod` on master has neither. Both were
replaced in November and December 2026 by an in-house package, `db/sqlb`, about 1,600
lines: a builder that keeps Squirrel's shape, the row mapper with dbx's rules, and one
new idea, SQL text as a type of its own that only a constant converts to (a lint rule
rejects the rest), written after a real SQL injection through a sort parameter. Their
pull request also notes what the libraries cost them: "the `?` to `{:p0}` to `?`
placeholder round trip on every query is gone", and reads now return iteration errors
"which dbx dropped" (finding E of section 2, in a library).

| | Navidrome | Roxy today | This proposal |
|---|---|---|---|
| Driver | `mattn/go-sqlite3` (cgo), Go functions registered on each connection | `modernc.org/sqlite`, no cgo | as today |
| Statements | own builder (`sqlb`), was Squirrel; fragments of handwritten SQL inside it | handwritten SQL, put together from constants | as today, plus the typed-SQL-text idea (4.2) |
| Rows to structs | by reflection on `db` tags, hooks for JSON columns | a `scan` function per row type | as today (the measurement is in section 3) |
| Shared repository base | generic: sort and filter tables per entity, count, put, not-found; `mediafile` is 621 lines of which 500 are its own queries | order tables per list (`musicTrackOrders` …), list builders (`musicTrackList` …) | as today; a generic base would not shorten what is left |
| Connections | one pool of `max(4, cores)` for reads and writes, shared cache, 15 s busy timeout. **A read/write split shipped in v0.53 and was taken back six months later with no reason given** | one connection | one writer, a few read-only readers, private cache (4.1); see the risk in section 8 |
| Transactions | `WithTx`, `WithTxRetry` (3 tries, only on "busy"), "immediate" simulated by a dummy write | 27 hand-written blocks | `write(ctx, fn)`, really IMMEDIATE, retry only at BEGIN |
| Where lock trouble came from | long write transactions: an `ANALYZE` holding the lock "26m41s", a background writer during scans. Fixed with one transaction a folder, retries, pausing writers | the same shape, hidden as waiting (finding C) | bounded writes (4.3) |
| Statistics | full `ANALYZE`, one index at a time, after scans and migrations; `PRAGMA optimize` dropped for wrong figures | `PRAGMA optimize`, 400-row budget | full `ANALYZE` (summary point 6) |
| Paging | ids first only past offset 50,000 and in search | ids first always | as today |
| Counts | separate query, per-user join dropped when not needed | the same since the audit | as today |
| Random order | a Go function with the seed in a map in the process (new at offset 0, lost at restart) | an SQL expression of the id and a seed the client holds | as today: Roxy's is the stateless one |
| Search | FTS5 | FTS5 for video, `LIKE` on a folded column for music (61 ms at 100,000 songs) | not part of this; worth its own look |
| Scan writes | 200 files a batch, one transaction a folder | 200 a batch, one transaction a song | one transaction a batch |
| A song's identity | a hash of chosen tags, configurable; rows of missing files kept for good by default | lead artist + title; rows kept 30 days | not part of this |
| Smart playlists | rules kept as JSON, turned into SQL (1,300 lines), worked out on read when older than 5 s | none (a radio made from the tags) | not part of this |
| Pictures | a file cache named by the content hash the client holds as its validator; since 0.64 a background worker with its state in the database (the writer that collided with scans) | stored and addressed by content hash | as today |
| Tests at scale | benchmarks for the scanner and the playlist rules; a test that every sort is covered by an index; library sizes in release notes up to a million songs | a timing test at 100,000 songs, query plans asserted | plus the mixed load as a kept tool (section 9) |
| Seeing what the database does | every statement logged with its arguments at trace level; no slow-statement threshold | nothing | bounded figures and a slow log, without values (section 6) |
| Migrations | goose, 141 files of which 96 are Go; no copy before migrating | 60 SQL files, a hash lock, upgrade tests | as today, plus the copy and the schema file (section 7) |

What Navidrome confirms: handwritten fragments stay however they are wrapped; the speed
of a large library comes from the shape of the queries and the indexes, not the data
layer; long write transactions are where SQLite hurts. What it adds to this proposal: the
typed SQL text, the full `ANALYZE`, and a warning about the read/write split that I could
not resolve from their record and have answered with a measurement and a switch instead.

## 2. Roxy today

### What is right and should stay

- **All SQL is in `internal/store`.** 345 statements, 27 transactions, and not one
  `QueryContext`/`ExecContext` anywhere else in the server; nothing outside tests reaches
  for the raw handle.
- **Migrations are plain SQL files with a hash lock**, an upgrade test from real old
  releases, a restore drill, and a marker for the one kind that needs a rebuild.
- **The queries are tuned and pinned**: pages by ids first, plans asserted in tests,
  `INDEXED BY` where the planner guessed wrong, statistics gathered at start and close.
- **One static binary, no cgo** (`modernc.org/sqlite`).
- **5,100 lines of store tests** and the fix-removal checker.

### What the audit found

Counted by script over the non-test code (`results/storeaudit.txt`); the items marked
*measured* have numbers in sections 5 and 6.

| # | Finding | Evidence |
|---|---|---|
| A | **One connection for everything.** A read waits for every other read and write, and the other way round. | *measured*: 8 browsing clients beside a scan waited 1 min 54 s for the connection in a 20 s run |
| B | **Every signed-in request costs 4 statements before its handler runs, one of them a write**: the device by its token, its user, an UPDATE of "last seen", the profile. `GET /v1/music/version` is 6 statements for 2 of its own. | *measured* (`results/statements-per-request.txt`) |
| C | **One long write transaction**: bringing albums and artists in line with the songs is a single transaction of about 0.8 s at 100,000 songs, and every other write waits behind it. | *measured*: a player's progress report at p95 800 ms even with readers split off |
| D | **The item save is not a transaction.** `UpsertItem` reads, then updates or inserts, then inserts each provider id, each its own commit. Seven more functions make several writes with none around them (`UpdateProfile`, `SetMusicFavorite`, `UpdateItemMetadata`, …). | script |
| E | **12 functions never check that a multi-row read ended properly**, all on the video side (`fillItemExtras`, `ItemsByProviderIDs`, `SettleDepartures`, `ParentsByRelation`, …). A read cut short is taken for the whole answer. The music audit found and fixed this class for music only. | script |
| F | **4 functions throw a database error away** (`ContinueItems` twice per item, `LibraryInfos`, `TouchDevice`, `AddWebhookEvent`). | script |
| G | **One query per row** on the home page: `ContinueItems` asks once for every half-watched item. | read |
| H | **The same things written out many times**: 96 row loops, 158 `Scan` calls, 78 `sql.Null…`, 41 `ParseTime`, three ways to write a list of ids (13 + 8 + 1 places) and about ten hand-made loops that cut one into parts. E and F are what repetition costs. | script |
| I | **Nothing is measured.** No statement timings, no slow-statement log, no view of how long callers wait for the connection or how large the log is. | read |
| J | **Things worked out "once per state of the library" are worked out at every look while a scan runs** (each saved song is a new state). Found by the mixed load: an album's page took 370 ms beside a running scan. Fixed for the genres on 2026-12-13 (commit f604d10); the radio's pool has the same shape. | *measured* |
| K | **The schema can only be read by replaying 60 migrations.** There is no one place that says what the 44 tables look like now. | read |
| L | **The safety copy before a migration is made by hand.** | the operator's notes |
| M | **The planner's statistics are gathered with a budget of 400 rows**, which writes "401" for every index whose first column has few values: 13 indexes here, among them the profile's marks (`401` for a column that matches all 50,000 rows) and the genres (`401` for 11,112). | *measured* (5.10) |
| N | **Every statement is parsed and planned at every call.** | *measured* (5.7) |

Not found: SQL built from user text, queries outside the store, transactions left open
across network calls, or tables without the indexes their queries need (beyond what the
music audit already fixed).

## 3. Frameworks and libraries

Six operations of the store (a song for a profile; a page of songs with filters and order
chosen at run time; 100 albums with artist, listens and genres; a song's save; 5,000
saves; a season's episodes with watch state) were written again with each library, on
the product's driver and its real schema, checked to answer exactly as the store does,
and timed on 100,000 songs. Report: `frameworks.md`; code and raw output beside it.

### 3.1 What was measured

Times the store's own code (1.00x = the same; medians of 5):

| | sqlc | Bun | Ent | GORM |
|---|---|---|---|---|
| one song (132 µs by hand) | 1.08x | 1.31x | 2.01x | 2.10x |
| a page of songs, three kinds (61 to 363 ms) | 1.00-1.01x | 0.82-1.02x | 1.02-1.42x | 1.02-1.03x |
| 100 albums (6.7 ms) | 1.03x | 1.08x | 1.20x | 1.18x |
| a song's save (457 µs) | 1.08x | 1.17x | 1.55x | 1.44x |
| a season's episodes (551 µs, second run) | 1.11x | 1.28x | 1.37x | 1.53x |
| memory allocated for one song (7 KB) | 7 KB | 27 KB | 45 KB | 63 KB |
| lines written by hand (the store: about 1,000) | 761 + 1,954 generated | 878 | 1,132 + 76,784 generated | 825 |
| modules added to go.mod | 0 | 15 | 52 | 5 |
| a small program's size (11.7 MB) | +0.06 MB | +1.3 MB | +19.6 MB | +3.8 MB |
| checks statements against the schema | yes, when generating, from the migrations themselves | no | against its own second description of it | no |

(The episodes row is the second run's: the store's own code was slow in the first, 652
µs, which made every library look better there. No other median moved more than 4%
between the two runs.)

Plus 523 lines every prototype shares (the order rules, the mapping to the API's model,
the genre names), which no library had a way to say other than as text.

Three things in the numbers that are not about any library:

- **On a page of songs the time is SQLite's.** All five are within 2% on the two plain
  lists. A library only matters where it changes the SQL (Ent's `EXISTS` filters, 1.42x;
  its missing `CROSS JOIN`, 10x on the albums until the store's own statement was put
  back) or on small operations.
- **Half or more of a point read is SQLite parsing the statement.** sqlc with its
  statements prepared: 0.51x on one song, nothing on the episodes (it cannot prepare a
  statement that takes a list). That needs no library (5.7 measures it on the store's
  own code: 134 to 33 µs). GORM has a switch for it that was not measured; Bun cannot,
  since it binds nothing.
- **Saving 5,000 songs in one transaction is 5.8 times quicker than in 5,000** (2.29 s
  to 0.40 s by hand; Bun's multi-row insert 0.23 s). Also no library needed (4.3).

### 3.2 Each one, for this codebase

- **Ent: no.** It needs one id column a table, and six of Roxy's tables have composite
  keys (they only work by naming SQLite's hidden `rowid`). A profile's marks point at a
  song, an album or an artist by `kind`, for which it has no relation. A save that
  changes nothing, which is what a scan mostly does, returns "no rows in result set".
  Asked what its migration would do, it printed 64 statements that rebuild 15 tables,
  one of them with two of its columns. 52 modules, 77,000 generated lines, twice the
  time on small operations.
- **GORM: no.** The pure-Go dialect cannot be linked beside the product's driver (both
  register the name `sqlite`); the official one works handed the store's connection but
  pulls the cgo driver into `go.mod`. It cannot read the store's times. Slowest or
  second slowest everywhere, nine times the memory for one song.
- **Bun: no.** It is pleasant to write and close on speed, but it sends no bound values
  at all: every value is written into the statement's text, escaped by Bun. Nothing can
  be prepared, the statement timer of section 6 would see a different text for every
  call, and the line between text and values that the store keeps by construction would
  be kept by a library's escaping instead. Its models are an unchecked hand copy of the
  schema.
- **sqlc: the only one worth a second look, and still not now.** It read all 60 migration
  files as its schema without one change and got 363 of 363 columns right; it adds no
  module and no measurable time; it would catch a misspelt or renamed column when
  generating instead of in a test. Against it: the lists with run-time filters and
  orders stay handwritten (one fixed statement for a list was 1.6 to 3.7 times slower
  and could answer 1 list of 17), so the store would have two styles; its parser needs
  the store's SQL bent in places (a second `LIKE … ESCAPE`, an alias named `last`, the
  FTS match, one recursive query) and has two traps that generate cleanly and fail at
  run time; the glue to the API's model was 436 lines; and it adds a generate step and
  a "generated code is current" check to every change. What it checks is real, and the
  store's 5,100 lines of tests already check it later. If it is ever wanted, the schema
  file of section 7 is exactly what it reads, so nothing in this proposal closes the door.

### 3.3 Squirrel, dbx, a plain mapper, or helpers of our own

The question: could Squirrel, dbx or another light library take more maintenance off
the store than a handful of helpers, at no cost in speed. Four more prototypes of the
same six operations (`frameworks.md`, part 2): Squirrel + dbx under a shared base the way
Navidrome was built until November; the store's own SQL with rows read into structs by
sqlx; the helpers of 4.2 written out in full (165 lines); and the store's statements
prepared once.

| | helpers of our own | mapper (sqlx) | Squirrel + dbx | statements prepared, by hand |
|---|---|---|---|---|
| one song (133 µs by hand) | 1.11x | 1.14x | 1.78x | **0.29x** |
| a page of songs; 100 albums | 1.00-1.01x | 1.00-1.04x | 1.00-1.08x | (not built) |
| a song's save (465 µs) | 1.00x | (hand's) | 1.50-1.61x | **0.27x** |
| 5,000 saves | 1.00x | (hand's) | 1.49x | **0.28x** |
| a season's episodes (551 µs) | 1.04x | 1.12x | 1.52x | 0.73x |
| memory for one save (7 KB) | 7 KB | (hand's) | 78 KB | |
| modules added | 0 | 5 | 13 | 0 |
| last release | | April 2024 | Squirrel: March 2023; dbx: February 2026 | |

What it comes to:

- **Where the store's repetition is** (counted by a second script on a copy of the
  store, so a few figures differ by one or two from section 2's): 94 row loops with their 134 closes and 83
  end checks, 85 single-row reads, 27 transactions begun by hand, 21 id lists with 10
  chunk loops, 103 time conversions, 20 JSON conversions, 78 nullable destinations.
- **A builder touches one line of that list** (the id lists). What it would build, the
  statements, is the part of the store that is not repetitive, and the store's order
  rules, `CASE` upserts and join hints go into it as text all the same. On the small
  operations, where Squirrel only wraps the store's fixed statements, the pair is 1.5 to
  1.8 times slower: the wrapping, the renaming of every placeholder for dbx and dbx's
  reading by reflection (not split between the two). A text made anew each call cannot
  be kept prepared.
- **Two silent wrong answers in dbx.** Read by name, the store's song select list (two
  columns called `loudness`, some no field is for) came back with an empty album and no
  loudness, and no error. Its `Like` escapes `%` without writing `ESCAPE`, so a search
  for "100%" found nothing where the store finds the song. sqlx refuses the first case
  unless told to let unknown columns go, then answers the same wrong row.
- **A mapper saves less than it looks.** Every select list has to be rewritten with a
  unique alias a column (ten aliases on the song list, four on the albums, before sqlx
  read them right); NULL into a string and the store's times and JSON lists fail
  unless the same two column types the helpers have are written anyway. What is left is
  the scanning itself: nine scan functions and the scans written inside the row loops,
  which the store's tests check today.
- **The helpers take every line of that list** within 4% of the store's speed, with no
  module added and nothing between the store and its SQL. The exception is the one-song
  read at 1.11x. Its cause was not isolated; the likely ones are the prototype's
  `queryOne` going through a row loop where the store uses `QueryRow`, and nullable
  columns read through a pointer to a pointer. To be measured when the real one is
  written, against the store's own figure.
- **The only thing faster than the store is preparing its statements**: 3.5 times on a
  point read and on a save, 5,000 saves in 0.64 s against 2.31 s. It needs no library
  (sqlc gets half of it, on its fixed statements only); the helpers are the one place
  to put it. In the prototype only the fixed statements and the id lists were prepared,
  not the lists with run-time filters.

**So: helpers of our own, not Squirrel, not dbx, not a mapper.** That is also where
Navidrome ended up after years with both, for its own reasons. What I would take from
their replacement is one idea, the SQL text type (4.2), not the builder.

Not done: goqu, go-sqlbuilder, jet, bob (builders and generators; nothing measured
here says a builder is where this store's repetition is); scany timed (it refused the
store's select list and was left there); Bun, Ent or GORM with prepared statements;
Squirrel's cost apart from dbx's; any library under several callers at once.

## 4. The architecture I recommend

Three parts. Each stands without the others; the order is in section 10.

### 4.1 Connections: one writer, a few readers

```
            ┌──────────── store ────────────┐
 handlers → │ read(ctx)  → readers  (n, query_only, WAL snapshots) │ → roxy.db
 scanner  → │ write(ctx, fn) → writer (1, IMMEDIATE transactions)  │ → roxy.db-wal
            │ checkpoint / optimize / pre-migration copy            │
            └───────────────────────────────┘
```

- **Writer**: one connection, as today. Every transaction begins as a writing one
  (`BEGIN IMMEDIATE`), so nothing ever upgrades from reading to writing mid-way.
- **Readers**: `min(4, cores)` connections opened read-only with `query_only`, so a write
  sent to one by mistake fails loudly instead of quietly working.
- **Which goes where** is decided by the store function, not the caller: a function that
  only reads uses the readers; anything inside `write(...)` uses the writer, its reads
  too (it must see what it just wrote).
- **Read your own write**: a commit is visible to every read that starts after it, on any
  connection. A handler that writes and then reads sees its write. The test suite is the
  evidence (section 5).
- **Reads that must agree with each other** (the ids of a page and then its rows; a
  counter and the list it describes) get `view(ctx, fn)`: one reader, one snapshot.
  Today two such statements can already see two states; this makes it right where it
  matters, not worse anywhere.
- **Counters and caches**: the rule stays "read the counter first, then the data". A
  cache keyed by the counter can then be stale-but-labelled, never fresh-but-mislabelled.
- **Migrations and the statistics at start** run on the writer before the readers are
  opened. **Statistics gathered later** (after a scan) are not seen by a connection that
  is already open: checked with two connections, the second kept its old plan until it
  read the statistics again (`prototype/stats_other_connection.py`). So after an
  `ANALYZE` on the writer the store runs `ANALYZE sqlite_schema` on each reader, which
  reads them again and gathers nothing.
- **The log (WAL)** is the cost. With readers always in it, SQLite cannot start the log
  over by itself, and it grew to 201 MB in a 20 s stress run. The store empties it on
  purpose: when it passes 32 MB, and at shutdown, it takes every reader (which waits for
  the reads under way and holds new ones back), runs `wal_checkpoint(TRUNCATE)`, and lets
  them go. Measured: the log stayed at 32 MB, five pauses of 150 to 270 ms in 20 s of
  stress, no change in the percentiles. `journal_size_limit` caps the file in between.
- **A setting turns it off**: `ROXY_DB_READERS=0` is today's behaviour exactly.

### 4.2 One small layer inside the store

Not a repository-per-entity and not a query builder. A handful of things, each replacing
something written out many times today (or, the last three, adding what there is no
place for today):

| Piece | Replaces | What it buys |
|---|---|---|
| `write(ctx, func(tx) error)` | 27 hand-written begin / deferred rollback / commit blocks, and the 8 multi-write functions with none | A write is atomic by construction; one place for the bounded retry (only at BEGIN, only on "busy", never a function run twice by surprise); one place that times transactions |
| `all[T](ctx, q, scan)`, `one[T](…)` | 96 row loops | A read cannot forget to check how it ended (finding E becomes impossible to write); "not found" is one typed error |
| `list(ids)` → `IN (SELECT value FROM json_each(?))` | three spellings and ten chunk loops | One statement text for any count, no limit of 500 |
| Column types for time and JSON (`Scan`/`Value`) | 41 `ParseTime`, 78 `sql.Null…` | The mapping is declared once per type |
| Statements prepared once and kept (a map from a statement's text to its prepared form, behind `all`/`one`/`exec`) | 345 statements parsed and planned at every call | *measured* twice: a song with its credits 134 → 33 µs, a small write 13 → 6.8 µs, the two counters 9.0 → 5.2 µs (5.7); and in the library prototypes a song 133 → 39 µs, a song's whole save 465 → 127 µs, 5,000 saves 2.31 → 0.64 s (3.3). The largest gain per statement found in this study, and it needs the helpers to exist: there is no one place to put it today |
| A timer around the driver | nothing (finding I) | Every statement and transaction timed, no call site touched |
| SQL text as its own type (`type SQL string`: a constant converts, a variable does not), with a test that greps for conversions | nothing; today it is by care and review that no user text reaches a statement | Navidrome's idea, after an injection through a sort key. The helpers take `SQL`, so text made at run time cannot be passed to them by accident; the order tables and builders already put statements together from constants only |

Entity mapping stays explicit (a `scan` function per row type, as `scanMusicTrack` is
today). That is the part an ORM would generate, and it is 34 columns written once.

### 4.3 What the audit found, fixed where it is

| Fix | Effect expected |
|---|---|
| Remember who a token is for some seconds (dropped at sign-out, password change, disable); note "last seen" at most once a minute | 4 statements and a write off every request. Without it the readers gain less, because every request still queues for the writer: in the first round the median read with four readers was 66 ms with that write and 20 ms without (`results/typical-touch.txt`, `typical.txt`) |
| Bring albums and artists in line in bounded pieces (the albums and artists a pass touched, or batches of a few hundred) | No write waits a second behind it |
| `UpsertItem` and the seven others inside `write(...)`; a scan's saves grouped per batch | Atomic. Measured: 5,000 songs saved in one transaction in 0.40 s against 2.29 s one transaction a song (section 3); an item with its provider ids about a fifth quicker in one transaction, two fifths in one a hundred items (5.6) |
| `ContinueItems` in one query | A home page that does not grow with the watch list |
| The 12 reads and 4 dropped errors | Gone with `all[T]` |

## 5. Benchmarks

Machine: the development server (16 cores, NVMe), shared with running services, so every figure is
a comparison made in the same run, not an absolute. Library: 100,000 songs, 10,000 albums
and artists, a profile that has played half of them, 10 playlists of 2,000, 60 series
with 2,160 episodes, 400 films. Code: `prototype/` (see the end).

### 5.1 A mixed load, one connection against one writer and four readers

Load: 8 browsing clients (a request every 200 ms each: album and artist pages, lists of
songs, albums, artists, films, a series page, playlists, the counters, "continue
watching", each signed in first); two players reporting progress; favourites; a scan
saving 200 songs a second and bringing the catalog in line every 5 s; a loudness pass.
20 s after 2 s of warm-up. Milliseconds.

| | one connection ||| 1 writer + 4 readers |||
|---|---|---|---|---|---|---|
| | p50 | p95 | p99 | p50 | p95 | p99 |
| all reads | 16.4 | 381 | 743 | 0.2 | 73 | 276 |
| all writes | 0.7 | 143 | 459 | 0.7 | 1.1 | 2.0 |
| signing a request in | 10.6 | 550 | 743 | 0.1 | 0.3 | 1.8 |
| an album's page | 7.5 | 338 | 383 | 0.9 | 1.4 | 1.8 |
| an artist's page | 17.1 | 288 | 386 | 1.4 | 2.0 | 2.4 |
| a series' page | 8.7 | 256 | 267 | 1.0 | 1.6 | 2.2 |
| a page of films | 12.7 | 241 | 358 | 1.3 | 2.2 | 3.4 |
| "continue watching" | 39 | 354 | 395 | 15 | 29 | 33 |
| a page of songs by title | 262 | 477 | 547 | 224 | 338 | 368 |
| a scan's save | 0.6 | 17.5 | 240 | 0.7 | 1.1 | 1.7 |
| a player's progress | 24.9 | 247 | 567 | 0.2 | 795 | 834 |

- **Read this table as steps, not requests** (found on 2026-12-14, when the tool went
  into the repository): "signing a request in" and the page that followed were timed
  apart, and the first of the two took the wait for the connection. Timed whole, the
  one-connection baseline is p50 58 ms, p95 943 ms, p99 1,412 ms. The two configurations
  were measured the same way, so the comparison stands in direction; the split has to
  be measured again with whole requests before its size is quoted (stage 7).
- Requests served: reads 41 → 69 a second, writes 87 → 162 a second (the scan asked for
  200 and got 73 → 146).
- Time spent waiting for a connection: 1 min 54 s → 13 s (writer) + 0.9 s (readers).
- CPU 15.5 s → 27.2 s over the run (the readers really run side by side). Memory (RSS)
  35 → 48 MB. Log at most 4 → 16 MB.
- **The player's progress at p95 795 ms is finding C**: with readers split off, the only
  thing a small write waits for is the catalog refresh. That row is why 4.3 is part of
  the proposal and not an afterthought.
- A page of songs by title stays above 200 ms either way: that is the query (a sort of
  100,000 rows), not the connection.

Stress (16 clients, a request every 20 ms each): reads p50 65 → 24 ms, p95 1,035 → 300,
p99 1,554 → 473; 69 → 205 reads a second; writes p95 541 → 1.2 ms. CPU 22 s → 90 s.

Readers 2, 4 and 8 were tried in the first round (`results/typical.txt`): 2 is not
enough for 8 clients (reads p95 832 ms), 8 is no better than 4 at the tail and costs
17 MB more. Four it is, fewer on a machine with fewer cores.

### 5.2 Does it break anything

- The store's reads were sent to the readers mechanically (156 call sites; one
  `DELETE … RETURNING` and the migrations left on the writer). With `query_only` on, a
  misrouted write would have failed.
- **All 25 packages of the server's tests pass** with four readers
  (`results/tests-readers4.txt`), and the store's again with the statement timer on.
- The store's, the API's and the music packages pass under the race detector with four
  readers and the timer on (`results/race-readers4.txt`).
- That is a first signal, not proof: the tests are mostly one caller at a time. Section 9
  lists the tests to add before this ships.

### 5.3 The log, emptied on purpose

Stress run, four readers: log at most 201 MB left alone, 32 MB with the store emptying
it at 32 MB (five times, 150-270 ms each); reads p95 300 vs 315 ms, p99 473 vs 495 ms.

### 5.4 A list of ids as one value

Reading songs by id, placeholders against `json_each(?)`: 10 ids 155 vs 161 µs, 100 ids
0.82 vs 0.82 ms, 500 ids 5.6 vs 5.5 ms; 5% fewer allocations (`results/inlist.txt`).

**Not taken, on 2026-12-14** (stage 4): in the store's own reads one id as a one-value
list cost a point read 13 to 22% more, and a long page made the planner walk whole
tables in place of looking the ids up. This table never timed one id, nor a statement
with joins. `docs/DATABASE.md`, stage 4.

### 5.5 What timing every statement costs

The cheapest statement (two counters): 9.2 → 9.55 µs, one allocation more. A song by id:
134 → 134 µs. A small write: 114 → 116 µs (`results/watch-overhead.txt`).

### 5.6 An item's save, as it is and inside a transaction

A new episode with three provider ids: 240 µs as it is (a commit a statement), 190 µs
with one transaction around it, 137 µs with one transaction a hundred items
(`results/item-save.txt`; the transaction variant is a stand-in for the store's function,
so read it as "about"). The gain in speed is modest because commits are cheap in WAL
mode; the point is that the item and its provider ids are written together or not at all.

### 5.7 Statements prepared once

The store sends every statement as text, and SQLite parses and plans it each time. The
same statements prepared once and kept (`results/prepared.txt`):

| | text each time | prepared once |
|---|---|---|
| a song for a profile, with its credits (2 statements, 34 columns, 3 joins) | 134 µs | 33 µs |
| the two counters | 9.0 µs | 5.2 µs |
| a small write (a device's "last seen") | 13.0 µs | 6.8 µs |

Three quarters of this point read is the parsing. A list of ids written as one value
(5.4) keeps a statement's text the same for any count, which is what lets it be kept.
Statements whose text is put together at run time (the lists, with their sorts and
filters) are fewer texts than they look, and the map is bounded.

### 5.8 Statements per request

| Request | Statements |
|---|---|
| `GET /v1/auth/me` | 6 |
| `GET /v1/music/version` | 6 |
| `GET /v1/music/playlists` | 5 |
| `GET /v1/music/tracks/{id}` | 7 |
| `GET /v1/music/tracks?limit=100` | 9 |
| `GET /v1/music/albums/{id}` | 11 |
| `GET /v1/music/artists/{id}` | 14 |
| `GET /v1/music` (home) | 20 |
| `POST /v1/music/favorites/track/{id}` | 7 |
| `POST /v1/music/tracks/{id}/played` | 12 |

About four of each are the sign-in.

### 5.9 The video pages at scale

5,000 films and 600 series of 3 seasons of 12 episodes (29,000 items, three provider ids
each), a profile that watched a third (`results/big-video.txt`):

| | ms |
|---|---|
| one item | 0.1 |
| films by title, 50 from 0 / from 4,000 | 2.2 / 9.8 |
| every series (600) | 3.0 |
| a series' seasons and episodes | 0.6 |
| what a profile watched of 100 items | 0.2 |
| resume / history / the watchlist | 29 / 34 / 52 |
| **continue watching** | **122** |
| saving the 29,000 items, as the store saves them | 237 µs each |

The video side is in good shape but for "continue watching" (finding G: a question an
item, on the home page) and the three lists that walk a profile's whole history.

### 5.10 The planner's statistics: the store's limited look against a full one

On the 100,000-song library (`results/stats.txt`): after the store's own
`PRAGMA optimize` (budget 400), 13 of the music and video indexes carry other figures
than after a full `ANALYZE`, every one of them "401" where the truth is thousands
(`music_user_data` by profile and kind: 401 against 50,000; genres: 401 against 11,112;
`items` by library and type: 401 against 2,800). The sixteen questions timed take the
same either way but one: the liked songs, 44 ms against 32 ms. With no statistics at all
"continue watching" takes 569 ms against 12 ms, which is what they are for. A full
`ANALYZE` of this database took 0.2 s.

So the defect Navidrome describes is here, and has cost little so far on these shapes.
The remedy costs a fifth of a second: a full `ANALYZE` after a scan that changed things
and after a migration, on the writer, table by table with a pause between on a database
where it is slow (Navidrome's took 26 minutes on a NAS, in one transaction).

### 5.11 What was not measured

- A truly cold start (the operating system's cache emptied): that needs root here. The
  result files have the first two seconds after opening as "cold:" rows.
- Disk activity beyond the size of the log.
- Real clients: the load is a model, with its mix written down in the test.
- Video at scale inside the mixed load: the load's video tables are small (2,160
  episodes); 5.9 times the video pages at 29,000 items one caller at a time.
- The readers on a slow disk or a small machine (a NAS, a Pi): the machine measured on has an NVMe and
  16 cores. Navidrome's lock trouble showed on slow storage.
- Anything on the Android apps, which are untouched.

## 6. Seeing what the database does

A wrapper around the driver (prototype: `prototype/dbwatch.go`, 250 lines) sees
every statement and transaction. It keeps, in memory and bounded:

- per statement text (as written in the code, lists of any length folded into one, at
  most 512 texts, the rest under "other"): how often, total time, slowest, errors, and a
  histogram of eight buckets from 100 µs to 2 s;
- transactions: how many, total and longest time open;
- from `database/sql` itself: how often and how long callers waited for a connection,
  for the writer and the readers separately;
- the log's size, and what the last emptying moved;
- a line in the server's log for a statement slower than 250 ms: its text and time.

**Values never reach it**: the driver interface hands it the text and the arguments
separately, and it reads only the text.

In the admin pages this is one more page, "Database", beside Transcoding: the two waits,
the ten statements that took the most time, the slowest, the log, the file's size, when
statistics were last gathered. No external monitoring.

## 7. Schema and migrations

Keep: SQL files, the lock, the upgrade test, the restore drill, the vacuum marker.

Add:

1. **A copy before migrating, made by the server** (Jellyfin's design, with their two
   lessons): when a start finds migrations to apply, empty the log, copy `roxy.db` to
   `roxy.db.before-<first migration>`, migrate, and on failure put the copy back and
   refuse to start with the reason, unless the log cannot be retired first. Keep the last
   two. This replaces the hand copies.
2. **The whole schema as one generated file in the repository** (`store/schema.sql`: the
   tables, indexes and triggers after every migration), with a test that fails when it
   differs from what the migrations produce. A change to the schema then shows whole in
   review, and it is the file a code generator reads if one is adopted later.
3. **A check on new migrations**: `DROP TABLE`, `DROP COLUMN` and a `DELETE` or `UPDATE`
   with no `WHERE` fail the test unless the file says why on a line of its own
   (`-- roxy:destructive: …`), as `-- roxy:vacuum` works today. Nothing destructive is
   ever generated or applied without a person having written that line.
4. **Not recommended**: generated migrations from a declarative schema (Atlas and the
   like). I did not prototype one. Sixty hand-written migrations with triggers and data
   steps are not what such tools generate, and the two files above give the review
   benefit without a tool in the build.

## 8. Risks and trade-offs

| Risk | How it is held |
|---|---|
| A handler relied on one connection for ordering | `query_only` readers make a misrouted write fail; the suite passes; section 9 adds a mode that picks readers at random and a race run with readers on |
| **Navidrome shipped a read/write split and took it back six months later, saying nothing about why** | I could not find the reason. Their split ran on a shared page cache (`cache=shared`), where two connections of one process block each other in a way the busy timeout does not cover (Jellyfin moved off shared cache for exactly that); Roxy's connections each have their own. Theirs also had many writers behind one handle; here every write goes through one connection by construction. That is reasoning, not their testimony: hence the switch, the week of watching it on this server before it is the default (section 10), and the tests of section 9 |
| A statement kept prepared keeps a stale plan, or the kept ones grow without end | SQLite expires prepared statements when the schema or the statistics change on that connection; the map is bounded and an id list as one value (5.4) makes one text of every length. In the prototype a transaction uses the kept statement through `tx.Stmt`, so nothing is prepared twice on the writer |
| The log grows under long reading | Emptied on purpose, measured; the size is on the admin page |
| An emptying pauses new reads for 0.15-0.3 s | Only past 32 MB; at home that is during a large scan |
| More memory | +13 MB at four readers, measured |
| More CPU in use at once | That is the point; the readers are capped |
| A cache of who a token is serves a stale answer | Seconds long, dropped at the events that matter; the existing "sign-out kills streams" test is the guard |
| The new layer becomes a framework of its own | It is a handful of functions and two types in one file; anything that grows a query builder is out of scope. Navidrome's own layer is 1,600 lines because it IS a builder |
| Rolling back | Parts 1 and 2 change no schema: an older build runs on the same file. The readers are a setting |

## 9. Tests to add

- The store's suite, the API's and the race detector with readers on, in CI, beside the
  run with one connection.
- Read-after-write through the API for every write route (the write, then the read that
  shows it, a thousand times, with readers picked at random).
- `write(...)`: rolled back on error and on panic; nothing committed when the context is
  cancelled mid-way; the retry happens only at BEGIN and at most a set number of times.
- A scan interrupted between batches leaves a library the next scan completes (exists
  for music; add for video once `UpsertItem` is in a transaction).
- The log: emptied while reads run; a reader held open does not hang the emptying for
  ever (it gives up and tries later).
- Statistics gathered on the writer change a reader's plan without a restart.
- Statements kept prepared: one prepared before a migration or an `ANALYZE` is planned
  again after it (SQLite expires them itself; the test pins it), and the map of kept
  texts stays under its bound when lists of many lengths are asked for.
- Migrations: a failing migration puts the copy back; a copy is not put back over a log
  that cannot be retired; the schema file matches; the destructive-statement check.
- The mixed load as a kept tool (`ROXY_MIXED=1`), like the 100,000-song timing test, and
  the fix-removal checker over every new guard.

## 10. In what order

Each step ships by itself, is measured with the mixed load before and after, and is
undone by reverting it (no step changes the schema).

1. **The timer and the admin page.** Nothing else changes. It shows the next steps
   working on the real server.
2. **The cheap, certain fixes**: who-a-token-is remembered, "last seen" once a minute,
   `ContinueItems` in one query, the 12 unchecked reads and 4 dropped errors, a full
   `ANALYZE` in place of the limited one.
3. **The layer** (`write`, `all`, `one`, `list`, the column types, the SQL text type,
   statements kept prepared), moved to one file of the store at a time, each move leaving
   the tests untouched. `UpsertItem` and the other multi-write functions become
   transactions as they move.
4. **Bounded writes**: the catalog refresh in pieces, a scan's saves per batch.
5. **Readers**, off by default, then on here for a week with the page from step 1
   watched, then on by default. With it: emptying the log on purpose, and at shutdown.
6. **Migrations**: the copy before migrating, the schema file, the destructive check.

Steps 1, 2 and 6 are a few days of work each; 3 is the long one (8,500 lines, done file
by file); 4 and 5 are small once 3 is in.

## Where the evidence is

As filed with the study (outside the repository, but for the three notes beside this file):

- `jellyfin.md`, `navidrome.md`: the notes on the two projects.
- `frameworks.md`: the library prototypes' report (`results/frameworks/`,
  `prototype/frameworks/`).
- `results/`: the raw output of every run quoted above (`r2-*.txt` are the runs of
  section 5.1 and 5.3, `typical.txt` and `busy.txt` the first round with 2, 4 and 8
  readers, `tests-readers4.txt` and `race-readers4.txt` the test suite and the race
  detector with readers on, `storeaudit.txt` the counts of section 2, `big-video.txt`
  section 5.9, `stats.txt` section 5.10, `frameworks/` everything of section 3).
- `prototype/`: the readers experiment as a diff of `store.go` plus the mixed-load test
  (`zz_mixed_test.go`), the statement timer (`dbwatch.go`), the small benchmarks
  (`zz_*_test.go`), `run.sh` / `run2.sh` that produced the numbers, and under
  `frameworks/` the library prototypes (Ent's generated code left out; its `run.sh`
  makes it again). They run in a copy of `server/`
  with the diff applied and every `s.db.Query…` of the store's other files sent to
  `s.rdb` (the header of `run.sh` and of the test say how).
