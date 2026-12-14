# Jellyfin's database layer: what its source says (read 2026-12-13)

Read by a research agent from shallow clones; four of its claims were re-checked by hand
against the clone (the NoLock default, the per-connection PRAGMAs, the checkpoint / VACUUM /
ANALYZE sequence, the retry delays). Everything else is as the agent reported it.

Sources: jellyfin/jellyfin master `645b8138` (2026-12-11, the 12.x line) and release-10.11.z
`1fbd8739` (tag v10.11.11). "[10.11]" marks where the release branch differs. Blog posts
"Jellyfin 10.11.0" and "SQLite concurrency and why you should care about it" (2025-10-04);
the Database section of the configuration docs; the GitHub releases API for per-release notes.

## 1. Architecture
- `src/Jellyfin.Database/` is two projects: `Jellyfin.Database.Implementations` (the
  `JellyfinDbContext`, entities, one model-configuration class per entity, the provider
  interface, `Locking/`) and `Jellyfin.Database.Providers.Sqlite` (`SqliteDatabaseProvider`,
  `PragmaConnectionInterceptor`, the EF migrations).
- The provider split exists for a second engine (experimental PostgreSQL), each with its own
  migrations. `IJellyfinDatabaseProvider` also owns maintenance, snapshot backup and restore
  (`RunScheduledOptimisation`, `RefreshStatistics`, `RunShutdownTask`, `MigrationBackupFast`,
  `RestoreBackupFast`, `PurgeDatabase`).
- Contexts come from `AddPooledDbContextFactory`, one short-lived context per operation.
- For plugins: "All database access must now be done through EF Core. Raw SQL will no longer
  be accepted by the server."

## 2. Entities, relations, indexes
- `BaseItemEntity` is still one wide table for every item type (about 90 columns) with a
  serialised `Data` text column the repository deserialises. Genres, studios, tags, artists
  stay as delimited text on the row and also exist normalised in `ItemValues`.
- Normalised children: people (map table), user data keyed `(ItemId, UserId, CustomDataKey)`,
  item values (unique `(Type, Value)`), media streams, chapters, provider ids, images, locked
  fields, an `AncestorId` closure table, attachments, keyframes, and since 2026-01 linked
  children as their own table.
- Indexes on BaseItem: 13 on [10.11], 26 on master, added by a run of migrations through 2026
  (composite, covering and partial indexes such as `OwnerId WHERE OwnerId IS NOT NULL` and an
  item-count index with a `WHERE`).

## 3. Locking
- Three behaviours, chosen in an optional `database.xml`: `NoLock` (the default), `Pessimistic`,
  `Optimistic`. Marked "advanced users only".
- Why they exist (blog): SQLite's "database is locked" inside transactions; before 10.11 a bug
  in the parallel task limit caused "exponential overscheduling of library scan operations which
  hammered the database engine with thousands of parallel write requests", plus "very long
  running and frankly unoptimized transactions".
- Why NoLock is the default: "for 99% all of this is not an issue and every interaction at this
  level will slow down the whole application."
- Optimistic: a retry policy (15 tries: 50 ms up to 3 s, jittered) matched on the error text
  "database is locked" / "database table is locked", hooked into SaveChanges, a command
  interceptor and a transaction interceptor.
- Pessimistic: one process-wide `ReaderWriterLockSlim`; writes and whole transactions take the
  write lock, reads the read lock; logs "Query congestion detected" after 1 s. Its own start-up
  warning: "This mode is not safe with asynchronous transactions and can deadlock."
- Master moved the connection cache mode to `Private` (shared cache turned contention into
  SQLITE_LOCKED, "which the busy handler does not cover").

## 4. Transactions and writes
- Saving items: data derived from the domain objects is prepared outside the transaction, then
  one context, one transaction, one `SaveChanges`, commit. Child rows are cleared with
  `ExecuteDelete` per table and re-added.
- Deleting an item: one transaction with about 20 `ExecuteDelete` statements.
- IN lists are bound as ONE parameter ("the statement [is] identical for any element count");
  zero values are answered without asking the database.
- No single writer thread: concurrent tasks each with a short context; control comes from a scan
  concurrency limiter and from keeping maintenance out of scans.

## 5. Connections and PRAGMAs
- Connection string: private cache, pooling on, default timeout 60 s ([10.11]: default cache, 30 s).
- On every physical connection: `locking_mode=NORMAL`, `journal_size_limit=134217728` (128 MiB),
  `synchronous=1` (NORMAL), `temp_store=2` (MEMORY), optional `cache_size`, optional user PRAGMAs
  (the docs' example is `mmap_size`). WAL. No explicit `busy_timeout`.
- Readers and writers are NOT separated at the connection level: one pool, the same settings.
- The docs call `cacheSize` "not a general recommendation".

## 6. Schema and migrations
- 59 EF migrations on master (40 on [10.11]) plus about 45 "code migrations" in
  `Jellyfin.Server/Migrations` run in stages (before services exist; with the schema migrations;
  last before serving), so data steps and schema steps interleave.
- Each migration declares which backups it needs (an attribute with flags). Before migrating:
  `wal_checkpoint(TRUNCATE)`, then a file copy of `jellyfin.db` into `SQLiteBackups/`. On failure
  the copy is restored, but not if the `-wal` cannot be retired first (replacing the file "would
  silently bring back the data this rollback is undoing"). Copies are deleted after success.
- The legacy `library.db` conversion opens the old file read-only, clears its targets first so it
  can be run again, and copies in batches.
- Migrations were the largest source of 10.11.x fixes (dirty legacy data meeting new foreign
  keys): a migration that deleted all items (#14890), skipped invalid ones, slow ones.

## 7. Maintenance
- `OptimizeDatabaseTask` every 6 hours, skipped while a scan runs ("Vacuuming/checkpointing
  requires an exclusive lock … can stall the scan"): `wal_checkpoint(TRUNCATE)`, `VACUUM` with
  `temp_store` switched to FILE around it, `ANALYZE` only when the library has items, checkpoint
  again.
- Why temp_store is switched: VACUUM under temp_store=MEMORY held the whole replacement database
  in RAM, and "stopping a server with a large library could get it OOM-killed" (#17836).
- Why ANALYZE waits for data: "Statistics taken while the library is empty make the planner treat
  every table as one row and pick full scans once it fills up; no statistics at all plan far
  better until there is data."
- Shutdown: drain the pool, `wal_checkpoint(TRUNCATE)`. A post-scan task runs ANALYZE.
- The full backup (10.11.0) is a logical export (JSON per table in a zip), refused during a scan.

## 8. Query performance after the first EF release
- Fixes were about query shape and indexes, not the ORM: EXISTS rewritten as JOIN for large
  libraries (#14557), unnecessary JOINs dropped (#15666: 83.8 ms to 52.1 ms), filters pushed
  from memory into SQL, user data and child counts fetched in batches ("prevents N+1 DB
  roundtrips"), fewer correlated subqueries (#17422), recursive descendant lookups done in SQL.
- Patterns in the code: `AsNoTracking()` about 40 times; ids paged and ordered first, then the
  entities loaded (the two-step Roxy's lists now use); no compiled queries; offset paging.
- Still open on 12.0-rc3: `/Artists`, `/Genres` with a favourite filter taking 32-38 s at about
  190,000 items, where "the underlying SQLite executes the equivalent query in milliseconds"
  (#17405).

## 9. Business logic and persistence
- [10.11] had one `BaseItemRepository.cs` of 2,708 lines; 12.0 split it into persistence, next-up,
  counts and linked-children services (about 7,500 lines in 18 files, the query translation alone
  1,307).
- Callers hand a filter object (`InternalItemsQuery`) to the repository, which translates it.
  Domain logic is not fully out of persistence (ancestor ids, inherited tags, user-data merging).

## 10. Problems they hit
- Lock errors (the locking feature, a table-is-locked retry in 10.11.2, a command timeout in
  10.11.3, private cache in 12.0); maintenance colliding with scans; VACUUM memory; stale
  user-data caches and user-manager races after the refactor (10.11.9 to 10.11.11); higher RAM
  use; an upgrade that cannot be rolled back without a full restore (12.0).

## Not verified
File-level git history (shallow clones); whether the .NET SQLite driver turns WAL on by default
and what its effective busy timeout is; the blog's "aggressive in-memory caching" (no matching
code found); controllers were not audited; no benchmark of the locking modes exists in the
sources.
