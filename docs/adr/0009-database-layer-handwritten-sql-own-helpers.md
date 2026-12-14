# ADR-0009: The database layer stays handwritten SQL, with a small layer of our own

Status: accepted, 2026-12-14. Builds on ADR-0002 (Go, SQLite, ffmpeg by shell-out).

## Context

By December 2026 `server/internal/store` was 8,500 lines: 345 statements, 27 hand-written
transactions, 60 migrations, one database connection for everything. The music audit of
2026-12-13 had just tuned its lists at 100,000 songs. The question was whether the layer
should move to an ORM or a query builder, as Jellyfin did (EF Core, 10.11) and as
Navidrome was built (Squirrel + dbx), before the server grows further.

It was studied before anything was changed: Jellyfin's and Navidrome's source, an audit of
the store by script, and the same six store operations written again with sqlc, Bun, Ent,
GORM, Squirrel + dbx, sqlx, and with a few helpers of our own, each checked to answer
exactly as the store does and timed on 100,000 songs. The research is in
`docs/research/database-2026-12/` (start with `PROPOSAL.md`).

What it found, in short:

- **No library was faster than the store's own code, and none made it shorter.** sqlc was
  within a tenth; Bun, Ent and GORM 1.1 to 2.1 times slower on small operations with 4 to 9
  times the memory; Squirrel + dbx 1.5 to 1.8 times slower. Ent could not express six
  tables with composite keys and wanted to rebuild fifteen. GORM's pure-Go dialect cannot
  be linked beside `modernc.org/sqlite`. Bun binds no values. dbx gave two wrong answers
  with no error on the store's own statements.
- **Navidrome removed Squirrel and dbx** in November and December 2026 for 1,600 lines of
  its own, after an SQL injection through a sort parameter. Jellyfin's speed after EF Core
  was won back by hand (indexes, query shapes, batched look-ups), and one list still took
  half a minute at 190,000 items in 12.0-rc3.
- **Where the store's repetition is**: row loops, end-of-rows checks, hand-written
  transactions, id lists, time and JSON conversions, nullable destinations. A builder
  touches one of those. 165 lines of helpers cover all of them at the store's speed.
- **The gains that are real are techniques, not libraries**: statements kept prepared
  (a point read and a save 3.5 times quicker), saves in one transaction (5,000 songs 5.8
  times quicker), one writing connection beside a few read-only ones (reads' 95th
  percentile 381 ms to 73 ms under a mixed load, writes' 143 ms to 1.1 ms).
- **What the audit found by counting**: every signed-in request cost four statements, one
  a write, before its handler ran; 11 functions never checked that a multi-row read had
  ended properly; 8 made several writes with no transaction; 4 threw a database error
  away; "continue watching" asked once per item; the planner's statistics were gathered
  with a budget that writes wrong figures for indexes of few distinct values; nothing
  about the database was measured in the running server.

## Decision

- **Keep Go, SQLite (`modernc.org/sqlite`, no cgo) and handwritten SQL in one package.**
  No ORM, no query builder, no row-mapper library, no code generator for now. sqlc is the
  only one worth a second look later; the generated schema file of the roadmap is what it
  reads.
- **Grow a small persistence layer of our own inside the store**, in this order (the
  order matters: each stage is what the next one stands on):
  1. measurement first: every statement and transaction timed by a wrapper around the
     driver, shown on an admin page;
  2. the certain fixes the audit found;
  3. SQL text as a type of its own with a lint in CI (Navidrome's idea), before any query
     is moved, so that every moved query follows the convention from its first day;
  4. generic read helpers with explicit row mapping, explicit write transactions and read
     snapshots, one way to write an id list, column types for time and JSON;
  5. statements kept prepared;
  6. bounded writes;
  7. one writer and four read-only connections, behind a switch until tested on slow
     storage and small machines;
  8. migrations the server can undo by itself;
  9. integrity diagnostics.
- **The layer stays small.** It is helpers and two or three types in the store. Anything
  that starts to compose statements for the caller (joins, conditions, a fluent chain) is
  a query builder and is out of scope.
- **Nothing here changes an API answer or the schema's history.** Existing databases,
  migrations and user data are preserved; no destructive schema change is ever applied
  without a person having written it down in the migration.

`docs/DATABASE.md` is the living document: how the layer works today, its conventions, and
the roadmap with the state of each stage.

## Consequences

- The store keeps every statement readable as SQL, tuned and pinned by plan tests. A
  change of schema is still found by tests at run time, not by a compiler.
- We own about two hundred lines of infrastructure and its tests. That was judged cheaper
  than 5 to 52 new modules and a second description of the schema.
- A reader pool means the write-ahead log must be emptied on purpose and statistics
  gathered on the writer must be read again by each reader; both are in the roadmap with
  the measurements that showed them.
- Rejected, with the evidence in the research folder: EF-style ORM (Ent, GORM, Bun), a
  builder (Squirrel, dbx's), a mapper (sqlx, scany, dbx), generated migrations from a
  declarative schema, a provider abstraction for a second engine, locking modes for many
  writers, PostgreSQL or any external service.
