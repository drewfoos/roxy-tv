# The database layer: how it works, its rules, and the roadmap

Why it is built this way: ADR-0009. The research behind it (Jellyfin, Navidrome, eight
ways of writing the same six operations, the benchmarks): `docs/research/database-2026-12/`.
This file is kept current: when a stage lands, its section moves from "Roadmap" to "How it
works today" and its conventions are added to "Rules".

## The decisions in one paragraph

Go, SQLite through `modernc.org/sqlite` (no cgo), handwritten SQL in
`server/internal/store` and nowhere else, plain SQL migrations with a hash lock. No ORM,
no query builder, no mapper library. A small layer of our own inside the store, grown in
the order of the roadmap. One self-contained binary and one database file: no external
database, cache or monitoring service.

## How it works today

- **One connection writes** (`SetMaxOpenConns(1)`), in WAL mode, foreign keys on,
  a 5 s busy timeout, `synchronous=NORMAL`, `journal_size_limit` 32 MB (`store.Open`: the
  log's file is cut back to that each time the log starts over; without it SQLite never
  shrinks the file while the database is open, so a VACUUM left a log the size of the
  database beside it until the server stopped).
- **Four more connections only read** (`store/readers.go`; `ROXY_DB_READERS` is how
  many, 4 when it is not set, and 0 leaves the one connection for everything). A statement that asks (a `SELECT`, or a `WITH` in which
  no word that writes stands) run on the store's database goes to one of them; every
  write, every `PRAGMA`, and everything run on a transaction stays where it was. `view`
  is then a transaction on a reader. The readers are opened read-only and with
  `query_only`: a write sent to one fails, it cannot write. A write that was committed
  is seen by the next read on any connection. They keep prepared statements of their
  own. The write-ahead log is emptied on purpose past 32 MB (the connection that writes
  is taken first, the log moved over while reads go on, and only then every reader
  taken for the cut: reads are held for that last step alone, and writes for one second
  at most when a read does not end in it). **32 MB is where the emptying begins, not a
  ceiling**: while a read that does not end keeps the log from being emptied it grows,
  the emptying is tried again later and later (up to five minutes apart), and the
  server's log says so. After the planner's statistics are gathered the readers'
  connections are told they are old and none is used for another statement (a
  connection reads the statistics once; `dbwatch.Age`: nothing is waited for or held);
  when the store closes every reader is taken and closed before the connection that
  writes, so SQLite removes the log with the last one.
- **Who a token is, is remembered** (`auth/who.go`): the device, its user, the profile a
  request names, and the user behind a media token or the media cookie, for ten seconds
  and only while nothing they were read from has changed. The store counts every write
  to `users`, `devices`, `profiles` and `api_keys` (`store/signins.go`,
  `SignInGeneration`); an answer is kept with the count read BEFORE it was looked up and
  is not used at any other. A sign-out, a password change, a disabled or deleted account,
  a changed role and a removed profile therefore hold from the very next request. Only a
  "yes" is remembered, under the token's hash. A device's "last seen" is written when it
  is first seen, then once a minute at most, and at once from a new address.
- **The planner's statistics are gathered by a full `ANALYZE`**, a table at a time
  (`store/statistics.go`): at a start when they were never gathered, a migration ran or
  they are a day old (ten seconds at most are waited for), and after a scan that changed
  the library, an hour apart at the least and only when the scan's passes are over.
  Never at close. `PRAGMA optimize` is not used: its limited look writes "401" for every
  index whose first column has few distinct values.
- **Migrations**: plain SQL files embedded from `store/migrations`, applied in order at
  start, each one's hash pinned in `migrations.lock` (a shipped migration is never
  edited); `-- roxy:vacuum` marks one that frees space. An upgrade from a real old
  release and a restore drill are tested.
- **A start that has migrations to apply copies the database first**
  (`store/premigrate.go`): the log emptied into the file, the database held for
  writing, the file copied byte for byte to `<file>.before-<number of the first
  migration>` beside it. **If a migration fails the copy is put back and the start is
  refused with the reason**: the database is exactly what it was before that start,
  and yesterday's build runs on it. Never while something else has the database open,
  or over a write-ahead log that could not be retired (then nothing is touched, and the
  refusal says where the copy is). The last two copies are kept. A new database is not
  copied. **A start that cannot make the copy does not migrate** (no room, a folder the
  disk will not make safe): what keeps a copy from being made is what makes a migration
  fail half-way. `ROXY_MIGRATE_WITHOUT_COPY=1` is the owner's word to go on without.
- **An upgrade that is stopped with no error** (the power goes, the process is killed)
  has its first migrations in. A start that begins an upgrade therefore writes a note
  beside the database (`<file>.upgrading`) naming the copy from before it, and takes
  the note away when the upgrade is done. A start that finds the note goes on with the
  upgrade and keeps that first copy as it is: it copies the database as it found it
  under another name (`<file>.resuming`), puts THAT back if a migration fails (of the
  first copy it cannot know that nothing was written since: an older build may have
  run in between), and says in the log and in its refusal where the copy from before
  the upgrade is. However often an upgrade is stopped, the copy kept when it is done is
  the one from before it began.
- **A failed migration leaves room for nothing it does not need.** When the first
  migration of a start fails nothing of the start went in (each migration is a
  transaction of its own), so nothing is put back and the copy the start made is
  removed: on a full disk that copy is the room the next start needs. When one went in,
  the copy is moved into the database's place (no room needed) and copied back to its
  own name only if there is room; the refusal says which. A copy that cannot fit is
  refused before a byte is written, and a full data disk is named with its free room
  (`ErrDiskFull`, "the data disk is full (N MB free in /data)"), where SQLite said only
  "database or disk is full" or "disk I/O error (4874)".
- **A refused upgrade is remembered** (`store/refused.go`): a refusal for a migration's
  own statements (not a full disk, a lock or an I/O error, which change by themselves) is
  written beside the database (`<file>.refused`: the build's mark, made of its
  migrations and its program's file; the migration; the reason; the database file's size
  and time and whether a log lies beside it). The same build on the same database is then
  refused at once with that reason, nothing opened, copied or written. Another build,
  the database changed, or the note removed is tried again. (Under a restart policy the
  same build otherwise copied the database and put it back once a minute, about 300 MB a
  start on this server.) `roxy serve` refused at its start for its database waits a
  minute before it ends, answering 503 `{"status":"failing","problems":["migration"]}`
  (or `disk`, `database`) on its port meanwhile; a stop ends the wait at once.
- **An upgrade is closed only by the build it belongs to.** The note of an upgrade under
  way names the newest migration of the build that began it, and only a start whose
  database has that migration takes the note away. An older build run on a newer
  build's half-done upgrade (a rollback) applies what it knows of, says so in its log and
  leaves the note, so the newer build's next start goes on with the upgrade and keeps
  the copy from before it.
- **One server to a data folder** (`store/held.go`): `roxy serve`, `scan`, `migrate` and
  `restore` hold `<file>.lock` (flock) for their whole run, and a second is refused with
  who holds it (process, host, command, since when). The system lets go of the lock
  when the process ends however it ends: a kill leaves nothing to refuse the next start.
  The doctor and `reset-password`, made beside a running server, take nothing.
- **`roxy migrate`** applies the migrations to `ROXY_DATA_DIR`'s database and nothing
  else (no ffmpeg, scan or server) and ends 0, or 1 with the reason: the deploy's
  rehearsal on an online copy of the live database, before the running server is
  replaced. It makes no database where there is none, and fails when the doctor's quick
  look finds something after migrating that it did not find before.
- **Putting a backup back: `roxy restore <archive | file> [--anyway]`**
  (`cmd/roxy/restore.go`, `store/restore.go`). See "Putting a backup back" below.
- **A look at the database's health, when a person asks for one** (`store/doctor.go`,
  `Store.Examine`): SQLite's own check of its pages (`quick_check`, or
  `integrity_check` when every index is to be read against its table), the rows that
  point at rows that are not there (`foreign_key_check`), the migrations applied, the
  schema held against `schema.sql`, the search index's structure, and rows of the
  library that cannot be (a film with no file, a file or an identity there twice). It
  changes nothing, each check says what it found, and one that could not be made is a
  finding of its own. With readers it is asked of one of them, so it holds no write
  back. The server never runs it by itself: the Database page has a button
  (`POST /v1/system/database/check`, admins, one at a time), and **`roxy doctor [file]`**
  asks the same of a database with no server on it: the server's own (no argument), a
  copy, or the `roxy.db` inside a backup archive. The command opens for reading only,
  makes nothing beside a file that stands alone, and ends with status 1 when something
  is wrong. **It also reads the write-ahead log beside the database** when no Roxy holds
  it (`store/logbeside.go`): a log there is what the next open lays over the file, and
  the doctor says so and what it means for a file just put back; a log that cannot be
  the file's (pages of another size, or written before the file last changed) is a
  finding ("The log beside it": wrong).
- **The whole schema is one file**, `store/schema.sql`: what the migrations together
  leave, written by a test (`ROXY_WRITE_SCHEMA=1 go test ./internal/store -run
  TestTheSchemaFileIsWhatTheMigrationsMake`) and held to them by the same test. Nothing
  makes a database from it; the program carries it to tell whether a database's schema
  is the one it expects.
- **Every statement and transaction is timed** where it passes the driver, by a wrapper
  around the driver (`server/internal/dbwatch`; the store opens its connections through
  it in `store.Open`). No place that makes a statement had to change, and a prepared
  statement is timed under the text it was prepared from. Kept in memory, bounded: per
  statement text (512 at most, the rest under one name; a list of placeholders of any
  length is one text) how often it ran, its total and slowest time, its errors and a
  histogram of eight buckets; the transactions' count and how long they were open. The
  counting starts when the migrations are done. **No value bound to a statement is ever
  read**: the driver is handed the text and the values separately.
- **A statement slower than 250 ms is written to the log**: its text on one line and its
  time, once a minute a statement at most.
- **The admin's Database page** (`GET /v1/system/database`, admins only) shows it: the
  database's size and its two files on disk, how often and how long callers waited for
  the connection, and the statements by what they cost in all and by their slowest run.
- **Statement text has a type of its own** (`store/sqltext.go`: `type SQL string`). A
  string constant converts to it by itself, a string variable does not, and every
  statement of the store is run by `execSQL`, `querySQL` or `queryRowSQL`, which take
  `SQL`: a value that came from a request cannot be passed as statement text, the
  compiler refuses it. Text chosen at run time is put together from `SQL` fragments: an
  order table is a map of `SQL` (a sort key picks an entry or is refused), a filter adds
  a fixed fragment and binds its value, fragments are joined with `+` or `joinSQL`. Six
  small functions in that one file are the only places where something that is not a
  constant becomes `SQL` (`placeholders`, `sqlInt`, `sqlName`, `joinSQL`, `repeatSQL`,
  `migrationSQL`), each with the reason its output cannot hold a caller's text.
- **Several statements as one** (`store/tx.go`): `s.write(ctx, func(ctx, tx) error)` is
  one writing transaction (everything `fn` writes, or nothing, on an error, a panic or a
  caller who left); `s.view(ctx, fn)` is one reading transaction (every statement in it
  sees one moment). The connections are opened with `_txlock=immediate`, so a writing
  transaction begins as a writer and never has to turn from reading to writing half-way;
  a view begins plainly. `all` and `one` read rows through a scan function that stays
  written out (`value[T]` for a single column).
- **A statement on the database from inside a transaction is refused at once**: with one
  connection it would wait for ever for the connection the transaction holds, and the
  whole server behind it. Inside `write` and `view` every statement is run on `tx`, with
  the `ctx` the function was handed.
- **A statement that is run again is prepared once and kept** (`store/prepared.go`), and
  from then on only run: SQLite parses and plans a statement's text at every run, which
  for a server's small statements is most of what they cost. The three typed functions
  look a statement's text up there; no place that runs a statement changed. Kept are
  reads and writes of rows only (never a PRAGMA, an ANALYZE or a change of the schema),
  256 at most (the one used longest ago makes room), and not a statement seen once.
  **It is never prepared on the path of the caller that runs it**: preparing asks for a
  connection, the store has one, and a caller inside a transaction holds it. One
  goroutine prepares what was asked for, waiting its turn like anybody; the runs after
  that use it. Inside a transaction a kept statement is used through `tx.Stmt`, bound
  once a transaction. SQLite plans a kept statement again by itself when the schema or
  the statistics change. `ROXY_DB_PREPARED=0` turns all of it off (the way back without
  another build); the Database page says how many are kept and how often one was reused.
- **Queries**: written by hand. A list finds its page's ids first and reads the rows
  after; the plans of the queries that matter are asserted in tests (`plans_test.go`,
  `music_lists_test.go`); a few name their index with `INDEXED BY`.

## Putting a backup back

A backup archive (the owner's nightly one) holds `roxy.db` as one moment of the
database, taken by SQLite's own backup. To put it back:

1. Stop the server (`docker compose stop roxy`). The restore refuses while a server, a
   scan or a migration holds the data folder, and while anything else (an `sqlite3`
   shell) has the database open.
2. `roxy restore <archive.tar.gz>` with the server's data folder as `ROXY_DATA_DIR`. In
   the image: copy the archive into the data folder, then
   `docker compose run --rm roxy roxy restore /config/<archive>.tar.gz` (the entrypoint
   runs it as the server's user). A database file works too: a copy the server made
   before an upgrade (`roxy.db.before-NNNN`), or a `roxy.db` taken out of an archive by
   hand (it must stand alone: a file with a log beside it is not all of its database).
3. It writes the database to put back into the data folder, looks at it with the
   doctor (every page), and refuses when something is wrong with it (`--anyway` puts it
   back all the same). Then the database in place goes aside whole as
   `roxy.db.replaced-<time>`, **its write-ahead log folded into it by SQLite**, the
   backup takes its place with no log beside it, the server's notes of the database
   replaced go, and the doctor looks at the result. It says what it did.
4. Start the server. A backup of an older build is brought up to date by the start (with
   a copy first, as any upgrade). Delete `roxy.db.replaced-<time>` once the restore has
   held.

**Never copy a backup over `roxy.db` and start the server with the old `roxy.db-wal`
beside it.** SQLite lays the log beside a file over that file at the next open, and does
not ask whether it is that file's: the restore is undone (every write after the backup
is back) or, when the log had been emptied into the old file in between, the database is
damaged, and the server starts on it. A server stopped hard (a kill, a crash, a power
cut, a container restarting) leaves such a log. `roxy doctor` says when one lies beside
a database no Roxy has open.


## Rules

- All SQL lives in `server/internal/store`. Nothing outside it runs a statement, or
  takes the store's database handle.
- **A statement is run by `execSQL`, `querySQL` or `queryRowSQL`**, never by the
  database's own `ExecContext` / `QueryContext` / `QueryRowContext` (those take a string).
- **Nothing but a constant is converted to `SQL`** outside `sqltext.go`. A value is bound
  (`?`). A sort key, a kind, a column chosen by a request picks an entry of a
  `map[string]SQL` or a `switch` of constants; it is never written into the text. A new
  function that makes `SQL` out of something else goes into `sqltext.go` with a comment
  saying why its output cannot hold a caller's text, and into the list in
  `TestStatementTextIsTyped`. No `fmt.Sprintf`, `strings.Join` or `strings.Replace` for
  statement text: the compiler refuses their result.
- These are checked by `TestStatementTextIsTyped` (reads the source of the store and of
  every other package of the server) and by a named step of the CI's Go job.
- A multi-row read checks how it ended (`endRows(rows)` or `rows.Err()`): `rows.Close`
  alone answers nil for a read that a cancelled context or a failing disk cut short.
  `TestEveryReadOfRowsChecksHowItEnded` reads the store's source and fails on one that
  does not.
- No error of the database's is thrown away (`_ = …Scan(…)`, `_, _ = …ExecContext(…)`):
  `TestNoErrorOfTheDatabaseIsThrownAway`.
- **A function that writes `users`, `devices`, `profiles` or `api_keys` calls
  `s.signInsChanged()`** (a deferred call as its first line does), or what the sign-in
  remembers outlives the change: `TestEveryWriteToASignInTableIsCounted`. The one
  exception is `TouchDevice` (last seen). A new thing the sign-in remembers must be read
  after `SignInGeneration()` and kept with that count.
- Every connection is opened through the statement timer (`store.Open`): a second way to
  open the database would be one the Database page does not see.
- What a request costs in statements is pinned (`TestStatementsPerRequest`): lower a
  ceiling when a route gets cheaper, raise one only with the reason beside it.
- **Two or more writes that belong together go in one `s.write`.** Inside it (and inside
  `s.view`) run every statement on `tx` with the `ctx` handed in, never on `s.db`, and
  call no store method that runs its own statements: give such a method a form that takes
  the `tx` (as `carryMusicMarks` is to `CarryMusicMarks`).
- A read of rows uses `each`, `all` or `one` with the row's mapping written out in the
  function handed to it (`errEnough` stops an `each` that has what it wanted). A row loop
  written out by hand has to end with `endRows`, and there should be no reason for one.
- A transaction is begun by `s.write`, `s.view` or `s.begin`, never by the database's
  own `BeginTx` (the lint fails on it outside `tx.go`).
- A new scan function reads its columns with the types of `columns.go`
  (`text(&x)`, `flag(&b)`, `timeOf(&t)`, `list(&l)`, the "or none" forms for pointers),
  not through `sql.Null…` and a conversion afterwards.
- An id list is a value an id (`placeholders(n)`), cut into parts of 500 when it can be
  long: binding it as one JSON value was measured slower for one id and walked whole
  tables for many (stage 4's notes).
- Nothing in `prepared.go` may wait for the database while a caller waits for it: no
  `Prepare` on the path of a statement's run, and no `Stmt.Close` while the statements'
  lock is held (a close waits for a run under way, which may wait for a connection, which
  a transaction may hold that waits for the lock). Both were written wrong once and hung
  the test suite; `TestStatementsAreKeptAcrossTransactionsAndNeverPreparedInsideOne` and
  `TestKeptStatementsUnderManyCallers` are what caught them.
- **Which connection a statement uses is decided in `sqltext.go` and `readers.go`, by
  what the statement is, never by a caller.** A function that must read what it has not
  committed yet reads on its transaction. Rows are asked for with `querySQL` /
  `queryRowSQL` (`each`, `all`, `one`); `execSQL` never goes to a reader. Nothing but
  `readers.go` takes a connection out of either pool (`Conn`), and what takes every
  reader (the log's emptying, the statistics, the closing) holds no reader while it
  waits for something else: closing a kept statement with the readers held hung the
  suite once (a run of it waits for a reader, the close waits for the run).
- **A migration that drops a table or a column, or deletes or rewrites rows with no
  `WHERE` of its own, says why** on a line of its own: `-- roxy:destructive: <why it is
  right to lose this>`. `TestDestructiveMigrationsSayWhy` fails a new migration that
  does not (a `WHERE` inside brackets is a sub-question's, not the statement's). The
  four shipped before the rule are logged by the test. Nothing destructive is generated
  or applied by a tool.
- **A migration leaves older builds working** (a rollback is the build from before, on
  the database as it is): from 0067 on, no column `NOT NULL` without a `DEFAULT`, none
  with a `CHECK` or `UNIQUE` of its own, no `RENAME`, no `DROP COLUMN`, no `DROP TABLE` or
  `UNIQUE` index on a table an earlier migration made, unless the file says why on a
  line of its own (`-- roxy:breaks-rollback: <why, and what an older build then cannot
  do>`). `TestMigrationsLeaveOlderBuildsWorking` reads the text; CI's "Roll back to the
  previous release" (`server/scripts/rollback-to-release.sh <older checkout>`) runs the
  build from before the newest migration on this build's database, forced rescan
  included, and this build again after it. **A newer build's derived data names what
  made it**, so an older build's writes are not undone or mistaken for its own: a track
  choice's key keeps the number it was taken from, a source the prober revision that
  read it (`model.ProbeRevision`: raise it when the probe stores something new, and the
  files read before are read again in the background), the note of an upgrade the
  migration it is done with.
- **A migration changes `schema.sql` in the same commit**: the test names the first
  line that differs and the command that writes the file again.
- **Rows are read through `each`, `all` and `one`, which close them whatever the row
  function does.** A panic in a row function used to leave the rows open and with them
  their connection: with one connection, every request after it waiting for ever (the
  server recovers a request's panic and goes on). `one` reads as rows too, not through
  the database's "one row", which is only closed by being scanned.
- **A view only reads, and the store holds it to that**: a statement that is not a read
  (`readsOnly`, or one of the PRAGMAs that only look) is refused inside `s.view`, with
  one connection as with readers. Without that, the one connection let a write inside a
  view through.
- **A kept statement is held while it is run** (`take` / `release` in `prepared.go`,
  done by the three statement functions): it is never closed under a run, only when its
  last run lets it go.
- **No write holds the database for long.** A change to many rows that can be worked out
  again from what it reads goes in pieces of a few hundred rows, each a write of its own
  (`RefreshMusicCatalog`); what it has to read first, it reads before its transaction
  begins. The mixed-load tool prints the longest transaction open: it was 780 ms, it is
  14 ms, and a change that makes it tens of milliseconds again needs a reason.
- Statistics are gathered through `Store.Analyze` only; a scanner says
  `StatisticsStale()` when it changed the library and calls `MaintainStatistics` when its
  passes are over.
- A shipped migration is never edited; a new one gets its line in `migrations.lock`.

## Roadmap

Each stage ships by itself, is measured before and after with the tools under
"Measuring", and is undone by reverting it. Stages 1 to 7 change no schema, so an older
build runs on the same file. **The order is deliberate: do not start a stage before the
ones above it are in.**

| # | Stage | State |
|---|---|---|
| 1 | Measurement: statements and transactions timed, the Database admin page | done 2026-12-14 |
| 2 | The certain fixes the audit found | done 2026-12-14 (below) |
| 3 | Typed SQL text and its lint | done 2026-12-14 (below) |
| 4 | The helpers: reads, write transactions, read snapshots, column types | done 2026-12-14 (below) |
| 5 | Statements kept prepared | done 2026-12-14 (below) |
| 6 | Bounded writes | done 2026-12-14 (below) |
| 7 | One writer and four read-only connections | done 2026-12-14, on by default since 2026-12-28 (below) |
| 8 | Migrations the server can undo by itself | done 2026-12-14 (below) |
| 9 | Integrity diagnostics, and a doctor command | done 2026-12-14 (below) |

### Stage 2, as done

| Fix | Before | After |
|---|---|---|
| Who a token is, remembered; "last seen" once a minute | 4 statements, one a write, before every request's own (2 for a picture by cookie) | none while remembered: `/v1/auth/me` and `/v1/music/version` 6 to 2, an album's page 11 to 7, Home 13 to 9 |
| Continue Watching in a few reads | 1,515 statements, 121 ms for a profile with 600 series behind it | 11 statements, 40 ms |
| Reads that never asked how they ended | 11 functions | 0, and a source check |
| Database errors thrown away | 4 functions | 0, and a source check |
| Full `ANALYZE` | 13 indexes with a wrong "401" at 100,000 songs; the liked songs 44 ms | 0; 33 ms. Resume 30 to 12 ms, history 36 to 22 ms at 29,000 items |

Under the mixed load (one connection, each request timed whole, three runs each): the
median request is unchanged within the runs' spread (58 and 61 ms), the 95th percentile
943 to 756 ms, the 99th 1,412 to 1,080 ms, statements 18,200 to 16,400, waits for the
connection 4,300 to 2,560 with the same time waited in all. **What a request waits for
is the long statements ahead of it on the one connection** (a page of 100,000 songs
sorted, 250 to 360 ms; the catalog brought in line, 0.8 s): stages 6 and 7.

Left from stage 2 for later stages: the multi-write functions are still not
transactions (stage 4); `ResumeItems` and the "latest finished episode a series" read
still walk a profile's whole history (12 and about 25 ms at 29,000 items).

### Stage 3, as done

All 346 statements of the store go through the three typed functions; 72 of them had
text put together at run time and were typed by hand (the item and music lists' filters
and orders, the placeholders, three `fmt.Sprintf`s, a `strings.ReplaceAll`, tables named
by kind). The audit had found no statement built from a request's text, and typing them
found none either: this stage makes the next one impossible to write, it fixed no hole.
Nothing an API answers changed, and the timings did not move (a song saved 239 µs, as
before). What was written before the stage follows as it was planned.

### Stage 3 as planned: typed SQL text and its lint (before any query is moved)

Navidrome's idea, taken after it had a real SQL injection through a sort parameter.

- `type SQL string` in the store. A string constant converts to it by itself; a string
  variable does not. A value that comes from a request can then reach a statement only as
  a bound `?`.
- **A static check in CI** (a test over the store's source, or a small analyzer run by
  `go vet`): a conversion `SQL(x)` is refused unless `x` is a constant, and so is building
  `SQL` from `fmt.Sprintf`, `+` with a non-`SQL` operand, or `strings.Join` of strings.
  The few places that must build text at run time (placeholders for a count, an index
  name from a fixed table) go through named functions that the check knows, each with a
  comment saying why its output cannot hold a caller's text.
- **Trusted fragments for what is chosen at run time.** Filters, sort orders and paging
  are composed from `SQL` fragments only: an order table is `map[string]SQL` (a sort key
  from a request picks an entry or is refused; it is never written into the statement), a
  filter adds a fixed fragment and binds its value, a list builder (`musicTrackList` and
  its kin) joins fragments with a function that takes and returns `SQL`. That function
  and the order tables are the whole of it: no conditions DSL, no fluent chain.
- The helpers of stage 4 take `SQL`, never `string`, so a query moved to them cannot be
  handed text made at run time by accident.
- The convention is written into the project's agent instructions when it lands.

### Stage 4, as done

- `write`, `view`, `each`, `all`, `one`, `value` and the refusal of a statement outside
  its transaction (`store/tx.go`). A one-row read through `one()` costs 9.25 µs against
  9.07 µs written out (+2%); the study's prototype was 11% slower there because its
  `one()` went through a row loop.
- The functions that made several writes with nothing around them are one transaction
  each: `UpsertItem` (which also reads the item it replaces in the same transaction),
  `UpdateItemMetadata`, `SetProviderIDs`, `DeleteProviderIDs`, `ResetEpisodeMetadata`,
  `ResetEpisodeToFile`, `UpdateProfile`, `AddWebhookEvent`, `CarryPendingMusicMarks`.
  A test for each puts a trigger in the way of its last write and finds nothing of the
  earlier ones left. A save of 29,000 items went from 239 to 217 µs an item.
- Every transaction is begun in `tx.go` (`write`, `view`, and `begin` for the 25 older
  ones that end themselves), which marks what runs inside it.
- Every read of rows goes through `each`, `all` or `one`: the 90 row loops the store
  had are gone (moved by a script for the shapes it could be sure of, by hand for the
  rest). The mapping of each row is where it was, written out.
- Column types (`store/columns.go`): `text`, `flag`, `number`, `timeOf`, `list` and
  their "or none" forms read a column straight into the value it belongs in. In use for
  items, users, devices, profiles and API keys; the other scan functions move to them
  when they are next touched.

**Tried, measured, and not taken: an id list as one value**
(`IN (SELECT value FROM json_each(?))` in place of `placeholders(n)` and the loops that
cut a list into parts of 500). The study had timed it equal for 10, 100 and 500 ids in a
plain statement. In the store's own reads it is not: for ONE id, which is what a song's,
an album's or an artist's page asks, it costs 13 to 22% more (a song 182 to 205 µs, an
album 224 to 266 µs); and for a long page the planner walked the whole albums and
artists tables in place of looking the ids up (the plan test caught it), because it
cannot know how long the list is. The lists stay a value an id, in parts of 500. If the
one text matters for a statement kept prepared (stage 5), measure that statement.

Nothing an API answers changed in this stage. Checked beyond the suite: the watch order
and the identities of the 2,914 files of a copy of a live database (0 changed), and the
timings at 100,000 songs and 29,000 items, which did not move.

### Stage 4 as planned: the helpers

Moved one file of the store at a time, each move leaving the tests untouched.

- **Reads with explicit row mapping**: `all[T](ctx, q, scan, args…)` and `one[T](…)`.
  The row's mapping stays a `scan` function per row type, written out (as
  `scanMusicTrack` is): no reflection, no mapping by column name. Reading by name gave
  wrong values without an error on the store's own select lists (two columns of one
  name, expressions with no alias).
- **Consistent error propagation**: a read cannot forget to check how it ended (the
  helper does it once), "not found" is one typed error, no function throws a database
  error away. The source checks of stage 2 stay as guards.
- **Explicit write transactions**: `write(ctx, func(tx) error)`. `BEGIN IMMEDIATE`, so
  nothing upgrades from reading to writing mid-way; rolled back on error and on panic; a
  bounded retry only at `BEGIN` and only on "busy", so a function is never run twice by
  surprise. The functions that make several writes with no transaction today
  (`UpsertItem`, `UpdateProfile`, `SetMusicFavorite`, `UpdateItemMetadata`,
  `ResetEpisodeMetadata`, `ResetEpisodeToFile`, `CarryPendingMusicMarks`,
  `AddWebhookEvent`) become transactions as they move.
- **Explicit read snapshots**: `view(ctx, func(q) error)` for reads that must agree with
  each other (a page's ids and then its rows; a counter and the list it describes).
- **One way to write an id list**: `IN (SELECT value FROM json_each(?))`. One statement
  text for any count, no cutting into parts of 500. Measured the same speed as a
  placeholder an id.
- **Column types** for the store's times (ISO text), JSON lists and nullable texts
  (`Scan`/`Value`), declared once.
- The prototype of all of this was 165 lines and ran within 4% of the store's speed (11%
  on one read whose cause was not isolated: measure the real one against the store).

### Stage 5, as done

Medians of five runs in a library of 5,000 songs
(`go test ./internal/store -run XXX -bench PointReadsAndSaves -benchmem -count 5`, with
`ROXY_DB_PREPARED=0` for the first column):

| | as text | kept prepared | |
|---|---:|---:|---:|
| a song for a profile | 190 µs | 112 µs | 0.59x |
| one album / one artist | 229 / 203 µs | 149 / 146 µs | 0.65x / 0.72x |
| an album's songs | 451 µs | 353 µs | 0.78x |
| one item | 77 µs | 30 µs | 0.39x |
| the two counters; a setting | 8.7; 8.3 µs | 4.7; 4.6 µs | 0.55x |
| a place in a film written | 44 µs | 10.5 µs | 0.24x |
| a song saved (new; again) | 474; 455 µs | 158; 140 µs | 0.32x |
| an item saved again | 179 µs | 100 µs | 0.56x |

Under the mixed load (one connection, whole requests, three runs each) the median write
went from 0.67 to 0.25 ms; the reads' percentiles did not move outside the runs' spread
(p50 62 and 56 ms, p95 796 and 925 ms): what a request waits for there is still the
long statements ahead of it on the one connection (stages 6 and 7).

An id list stays a value an id (stage 4's notes), so a statement with a list has a text
a length: the lengths that come again (one id, a page of 100) are each kept.

### Stage 5 as planned: statements kept prepared

The largest gain per statement found: a point read 133 to 39 µs, a song's whole save 465
to 127 µs, 5,000 saves 2.31 to 0.64 s.

- For **fixed-shape statements run often**: the point reads, the counters, the saves.
  Lists whose text is put together at run time are prepared only if measured to pay.
- **Bounded**: a map from a statement's text to its prepared form with a fixed ceiling
  and eviction; an id list as one value (stage 4) keeps one text for every length.
- **Lifetimes**: prepared on the store's handle (`database/sql` prepares per connection
  as needed), used inside a transaction through `tx.Stmt`, closed when the store closes.
  SQLite plans a prepared statement again by itself after a schema change or an
  `ANALYZE` on that connection; a test pins it.
- The timer of stage 1 already sees prepared statements.

### Stage 6, as done

- **The music catalog is brought in line in short writes**, 200 albums (then artists) a
  write, each a statement of its own. As one transaction it held the database for
  writing for 0.8 s at 100,000 songs, with every other write behind it. What the pieces
  write is worked out from the songs each time, so a refresh that stops half-way is
  finished by the next (the scanner counts the catalog as in line only when the refresh
  returns nil). It ends up exactly as the one transaction left it, whatever the size of
  the pieces (`TestTheCatalogInPiecesIsTheCatalogInOneGo`).
- **The pictures found in a folder's own folders are read before their write begins**:
  the reading was 0.2 s of that transaction; the write holds the few rows that changed.
- A music folder's removal still brings the whole catalog in line inside its own
  transaction (rare, and all or nothing with the removal).

Under the mixed load (three runs each, whole requests), against stage 5: the longest
transaction open 780 ms to 14 ms; reads p95 925 to 570 ms, p99 1,343 to 863 ms; writes
p99 487 to 335 ms; the median read unchanged within the runs' spread (56 and 64 ms). The
refresh itself takes longer by the clock (0.8 to about 1.5 s), which is the point: the
rest gets its turn between the pieces.

**Measured and not taken: a scan's saves in one transaction a batch.** With statements
kept prepared a song's save is 155 µs alone and about 100 µs in a transaction of 10 to
200 (no gain past 10): 5 seconds saved in a first scan of 100,000 songs, whose time is
the reading of the files. The scanner looks things up between two saves, so batching
means reworking the part of it that decides which song is which. `saveMusicTrack` takes
an open transaction, for the day that is worth it.

Not a rule that needed code: the passes that follow a scan (loudness, lyrics, the trim
of the listens' log, the statistics) write a row at a time and run when the scan's own
writes are over.

### Stage 6 as planned: bounded writes

- Bringing albums and artists in line with the songs is one transaction of about 0.8 s
  at 100,000 songs; every other write waits behind it (a player's progress report at
  p95 800 ms). In bounded pieces: what a pass touched, or a few hundred at a time.
- A scan's saves in one transaction a batch (the batch exists; the transaction is one a
  song today).
- No background writer runs during a scan (Navidrome's lock trouble came from exactly
  that, and from one `ANALYZE` holding the write lock for 26 minutes).

### Stage 7, as done (2026-12-14), and on by default since 2026-12-28

`ROXY_DB_READERS` in the server's environment is how many there are (4 when it is not
set, 16 at most, 0 for the one connection). "How it works today" says what it does.
Nothing else changes with it: no schema, no file format; `ROXY_DB_READERS=0` is the way
back.

**The mixed load, whole requests, three runs each (medians), 100,000 songs:**

| This machine (NVMe, 16 cores) | one connection | four readers |
|---|---|---|
| Reads: p50 / p95 / p99 | 73 / 565 / 711 ms | 1.4 / 205 / 331 ms |
| Reads served a second | 22 | 35 |
| Writes: p50 / p95 / p99 | 0.26 / 126 / 336 ms | 0.26 / 1.7 / 5.7 ms |
| Writes served a second | 93 | 192 |
| Waits for a connection | 3,400, 1 min 49 s in all | 610 to write (0.9 s), 160 to read (1.2 s) |
| Memory (RSS) / largest log | 37 MB / 4 MB | 46 MB / 17 MB |

**On a small machine with a slow disk** (a container held to one core, 512 MB and a disk
of 3 MB and 150 writes a second; `~/ops/roxy-itest/slowdisk.sh` on the owner's server):

| One core, 512 MB, 3 MB/s | one connection | four readers |
|---|---|---|
| Reads: p50 / p95 / p99 | 891 / 3,163 / 3,320 ms | 2.5 / 519 / 936 ms |
| Reads served a second | 6.5 | 27 |
| Writes: p50 / p95 / p99 | 0.76 / 1,603 / 3,076 ms | 0.53 / 995 / 1,590 ms |
| Memory (RSS) / largest log | 34 MB / 3 MB | 66 MB / 19 MB |

Two cores, same disk (one run each): reads p50 831 to 1.4 ms, p95 3,246 to 211 ms;
writes p95 1,588 to 1,199 ms. One core, 160 MB and a disk of 1 MB and 60 writes a
second (two runs each): reads p50 5.1 s to 2 ms, p95 8.8 s to 0.45 s, 2 to 28 served a
second; writes p95 5.7 to 4.4 s, p99 8.6 to 8.0 s; 55 to 67 MB of the 160, nothing
killed. **No statement failed in any run, with or without readers**: no "database is
locked", no wait that ran out. The one figure that is worse with readers is the longest
single write (5.4 to 9.5 s on the first machine, 11.5 to 17 s on the last): it is the
catalog refresh, which is many short writes by design (stage 6) and takes its turns
among more callers; every other kind of write was at most 1.8 s where it was 3.2 s.

The log's emptying on the slow machine (made to happen at 6 MB): seven in 45 seconds,
none given up, reads held for 200 ms at the last.

**What the plan had wrong, or did not know:**

- "Each reader runs `ANALYZE sqlite_schema`" cannot be: it asks for a write, and a
  read-only connection refuses it. The readers are closed and opened again instead
  (every one taken first, so each is; a test asks all of them for their plan).
- With STAT4 in this build the planner goes by the value asked for as well as by the
  statistics: a test of "which index" must ask with the same value before and after.
- A store closed while reads still came left files beside its database: a read that had
  been given a connection not opened yet opened it after the writer had closed and taken
  the log with it. Every reader is taken before any is closed. (Found by the API's suite
  run with readers on, one run in six.)
- Closing the readers' kept statements while holding the readers waits for ever (a run
  of one waits for a reader, the close for the run): the database is closed first.
- Emptying the log by "take every reader, then checkpoint" holds every read for as long
  as the connection that writes is busy, which on a slow disk is seconds. The writer is
  taken first, and the bulk moved over (PASSIVE) with reads going on.
- `wal_checkpoint(TRUNCATE)` answers 0 pages when it succeeds: what an emptying moved is
  told by the log's size before it.
- The mixed-load tool copied its library right before the clock started; on the slow
  disk the copy was still being written out for the whole run, and the first write
  waited 23 s for it. The copy is synced first.

**Before it was on by default** (the conditions of the plan, all met):

| Condition | State |
|---|---|
| The store's, the API's, the music's, the library's and the sign-in's suites with readers on, under the race detector, in CI | was a named step of the Go job; now the whole suite runs so, and the named step is `ROXY_DB_READERS=0` |
| What a route writes is read back through the readers | the API's suite 16 times with four readers: no failure |
| The mixed load on slow storage and on a constrained machine | done, above |
| A week on a real server with the Database page watched ("Waited to read", "Write-ahead log emptied … given up") | two weeks (2026-12-14 to -28), 29 starts: no "database is locked", no emptying given up |

The plan as it was written:

#### Stage 7 as planned: one writer and four read-only connections

Measured under a mixed load at 100,000 songs: reads p95 381 to 73 ms, writes p95 143 to
1.1 ms, reads served 41 to 69 a second, for 13 MB more memory.

- **Behind a switch** (`ROXY_DB_READERS`, 0 = today's single connection), off by default
  at first.
- Readers are opened read-only with `query_only`: a write sent to one by mistake fails
  loudly. Which connection a function uses is decided in the store, never by a caller.
- **The write-ahead log is emptied on purpose** (past 32 MB and at shutdown: take every
  reader, `wal_checkpoint(TRUNCATE)`, let them go), with `journal_size_limit` between.
  Left alone it grew to 201 MB in a 20 s stress run.
- **Statistics are synchronised**: after an `ANALYZE` on the writer each reader runs
  `ANALYZE sqlite_schema`, which reads them again and gathers nothing. Checked with two
  connections: without it the second kept its old plan.
- Migrations and the statistics at start run on the writer before the readers open.
- **Before it is on by default**: the store's and the API's suites and the race detector
  with readers on, in CI; read-after-write through the API for every write route with
  readers picked at random; **the mixed load on slow storage and on a constrained machine**
  (a throttled disk, one or two cores, half a gigabyte of memory: Navidrome's lock
  trouble showed on a NAS, and it shipped a read/write split in v0.53 and took it back
  six months later without saying why); then a week on a real server with the Database
  page watched.

### Stage 8, as done

- **The copy and the way back** are in "How it works today". Tested on real upgrades
  (`store/premigrate_test.go`): an upgrade of two migrations whose second fails leaves
  the database's file with the checksum it had before the start, no log beside it, the
  copy kept, the older build opening it with the owner's rows and a clean integrity
  check, the same start failing the same way again, and the upgrade going through once
  the migration is right; a copy is made before the first migration of a start and at
  no other time, and the last two are kept; a server stopped hard has its last writes
  in the log, and the copy holds them; a copy that cannot be made does not stop the
  start; nothing is put back over a log that would not go.
- **Why the file and not `VACUUM INTO`**: that writes the database out anew, and
  "exactly what it was" is the point (a rebuilt file may also number rows afresh).
- `store/schema.sql`: 673 lines, 100 objects. A database upgraded from migration 0036
  has the schema of one made today (a test), and so has the owner's, which came from
  0001 over months (checked on a copy).
- The destructive check found, in the sixty shipped: three dropped tables
  (0007, 0019, 0021) and two rewrites of every row (0021, and a counter's trigger in
  0060). They stand as they are.

What a copy costs: the database's size on disk, twice (109 MB each on the owner's
server), and the time to write it once an upgrade.

#### Stage 8 as planned: migrations the server can undo by itself

- **A copy before migrating, made by the server**: when a start finds migrations to
  apply, empty the log, copy the database file, migrate, and on failure put the copy back
  and refuse to start with the reason (but never put a copy back over a log that could
  not be retired). Keep the last two. **Recovery is tested**: a migration made to fail in
  a test must leave the old database in place and readable.
- The whole schema as one generated file in the repository (`store/schema.sql`), with a
  test that fails when it differs from what the migrations produce.
- A check on new migrations: `DROP TABLE`, `DROP COLUMN`, and a `DELETE` or `UPDATE` with
  no `WHERE` fail the test unless the file says why on a line of its own
  (`-- roxy:destructive: …`). Nothing destructive is generated or applied automatically.

### Stage 9, as done

- **What is looked at** is in "How it works today". On the owner's database (109 MB,
  5,271 items, 816 songs) the whole look with every index takes 185 ms; it found
  nothing wrong, there and in the night's backup archive.
- **The doctor command was built**, because it can do two things the page cannot: look
  at a database no server is running on (one that will not start, the copy a failed
  upgrade left: stage 8), and look at a backup before it is put back, straight out of
  its archive. In a container: `docker exec -u 1000:1000 roxy roxy doctor`, or with a
  file. It reads nothing else of an archive.
- **The search index (`items_fts`) is only checked for its structure.** It has been
  empty and unread since migration 0044 (search goes by the titles themselves); held
  against the titles it "fails" by design, which the first try of this check did, on a
  database with nothing wrong. A rebuild of it, which the plan had the doctor offer,
  would fill what nothing reads: not built.
- **Rows of the library**: the same questions the tests and drills ask
  (`CheckIntegrity`), but for the history no item shows, which a real library keeps on
  purpose (a file deleted for good may come back).
- A database of another build is said to be one and not called wrong: an older one is
  what a backup is, and the schema is then not compared.

#### Stage 9 as planned: integrity diagnostics

- `PRAGMA quick_check` and `foreign_key_check`, and the search index's own integrity
  check, run on request from the Database admin page (and after a restore), never by
  themselves on a large database at start.
- **A doctor command to consider** (`roxy doctor`, as Navidrome has): integrity, foreign
  keys, a rebuild of the search index, a check that a backup can be opened. Decide when
  the page exists whether a command adds anything to it.

## Measuring

- The Database page of a running server (above): what really costs time there.
- What a request costs in statements: `go test ./internal/api -run StatementsPerRequest -v`.
  Its ceilings are today's figures; a route that got dearer fails it.
- A made-up library of 100,000 songs, each list timed:
  `ROXY_BIG_MUSIC=1 go test ./internal/store -run BigMusicLibrary -v`.
- The video pages at 29,000 items, each question timed and its statements counted:
  `ROXY_BIG_VIDEO=1 go test ./internal/store -run BigVideoLibrary -v`.
- The small reads and saves one at a time, with and without kept statements:
  `go test ./internal/store -run XXX -bench PointReadsAndSaves -benchmem -count 5`
  (`ROXY_DB_PREPARED=0` in front for "without").
- **The mixed load**: many callers at once on 100,000 songs (8 browsing clients, two
  players, favourites, a scan saving 200 songs a second, a loudness pass), with the
  percentiles of every kind of request, the waits for the connection and the costliest
  statements: `ROXY_MIXED=1 go test ./internal/store -run MixedWorkload -v -timeout 60m`
  (the file's header lists its settings; `ROXY_DB_READERS=0` in front for one connection,
  `ROXY_MIXED_LOG_MB=6` to see the log emptied in a short run). Run it before and after
  any change to this layer, on the same machine in the same hour, three times each: its figures compare,
  they are not absolute, and one run's percentiles move by a third. It times each
  request whole. The study's own figures (research folder, section 5.1) timed "who is
  asking" apart from the page, so its one-connection baseline reads p50 16 ms where a
  whole request is 58 ms: compare a later stage with this tool's figures, not with
  those.
- A test's database starts as a copy of one made once in the life of its test binary
  (`store.NewDatabasesStartAsCopies`, called from `store_copy_test.go` in each package
  that opens one: add the file to a new package's tests). Making each through sixty
  migrations took the store's suite past go test's ten minutes under the race detector.
  A test about a database's first start makes its own (`newDatabase` in the store's
  tests). A test that changes one of the store's variables does it with `during`,
  before it opens its store.
- The baseline figures of the study are in `docs/research/database-2026-12/PROPOSAL.md`,
  section 5.

## The review of 2026-12-14

An outside review of stages 5 to 9 (31 points) was gone through point by point, each
checked against the code before anything was changed. What was real and is changed
(each with a test seen failing without it):

- **The doctor took a database in use for one that stands alone** when its log was
  empty, which it also is right after a running server has emptied it: the look then
  read, without locks, a file the server went on changing. It goes by whether a log or
  its index is there at all.
- **A kept statement could be closed between being looked up and being run** (it had
  made room for another): the run failed with "statement is closed". Statements are
  held while they are run.
- **A start that could not copy the database migrated it anyway.** It is refused now,
  unless the owner says otherwise (above).
- **An upgrade stopped by a kill or a power cut** made the next start take the
  half-upgraded database for the one to keep. The note of an upgrade under way (above).
- **Rows left open when a row function panicked**, in `each`, `all` and `one`.
- A statement that could not be prepared was never tried again; it is tried three times.
- The checks of the doctor each saw the database at their own moment; they see one.
- An error from making a folder safe on the disk was thrown away; it fails the copy now
  (a file system with no such thing to offer is still not an error).
- The log's emptying held every write for up to three seconds at every look while a
  read that does not end kept it from succeeding: one second, and tried again later
  and later.
- New statistics took every reader at once, which could run out of time and held other
  reads back: connections are told they are old instead.
- Putting a copy back removed the log's files by hand: SQLite retires the log itself
  now, which it only does when nothing else has the database open.
- A view could write on the one connection. Old stop marks of music players stayed
  until another player stopped. A list of which only some entries were texts was read
  with gaps. A number too large for a 32-bit int would have been cut to another.
- The lint of statement text had ways round it that were not a call inside a function
  (a method taken as a value, another name for `SQL`, a pointer conversion, a function
  over any kind of string, a conversion outside any function, `unsafe` and `reflect`):
  each is found now, and the lint is tested on each written out.
- The doctor says what it did not look at (the rest of an archive, a check that cannot
  be made read-only, a database of another build) beside "nothing is wrong", and does
  not unpack an archive there is no room for.

What was looked at and left, with the reason:

- *Requests of several statements may see different moments* (with readers): they could
  before, with one connection (other requests' statements ran between two of one
  request's). Each new statement sees every write committed before it, so a later read
  is never older than an earlier one. The one place where the order matters, a list
  and the library's counters, reads the counters first and says why (`musicVersion`).
- *The window between a change to a sign-in and the counter moving*: the counter moves
  after the commit and before the change's caller is answered; an answer read before
  the commit is kept under the old count and never used. Tested under load with four
  readers for a disabled account, a role, a device, a profile and a password
  (`TestWhatEndsASignInHoldsUnderLoadWithReaders`).
- *"Last seen" bookkeeping under concurrent requests*: one mutex around the look and the
  note; two requests at once write once.
- *A report with the number of one already taken is taken again*: it is the same news,
  and a stop wins a tie.
- *A flag that holds a 2 is false, a text that is no time is no time*: as the store has
  always read them, and tested; one bad value should not make a page unreadable.
- *The unused search index stays in the schema*: an older build put back on this
  database still writes to it (migration 0044 says so).
- *Missing or unknown migrations are not "wrong"*: an older database is what a backup
  is. The doctor now says whose build the database is, apart from its health.

## What not to do

- No ORM, no query builder library, no mapper library (ADR-0009 has the measurements).
- No builder of our own either: the layer is helpers. If a helper starts to take
  conditions or joins as arguments, stop.
- No second place for SQL: every statement is in `server/internal/store`.
- No statement text made from a value that came from outside the program.
- No migration edited after it shipped; no destructive statement without its marker.
- No external database, cache or monitoring service.
