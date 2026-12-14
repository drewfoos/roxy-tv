# Data-access libraries on Roxy's store: prototypes and measurements

2026-12-13. Built by a research agent in a scratch copy of the server (nothing in the real
checkout was touched); its numbers are in `results/frameworks/`, its code in
`prototype/frameworks/` (Ent's 76,784 generated lines left out; `run.sh` makes them again).
I re-derived the medians from its raw benchmark file and they agree with its table. Part 2
(Squirrel + dbx, a plain row mapper, the proposal's own helpers, prepared statements by
hand) is at the end; its second run of all the timings agrees with the first within 4%
but for R6, where the store's own code was slow in the first run (652 µs against 551 µs)
and every library looked better for it: that row is the second run's, the rest of part 1
is the first's.

Compared: the store's own code ("hand") against sqlc 1.31.1, Bun 1.3.0, Ent 0.14.6 and GORM
1.31.2, all on `modernc.org/sqlite` 1.60.1 (no cgo) and on the database `store.Open` makes
(one connection, WAL, the store's 60 migrations). Library: 100,000 songs, 10,000 albums and
artists, a profile that has played half; 14,400 episodes with files, provider ids, pictures
and watch state.

## What was built

| | operation | store code reproduced |
|---|---|---|
| R1 | one song for a profile | `GetMusicTrack` |
| R2 | a page of songs with filters and order chosen at run time | `ListMusicTracks` (count, ids in order, rows by id, credits) |
| R3 | 100 albums with artist, summed listens, genres | `ListMusicAlbums` + `fillAlbumGenres` |
| R4 | one file's save in one transaction | `SaveMusicTrack` |
| R5 | 5,000 new songs | through R4, and with the library's bulk facility |
| R6 | a season's episodes with watch state | `ListItems` by parent + `UserDataForItems` |

Every prototype was checked against the store before it was timed: the reads with
`reflect.DeepEqual` on the API's model values (R2 on the three measured lists plus 17 more,
every sort, direction and filter), the writes by comparing 1,262 rows of seven tables and
both counters after each step of a five-step script.

## Timings

Medians of 5; in brackets, times the store's own code.

| operation | hand | sqlc | Bun | Ent | GORM |
|---|---:|---:|---:|---:|---:|
| R1 one song | 132 µs | 143 µs (1.08x) | 173 µs (1.31x) | 266 µs (2.01x) | 279 µs (2.10x) |
| R2a songs by title, first 100 | 82.7 ms | 83.6 ms (1.01x) | 84.3 ms (1.02x) | 87.1 ms (1.05x) | 85.2 ms (1.03x) |
| R2b songs by plays, 1,000 from 50,000 | 363.2 ms | 363.8 ms (1.00x) | 362.0 ms (1.00x) | 369.6 ms (1.02x) | 371.2 ms (1.02x) |
| R2c genre + 2 words + liked | 61.2 ms | 60.9 ms (1.00x) | 50.3 ms (0.82x) | 87.1 ms (1.42x) | 62.5 ms (1.02x) |
| R3 100 albums | 6.7 ms | 6.9 ms (1.03x) | 7.2 ms (1.08x) | 8.0 ms (1.20x) | 7.9 ms (1.18x) |
| R4 save a new song | 457 µs | 495 µs (1.08x) | 534 µs (1.17x) | 708 µs (1.55x) | 656 µs (1.44x) |
| R4 save an unchanged song | 453 µs | 492 µs (1.09x) | 551 µs (1.22x) | 722 µs (1.60x) | 670 µs (1.48x) |
| R5 5,000 songs through R4 (5,000 transactions) | 2.29 s | 2.45 s (1.07x) | 2.65 s (1.16x) | 3.45 s (1.51x) | 3.13 s (1.37x) |
| R5 5,000 songs, bulk (1 transaction) | 395 ms | 430 ms (1.09x) | 235 ms (0.59x) | 347 ms (0.88x) | 251 ms (0.63x) |
| R6 a season's episodes with watch state (second run; see below) | 551 µs | 613 µs (1.11x) | 705 µs (1.28x) | 757 µs (1.37x) | 845 µs (1.53x) |

| variant | result |
|---|---|
| sqlc with prepared statements | R1 67 µs (0.51x), R6 564 µs (1.02x); it cannot prepare a statement with a `sqlc.slice`, so one of R1's three and four of R6's six stay unprepared |
| sqlc with ONE fixed statement for the list in place of the handwritten builder | R2a 305 ms (3.69x), R2b 583 ms (1.61x), R2c 142 ms (2.32x); it could answer 1 of the 17 other song lists |
| Ent with its own builder for the album listens (a plain JOIN) | R3 67 ms (10x) |

Bytes allocated per operation: hand 7 KB for R1 against 27 KB (Bun), 45 KB (Ent), 63 KB
(GORM); for 5,000 saves through R4, 33 MB against 309 / 347 / 435 MB. sqlc is within a
fifth of hand throughout.

Statements sent per operation (BEGIN/COMMIT not counted): R1 3 / 3 / 2 / 5 / 3 (hand, sqlc,
Bun, Ent, GORM); R3 5 / 5 / 5 / 8 / 6; a bulk of 20 new songs 193 / 193 / 8 / 8 / 8.

## What each costs to have

| | lines by hand | generated | modules in go.mod | binary of a small program | 
|---|---:|---:|---:|---:|
| hand | (the store: about 1,000 for these operations) | 0 | 34 | 11.74 MB |
| sqlc | 761 | 1,954 | 34 | 11.80 MB |
| Bun | 878 | 0 | 49 | 12.99 MB |
| Ent | 1,132 | 76,784 | 86 | 31.36 MB |
| GORM | 825 | 0 | 39 | 15.49 MB |

Plus 523 lines shared by all four (the order rules, the mapping to the API's model, the
genre names: none of it any library's business). **No prototype is shorter than the store's
own code for the same operations.**

## What is checked, and when

| | checked against | a mistake shows |
|---|---|---|
| hand | nothing | at run time, in tests |
| sqlc | every table, column and parameter of each fixed statement against the catalog built from the migrations | at `sqlc generate`, then the compiler |
| Bun, GORM | nothing (struct tags and text) | at run time |
| Ent | its own schema files, which nothing checks against the real tables | compile time for the first, run time for the second |

## sqlc and the migration folder

Given `store/migrations` as its schema, sqlc read all 60 files without error (51 `ALTER
TABLE ADD`, 34 `CREATE TRIGGER`, 3 table rebuilds, the FTS5 table, the vacuum marker). Its
catalog equals the live schema on 42 tables and 363 columns (the one difference: the FTS
column's type).

Its query parser on what the store writes: `INSERT OR IGNORE`, `ON CONFLICT DO UPDATE …
WHERE`, `INDEXED BY`, `CROSS JOIN … ON`, `?1` reused, `RETURNING` are accepted. Rejected:
a second `LIKE … ESCAPE` in one statement (works bracketed), a column alias `last`,
`items_fts MATCH ?`, the one recursive CTE tried. Two silent traps that generate cleanly
and fail at run time: `sqlc.arg()` inside ORDER BY stays in the SQL as text, and one
`sqlc.slice()` used twice is filled once. Expression types need `CAST`s (`SUM(int)` comes
out as a nullable float, `MAX(text)` as `interface{}`). No bulk insert for SQLite.

## Who owns the migrations

sqlc never opens the database. Bun and GORM create or alter only when asked, and were not.
Ent generates a migration; asked what it would do (nothing run), it printed 64 statements
that rebuild each of the 15 mapped tables, `media_sources` with only two of its columns.

## Obstacles, by library

- **Ent**: needs one id column a type, so six tables with composite keys only work by naming
  SQLite's hidden `rowid`; the profile's marks (which point at a song, an album or an artist
  by `kind`) have no fitting relation; an upsert that changes nothing (the normal case in a
  scan) returns "no rows in result set"; its builder has no `CROSS JOIN` (the store's
  join-order hint is lost: 0.7 ms became 36 ms) and writes "has a mark" as `EXISTS` (1.42x).
- **GORM**: the usual pure-Go dialector panics beside `modernc.org/sqlite` (both register
  the driver name `sqlite`); the official one works handed the store's connection but pulls
  the cgo driver into go.mod; cannot read the store's ISO-text times into `time.Time`.
- **Bun**: sends no bound values at all (every value is written into the statement text,
  escaped by Bun; nothing can be prepared or reused); its models are an unchecked hand copy
  of the schema; an empty JSON column (`''`) is an error.
- **All three**: times and JSON columns have to stay strings handled as today; the ORDER BY
  rules, the `CASE` upsert rules and the aggregates remain SQL text.
- **sqlc**: the parser traps above; the run-time lists stay handwritten.

## Where it is not a fair fight

Hand's bulk write is new code (the store only has the per-song path). The ORMs read whole
rows minus three large columns excluded by hand. One goroutine, one connection, a warm
cache. The box was shared (load 2 to 3; spread at most 5% on most rows, 14% on R6). Each
prototype is a careful first version written in one sitting.

## Project facts (module proxy, 2026-12-13)

sqlc v1.31.1 (2026-04-22, MIT, 2 releases in 12 months); Bun v1.3.0 (2026-10-01, BSD, 3);
Ent v0.14.6 (2026-03-17, Apache-2.0, 1); GORM v1.31.2 (2026-06-22, MIT, 1);
`modernc.org/sqlite` v1.64.0 (2026-12-01; the product pins v1.60.1).

## Part 2: Squirrel + dbx, a plain mapper, the helpers themselves, prepared statements

Asked after Navidrome came up: could Squirrel, dbx or another light library take more
maintenance off the store than a handful of helpers of our own, at no cost in speed. Four
more prototypes of the same six operations, checked against the store the same way and
timed in a second run of everything (`results/frameworks/medians.txt`; the first run is
kept as `run1-*`):

- **sqdbx**: Masterminds/squirrel 1.5.4 building the statements and pocketbase/dbx 1.12.0
  running them and reading rows into structs, under a shared base, the way Navidrome was
  built until November 2026 (`sqdbxq/`: `base.go` is the base, `music.go` its music part).
- **mapper**: the store's own SQL text, rows read into structs by name with jmoiron/sqlx
  1.4.0 (reads only; scany 2.1.4 was tried on the same select lists and not carried on).
- **helpers**: no library. The store's SQL run through the helpers the proposal describes,
  written in full: a transaction runner, "read every row with a scan function", the id
  list helper, column types for time and JSON (`helperq/helpers.go`, 165 lines).
- **hand-prepared**: the store's statements prepared once and kept.

### Timings (times the store's own code)

| operation | hand | helpers | mapper (sqlx) | Squirrel + dbx | hand, prepared |
|---|---:|---:|---:|---:|---:|
| R1 one song | 133 µs | 1.11x | 1.14x | 1.78x | **0.29x** (39 µs) |
| R2 a page of songs, three kinds | 60-367 ms | 1.00-1.01x | 1.00-1.02x | 1.00-1.02x | (not built) |
| R3 100 albums | 6.7 ms | 1.01x | 1.04x | 1.08x | (not built) |
| R4 save a new song | 465 µs | 1.00x | (hand's) | 1.50x | **0.27x** (127 µs) |
| R4 save an unchanged song | 458 µs | 1.02x | (hand's) | 1.61x | **0.27x** (125 µs) |
| R5 5,000 songs through R4 | 2.31 s | 1.00x | (hand's) | 1.49x | **0.28x** (0.64 s) |
| R5 5,000 songs in one transaction | 394 ms | (not built) | (hand's) | 1.12x | (not built) |
| R6 a season's episodes | 551 µs | 1.04x | 1.12x | 1.52x | 0.73x |

Memory for one song: 7 KB by hand, 9 KB helpers and mapper, 31 KB Squirrel + dbx; for
one save 7 KB against 78 KB; for 5,000 saves 33 MB against 380 MB.

### What each costs to have

| | lines by hand | modules in go.mod | binary |
|---|---:|---:|---:|
| the store's own code for R1-R4 and R6 | about 1,016 | 34 | 11.74 MB |
| helpers (165 of helpers, once for the whole store, + 328 for the six operations, over 386 lines of the store's SQL and scan functions copied) | 493 + 386 | 34 | 11.76 MB |
| mapper (reads only; over the same SQL text) | 353 + SQL | 39 | 11.83 MB |
| Squirrel + dbx (base, music part, operations, row structs) | 870 | 47 | 12.03 MB |

Releases, from the module proxy: Squirrel's last is v1.5.4 of 2023-03-17 (none in 45
months); sqlx's v1.4.0 of 2024-04-15; scany's v2.1.4 of 2025-03-19; dbx's v1.12.0 of
2026-02-11 (one in twelve months). All MIT.

### What went wrong, by library (`results/frameworks/obstacles.txt`)

- **Reading the store's select list by name gives wrong values, silently.** A song's
  select list has two columns called `loudness` (the song's and its album's) and columns
  that no struct field is for. Asked for song t7 (on album al0, loudness -14.2): dbx
  answered with an empty album id and no loudness, and no error; sqlx refuses ("missing
  destination name title") unless told to let unknown columns go, and then answers the
  same wrong row; scany refuses ("duplicate column 'loudness'"). To read by name, every
  select list in the store has to be rewritten with a unique alias a column.
- **A NULL into a string field is an error** in sqlx and dbx (pointer fields or
  `sql.Null…` again), and so are the store's times and JSON lists into `time.Time` and
  `[]string`: both work only with the same two column types the helpers have. A mapper
  does not remove them.
- **dbx's own builder**: no upsert for SQLite ("Upsert is not supported"); an ORDER BY
  holding an expression is quoted as if it were a column's name (broken SQL); `Like`
  escapes `%` with a backslash and writes no `ESCAPE`, which SQLite then does not honour:
  a search for "100%" found 0 songs where the store finds 1, without an error.
- **Squirrel into dbx**: Squirrel writes `?`, dbx binds by name only, so every statement
  is rewritten `?` → `{:p0}` → `?` (Navidrome's own complaint when it left). In one pass
  that is small (0.08 ms for 1,000 ids); written the short way, with `strings.Replace`, an
  insert of 18,500 values takes 418 ms to rename.
- **What Squirrel does not do**: the store's order rules, its `CASE` upserts, its
  `CROSS JOIN` hints and its aggregates go into the builder as text fragments. It
  composes in R2, the id lists and R3's subquery join; in R1, R4 and R6 it only wraps
  fixed statements, so the 1.5 to 1.8x there is the wrapping, the placeholder renaming
  and dbx's reading by reflection (not split between the two libraries). A statement put
  together again at every call cannot be prepared once. The prototype does not cut its
  id lists into parts.
- Fine everywhere: a handwritten statement and a library's in one transaction, both
  ways round; cancelling a context; the two `LIKE` inputs with wildcards in them (but for
  dbx's own `Like`, above).

### Answer to the question

Counted in the store (`results/frameworks/store-patterns.txt`): 94 row loops with 134
`rows.Close()` and 83 end-of-rows checks written out, 85 single-row reads, 27
transactions begun by hand, 21 id lists built by hand with 10 chunk loops, 62 times
formatted and 41 parsed, 20 JSON conversions, 78 nullable destinations. That is where the
maintenance is.

- A **builder** (Squirrel, dbx's) touches one line of that list, the id lists. The
  statements it would build are the part of the store that is not repetitive.
- A **mapper** (sqlx, scany, dbx) takes the row loops and the scan functions, at the price
  of rewriting every select list, of the trap above when one is not, and of keeping the
  column types anyway. Speed is near hand's (1.00 to 1.14x).
- **165 lines of helpers** take the row loops, the end-of-rows checks, the transactions,
  the id lists, the times, the JSON and the nullable texts, at 1.00 to 1.04x of hand, with
  no module added and nothing between the store and its SQL. The one-song read is 1.11x
  and its cause was not isolated (likely `queryOne` going through `QueryContext` and a row
  loop where the store uses `QueryRowContext`, and nullable columns scanned through a
  pointer to a pointer, which takes `database/sql`'s reflection path; the more bytes on
  lists are probably `queryAll` growing a slice of large structs).
- **Preparing statements** is the only thing here that is faster than the store: 3.5
  times on a point read and on a save. The fixed statements are prepared when the store
  opens; R6's four statements with an id list are prepared at first use and kept by
  text (never dropped in the prototype); inside a transaction R4 uses each of its nine
  through `tx.StmtContext`. R2, R3 and the bulk write were not prepared. A builder that
  makes a new text at each call cannot have it; the helpers are the one place to put it.

So: no to Squirrel and dbx (slower, more memory, two silent wrong answers, 13 modules,
one of them without a release since 2023, and the project that used them has left them);
no to a mapper as a dependency (little saved once the column types exist, a silent trap
where a select list is not rewritten); yes to the small helpers, with statements kept
prepared behind them.

Not done: goqu, go-sqlbuilder, jet, bob (builders or generators; nothing measured here
suggests a builder is where this store's repetition is); scany timed; Squirrel's cost
apart from dbx's; Navidrome's update-then-insert `put`; prepared statements for the lists
or for Bun, Ent and GORM (GORM's `PrepareStmt`); anything with more than one caller.
The counts of the store's patterns are from the copy of the store taken at 22:47 on
2026-12-13, before the last commit of that night. Part 1's check of searches for words
with `%` or `_` in them proved nothing (the library had no such text); `TestSearchEscaping`
now does, and every prototype passes it once dbx's own `Like` is not used.
