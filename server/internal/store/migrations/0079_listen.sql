-- Podcasts and audiobooks (docs/api/listen.md): apart from items, as music and manga are.

-- A podcast is its feed. feed_url may hold the key of a feed somebody pays for: it is never
-- answered to a client and never logged. asked_at is when the feed was last asked for, ok_at
-- when it last answered, next_at when it is asked again; trouble is what the last asking came
-- to ('' for well), failures how many in a row did not go well. image is a key of
-- listen_pictures, as everywhere here.
CREATE TABLE podcast_shows (
    id            TEXT PRIMARY KEY,           -- 's' and 32 letters
    feed_url      TEXT NOT NULL UNIQUE,
    title         TEXT NOT NULL,
    author        TEXT NOT NULL DEFAULT '',
    description   TEXT NOT NULL DEFAULT '',   -- HTML or plain, as the feed has it
    link          TEXT NOT NULL DEFAULT '',
    language      TEXT NOT NULL DEFAULT '',
    image         TEXT NOT NULL DEFAULT '',
    serial        INTEGER NOT NULL DEFAULT 0, -- told in order: its first episode comes first
    etag          TEXT NOT NULL DEFAULT '',
    last_modified TEXT NOT NULL DEFAULT '',
    added_at      TEXT NOT NULL,
    asked_at      TEXT,
    ok_at         TEXT,
    next_at       TEXT,
    failures      INTEGER NOT NULL DEFAULT 0,
    trouble       TEXT NOT NULL DEFAULT ''    -- gone, missing, locked, no_feed, too_large, away
);

-- The addresses a show had before its feed said it had moved.
CREATE TABLE podcast_former_feeds (
    feed_url TEXT PRIMARY KEY,
    show_id  TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE
);
CREATE INDEX podcast_former_feeds_show ON podcast_former_feeds(show_id);

-- first_episode is the newest one at the time: what a new follower is offered at once.
CREATE TABLE podcast_follows (
    scope_id      TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    show_id       TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE,
    followed_at   TEXT NOT NULL,
    first_episode TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (scope_id, show_id)
);
CREATE INDEX podcast_follows_show ON podcast_follows(show_id);

-- No episode is ever dropped because its feed does: many feeds hold the newest few hundred
-- only. fresh: it came while the show was known here, and not as an old one put in late.
-- feed_ms is how long the feed says it is, which is not how long the file is. said is a hash
-- of everything the feed says of it: a reading writes only what has changed.
CREATE TABLE podcast_episodes (
    id           TEXT PRIMARY KEY,            -- 'e' and 32 letters
    show_id      TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE,
    guid         TEXT NOT NULL DEFAULT '',
    media_url    TEXT NOT NULL,
    title        TEXT NOT NULL,
    published_at TEXT,
    first_seen   TEXT NOT NULL,
    season       INTEGER,
    number       TEXT NOT NULL DEFAULT '',
    part         TEXT NOT NULL DEFAULT 'full' CHECK (part IN ('full', 'trailer', 'bonus')),
    feed_ms      INTEGER NOT NULL DEFAULT 0,
    image        TEXT NOT NULL DEFAULT '',
    link         TEXT NOT NULL DEFAULT '',
    chapters_url TEXT NOT NULL DEFAULT '',
    fresh        INTEGER NOT NULL DEFAULT 0,
    said         TEXT NOT NULL
);
CREATE INDEX podcast_episodes_show ON podcast_episodes(show_id, published_at);

-- What is read on an episode's own page only: its notes (deflated) and the chapters its
-- feed gives.
CREATE TABLE podcast_notes (
    episode_id TEXT PRIMARY KEY REFERENCES podcast_episodes(id) ON DELETE CASCADE,
    notes      BLOB NOT NULL,
    chapters   TEXT NOT NULL DEFAULT '[]'     -- JSON [{startMs, title}]
);

-- The pictures named anywhere in this, by the hash of where they are.
CREATE TABLE listen_pictures (
    key TEXT PRIMARY KEY,
    url TEXT NOT NULL
);

-- The folders the server reads audiobooks from.
CREATE TABLE listen_folders (
    id            INTEGER PRIMARY KEY,
    root          TEXT NOT NULL UNIQUE,
    root_identity TEXT NOT NULL DEFAULT '',
    created_at    TEXT NOT NULL
);

-- A book is from a folder (folder_id, place: its path below it) or from a library of free ones
-- (source, e.g. 'archive:adventures_holmes'). identity says which book of a folder's it is by
-- its files' names and sizes: one that was moved is the same book.
CREATE TABLE books (
    id            TEXT PRIMARY KEY,           -- 'b' and 32 letters
    source        TEXT UNIQUE,
    folder_id     INTEGER REFERENCES listen_folders(id) ON DELETE CASCADE,
    place         TEXT NOT NULL DEFAULT '',
    identity      TEXT NOT NULL DEFAULT '',
    title         TEXT NOT NULL,
    author        TEXT NOT NULL DEFAULT '',
    reader        TEXT NOT NULL DEFAULT '',
    series        TEXT NOT NULL DEFAULT '',
    series_number TEXT NOT NULL DEFAULT '',
    year          INTEGER,
    language      TEXT NOT NULL DEFAULT '',
    description   TEXT NOT NULL DEFAULT '',
    image         TEXT NOT NULL DEFAULT '',
    length_ms     INTEGER NOT NULL DEFAULT 0,
    chapters      TEXT NOT NULL DEFAULT '[]', -- JSON [{startMs, title}], through the whole book
    added_at      TEXT NOT NULL,
    missing_since TEXT
);
CREATE INDEX books_folder ON books(folder_id);

-- A book's files in their order; each is on the media drive (path) or elsewhere (url).
CREATE TABLE book_files (
    id        TEXT PRIMARY KEY,               -- 'f' and 32 letters
    book_id   TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
    rank      INTEGER NOT NULL,
    path      TEXT NOT NULL DEFAULT '',
    url       TEXT NOT NULL DEFAULT '',
    size      INTEGER NOT NULL DEFAULT 0,
    mtime     INTEGER NOT NULL DEFAULT 0,
    length_ms INTEGER NOT NULL,
    kind      TEXT NOT NULL DEFAULT '',       -- its type ("audio/mpeg")
    title     TEXT NOT NULL DEFAULT '',
    UNIQUE (book_id, rank)
);

-- The copies the server holds of what was fetched (<cache>/listen/cuts), by the episode or the
-- book's file: how long this one truly is, and the chapters inside it. used_at is when it was
-- last played.
CREATE TABLE listen_cuts (
    file_id    TEXT PRIMARY KEY,
    size       INTEGER NOT NULL,
    length_ms  INTEGER NOT NULL,
    kind       TEXT NOT NULL,
    chapters   TEXT NOT NULL DEFAULT '[]',
    fetched_at TEXT NOT NULL,
    used_at    TEXT NOT NULL
);

-- Where a profile is in an episode or a book, and how long that was when it was measured: an
-- episode fetched again may be longer or shorter. No reference to the item: a show that is
-- taken away and added again finds its places.
CREATE TABLE listen_progress (
    scope_id    TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    item_id     TEXT NOT NULL,
    position_ms INTEGER NOT NULL,
    of_ms       INTEGER NOT NULL DEFAULT 0,
    finished    INTEGER NOT NULL DEFAULT 0,
    heard_at    TEXT NOT NULL,
    PRIMARY KEY (scope_id, item_id)
);
CREATE INDEX listen_progress_heard ON listen_progress(scope_id, heard_at);

-- What a profile hears next, in order.
CREATE TABLE listen_queue (
    scope_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    item_id  TEXT NOT NULL,
    rank     INTEGER NOT NULL,
    PRIMARY KEY (scope_id, item_id)
);

-- How a profile hears a show or a book. speed 0: as the rest.
CREATE TABLE listen_choices (
    scope_id      TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    about_id      TEXT NOT NULL,
    speed         REAL NOT NULL DEFAULT 0,
    skip_start_ms INTEGER NOT NULL DEFAULT 0,
    skip_end_ms   INTEGER NOT NULL DEFAULT 0,
    oldest_first  INTEGER,                    -- NULL: as the show is told
    PRIMARY KEY (scope_id, about_id)
);
